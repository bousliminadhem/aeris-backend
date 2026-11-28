package ai.aeris.api.service;

import ai.aeris.api.common.ApiErrors.BadRequest;
import ai.aeris.api.common.Json;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cardiac risk estimate through the heart-risk worker (FastAPI, port 8013).
 *
 * <p>The worker answers in milliseconds, so it is called inside the request with a
 * short timeout; there is no queue. Only the eleven clinical values and the job id
 * leave the API: never names, identifiers or free text. Fields the clinician left
 * blank are sent as {@code null}, never as a default.
 *
 * <p>Every assessment is a new {@code ai_job} (feature {@code heart_risk}, subject the
 * encounter) that ends in one terminal state. COMPLETED and ABSTAINED store the exact
 * JSON sent ({@code source_refs}) and the worker's full answer ({@code result_json}) in
 * an immutable {@code ai_result}; FAILED stores an error code. Results are never
 * overwritten; a re-run is a new row.
 */
@Service
public class HeartRiskService {
  public static final String FEATURE = "heart_risk";
  public static final String SUBJECT = "encounter";
  private static final Logger log = LoggerFactory.getLogger(HeartRiskService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** Worker field names (spec §3.2) in the order they are sent. */
  public static final List<String> FIELDS = List.of("age", "sex", "chest_pain_type", "resting_bp_mmhg", "cholesterol_mg_dl",
    "fasting_blood_sugar_over_120", "resting_ecg", "max_heart_rate_bpm", "st_depression_mm", "st_slope", "exercise_angina");
  private static final Set<String> NUMBERS = Set.of("age", "resting_bp_mmhg", "cholesterol_mg_dl", "max_heart_rate_bpm", "st_depression_mm");
  private static final Set<String> BOOLEANS = Set.of("fasting_blood_sugar_over_120", "exercise_angina");
  private static final Map<String,Set<String>> CHOICES = Map.of(
    "sex", Set.of("male", "female"),
    "chest_pain_type", Set.of("typical_angina", "atypical_angina", "non_anginal", "asymptomatic"),
    "resting_ecg", Set.of("normal", "st_t_abnormality", "lv_hypertrophy"),
    "st_slope", Set.of("upsloping", "flat", "downsloping"));

  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final String url;
  private final String token;
  private final int timeoutSeconds;
  private final boolean enabled;
  private final boolean simulationEnabled;
  private final String manifestPath;
  private final HttpClient http;

  public HeartRiskService(JdbcTemplate db, PlatformTransactionManager txManager,
      @Value("${aeris.heart-worker.url:http://localhost:8013}") String url,
      @Value("${aeris.heart-worker.token:}") String token,
      @Value("${aeris.heart-worker.timeout-seconds:5}") int timeoutSeconds,
      @Value("${aeris.heart-worker.enabled:true}") boolean enabled,
      @Value("${aeris.heart-worker.manifest:}") String manifestPath,
      @Value("${aeris.heart-worker.simulation.enabled:false}") boolean simulationEnabled) {
    this.db = db;
    this.tx = new TransactionTemplate(txManager);
    this.url = url.replaceAll("/+$", "");
    this.token = token == null ? "" : token.trim();
    this.timeoutSeconds = timeoutSeconds;
    this.enabled = enabled;
    this.simulationEnabled = simulationEnabled;
    this.manifestPath = manifestPath == null ? "" : manifestPath.trim();
    this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(Math.min(timeoutSeconds, 3))).build();
  }

  // ---------------------------------------------------------------- inputs

  /**
   * Checks names, types and allowed values, and returns the eleven fields in a fixed
   * order with {@code null} for anything not given. Ranges are left to the worker, which
   * abstains and names the value (the form checks them first). Unknown names are refused
   * so a renamed field can never be dropped silently.
   */
  public static Map<String,Object> normalise(Map<String,Object> body) {
    if (body == null) throw new BadRequest("Send the clinical values as a JSON object.");
    for (String key : body.keySet()) if (!FIELDS.contains(key)) throw new BadRequest("Unknown field: " + key);
    Map<String,Object> out = new LinkedHashMap<>();
    for (String field : FIELDS) {
      Object value = body.get(field);
      if (value == null) { out.put(field, null); continue; }
      if (NUMBERS.contains(field)) {
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue())) throw new BadRequest(field + " must be a number or null.");
        out.put(field, n);
      } else if (BOOLEANS.contains(field)) {
        if (!(value instanceof Boolean)) throw new BadRequest(field + " must be true, false or null.");
        out.put(field, value);
      } else {
        if (!(value instanceof String s) || !CHOICES.get(field).contains(s)) throw new BadRequest(field + " must be one of " + CHOICES.get(field) + " or null.");
        out.put(field, value);
      }
    }
    return out;
  }

  // ------------------------------------------------------------- assessment

  /** One failure we can name: a code, a sentence for the clinician, and whether retrying can help. */
  static final class Failure extends Exception {
    final String code;
    final boolean retryable;
    Failure(String code, String message, boolean retryable) { super(message); this.code = code; this.retryable = retryable; }
  }

  /**
   * Runs one assessment synchronously and returns the stored row (doctor view). The
   * job is written first, so even a worker that never answers leaves a FAILED row and
   * an audit event. Callers enforce encounter scope.
   */
  public Map<String,Object> assess(long encounterId, Map<String,Object> inputs, long actor) {
    long jobId = insertJob(encounterId, actor);
    Map<String,Object> payload = new LinkedHashMap<>();
    payload.put("job_id", String.valueOf(jobId));
    payload.putAll(inputs);
    String sent = Json.write(payload);
    try {
      if (!enabled) throw new Failure("WORKER_DISABLED", "Cardiac risk estimation is turned off on this server.", false);
      String body = predict(sent, jobId);
      complete(jobId, actor, sent, body);
    } catch (Failure f) {
      fail(jobId, actor, sent, f);
    } catch (RuntimeException e) {
      log.warn("Heart-risk job {} failed unexpectedly", jobId, e);
      fail(jobId, actor, sent, new Failure("INTERNAL_ERROR", "The estimate could not be completed.", true));
    }
    return byJob(jobId, true);
  }

  /** Stores an explicitly synthetic assessment fixture; never calls the risk worker. */
  public Map<String,Object> simulate(long encounterId, long actor, String preset) {
    if (!simulationEnabled) throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Cardiac-risk simulation is disabled");
    if (!"ELEVATED".equals(preset) && !"LOWER".equals(preset)) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, "Unsupported cardiac-risk demo preset");
    }
    Map<String,Object> inputs = new LinkedHashMap<>();
    inputs.put("age", "ELEVATED".equals(preset) ? 58 : 44);
    inputs.put("sex", "ELEVATED".equals(preset) ? "male" : "female");
    inputs.put("chest_pain_type", "ELEVATED".equals(preset) ? "asymptomatic" : "atypical_angina");
    inputs.put("resting_bp_mmhg", "ELEVATED".equals(preset) ? 150 : 118);
    inputs.put("cholesterol_mg_dl", "ELEVATED".equals(preset) ? 270 : 175);
    inputs.put("fasting_blood_sugar_over_120", "ELEVATED".equals(preset));
    inputs.put("resting_ecg", "ELEVATED".equals(preset) ? "st_t_abnormality" : "normal");
    inputs.put("max_heart_rate_bpm", "ELEVATED".equals(preset) ? 125 : 170);
    inputs.put("st_depression_mm", "ELEVATED".equals(preset) ? 2.0 : 0.2);
    inputs.put("st_slope", "ELEVATED".equals(preset) ? "flat" : "upsloping");
    inputs.put("exercise_angina", "ELEVATED".equals(preset));

    long jobId = insertJob(encounterId, actor);
    Map<String,Object> result = new LinkedHashMap<>();
    result.put("job_id", String.valueOf(jobId));
    result.put("model_version", "SIMULATED-HEART-RISK-v1");
    result.put("status", "COMPLETED");
    result.put("profile", "ELEVATED".equals(preset) ? "clinic" : "intake");
    result.put("profile_reason", "Synthetic demo preset; no model profile was selected.");
    result.put("probability", "ELEVATED".equals(preset) ? 0.68 : 0.12);
    result.put("thresholds", Map.of("screening", 0.20, "confirmatory", 0.45, "status", "synthetic demo values only"));
    result.put("above_screening_threshold", "ELEVATED".equals(preset));
    result.put("above_confirmatory_threshold", "ELEVATED".equals(preset));
    result.put("abstain_reasons", List.of());
    result.put("imputed_inputs", List.of());
    result.put("ignored_inputs", List.of());
    result.put("contributions", List.of());
    result.put("caveats", List.of("Synthetic demo data only. No cardiac risk model ran.", "This example does not describe the patient or estimate their risk."));
    result.put("intended_use", "Interface and assistant-citation demo only; not for clinical use.");
    result.put("created_at", Instant.now().toString());
    result.put("latency_ms", 0);
    result.put("simulated", true);
    result.put("simulation_preset", preset);
    try {
      complete(jobId, actor, Json.write(inputs), MAPPER.writeValueAsString(result));
    } catch (Failure | IOException e) {
      fail(jobId, actor, Json.write(inputs), new Failure("SIMULATION_WRITE_FAILED", "The synthetic demo could not be stored.", false));
    }
    return byJob(jobId, true);
  }

  private long insertJob(long encounterId, long actor) {
    var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
    db.update(c -> {
      var s = c.prepareStatement("insert into ai_job(encounter_id,feature_key,subject_type,subject_id,requested_by,status,attempts,started_at) values(?,?,?,?,?,'PROCESSING',1,UTC_TIMESTAMP(6))",
        java.sql.Statement.RETURN_GENERATED_KEYS);
      s.setLong(1, encounterId); s.setString(2, FEATURE); s.setString(3, SUBJECT); s.setLong(4, encounterId); s.setLong(5, actor);
      return s;
    }, key);
    return key.getKey().longValue();
  }

  private String predict(String json, long jobId) throws Failure {
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + "/v1/heart-risk/predict"))
      .timeout(Duration.ofSeconds(timeoutSeconds))
      .header("Content-Type", "application/json")
      .POST(HttpRequest.BodyPublishers.ofString(json));
    if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
    HttpResponse<String> response;
    try {
      response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    } catch (java.net.http.HttpTimeoutException e) {
      throw unavailable("timed out");
    } catch (IOException e) {
      throw unavailable("not reachable");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw unavailable("interrupted");
    }
    int status = response.statusCode();
    if (status == 200) return response.body();
    if (status == 422) {
      // Our mapping sent something the worker's contract refuses: a platform bug, not the clinician's.
      log.error("Heart-risk worker refused job {} with 422 (request mapping bug): {}", jobId, abbreviate(response.body()));
      throw new Failure("MAPPING_ERROR", "The estimate could not run because of a platform error. It has been logged.", false);
    }
    if (status == 401 || status == 403) {
      log.error("Heart-risk worker rejected the server's credentials (HTTP {}): check aeris.heart-worker.token", status);
      throw new Failure("WORKER_AUTH", "The cardiac risk service is misconfigured. An administrator has to fix it.", false);
    }
    if (status >= 500) throw unavailable(status == 503 ? "model not ready" : "HTTP " + status);
    log.warn("Heart-risk worker answered job {} with HTTP {}: {}", jobId, status, abbreviate(response.body()));
    throw new Failure("WORKER_ERROR", "The cardiac risk service refused the request.", false);
  }

  private static Failure unavailable(String why) {
    return new Failure("WORKER_UNAVAILABLE", "The cardiac risk service is unavailable (" + why + "). Try again in a moment.", true);
  }

  private static String abbreviate(String s) { return s == null ? "" : s.length() > 600 ? s.substring(0, 600) + "…" : s; }

  private void complete(long jobId, long actor, String sent, String body) throws Failure {
    Map<String,Object> result;
    try { result = MAPPER.readValue(body, Map.class); }
    catch (Exception e) { throw new Failure("BAD_RESPONSE", "The cardiac risk service returned an unreadable answer.", true); }
    String status = String.valueOf(result.get("status"));
    if (!status.equals("COMPLETED") && !status.equals("ABSTAINED")) throw new Failure("BAD_RESPONSE", "The cardiac risk service returned an unknown status.", true);
    Object version = result.get("model_version");
    if (version == null) throw new Failure("BAD_RESPONSE", "The cardiac risk answer has no model version.", true);
    if (!String.valueOf(jobId).equals(String.valueOf(result.get("job_id")))) throw new Failure("BAD_RESPONSE", "The cardiac risk answer belongs to another request.", true);
    String modelVersion = String.valueOf(version);
    Map<String,Object> detail = new LinkedHashMap<>();
    detail.put("jobId", jobId);
    detail.put("status", status);
    detail.put("modelVersion", modelVersion);
    detail.put("profile", result.get("profile"));
    tx.executeWithoutResult(s -> {
      db.update("insert into ai_result(job_id,source_refs,result_json) values(?,?,?)", jobId, sent, body);
      db.update("update ai_job set status=?,model_version=?,completed_at=UTC_TIMESTAMP(6),error_code=null,error_message=null where id=? and status='PROCESSING'",
        status, modelVersion, jobId);
      audit(actor, "HEART_RISK_ASSESSED", jobId, detail);
    });
  }

  private void fail(long jobId, long actor, String sent, Failure f) {
    Map<String,Object> detail = new LinkedHashMap<>();
    detail.put("jobId", jobId);
    detail.put("code", f.code);
    detail.put("retryable", f.retryable);
    // The inputs sent are kept with the failure, so a retry can start from exactly them.
    detail.put("inputs", Json.read(sent));
    tx.executeWithoutResult(s -> {
      db.update("update ai_job set status='FAILED',error_code=?,error_message=?,completed_at=UTC_TIMESTAMP(6) where id=? and status='PROCESSING'",
        f.code, f.getMessage(), jobId);
      audit(actor, "HEART_RISK_FAILED", jobId, detail);
    });
  }

  private void audit(long actor, String action, long jobId, Map<String,Object> detail) {
    db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,?,?,? from app_user where id=?",
      actor, action, "ai_job", jobId, Json.write(detail), actor);
  }

  /**
   * A request that died with the API (crash or restart mid-call) would stay PROCESSING;
   * on start, close those as FAILED so the card never spins forever. Only jobs far older
   * than any live call are touched, so a second instance on the same database is safe.
   */
  @EventListener(ApplicationReadyEvent.class)
  void closeInterrupted() {
    try {
      int n = db.update("update ai_job set status='FAILED',error_code='INTERRUPTED',error_message=?,completed_at=UTC_TIMESTAMP(6) "
        + "where feature_key=? and status='PROCESSING' and started_at < UTC_TIMESTAMP(6) - interval ? second",
        "The estimate was interrupted by a server restart. Run it again.", FEATURE, timeoutSeconds + 60);
      if (n > 0) log.info("Closed {} interrupted heart-risk job(s)", n);
    } catch (Exception e) {
      log.warn("Heart-risk interrupted-job check failed: {}", e.getMessage());
    }
  }

  // ------------------------------------------------------------------ reads

  private static final String SELECT = "select j.id,j.status,j.model_version,j.error_code,j.error_message,"
    + "date_format(j.requested_at,'%Y-%m-%dT%TZ') as requested_at,date_format(j.completed_at,'%Y-%m-%dT%TZ') as completed_at,"
    + "u.display_name as requested_by_name,r.source_refs,r.result_json,"
    + "(select a.details_json from audit_event a where a.subject_type='ai_job' and a.subject_id=j.id and a.action='HEART_RISK_FAILED' order by a.id desc limit 1) as failure_json "
    + "from ai_job j left join ai_result r on r.job_id=j.id left join app_user u on u.id=j.requested_by ";

  /** Latest assessment of an encounter, or null. {@code full} is the clinician view. */
  public Map<String,Object> latest(long encounterId, boolean full) {
    List<Map<String,Object>> rows = db.queryForList(SELECT + "where j.feature_key=? and j.subject_type=? and j.subject_id=? order by j.id desc limit 1",
      FEATURE, SUBJECT, encounterId);
    return rows.isEmpty() ? null : view(rows.get(0), full);
  }

  /** Every assessment of an encounter, newest first (clinician view). */
  public List<Map<String,Object>> history(long encounterId) {
    List<Map<String,Object>> rows = db.queryForList(SELECT + "where j.feature_key=? and j.subject_type=? and j.subject_id=? order by j.id desc limit 50",
      FEATURE, SUBJECT, encounterId);
    List<Map<String,Object>> out = new ArrayList<>(rows.size());
    for (Map<String,Object> row : rows) out.add(view(row, true));
    return out;
  }

  private Map<String,Object> byJob(long jobId, boolean full) {
    return view(db.queryForMap(SELECT + "where j.id=?", jobId), full);
  }

  @SuppressWarnings("unchecked")
  private Map<String,Object> view(Map<String,Object> row, boolean full) {
    Map<String,Object> v = new LinkedHashMap<>();
    String status = String.valueOf(row.get("status"));
    v.put("jobId", row.get("id"));
    v.put("status", status);
    v.put("modelVersion", row.get("model_version"));
    v.put("requestedAt", row.get("requested_at"));
    v.put("completedAt", row.get("completed_at"));
    Map<String,Object> result = parse(row.get("result_json"));
    Map<String,Object> sent = parse(row.get("source_refs"));
    Map<String,Object> failure = parse(row.get("failure_json"));
    if (sent == null && failure != null && failure.get("inputs") instanceof Map<?,?> m) sent = (Map<String,Object>) m;
    if (status.equals("FAILED")) {
      v.put("errorCode", row.get("error_code"));
      v.put("errorMessage", row.get("error_message"));
      v.put("retryable", failure == null ? Boolean.TRUE : failure.getOrDefault("retryable", Boolean.TRUE));
    }
    if (result != null) {
      v.put("simulated", Boolean.TRUE.equals(result.get("simulated")));
      if (Boolean.TRUE.equals(result.get("simulated"))) {
        v.put("simulationNotice", "SIMULATED DEMO ONLY — no cardiac risk model ran; not patient evidence");
        v.put("simulationPreset", result.get("simulation_preset"));
      }
      v.put("probability", result.get("probability"));
      v.put("profile", result.get("profile"));
      v.put("thresholds", result.get("thresholds"));
      v.put("aboveScreening", result.get("above_screening_threshold"));
      v.put("aboveConfirmatory", result.get("above_confirmatory_threshold"));
      v.put("abstainReasons", result.getOrDefault("abstain_reasons", List.of()));
      v.put("imputedInputs", result.getOrDefault("imputed_inputs", List.of()));
      v.put("caveats", result.getOrDefault("caveats", List.of()));
      v.put("intendedUse", result.get("intended_use"));
      v.put("createdAt", result.get("created_at"));
    }
    if (sent != null) {
      Map<String,Object> inputs = new LinkedHashMap<>(sent);
      inputs.remove("job_id");
      // The sex the estimate was made for drives the women's caveat in both views.
      v.put("sex", inputs.get("sex"));
      if (full) v.put("inputs", inputs);
    }
    if (full) {
      v.put("requestedBy", row.get("requested_by_name"));
      if (result != null) {
        v.put("profileReason", result.get("profile_reason"));
        v.put("ignoredInputs", result.getOrDefault("ignored_inputs", List.of()));
        v.put("contributions", result.getOrDefault("contributions", List.of()));
        v.put("baselineLogOdds", result.get("baseline_log_odds"));
        v.put("inputSha256", result.get("input_sha256"));
        v.put("latencyMs", result.get("latency_ms"));
      }
    }
    return v;
  }

  private static Map<String,Object> parse(Object json) {
    if (json == null) return null;
    try { return MAPPER.readValue(String.valueOf(json), Map.class); } catch (Exception e) { return null; }
  }

  // ----------------------------------------------------------------- status

  private volatile Map<String,Object> cachedStatus;
  private volatile Instant cachedAt = Instant.EPOCH;

  /**
   * Live worker readiness plus the model's published figures, read from the model
   * package manifest (never hard-coded). Cached 15 s. Never exposes the URL or token.
   */
  public Map<String,Object> modelStatus() {
    if (cachedStatus != null && cachedAt.isAfter(Instant.now().minusSeconds(15))) return cachedStatus;
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("enabled", enabled);
    String state = "UNAVAILABLE";
    String modelVersion = null;
    Object profiles = null;
    if (enabled) {
      try {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + "/ready")).timeout(Duration.ofSeconds(3)).GET();
        if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) {
          state = "READY";
          Map<String,Object> ready = MAPPER.readValue(response.body(), Map.class);
          modelVersion = ready.get("model_version") == null ? null : String.valueOf(ready.get("model_version"));
          profiles = ready.get("profiles");
        } else if (response.statusCode() == 503) state = "LOADING";
        else if (response.statusCode() == 401 || response.statusCode() == 403) state = "MISCONFIGURED";
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (Exception ignored) { }
    }
    out.put("state", state);
    out.put("modelVersion", modelVersion);
    out.put("profiles", profiles);
    out.put("checkedAt", Instant.now().toString());
    out.put("assessments", db.queryForObject("select count(*) from ai_job where feature_key=?", Long.class, FEATURE));
    out.put("manifest", manifest());
    cachedStatus = out;
    cachedAt = Instant.now();
    return out;
  }

  /** The published figures from the model package manifest, or null when it cannot be read. */
  @SuppressWarnings("unchecked")
  private Map<String,Object> manifest() {
    if (manifestPath.isEmpty()) return null;
    try {
      Map<String,Object> m = MAPPER.readValue(Files.readString(Path.of(manifestPath)), Map.class);
      Map<String,Object> out = new LinkedHashMap<>();
      for (String key : List.of("model_version", "created_utc", "algorithm", "training_rows", "training_prevalence", "training_data", "thresholds", "intended_use"))
        out.put(key, m.get(key));
      Map<String,Object> profiles = new LinkedHashMap<>();
      if (m.get("profiles") instanceof Map<?,?> ps) for (var e : ps.entrySet()) {
        if (!(e.getValue() instanceof Map<?,?> p)) continue;
        Map<String,Object> profile = new LinkedHashMap<>();
        // Inputs, validation figures and fairness flags only: the coefficients stay in the package.
        for (String key : List.of("inputs", "development_oof", "test_once", "fairness_flags_dev")) profile.put(key, p.get(key));
        profiles.put(String.valueOf(e.getKey()), profile);
      }
      out.put("profiles", profiles);
      return out;
    } catch (Exception e) {
      log.info("Heart-risk manifest not readable at {}: {}", manifestPath, e.getMessage());
      return null;
    }
  }
}

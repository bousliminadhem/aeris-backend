package ai.aeris.api.service;

import ai.aeris.api.common.Json;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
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
import static ai.aeris.api.common.ApiErrors.*;

/**
 * Deterioration (sepsis-onset) risk in the next 6 hours, from the deterioration worker
 * (FastAPI, port 8015; Aeris_ProjetFed_AI_Deterioration).
 *
 * <p>The API builds the request itself from what the encounter already holds: every
 * timestamped vital and active lab result, the patient's age (from the birth date) and
 * sex. Only those values, their times and the job id leave the API: never names,
 * identifiers or free text. The worker answers in milliseconds, so the call is
 * synchronous with a short timeout.
 *
 * <p>Every estimate is a new {@code ai_job} (feature {@code deterioration_6h}, subject the
 * encounter) ending in COMPLETED, ABSTAINED or FAILED; COMPLETED and ABSTAINED keep the
 * exact request ({@code source_refs}) and answer ({@code result_json}) in an immutable
 * {@code ai_result}. Without any measurement, or for a patient under 14 (outside the
 * model's data), the API abstains itself without calling the worker.
 */
@Service
public class DeteriorationRiskService {
  /** The alarm threshold is a reference from the research report, not a validated cut-off. */
  public static final String THRESHOLD_STATUS = "pending clinical sign-off";
  public static final String FEATURE = "deterioration_6h";
  public static final String SUBJECT = "encounter";
  public static final Set<String> VITALS = Set.of("HEART_RATE", "SPO2", "RESP_RATE", "TEMPERATURE", "BP_SYSTOLIC", "BP_DIASTOLIC", "MAP");
  static final List<String> REQUIRED_VITALS = List.of("HEART_RATE", "SPO2", "RESP_RATE", "BP_SYSTOLIC");
  static final int MAX_DAYS = 59;   // the worker accepts at most 60 days of history
  private static final Logger log = LoggerFactory.getLogger(DeteriorationRiskService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC);

  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final String url;
  private final String token;
  private final int timeoutSeconds;
  private final boolean enabled;
  private final HttpClient http;

  public DeteriorationRiskService(JdbcTemplate db, PlatformTransactionManager txManager,
      @Value("${aeris.deterioration-worker.url:http://localhost:8015}") String url,
      @Value("${aeris.deterioration-worker.token:}") String token,
      @Value("${aeris.deterioration-worker.timeout-seconds:5}") int timeoutSeconds,
      @Value("${aeris.deterioration-worker.enabled:true}") boolean enabled) {
    this.db = db;
    this.tx = new TransactionTemplate(txManager);
    this.url = url.replaceAll("/+$", "");
    this.token = token == null ? "" : token.trim();
    this.timeoutSeconds = timeoutSeconds;
    this.enabled = enabled;
    this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(Math.min(timeoutSeconds, 3))).build();
  }

  /** One failure we can name: a code, a sentence for the clinician, and whether retrying can help. */
  static final class Failure extends Exception {
    final String code;
    final boolean retryable;
    Failure(String code, String message, boolean retryable) { super(message); this.code = code; this.retryable = retryable; }
  }

  // ------------------------------------------------------------- request

  /** The worker request for an encounter, or null when there is nothing to send. */
  Map<String,Object> buildRequest(long encounterId, long jobId) {
    Map<String,Object> enc = db.queryForMap(
      "select e.occurred_at, p.birth_date, p.sex from encounter e join patient_profile p on p.user_id=e.patient_id where e.id=?", encounterId);
    List<Map<String,Object>> rows = new ArrayList<>();
    rows.addAll(db.queryForList("select type, numeric_value as value, observed_at as at from vital_observation where encounter_id=? and type in ("
      + "'HEART_RATE','SPO2','RESP_RATE','TEMPERATURE','BP_SYSTOLIC','BP_DIASTOLIC','MAP') order by observed_at", encounterId));
    rows.addAll(db.queryForList("select type, numeric_value as value, measured_at as at from lab_result where encounter_id=? and status='ACTIVE' order by measured_at",
      encounterId));
    Map<String,Object> payload = new LinkedHashMap<>();
    payload.put("job_id", String.valueOf(jobId));
    payload.put("task", "DETERIORATION_6H");
    Object birth = enc.get("birth_date");
    Integer age = birth == null ? null : Period.between(((java.sql.Date) birth).toLocalDate(), LocalDate.now(ZoneOffset.UTC)).getYears();
    payload.put("age", age);
    Object sex = enc.get("sex");
    payload.put("sex", sex == null ? null : String.valueOf(sex).toLowerCase());
    if (rows.isEmpty()) { payload.put("observations", List.of()); return payload; }
    Instant last = rows.stream().map(r -> instant(r.get("at"))).max(Instant::compareTo).orElseThrow();
    Instant first = rows.stream().map(r -> instant(r.get("at"))).min(Instant::compareTo).orElseThrow();
    Instant admitted = instant(enc.get("occurred_at"));
    if (first.isBefore(admitted)) admitted = first;
    Instant earliest = last.minus(Duration.ofDays(MAX_DAYS));
    if (admitted.isBefore(earliest)) admitted = earliest;
    List<Map<String,Object>> observations = new ArrayList<>();
    for (Map<String,Object> r : rows) {
      Instant at = instant(r.get("at"));
      if (at.isBefore(admitted)) continue;
      Map<String,Object> o = new LinkedHashMap<>();
      o.put("type", r.get("type"));
      o.put("value", ((Number) r.get("value")).doubleValue());
      o.put("observed_at", ISO.format(at));
      observations.add(o);
    }
    payload.put("admitted_at", ISO.format(admitted));
    payload.put("prediction_time", ISO.format(last));
    payload.put("observations", observations);
    return payload;
  }

  private static Instant instant(Object v) {
    if (v instanceof Timestamp t) return t.toInstant();
    if (v instanceof java.time.LocalDateTime l) return l.toInstant(ZoneOffset.UTC);
    if (v instanceof Instant i) return i;
    throw new IllegalStateException("Unexpected time value " + v);
  }

  // ---------------------------------------------------------- assessment

  /** Runs one estimate synchronously and returns the stored row (doctor view). Callers enforce scope. */
  public Map<String,Object> assess(long encounterId, long actor) {
    long jobId = insertJob(encounterId, actor);
    Map<String,Object> payload = buildRequest(encounterId, jobId);
    String sent = Json.write(payload);
    try {
      List<?> observations = (List<?>) payload.get("observations");
      Object age = payload.get("age");
      if (observations.isEmpty()) {
        abstainLocally(jobId, actor, sent, REQUIRED_VITALS, "NO_MEASUREMENTS");
      } else if (age instanceof Integer a && a < 14) {
        abstainLocally(jobId, actor, sent, List.of(), "AGE_OUTSIDE_MODEL_DATA");
      } else {
        if (!enabled) throw new Failure("WORKER_DISABLED", "Deterioration risk estimation is turned off on this server.", false);
        if (age instanceof Integer a && a > 110) payload.put("age", null);
        complete(jobId, actor, sent, predict(Json.write(payload), jobId));
      }
    } catch (Failure f) {
      fail(jobId, actor, f);
    } catch (RuntimeException e) {
      log.warn("Deterioration job {} failed unexpectedly", jobId, e);
      fail(jobId, actor, new Failure("INTERNAL_ERROR", "The estimate could not be completed.", true));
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
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + "/v1/deterioration/predict"))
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
      // The API only sends values that passed VitalRules/LabRules: a refusal is a platform bug.
      log.error("Deterioration worker refused job {} with 422 (request mapping bug): {}", jobId, abbreviate(response.body()));
      throw new Failure("MAPPING_ERROR", "The estimate could not run because of a platform error. It has been logged.", false);
    }
    if (status == 401 || status == 403) {
      log.error("Deterioration worker rejected the server's credentials (HTTP {}): check aeris.deterioration-worker.token", status);
      throw new Failure("WORKER_AUTH", "The deterioration risk service is misconfigured. An administrator has to fix it.", false);
    }
    if (status >= 500) throw unavailable(status == 503 ? "model not ready" : "HTTP " + status);
    log.warn("Deterioration worker answered job {} with HTTP {}: {}", jobId, status, abbreviate(response.body()));
    throw new Failure("WORKER_ERROR", "The deterioration risk service refused the request.", false);
  }

  private static Failure unavailable(String why) {
    return new Failure("WORKER_UNAVAILABLE", "The deterioration risk service is unavailable (" + why + "). Try again in a moment.", true);
  }

  private static String abbreviate(String s) { return s == null ? "" : s.length() > 600 ? s.substring(0, 600) + "…" : s; }

  private void complete(long jobId, long actor, String sent, String body) throws Failure {
    Map<String,Object> result;
    try { result = MAPPER.readValue(body, Map.class); }
    catch (Exception e) { throw new Failure("BAD_RESPONSE", "The deterioration risk service returned an unreadable answer.", true); }
    String status = String.valueOf(result.get("status"));
    if (!status.equals("COMPLETED") && !status.equals("ABSTAINED")) throw new Failure("BAD_RESPONSE", "The deterioration risk service returned an unknown status.", true);
    Object version = result.get("model_version");
    if (version == null) throw new Failure("BAD_RESPONSE", "The deterioration risk answer has no model version.", true);
    if (!String.valueOf(jobId).equals(String.valueOf(result.get("job_id")))) throw new Failure("BAD_RESPONSE", "The deterioration risk answer belongs to another request.", true);
    store(jobId, actor, sent, body, status, String.valueOf(version), result.get("risk_band"));
  }

  private void abstainLocally(long jobId, long actor, String sent, List<String> missing, String flag) {
    Map<String,Object> result = new LinkedHashMap<>();
    result.put("job_id", String.valueOf(jobId));
    result.put("status", "ABSTAINED");
    result.put("model_version", "not-called");
    result.put("missing_inputs", missing);
    result.put("quality_flags", List.of(flag));
    result.put("top_factors", List.of());
    store(jobId, actor, sent, Json.write(result), "ABSTAINED", "not-called", null);
  }

  private void store(long jobId, long actor, String sent, String body, String status, String modelVersion, Object band) {
    Map<String,Object> detail = new LinkedHashMap<>();
    detail.put("jobId", jobId);
    detail.put("status", status);
    detail.put("modelVersion", modelVersion);
    detail.put("riskBand", band);
    tx.executeWithoutResult(s -> {
      db.update("insert into ai_result(job_id,source_refs,result_json) values(?,?,?)", jobId, sent, body);
      db.update("update ai_job set status=?,model_version=?,completed_at=UTC_TIMESTAMP(6),error_code=null,error_message=null where id=? and status='PROCESSING'",
        status, modelVersion, jobId);
      audit(actor, "DETERIORATION_RISK_ASSESSED", jobId, detail);
      if ("COMPLETED".equals(status) && "high".equals(band)) alertIfNewlyHigh(jobId);
    });
  }

  /**
   * First estimate of a high band after a lower one (or after none): notify the encounter's doctor
   * and mark the timeline. Repeated high estimates do not notify again, so the bell stays meaningful.
   */
  private void alertIfNewlyHigh(long jobId) {
    Map<String,Object> job = db.queryForMap("select j.encounter_id,e.doctor_id,u.display_name patient_name from ai_job j join encounter e on e.id=j.encounter_id "
      + "join app_user u on u.id=e.patient_id where j.id=?", jobId);
    List<String> previous = db.queryForList("select json_unquote(json_extract(r.result_json,'$.risk_band')) from ai_job j join ai_result r on r.job_id=j.id "
      + "where j.encounter_id=? and j.feature_key=? and j.status='COMPLETED' and j.id<? order by j.id desc limit 1", String.class, job.get("encounter_id"), FEATURE, jobId);
    if (!previous.isEmpty() && "high".equals(previous.get(0))) return;
    db.update("insert into encounter_event(encounter_id,organization_id,actor_id,event_type,label,details_json) select id,organization_id,null,'DETERIORATION_ALERT',?,? from encounter where id=?",
      "Deterioration risk crossed the alarm threshold (threshold pending clinical sign-off)", Json.write(Map.of("jobId", jobId)), job.get("encounter_id"));
    db.update("insert into notification(organization_id,recipient_id,kind,title,body) select organization_id,?,'DETERIORATION_ALERT',?,? from app_user where id=?",
      job.get("doctor_id"), "Deterioration alert · " + job.get("patient_name"),
      "The deterioration estimate is now in the high band. Research model; the alarm threshold is pending clinical sign-off. Please review the patient (encounter #" + job.get("encounter_id") + ").", job.get("doctor_id"));
  }

  private void fail(long jobId, long actor, Failure f) {
    Map<String,Object> detail = new LinkedHashMap<>();
    detail.put("jobId", jobId);
    detail.put("code", f.code);
    detail.put("retryable", f.retryable);
    tx.executeWithoutResult(s -> {
      db.update("update ai_job set status='FAILED',error_code=?,error_message=?,completed_at=UTC_TIMESTAMP(6) where id=? and status='PROCESSING'",
        f.code, f.getMessage(), jobId);
      audit(actor, "DETERIORATION_RISK_FAILED", jobId, detail);
    });
  }

  private void audit(long actor, String action, long jobId, Map<String,Object> detail) {
    db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,?,?,? from app_user where id=?",
      actor, action, "ai_job", jobId, Json.write(detail), actor);
  }

  /** Jobs left PROCESSING by a crash or restart are closed as FAILED, so the card never spins forever. */
  @EventListener(ApplicationReadyEvent.class)
  void closeInterrupted() {
    try {
      int n = db.update("update ai_job set status='FAILED',error_code='INTERRUPTED',error_message=?,completed_at=UTC_TIMESTAMP(6) "
        + "where feature_key=? and status='PROCESSING' and started_at < UTC_TIMESTAMP(6) - interval ? second",
        "The estimate was interrupted by a server restart. Run it again.", FEATURE, timeoutSeconds + 60);
      if (n > 0) log.info("Closed {} interrupted deterioration job(s)", n);
    } catch (Exception e) {
      log.warn("Deterioration interrupted-job check failed: {}", e.getMessage());
    }
  }

  // ------------------------------------------------------------- review

  /** Accept or reject a completed estimate. The decision and comment are audited; a later review replaces the status. */
  public Map<String,Object> review(long encounterId, long jobId, long doctor, String decision, String comment) {
    if (!"ACCEPTED".equals(decision) && !"REJECTED".equals(decision)) throw new BadRequest("decision must be ACCEPTED or REJECTED");
    List<Map<String,Object>> rows = db.queryForList("select status from ai_job where id=? and feature_key=? and subject_type=? and subject_id=?",
      jobId, FEATURE, SUBJECT, encounterId);
    if (rows.isEmpty()) throw new NotFound();
    if (!"COMPLETED".equals(rows.get(0).get("status"))) throw new Conflict("Only a completed estimate can be reviewed.");
    String note = comment == null || comment.isBlank() ? null : comment.trim();
    Map<String,Object> detail = new LinkedHashMap<>();
    detail.put("jobId", jobId);
    detail.put("decision", decision);
    detail.put("comment", note);
    tx.executeWithoutResult(s -> {
      db.update("update ai_result set clinician_review_status=? where job_id=?", decision, jobId);
      audit(doctor, "DETERIORATION_RISK_REVIEWED", jobId, detail);
      db.update("insert into encounter_event(encounter_id,organization_id,actor_id,event_type,label,details_json) select id,organization_id,?,?,?,? from encounter where id=?",
        doctor, "CLINICIAN_REVIEWED", "Deterioration risk " + decision.toLowerCase(), Json.write(detail), encounterId);
    });
    return byJob(jobId, true);
  }

  // --------------------------------------------------------------- reads

  private static final String SELECT = "select j.id,j.status,j.model_version,j.error_code,j.error_message,"
    + "date_format(j.requested_at,'%Y-%m-%dT%TZ') as requested_at,date_format(j.completed_at,'%Y-%m-%dT%TZ') as completed_at,"
    + "u.display_name as requested_by_name,r.source_refs,r.result_json,r.clinician_review_status,"
    + "(select a.details_json from audit_event a where a.subject_type='ai_job' and a.subject_id=j.id and a.action='DETERIORATION_RISK_FAILED' order by a.id desc limit 1) as failure_json,"
    + "(select a.details_json from audit_event a where a.subject_type='ai_job' and a.subject_id=j.id and a.action='DETERIORATION_RISK_REVIEWED' order by a.id desc limit 1) as review_json "
    + "from ai_job j left join ai_result r on r.job_id=j.id left join app_user u on u.id=j.requested_by ";

  /** Latest estimate of an encounter, or null. {@code full}: doctor view; otherwise the nurse view (band only). */
  public Map<String,Object> latest(long encounterId, boolean full) {
    List<Map<String,Object>> rows = db.queryForList(SELECT + "where j.feature_key=? and j.subject_type=? and j.subject_id=? order by j.id desc limit 1",
      FEATURE, SUBJECT, encounterId);
    return rows.isEmpty() ? null : view(rows.get(0), full);
  }

  /** Compact series for the risk-over-time chart, oldest first (doctor view, at most 200). */
  public List<Map<String,Object>> history(long encounterId) {
    List<Map<String,Object>> rows = db.queryForList(SELECT + "where j.feature_key=? and j.subject_type=? and j.subject_id=? order by j.id desc limit 200",
      FEATURE, SUBJECT, encounterId);
    List<Map<String,Object>> out = new ArrayList<>(rows.size());
    for (int i = rows.size() - 1; i >= 0; i--) {
      Map<String,Object> v = view(rows.get(i), true);
      Map<String,Object> point = new LinkedHashMap<>();
      for (String k : List.of("jobId", "status", "completedAt", "predictionTime", "calibratedRisk", "riskBand", "completeness", "reviewStatus")) point.put(k, v.get(k));
      out.add(point);
    }
    return out;
  }

  private Map<String,Object> byJob(long jobId, boolean full) {
    return view(db.queryForMap(SELECT + "where j.id=?", jobId), full);
  }

  private Map<String,Object> view(Map<String,Object> row, boolean full) {
    Map<String,Object> v = new LinkedHashMap<>();
    String status = String.valueOf(row.get("status"));
    v.put("jobId", row.get("id"));
    v.put("status", status);
    v.put("completedAt", row.get("completed_at"));
    Map<String,Object> result = parse(row.get("result_json"));
    Map<String,Object> sent = parse(row.get("source_refs"));
    if (status.equals("FAILED")) {
      Map<String,Object> failure = parse(row.get("failure_json"));
      v.put("errorCode", row.get("error_code"));
      v.put("errorMessage", row.get("error_message"));
      v.put("retryable", failure == null ? Boolean.TRUE : failure.getOrDefault("retryable", Boolean.TRUE));
    }
    if (sent != null) {
      v.put("predictionTime", sent.get("prediction_time"));
      if (full) v.put("observationCount", sent.get("observations") instanceof List<?> l ? l.size() : 0);
    }
    if (result != null) {
      v.put("riskBand", result.get("risk_band"));
      v.put("completeness", result.get("completeness"));
      v.put("missingInputs", result.getOrDefault("missing_inputs", List.of()));
      v.put("qualityFlags", result.getOrDefault("quality_flags", List.of()));
      v.put("news2Lite", result.get("news2_lite"));
      if (full) {
        v.put("calibratedRisk", result.get("calibrated_risk"));
        v.put("threshold", result.get("threshold"));
        v.put("thresholdStatus", THRESHOLD_STATUS);
        v.put("horizonHours", result.get("horizon_hours"));
        v.put("topFactors", result.getOrDefault("top_factors", List.of()));
        v.put("hoursOfData", result.get("hours_of_data"));
        v.put("inputHash", result.get("input_hash"));
        v.put("disclaimer", result.get("disclaimer"));
      }
    }
    if (full) {
      v.put("modelVersion", row.get("model_version"));
      v.put("requestedAt", row.get("requested_at"));
      v.put("requestedBy", row.get("requested_by_name"));
      v.put("reviewStatus", row.get("clinician_review_status"));
      Map<String,Object> review = parse(row.get("review_json"));
      v.put("reviewComment", review == null ? null : review.get("comment"));
    }
    return v;
  }

  private static Map<String,Object> parse(Object json) {
    if (json == null) return null;
    try { return MAPPER.readValue(String.valueOf(json), Map.class); } catch (Exception e) { return null; }
  }

  private volatile Map<String,Object> cachedStatus;
  private volatile Instant cachedAt = Instant.EPOCH;

  /** Worker readiness, model version, alarm threshold and the locked set B figures the worker
   *  reads from its pre-registered report. Never exposes the worker URL or token. */
  @SuppressWarnings("unchecked")
  public Map<String,Object> modelStatus() {
    if (cachedStatus != null && cachedAt.isAfter(Instant.now().minusSeconds(15))) return cachedStatus;
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("enabled", enabled);
    String state = "UNAVAILABLE";
    Map<String,Object> ready = Map.of();
    if (enabled) {
      try {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + "/ready")).timeout(Duration.ofSeconds(3)).GET();
        if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) {
          state = "READY";
          ready = MAPPER.readValue(response.body(), Map.class);
        } else if (response.statusCode() == 503) state = "LOADING";
        else if (response.statusCode() == 401 || response.statusCode() == 403) state = "MISCONFIGURED";
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (Exception ignored) { }
    }
    out.put("state", state);
    out.put("modelVersion", ready.get("model_version"));
    out.put("threshold", ready.get("threshold"));
    out.put("thresholdStatus", THRESHOLD_STATUS);
    out.put("evaluation", ready.get("evaluation"));
    out.put("checkedAt", Instant.now().toString());
    out.put("estimates", db.queryForObject("select count(*) from ai_job where feature_key=?", Long.class, FEATURE));
    cachedStatus = out;
    cachedAt = Instant.now();
    return out;
  }
}

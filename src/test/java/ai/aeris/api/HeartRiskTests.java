package ai.aeris.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Cardiac risk estimate against a stub worker that speaks the real contract
 * (docs/engineering/HEART_RISK_WORKER_INTEGRATION.md §3). The stub is a real HTTP
 * server, so the JSON body, token, timeout and error mapping run end to end
 * through the doctor endpoints.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@EnabledIfEnvironmentVariable(named = "AERIS_DOCTOR_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "AERIS_PATIENT_PASSWORD", matches = ".+")
@SuppressWarnings({"rawtypes", "unchecked"})
class HeartRiskTests {
  static final String TOKEN = "stub-heart-token";
  static final ObjectMapper MAPPER = new ObjectMapper();
  /** What the stub answers to /v1/heart-risk/predict. */
  enum Mode { COMPLETED, ABSTAINED, UNPROCESSABLE, UNAUTHORIZED, NOT_READY, SLOW }
  static volatile Mode mode = Mode.COMPLETED;
  static final List<String> requests = new CopyOnWriteArrayList<>();
  static final List<String> authHeaders = new CopyOnWriteArrayList<>();
  static final HttpServer stub;
  static {
    try { stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); }
    catch (IOException e) { throw new IllegalStateException(e); }
    stub.createContext("/ready", ex -> reply(ex, 200, "{\"status\":\"ready\",\"model_version\":\"heart-risk-logreg-v2\",\"profiles\":[\"clinic\",\"intake\"]}"));
    stub.createContext("/v1/heart-risk/predict", ex -> {
      String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      requests.add(body);
      authHeaders.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
      Matcher m = Pattern.compile("\"job_id\":\"(\\d+)\"").matcher(body);
      String job = m.find() ? m.group(1) : "?";
      switch (mode) {
        case UNPROCESSABLE -> reply(ex, 422, "{\"detail\":[{\"type\":\"extra_forbidden\",\"loc\":[\"body\",\"x\"],\"msg\":\"Extra inputs are not permitted\"}]}");
        case UNAUTHORIZED -> reply(ex, 401, "{\"detail\":{\"code\":\"UNAUTHORIZED\",\"message\":\"missing or wrong service token\"}}");
        case NOT_READY -> reply(ex, 503, "{\"detail\":{\"code\":\"NOT_READY\",\"message\":\"model loading\"}}");
        case ABSTAINED -> reply(ex, 200, result(job, "ABSTAINED"));
        case SLOW -> { try { Thread.sleep(2500); } catch (InterruptedException ignored) { } reply(ex, 200, result(job, "COMPLETED")); }
        default -> reply(ex, 200, result(job, "COMPLETED"));
      }
    });
    // Threaded, so the SLOW case never holds up the next test's request.
    stub.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
    stub.start();
  }
  static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "application/json");
    ex.sendResponseHeaders(status, bytes.length);
    ex.getResponseBody().write(bytes);
    ex.close();
  }
  static String result(String job, String status) {
    String head = "{\"api_version\":\"1\",\"job_id\":\"" + job + "\",\"task\":\"heart_disease_risk\",\"latency_ms\":3.1,"
      + "\"intended_use\":\"Advisory estimate for clinician review. Not a diagnosis.\",\"model_version\":\"heart-risk-logreg-v2\","
      + "\"input_sha256\":\"abc\",\"model_files_sha256\":{\"clinic.joblib\":\"x\",\"intake.joblib\":\"y\"},"
      + "\"thresholds\":{\"screening\":0.2,\"confirmatory\":0.45,\"status\":\"pending clinical sign-off\"},\"created_at\":\"2026-11-08T09:00:00+00:00\",";
    if (status.equals("ABSTAINED")) return head + "\"status\":\"ABSTAINED\",\"abstain_reasons\":[\"MISSING_REQUIRED:age\"],\"probability\":null,\"profile\":null,"
      + "\"contributions\":[],\"imputed_inputs\":[],\"ignored_inputs\":[],\"caveats\":[\"c1\"]}";
    return head + "\"status\":\"COMPLETED\",\"abstain_reasons\":[],\"profile\":\"intake\",\"profile_reason\":\"exercise-test inputs missing\","
      + "\"probability\":0.1635,\"above_screening_threshold\":false,\"above_confirmatory_threshold\":false,\"baseline_log_odds\":0.23,"
      + "\"contributions\":[{\"input\":\"sex\",\"value\":\"female\",\"imputed\":false,\"log_odds\":-1.19,\"direction\":\"lowers\"},"
      + "{\"input\":\"resting_bp_mmhg\",\"value\":null,\"imputed\":true,\"log_odds\":-0.01,\"direction\":\"lowers\"}],"
      + "\"imputed_inputs\":[\"resting_bp_mmhg\"],\"ignored_inputs\":[],\"caveats\":[\"c1\",\"c2\"]}";
  }

  @DynamicPropertySource
  static void worker(DynamicPropertyRegistry registry) {
    registry.add("aeris.heart-worker.url", () -> "http://127.0.0.1:" + stub.getAddress().getPort());
    registry.add("aeris.heart-worker.token", () -> TOKEN);
    registry.add("aeris.heart-worker.timeout-seconds", () -> "1");
    registry.add("aeris.audio-worker.recover-on-start", () -> "false");
  }
  @AfterAll static void stopStub() { stub.stop(0); }

  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach void reset() { mode = Mode.COMPLETED; requests.clear(); authHeaders.clear(); }

  // ---------------- helpers ----------------
  private HttpHeaders bearer(String token) {
    HttpHeaders h = new HttpHeaders();
    h.set("Authorization", "Bearer " + token);
    h.setContentType(MediaType.APPLICATION_JSON);
    return h;
  }
  private String login(String email, String password) {
    ResponseEntity<Map> r = rest.postForEntity("/api/v1/auth/login", Map.of("email", email, "password", password), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode(), "login " + email);
    return (String) r.getBody().get("accessToken");
  }
  private String doctor() { return login("doctor@aeris.test", System.getenv("AERIS_DOCTOR_PASSWORD")); }
  private String patient() { return login("patient@aeris.test", System.getenv("AERIS_PATIENT_PASSWORD")); }
  private long encounter(String token) {
    long patient = jdbc.queryForObject("select id from app_user where email='patient@aeris.test'", Long.class);
    ResponseEntity<Map> r = rest.exchange("/api/v1/doctor/me/encounters", HttpMethod.POST,
      new HttpEntity<>(Map.of("patientId", patient, "chiefComplaint", "QA cardiac risk — synthetic", "visitType", "FOLLOW_UP"), bearer(token)), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    return ((Number) r.getBody().get("id")).longValue();
  }
  /** Intake-model inputs with blanks left as null, as the form sends them. */
  private static Map<String,Object> inputs() {
    Map<String,Object> m = new LinkedHashMap<>();
    m.put("age", 61); m.put("sex", "female"); m.put("chest_pain_type", "non_anginal");
    m.put("resting_bp_mmhg", null); m.put("cholesterol_mg_dl", 201.084); m.put("fasting_blood_sugar_over_120", null);
    m.put("resting_ecg", "normal"); m.put("max_heart_rate_bpm", null); m.put("st_depression_mm", null);
    m.put("st_slope", null); m.put("exercise_angina", null);
    return m;
  }
  private ResponseEntity<Map> assess(String token, long enc, Object body) {
    return rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/heart-risk", HttpMethod.POST, new HttpEntity<>(body, bearer(token)), Map.class);
  }
  private long jobs(long enc) {
    return jdbc.queryForObject("select count(*) from ai_job where feature_key='heart_risk' and subject_type='encounter' and subject_id=?", Long.class, enc);
  }
  private Map<String,Object> job(long id) { return jdbc.queryForMap("select * from ai_job where id=?", id); }
  private long audits(long job, String action) {
    return jdbc.queryForObject("select count(*) from audit_event where subject_type='ai_job' and subject_id=? and action=?", Long.class, job, action);
  }
  private static long id(ResponseEntity<Map> r) { return ((Number) r.getBody().get("jobId")).longValue(); }

  // ---------------- worker states ----------------
  @Test void completedStoresExactInputsFullResultAndAudit() throws Exception {
    String doctor = doctor();
    long enc = encounter(doctor);
    ResponseEntity<Map> r = assess(doctor, enc, inputs());
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    assertEquals("COMPLETED", r.getBody().get("status"));
    assertEquals(0.1635, ((Number) r.getBody().get("probability")).doubleValue(), 1e-9);
    assertEquals("intake", r.getBody().get("profile"));
    assertEquals(List.of("resting_bp_mmhg"), r.getBody().get("imputedInputs"));
    assertNotNull(r.getBody().get("contributions"));
    long job = id(r);

    // Exactly what the stub received: the eleven fields with nulls kept, plus the job id; nothing identifying.
    assertEquals(1, requests.size());
    Map<String,Object> sent = MAPPER.readValue(requests.get(0), Map.class);
    Map<String,Object> expected = new HashMap<>(inputs());
    expected.put("job_id", String.valueOf(job));
    assertEquals(expected, sent);
    assertTrue(sent.containsKey("resting_bp_mmhg") && sent.get("resting_bp_mmhg") == null, "blank fields are sent as null, never a default");
    assertFalse(requests.get(0).contains("patient@aeris.test") || requests.get(0).contains("QA cardiac"), "no identifiers or free text");
    assertEquals("Bearer " + TOKEN, authHeaders.get(0));

    Map<String,Object> row = job(job);
    assertEquals("COMPLETED", row.get("status"));
    assertEquals("heart-risk-logreg-v2", row.get("model_version"));
    assertEquals("encounter", row.get("subject_type"));
    assertEquals(enc, ((Number) row.get("subject_id")).longValue());
    Map<String,Object> stored = jdbc.queryForMap("select source_refs,result_json from ai_result where job_id=?", job);
    assertEquals(sent, MAPPER.readValue(String.valueOf(stored.get("source_refs")), Map.class), "ai_result.source_refs holds the exact JSON sent");
    Map<String,Object> result = MAPPER.readValue(String.valueOf(stored.get("result_json")), Map.class);
    assertEquals("intake", result.get("profile"));
    assertEquals("abc", result.get("input_sha256"), "full worker response kept");
    assertEquals(1, audits(job, "HEART_RISK_ASSESSED"));

    // GET latest returns it with the inputs used; a second run is a new row, the first stays.
    ResponseEntity<Map> latest = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/heart-risk", HttpMethod.GET, new HttpEntity<>(bearer(doctor)), Map.class);
    assertEquals(HttpStatus.OK, latest.getStatusCode());
    assertEquals(job, id(latest));
    assertEquals(201.084, ((Number) ((Map) latest.getBody().get("inputs")).get("cholesterol_mg_dl")).doubleValue(), 1e-9);
    long second = id(assess(doctor, enc, inputs()));
    assertNotEquals(job, second);
    assertEquals(2, jobs(enc));
    assertEquals("COMPLETED", job(job).get("status"));
    ResponseEntity<List> history = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/heart-risk/history", HttpMethod.GET, new HttpEntity<>(bearer(doctor)), List.class);
    assertEquals(2, history.getBody().size());
    assertEquals(second, ((Number) ((Map) history.getBody().get(0)).get("jobId")).longValue());
  }

  @Test void abstainedIsStoredWithReasons() {
    String doctor = doctor();
    long enc = encounter(doctor);
    mode = Mode.ABSTAINED;
    Map<String,Object> body = inputs();
    body.put("age", null);
    ResponseEntity<Map> r = assess(doctor, enc, body);
    assertEquals("ABSTAINED", r.getBody().get("status"));
    assertEquals(List.of("MISSING_REQUIRED:age"), r.getBody().get("abstainReasons"));
    assertNull(r.getBody().get("probability"));
    long job = id(r);
    assertEquals("ABSTAINED", job(job).get("status"));
    assertEquals(1L, jdbc.queryForObject("select count(*) from ai_result where job_id=?", Long.class, job));
    assertEquals(1, audits(job, "HEART_RISK_ASSESSED"));
  }

  @Test void unprocessableIsAMappingFailureNotRetryable() {
    String doctor = doctor();
    long enc = encounter(doctor);
    mode = Mode.UNPROCESSABLE;
    ResponseEntity<Map> r = assess(doctor, enc, inputs());
    assertEquals(HttpStatus.OK, r.getStatusCode());
    assertEquals("FAILED", r.getBody().get("status"));
    assertEquals("MAPPING_ERROR", r.getBody().get("errorCode"));
    assertEquals(false, r.getBody().get("retryable"));
    long job = id(r);
    assertEquals("MAPPING_ERROR", job(job).get("error_code"));
    assertEquals(0L, jdbc.queryForObject("select count(*) from ai_result where job_id=?", Long.class, job), "no result row for a failure");
    assertEquals(1, audits(job, "HEART_RISK_FAILED"));
  }

  @Test void unauthorizedIsAConfigurationFailure() {
    String doctor = doctor();
    long enc = encounter(doctor);
    mode = Mode.UNAUTHORIZED;
    ResponseEntity<Map> r = assess(doctor, enc, inputs());
    assertEquals("FAILED", r.getBody().get("status"));
    assertEquals("WORKER_AUTH", r.getBody().get("errorCode"));
    assertEquals(false, r.getBody().get("retryable"));
    assertEquals(1, audits(id(r), "HEART_RISK_FAILED"));
  }

  @Test void notReadyIsUnavailableAndRetryWorks() {
    String doctor = doctor();
    long enc = encounter(doctor);
    mode = Mode.NOT_READY;
    ResponseEntity<Map> r = assess(doctor, enc, inputs());
    assertEquals("FAILED", r.getBody().get("status"));
    assertEquals("WORKER_UNAVAILABLE", r.getBody().get("errorCode"));
    assertEquals(true, r.getBody().get("retryable"));
    long failed = id(r);
    assertEquals(1, audits(failed, "HEART_RISK_FAILED"));
    // The failed attempt keeps its inputs for the retry; the retry is a new row.
    ResponseEntity<Map> latest = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/heart-risk", HttpMethod.GET, new HttpEntity<>(bearer(doctor)), Map.class);
    assertEquals("non_anginal", ((Map) latest.getBody().get("inputs")).get("chest_pain_type"));
    mode = Mode.COMPLETED;
    ResponseEntity<Map> retry = assess(doctor, enc, inputs());
    assertEquals("COMPLETED", retry.getBody().get("status"));
    assertEquals("FAILED", job(failed).get("status"), "the failed attempt is kept");
  }

  @Test void timeoutIsUnavailable() {
    String doctor = doctor();
    long enc = encounter(doctor);
    mode = Mode.SLOW;
    long started = System.currentTimeMillis();
    ResponseEntity<Map> r = assess(doctor, enc, inputs());
    assertTrue(System.currentTimeMillis() - started < 2400, "the request does not wait for a slow worker");
    assertEquals("FAILED", r.getBody().get("status"));
    assertEquals("WORKER_UNAVAILABLE", r.getBody().get("errorCode"));
    assertEquals(true, r.getBody().get("retryable"));
    assertEquals(1, audits(id(r), "HEART_RISK_FAILED"));
  }

  // ---------------- validation and access ----------------
  @Test void badInputIsRefusedBeforeAnyJob() {
    String doctor = doctor();
    long enc = encounter(doctor);
    Map<String,Object> unknown = inputs();
    unknown.put("patient_name", "x");
    assertEquals(HttpStatus.BAD_REQUEST, assess(doctor, enc, unknown).getStatusCode());
    Map<String,Object> wrongEnum = inputs();
    wrongEnum.put("sex", "m");
    assertEquals(HttpStatus.BAD_REQUEST, assess(doctor, enc, wrongEnum).getStatusCode());
    Map<String,Object> wrongType = inputs();
    wrongType.put("age", "61");
    assertEquals(HttpStatus.BAD_REQUEST, assess(doctor, enc, wrongType).getStatusCode());
    assertEquals(0, jobs(enc));
    assertTrue(requests.isEmpty());
  }

  @Test void patientIsForbiddenAndNoLatestIs404() {
    String doctor = doctor();
    long enc = encounter(doctor);
    assertEquals(HttpStatus.NOT_FOUND, rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/heart-risk", HttpMethod.GET, new HttpEntity<>(bearer(doctor)), Map.class).getStatusCode());
    String patient = patient();
    assertEquals(HttpStatus.FORBIDDEN, assess(patient, enc, inputs()).getStatusCode());
    assertEquals(HttpStatus.FORBIDDEN, rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/heart-risk", HttpMethod.GET, new HttpEntity<>(bearer(patient)), Map.class).getStatusCode());
    assertEquals(HttpStatus.FORBIDDEN, rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/heart-risk/history", HttpMethod.GET, new HttpEntity<>(bearer(patient)), Map.class).getStatusCode());
    assertEquals(HttpStatus.FORBIDDEN, rest.exchange("/api/v1/nurse/me/encounters/" + enc + "/heart-risk", HttpMethod.GET, new HttpEntity<>(bearer(patient)), Map.class).getStatusCode());
    assertEquals(0, jobs(enc));
    assertTrue(requests.isEmpty());
  }

  @Test void modelStatusReadsWorkerAndManifest() {
    ResponseEntity<Map> r = rest.exchange("/api/v1/doctor/me/heart-risk/model", HttpMethod.GET, new HttpEntity<>(bearer(doctor())), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    assertEquals("READY", r.getBody().get("state"));
    assertEquals("heart-risk-logreg-v2", r.getBody().get("modelVersion"));
    assertFalse(String.valueOf(r.getBody()).contains(TOKEN));
  }
}

package ai.aeris.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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
 * Deterioration early-warning module against a stub worker speaking the real contract of
 * Aeris_ProjetFed_AI_Deterioration (POST /v1/deterioration/predict). The stub is a real HTTP
 * server, so the request the API builds, the token and the error mapping run end to end.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@EnabledIfEnvironmentVariable(named = "AERIS_DOCTOR_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "AERIS_PATIENT_PASSWORD", matches = ".+")
@SuppressWarnings({"rawtypes", "unchecked"})
class DeteriorationRiskTests {
  static final String TOKEN = "stub-deterioration-token";
  static final ObjectMapper MAPPER = new ObjectMapper();
  enum Mode { COMPLETED, NOT_READY }
  static volatile Mode mode = Mode.COMPLETED;
  static final List<String> requests = new CopyOnWriteArrayList<>();
  static final List<String> authHeaders = new CopyOnWriteArrayList<>();
  static final HttpServer stub;
  static {
    try { stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); }
    catch (IOException e) { throw new IllegalStateException(e); }
    stub.createContext("/v1/deterioration/predict", ex -> {
      String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      requests.add(body);
      authHeaders.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
      Matcher m = Pattern.compile("\"job_id\":\"(\\d+)\"").matcher(body);
      String job = m.find() ? m.group(1) : "?";
      if (mode == Mode.NOT_READY) { reply(ex, 503, "{\"detail\":\"model not ready\"}"); return; }
      reply(ex, 200, "{\"job_id\":\"" + job + "\",\"task\":\"DETERIORATION_6H\",\"status\":\"COMPLETED\","
        + "\"model_version\":\"deterioration-lgbm-full-final_v1\",\"completeness\":\"FULL\",\"calibrated_risk\":0.0979,"
        + "\"risk_band\":\"high\",\"threshold\":0.0499,\"horizon_hours\":6,\"top_factors\":[{\"feature\":\"Temp__last\","
        + "\"label\":\"Temperature, latest value\",\"value\":38.8,\"direction\":\"raises risk\",\"contribution\":0.46}],"
        + "\"missing_inputs\":[\"BUN\"],\"quality_flags\":[],\"news2_lite\":12,\"hours_of_data\":3,\"input_hash\":\"abc\","
        + "\"disclaimer\":\"Decision support only. Not a diagnosis.\"}");
    });
    stub.createContext("/ready", ex -> reply(ex, 200, "{\"status\":\"READY\",\"model_version\":\"deterioration-lgbm-full-final_v1\","
      + "\"threshold\":0.0499,\"evaluation\":{\"model\":{\"auroc\":0.7704},\"news2_lite\":{\"auroc\":0.6936}},\"catalog\":[]}"));
    stub.start();
  }
  static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "application/json");
    ex.sendResponseHeaders(status, bytes.length);
    ex.getResponseBody().write(bytes);
    ex.close();
  }

  @DynamicPropertySource
  static void worker(DynamicPropertyRegistry registry) {
    registry.add("aeris.deterioration-worker.url", () -> "http://127.0.0.1:" + stub.getAddress().getPort());
    registry.add("aeris.deterioration-worker.token", () -> TOKEN);
    registry.add("aeris.deterioration-worker.timeout-seconds", () -> "2");
    registry.add("aeris.audio-worker.recover-on-start", () -> "false");
  }
  @AfterAll static void stopStub() { stub.stop(0); }

  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;
  private Object originalSex;
  private long patient;

  @BeforeEach void reset() {
    mode = Mode.COMPLETED; requests.clear(); authHeaders.clear();
    patient = jdbc.queryForObject("select id from app_user where email='patient@aeris.test'", Long.class);
    originalSex = jdbc.queryForObject("select sex from patient_profile where user_id=?", Object.class, patient);
  }
  /** The demo patient's sex is shared fixture data: put it back. */
  @AfterEach void restoreSex() { jdbc.update("update patient_profile set sex=? where user_id=?", originalSex, patient); }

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
  private String patientToken() { return login("patient@aeris.test", System.getenv("AERIS_PATIENT_PASSWORD")); }
  private String nurse() {
    String pw = System.getenv("AERIS_NURSE_PASSWORD");
    return login("nurse@aeris.test", pw == null || pw.isBlank() ? System.getenv("AERIS_DOCTOR_PASSWORD") : pw);
  }
  private long encounter(String token) {
    ResponseEntity<Map> r = rest.exchange("/api/v1/doctor/me/encounters", HttpMethod.POST,
      new HttpEntity<>(Map.of("patientId", patient, "chiefComplaint", "QA deterioration — synthetic", "visitType", "EMERGENCY"), bearer(token)), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    return ((Number) r.getBody().get("id")).longValue();
  }
  private static String ago(int minutes) { return Instant.now().minus(minutes, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS).toString(); }
  private static Map<String,Object> batch(boolean updateRisk, double lactate) {
    return Map.of(
      "vitals", List.of(Map.of("type", "HEART_RATE", "value", 118), Map.of("type", "SPO2", "value", 92), Map.of("type", "RESP_RATE", "value", 28),
        Map.of("type", "TEMPERATURE", "value", 38.8), Map.of("type", "BP_SYSTOLIC", "value", 104), Map.of("type", "BP_DIASTOLIC", "value", 61),
        Map.of("type", "MAP", "value", 75)),
      "vitalsAt", ago(60),
      "labs", List.of(Map.of("type", "LACTATE", "value", lactate), Map.of("type", "WBC", "value", 14.2)),
      "labsAt", ago(90),
      "updateRisk", updateRisk);
  }
  private ResponseEntity<Map> post(String path, String token, Object body) {
    return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, bearer(token)), Map.class);
  }
  private long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }

  // ---------------- tests ----------------
  @Test void measurementsAreSavedAndTheEstimateIsBuiltFromThem() throws Exception {
    String doctor = doctor();
    long enc = encounter(doctor);
    assertEquals(HttpStatus.OK, rest.exchange("/api/v1/doctor/me/patients/" + patient + "/sex", HttpMethod.PATCH,
      new HttpEntity<>(Map.of("sex", "FEMALE"), bearer(doctor)), Map.class).getStatusCode());

    ResponseEntity<Map> r = post("/api/v1/doctor/me/encounters/" + enc + "/measurements", doctor, batch(true, 2.8));
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    assertEquals(7, ((List<?>) r.getBody().get("vitalIds")).size());
    assertEquals(2, ((List<?>) r.getBody().get("labIds")).size());
    Map<String,Object> risk = (Map<String,Object>) r.getBody().get("risk");
    assertEquals("COMPLETED", risk.get("status"));
    assertEquals(0.0979, ((Number) risk.get("calibratedRisk")).doubleValue(), 1e-9);
    assertEquals("pending clinical sign-off", risk.get("thresholdStatus"));
    assertEquals("high", risk.get("riskBand"));
    assertFalse(((List<?>) risk.get("topFactors")).isEmpty());

    // What left the API: values, times, age and sex only; the worker token; nothing identifying.
    assertEquals(1, requests.size());
    assertEquals("Bearer " + TOKEN, authHeaders.get(0));
    Map<String,Object> sent = MAPPER.readValue(requests.get(0), Map.class);
    assertEquals("female", sent.get("sex"));
    assertTrue(sent.get("age") instanceof Number);
    assertNotNull(sent.get("admitted_at"));
    List<Map<String,Object>> obs = (List<Map<String,Object>>) sent.get("observations");
    assertEquals(Set.of("HEART_RATE", "SPO2", "RESP_RATE", "TEMPERATURE", "BP_SYSTOLIC", "BP_DIASTOLIC", "MAP", "LACTATE", "WBC"),
      obs.stream().map(o -> (String) o.get("type")).collect(Collectors.toSet()));
    assertEquals(Set.of("job_id", "task", "age", "sex", "admitted_at", "prediction_time", "observations"), sent.keySet());
    assertFalse(requests.get(0).contains("Maya") || requests.get(0).contains("@aeris"));

    assertEquals(2, count("select count(*) from lab_result where encounter_id=?", enc));
    assertEquals(2, count("select count(*) from audit_event a join lab_result l on a.subject_id=l.id where a.subject_type='lab_result' and l.encounter_id=?", enc));
    assertEquals(1, count("select count(*) from audit_event where subject_type='ai_job' and action='DETERIORATION_RISK_ASSESSED' and subject_id=?", risk.get("jobId")));
  }

  @Test void modelStatusReportsReadinessAndLockedFiguresToDoctorsOnly() {
    ResponseEntity<Map> r = rest.exchange("/api/v1/doctor/me/deterioration/model", HttpMethod.GET, new HttpEntity<>(bearer(doctor())), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    assertEquals("READY", r.getBody().get("state"));
    assertEquals("deterioration-lgbm-full-final_v1", r.getBody().get("modelVersion"));
    assertTrue(String.valueOf(r.getBody().get("evaluation")).contains("0.7704"));
    assertEquals("pending clinical sign-off", r.getBody().get("thresholdStatus"));
    assertFalse(String.valueOf(r.getBody()).contains("127.0.0.1"), "the worker URL never leaks");
    assertEquals(HttpStatus.FORBIDDEN, rest.exchange("/api/v1/doctor/me/deterioration/model", HttpMethod.GET,
      new HttpEntity<>(bearer(nurse())), Map.class).getStatusCode());
  }

  @Test void theDoctorIsAlertedOnceWhenTheRiskBecomesHigh() {
    String doctor = doctor();
    long enc = encounter(doctor);
    long doctorId = jdbc.queryForObject("select id from app_user where email='doctor@aeris.test'", Long.class);
    String like = "%encounter #" + enc + ")%";
    assertEquals(HttpStatus.OK, post("/api/v1/doctor/me/encounters/" + enc + "/measurements", doctor, batch(true, 2.8)).getStatusCode());
    assertEquals(1, count("select count(*) from notification where recipient_id=? and kind='DETERIORATION_ALERT' and body like ?", doctorId, like));
    assertEquals(1, count("select count(*) from encounter_event where encounter_id=? and event_type='DETERIORATION_ALERT'", enc));
    // still high: no second alert
    assertEquals(HttpStatus.OK, post("/api/v1/doctor/me/encounters/" + enc + "/measurements", doctor, batch(true, 3.1)).getStatusCode());
    assertEquals(1, count("select count(*) from notification where recipient_id=? and kind='DETERIORATION_ALERT' and body like ?", doctorId, like));
  }

  @Test void oneImpossibleValueBlocksTheWholeSave() {
    String doctor = doctor();
    long enc = encounter(doctor);
    ResponseEntity<Map> r = post("/api/v1/doctor/me/encounters/" + enc + "/measurements", doctor, batch(true, 35));
    assertEquals(HttpStatus.BAD_REQUEST, r.getStatusCode());
    assertTrue(String.valueOf(r.getBody()).contains("Lactate must be between 0.1 and 30 mmol/L"), String.valueOf(r.getBody()));
    assertEquals(0, count("select count(*) from vital_observation where encounter_id=?", enc));
    assertEquals(0, count("select count(*) from lab_result where encounter_id=?", enc));
    assertTrue(requests.isEmpty());
  }

  @Test void nurseRecordsMeasurementsAndSeesTheBandOnly() {
    String doctor = doctor();
    long enc = encounter(doctor);
    String nurse = nurse();
    ResponseEntity<Map> r = post("/api/v1/nurse/me/encounters/" + enc + "/measurements", nurse, batch(true, 2.8));
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    Map<String,Object> risk = (Map<String,Object>) r.getBody().get("risk");
    assertEquals("high", risk.get("riskBand"));
    assertFalse(risk.containsKey("calibratedRisk"));
    assertFalse(risk.containsKey("topFactors"));
    ResponseEntity<Map> latest = rest.exchange("/api/v1/nurse/me/encounters/" + enc + "/deterioration-risk", HttpMethod.GET, new HttpEntity<>(bearer(nurse)), Map.class);
    assertEquals(HttpStatus.OK, latest.getStatusCode());
    assertFalse(latest.getBody().containsKey("calibratedRisk"));
    // ...while the doctor sees the probability of the same estimate
    ResponseEntity<Map> full = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/deterioration-risk", HttpMethod.GET, new HttpEntity<>(bearer(doctor)), Map.class);
    assertEquals(0.0979, ((Number) full.getBody().get("calibratedRisk")).doubleValue(), 1e-9);
  }

  @Test void withoutMeasurementsTheApiAbstainsWithoutCallingTheWorker() {
    String doctor = doctor();
    long enc = encounter(doctor);
    ResponseEntity<Map> r = post("/api/v1/doctor/me/encounters/" + enc + "/deterioration-risk", doctor, null);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    assertEquals("ABSTAINED", r.getBody().get("status"));
    assertEquals(List.of("HEART_RATE", "SPO2", "RESP_RATE", "BP_SYSTOLIC"), r.getBody().get("missingInputs"));
    assertTrue(requests.isEmpty());
  }

  @Test void workerDownGivesARetryableFailure() {
    String doctor = doctor();
    long enc = encounter(doctor);
    assertEquals(HttpStatus.OK, post("/api/v1/doctor/me/encounters/" + enc + "/measurements", doctor, batch(false, 2.8)).getStatusCode());
    mode = Mode.NOT_READY;
    ResponseEntity<Map> r = post("/api/v1/doctor/me/encounters/" + enc + "/deterioration-risk", doctor, null);
    assertEquals("FAILED", r.getBody().get("status"));
    assertEquals("WORKER_UNAVAILABLE", r.getBody().get("errorCode"));
    assertEquals(Boolean.TRUE, r.getBody().get("retryable"));
  }

  @Test void reviewIsStoredAndHistoryFeedsTheChart() {
    String doctor = doctor();
    long enc = encounter(doctor);
    long job = ((Number) ((Map<String,Object>) post("/api/v1/doctor/me/encounters/" + enc + "/measurements", doctor, batch(true, 2.8))
      .getBody().get("risk")).get("jobId")).longValue();
    ResponseEntity<Map> rev = post("/api/v1/doctor/me/encounters/" + enc + "/deterioration-risk/" + job + "/review", doctor,
      Map.of("decision", "accepted", "comment", "Sepsis bundle started"));
    assertEquals(HttpStatus.OK, rev.getStatusCode(), String.valueOf(rev.getBody()));
    assertEquals("ACCEPTED", rev.getBody().get("reviewStatus"));
    assertEquals("Sepsis bundle started", rev.getBody().get("reviewComment"));
    post("/api/v1/doctor/me/encounters/" + enc + "/deterioration-risk", doctor, null);
    ResponseEntity<List> hist = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/deterioration-risk/history", HttpMethod.GET, new HttpEntity<>(bearer(doctor)), List.class);
    assertEquals(2, hist.getBody().size());
    assertEquals(job, ((Number) ((Map<String,Object>) hist.getBody().get(0)).get("jobId")).longValue(), "oldest first");
  }

  @Test void rolesAndValidationAreEnforced() {
    String doctor = doctor();
    long enc = encounter(doctor);
    assertEquals(HttpStatus.FORBIDDEN, post("/api/v1/doctor/me/encounters/" + enc + "/deterioration-risk", patientToken(), null).getStatusCode());
    assertEquals(HttpStatus.FORBIDDEN, post("/api/v1/doctor/me/encounters/" + enc + "/deterioration-risk", nurse(), null).getStatusCode());
    assertEquals(HttpStatus.NOT_FOUND, rest.exchange("/api/v1/doctor/me/encounters/999999999/deterioration-risk", HttpMethod.GET,
      new HttpEntity<>(bearer(doctor)), Map.class).getStatusCode());
    assertEquals(HttpStatus.BAD_REQUEST, rest.exchange("/api/v1/doctor/me/patients/" + patient + "/sex", HttpMethod.PATCH,
      new HttpEntity<>(Map.of("sex", "OTHER"), bearer(doctor)), Map.class).getStatusCode());
    ResponseEntity<Map> inputs = rest.exchange("/api/v1/nurse/me/deterioration/inputs", HttpMethod.GET, new HttpEntity<>(bearer(nurse())), Map.class);
    assertEquals(7, ((List<?>) inputs.getBody().get("vitals")).size());
    assertEquals(13, ((List<?>) inputs.getBody().get("labs")).size());
  }
}

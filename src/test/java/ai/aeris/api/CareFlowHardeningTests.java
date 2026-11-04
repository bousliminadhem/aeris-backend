package ai.aeris.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for the 3 Nov 2026 platform audit and the care-messaging,
 * worklist, timeline and visit-explainer features. Each test is independent:
 * it creates throwaway accounts or encounters instead of relying on order.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@EnabledIfEnvironmentVariable(named = "AERIS_DOCTOR_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "AERIS_PATIENT_PASSWORD", matches = ".+")
@SuppressWarnings({"rawtypes", "unchecked"})
class CareFlowHardeningTests {
  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;

  // ---------------- helpers ----------------

  private HttpHeaders bearer(String token) {
    HttpHeaders h = new HttpHeaders();
    if (token != null) h.set("Authorization", "Bearer " + token);
    h.setContentType(MediaType.APPLICATION_JSON);
    return h;
  }
  private Map<String, Object> loginBody(String email, String password) {
    ResponseEntity<Map> r = rest.postForEntity("/api/v1/auth/login", Map.of("email", email, "password", password), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode(), "login " + email);
    return r.getBody();
  }
  private String token(String email, String envKey) { return (String) loginBody(email, System.getenv(envKey)).get("accessToken"); }
  private String nurseToken() {
    String pw = System.getenv("AERIS_NURSE_PASSWORD");
    return (String) loginBody("nurse@aeris.test", pw == null || pw.isBlank() ? System.getenv("AERIS_DOCTOR_PASSWORD") : pw).get("accessToken");
  }
  private ResponseEntity<Map> call(HttpMethod method, String path, String token, Object body) {
    return rest.exchange(path, method, new HttpEntity<>(body, bearer(token)), Map.class);
  }
  private ResponseEntity<List> list(String path, String token) {
    return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(bearer(token)), List.class);
  }
  private static String suffix() { return Long.toString(System.nanoTime(), 36); }
  /** Registers a throwaway patient and returns the login payload (tokens + user). */
  private Map<String, Object> throwawayPatient(String password) {
    String email = "qa.hard." + suffix() + "@aeris.test";
    ResponseEntity<Map> r = rest.postForEntity("/api/v1/auth/register", Map.of("email", email, "displayName", "QA Hardening", "password", password), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    Map<String, Object> out = new HashMap<>(r.getBody());
    out.put("email", email);
    return out;
  }
  private long doctorId() { return jdbc.queryForObject("select id from app_user where email='doctor@aeris.test'", Long.class); }
  private long patientId() { return jdbc.queryForObject("select id from app_user where email='patient@aeris.test'", Long.class); }
  private long openEncounter(String doctorToken) {
    ResponseEntity<Map> created = call(HttpMethod.POST, "/api/v1/doctor/me/encounters", doctorToken,
      Map.of("patientId", patientId(), "chiefComplaint", "QA hardening check — synthetic", "visitType", "FOLLOW_UP"));
    assertEquals(HttpStatus.OK, created.getStatusCode());
    return ((Number) created.getBody().get("id")).longValue();
  }
  private long version(String doctorToken, long encounter) {
    return ((Number) call(HttpMethod.GET, "/api/v1/doctor/me/encounters/" + encounter, doctorToken, null).getBody().get("version")).longValue();
  }

  // ---------------- authentication ----------------

  @Test
  void changePasswordIsReachableAndEndsOtherSessions() {
    String start = "Start-" + suffix() + "#aA1";
    Map<String, Object> account = throwawayPatient(start);
    String access = (String) account.get("accessToken");
    String refresh = (String) account.get("refreshToken");
    ResponseEntity<Map> wrong = call(HttpMethod.POST, "/api/v1/account/password", access, Map.of("currentPassword", "Wrong-pass-123!", "newPassword", "Next-" + suffix() + "#aA1"));
    assertEquals(HttpStatus.UNAUTHORIZED, wrong.getStatusCode(), "route is reachable; wrong current password is refused");
    ResponseEntity<Map> ok = call(HttpMethod.POST, "/api/v1/account/password", access, Map.of("currentPassword", start, "newPassword", "Next-" + suffix() + "#aA1"));
    assertTrue(ok.getStatusCode().is2xxSuccessful());
    ResponseEntity<Map> refreshed = call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", refresh));
    assertEquals(HttpStatus.UNAUTHORIZED, refreshed.getStatusCode(), "refresh tokens die with the old password");
  }

  @Test
  void passwordResetRevokesRefreshSessions() {
    Map<String, Object> account = throwawayPatient("Start-" + suffix() + "#aA1");
    String email = (String) account.get("email");
    String refresh = (String) account.get("refreshToken");
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/account/password-reset", null, Map.of("email", email)).getStatusCode());
    String body = jdbc.queryForObject("select body from dev_outbox where recipient=? order by id desc limit 1", String.class, email);
    java.util.regex.Matcher code = java.util.regex.Pattern.compile("\\b[0-9a-f]{96}\\b").matcher(body);
    assertTrue(code.find());
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/account/password-confirm", null,
      Map.of("email", email, "token", code.group(), "newPassword", "Reset-" + suffix() + "#aA1")).getStatusCode());
    assertEquals(HttpStatus.UNAUTHORIZED, call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", refresh)).getStatusCode());
  }

  @Test
  void refreshTokenReuseRevokesEverySession() {
    String password = "Start-" + suffix() + "#aA1";
    Map<String, Object> account = throwawayPatient(password);
    String first = (String) account.get("refreshToken");
    String other = (String) loginBody((String) account.get("email"), password).get("refreshToken");
    ResponseEntity<Map> rotated = call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", first));
    assertEquals(HttpStatus.OK, rotated.getStatusCode());
    assertEquals(HttpStatus.UNAUTHORIZED, call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", first)).getStatusCode(), "reuse is refused");
    assertEquals(HttpStatus.UNAUTHORIZED, call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", other)).getStatusCode(), "reuse ends the other sessions too");
    assertEquals(HttpStatus.UNAUTHORIZED, call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", (String) rotated.getBody().get("refreshToken"))).getStatusCode());
  }

  // ---------------- nursing ----------------

  @Test
  void nurseIntakeUsesTreatingDoctorAndChartHidesDecisions() {
    String nurse = nurseToken();
    List<Map<String, Object>> queue = list("/api/v1/nurse/me/encounters", nurse).getBody();
    assertNotNull(queue);
    assertFalse(queue.isEmpty(), "nurse has an assigned patient");
    long patient = ((Number) queue.get(0).get("patient_id")).longValue();
    ResponseEntity<Map> intake = call(HttpMethod.POST, "/api/v1/nurse/me/encounters", nurse,
      Map.of("patientId", patient, "visitType", "EMERGENCY", "chiefComplaint", "QA nurse intake — synthetic"));
    assertEquals(HttpStatus.OK, intake.getStatusCode(), "intake no longer fails on the doctor FK");
    long encounter = ((Number) intake.getBody().get("id")).longValue();
    String role = jdbc.queryForObject("select u.role from encounter e join app_user u on u.id=e.doctor_id where e.id=?", String.class, encounter);
    assertEquals("DOCTOR", role);
    Map<String, Object> chart = call(HttpMethod.GET, "/api/v1/nurse/me/encounters/" + encounter, nurse, null).getBody();
    assertFalse(chart.containsKey("notes") || chart.containsKey("diagnoses") || chart.containsKey("prescriptions"), "nurse chart omits clinician decisions");
    assertTrue(chart.containsKey("vitals"));
  }

  // ---------------- encounters ----------------

  @Test
  void encounterVersionConflictsAndClosedEncountersAreReadOnly() {
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    long encounter = openEncounter(doctor);
    long v = version(doctor, encounter);
    assertEquals(HttpStatus.OK, call(HttpMethod.PATCH, "/api/v1/doctor/me/encounters/" + encounter, doctor, Map.of("status", "REVIEWING", "version", v)).getStatusCode());
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.PATCH, "/api/v1/doctor/me/encounters/" + encounter, doctor, Map.of("planText", "stale edit", "version", v)).getStatusCode(), "stale version is refused");
    assertEquals(HttpStatus.OK, call(HttpMethod.PATCH, "/api/v1/doctor/me/encounters/" + encounter, doctor, Map.of("status", "DECIDED")).getStatusCode());
    assertEquals(HttpStatus.OK, call(HttpMethod.PATCH, "/api/v1/doctor/me/encounters/" + encounter, doctor, Map.of("status", "CLOSED")).getStatusCode());
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + encounter + "/notes", doctor, Map.of("body", "Late note on a closed encounter")).getStatusCode());
    Map<String, Object> worklist = call(HttpMethod.GET, "/api/v1/doctor/me/worklist", doctor, null).getBody();
    List<Map<String, Object>> items = (List<Map<String, Object>>) worklist.get("items");
    assertTrue(items.stream().anyMatch(i -> "SUMMARY_NOT_SHARED".equals(i.get("kind")) && ((Number) i.get("ref")).longValue() == encounter), "closed encounter without a summary is on the worklist");
  }

  @Test
  void releasedDiagnosisIsImmutableAndDecisionsReachTheTimeline() {
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    long encounter = openEncounter(doctor);
    ResponseEntity<Map> dx = call(HttpMethod.POST, "/api/v1/doctor/me/diagnoses", doctor,
      Map.of("encounterId", encounter, "description", "QA synthetic diagnosis", "status", "CONFIRMED"));
    long dxId = ((Number) dx.getBody().get("id")).longValue();
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/doctor/me/diagnoses/" + dxId + "/release", doctor, Map.of()).getStatusCode());
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.PATCH, "/api/v1/doctor/me/diagnoses/" + dxId, doctor,
      Map.of("encounterId", encounter, "description", "silently changed", "status", "CONFIRMED")).getStatusCode(), "released diagnoses are corrected by retraction");
    Map<String, Object> chart = call(HttpMethod.GET, "/api/v1/doctor/me/encounters/" + encounter, doctor, null).getBody();
    List<Map<String, Object>> events = (List<Map<String, Object>>) chart.get("events");
    assertTrue(events.stream().anyMatch(e -> "DIAGNOSIS_RECORDED".equals(e.get("event_type"))));
    assertTrue(events.stream().anyMatch(e -> "DIAGNOSIS_RELEASED".equals(e.get("event_type"))));
  }

  @Test
  void structuredVisitExplainerReachesOnlyThePatient() {
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    long encounter = openEncounter(doctor);
    ResponseEntity<Map> release = call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + encounter + "/release", doctor,
      Map.of("summary", "We reviewed your breathing today.", "findings", "Your oxygen level was in the expected range.",
        "nextSteps", "Keep your inhaler routine and book a follow-up in two weeks.", "warningSigns", "Lips turning blue or breathlessness at rest."));
    assertEquals(HttpStatus.OK, release.getStatusCode());
    Map<String, Object> chart = call(HttpMethod.GET, "/api/v1/doctor/me/encounters/" + encounter, doctor, null).getBody();
    assertNotNull(chart.get("release"), "the chart reloads the released summary");
    String patient = token("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    List<Map<String, Object>> summaries = (List<Map<String, Object>>) call(HttpMethod.GET, "/api/v1/patient/me/records", patient, null).getBody().get("summaries");
    assertTrue(summaries.stream().anyMatch(s -> ((Number) s.get("encounter_id")).longValue() == encounter && "Lips turning blue or breathlessness at rest.".equals(s.get("warning_signs_text"))));
    List<Map<String, Object>> timeline = list("/api/v1/patient/me/timeline", patient).getBody();
    assertTrue(timeline.stream().anyMatch(t -> "VISIT_SUMMARY".equals(t.get("kind"))));
    String stranger = (String) throwawayPatient("Start-" + suffix() + "#aA1").get("accessToken");
    List<Map<String, Object>> strangerSummaries = (List<Map<String, Object>>) call(HttpMethod.GET, "/api/v1/patient/me/records", stranger, null).getBody().get("summaries");
    assertTrue(strangerSummaries.isEmpty(), "another patient sees nothing");
  }

  // ---------------- messaging ----------------

  @Test
  void careMessagesAreScopedAppendOnlyAndCarryFrozenSnapshots() {
    String patient = token("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    ResponseEntity<Map> started = call(HttpMethod.POST, "/api/v1/patient/me/threads", patient, Map.of("doctorId", doctorId(),
      "subject", "QA question about my readings", "body", "Are these readings okay to bring to my next visit?", "attachment", Map.of("kind", "VITALS_SNAPSHOT")));
    assertEquals(HttpStatus.OK, started.getStatusCode());
    long thread = ((Number) started.getBody().get("id")).longValue();

    List<Map<String, Object>> inbox = list("/api/v1/doctor/me/threads", doctor).getBody();
    assertTrue(inbox.stream().anyMatch(t -> ((Number) t.get("id")).longValue() == thread && ((Number) t.get("unread")).intValue() == 1));
    Map<String, Object> opened = call(HttpMethod.GET, "/api/v1/doctor/me/threads/" + thread, doctor, null).getBody();
    Map<String, Object> first = ((List<Map<String, Object>>) opened.get("messages")).get(0);
    Map<String, Object> attachment = (Map<String, Object>) first.get("attachment");
    assertEquals("VITALS_SNAPSHOT", attachment.get("kind"));
    assertNotNull(attachment.get("provenance"), "shared items carry provenance");

    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/doctor/me/threads/" + thread + "/messages", doctor, Map.of("body", "Yes — bring them along.")).getStatusCode());
    assertEquals(HttpStatus.OK, call(HttpMethod.PATCH, "/api/v1/doctor/me/threads/" + thread, doctor, Map.of("status", "CLOSED")).getStatusCode());
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.POST, "/api/v1/patient/me/threads/" + thread + "/messages", patient, Map.of("body", "One more thing")).getStatusCode());

    String stranger = (String) throwawayPatient("Start-" + suffix() + "#aA1").get("accessToken");
    assertEquals(HttpStatus.NOT_FOUND, call(HttpMethod.GET, "/api/v1/patient/me/threads/" + thread, stranger, null).getStatusCode(), "other patients get a non-disclosing 404");
    assertEquals(HttpStatus.NOT_FOUND, call(HttpMethod.POST, "/api/v1/patient/me/threads", stranger,
      Map.of("doctorId", doctorId(), "subject", "Unassigned", "body", "Hello")).getStatusCode(), "only assigned doctors can be messaged");
    Long foreignAnswer = jdbc.query("select m.id from chat_message m join chat_session s on s.id=m.session_id where s.persona='DOCTOR' and m.sender='ASSISTANT' limit 1",
      rs -> rs.next() ? rs.getLong(1) : null);
    if (foreignAnswer != null) {
      assertEquals(HttpStatus.NOT_FOUND, call(HttpMethod.POST, "/api/v1/patient/me/threads", patient, Map.of("doctorId", doctorId(),
        "subject", "Sharing", "body", "Sharing an answer", "attachment", Map.of("kind", "ASSISTANT_ANSWER", "ref", foreignAnswer))).getStatusCode(), "patients share only their own companion answers");
    }
  }

  // ---------------- AI honesty ----------------

  @Test
  void modelOutputCannotBeWrittenWithABrowserSession() {
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    long encounter = openEncounter(doctor);
    long note = ((Number) call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + encounter + "/notes", doctor, Map.of("body", "Synthetic QA note: dyspnoea since yesterday.")).getBody().get("id")).longValue();
    ResponseEntity<Map> forged = call(HttpMethod.POST, "/api/v1/doctor/me/notes/" + note + "/entities", doctor, Map.of("modelVersion", "forged-v1",
      "entities", List.of(Map.of("type", "SYMPTOM", "text", "dyspnoea", "negation", false, "uncertainty", false, "startOffset", 19, "endOffset", 27, "confidence", 0.99))));
    assertTrue(forged.getStatusCode() == HttpStatus.FORBIDDEN || forged.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE,
      "doctor JWT alone cannot author model output (got " + forged.getStatusCode() + ")");
  }

  @Test
  void symptomReportsAreReturnedAsStructuredJson() {
    String patient = token("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    ResponseEntity<Map> created = call(HttpMethod.POST, "/api/v1/patient/me/reports/symptom-check", patient,
      Map.of("symptoms", List.of("COUGH_DRY"), "durationDays", 2));
    long reportId = ((Number) created.getBody().get("id")).longValue();
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/patient/me/reports/" + reportId + "/share", patient, Map.of("doctorId", doctorId())).getStatusCode());

    Map<String, Object> mine = (Map<String, Object>) list("/api/v1/patient/me/reports", patient).getBody().stream()
      .filter(r -> ((Number) ((Map<String, Object>) r).get("id")).longValue() == reportId).findFirst().orElseThrow();
    assertInstanceOf(Map.class, mine.get("report_json"), "patient list returns the report as an object, not a JSON string");
    Map<String, Object> shared = call(HttpMethod.GET, "/api/v1/doctor/me/patient-reports/" + reportId, doctor, null).getBody();
    assertInstanceOf(List.class, ((Map<String, Object>) shared.get("report_json")).get("guidance"), "doctor view can render guidance without parsing");
    assertInstanceOf(Map.class, shared.get("input_json"));
  }

  @Test
  void databaseSessionsWriteColumnDefaultsInUtc() {
    // CURRENT_TIMESTAMP column defaults must agree with UTC_TIMESTAMP(), whatever the server's own zone.
    Long skew = jdbc.queryForObject("select abs(timestampdiff(SECOND, UTC_TIMESTAMP(), CURRENT_TIMESTAMP()))", Long.class);
    assertTrue(skew != null && skew <= 1, "pooled connections run in UTC (skew " + skew + "s)");
  }

  @Test
  void nonAsciiTextSurvivesCompilation() {
    // Guards project.build.sourceEncoding: on a cp1252 build machine the em dash would arrive mangled.
    Map<String, Object> info = (Map<String, Object>) rest.getForEntity("/v3/api-docs", Map.class).getBody().get("info");
    assertTrue(String.valueOf(info.get("title")).contains("\u2014"), "API title keeps its em dash: " + info.get("title"));
  }
}

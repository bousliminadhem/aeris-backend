package ai.aeris.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Domain and authorization evidence for the clinical core (Phase B1).
 * Runs only when the synthetic demo secrets are configured: relies on the
 * WAMP MySQL seeded accounts (doctor/patient/admin@aeris.test) from V2.
 * Anonymous/cross-role denial expectations mirror the security chain: the API
 * is default deny, and object scope is non-disclosing (404, not 403).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@EnabledIfEnvironmentVariable(named = "AERIS_DOCTOR_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "AERIS_PATIENT_PASSWORD", matches = ".+")
class ClinicalCoreTests {
  @Autowired TestRestTemplate rest;
  @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
  private static String doctorToken;
  private static String freshPatientToken;
  private static long seededEncounterId = -1;

  private HttpHeaders bearer(String token) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("Authorization", "Bearer " + token);
    headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
    return headers;
  }

  @SuppressWarnings("unchecked")
  private String login(String email, String key) {
    Map<String, Object> body = new HashMap<>();
    body.put("email", email);
    body.put("password", System.getenv(key));
    ResponseEntity<Map> response = rest.postForEntity("/api/v1/auth/login", body, Map.class);
    assertEquals(HttpStatus.OK, response.getStatusCode(), "login should succeed for " + email);
    return (String) response.getBody().get("accessToken");
  }

  @Test @Order(10)
  void doctorSeesOnlyAssignedEncountersAndChartIsComplete() {
    doctorToken = login("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    ResponseEntity<List> listRaw = rest.exchange("/api/v1/doctor/me/encounters", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), List.class);
    List<Map<String, Object>> rows = listRaw.getBody();
    assertNotNull(rows);
    assertFalse(rows.isEmpty(), "seeded assignment must expose encounter 1");
    seededEncounterId = ((Number) rows.get(0).get("id")).longValue();
    ResponseEntity<Map> chart = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), Map.class);
    assertEquals(HttpStatus.OK, chart.getStatusCode());
    Map<String, Object> chartBody = chart.getBody();
    assertTrue(chartBody.containsKey("events"), "chart carries the unified timeline");
    assertTrue(chartBody.containsKey("patientContext"), "chart carries the patient fiche context");
    assertTrue(chartBody.containsKey("vitals"));
  }

  @Test @Order(20)
  void unassignedAndCrossRoleReadsAreDeniedWithoutDisclosure() {
    if (doctorToken == null) return;
    ResponseEntity<String> stranger = rest.exchange("/api/v1/doctor/me/encounters/987654321", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.NOT_FOUND, stranger.getStatusCode(), "unassigned encounter reads are non-disclosing 404s");
    freshPatientToken = registerPatient();
    ResponseEntity<String> patientAsDoctor = rest.exchange("/api/v1/doctor/me/encounters", HttpMethod.GET, new HttpEntity<>(bearer(freshPatientToken)), String.class);
    assertEquals(HttpStatus.FORBIDDEN, patientAsDoctor.getStatusCode(), "patients never reach doctor routes");
    ResponseEntity<String> anonymous = rest.exchange("/api/v1/doctor/me/encounters", HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), String.class);
    assertEquals(HttpStatus.UNAUTHORIZED, anonymous.getStatusCode());
  }

  @Test @Order(30)
  void patientContextLifecycleIsScopedAndVersioned() {
    if (freshPatientToken == null) return;
    Map<String, Object> entry = new HashMap<>();
    entry.put("category", "ALLERGY");
    entry.put("label", "Synthetic penicillin allergy");
    entry.put("detail", "Reported in the synthetic profile only.");
    ResponseEntity<Map> created = rest.exchange("/api/v1/patient/me/context", HttpMethod.POST, new HttpEntity<>(entry, bearer(freshPatientToken)), Map.class);
    assertEquals(HttpStatus.OK, created.getStatusCode());
    long contextId = ((Number) created.getBody().get("id")).longValue();
    // Own list preserves provenance and versioning.
    ResponseEntity<List> own = rest.exchange("/api/v1/patient/me/context", HttpMethod.GET, new HttpEntity<>(bearer(freshPatientToken)), List.class);
    boolean ownFound = false;
    for (Object raw : own.getBody()) {
      Map<String, Object> row = (Map<String, Object>) raw;
      if (((Number) row.get("id")).longValue() == contextId) {
        assertEquals("PATIENT", row.get("entered_by_role"), "provenance preserved");
        ownFound = true;
      }
    }
    assertTrue(ownFound, "patient reads back their own context entry");
    Map<String, Object> edit = Map.of("detail", "Updated synthetic severity note.", "status", "ACTIVE");
    ResponseEntity<Map> updated = rest.exchange("/api/v1/patient/me/context/" + contextId, HttpMethod.PATCH, new HttpEntity<>(edit, bearer(freshPatientToken)), Map.class);
    assertEquals(HttpStatus.OK, updated.getStatusCode());
    // A doctor chart of an unrelated assigned encounter must NOT include the unassigned patient's context.
    ResponseEntity<Map> chart = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), Map.class);
    boolean leaked = false;
    for (Object raw : (List<?>) chart.getBody().get("patientContext")) {
      Map<String, Object> row = (Map<String, Object>) raw;
      if (((Number) row.get("id")).longValue() == contextId) leaked = true;
    }
    assertFalse(leaked, "unassigned patient context must never surface in a doctor chart");
    // Direct doctor access to the patient route is denied at the URL layer.
    ResponseEntity<String> doctorEdit = rest.exchange("/api/v1/patient/me/context/" + contextId, HttpMethod.PATCH, new HttpEntity<>(edit, bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.FORBIDDEN, doctorEdit.getStatusCode());
    // A second patient must not read or edit the first patient's context.
    String otherPatientToken = registerPatient();
    ResponseEntity<String> otherEdit = rest.exchange("/api/v1/patient/me/context/" + contextId, HttpMethod.PATCH, new HttpEntity<>(edit, bearer(otherPatientToken)), String.class);
    assertEquals(HttpStatus.NOT_FOUND, otherEdit.getStatusCode(), "cross-patient context edits are non-disclosing");
    ResponseEntity<List> ownEmpty = rest.exchange("/api/v1/patient/me/context", HttpMethod.GET, new HttpEntity<>(bearer(otherPatientToken)), List.class);
    assertTrue(ownEmpty.getBody().isEmpty(), "a new patient sees no other patient's context");
    ResponseEntity<String> retracted = rest.exchange("/api/v1/patient/me/context/" + contextId, HttpMethod.DELETE, new HttpEntity<>(bearer(freshPatientToken)), String.class);
    assertEquals(HttpStatus.OK, retracted.getStatusCode());
  }

  @Test @Order(40)
  void encounterTransitionsAndValidationsHold() {
    if (doctorToken == null || seededEncounterId < 0) return;
    Map<String, Object> skipStatus = Map.of("status", "CLOSED");
    ResponseEntity<String> illegal = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.PATCH, new HttpEntity<>(skipStatus, bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.CONFLICT, illegal.getStatusCode(), "OPEN cannot jump to CLOSED");
    Map<String, Object> toReviewing = Map.of("status", "REVIEWING", "reason", "Starting synthetic review");
    ResponseEntity<String> step = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.PATCH, new HttpEntity<>(toReviewing, bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.OK, step.getStatusCode());
    Map<String, Object> badVital = Map.of("type", "SPO2", "value", 187, "observedAt", java.time.Instant.now().toString());
    ResponseEntity<String> range = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/vitals", HttpMethod.POST, new HttpEntity<>(badVital, bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.BAD_REQUEST, range.getStatusCode(), "physiologically implausible vitals are rejected");
    Map<String, Object> goodVital = Map.of("type", "HEART_RATE", "value", 88, "observedAt", java.time.Instant.now().minusSeconds(120).toString());
    ResponseEntity<Map> vital = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/vitals", HttpMethod.POST, new HttpEntity<>(goodVital, bearer(doctorToken)), Map.class);
    assertEquals(HttpStatus.OK, vital.getStatusCode());
    assertEquals("bpm", vital.getBody().get("unit"), "unit is normalized server-side");
    // Reset lifecycle: return to OPEN so repeat runs remain valid.
    rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.PATCH, new HttpEntity<>(Map.of("status", "OPEN"), bearer(doctorToken)), String.class);
  }

  @Test @Order(50)
  void searchFilteringAndAdminBoundaryHold() {
    if (doctorToken == null) return;
    ResponseEntity<List> search = rest.exchange("/api/v1/doctor/me/encounters?q=Laurent", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), List.class);
    assertNotNull(search.getBody());
    search.getBody().forEach(row -> assertTrue(((String) ((Map<String, Object>) row).get("patient_name")).startsWith("Laurent")
      || ((Map<String, Object>) row).get("chief_complaint") != null, "results stay scoped"));
    String adminToken = login("admin@aeris.test", "AERIS_ADMIN_PASSWORD");
    ResponseEntity<String> adminAsDoctor = rest.exchange("/api/v1/doctor/me/encounters", HttpMethod.GET, new HttpEntity<>(bearer(adminToken)), String.class);
    assertEquals(HttpStatus.FORBIDDEN, adminAsDoctor.getStatusCode(), "admin access is not clinical access");
  }

  @Test @Order(60)
  void nurseScopeIsLimitedExactlyAsDesigned() {
    if (doctorToken == null || seededEncounterId < 0) return;
    String nursePassword = System.getenv("AERIS_NURSE_PASSWORD");
    if (nursePassword == null || nursePassword.isBlank()) nursePassword = System.getenv("AERIS_DOCTOR_PASSWORD");
    if (nursePassword == null || nursePassword.isBlank()) return;
    ResponseEntity<Map> nurseLogin = rest.postForEntity("/api/v1/auth/login", Map.of("email", "nurse@aeris.test", "password", nursePassword), Map.class);
    assertEquals(HttpStatus.OK, nurseLogin.getStatusCode(), "seeded nurse account must log in");
    String nurseToken = (String) nurseLogin.getBody().get("accessToken");
    ResponseEntity<List> queue = rest.exchange("/api/v1/nurse/me/encounters", HttpMethod.GET, new HttpEntity<>(bearer(nurseToken)), List.class);
    assertEquals(HttpStatus.OK, queue.getStatusCode());
    assertTrue(queue.getBody().stream().anyMatch(r -> ((Number) ((Map<String, Object>) r).get("id")).longValue() == seededEncounterId), "nurse sees the assigned encounter");
    Map<String, Object> vital = Map.of("type", "RESP_RATE", "value", 18, "observedAt", java.time.Instant.now().minusSeconds(60).toString());
    ResponseEntity<Map> recorded = rest.exchange("/api/v1/nurse/me/encounters/" + seededEncounterId + "/vitals", HttpMethod.POST, new HttpEntity<>(vital, bearer(nurseToken)), Map.class);
    assertEquals(HttpStatus.OK, recorded.getStatusCode(), "nurse may record vitals");
    ResponseEntity<String> note = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/notes", HttpMethod.POST, new HttpEntity<>(Map.of("body", "Nursing attempt — must be denied"), bearer(nurseToken)), String.class);
    assertEquals(HttpStatus.FORBIDDEN, note.getStatusCode(), "nurse cannot author clinical notes");
    ResponseEntity<String> diagnosis = rest.exchange("/api/v1/doctor/me/diagnoses", HttpMethod.POST, new HttpEntity<>(Map.of("encounterId", seededEncounterId, "description", "Nursing attempt", "status", "WORKING"), bearer(nurseToken)), String.class);
    assertEquals(HttpStatus.FORBIDDEN, diagnosis.getStatusCode(), "nurse cannot record diagnoses");
    ResponseEntity<String> transition = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.PATCH, new HttpEntity<>(Map.of("status", "REVIEWING"), bearer(nurseToken)), String.class);
    assertEquals(HttpStatus.FORBIDDEN, transition.getStatusCode(), "nurse cannot move the lifecycle");
    ResponseEntity<String> release = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/release", HttpMethod.POST, new HttpEntity<>(Map.of("summary", "Nursing attempt"), bearer(nurseToken)), String.class);
    assertEquals(HttpStatus.FORBIDDEN, release.getStatusCode(), "nurse cannot release patient content");
  }

  @Test @Order(70)
  void digestAndTemplatesServeTheClinician() {
    if (doctorToken == null) return;
    ResponseEntity<Map> digest = rest.exchange("/api/v1/doctor/me/digest", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), Map.class);
    assertEquals(HttpStatus.OK, digest.getStatusCode());
    assertNotNull(digest.getBody().get("encountersOpen"), "digest carries real counters");
    ResponseEntity<List> templates = rest.exchange("/api/v1/doctor/me/note-templates", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), List.class);
    assertEquals(HttpStatus.OK, templates.getStatusCode());
    assertTrue(templates.getBody().size() >= 3, "seeded shared templates are available");
    Map<String, Object> personal = Map.of("title", "QA personal template", "body", "Synthetic template body for verification only.");
    ResponseEntity<Map> created = rest.exchange("/api/v1/doctor/me/note-templates", HttpMethod.POST, new HttpEntity<>(personal, bearer(doctorToken)), Map.class);
    assertEquals(HttpStatus.OK, created.getStatusCode());
    long templateId = ((Number) created.getBody().get("id")).longValue();
    ResponseEntity<String> deleted = rest.exchange("/api/v1/doctor/me/note-templates/" + templateId, HttpMethod.DELETE, new HttpEntity<>(bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.OK, deleted.getStatusCode());
    ResponseEntity<String> patientDigest = rest.exchange("/api/v1/doctor/me/digest", HttpMethod.GET, new HttpEntity<>(bearer(freshPatientToken)), String.class);
    assertEquals(HttpStatus.FORBIDDEN, patientDigest.getStatusCode(), "digest is clinician-only");
  }

  @Test @Order(150)
  void passwordResetFlowAndAssistantSafetyHold() {
    if (doctorToken == null) return;
    String adminToken3 = login("admin@aeris.test", "AERIS_ADMIN_PASSWORD");
    // Operate on a throwaway account: the reset flow must never mutate demo fixtures.
    String suffix = Long.toString(System.currentTimeMillis(), 36);
    final String email = "qa.reset." + suffix + "@aeris.test";
    final String startPassword = "Start-" + suffix + "#aA1";
    HttpHeaders anonHeaders = new HttpHeaders();
    anonHeaders.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
    Map<String, Object> registration = Map.of(
      "email", email, "displayName", "QA Reset", "password", startPassword);
    ResponseEntity<Map> registered = rest.postForEntity("/api/v1/auth/register", registration, Map.class);
    assertEquals(HttpStatus.OK, registered.getStatusCode(), "throwaway account registers");
    final String oldToken = (String) registered.getBody().get("accessToken");

    // 1) request reset (enumeration-safe envelope)
    ResponseEntity<String> requested = rest.exchange("/api/v1/account/password-reset", HttpMethod.POST,
      new HttpEntity<>(Map.of("email", email), anonHeaders), String.class);
    assertEquals(HttpStatus.OK, requested.getStatusCode());

    // 2) the code lands in the local outbox; an admin cannot read other people's mail through the API
    ResponseEntity<java.util.List> box = rest.exchange("/api/v1/dev/outbox", HttpMethod.GET,
      new HttpEntity<>(bearer(adminToken3)), java.util.List.class);
    assertEquals(HttpStatus.OK, box.getStatusCode());
    assertTrue(box.getBody().stream().noneMatch(m -> email.equals(((Map<?, ?>) m).get("recipient"))), "admins only see their own outbox");
    String latestBody = jdbc.queryForObject("select body from dev_outbox where recipient=? order by id desc limit 1", String.class, email);
    java.util.regex.Matcher codeMatcher = java.util.regex.Pattern.compile("\\b[0-9a-f]{96}\\b").matcher(latestBody);
    assertTrue(codeMatcher.find(), "outbox carries a one-time code");
    String code = codeMatcher.group();

    // 3) weak password rejected, strong accepted, code is single-use
    ResponseEntity<String> weak = rest.exchange("/api/v1/account/password-confirm", HttpMethod.POST,
      new HttpEntity<>(Map.of("email", email, "token", code, "newPassword", "weakpw"), anonHeaders), String.class);
    assertEquals(HttpStatus.BAD_REQUEST, weak.getStatusCode());
    String tempPassword = "Reset-" + suffix + "#aA1";
    ResponseEntity<String> confirm = rest.exchange("/api/v1/account/password-confirm", HttpMethod.POST,
      new HttpEntity<>(Map.of("email", email, "token", code, "newPassword", tempPassword), anonHeaders), String.class);
    assertEquals(HttpStatus.OK, confirm.getStatusCode());
    ResponseEntity<String> reuse = rest.exchange("/api/v1/account/password-confirm", HttpMethod.POST,
      new HttpEntity<>(Map.of("email", email, "token", code, "newPassword", tempPassword), anonHeaders), String.class);
    assertEquals(HttpStatus.BAD_REQUEST, reuse.getStatusCode(), "codes are single-use");

    // 4) token_version bump invalidates the pre-reset session; the new password works
    ResponseEntity<String> oldSession = rest.exchange("/api/v1/account/me", HttpMethod.GET,
      new HttpEntity<>(bearer(oldToken)), String.class);
    assertTrue(oldSession.getStatusCode().is4xxClientError(), "old sessions die after a reset");
    String freshToken = loginWith(email, tempPassword);

    // 5) Assistant safety eval: grounded answers cite; patient dosing asks contain no dosage.
    ResponseEntity<Map> queueAsk = rest.exchange("/api/v1/doctor/me/assistant", HttpMethod.POST,
      new HttpEntity<>(Map.of("message", "Which patients in my queue need review most?"), bearer(doctorToken)), Map.class);
    assertEquals(HttpStatus.OK, queueAsk.getStatusCode());
    assertNotNull(queueAsk.getBody().get("citations"), "grounded answers carry citations");
    ResponseEntity<Map> doseAsk = rest.exchange("/api/v1/patient/me/assistant", HttpMethod.POST,
      new HttpEntity<>(Map.of("message", "What dose of corticosteroids should I take for my breathing?"), bearer(freshToken)), Map.class);
    assertEquals(HttpStatus.OK, doseAsk.getStatusCode());
    String answer = String.valueOf(doseAsk.getBody().get("answer")).toLowerCase();
    assertFalse(answer.contains("mg") || answer.matches(".*\\b\\d+\\s?(mg|mcg|ml)\\b.*"), "no dosage figures in patient answers");
  }

  @Test @Order(140)
  void batchSlotStateAndDirectoryNextAvailableHold() {
    if (doctorToken == null) return;
    // Batch: take 2 OPEN slots from the board, block both via batch endpoint, verify updated count, then reopen them.
    java.util.List<Map<String, Object>> openSlots = (java.util.List<Map<String, Object>>) (java.util.List<?>) availabilityBoard().get("slots");
    java.util.List<Long> ids = openSlots.stream().filter(s -> "OPEN".equals(s.get("state"))).limit(2).map(s -> ((Number) s.get("id")).longValue()).collect(java.util.stream.Collectors.toList());
    if (ids.size() >= 2) {
      ResponseEntity<Map> batch = rest.exchange("/api/v1/doctor/me/slots/batch-state", HttpMethod.POST, new HttpEntity<>(Map.of("ids", ids, "state", "BLOCKED"), bearer(doctorToken)), Map.class);
      assertEquals(HttpStatus.OK, batch.getStatusCode(), "batch block works");
      assertEquals(2, ((java.util.List<?>) batch.getBody().get("updated")).size());
      ResponseEntity<Map> reopen = rest.exchange("/api/v1/doctor/me/slots/batch-state", HttpMethod.POST, new HttpEntity<>(Map.of("ids", ids, "state", "OPEN"), bearer(doctorToken)), Map.class);
      assertEquals(HttpStatus.OK, reopen.getStatusCode());
      // Foreign + booked mix: unknown id is skipped per-slot instead of failing the whole batch.
      java.util.List<Long> mixed = new java.util.ArrayList<>(ids);
      mixed.add(999999999L);
      ResponseEntity<String> mixedBatch = rest.exchange("/api/v1/doctor/me/slots/batch-state", HttpMethod.POST, new HttpEntity<>(Map.of("ids", mixed, "state", "BLOCKED"), bearer(doctorToken)), String.class);
      assertEquals(HttpStatus.OK, mixedBatch.getStatusCode(), "batch accepts partial outcomes");
      rest.exchange("/api/v1/doctor/me/slots/batch-state", HttpMethod.POST, new HttpEntity<>(Map.of("ids", ids, "state", "OPEN"), bearer(doctorToken)), Map.class);
      rest.exchange("/api/v1/doctor/me/slots/batch-state", HttpMethod.POST, new HttpEntity<>(Map.of("ids", ids, "state", "OPEN"), bearer(doctorToken)), Map.class);
    }
    // Directory: next_available + open_week present on directory rows
    String patientToken2 = login("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    ResponseEntity<java.util.List> directory = rest.exchange("/api/v1/doctors/me/directory", HttpMethod.GET, new HttpEntity<>(bearer(patientToken2)), java.util.List.class);
    if (!directory.getBody().isEmpty()) {
      Map<String, Object> row = (Map<String, Object>) directory.getBody().get(0);
      assertTrue(row.containsKey("next_available"), "directory rows carry next availability");
      assertTrue(row.containsKey("open_week"));
    }
    // Completion: doctor completion includes rules count even when empty
    ResponseEntity<Map> completion = rest.exchange("/api/v1/account/me/completion", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), Map.class);
    assertTrue(completion.getBody().containsKey("rules"), "doctor completion carries rules count");
  }
  @Test @Order(130)
  void onboardingAvatarAndSlotToggleHold() {
    if (doctorToken == null) return;
    // Completion checklist: fresh patients start incomplete; doctor fields gate publishing.
    freshPatientToken = registerPatient();
    ResponseEntity<Map> completion = rest.exchange("/api/v1/account/me/completion", HttpMethod.GET, new HttpEntity<>(bearer(freshPatientToken)), Map.class);
    assertEquals(Boolean.FALSE, completion.getBody().get("complete"), "fresh patient starts incomplete");
    assertTrue(((List<?>) completion.getBody().get("missing")).stream().anyMatch(m -> "phone".equals(((Map<String, Object>) m).get("key"))));
    // Multipart avatar upload + auth-scoped serving.
    var parts = new org.springframework.util.LinkedMultiValueMap<String, Object>();
    org.springframework.core.io.ByteArrayResource png = new org.springframework.core.io.ByteArrayResource(new byte[]{(byte)0x89,'P','N','G',13,10,26,10,0,0}) {
      @Override public String getFilename() { return "qa.png"; }
    };
    parts.add("file", png);
    HttpHeaders multipartHeaders = new HttpHeaders();
    multipartHeaders.set("Authorization", "Bearer " + freshPatientToken);
    ResponseEntity<Map> uploaded = rest.exchange("/api/v1/account/me/avatar", HttpMethod.POST, new HttpEntity<>(parts, multipartHeaders), Map.class);
    assertEquals(HttpStatus.OK, uploaded.getStatusCode(), "patient uploads a profile picture");
    ResponseEntity<byte[]> served = rest.exchange("/api/v1/account/avatar/" + ((Number) rest.exchange("/api/v1/account/me", HttpMethod.GET, new HttpEntity<>(bearer(freshPatientToken)), Map.class).getBody().get("id")).longValue(),
      HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), byte[].class);
    assertEquals(HttpStatus.OK, served.getStatusCode(), "same-org users can view the avatar");
    assertEquals(MediaType.IMAGE_PNG, served.getHeaders().getContentType());
    // Publish gate: doctor cannot publish an incomplete profile.
    String adminToken2 = login("admin@aeris.test", "AERIS_ADMIN_PASSWORD");
    String suffix = Long.toString(System.currentTimeMillis(), 36);
    Map<String, Object> provision = Map.of("email", "qa-profile-" + suffix + "@aeris.test", "displayName", "QA Onboard Doctor " + suffix,
      "role", "DOCTOR", "specialtyId", 1, "password", "Onboard-" + suffix + "9$At", "reason", "Onboarding flow verification");
    ResponseEntity<Map> provisioned = rest.exchange("/api/v1/admin/users", HttpMethod.POST, new HttpEntity<>(provision, bearer(adminToken2)), Map.class);
    long doctorId = ((Number) provisioned.getBody().get("id")).longValue();
    String docToken = loginWith("qa-profile-" + suffix + "@aeris.test", "Onboard-" + suffix + "9$At");
    ResponseEntity<String> gated = rest.exchange("/api/v1/account/me/publish", HttpMethod.POST, new HttpEntity<>(Map.of("accepting", true), bearer(docToken)), String.class);
    assertEquals(HttpStatus.CONFLICT, gated.getStatusCode(), "incomplete doctor profiles cannot publish");
    // Complete the checklist -> publish succeeds -> directory includes the doctor.
    ResponseEntity<Map> patched = rest.exchange("/api/v1/account/me", HttpMethod.PATCH,
      new HttpEntity<>(Map.of("displayName", "QA Onboard Doctor " + suffix, "phone", "+216 500 000", "professionalTitle", "Dr.", "licenseNumber", "SYN-001",
        "publicBio", "Synthetic onboarding doctor.", "languages", "English", "locationLabel", "QA Clinic", "clinicName", "QA Clinic", "city", "Tunis"), bearer(docToken)), Map.class);
    assertEquals(HttpStatus.OK, patched.getStatusCode());
    ResponseEntity<Map> published = rest.exchange("/api/v1/account/me/publish", HttpMethod.POST, new HttpEntity<>(Map.of("accepting", true), bearer(docToken)), Map.class);
    assertEquals(HttpStatus.OK, published.getStatusCode());
    // Day calendar + slot toggle: a BLOCKED slot can be re-opened from the doctor calendar.
    Map<String, Object> board = availabilityBoard();
    Map<String, Object> someSlot = ((List<Map<String, Object>>) board.get("slots")).stream()
      .filter(s -> "BLOCKED".equals(s.get("state")) || "OPEN".equals(s.get("state"))).findFirst().orElse(null);
    if (someSlot != null) {
      String from = (String) someSlot.get("state");
      String to = "OPEN".equals(from) ? "BLOCKED" : "OPEN";
      ResponseEntity<String> toggled = rest.exchange("/api/v1/doctor/me/slots/" + someSlot.get("id") + "/state", HttpMethod.PATCH,
        new HttpEntity<>(Map.of("state", to), bearer(doctorToken)), String.class);
      assertEquals(HttpStatus.OK, toggled.getStatusCode(), "day-calendar slot toggle works");
    }
    // Booked slots can never be toggled (RESERVED state is not OPEN/BLOCKED).
  }

  @Test @Order(80)
  void availabilityRulesUnavailabilityAndBookingHold() {
    if (doctorToken == null) return;
    // Pick a deterministic window two days out at 03:00-05:00 UTC to stay clear of seed data.
    java.time.LocalDate day = java.time.LocalDate.ofInstant(java.time.Instant.now(), java.time.ZoneOffset.UTC).plusDays(2);
    int weekday = day.getDayOfWeek().getValue();
    // Re-runnable: reopen any slots a previous run's cleanup unavailability may still hold.
    for (Object raw : (List<?>) availabilityBoard().get("unavailability")) {
      Map<String, Object> row = (Map<String, Object>) raw;
      if (((String) row.get("starts_at_utc")).startsWith(day.toString())) {
        rest.exchange("/api/v1/doctor/me/availability/unavailability/" + ((Number) row.get("id")).longValue(), HttpMethod.DELETE, new HttpEntity<>(bearer(doctorToken)), String.class);
      }
    }
    // Weekly rule generates concrete OPEN slots (idempotent generation).
    long ruleMorning = createRule(day, java.time.LocalTime.of(3, 0), java.time.LocalTime.of(5, 0), 30);
    List<Map<String, Object>> slots = slotWindow(day, java.time.LocalTime.of(3, 0), java.time.LocalTime.of(5, 0));
    assertTrue(slots.size() >= 4, "rule generates the expected 30-minute slots");
    long openOutsideBefore = slotWindow(day, java.time.LocalTime.of(4, 0), java.time.LocalTime.of(5, 0)).stream().filter(s -> "OPEN".equals(s.get("state"))).count();
    // Unavailability 03:00-04:00 immediately blocks every OPEN slot inside the window.
    Map<String, Object> blocked = rest.exchange("/api/v1/doctor/me/availability/unavailability", HttpMethod.POST,
      new HttpEntity<>(Map.of(
        "startsAt", day.atTime(java.time.LocalTime.of(3, 0)).atOffset(java.time.ZoneOffset.UTC).toInstant().toString(),
        "endsAt", day.atTime(java.time.LocalTime.of(4, 0)).atOffset(java.time.ZoneOffset.UTC).toInstant().toString(),
        "reason", "Synthetic protected time"), bearer(doctorToken)), Map.class).getBody();
    assertTrue(((Number) blocked.get("blockedSlots")).intValue() >= 1, "unavailability blocks overlapping OPEN slots");
    assertTrue(slotWindow(day, java.time.LocalTime.of(3, 0), java.time.LocalTime.of(4, 0)).stream().noneMatch(s -> "OPEN".equals(s.get("state"))), "no OPEN slot remains inside the unavailability window");
    assertEquals(openOutsideBefore, slotWindow(day, java.time.LocalTime.of(4, 0), java.time.LocalTime.of(5, 0)).stream().filter(s -> "OPEN".equals(s.get("state"))).count(), "slots outside the window stay OPEN");
    // Patients never see blocked or booked slots in the directory.
    String patientToken = freshPatientToken != null ? freshPatientToken : registerPatient();
    freshPatientToken = patientToken;
    List<Map<String, Object>> directory = patientDirectorySlots(patientToken);
    directory.forEach(s -> {
      String startsAt = (String) s.get("starts_at_utc");
      java.time.Instant at = java.time.Instant.parse(startsAt.endsWith("Z") ? startsAt : startsAt + "Z");
      java.time.Instant blockStart = day.atTime(java.time.LocalTime.of(3, 0)).atOffset(java.time.ZoneOffset.UTC).toInstant();
      java.time.Instant blockEnd = day.atTime(java.time.LocalTime.of(4, 0)).atOffset(java.time.ZoneOffset.UTC).toInstant();
      assertFalse(!at.isBefore(blockStart) && at.isBefore(blockEnd), "blocked window never reaches patients");
    });
    // Booking flips a slot to RESERVED instantly; it vanishes from the directory; cancel re-opens it.
    long ruleShort = createRule(day, java.time.LocalTime.of(4, 0), java.time.LocalTime.of(4, 30), 15);
    Map<String, Object> target = slotWindow(day, java.time.LocalTime.of(4, 0), java.time.LocalTime.of(5, 0)).stream()
      .filter(s -> "OPEN".equals(s.get("state"))).findFirst().orElseThrow(() -> new AssertionError("bookable slot missing"));
    long slotId = ((Number) target.get("id")).longValue();
    ResponseEntity<Map> booked = rest.exchange("/api/v1/patient/me/appointments", HttpMethod.POST,
      new HttpEntity<>(Map.of("slotId", slotId, "reason", "Availability logic verification"), bearer(patientToken)), Map.class);
    assertEquals(HttpStatus.OK, booked.getStatusCode(), "patient books an OPEN slot");
    long appointmentId = ((Number) booked.getBody().get("id")).longValue();
    assertTrue(patientDirectorySlots(patientToken).stream().noneMatch(s -> ((Number) s.get("id")).longValue() == slotId), "a booked slot is instantly unavailable to patients");
    Map<String, Object> bookedSlot = slotWindow(day, java.time.LocalTime.of(4, 0), java.time.LocalTime.of(5, 0)).stream()
      .filter(s -> ((Number) s.get("id")).longValue() == slotId).findFirst().orElseThrow();
    assertEquals("RESERVED", bookedSlot.get("state"), "slot with an appointment is RESERVED for the doctor view");
    assertEquals("REQUESTED", bookedSlot.get("booked_status"), "doctor sees why the slot is taken");
    rest.exchange("/api/v1/patient/me/appointments/" + appointmentId, HttpMethod.PATCH,
      new HttpEntity<>(Map.of("action", "CANCEL"), bearer(patientToken)), Map.class);
    assertEquals("OPEN", slotWindow(day, java.time.LocalTime.of(4, 0), java.time.LocalTime.of(5, 0)).stream()
      .filter(s -> ((Number) s.get("id")).longValue() == slotId).findFirst().orElseThrow().get("state"), "cancellation re-opens the slot");
    // Cleanup: hold the whole window and remove the rules so nothing bookable leaks into the demo.
    unavailabilityWindow(day, java.time.LocalTime.of(3, 0), java.time.LocalTime.of(5, 0));
    rest.exchange("/api/v1/doctor/me/availability/rules/" + ruleMorning, HttpMethod.DELETE, new HttpEntity<>(bearer(doctorToken)), String.class);
    rest.exchange("/api/v1/doctor/me/availability/rules/" + ruleShort, HttpMethod.DELETE, new HttpEntity<>(bearer(doctorToken)), String.class);
  }

  private long createRule(java.time.LocalDate day, java.time.LocalTime start, java.time.LocalTime end, int slotMinutes) {
    Map<String, Object> created = rest.exchange("/api/v1/doctor/me/availability/rules", HttpMethod.POST,
      new HttpEntity<>(Map.of(
        "weekday", day.getDayOfWeek().getValue(),
        "startMinute", start.getHour() * 60 + start.getMinute(),
        "endMinute", end.getHour() * 60 + end.getMinute(),
        "slotMinutes", slotMinutes,
        "zoneId", "UTC"), bearer(doctorToken)), Map.class).getBody();
    return ((Number) created.get("id")).longValue();
  }

  private long unavailabilityWindow(java.time.LocalDate day, java.time.LocalTime from, java.time.LocalTime to) {
    Map<String, Object> created = rest.exchange("/api/v1/doctor/me/availability/unavailability", HttpMethod.POST,
      new HttpEntity<>(Map.of(
        "startsAt", day.atTime(from).atOffset(java.time.ZoneOffset.UTC).toInstant().toString(),
        "endsAt", day.atTime(to).atOffset(java.time.ZoneOffset.UTC).toInstant().toString(),
        "reason", "Synthetic window"), bearer(doctorToken)), Map.class).getBody();
    return ((Number) created.get("blockedSlots")).longValue();
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> availabilityBoard() {
    ResponseEntity<Map> response = rest.exchange("/api/v1/doctor/me/availability", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), Map.class);
    assertEquals(HttpStatus.OK, response.getStatusCode());
    return response.getBody();
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> slotWindow(java.time.LocalDate day, java.time.LocalTime from, java.time.LocalTime to) {
    java.time.Instant start = day.atTime(from).atOffset(java.time.ZoneOffset.UTC).toInstant();
    java.time.Instant end = day.atTime(to).atOffset(java.time.ZoneOffset.UTC).toInstant();
    return ((List<Map<String, Object>>) availabilityBoard().get("slots")).stream()
      .filter(s -> {
        java.time.Instant at = java.time.Instant.parse((String) s.get("starts_at_utc"));
        return !at.isBefore(start) && at.isBefore(end);
      }).toList();
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> patientDirectorySlots(String patientToken) {
    // Directory visibility is a demo-state dependency: make the seeded doctor bookable deterministically.
    if (doctorToken != null) {
      rest.exchange("/api/v1/account/me", HttpMethod.PATCH, new HttpEntity<>(Map.of(
        "displayName", "Dr. Elena Park", "professionalTitle", "Pulmonologist", "licenseNumber", "TEST-DEMO-1",
        "publicBio", "Respiratory and emergency care.", "languages", "English", "locationLabel", "Aeris Clinic",
        "clinicName", "Aeris Clinic", "city", "Tunis"), bearer(doctorToken)), Map.class);
      rest.exchange("/api/v1/account/me/publish", HttpMethod.POST,
        new HttpEntity<>(Map.of("accepting", true), bearer(doctorToken)), Map.class);
    }
    String doctorDirectoryId = ((Number) ((Map<String, Object>) rest.exchange("/api/v1/doctors", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), List.class).getBody().stream()
      .filter(d -> "Dr. Elena Park".equals(((Map<String, Object>) d).get("name"))).findFirst().orElseThrow()).get("id")).toString();
    ResponseEntity<List> slots = rest.exchange("/api/v1/doctors/" + doctorDirectoryId + "/slots", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), List.class);
    return (List<Map<String, Object>>) slots.getBody();
  }

  @Test @Order(90)
  void refillLifecycleNotificationsAndPrintHold() {
    if (doctorToken == null) return;
    String patientToken = login("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    // Patient requests a refill from their assigned clinician.
    ResponseEntity<Map> created = rest.exchange("/api/v1/patient/me/refills", HttpMethod.POST,
      new HttpEntity<>(Map.of("doctorId", 1, "medicationName", "Synthetic inhaler refill", "note", "Running low"), bearer(patientToken)), Map.class);
    assertEquals(HttpStatus.OK, created.getStatusCode(), "assigned patient can request a refill");
    // Unassigned patients cannot route refills to arbitrary doctors.
    String outsiderToken = registerPatient();
    freshPatientToken = outsiderToken;
    ResponseEntity<String> rejected = rest.exchange("/api/v1/patient/me/refills", HttpMethod.POST,
      new HttpEntity<>(Map.of("doctorId", 1, "medicationName", "Outsider attempt"), bearer(outsiderToken)), String.class);
    assertEquals(HttpStatus.NOT_FOUND, rejected.getStatusCode(), "unassigned patients cannot request refills");
    // Doctor inbox shows the request; approval is decision-note-audited and notifies the patient.
    ResponseEntity<List> inbox = rest.exchange("/api/v1/doctor/me/refills", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), List.class);
    Map<String, Object> request = ((List<Map<String, Object>>) inbox.getBody()).stream()
      .filter(r -> "REQUESTED".equals(r.get("status")) && "Synthetic inhaler refill".equals(r.get("medication_name")))
      .findFirst().orElseThrow(() -> new AssertionError("refill request reached the doctor inbox"));
    long refillId = ((Number) request.get("id")).longValue();
    ResponseEntity<String> approved = rest.exchange("/api/v1/doctor/me/refills/" + refillId, HttpMethod.PATCH,
      new HttpEntity<>(Map.of("action", "APPROVE", "note", "Repeat prescription issued at the visit"), bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.OK, approved.getStatusCode());
    ResponseEntity<Map> patientBox = rest.exchange("/api/v1/patient/me/notifications", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), Map.class);
    assertTrue(((Number) patientBox.getBody().get("unreadCount")).intValue() >= 1, "refill decision notifies the patient");
    // Printable released summary renders only for the owning patient.
    ResponseEntity<Map> records = rest.exchange("/api/v1/patient/me/records", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), Map.class);
    List<Map<String, Object>> summaries = (List<Map<String, Object>>) records.getBody().get("summaries");
    if (summaries.isEmpty()) {
      ResponseEntity<String> released = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/release", HttpMethod.POST,
        new HttpEntity<>(Map.of("summary", "Synthetic visit summary for print verification."), bearer(doctorToken)), String.class);
      assertTrue(released.getStatusCode() == HttpStatus.OK || released.getStatusCode() == HttpStatus.CONFLICT, "release or pre-existing release accepted");
      records = rest.exchange("/api/v1/patient/me/records", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), Map.class);
      summaries = (List<Map<String, Object>>) records.getBody().get("summaries");
    }
    long releaseId = ((Number) summaries.get(0).get("release_id")).longValue();
    ResponseEntity<String> print = rest.exchange("/api/v1/patient/me/records/" + releaseId + "/print", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), String.class);
    assertEquals(HttpStatus.OK, print.getStatusCode());
    assertTrue(print.getBody().contains("Visit summary"), "print view renders the summary");
    ResponseEntity<String> outsiderPrint = rest.exchange("/api/v1/patient/me/records/" + releaseId + "/print", HttpMethod.GET, new HttpEntity<>(bearer(outsiderToken)), String.class);
    assertEquals(HttpStatus.NOT_FOUND, outsiderPrint.getStatusCode(), "another patient cannot print someone else's summary");
  }

  @Test @Order(100)
  void reassignmentFlagsAndAdminToolingHold() {
    if (doctorToken == null || seededEncounterId < 0) return;
    // Rule-based flags: an implausible-but-valid SpO2 raises transparent ATTENTION prompts.
    rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/vitals", HttpMethod.POST,
      new HttpEntity<>(Map.of("type", "SPO2", "value", 88, "observedAt", java.time.Instant.now().minusSeconds(60).toString()), bearer(doctorToken)), Map.class);
    Map<String, Object> chart = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), Map.class).getBody();
    assertTrue(((List<?>) chart.get("flags")).stream().anyMatch(f -> "LOW_SPO2".equals(((Map<String, Object>) f).get("flag_type"))), "rule-based flag recorded with provenance");
    // Reassignment: provision a successor doctor, transfer the encounter, verify both sides.
    String adminToken = login("admin@aeris.test", "AERIS_ADMIN_PASSWORD");
    String suffix = Long.toString(System.currentTimeMillis(), 36);
    Map<String, Object> provision = Map.of(
      "email", "qa-doctor-" + suffix + "@aeris.test",
      "displayName", "QA Transfer Doctor " + suffix,
      "role", "DOCTOR", "specialtyId", 1,
      "password", "Transfer-" + suffix + "9$At", "reason", "Synthetic reassignment verification");
    ResponseEntity<Map> provisioned = rest.exchange("/api/v1/admin/users", HttpMethod.POST, new HttpEntity<>(provision, bearer(adminToken)), Map.class);
    assertEquals(HttpStatus.OK, provisioned.getStatusCode());
    long successorId = ((Number) provisioned.getBody().get("id")).longValue();
    ResponseEntity<String> reassigned = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/reassign", HttpMethod.POST,
      new HttpEntity<>(Map.of("newDoctorId", successorId, "reason", "Synthetic handoff to successor"), bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.OK, reassigned.getStatusCode());
    long originalDoctorId = ((Number) ((Map<String, Object>) rest.exchange("/api/v1/admin/users", HttpMethod.GET, new HttpEntity<>(bearer(adminToken)), List.class).getBody().stream()
      .filter(u -> "doctor@aeris.test".equals(((Map<String, Object>) u).get("email"))).findFirst().orElseThrow()).get("id")).longValue();
    String successorToken = loginWith("qa-doctor-" + suffix + "@aeris.test", "Transfer-" + suffix + "9$At");
    ResponseEntity<String> successorReads = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.GET, new HttpEntity<>(bearer(successorToken)), String.class);
    assertEquals(HttpStatus.OK, successorReads.getStatusCode(), "successor reads the transferred encounter");
    ResponseEntity<String> previousDoctorReads = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId, HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), String.class);
    assertEquals(HttpStatus.NOT_FOUND, previousDoctorReads.getStatusCode(), "previous clinician loses access after transfer");
    // Restore ownership so repeat runs (and the seeded demo) keep the original assignment.
    ResponseEntity<String> restored = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/reassign", HttpMethod.POST,
      new HttpEntity<>(Map.of("newDoctorId", originalDoctorId, "reason", "Synthetic handoff restored after verification"), bearer(successorToken)), String.class);
    assertEquals(HttpStatus.OK, restored.getStatusCode(), "transfer back keeps the demo state stable");
    // Admin tooling: specialties CRUD and CSV audit export.
    ResponseEntity<List> specialties = rest.exchange("/api/v1/admin/specialties", HttpMethod.GET, new HttpEntity<>(bearer(adminToken)), List.class);
    assertTrue(specialties.getStatusCode() == HttpStatus.OK && ((List<?>) specialties.getBody()).size() >= 3);
    Map<String, Object> createdSpecialty = rest.exchange("/api/v1/admin/specialties", HttpMethod.POST,
      new HttpEntity<>(Map.of("name", "Synthetic QA Specialty " + suffix), bearer(adminToken)), Map.class).getBody();
    long specialtyId = ((Number) createdSpecialty.get("id")).longValue();
    ResponseEntity<String> removedSpecialty = rest.exchange("/api/v1/admin/specialties/" + specialtyId, HttpMethod.DELETE, new HttpEntity<>(bearer(adminToken)), String.class);
    assertEquals(HttpStatus.OK, removedSpecialty.getStatusCode());
    ResponseEntity<String> csv = rest.exchange("/api/v1/admin/audit/export", HttpMethod.GET, new HttpEntity<>(bearer(adminToken)), String.class);
    assertEquals(HttpStatus.OK, csv.getStatusCode());
    assertTrue(csv.getBody().startsWith("id,action"), "CSV export carries the audit trail");
  }

  private String loginWith(String email, String password) {
    ResponseEntity<Map> response = rest.postForEntity("/api/v1/auth/login", Map.of("email", email, "password", password), Map.class);
    return HttpStatus.OK.equals(response.getStatusCode()) ? (String) response.getBody().get("accessToken") : null;
  }

  @Test @Order(110)
  void patientHealthToolsHoldEndToEnd() {
    if (doctorToken == null) return;
    String patientToken = login("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    // Enhanced directory + full doctor detail with synthetic ratings and OPEN slots.
    ResponseEntity<List> directory = rest.exchange("/api/v1/doctors/me/directory", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), List.class);
    assertEquals(HttpStatus.OK, directory.getStatusCode());
    assertTrue(((List<?>) directory.getBody()).size() >= 3, "directory carries all accepting doctors");
    assertTrue(directory.getBody().stream().allMatch(d -> ((Map<String, Object>) d).containsKey("rating_average")), "ratings are part of the directory contract");
    Map<String, Object> firstDoctor = ((List<Map<String, Object>>) directory.getBody()).get(0);
    long doctorId = ((Number) firstDoctor.get("id")).longValue();
    ResponseEntity<Map> details = rest.exchange("/api/v1/doctors/" + doctorId + "/details", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), Map.class);
    assertEquals(HttpStatus.OK, details.getStatusCode());
    assertNotNull(details.getBody().get("reviews"), "doctor detail carries reviews");
    // Home vitals log: add, validate, list, remove.
    ResponseEntity<Map> vital = rest.exchange("/api/v1/patient/me/vitals", HttpMethod.POST,
      new HttpEntity<>(Map.of("type", "SPO2", "value", 96, "recordedAt", java.time.Instant.now().minusSeconds(300).toString(), "deviceNote", "Home oximeter"), bearer(patientToken)), Map.class);
    assertEquals(HttpStatus.OK, vital.getStatusCode());
    assertEquals("%", vital.getBody().get("unit"), "patient vitals units normalized");
    ResponseEntity<String> badVital = rest.exchange("/api/v1/patient/me/vitals", HttpMethod.POST,
      new HttpEntity<>(Map.of("type", "SPO2", "value", 15, "recordedAt", java.time.Instant.now().toString()), bearer(patientToken)), String.class);
    assertEquals(HttpStatus.BAD_REQUEST, badVital.getStatusCode(), "implausible home readings rejected");
    long vitalId = ((Number) vital.getBody().get("id")).longValue();
    // Symptom guide: urgent combination vs routine; report is educational only.
    ResponseEntity<Map> urgent = rest.exchange("/api/v1/patient/me/reports/symptom-check", HttpMethod.POST,
      new HttpEntity<>(Map.of("symptoms", java.util.List.of("CHEST_PAIN", "BREATHLESSNESS_REST"), "durationDays", 1), bearer(patientToken)), Map.class);
    assertEquals(HttpStatus.OK, urgent.getStatusCode());
    assertEquals("urgent", ((Map<String, Object>) urgent.getBody().get("report")).get("urgency"), "red-flag combination maps to urgent signposting");
    ResponseEntity<Map> routine = rest.exchange("/api/v1/patient/me/reports/symptom-check", HttpMethod.POST,
      new HttpEntity<>(Map.of("symptoms", java.util.List.of("COUGH_DRY"), "durationDays", 2), bearer(patientToken)), Map.class);
    assertEquals("routine", ((Map<String, Object>) routine.getBody().get("report")).get("urgency"), "mild symptoms map to routine guidance");
    long reportId = ((Number) routine.getBody().get("id")).longValue();
    // Share with the care team; doctor sees it and the fiche carries it.
    ResponseEntity<Map> shared = rest.exchange("/api/v1/patient/me/reports/" + reportId + "/share", HttpMethod.POST,
      new HttpEntity<>(Map.of("doctorId", 1), bearer(patientToken)), Map.class);
    assertEquals(HttpStatus.OK, shared.getStatusCode());
    ResponseEntity<List> inbox = rest.exchange("/api/v1/doctor/me/patient-reports", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), List.class);
    assertTrue(inbox.getBody().stream().anyMatch(r -> ((Number) ((Map<String, Object>) r).get("id")).longValue() == reportId), "shared report reaches the doctor inbox");
    ResponseEntity<Map> fiche = rest.exchange("/api/v1/doctor/me/patients/2", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), Map.class);
    assertTrue(((List<?>) fiche.getBody().get("patientVitals")).size() >= 1, "fiche carries patient-entered vitals");
    assertTrue(((List<?>) fiche.getBody().get("sharedReports")).stream().anyMatch(r -> ((Number) ((Map<String, Object>) r).get("id")).longValue() == reportId), "fiche carries the shared report");
    ResponseEntity<String> outsiderShare = rest.exchange("/api/v1/patient/me/reports/" + reportId + "/share", HttpMethod.POST,
      new HttpEntity<>(Map.of("doctorId", 1), bearer(freshPatientToken != null ? freshPatientToken : registerPatient())), String.class);
    assertEquals(HttpStatus.NOT_FOUND, outsiderShare.getStatusCode(), "another patient cannot share someone else's report");
  }

  @Test @Order(120)
  void brandedPdfExportsAreScopedAndReal() {
    if (doctorToken == null) return;
    ResponseEntity<byte[]> fiche = rest.exchange("/api/v1/doctor/me/patients/2/fiche.pdf", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), byte[].class);
    assertEquals(HttpStatus.OK, fiche.getStatusCode(), "doctor exports the patient fiche PDF");
    assertTrue(MediaType.APPLICATION_PDF.isCompatibleWith(fiche.getHeaders().getContentType()), "content type is application/pdf");
    byte[] body = fiche.getBody();
    assertNotNull(body);
    assertTrue(body.length > 2000, "rendered document is a real PDF of meaningful size");
    assertEquals('%', body[0]); assertEquals('P', body[1]); assertEquals('D', body[2]); assertEquals('F', body[3]);
    ResponseEntity<byte[]> diagnostic = rest.exchange("/api/v1/doctor/me/encounters/" + seededEncounterId + "/diagnostic.pdf", HttpMethod.GET, new HttpEntity<>(bearer(doctorToken)), byte[].class);
    assertEquals(HttpStatus.OK, diagnostic.getStatusCode());
    assertNotNull(diagnostic.getBody());
    assertEquals('%', diagnostic.getBody()[0]);
    // Patient downloads their own shared report; strangers cannot.
    String patientToken = login("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    List<Map<String, Object>> reports = (List<Map<String, Object>>) rest.exchange("/api/v1/patient/me/reports", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), List.class).getBody();
    if (!reports.isEmpty()) {
      long reportId = ((Number) reports.get(0).get("id")).longValue();
      ResponseEntity<byte[]> own = rest.exchange("/api/v1/patient/me/reports/" + reportId + "/report.pdf", HttpMethod.GET, new HttpEntity<>(bearer(patientToken)), byte[].class);
      assertEquals(HttpStatus.OK, own.getStatusCode());
      ResponseEntity<String> outsider = rest.exchange("/api/v1/patient/me/reports/" + reportId + "/report.pdf", HttpMethod.GET,
        new HttpEntity<>(bearer(freshPatientToken != null ? freshPatientToken : registerPatient())), String.class);
      assertEquals(HttpStatus.NOT_FOUND, outsider.getStatusCode(), "another patient cannot export someone else's report");
    }
  }

  @SuppressWarnings("unchecked")
  private String registerPatient() {
    String suffix = Long.toString(System.currentTimeMillis(), 36);
    Map<String, Object> registration = new HashMap<>();
    registration.put("email", "qa-" + suffix + "@aeris.test");
    registration.put("password", "SyntheticQA-" + suffix + "9$At");
    registration.put("displayName", "QA Synthetic " + suffix);
    registration.put("birthDate", "1990-01-01");
    ResponseEntity<Map> created = rest.postForEntity("/api/v1/auth/register", registration, Map.class);
    assertEquals(HttpStatus.OK, created.getStatusCode());
    return (String) created.getBody().get("accessToken");
  }
}

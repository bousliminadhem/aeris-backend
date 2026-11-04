package ai.aeris.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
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
 * Clinical documents: visit fiche, prescription, health summary, clinician
 * letters and assistant drafts. Each test creates its own encounter or account.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@EnabledIfEnvironmentVariable(named = "AERIS_DOCTOR_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "AERIS_PATIENT_PASSWORD", matches = ".+")
@SuppressWarnings({"rawtypes", "unchecked"})
class ClinicalDocumentTests {
  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;

  // ---------------- helpers ----------------

  private HttpHeaders bearer(String token) {
    HttpHeaders h = new HttpHeaders();
    if (token != null) h.set("Authorization", "Bearer " + token);
    h.setContentType(MediaType.APPLICATION_JSON);
    return h;
  }
  private String token(String email, String envKey) {
    ResponseEntity<Map> r = rest.postForEntity("/api/v1/auth/login", Map.of("email", email, "password", System.getenv(envKey)), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode(), "login " + email);
    return (String) r.getBody().get("accessToken");
  }
  private ResponseEntity<Map> call(HttpMethod method, String path, String token, Object body) {
    return rest.exchange(path, method, new HttpEntity<>(body, bearer(token)), Map.class);
  }
  private ResponseEntity<byte[]> pdf(HttpMethod method, String path, String token, Object body) {
    return rest.exchange(path, method, new HttpEntity<>(body, bearer(token)), byte[].class);
  }
  private static void assertPdf(ResponseEntity<byte[]> r) {
    assertEquals(HttpStatus.OK, r.getStatusCode());
    assertEquals(MediaType.APPLICATION_PDF, r.getHeaders().getContentType());
    assertEquals("%PDF", new String(r.getBody(), 0, 4));
  }
  private static String text(byte[] pdf) {
    try (PDDocument doc = PDDocument.load(pdf)) { return new PDFTextStripper().getText(doc); }
    catch (Exception e) { throw new AssertionError("unreadable PDF", e); }
  }
  private String strangerToken() {
    String email = "qa.docs." + Long.toString(System.nanoTime(), 36) + "@aeris.test";
    ResponseEntity<Map> r = rest.postForEntity("/api/v1/auth/register",
      Map.of("email", email, "displayName", "QA Documents", "password", "Docs-" + System.nanoTime() + "#aA1"), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    return (String) new HashMap<String, Object>(r.getBody()).get("accessToken");
  }
  private long patientId() { return jdbc.queryForObject("select id from app_user where email='patient@aeris.test'", Long.class); }
  private long openEncounter(String doctor) {
    ResponseEntity<Map> created = call(HttpMethod.POST, "/api/v1/doctor/me/encounters", doctor,
      Map.of("patientId", patientId(), "chiefComplaint", "QA documents check — synthetic", "visitType", "FOLLOW_UP"));
    assertEquals(HttpStatus.OK, created.getStatusCode());
    return ((Number) created.getBody().get("id")).longValue();
  }
  private int audits(String action, String subject, long id) {
    return jdbc.queryForObject("select count(*) from audit_event where action=? and subject_type=? and subject_id=?", Integer.class, action, subject, id);
  }

  // ---------------- tests ----------------

  @Test
  void visitFicheWaitsForReleaseAndStaysWithThePatient() {
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    long encounter = openEncounter(doctor);
    assertEquals(HttpStatus.CONFLICT, pdf(HttpMethod.GET, "/api/v1/doctor/me/encounters/" + encounter + "/visit.pdf", doctor, null).getStatusCode());
    long release = ((Number) call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + encounter + "/release", doctor,
      Map.of("summary", "We reviewed your breathing today.", "nextSteps", "Book a follow-up in two weeks.")).getBody().get("id")).longValue();

    ResponseEntity<byte[]> doctorCopy = pdf(HttpMethod.GET, "/api/v1/doctor/me/encounters/" + encounter + "/visit.pdf", doctor, null);
    assertPdf(doctorCopy);
    String patient = token("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    ResponseEntity<byte[]> patientCopy = pdf(HttpMethod.GET, "/api/v1/patient/me/records/" + release + "/visit.pdf", patient, null);
    assertPdf(patientCopy);
    String body = text(patientCopy.getBody());
    assertTrue(body.contains("We reviewed your breathing today."), "the fiche carries the clinician's own words");
    assertTrue(body.contains("Seek care urgently"), "a fiche always says when to seek urgent care");
    assertEquals(HttpStatus.NOT_FOUND, pdf(HttpMethod.GET, "/api/v1/patient/me/records/" + release + "/visit.pdf", strangerToken(), null).getStatusCode());
    assertEquals(1, audits("VISIT_PDF_EXPORTED_SELF", "patient_release", release));
  }

  @Test
  void prescriptionPdfNeedsASignatureAndPatientsNeedTheRelease() {
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    long encounter = openEncounter(doctor);
    long rx = ((Number) call(HttpMethod.POST, "/api/v1/doctor/me/prescriptions", doctor,
      Map.of("encounterId", encounter, "itemName", "Salbutamol inhaler", "doseText", "100 mcg", "frequencyText", "as needed")).getBody().get("id")).longValue();
    String doctorPath = "/api/v1/doctor/me/prescriptions/" + rx + "/prescription.pdf";
    String patientPath = "/api/v1/patient/me/prescriptions/" + rx + "/prescription.pdf";
    String patient = token("patient@aeris.test", "AERIS_PATIENT_PASSWORD");

    assertEquals(HttpStatus.CONFLICT, pdf(HttpMethod.GET, doctorPath, doctor, null).getStatusCode(), "drafts are not printable");
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/doctor/me/prescriptions/" + rx + "/sign", doctor, Map.of()).getStatusCode());
    ResponseEntity<byte[]> signed = pdf(HttpMethod.GET, doctorPath, doctor, null);
    assertPdf(signed);
    assertTrue(text(signed.getBody()).contains("Not valid for dispensing"), "the prototype never passes for a real prescription");
    assertEquals(HttpStatus.NOT_FOUND, pdf(HttpMethod.GET, patientPath, patient, null).getStatusCode(), "unshared prescriptions stay hidden");
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/doctor/me/prescriptions/" + rx + "/release", doctor, Map.of()).getStatusCode());
    assertPdf(pdf(HttpMethod.GET, patientPath, patient, null));
    assertEquals(HttpStatus.NOT_FOUND, pdf(HttpMethod.GET, patientPath, strangerToken(), null).getStatusCode());
  }

  @Test
  void healthSummaryIsTheCallersOwn() {
    String patient = token("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    assertPdf(pdf(HttpMethod.GET, "/api/v1/patient/me/health-summary.pdf", patient, null));
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    assertEquals(HttpStatus.FORBIDDEN, pdf(HttpMethod.GET, "/api/v1/patient/me/health-summary.pdf", doctor, null).getStatusCode());
    String stranger = strangerToken();
    ResponseEntity<byte[]> empty = pdf(HttpMethod.GET, "/api/v1/patient/me/health-summary.pdf", stranger, null);
    assertPdf(empty);
    assertTrue(text(empty.getBody()).contains("No clinician is assigned yet."), "a new patient sees only their own empty record");
    // An unresolvable @font-face once made every document fall back to Times.
    assertTrue(new String(empty.getBody(), java.nio.charset.StandardCharsets.ISO_8859_1).contains("Urbanist"), "brand fonts are embedded");
  }

  @Test
  void lettersRenderTheCliniciansTextAndRefusePlaceholders() {
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    long encounter = openEncounter(doctor);
    String path = "/api/v1/doctor/me/encounters/" + encounter + "/letter.pdf";
    Map<String, Object> draft = Map.of("kind", "REFERRAL", "recipient", "Dr. QA, Pulmonology", "subject", "Referral for review",
      "body", "Thank you for seeing this patient. [add allergy status] Kind regards.", "assistantDrafted", true);
    assertEquals(HttpStatus.BAD_REQUEST, call(HttpMethod.POST, path, doctor, draft).getStatusCode(), "unfilled placeholders block issuing");

    Map<String, Object> letter = new HashMap<>(draft);
    letter.put("body", "Thank you for seeing this patient for persistent breathlessness on exertion. No known allergies.");
    ResponseEntity<byte[]> issued = pdf(HttpMethod.POST, path, doctor, letter);
    assertPdf(issued);
    String body = text(issued.getBody());
    assertTrue(body.contains("persistent breathlessness on exertion"));
    assertTrue(body.contains("edited and approved by the signing clinician"), "assistant provenance is stated");
    assertEquals(1, audits("CLINICAL_LETTER_ISSUED_REFERRAL", "encounter", encounter));
    assertEquals(HttpStatus.BAD_REQUEST, call(HttpMethod.POST, path, doctor, Map.of("kind", "PRESCRIPTION", "subject", "x", "body", "y")).getStatusCode());
    String patient = token("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    assertEquals(HttpStatus.FORBIDDEN, call(HttpMethod.POST, path, patient, letter).getStatusCode());
  }

  @Test
  void assistantDraftsAreReturnedButNeverStored() {
    String doctor = token("doctor@aeris.test", "AERIS_DOCTOR_PASSWORD");
    long encounter = openEncounter(doctor);
    ResponseEntity<Map> draft = call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + encounter + "/release/draft", doctor, Map.of());
    if (draft.getStatusCode() == HttpStatus.OK) {
      assertTrue(draft.getBody().containsKey("summary") && draft.getBody().containsKey("warningSigns"));
      assertNotNull(draft.getBody().get("model"));
    } else {
      assertTrue(List.of(HttpStatus.SERVICE_UNAVAILABLE, HttpStatus.BAD_GATEWAY, HttpStatus.TOO_MANY_REQUESTS).contains(draft.getStatusCode()),
        "no assistant means an honest error, never a canned draft: " + draft.getStatusCode());
    }
    assertEquals(0, jdbc.queryForObject("select count(*) from patient_release where encounter_id=?", Integer.class, encounter), "a draft is never shared");

    call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + encounter + "/release", doctor, Map.of("summary", "We reviewed your breathing today."));
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + encounter + "/release/draft", doctor, Map.of()).getStatusCode());
  }

  @Test
  void patientReportPdfCarriesNoUnreviewedModelText() {
    String patient = token("patient@aeris.test", "AERIS_PATIENT_PASSWORD");
    long report = ((Number) call(HttpMethod.POST, "/api/v1/patient/me/reports/symptom-check", patient,
      Map.of("symptoms", List.of("COUGH_DRY"), "durationDays", 2)).getBody().get("id")).longValue();
    ResponseEntity<byte[]> mine = pdf(HttpMethod.GET, "/api/v1/patient/me/reports/" + report + "/report.pdf", patient, null);
    assertPdf(mine);
    assertFalse(text(mine.getBody()).toLowerCase().contains("ai narrative"), "patients never receive unreviewed model text");
  }
}

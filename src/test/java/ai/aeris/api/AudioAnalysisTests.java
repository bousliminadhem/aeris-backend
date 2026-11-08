package ai.aeris.api;

import ai.aeris.api.service.AudioAnalysisService;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Lung-sound analysis against a stub worker that speaks the real contract
 * (docs/engineering/AUDIO_WORKER_INTEGRATION.md §3). The stub runs as a real
 * HTTP server, so the multipart request, token, retries and error mapping are
 * all exercised end to end through the upload endpoints.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@EnabledIfEnvironmentVariable(named = "AERIS_DOCTOR_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "AERIS_PATIENT_PASSWORD", matches = ".+")
@SuppressWarnings({"rawtypes", "unchecked"})
class AudioAnalysisTests {
  static final String TOKEN = "stub-worker-token";
  /** What the stub answers to /predict/audio. */
  enum Mode { COMPLETED_LITT, COMPLETED_AKG, ABSTAINED, UNSUPPORTED, DOWN, SLOW, NOT_READY_TWICE }
  static volatile Mode mode = Mode.COMPLETED_LITT;
  static final AtomicInteger predictCalls = new AtomicInteger();
  static final AtomicInteger readyCalls = new AtomicInteger();
  static final List<String> requests = new CopyOnWriteArrayList<>();
  static final HttpServer stub;
  static {
    try {
      stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) { throw new IllegalStateException(e); }
    stub.createContext("/ready", ex -> {
      int n = readyCalls.incrementAndGet();
      boolean authed = ("Bearer " + TOKEN).equals(ex.getRequestHeaders().getFirst("Authorization"));
      if (!authed) { reply(ex, 401, "{\"detail\":{\"code\":\"UNAUTHORIZED\",\"message\":\"x\"}}"); return; }
      if (mode == Mode.DOWN || (mode == Mode.NOT_READY_TWICE && n <= 2)) { reply(ex, 503, "{\"detail\":{\"code\":\"NOT_READY\",\"message\":\"model loading\"}}"); return; }
      reply(ex, 200, "{\"status\":\"ready\",\"model_version\":\"respiratory-audio-ast-b2-foldens-v2\"}");
    });
    stub.createContext("/predict/audio", ex -> {
      predictCalls.incrementAndGet();
      String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
      requests.add(body);
      switch (mode) {
        case UNSUPPORTED -> reply(ex, 415, "{\"detail\":{\"code\":\"UNSUPPORTED_AUDIO\",\"message\":\"could not decode audio\"}}");
        case ABSTAINED -> reply(ex, 200, result("ABSTAINED", "Litt3200", true, "null", "null", "[]", "[\"SIGNAL_TOO_QUIET\"]"));
        case COMPLETED_AKG -> reply(ex, 200, result("COMPLETED", "AKGC417L", true, "false", "true", "[]", "[]"));
        case SLOW -> { try { Thread.sleep(2500); } catch (InterruptedException ignored) { } reply(ex, 200, result("COMPLETED", "Litt3200", true, "null", "true", "[\"crackles\"]", "[]")); }
        default -> reply(ex, 200, result("COMPLETED", "Litt3200", true, "null", "true", "[\"crackles\"]", "[]"));
      }
    });
    stub.start();
  }
  static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "application/json");
    ex.sendResponseHeaders(status, bytes.length);
    ex.getResponseBody().write(bytes);
    ex.close();
  }
  static String result(String status, String device, boolean validated, String crackles, String wheezes, String lowConfidence, String reasons) {
    String segments = status.equals("ABSTAINED") ? "[]"
      : "[{\"start_s\":0.0,\"end_s\":2.5,\"p_normal\":0.2,\"p_crackles\":0.1,\"p_wheezes\":0.6,\"p_both\":0.1,\"predicted\":\"wheezes\"}]";
    return "{\"api_version\":\"1\",\"job_id\":\"1\",\"task\":\"respiratory_sound_classification\",\"latency_ms\":12.0,"
      + "\"intended_use\":\"Acoustic observation for clinician review. Not a diagnosis.\",\"input_sha256\":\"abc123\","
      + "\"device\":\"" + device + "\",\"device_validated\":" + validated + ",\"mode\":\"unannotated_windows\","
      + "\"quality\":{\"sample_rate_hz\":4000,\"duration_s\":15.0},\"label_names\":[\"normal\",\"crackles\",\"wheezes\",\"both\"],"
      + "\"provenance\":{\"model_version\":\"respiratory-audio-ast-b2-foldens-v2\"},"
      + "\"status\":\"" + status + "\",\"abstain_reasons\":" + reasons + ",\"segments\":" + segments + ","
      + "\"recording_summary\":{\"n_segments\":1,\"score_crackles\":0.3,\"crackles_present\":" + crackles + ",\"score_wheezes\":0.7,"
      + "\"wheezes_present\":" + wheezes + ",\"low_confidence_outputs\":" + lowConfidence + ",\"thresholds\":{\"crackles\":0.658,\"wheezes\":0.533}}}";
  }

  @DynamicPropertySource
  static void worker(DynamicPropertyRegistry registry) {
    registry.add("aeris.audio-worker.url", () -> "http://127.0.0.1:" + stub.getAddress().getPort());
    registry.add("aeris.audio-worker.token", () -> TOKEN);
    registry.add("aeris.audio-worker.timeout-seconds", () -> "1");
    registry.add("aeris.audio-worker.retry-backoff-ms", () -> "50,50,50");
    // Never pick up jobs queued by the dev API that shares this database.
    registry.add("aeris.audio-worker.recover-on-start", () -> "false");
  }
  @AfterAll static void stopStub() { stub.stop(0); }

  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;
  @Autowired AudioAnalysisService service;

  @BeforeEach void reset() { mode = Mode.COMPLETED_LITT; readyCalls.set(0); }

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
  private String nurse() {
    String pw = System.getenv("AERIS_NURSE_PASSWORD");
    return login("nurse@aeris.test", pw == null || pw.isBlank() ? System.getenv("AERIS_DOCTOR_PASSWORD") : pw);
  }
  private long encounter(String token) {
    long patient = jdbc.queryForObject("select id from app_user where email='patient@aeris.test'", Long.class);
    ResponseEntity<Map> r = rest.exchange("/api/v1/doctor/me/encounters", HttpMethod.POST,
      new HttpEntity<>(Map.of("patientId", patient, "chiefComplaint", "QA lung-sound analysis — synthetic", "visitType", "FOLLOW_UP"), bearer(token)), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    return ((Number) r.getBody().get("id")).longValue();
  }
  /** A small valid-looking WAV body; the stub does not decode it. */
  private static byte[] wav() {
    byte[] b = new byte[2048];
    System.arraycopy("RIFF".getBytes(), 0, b, 0, 4);
    System.arraycopy("WAVE".getBytes(), 0, b, 8, 4);
    return b;
  }
  private ResponseEntity<Map> upload(String path, String token, String kind, String device, String contentType) {
    var parts = new LinkedMultiValueMap<String, Object>();
    HttpHeaders fileHeaders = new HttpHeaders();
    fileHeaders.setContentType(MediaType.parseMediaType(contentType));
    parts.add("file", new HttpEntity<>(new ByteArrayResource(wav()) { @Override public String getFilename() { return "lungs.wav"; } }, fileHeaders));
    parts.add("kind", kind);
    if (device != null) parts.add("device", device);
    HttpHeaders h = new HttpHeaders();
    h.set("Authorization", "Bearer " + token);
    h.setContentType(MediaType.MULTIPART_FORM_DATA);
    return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(parts, h), Map.class);
  }
  private long uploadDoctor(String token, long enc, String kind, String device) {
    ResponseEntity<Map> r = upload("/api/v1/doctor/me/encounters/" + enc + "/audio", token, kind, device, "audio/wav");
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    return ((Number) r.getBody().get("id")).longValue();
  }
  private List<Map<String,Object>> jobs(long audioId) {
    return jdbc.queryForList("select id,status,error_code,model_version,attempts from ai_job where feature_key='RESPIRATORY_AUDIO' and subject_type='audio_recording' and subject_id=? order by id", audioId);
  }
  /** Waits until the latest job of a recording leaves QUEUED/PROCESSING. */
  private Map<String,Object> settled(long audioId) throws InterruptedException {
    for (int i = 0; i < 150; i++) {
      List<Map<String,Object>> js = jobs(audioId);
      if (!js.isEmpty()) {
        Map<String,Object> last = js.get(js.size() - 1);
        String s = (String) last.get("status");
        if (!s.equals("QUEUED") && !s.equals("PROCESSING")) return last;
      }
      Thread.sleep(100);
    }
    fail("analysis job for audio " + audioId + " did not settle");
    return null;
  }
  private Map<String,Object> analysisInChart(String path, String token, long audioId) {
    ResponseEntity<Map> chart = rest.exchange(path, HttpMethod.GET, new HttpEntity<>(bearer(token)), Map.class);
    assertEquals(HttpStatus.OK, chart.getStatusCode());
    for (Object o : (List<?>) chart.getBody().get("audio")) {
      Map<String,Object> row = (Map<String,Object>) o;
      if (((Number) row.get("id")).longValue() == audioId) return (Map<String,Object>) row.get("analysis");
    }
    fail("audio " + audioId + " missing from chart");
    return null;
  }

  // ---------------- tests ----------------

  @Test
  void litt3200SuccessStoresFullResultAndCrackleNegativeStaysCannotRuleOut() throws Exception {
    String doc = doctor();
    long enc = encounter(doc);
    long started = System.currentTimeMillis();
    long audio = uploadDoctor(doc, enc, "AUSCULTATION", "Litt3200");
    assertTrue(System.currentTimeMillis() - started < 5000, "the upload never waits for inference");
    Map<String,Object> job = settled(audio);
    assertEquals("COMPLETED", job.get("status"));
    assertEquals("respiratory-audio-ast-b2-foldens-v2", job.get("model_version"));
    // The full worker JSON is kept, with its provenance and input hash.
    Map<String,Object> stored = jdbc.queryForMap("select json_extract(result_json,'$.provenance.model_version') mv, json_extract(source_refs,'$.input_sha256') sha, json_extract(source_refs,'$.audio_recording_id') aid from ai_result where job_id=?", job.get("id"));
    assertEquals("\"respiratory-audio-ast-b2-foldens-v2\"", String.valueOf(stored.get("mv")));
    assertEquals("\"abc123\"", String.valueOf(stored.get("sha")));
    assertEquals(String.valueOf(audio), String.valueOf(stored.get("aid")));
    assertEquals("READY", jdbc.queryForObject("select status from audio_recording where id=?", String.class, audio));
    assertEquals(15.0, jdbc.queryForObject("select duration_seconds from audio_recording where id=?", Double.class, audio), 0.001, "worker-measured length is kept when none was uploaded");
    // The worker got the stethoscope and job id, and nothing that identifies the patient.
    String sent = requests.get(requests.size() - 1);
    assertTrue(sent.contains("name=\"device\"\r\n\r\nLitt3200"));
    assertTrue(sent.contains("name=\"job_id\"\r\n\r\n" + job.get("id")));
    assertFalse(sent.contains("Maya") || sent.contains("patient@aeris.test") || sent.contains("QA lung-sound"));
    // Doctor chart: full result; null crackle on the Littmann 3200 is "cannot rule out", never "no crackles".
    Map<String,Object> a = analysisInChart("/api/v1/doctor/me/encounters/" + enc, doc, audio);
    assertEquals("COMPLETED", a.get("status"));
    assertNull(((Map<String,Object>) a.get("summary")).get("crackles_present"));
    assertFalse(((List<?>) a.get("segments")).isEmpty());
    String line = (String) a.get("summaryText");
    assertTrue(line.contains("Wheezes detected"), line);
    assertTrue(line.contains("Crackles: cannot rule out"), line);
    assertFalse(line.toLowerCase().contains("no crackles"), line);
    assertFalse(line.toLowerCase().contains("normal"), line);
    // Timeline and audit entries were written.
    assertEquals(1, jdbc.queryForObject("select count(*) from encounter_event where encounter_id=? and event_type='AUDIO_ANALYZED'", Integer.class, enc));
    assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where action='AUDIO_ANALYZED' and subject_type='ai_job' and subject_id=?", Integer.class, job.get("id")));
  }

  @Test
  void akgCrackleNegativeCarriesTheMissWarning() throws Exception {
    mode = Mode.COMPLETED_AKG;
    String doc = doctor();
    long enc = encounter(doc);
    long audio = uploadDoctor(doc, enc, "AUSCULTATION", "AKGC417L");
    assertEquals("COMPLETED", settled(audio).get("status"));
    String line = (String) analysisInChart("/api/v1/doctor/me/encounters/" + enc, doc, audio).get("summaryText");
    assertTrue(line.contains("No crackles detected. This model misses many crackles; this does not rule them out"), line);
    assertTrue(line.contains("Wheezes detected"), line);
  }

  @Test
  void abstainedShowsReasonsAndNoFinding() throws Exception {
    mode = Mode.ABSTAINED;
    String doc = doctor();
    long enc = encounter(doc);
    long audio = uploadDoctor(doc, enc, "AUSCULTATION", "Litt3200");
    assertEquals("ABSTAINED", settled(audio).get("status"));
    Map<String,Object> a = analysisInChart("/api/v1/doctor/me/encounters/" + enc, doc, audio);
    assertEquals(List.of("SIGNAL_TOO_QUIET"), a.get("abstainReasons"));
    String line = (String) a.get("summaryText");
    assertTrue(line.startsWith("Not analysable: re-record"), line);
    assertFalse(line.contains("detected") || line.toLowerCase().contains("normal"), line);
  }

  @Test
  void unsupportedAudioFailsAtOnceWithoutRetry() throws Exception {
    mode = Mode.UNSUPPORTED;
    String doc = doctor();
    long enc = encounter(doc);
    int before = predictCalls.get();
    long audio = uploadDoctor(doc, enc, "AUSCULTATION", "Litt3200");
    Map<String,Object> job = settled(audio);
    assertEquals("FAILED", job.get("status"));
    assertEquals("UNSUPPORTED_AUDIO", job.get("error_code"));
    assertEquals(1, predictCalls.get() - before, "4xx answers are not retried");
    assertEquals(1, jdbc.queryForObject("select count(*) from encounter_event where encounter_id=? and event_type='AUDIO_ANALYSIS_FAILED'", Integer.class, enc));
    assertEquals(0, jdbc.queryForObject("select count(*) from ai_result where job_id=?", Integer.class, job.get("id")), "no result for a failed job");
  }

  @Test
  void workerDownFailsAsUnavailableAndRetryWorksOnceItIsBack() throws Exception {
    mode = Mode.DOWN;
    String doc = doctor();
    long enc = encounter(doc);
    long audio = uploadDoctor(doc, enc, "AUSCULTATION", "Litt3200");
    Map<String,Object> failed = settled(audio);
    assertEquals("FAILED", failed.get("status"));
    assertEquals("WORKER_UNAVAILABLE", failed.get("error_code"));
    assertEquals(4, ((Number) failed.get("attempts")).intValue(), "first try plus 3 retries");
    assertEquals("Audio analysis is currently unavailable. Listen to the recording.",
      analysisInChart("/api/v1/doctor/me/encounters/" + enc, doc, audio).get("summaryText"));
    // The recording itself is intact and playable.
    assertEquals(HttpStatus.OK, rest.exchange("/api/v1/doctor/me/media/audio/" + audio, HttpMethod.GET, new HttpEntity<>(bearer(doc)), byte[].class).getStatusCode());
    mode = Mode.COMPLETED_LITT;
    ResponseEntity<Map> rerun = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/audio/" + audio + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(doc)), Map.class);
    assertEquals(HttpStatus.OK, rerun.getStatusCode());
    assertEquals("COMPLETED", settled(audio).get("status"));
    List<Map<String,Object>> history = jobs(audio);
    assertEquals(2, history.size(), "a re-run is a new job; the failed one stays as history");
    assertEquals("FAILED", history.get(0).get("status"));
  }

  @Test
  void notReadyIsRetriedWithBackoffAndTimeoutsFail() throws Exception {
    mode = Mode.NOT_READY_TWICE;
    String doc = doctor();
    long enc = encounter(doc);
    long audio = uploadDoctor(doc, enc, "AUSCULTATION", "Litt3200");
    Map<String,Object> job = settled(audio);
    assertEquals("COMPLETED", job.get("status"), "503 NOT_READY then OK completes");
    assertEquals(3, ((Number) job.get("attempts")).intValue());

    mode = Mode.SLOW; // answers after 2.5 s; client timeout is 1 s
    long slow = uploadDoctor(doc, enc, "AUSCULTATION", "Litt3200");
    Map<String,Object> timedOut = settled(slow);
    assertEquals("FAILED", timedOut.get("status"));
    assertEquals("WORKER_UNAVAILABLE", timedOut.get("error_code"));
  }

  @Test
  void voiceIsNeverSentAndCannotBeRerun() throws Exception {
    String doc = doctor();
    long enc = encounter(doc);
    int before = predictCalls.get();
    long voice = uploadDoctor(doc, enc, "VOICE", "Litt3200");
    Thread.sleep(400);
    assertTrue(jobs(voice).isEmpty(), "voice recordings never create a job");
    assertEquals(before, predictCalls.get());
    assertNull(jdbc.queryForObject("select device from audio_recording where id=?", String.class, voice), "no stethoscope on a voice recording");
    ResponseEntity<String> rerun = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/audio/" + voice + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(doc)), String.class);
    assertEquals(HttpStatus.CONFLICT, rerun.getStatusCode());
  }

  @Test
  void duplicateUploadsAndRepeatedQueueingStayIdempotent() throws Exception {
    String doc = doctor();
    long enc = encounter(doc);
    long first = uploadDoctor(doc, enc, "AUSCULTATION", "Litt3200");
    long second = uploadDoctor(doc, enc, "AUSCULTATION", "Litt3200");
    assertNotEquals(first, second);
    assertEquals("COMPLETED", settled(first).get("status"));
    assertEquals("COMPLETED", settled(second).get("status"));
    assertEquals(1, jobs(first).size(), "one job per recording");
    assertEquals(1, jobs(second).size(), "one job per recording");
    long jobId = ((Number) jobs(first).get(0).get("id")).longValue();
    int doctorId = jdbc.queryForObject("select id from app_user where email='doctor@aeris.test'", Integer.class);
    assertEquals(jobId, service.enqueue(first, doctorId), "queueing again returns the existing job");
    assertEquals(1, jobs(first).size());
    ResponseEntity<String> rerun = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/audio/" + first + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(doc)), String.class);
    assertEquals(HttpStatus.CONFLICT, rerun.getStatusCode(), "a finished result is never overwritten");
    assertEquals(1, jdbc.queryForObject("select count(*) from ai_result where job_id=?", Integer.class, jobId));
  }

  @Test
  void roleRulesNurseSeesSummaryOnlyPatientNothingStrangerNotFound() throws Exception {
    String doc = doctor();
    long enc = encounter(doc);
    // Bad stethoscope values are rejected before anything is stored.
    ResponseEntity<Map> bad = upload("/api/v1/doctor/me/encounters/" + enc + "/audio", doc, "AUSCULTATION", "iPhone", "audio/wav");
    assertEquals(HttpStatus.BAD_REQUEST, bad.getStatusCode());

    String nurse = nurse();
    boolean nurseAssigned = jdbc.queryForObject("select count(*) from nurse_patient_assignment n join app_user u on u.id=n.nurse_id join encounter e on e.patient_id=n.patient_id where u.email='nurse@aeris.test' and e.id=?", Integer.class, enc) > 0;
    long audio;
    if (nurseAssigned) {
      ResponseEntity<Map> up = upload("/api/v1/nurse/me/encounters/" + enc + "/audio", nurse, "AUSCULTATION", "Meditron", "audio/wav");
      assertEquals(HttpStatus.OK, up.getStatusCode(), String.valueOf(up.getBody()));
      audio = ((Number) up.getBody().get("id")).longValue();
    } else {
      audio = uploadDoctor(doc, enc, "AUSCULTATION", "Meditron");
    }
    assertEquals("COMPLETED", settled(audio).get("status"));
    if (nurseAssigned) {
      Map<String,Object> a = analysisInChart("/api/v1/nurse/me/encounters/" + enc, nurse, audio);
      assertEquals("COMPLETED", a.get("status"));
      assertNotNull(a.get("summaryText"));
      assertNull(a.get("summary"), "no scores for nursing");
      assertNull(a.get("segments"), "no segments for nursing");
      ResponseEntity<String> nurseRerun = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/audio/" + audio + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(nurse)), String.class);
      assertEquals(HttpStatus.FORBIDDEN, nurseRerun.getStatusCode(), "re-run is clinician-only");
    }
    // Patients never reach a chart or the analysis.
    String patient = login("patient@aeris.test", System.getenv("AERIS_PATIENT_PASSWORD"));
    assertEquals(HttpStatus.FORBIDDEN, rest.exchange("/api/v1/doctor/me/encounters/" + enc, HttpMethod.GET, new HttpEntity<>(bearer(patient)), String.class).getStatusCode());
    String records = rest.exchange("/api/v1/patient/me/records", HttpMethod.GET, new HttpEntity<>(bearer(patient)), String.class).getBody();
    assertFalse(records != null && (records.contains("summaryText") || records.contains("respiratory-audio")), "no analysis in patient records");
    // Unassigned encounter or recording: non-disclosing 404.
    assertEquals(HttpStatus.NOT_FOUND, rest.exchange("/api/v1/doctor/me/encounters/987654321/audio/" + audio + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(doc)), String.class).getStatusCode());
    long otherEnc = encounter(doc);
    assertEquals(HttpStatus.NOT_FOUND, rest.exchange("/api/v1/doctor/me/encounters/" + otherEnc + "/audio/" + audio + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(doc)), String.class).getStatusCode(),
      "a recording is only reachable through its own encounter");
  }
}

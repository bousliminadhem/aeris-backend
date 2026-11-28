package ai.aeris.api;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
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
 * Chest X-ray analysis end to end through the upload endpoint, the job queue, the database and the
 * chart, against a stub worker speaking the real contract (the client itself is also covered by
 * CxrWorkerClientTests and, against the real worker, CxrWorkerLiveTests). Needs the dev MySQL
 * database, like AudioAnalysisTests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@EnabledIfEnvironmentVariable(named = "AERIS_DOCTOR_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "AERIS_PATIENT_PASSWORD", matches = ".+")
@SuppressWarnings({"rawtypes", "unchecked"})
class ImagingAnalysisTests {
  static final String TOKEN = "stub-cxr-token";
  enum Mode { FLAGGED, ABSTAINED, DOWN }
  static volatile Mode mode = Mode.FLAGGED;
  static final AtomicInteger predictCalls = new AtomicInteger();
  static final HttpServer stub;
  static {
    try { stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); }
    catch (IOException e) { throw new IllegalStateException(e); }
    stub.createContext("/ready", ex -> {
      if (!("Bearer " + TOKEN).equals(ex.getRequestHeaders().getFirst("Authorization"))) { CxrWorkerClientTests.reply(ex, 401, "{}"); return; }
      if (mode == Mode.DOWN) { CxrWorkerClientTests.reply(ex, 503, "{\"detail\":{\"code\":\"NOT_READY\",\"message\":\"x\"}}"); return; }
      CxrWorkerClientTests.reply(ex, 200, "{\"status\":\"ready\",\"model_version\":\"aeris-cxr-m1-densenet121-ens3-ccd9e508\"}");
    });
    stub.createContext("/predict/cxr", ex -> {
      predictCalls.incrementAndGet();
      String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
      String jobId = body.replaceAll("(?s).*name=\"job_id\"\r\n\r\n([0-9]+)\r\n.*", "$1");
      if (mode == Mode.ABSTAINED) {
        CxrWorkerClientTests.reply(ex, 200, "{\"jobId\":\"" + jobId + "\",\"modelVersion\":\"aeris-cxr-m1-densenet121-ens3-ccd9e508\",\"status\":\"ABSTAINED\","
          + "\"findings\":[],\"qualityFlags\":[{\"code\":\"near_uniform\",\"severity\":\"abstain\",\"message\":\"x\"}],\"heatmapRefs\":[]}");
      } else CxrWorkerClientTests.reply(ex, 200, CxrWorkerClientTests.completed(jobId));
    });
    stub.createContext("/heatmaps/", ex -> {
      byte[] png = {(byte) 0x89, 'P', 'N', 'G', 9, 9};
      ex.getResponseHeaders().set("Content-Type", "image/png");
      ex.sendResponseHeaders(200, png.length);
      ex.getResponseBody().write(png);
      ex.close();
    });
    stub.start();
  }
  @DynamicPropertySource
  static void worker(DynamicPropertyRegistry registry) {
    registry.add("aeris.cxr-worker.url", () -> "http://127.0.0.1:" + stub.getAddress().getPort());
    registry.add("aeris.cxr-worker.token", () -> TOKEN);
    registry.add("aeris.cxr-worker.timeout-seconds", () -> "2");
    registry.add("aeris.cxr-worker.retry-backoff-ms", () -> "50,50,50");
    registry.add("aeris.cxr-worker.recover-on-start", () -> "false");
  }
  @AfterAll static void stopStub() { stub.stop(0); }

  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach void reset() { mode = Mode.FLAGGED; }

  private HttpHeaders bearer(String token) {
    HttpHeaders h = new HttpHeaders();
    h.set("Authorization", "Bearer " + token);
    h.setContentType(MediaType.APPLICATION_JSON);
    return h;
  }
  private String doctor() {
    ResponseEntity<Map> r = rest.postForEntity("/api/v1/auth/login", Map.of("email", "doctor@aeris.test", "password", System.getenv("AERIS_DOCTOR_PASSWORD")), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    return (String) r.getBody().get("accessToken");
  }
  private long encounter(String token) {
    long patient = jdbc.queryForObject("select id from app_user where email='patient@aeris.test'", Long.class);
    ResponseEntity<Map> r = rest.exchange("/api/v1/doctor/me/encounters", HttpMethod.POST,
      new HttpEntity<>(Map.of("patientId", patient, "chiefComplaint", "QA chest X-ray analysis — synthetic", "visitType", "FOLLOW_UP"), bearer(token)), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode());
    return ((Number) r.getBody().get("id")).longValue();
  }
  private long upload(String token, long enc, String contentType, String view) {
    var parts = new LinkedMultiValueMap<String, Object>();
    HttpHeaders fh = new HttpHeaders();
    fh.setContentType(MediaType.parseMediaType(contentType));
    byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0};
    parts.add("file", new HttpEntity<>(new ByteArrayResource(png) { @Override public String getFilename() { return "cxr.png"; } }, fh));
    HttpHeaders h = new HttpHeaders();
    h.set("Authorization", "Bearer " + token);
    h.setContentType(MediaType.MULTIPART_FORM_DATA);
    String path = "/api/v1/doctor/me/encounters/" + enc + "/imaging" + (view == null ? "" : "?viewPosition=" + view);
    ResponseEntity<Map> r = rest.exchange(path, HttpMethod.POST, new HttpEntity<>(parts, h), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    return ((Number) r.getBody().get("id")).longValue();
  }
  private List<Map<String,Object>> jobs(long imagingId) {
    return jdbc.queryForList("select id,status,error_code,model_version,attempts from ai_job where feature_key='CHEST_XRAY' and subject_type='imaging_study' and subject_id=? order by id", imagingId);
  }
  private Map<String,Object> settled(long imagingId) throws InterruptedException {
    for (int i = 0; i < 150; i++) {
      List<Map<String,Object>> js = jobs(imagingId);
      if (!js.isEmpty()) {
        Map<String,Object> last = js.get(js.size() - 1);
        String s = (String) last.get("status");
        if (!s.equals("QUEUED") && !s.equals("PROCESSING")) return last;
      }
      Thread.sleep(100);
    }
    fail("imaging job did not settle");
    return null;
  }
  private Map<String,Object> chartRow(String token, long enc, long imagingId) {
    ResponseEntity<Map> chart = rest.exchange("/api/v1/doctor/me/encounters/" + enc, HttpMethod.GET, new HttpEntity<>(bearer(token)), Map.class);
    for (Object o : (List<?>) chart.getBody().get("imaging")) {
      Map<String,Object> row = (Map<String,Object>) o;
      if (((Number) row.get("id")).longValue() == imagingId) return row;
    }
    fail("study missing from chart");
    return null;
  }

  @Test
  void flaggedResultIsStoredWithOverlayAndShownInTheChart() throws Exception {
    String doc = doctor();
    long enc = encounter(doc);
    long study = upload(doc, enc, "image/png", "PA");
    Map<String,Object> job = settled(study);
    assertEquals("COMPLETED", job.get("status"));
    assertEquals("aeris-cxr-m1-densenet121-ens3-ccd9e508", job.get("model_version"));
    assertEquals("READY", jdbc.queryForObject("select status from imaging_study where id=?", String.class, study));
    Map<String,Object> a = (Map<String,Object>) chartRow(doc, enc, study).get("analysis");
    assertEquals(List.of("Pneumothorax"), a.get("flagged"));
    assertEquals("Flagged for review: Pneumothorax.", a.get("summaryText"));
    Map<String,Object> overlay = ((List<Map<String,Object>>) a.get("overlays")).get(0);
    assertEquals(true, overlay.get("available"));
    ResponseEntity<byte[]> png = rest.exchange("/api/v1/" + overlay.get("path"), HttpMethod.GET, new HttpEntity<>(bearer(doc)), byte[].class);
    assertEquals(HttpStatus.OK, png.getStatusCode());
    assertEquals((byte) 0x89, png.getBody()[0]);
    assertEquals(1, jdbc.queryForObject("select count(*) from encounter_event where encounter_id=? and event_type='IMAGING_ANALYZED'", Integer.class, enc));
    ResponseEntity<String> again = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/imaging/" + study + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(doc)), String.class);
    assertEquals(HttpStatus.CONFLICT, again.getStatusCode(), "a finished result is never overwritten");
  }

  @Test
  void abstentionAndUnavailableWorkerAreExplicit() throws Exception {
    String doc = doctor();
    long enc = encounter(doc);
    mode = Mode.ABSTAINED;
    long poor = upload(doc, enc, "image/png", "AP");
    assertEquals("ABSTAINED", settled(poor).get("status"));
    assertTrue(((String) ((Map<String,Object>) chartRow(doc, enc, poor).get("analysis")).get("summaryText")).startsWith("Not analysable"));
    mode = Mode.DOWN;
    long down = upload(doc, enc, "image/png", "PA");
    Map<String,Object> failed = settled(down);
    assertEquals("FAILED", failed.get("status"));
    assertEquals("WORKER_UNAVAILABLE", failed.get("error_code"));
    mode = Mode.FLAGGED;
    assertEquals(HttpStatus.OK, rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/imaging/" + down + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(doc)), Map.class).getStatusCode());
    assertEquals("COMPLETED", settled(down).get("status"));
    assertEquals(2, jobs(down).size(), "a re-run is a new job");
  }

  @Test
  void lateralAndDicomAreStoredButNeverSent() throws Exception {
    String doc = doctor();
    long enc = encounter(doc);
    int before = predictCalls.get();
    long lateral = upload(doc, enc, "image/png", "LATERAL");
    Thread.sleep(400);
    assertTrue(jobs(lateral).isEmpty());
    assertEquals(before, predictCalls.get());
    assertEquals("LATERAL_VIEW", chartRow(doc, enc, lateral).get("analysisSkipped"));
    ResponseEntity<String> rerun = rest.exchange("/api/v1/doctor/me/encounters/" + enc + "/imaging/" + lateral + "/analysis", HttpMethod.POST, new HttpEntity<>(bearer(doc)), String.class);
    assertEquals(HttpStatus.CONFLICT, rerun.getStatusCode());
  }

}

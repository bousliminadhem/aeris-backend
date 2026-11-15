package ai.aeris.api;

import ai.aeris.api.service.CxrResult;
import ai.aeris.api.service.CxrWorkerClient;
import ai.aeris.api.service.CxrWorkerClient.WorkerException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * CXR worker client and result contract against a stub that speaks the real worker contract
 * (computer_vision/src/cxr/serve/app.py). No Spring context and no database: these always run.
 */
class CxrWorkerClientTests {
  static final String TOKEN = "stub-cxr-token";
  static final AtomicReference<String> mode = new AtomicReference<>("OK");
  static final AtomicReference<String> lastPredict = new AtomicReference<>("");
  static final HttpServer stub;
  static {
    try { stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); }
    catch (IOException e) { throw new IllegalStateException(e); }
    stub.createContext("/ready", ex -> {
      if (!("Bearer " + TOKEN).equals(ex.getRequestHeaders().getFirst("Authorization"))) { reply(ex, 401, "{\"detail\":{\"code\":\"UNAUTHORIZED\",\"message\":\"x\"}}"); return; }
      if (mode.get().equals("LOADING")) { reply(ex, 503, "{\"detail\":{\"code\":\"NOT_READY\",\"message\":\"loading\"}}"); return; }
      reply(ex, 200, "{\"status\":\"ready\",\"model_version\":\"aeris-cxr-m1-densenet121-ens3-ccd9e508\"}");
    });
    stub.createContext("/predict/cxr", ex -> {
      lastPredict.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
      switch (mode.get()) {
        case "DICOM" -> reply(ex, 415, "{\"detail\":{\"code\":\"UNSUPPORTED_IMAGE\",\"message\":\"DICOM\"}}");
        case "BOOM" -> reply(ex, 500, "{}");
        default -> reply(ex, 200, completed("77"));
      }
    });
    stub.createContext("/heatmaps/", ex -> {
      if (ex.getRequestURI().getPath().equals("/heatmaps/77/Pneumothorax.png")) {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};
        ex.getResponseHeaders().set("Content-Type", "image/png");
        ex.sendResponseHeaders(200, png.length);
        ex.getResponseBody().write(png);
        ex.close();
      } else reply(ex, 404, "{\"detail\":{\"code\":\"HEATMAP_NOT_FOUND\",\"message\":\"x\"}}");
    });
    stub.start();
  }
  static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
    byte[] b = json.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "application/json");
    ex.sendResponseHeaders(status, b.length);
    ex.getResponseBody().write(b);
    ex.close();
  }
  static String finding(String name, double p, double t) {
    return "{\"name\":\"" + name + "\",\"score\":0.1,\"probability\":" + p + ",\"threshold\":" + t + ",\"label\":\"" + (p >= t ? "positive" : "negative") + "\",\"calibrated\":true}";
  }
  static String completed(String jobId) {
    return "{\"jobId\":\"" + jobId + "\",\"encounterId\":null,\"inputHash\":\"abc\",\"modelVersion\":\"aeris-cxr-m1-densenet121-ens3-ccd9e508\","
      + "\"preprocessingVersion\":\"pp-v1-gray-pad-box\",\"createdAt\":\"2026-11-15T17:00:00+00:00\",\"status\":\"COMPLETED\",\"latencyMs\":800.0,"
      + "\"findings\":[" + finding("Pneumonia", 0.004, 0.005) + "," + finding("Pneumothorax", 0.21, 0.015) + "," + finding("Atelectasis", 0.02, 0.053) + ","
      + finding("Consolidation", 0.01, 0.017) + "," + finding("Edema", 0.002, 0.013) + ",{\"name\":\"No Finding\",\"probability\":0.3,\"threshold\":null,\"label\":\"negative\",\"calibrated\":false}],"
      + "\"qualityFlags\":[{\"code\":\"frontal_view_assumed\",\"severity\":\"info\",\"message\":\"x\"}],"
      + "\"heatmapRefs\":[{\"finding\":\"Pneumothorax\",\"url\":\"/heatmaps/" + jobId + "/Pneumothorax.png\",\"relevance\":\"high\"}]}";
  }
  @AfterAll static void stop() { stub.stop(0); }
  @BeforeEach void reset() { mode.set("OK"); }

  CxrWorkerClient client(String token) { return new CxrWorkerClient("http://127.0.0.1:" + stub.getAddress().getPort() + "/", token, 5); }

  @Test
  void completedAnswerIsParsedAndOnlyBytesAndJobIdAreSent() throws Exception {
    CxrWorkerClient c = client(TOKEN);
    c.checkReady();
    String body = c.predict(new byte[]{1, 2, 3}, "study.png", "image/png", 77);
    assertTrue(lastPredict.get().contains("name=\"job_id\"\r\n\r\n77"));
    assertTrue(lastPredict.get().contains("Content-Type: image/png"));
    CxrResult r = CxrResult.parse(body, 77);
    assertEquals("COMPLETED", r.status());
    assertEquals("aeris-cxr-m1-densenet121-ens3-ccd9e508", r.modelVersion());
    assertEquals(List.of("Pneumothorax"), r.flaggedFindings());
    assertEquals("abc", r.inputHash());
    assertArrayEquals(new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2, 3}, c.heatmap("77", "Pneumothorax"));
    assertEquals("READY", c.readiness().get("state"));
  }

  @Test
  void errorsAreClassifiedLikeTheOtherWorkers() throws Exception {
    WorkerException auth = assertThrows(WorkerException.class, () -> client("wrong").checkReady());
    assertFalse(auth.retryable);
    assertEquals("WORKER_AUTH", auth.code);
    assertEquals("MISCONFIGURED", client("wrong").readiness().get("state"));
    mode.set("LOADING");
    WorkerException loading = assertThrows(WorkerException.class, () -> client(TOKEN).checkReady());
    assertTrue(loading.retryable, "503 NOT_READY is retried");
    assertEquals("LOADING", client(TOKEN).readiness().get("state"));
    mode.set("DICOM");
    WorkerException dicom = assertThrows(WorkerException.class, () -> client(TOKEN).predict(new byte[]{1}, "s.png", "image/png", 1));
    assertFalse(dicom.retryable);
    assertEquals("UNSUPPORTED_IMAGE", dicom.code);
    mode.set("BOOM");
    assertTrue(assertThrows(WorkerException.class, () -> client(TOKEN).predict(new byte[]{1}, "s.png", "image/png", 1)).retryable);
    WorkerException gone = assertThrows(WorkerException.class, () -> client(TOKEN).heatmap("77", "Edema"));
    assertEquals("HEATMAP_NOT_FOUND", gone.code);
    WorkerException down = assertThrows(WorkerException.class, () -> new CxrWorkerClient("http://127.0.0.1:1", TOKEN, 1).checkReady());
    assertTrue(down.retryable);
    assertEquals("UNAVAILABLE", new CxrWorkerClient("http://127.0.0.1:1", TOKEN, 1).readiness().get("state"));
  }

  @Test
  void contractViolationsAreRejectedNotStored() {
    assertEquals("BAD_RESPONSE", assertThrows(WorkerException.class, () -> CxrResult.parse("not json", 77)).code);
    assertEquals("BAD_RESPONSE", assertThrows(WorkerException.class, () -> CxrResult.parse(completed("78"), 77)).code, "answer for another job");
    assertThrows(WorkerException.class, () -> CxrResult.parse(completed("77").replace("\"COMPLETED\"", "\"ok\""), 77));
    assertThrows(WorkerException.class, () -> CxrResult.parse(completed("77").replace("\"name\":\"Edema\"", "\"name\":\"Other\""), 77));
    assertThrows(WorkerException.class, () -> CxrResult.parse(completed("77").replace("\"probability\":0.21", "\"probability\":1.5"), 77));
    String abstained = "{\"jobId\":\"77\",\"modelVersion\":\"m\",\"status\":\"ABSTAINED\",\"findings\":[],\"qualityFlags\":[{\"code\":\"near_uniform\",\"severity\":\"abstain\",\"message\":\"x\"}]}";
    assertDoesNotThrow(() -> CxrResult.parse(abstained, 77));
  }

  @Test
  void summarySentencesNeverClaimNormality() {
    String none = CxrResult.sentence("COMPLETED", List.of(), null);
    assertTrue(none.contains("not an assurance of normality"), none);
    assertEquals("Flagged for review: Pneumothorax, Edema.", CxrResult.sentence("COMPLETED", List.of("Pneumothorax", "Edema"), null));
    assertTrue(CxrResult.sentence("ABSTAINED", List.of(), null).startsWith("Not analysable"));
    assertTrue(CxrResult.sentence("FAILED", List.of(), "WORKER_UNAVAILABLE").contains("unavailable"));
    for (String s : List.of(none, CxrResult.sentence("ABSTAINED", List.of(), null))) assertFalse(s.toLowerCase().matches(".*\\bnormal\\b(?! ity).*") && !s.contains("normality"), s);
  }
}

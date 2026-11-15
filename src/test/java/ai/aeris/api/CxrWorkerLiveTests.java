package ai.aeris.api;

import ai.aeris.api.service.CxrResult;
import ai.aeris.api.service.CxrWorkerClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Spring's CXR client against the REAL worker (no stub, no database).
 *
 * <p>Start the worker from the computer_vision repo, then run:
 * <pre>
 *   AERIS_CXR_WORKER_TOKEN=t python -m cxr.serve --worker
 *   AERIS_CXR_WORKER_LIVE_URL=http://127.0.0.1:8014 AERIS_CXR_WORKER_TOKEN=t \
 *   AERIS_CXR_LIVE_IMAGE=/path/to/frontal.png ./mvnw test -Dtest=CxrWorkerLiveTests
 * </pre>
 * Skipped when AERIS_CXR_WORKER_LIVE_URL is not set.
 */
@EnabledIfEnvironmentVariable(named = "AERIS_CXR_WORKER_LIVE_URL", matches = ".+")
class CxrWorkerLiveTests {
  @Test
  void realWorkerAnswersTheContractThatSpringStores() throws Exception {
    String token = System.getenv().getOrDefault("AERIS_CXR_WORKER_TOKEN", "");
    CxrWorkerClient client = new CxrWorkerClient(System.getenv("AERIS_CXR_WORKER_LIVE_URL"), token, 120);
    Map<String,Object> ready = client.readiness();
    assertEquals("READY", ready.get("state"), "start the worker with: python -m cxr.serve --worker");
    assertTrue(String.valueOf(ready.get("modelVersion")).startsWith("aeris-cxr-m1-"));

    Path image = Path.of(System.getenv("AERIS_CXR_LIVE_IMAGE"));
    long jobId = 900000 + (System.currentTimeMillis() % 100000);
    String body = client.predict(Files.readAllBytes(image), "study.png", "image/png", jobId);
    CxrResult r = CxrResult.parse(body, jobId);
    assertTrue(CxrResult.STATUSES.contains(r.status()));
    assertNotNull(r.inputHash());
    assertEquals("pp-v1-gray-pad-box", r.preprocessingVersion());
    System.out.println("[live] status=" + r.status() + " flagged=" + r.flaggedFindings() + " latencyMs=" + r.latencyMs());
    for (String finding : r.flaggedFindings()) {
      byte[] png = client.heatmap(r.workerJobId(), finding);
      assertTrue(png.length > 100 && png[0] == (byte) 0x89 && png[1] == 'P', "overlay for " + finding + " is a PNG");
    }

    byte[] junk = "not an image".getBytes();
    CxrResult abstained = CxrResult.parse(client.predict(junk, "study.png", "image/png", jobId + 1), jobId + 1);
    assertEquals("ABSTAINED", abstained.status());
    assertTrue(abstained.flaggedFindings().isEmpty());
  }
}

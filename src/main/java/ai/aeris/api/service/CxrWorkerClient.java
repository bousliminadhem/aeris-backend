package ai.aeris.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * HTTP client for the chest X-ray worker (FastAPI, {@code computer_vision} repo, port 8016).
 *
 * <p>Holds no state about jobs and never touches the database, so it can be tested
 * against a stub or the real worker without MySQL. Conventions are the platform's
 * worker conventions (see {@link AudioAnalysisService}):
 * <ul>
 *   <li>{@code Authorization: Bearer <token>} on every call when a token is configured;</li>
 *   <li>errors are {@code {"detail":{"code":"UPPER_SNAKE","message":"..."}}};</li>
 *   <li>5xx (including 503 NOT_READY), timeouts and refused connections are worth a retry;
 *       401/403 and other 4xx end the job at once.</li>
 * </ul>
 * Only the image bytes and Spring's job id leave the API: no patient identifiers.
 */
@Component
public class CxrWorkerClient {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** A worker answer that ends or retries the job; {@code code} is what lands in {@code ai_job.error_code}. */
  public static final class WorkerException extends Exception {
    public final boolean retryable;
    public final String code;
    public WorkerException(boolean retryable, String code, String message) {
      super(message);
      this.retryable = retryable;
      this.code = code;
    }
  }

  private final String url;
  private final String token;
  private final int timeoutSeconds;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  public CxrWorkerClient(@Value("${aeris.cxr-worker.url:http://localhost:8016}") String url,
      @Value("${aeris.cxr-worker.token:}") String token,
      @Value("${aeris.cxr-worker.timeout-seconds:60}") int timeoutSeconds) {
    this.url = url.replaceAll("/+$", "");
    this.token = token == null ? "" : token.trim();
    this.timeoutSeconds = timeoutSeconds;
  }

  /** 200 or a {@link WorkerException}: 503 while the models load is retryable. */
  public void checkReady() throws WorkerException, InterruptedException {
    HttpResponse<String> r = send(get("/ready", Duration.ofSeconds(10)), HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() != 200) throw classify(r.statusCode(), r.body());
  }

  /** Raw JSON answer of {@code POST /predict/cxr}; validated by {@link CxrResult#parse}. */
  public String predict(byte[] image, String fileName, String contentType, long jobId) throws WorkerException, InterruptedException {
    String boundary = "aeris-" + UUID.randomUUID();
    ByteArrayOutputStream out = new ByteArrayOutputStream(image.length + 1024);
    try {
      out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"job_id\"\r\n\r\n" + jobId + "\r\n").getBytes(StandardCharsets.UTF_8));
      out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n"
        + "Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
      out.write(image);
      out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) { throw new IllegalStateException(e); }
    HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url + "/predict/cxr"))
      .timeout(Duration.ofSeconds(timeoutSeconds))
      .header("Content-Type", "multipart/form-data; boundary=" + boundary)
      .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
    if (!token.isEmpty()) b.header("Authorization", "Bearer " + token);
    HttpResponse<String> r = send(b.build(), HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() == 200) return r.body();
    throw classify(r.statusCode(), r.body());
  }

  /** PNG bytes of one Grad-CAM overlay. The worker keeps them in memory only for recent jobs. */
  public byte[] heatmap(String workerJobId, String finding) throws WorkerException, InterruptedException {
    String path = "/heatmaps/" + enc(workerJobId) + "/" + enc(finding) + ".png";
    HttpResponse<byte[]> r = send(get(path, Duration.ofSeconds(10)), HttpResponse.BodyHandlers.ofByteArray());
    if (r.statusCode() == 200) return r.body();
    throw classify(r.statusCode(), new String(r.body(), StandardCharsets.UTF_8));
  }

  /** Readiness for the model page: READY, LOADING (503), MISCONFIGURED (401/403) or UNAVAILABLE. Never throws. */
  public Map<String,Object> readiness() {
    Map<String,Object> out = new LinkedHashMap<>();
    String state = "UNAVAILABLE";
    Object modelVersion = null;
    try {
      HttpResponse<String> r = http.send(get("/ready", Duration.ofSeconds(4)), HttpResponse.BodyHandlers.ofString());
      if (r.statusCode() == 200) {
        state = "READY";
        modelVersion = MAPPER.readValue(r.body(), Map.class).get("model_version");
      } else if (r.statusCode() == 503) state = "LOADING";
      else if (r.statusCode() == 401 || r.statusCode() == 403) state = "MISCONFIGURED";
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Exception ignored) { }
    out.put("state", state);
    out.put("modelVersion", modelVersion == null ? null : String.valueOf(modelVersion));
    return out;
  }

  private HttpRequest get(String path, Duration timeout) {
    HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url + path)).timeout(timeout).GET();
    if (!token.isEmpty()) b.header("Authorization", "Bearer " + token);
    return b.build();
  }

  private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws WorkerException, InterruptedException {
    try {
      return http.send(request, handler);
    } catch (java.net.http.HttpTimeoutException e) {
      throw new WorkerException(true, "WORKER_UNAVAILABLE", "timed out");
    } catch (IOException e) {
      throw new WorkerException(true, "WORKER_UNAVAILABLE", "not reachable");
    }
  }

  /** Non-200 answer → retry (5xx) or fail now (4xx), keeping the worker's error code. */
  static WorkerException classify(int status, String body) {
    String code = "WORKER_ERROR";
    try {
      Object detail = MAPPER.readValue(body, Map.class).get("detail");
      if (detail instanceof Map<?,?> m && m.get("code") instanceof String c && c.matches("[A-Z_]{2,40}")) code = c;
    } catch (Exception ignored) { }
    if (status >= 500) return new WorkerException(true, "WORKER_UNAVAILABLE", status == 503 ? "model not ready" : "HTTP " + status);
    if (status == 401 || status == 403) return new WorkerException(false, "WORKER_AUTH", "The imaging analysis service rejected the server's credentials.");
    return new WorkerException(false, code, messageFor(code));
  }

  static String messageFor(String code) {
    return switch (code) {
      case "UNSUPPORTED_IMAGE" -> "This image format cannot be analysed. Upload a PNG or JPEG frontal chest radiograph.";
      case "FILE_TOO_LARGE" -> "The image is too large to analyse (25 MB maximum).";
      case "EMPTY_FILE" -> "The image file is empty.";
      case "HEATMAP_NOT_FOUND" -> "The model focus overlay was no longer available.";
      default -> "The imaging analysis service rejected the image.";
    };
  }

  private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }
}

package ai.aeris.api.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Groq LLM client (OpenAI-compatible chat completions). Temperature-knotted to
 * grounded answers: low temperature, bounded tokens, hard timeout. When no key
 * is configured the client reports "unavailable" and callers return the honest
 * no-assistant state — answers are never faked.
 */
@Component
public class LlmService {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(LlmService.class);
  private final String apiKey;
  private final String model;
  private final String url;
  private final int timeoutSeconds;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int MAX_QUESTION = 800;
  private static final int MAX_TOKENS = 900;
  private static final double TEMPERATURE = 0.25;
  // simple sliding-window rate limiter: userId -> timestamps
  private static final Map<Long,List<Instant>> HITS = new ConcurrentHashMap<>();
  private static final int RATE_LIMIT = 12;
  private static final Duration RATE_WINDOW = Duration.ofMinutes(1);

  public LlmService(@Value("${aeris.llm.api-key}") String apiKey,
             @Value("${aeris.llm.model}") String model,
             @Value("${aeris.llm.url}") String url,
             @Value("${aeris.llm.timeout-seconds}") int timeoutSeconds) {
    this.apiKey = apiKey == null ? "" : apiKey.trim();
    this.model = model;
    this.url = url;
    this.timeoutSeconds = timeoutSeconds;
  }

  public boolean available() { return !apiKey.isBlank(); }

  /** Simple per-user rate limit; keeps a demo humane on shared keys. */
  public void limit(long user) {
    Instant now = Instant.now();
    List<Instant> hits = HITS.computeIfAbsent(user, k -> new ArrayList<>());
    synchronized (hits) {
      hits.removeIf(t -> t.isBefore(now.minus(RATE_WINDOW)));
      if (hits.size() >= RATE_LIMIT) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Assistant rate limit — try again in a minute");
      hits.add(now);
    }
  }

  public record Exchange(String question, List<Map<String,Object>> messages) { }

  /** Grounded completion: caller builds the full message list (system + context + question). */
  public Map<String,Object> complete(List<Map<String,String>> messages) {
    try {
      Map<String,Object> payload = new LinkedHashMap<>();
      payload.put("model", model);
      payload.put("messages", messages);
      payload.put("temperature", TEMPERATURE);
      payload.put("max_tokens", MAX_TOKENS);
      if (model != null && (model.contains("2.5-flash") && !model.contains("lite"))) {
        payload.put("reasoning_effort", "none");
      }
      log.info("Sending LLM request to {} with model '{}'", url, model);
      HttpRequest request = HttpRequest.newBuilder()
        .uri(URI.create(url))
        .timeout(Duration.ofSeconds(timeoutSeconds))
        .header("Authorization", "Bearer " + apiKey)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload)))
        .build();
      HttpResponse<String> response = null;
      for (int attempt = 1; attempt <= 3; attempt++) {
        response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) break;
        if (response.statusCode() == 503 || response.statusCode() == 429) {
          log.warn("LLM upstream returned HTTP {} on model {} (attempt {}/3). Retrying...", response.statusCode(), model, attempt);
          if (attempt < 3) {
            try { Thread.sleep(2000L * attempt); } catch (InterruptedException ignored) {}
            continue;
          }
        }
        break;
      }
      if (response == null || response.statusCode() == 429) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Model is busy — try again shortly");
      if (response.statusCode() != 200) {
        log.error("LLM upstream error {} on URL {}: {}", response.statusCode(), url, response.body());
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Assistant upstream unavailable");
      }
      Map<String,Object> body = MAPPER.readValue(response.body(), Map.class);
      List<Object> choices = (List<Object>) body.get("choices");
      if (choices == null || choices.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Assistant returned no answer");
      Map<String,Object> choice = (Map<String,Object>) choices.get(0);
      Map<String,Object> message = (Map<String,Object>) choice.get("message");
      return Map.of(
        "content", String.valueOf(message.get("content")),
        "model", model,
        "finishReason", String.valueOf(choice.getOrDefault("finish_reason", "stop")));
    } catch (ResponseStatusException e) {
      throw e;
    } catch (Exception e) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Assistant upstream unavailable");
    }
  }

  public static int maxQuestionLength() { return MAX_QUESTION; }
}

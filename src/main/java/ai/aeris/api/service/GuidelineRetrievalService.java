package ai.aeris.api.service;

import ai.aeris.api.dto.GuidelineDtos.RagResultItem;
import ai.aeris.api.dto.GuidelineDtos.RagSearchResponse;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Retrieval over the NLP worker's hybrid index (port 8014). The worker returns
 * only chunk ids and scores; this service re-reads every chunk from MySQL and
 * re-validates that it is still ACTIVE and its document still APPROVED, so a
 * retired or edited chunk can never leak through a stale index.
 *
 * <p>Honest failure path: disabled or unreachable worker → empty list, never an
 * exception, mirroring {@link LlmService#available()}.
 */
@Service
public class GuidelineRetrievalService {
  private static final Logger log = LoggerFactory.getLogger(GuidelineRetrievalService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper()
      .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  private final JdbcTemplate db;
  private final String url;
  private final String token;
  private final int timeoutSeconds;
  private final boolean ragEnabled;
  private final HttpClient http;

  public GuidelineRetrievalService(JdbcTemplate db,
      @Value("${aeris.nlp-worker.url:http://localhost:8014}") String url,
      @Value("${aeris.nlp-worker.token:}") String token,
      @Value("${aeris.nlp-worker.timeout-seconds:5}") int timeoutSeconds,
      @Value("${aeris.nlp-worker.rag.enabled:true}") boolean ragEnabled) {
    this.db = db;
    this.url = url.replaceAll("/+$", "");
    this.token = token == null ? "" : token.trim();
    this.timeoutSeconds = timeoutSeconds;
    this.ragEnabled = ragEnabled;
    this.http = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(Math.min(timeoutSeconds, 3)))
        .build();
  }

  public boolean enabled() { return ragEnabled; }

  /**
   * Returns chunks re-validated against MySQL. Each entry carries chunkId,
   * section, documentTitle, content, score (and a convenience "label").
   */
  @SuppressWarnings("unchecked")
  /**
   * Retrieval scoped to the organization of the given user. The user id is resolved
   * to its organization via {@code app_user}; an unknown user yields no results.
   */
  public List<Map<String, Object>> searchForUser(String query, int topK, long userId) {
    List<Map<String, Object>> out = new ArrayList<>();
    if (!ragEnabled) return out;
    if (query == null || query.isBlank()) return out;
    if (topK <= 0) topK = 5;
    Long org = resolveUserOrganization(userId);
    if (org == null) return out;
    List<Map<String, Object>> hits = callWorker(query, topK * 3);
    for (Map<String, Object> hit : hits) {
      Object idObj = hit.get("chunkId");
      if (idObj == null) idObj = hit.get("chunk_id");
      if (idObj == null) continue;
      long chunkId;
      try { chunkId = ((Number) idObj).longValue(); } catch (Exception e) { continue; }
      Double score = null;
      Object s = hit.get("score");
      if (s instanceof Number n) score = n.doubleValue();
      Map<String, Object> row;
      try {
        String sql = "select c.id as chunkId, c.section, c.content, d.title as documentTitle "
            + "from guideline_chunk c join guideline_document d on d.id=c.document_id "
            + "where c.id=? and c.status='ACTIVE' and d.status='APPROVED'";
        List<Object> args = new ArrayList<>();
        args.add(chunkId);
        if (org != null) { sql += " and d.organization_id=?"; args.add(org); }
        row = db.queryForMap(sql, args.toArray());
      } catch (Exception e) {
        // chunk missing/retired/edited, not approved, or outside the caller's org → drop silently
        continue;
      }
      LinkedHashMap<String, Object> entry = new LinkedHashMap<>(row);
      entry.put("chunkId", chunkId);
      if (score != null) entry.put("score", score);
      out.add(entry);
      if (out.size() >= topK) break;
    }
    return out;
  }

  /**
   * Retrieval scoped directly to an organization id (no user resolution).
   */
  public List<Map<String, Object>> searchForOrg(String query, int topK, long organizationId) {
    List<Map<String, Object>> out = new ArrayList<>();
    if (!ragEnabled) return out;
    if (query == null || query.isBlank()) return out;
    if (topK <= 0) topK = 5;
    List<Map<String, Object>> hits = callWorker(query, topK * 3);
    for (Map<String, Object> hit : hits) {
      Object idObj = hit.get("chunkId");
      if (idObj == null) idObj = hit.get("chunk_id");
      if (idObj == null) continue;
      long chunkId;
      try { chunkId = ((Number) idObj).longValue(); } catch (Exception e) { continue; }
      Double score = null;
      Object s = hit.get("score");
      if (s instanceof Number n) score = n.doubleValue();
      Map<String, Object> row;
      try {
        row = db.queryForMap(
            "select c.id as chunkId, c.section, c.content, d.title as documentTitle "
                + "from guideline_chunk c join guideline_document d on d.id=c.document_id "
                + "where c.id=? and c.status='ACTIVE' and d.status='APPROVED' and d.organization_id=?",
            chunkId, organizationId);
      } catch (Exception e) {
        continue;
      }
      LinkedHashMap<String, Object> entry = new LinkedHashMap<>(row);
      entry.put("chunkId", chunkId);
      if (score != null) entry.put("score", score);
      out.add(entry);
      if (out.size() >= topK) break;
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> callWorker(String query, int topK) {
    if (token == null || token.isBlank()) {
      log.warn("nlp-worker token not configured — skipping guideline retrieval");
      return List.of();
    }
    try {
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("query", query);
      body.put("topK", topK);
      body.put("top_k", topK);
      String json = MAPPER.writeValueAsString(body);
      HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url + "/rag/search"))
          .version(HttpClient.Version.HTTP_1_1)
          .timeout(Duration.ofSeconds(timeoutSeconds))
          .header("Content-Type", "application/json")
          .header("X-Aeris-Worker-Token", token)
          .header("Authorization", "Bearer " + token)
          .POST(HttpRequest.BodyPublishers.ofString(json, java.nio.charset.StandardCharsets.UTF_8));
      log.info("Querying NLP worker /rag/search at {} (query length={} chars, topK={})", url, query.length(), topK);
      HttpResponse<String> response = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        log.warn("NLP worker /rag/search returned HTTP {}: {}", response.statusCode(), response.body());
        return List.of();
      }
      RagSearchResponse parsed = MAPPER.readValue(response.body(), RagSearchResponse.class);
      if (Boolean.FALSE.equals(parsed.indexed())) {
        log.warn("NLP worker index is not built");
        return List.of();
      }
      if (parsed.results() == null) return List.of();
      List<Map<String, Object>> out = new ArrayList<>();
      for (RagResultItem item : parsed.results()) {
        if (item.chunkId() != null) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("chunkId", item.chunkId());
          if (item.score() != null) {
            m.put("score", item.score());
          }
          out.add(m);
        }
      }
      return out;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return List.of();
    } catch (Exception e) {
      log.warn("NLP worker unreachable: {}", e.getMessage());
      return List.of();
    }
  }

  /** Resolve a user id to its organization; unknown user → null (no results). */
  private Long resolveUserOrganization(long userId) {
    try {
      return db.queryForObject("select organization_id from app_user where id=?", Long.class, userId);
    } catch (Exception ignored) {
      return null;
    }
  }
}

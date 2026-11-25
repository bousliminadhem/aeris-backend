package ai.aeris.api.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Tool surface for the grounded assistant: exposes guideline retrieval to the
 * model as a citable source. Results are appended to the current turn's packet
 * citations as new S# entries so the server-side citation check keeps them.
 */
@Service
public class AssistantToolService {
  private static final ThreadLocal<Map<String, Object>> CURRENT_PACKET = new ThreadLocal<>();

  private final GuidelineRetrievalService retrieval;

  public AssistantToolService(GuidelineRetrievalService retrieval) { this.retrieval = retrieval; }

  /** Bind the packet for the current turn so tool results can be appended. */
  public static void setCurrentPacket(Map<String, Object> packet) { CURRENT_PACKET.set(packet); }

  public static void clearCurrentPacket() { CURRENT_PACKET.remove(); }

  /**
   * Scoped retrieval. {@code userId} must be a real doctor id; there is no
   * unscoped path. A non-positive id returns no results.
   */
  public List<Map<String, Object>> searchGuidelines(String query, long userId) {
    List<Map<String, Object>> results = (userId > 0)
        ? retrieval.searchForUser(query, 5, userId)
        : List.of();
    List<Map<String, Object>> out = new ArrayList<>();
    Map<String, Object> packet = CURRENT_PACKET.get();
    List<Map<String, Object>> citations = null;
    List<Object> citationIds = null;
    int next = 1;
    if (packet != null) {
      Object c = packet.get("citations");
      if (c instanceof List<?> list) {
        citations = new ArrayList<>((List<Map<String, Object>>) (List<?>) list);
        packet.put("citations", citations);
        next = citations.size() + 1;
      }
      Object ids = packet.get("citationIds");
      if (ids instanceof List<?> list) {
        citationIds = new ArrayList<>(list);
        packet.put("citationIds", citationIds);
      }
    }
    for (Map<String, Object> r : results) {
      String id = "S" + next;
      String label = String.valueOf(r.getOrDefault("section", "Guideline"));
      String doc = String.valueOf(r.getOrDefault("documentTitle", "Guideline"));
      String content = String.valueOf(r.getOrDefault("content", ""));
      Map<String, Object> cite = new LinkedHashMap<>();
      cite.put("id", id);
      cite.put("label", doc + " - " + label);
      cite.put("detail", content.length() > 200 ? content.substring(0, 200) + "..." : content);
      if (citations != null) citations.add(cite);
      if (citationIds != null) citationIds.add(id);
      next++;
      Map<String, Object> toolRow = new LinkedHashMap<>();
      toolRow.put("id", id);
      toolRow.put("chunkId", r.get("chunkId"));
      toolRow.put("section", r.get("section"));
      toolRow.put("documentTitle", r.get("documentTitle"));
      toolRow.put("content", content);
      out.add(toolRow);
    }
    if (packet != null && !out.isEmpty()) {
      packet.put("retrievedGuidelines", out);
    }
    return out;
  }
}
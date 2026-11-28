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
    Map<String, Object> packet = CURRENT_PACKET.get();
    String effectiveQuery = enrichQuery(query, packet);
    List<Map<String, Object>> results = (userId > 0)
        ? retrieval.searchForUser(effectiveQuery, 5, userId)
        : List.of();
    List<Map<String, Object>> out = new ArrayList<>();
    List<Map<String, Object>> citations = null;
    List<Object> citationIds = null;
    int maxIndex = 0;
    if (packet != null) {
      Object c = packet.get("citations");
      if (c instanceof List<?> list) {
        citations = new ArrayList<>();
        for (Object item : list) {
          if (item instanceof Map<?, ?> m) {
            Map<String, Object> map = new LinkedHashMap<>();
            m.forEach((k, v) -> map.put(String.valueOf(k), v));
            citations.add(map);
            Object idObj = map.get("id");
            if (idObj instanceof String idStr && idStr.startsWith("S")) {
              try {
                int val = Integer.parseInt(idStr.substring(1));
                if (val > maxIndex) maxIndex = val;
              } catch (NumberFormatException ignored) {}
            }
          }
        }
        packet.put("citations", citations);
      }
      Object ids = packet.get("citationIds");
      if (ids instanceof List<?> list) {
        citationIds = new ArrayList<>(list);
        for (Object idItem : list) {
          if (idItem instanceof String idStr && idStr.startsWith("S")) {
            try {
              int val = Integer.parseInt(idStr.substring(1));
              if (val > maxIndex) maxIndex = val;
            } catch (NumberFormatException ignored) {}
          }
        }
        packet.put("citationIds", citationIds);
      }
    }
    int next = maxIndex + 1;
    for (Map<String, Object> r : results) {
      String id = "S" + next;
      Object secObj = r.get("section");
      String secStr = (secObj == null || String.valueOf(secObj).isBlank()) ? "" : String.valueOf(secObj).trim();
      if ("null".equalsIgnoreCase(secStr) || secStr.contains("COPYRIGHTED MATERIAL")) {
        secStr = "";
      }
      String label = secStr.isEmpty() ? "Clinical Guidance" : secStr;
      String doc = String.valueOf(r.getOrDefault("documentTitle", "Guideline"));
      String content = String.valueOf(r.getOrDefault("content", ""));
      Map<String, Object> cite = new LinkedHashMap<>();
      cite.put("id", id);
      cite.put("label", doc + " (" + label + ")");
      cite.put("detail", content.length() > 200 ? content.substring(0, 200) + "..." : content);
      if (citations != null) citations.add(cite);
      if (citationIds != null) citationIds.add(id);
      next++;
      Map<String, Object> toolRow = new LinkedHashMap<>();
      toolRow.put("id", id);
      toolRow.put("chunkId", r.get("chunkId"));
      toolRow.put("section", label);
      toolRow.put("documentTitle", r.get("documentTitle"));
      toolRow.put("content", content);
      out.add(toolRow);
    }
    if (packet != null && !out.isEmpty()) {
      packet.put("retrievedGuidelines", out);
    }
    return out;
  }

  private String enrichQuery(String query, Map<String, Object> packet) {
    if (packet == null || query == null) return query;
    String normalizedQuery = query.toLowerCase(java.util.Locale.ROOT);
    boolean asksCxr = containsAny(normalizedQuery, "cxr", "chest x-ray", "chest xray", "chest radiograph", "imaging", "radiograph");
    boolean asksAudio = containsAny(normalizedQuery, "lung sound", "auscultation", "wheeze", "wheezes", "crackle", "crackles", "stethoscope");
    boolean asksCardiac = containsAny(normalizedQuery, "cardiac risk", "heart risk", "coronary", "cardiovascular", "heart-risk");
    StringBuilder extra = new StringBuilder();
    Object encObj = packet.get("encounter");
    if (encObj instanceof Map<?, ?> enc && !asksCxr && !asksAudio && !asksCardiac) {
      Object cc = enc.get("chiefComplaint");
      if (cc != null && !String.valueOf(cc).isBlank()) {
        extra.append(" ").append(cc);
      }
    }
    Object notesObj = packet.get("notesText");
    if (notesObj != null && !asksCxr && !asksAudio && !asksCardiac) {
      String notes = String.valueOf(notesObj).replaceAll("\\[.*?\\]:?", " ").trim();
      if (!notes.isBlank()) {
        extra.append(" ").append(notes.length() > 300 ? notes.substring(0, 300) : notes);
      }
    }
    Object imagingObj = packet.get("imagingEvidence");
    if ((asksCxr || (!asksAudio && !asksCardiac)) && imagingObj instanceof List<?> studies) {
      for (Object studyObj : studies) {
        if (!(studyObj instanceof Map<?, ?> study) || !"COMPLETED".equals(study.get("analysisStatus"))) continue;
        Object flaggedObj = study.get("flagged");
        if (flaggedObj instanceof List<?> flagged && !flagged.isEmpty()) {
          extra.append(" chest radiograph finding terms ");
          for (Object finding : flagged) extra.append(String.valueOf(finding)).append(' ');
          if (Boolean.TRUE.equals(study.get("simulated"))) extra.append("(synthetic demo fixture, not patient image evidence) ");
        }
      }
    }
    Object audioObj = packet.get("audioEvidence");
    if ((asksAudio || (!asksCxr && !asksCardiac)) && audioObj instanceof List<?> recordings) {
      for (Object item : recordings) {
        if (!(item instanceof Map<?,?> recording) || !"COMPLETED".equals(recording.get("analysisStatus"))) continue;
        extra.append(" lung sound auscultation findings ").append(String.valueOf(recording.get("summaryText"))).append(' ');
        if (Boolean.TRUE.equals(recording.get("simulated"))) extra.append("synthetic demo fixture ");
      }
    }
    Object cardiacObj = packet.get("cardiacRiskAssessment");
    if ((asksCardiac || (!asksCxr && !asksAudio)) && cardiacObj instanceof Map<?,?> assessment && "COMPLETED".equals(assessment.get("status"))) {
      extra.append(" cardiovascular tabular risk assessment profile ")
          .append(String.valueOf(assessment.get("profile"))).append(" score ").append(String.valueOf(assessment.get("probability"))).append(' ');
      Object inputsObj = assessment.get("inputs");
      if (inputsObj instanceof Map<?,?> inputs) inputs.forEach((k,v) -> extra.append(String.valueOf(k)).append(' ').append(String.valueOf(v)).append(' '));
      if (Boolean.TRUE.equals(assessment.get("simulated"))) {
        extra.append("synthetic demo fixture, not patient evidence ");
      }
    }
    String extraStr = extra.toString().trim();
    if (extraStr.isEmpty()) return query;
    return (query + " " + extraStr).trim();
  }

  private boolean containsAny(String text, String... terms) {
    for (String term : terms) if (text.contains(term)) return true;
    return false;
  }
}

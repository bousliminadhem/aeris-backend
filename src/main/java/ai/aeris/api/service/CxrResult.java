package ai.aeris.api.service;

import ai.aeris.api.service.CxrWorkerClient.WorkerException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A validated chest X-ray worker answer. Anything that does not match the contract
 * fails the job with {@code BAD_RESPONSE} rather than storing a half-understood result.
 *
 * <p>Contract (worker {@code computer_vision/src/cxr/serve/app.py}): jobId, inputHash,
 * modelVersion, preprocessingVersion, status (COMPLETED | ABSTAINED), findings
 * [{name, score, probability, threshold, label, calibrated}], qualityFlags
 * [{code, severity, message}], heatmapRefs [{finding, url, relevance}], createdAt, latencyMs.
 */
public record CxrResult(String status, String modelVersion, String preprocessingVersion, String inputHash,
    String workerJobId, List<Map<String,Object>> findings, List<Map<String,Object>> qualityFlags,
    List<String> flaggedFindings, Object latencyMs, String raw) {

  /** The five served targets, in display order. "No Finding" is derived by the display rule, not a target. */
  public static final List<String> TARGETS = List.of("Pneumonia", "Pneumothorax", "Atelectasis", "Consolidation", "Edema");
  public static final Set<String> STATUSES = Set.of("COMPLETED", "ABSTAINED");
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @SuppressWarnings("unchecked")
  public static CxrResult parse(String body, long expectedJobId) throws WorkerException {
    Map<String,Object> m;
    try { m = MAPPER.readValue(body, Map.class); }
    catch (Exception e) { throw bad("The imaging analysis service returned an unreadable answer."); }
    String status = String.valueOf(m.get("status"));
    if (!STATUSES.contains(status)) throw bad("The imaging analysis service returned an unknown status.");
    if (m.get("modelVersion") == null) throw bad("The imaging analysis answer has no model version.");
    String jobId = String.valueOf(m.get("jobId"));
    if (!jobId.equals(String.valueOf(expectedJobId))) throw bad("The imaging analysis answer belongs to another job.");
    List<Map<String,Object>> findings = m.get("findings") instanceof List<?> l ? (List<Map<String,Object>>) l : List.of();
    List<Map<String,Object>> flags = m.get("qualityFlags") instanceof List<?> l ? (List<Map<String,Object>>) l : List.of();
    if (status.equals("COMPLETED")) {
      List<String> names = new ArrayList<>();
      for (Map<String,Object> f : findings) names.add(String.valueOf(f.get("name")));
      if (!names.containsAll(TARGETS)) throw bad("The imaging analysis answer is missing findings.");
      for (Map<String,Object> f : findings) {
        if (!TARGETS.contains(String.valueOf(f.get("name")))) continue;
        if (!(f.get("probability") instanceof Number p) || p.doubleValue() < 0 || p.doubleValue() > 1
            || !(f.get("threshold") instanceof Number) || !Set.of("positive", "negative").contains(String.valueOf(f.get("label"))))
          throw bad("The imaging analysis answer has an invalid finding.");
      }
    }
    List<String> flagged = new ArrayList<>();
    for (Map<String,Object> f : findings) {
      String name = String.valueOf(f.get("name"));
      if (TARGETS.contains(name) && "positive".equals(f.get("label"))) flagged.add(name);
    }
    return new CxrResult(status, String.valueOf(m.get("modelVersion")), str(m.get("preprocessingVersion")),
      str(m.get("inputHash")), jobId, findings, flags, flagged, m.get("latencyMs"), body);
  }

  /** Plain one-line summary for the chart and the nursing view. Never says "normal". */
  public static String sentence(String status, List<String> flagged, String errorCode) {
    if ("COMPLETED".equals(status)) {
      if (flagged.isEmpty()) return "No target finding flagged by the model (not an assurance of normality).";
      return "Flagged for review: " + String.join(", ", flagged) + ".";
    }
    if ("ABSTAINED".equals(status)) return "Not analysable: image quality insufficient. Review the original image.";
    if ("FAILED".equals(status)) {
      return "WORKER_UNAVAILABLE".equals(errorCode)
        ? "Imaging analysis is currently unavailable. Review the original image."
        : "Imaging analysis failed. Review the original image.";
    }
    return "Imaging analysis in progress.";
  }

  private static WorkerException bad(String message) { return new WorkerException(false, "BAD_RESPONSE", message); }
  private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}

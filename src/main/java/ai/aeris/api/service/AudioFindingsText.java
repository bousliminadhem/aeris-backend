package ai.aeris.api.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The one-line wording of a lung-sound result, following the safety table in
 * docs/engineering/AUDIO_WORKER_INTEGRATION.md §6. It reads the worker's
 * {@code *_present} flags and {@code low_confidence_outputs} as given and never
 * re-thresholds a score. It never names a diagnosis and never says "normal".
 */
public final class AudioFindingsText {
  private AudioFindingsText() { }

  public static String reason(String code) {
    return switch (code) {
      case "SAMPLE_RATE_TOO_LOW" -> "sample rate too low";
      case "TOO_SHORT" -> "recording too short";
      case "SIGNAL_TOO_QUIET" -> "signal too quiet";
      case "CLIPPING" -> "sound clipped (too loud)";
      case "MOSTLY_SILENT" -> "mostly silent";
      default -> "quality check failed";
    };
  }

  @SuppressWarnings("unchecked")
  public static String sentence(String status, Map<String,Object> result, String errorCode) {
    switch (status) {
      case "QUEUED", "PROCESSING": return "Analysing lung sounds…";
      case "FAILED": return "WORKER_UNAVAILABLE".equals(errorCode)
        ? "Audio analysis is currently unavailable. Listen to the recording."
        : "Analysis failed.";
      default: break;
    }
    if (result == null) return "Analysis result unavailable.";
    if ("ABSTAINED".equals(status)) {
      List<String> reasons = new ArrayList<>();
      if (result.get("abstain_reasons") instanceof Collection<?> codes) codes.forEach(c -> reasons.add(reason(String.valueOf(c))));
      return "Not analysable: re-record" + (reasons.isEmpty() ? "." : " (" + String.join(", ", reasons) + ").");
    }
    Map<String,Object> summary = result.get("recording_summary") instanceof Map<?,?> m ? (Map<String,Object>) m : Map.of();
    Collection<?> lowConfidence = summary.get("low_confidence_outputs") instanceof Collection<?> c ? c : List.of();
    String wheezes = finding("Wheezes", summary.get("wheezes_present"), lowConfidence.contains("wheezes"), false);
    String crackles = finding("Crackles", summary.get("crackles_present"), lowConfidence.contains("crackles"), true);
    String text = wheezes + " · " + crackles;
    if (Boolean.FALSE.equals(result.get("device_validated"))) text += " · Stethoscope not validated: interpret with extra care";
    return text;
  }

  private static String finding(String name, Object present, boolean lowConfidence, boolean crackles) {
    if (Boolean.TRUE.equals(present)) return name + " detected";
    if (Boolean.FALSE.equals(present)) {
      return crackles ? "No crackles detected. This model misses many crackles; this does not rule them out"
                      : "No " + name.toLowerCase() + " detected";
    }
    return lowConfidence ? name + ": cannot rule out on this stethoscope" : name + ": no answer from the model";
  }
}

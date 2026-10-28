package ai.aeris.api.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Educational guidance rules for the patient symptom guide. Deterministic,
 * versioned, and strictly non-diagnostic: the output is an educational report
 * with urgency-signposting toward the care team, never a conclusion.
 */
public final class PatientGuidanceRules {
  public static final String VERSION = "guidance-v1";
  public static final Set<String> SYMPTOMS = Set.of(
    "BREATHLESSNESS_REST","BREATHLESSNESS_EXERTION","COUGH_DRY","COUGH_PRODUCTIVE",
    "FEVER","CHEST_PAIN","WHEEZING","FATIGUE","NIGHT_SWEATS","SPUTUM");

  private PatientGuidanceRules() { }

  public record Input(List<String> symptoms, int durationDays, Map<String,Double> latestVitals) { }

  public static Map<String,Object> evaluate(Input input) {
    List<String> symptoms = input.symptoms() == null ? List.of() : input.symptoms();
    int days = input.durationDays();
    Map<String,Double> vitals = input.latestVitals() == null ? Map.of() : input.latestVitals();
    Double spo2 = vitals.get("SPO2");
    Double temp = vitals.get("TEMPERATURE");

    boolean urgent = symptoms.contains("CHEST_PAIN") || symptoms.contains("BREATHLESSNESS_REST")
      || (spo2 != null && spo2 < 92) || (temp != null && temp >= 39);
    boolean soon = !urgent && (
      symptoms.contains("WHEEZING") || symptoms.contains("BREATHLESSNESS_EXERTION")
      || (symptoms.contains("COUGH_DRY") && days >= 7) || (symptoms.contains("COUGH_PRODUCTIVE") && days >= 7)
      || symptoms.contains("NIGHT_SWEATS")
      || (spo2 != null && spo2 < 95) || (temp != null && temp >= 38));

    String urgency = urgent ? "urgent" : soon ? "soon" : "routine";
    String headline = switch (urgency) {
      case "urgent" -> "Some answers need attention today";
      case "soon" -> "Worth discussing with your care team soon";
      default -> "Nothing here looks urgent";
    };

    List<String> guidance = new ArrayList<>();
    if (urgent) {
      guidance.add("Contact your care team or local emergency number now — especially for chest pain, severe breathlessness, or oxygen readings below 92%.");
      guidance.add("Do not wait for an online reply in an emergency. This guide cannot see you and is not a diagnosis.");
    } else if (soon) {
      guidance.add("Book a visit or message your care team within the next day or two to discuss these symptoms.");
      guidance.add("Bring this report to the consultation — it helps your clinician see the timeline and your home measurements.");
    } else {
      guidance.add("Keep monitoring how you feel and log any new measurements in your health log.");
      guidance.add("If symptoms change, get worse, or simply worry you, contact your care team — you never need a reason.");
    }
    if (symptoms.contains("COUGH_DRY") || symptoms.contains("COUGH_PRODUCTIVE")) {
      guidance.add("Coughs often follow irritation or infection and usually ease within two to three weeks; staying hydrated and resting your voice helps.");
    }
    if (symptoms.contains("WHEEZING")) {
      guidance.add("Wheezing means a whistling sound when breathing out — it happens when airways narrow. Clinicians listen for it with a stethoscope.");
    }
    if (spo2 != null) {
      guidance.add("Home oxygen readings (SpO2) between 95% and 100% are typical for most healthy adults.");
    }

    List<String> education = new ArrayList<>();
    if (symptoms.contains("BREATHLESSNESS_REST") || symptoms.contains("BREATHLESSNESS_EXERTION")) {
      education.add("Breathlessness (dyspnoea): the feeling of not getting enough air. Clinicians grade it by how much activity triggers it.");
    }
    if (symptoms.contains("SPUTUM") || symptoms.contains("COUGH_PRODUCTIVE")) {
      education.add("Sputum: mucus coughed up from the lungs. Its colour and amount are useful clues for your clinician.");
    }
    if (symptoms.contains("NIGHT_SWEATS")) {
      education.add("Night sweats: sweating that soaks bedding during sleep. Clinicians ask about it because it can point to several conditions.");
    }

    Map<String,Object> report = new LinkedHashMap<>();
    report.put("urgency", urgency);
    report.put("headline", headline);
    report.put("guidance", guidance);
    report.put("education", education);
    report.put("symptomsReported", symptoms);
    report.put("durationDays", days);
    report.put("vitalsSnapshot", vitals.isEmpty() ? null : vitals);
    report.put("ruleVersion", VERSION);
    report.put("disclaimer", "Educational report — not a diagnosis. Your care team makes all medical decisions. In an emergency, call your local emergency number.");
    return report;
  }

  public static Instant now() { return Instant.now().truncatedTo(ChronoUnit.SECONDS); }
}

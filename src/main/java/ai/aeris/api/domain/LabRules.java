package ai.aeris.api.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import static ai.aeris.api.common.ApiErrors.BadRequest;

/**
 * The 13 lab results the deterioration model uses: unit to enter and plausible range.
 * Same types, units and limits as the deterioration worker's catalogue
 * (Aeris_ProjetFed_AI_Deterioration, src/deterioration/catalog.py), so a value accepted
 * here is never refused by the worker.
 */
public final class LabRules {
  private LabRules() { }

  /** One lab: label, unit, plausible range, form group. */
  public record Lab(String label, String unit, double min, double max, String group) { }

  public static final Map<String,Lab> LABS;
  static {
    Map<String,Lab> m = new LinkedHashMap<>();
    m.put("PH", new Lab("Blood pH", "", 6.5, 8.0, "Blood gas"));
    m.put("PACO2", new Lab("PaCO2", "mmHg", 10, 150, "Blood gas"));
    m.put("HCO3", new Lab("Bicarbonate (HCO3)", "mmol/L", 2, 60, "Blood gas"));
    m.put("FIO2", new Lab("FiO2", "fraction", 0.21, 1.0, "Blood gas"));
    m.put("LACTATE", new Lab("Lactate", "mmol/L", 0.1, 30, "Chemistry"));
    m.put("BUN", new Lab("Urea (BUN)", "mg/dL", 1, 250, "Chemistry"));
    m.put("CREATININE", new Lab("Creatinine", "mg/dL", 0.1, 25, "Chemistry"));
    m.put("GLUCOSE", new Lab("Glucose", "mg/dL", 10, 1500, "Chemistry"));
    m.put("POTASSIUM", new Lab("Potassium", "mmol/L", 1, 10, "Chemistry"));
    m.put("BILIRUBIN_TOTAL", new Lab("Total bilirubin", "mg/dL", 0.1, 50, "Liver"));
    m.put("WBC", new Lab("White blood cells", "10^3/uL", 0.1, 200, "Haematology"));
    m.put("HEMOGLOBIN", new Lab("Haemoglobin", "g/dL", 2, 25, "Haematology"));
    m.put("PLATELETS", new Lab("Platelets", "10^3/uL", 1, 2500, "Haematology"));
    LABS = java.util.Collections.unmodifiableMap(m);
  }

  public record Validated(String type, double value, String unit, Instant measuredAt) { }

  /** Range message used by the form and the API, e.g. "Lactate must be between 0.1 and 30 mmol/L". */
  public static String rangeMessage(String type) {
    Lab lab = LABS.get(type);
    return lab.label() + " must be between " + fmt(lab.min()) + " and " + fmt(lab.max()) + (lab.unit().isEmpty() ? "" : " " + lab.unit());
  }

  public static Validated validate(String type, Double value, Instant measuredAt) {
    Lab lab = type == null ? null : LABS.get(type);
    if (lab == null) throw new BadRequest("Unsupported lab type: " + type);
    if (value == null || !Double.isFinite(value) || value < lab.min() || value > lab.max()) throw new BadRequest(rangeMessage(type));
    return new Validated(type, value, lab.unit(), measuredAt);
  }

  private static String fmt(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }
}

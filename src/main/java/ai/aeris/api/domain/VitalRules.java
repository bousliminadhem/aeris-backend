package ai.aeris.api.domain;

import java.time.Instant;
import java.util.Map;
import static ai.aeris.api.common.ApiErrors.BadRequest;

/**
 * Shared vital-observation rules: supported types, physiologically plausible
 * ranges and canonical units. Both clinician and nurse entry paths use this
 * single source of truth so validation can never drift between roles.
 */
public final class VitalRules {
  private VitalRules() { }
  // vital type -> {min,max,unitIndex}; units by index: 1=% 2=bpm 3=C 4=mmHg 5=kg
  public static final Map<String,double[]> RANGES = Map.of(
    "SPO2", new double[]{40,100,1},
    "HEART_RATE", new double[]{25,250,2},
    "RESP_RATE", new double[]{4,80,2},
    "TEMPERATURE", new double[]{30,45,3},
    "BP_SYSTOLIC", new double[]{40,260,4},
    "BP_DIASTOLIC", new double[]{25,180,4},
    "MAP", new double[]{30,200,4},
    "WEIGHT", new double[]{20,400,5});
  public static final Map<Integer,String> UNIT_LABEL = Map.of(1,"%",2,"bpm",3,"C",4,"mmHg",5,"kg");

  public record Validated(String type, double value, String unit, Instant observedAt) { }

  public static Validated validate(String type, Double value, String unitInput, Instant observed) {
    double[] range = RANGES.get(type);
    if (range == null) throw new BadRequest("Unsupported vital type");
    if (value == null || value < range[0] || value > range[1]) throw new BadRequest("Value outside plausible range for " + type);
    String unit = UNIT_LABEL.get((int) range[2]);
    if (unitInput != null && !unitInput.isBlank() && !unit.equals(unitInput.trim())) throw new BadRequest("Unit does not match vital type");
    return new Validated(type, value, unit, observed);
  }
}

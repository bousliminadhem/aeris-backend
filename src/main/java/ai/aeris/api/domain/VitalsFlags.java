package ai.aeris.api.domain;

import ai.aeris.api.common.Json;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ai.aeris.api.controller.EncounterController;
import ai.aeris.api.repository.CareRepository;

/**
 * Transparent, rule-based vitals checks. Threshold flags and a simple oxygen
 * trend check raise ATTENTION prompts for the clinician. These are explicitly
 * NOT model output and carry a rule version so the UI can label their origin.
 */
@Component
public class VitalsFlags {
  public static final String RULE_VERSION = "rules-v1";
  private final CareRepository care;
  public VitalsFlags(CareRepository care) { this.care = care; }

  @Transactional(propagation = Propagation.REQUIRED)
  public void evaluate(long encounterId, long observationId, String type, double value) {
    switch (type) {
      case "SPO2" -> {
        if (value < 90) raise(encounterId, observationId, "LOW_SPO2", "Oxygen saturation below 90% — consider clinical review");
        trendDrop(encounterId, observationId, value);
      }
      case "RESP_RATE" -> { if (value > 24) raise(encounterId, observationId, "HIGH_RESP_RATE", "Respiratory rate above 24/min"); }
      case "HEART_RATE" -> { if (value > 120) raise(encounterId, observationId, "HIGH_HEART_RATE", "Heart rate above 120 bpm"); }
      case "TEMPERATURE" -> { if (value >= 38.5) raise(encounterId, observationId, "FEVER", "Temperature at or above 38.5 C"); }
      default -> { }
    }
  }

  private void trendDrop(long encounterId, long observationId, double current) {
    List<Map<String,Object>> recent = care.db().queryForList(
      "select numeric_value, observed_at from vital_observation where encounter_id=? and type='SPO2' and id<>? and observed_at > UTC_TIMESTAMP(6) - interval 6 hour order by observed_at asc",
      encounterId, observationId);
    if (recent.size() < 2) return;
    double peak = recent.stream().mapToDouble(r -> ((Number) r.get("numeric_value")).doubleValue()).max().orElse(current);
    if (peak - current >= 4) {
      raise(encounterId, observationId, "SPO2_TREND_DROP", "Oxygen saturation fell by 4 points or more within 6 hours");
    }
  }

  private void raise(long encounterId, long observationId, String flagType, String message) {
    care.insert("insert into observation_flag(encounter_id,observation_id,flag_type,severity,message,rule_version) values(?,?,?,'ATTENTION',?,?)",
      encounterId, observationId, flagType, message, RULE_VERSION);
    care.event(encounterId, 0, "FLAG_RAISED", "Rule-based check: " + message, Json.write(Map.of("flagType", flagType, "ruleVersion", RULE_VERSION)));
  }
}

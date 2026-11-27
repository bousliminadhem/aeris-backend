package ai.aeris.api.controller;

import ai.aeris.api.common.Json;
import ai.aeris.api.domain.LabRules;
import ai.aeris.api.domain.VitalRules;
import ai.aeris.api.domain.VitalsFlags;
import ai.aeris.api.dto.DeteriorationDtos.Entry;
import ai.aeris.api.dto.DeteriorationDtos.MeasurementBatch;
import ai.aeris.api.dto.DeteriorationDtos.ReviewInput;
import ai.aeris.api.dto.DeteriorationDtos.SexInput;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.DeteriorationRiskService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;

/**
 * Deterioration early-warning module: entering the model's inputs (vitals + labs), the
 * patient's sex, and the risk estimate. Doctors get the full estimate (probability, factors,
 * review); nurses enter measurements and read the band only. Every route re-checks the
 * doctor's or nurse's assignment (non-disclosing 404 otherwise).
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "06 · Doctor — patients & documents")
public class DeteriorationController {
  private final CareRepository care;
  private final VitalsFlags flags;
  private final DeteriorationRiskService risk;
  private final TransactionTemplate tx;

  DeteriorationController(CareRepository care, VitalsFlags flags, DeteriorationRiskService risk, PlatformTransactionManager txManager) {
    this.care = care; this.flags = flags; this.risk = risk; this.tx = new TransactionTemplate(txManager);
  }

  // ---------------------------------------------------------------- scope
  private void nurseEncounter(long encounter, long nurse) {
    care.one("select e.id from encounter e join nurse_patient_assignment n on n.patient_id=e.patient_id where e.id=? and n.nurse_id=?", encounter, nurse);
  }
  private void doctorPatient(long patient, long doctor) {
    care.one("select 1 from doctor_patient_assignment where patient_id=? and doctor_id=?", patient, doctor);
  }
  private void nursePatient(long patient, long nurse) {
    care.one("select 1 from nurse_patient_assignment where patient_id=? and nurse_id=?", patient, nurse);
  }

  // ---------------------------------------------------------------- the form's fields
  @Operation(summary = "Deterioration model inputs", description = "The 7 vitals and 13 labs the deterioration model uses: type, label, unit, plausible range and form group. "
    + "The same limits are enforced when saving.")
  @GetMapping({"/doctor/me/deterioration/inputs", "/nurse/me/deterioration/inputs"})
  Map<String,Object> inputs(Authentication auth) {
    care.actor(auth);
    List<Map<String,Object>> vitals = new ArrayList<>();
    String[][] labels = {{"HEART_RATE", "Heart rate"}, {"SPO2", "SpO2"}, {"RESP_RATE", "Respiratory rate"}, {"TEMPERATURE", "Temperature"},
      {"BP_SYSTOLIC", "Systolic BP"}, {"BP_DIASTOLIC", "Diastolic BP"}, {"MAP", "Mean arterial pressure"}};
    for (String[] l : labels) {
      double[] r = VitalRules.RANGES.get(l[0]);
      vitals.add(field(l[0], l[1], VitalRules.UNIT_LABEL.get((int) r[2]), r[0], r[1], "Vital signs",
        DeteriorationRiskService.VITALS.contains(l[0]) && List.of("HEART_RATE", "SPO2", "RESP_RATE", "BP_SYSTOLIC").contains(l[0])));
    }
    List<Map<String,Object>> labs = new ArrayList<>();
    LabRules.LABS.forEach((type, lab) -> labs.add(field(type, lab.label(), lab.unit(), lab.min(), lab.max(), lab.group(), false)));
    return Map.of("vitals", vitals, "labs", labs, "requiredWindowHours", 12, "labWindowHours", 48);
  }

  private static Map<String,Object> field(String type, String label, String unit, double min, double max, String group, boolean required) {
    Map<String,Object> f = new LinkedHashMap<>();
    f.put("type", type); f.put("label", label); f.put("unit", unit); f.put("min", min); f.put("max", max);
    f.put("group", group); f.put("required", required);
    return f;
  }

  // ---------------------------------------------------------------- measurements
  @Operation(summary = "Record measurements (doctor)", description = "Vitals and lab results in one request, all validated before anything is saved "
    + "(400 lists every value to correct). Vitals fire the usual observation flags. With updateRisk=true a deterioration estimate runs afterwards "
    + "and is returned as `risk`.")
  @PostMapping("/doctor/me/encounters/{id}/measurements")
  Map<String,Object> doctorMeasurements(@PathVariable long id, @Valid @RequestBody MeasurementBatch batch, Authentication auth) {
    long doctor = care.actor(auth);
    care.writableEncounter(id, doctor);
    Map<String,Object> saved = save(id, doctor, batch, "point of care");
    if (Boolean.TRUE.equals(batch.updateRisk())) saved.put("risk", risk.assess(id, doctor));
    return saved;
  }

  @Operation(summary = "Record measurements (nursing)", description = "Same rules as the doctor path. With updateRisk=true the estimate runs and "
    + "`risk` holds the nurse view (band and missing inputs, no probability).")
  @PostMapping("/nurse/me/encounters/{id}/measurements")
  Map<String,Object> nurseMeasurements(@PathVariable long id, @Valid @RequestBody MeasurementBatch batch, Authentication auth) {
    long nurse = care.actor(auth);
    nurseEncounter(id, nurse);
    Map<String,Object> saved = save(id, nurse, batch, "nursing entry");
    if (Boolean.TRUE.equals(batch.updateRisk())) {
      risk.assess(id, nurse);
      saved.put("risk", risk.latest(id, false));
    }
    return saved;
  }

  private Map<String,Object> save(long encounter, long actor, MeasurementBatch batch, String defaultSource) {
    List<Entry> vitals = batch.vitals() == null ? List.of() : batch.vitals();
    List<Entry> labs = batch.labs() == null ? List.of() : batch.labs();
    if (vitals.isEmpty() && labs.isEmpty()) throw new BadRequest("Enter at least one value.");
    String source = batch.source() == null || batch.source().isBlank() ? defaultSource : batch.source().trim();
    List<String> errors = new ArrayList<>();
    Instant vitalsAt = vitals.isEmpty() ? null : time(batch.vitalsAt(), "vitalsAt", errors);
    Instant labsAt = labs.isEmpty() ? null : time(batch.labsAt(), "labsAt", errors);
    List<VitalRules.Validated> okVitals = new ArrayList<>();
    for (Entry e : vitals) {
      try { okVitals.add(VitalRules.validate(e.type(), e.value(), null, vitalsAt)); }
      catch (BadRequest ex) { errors.add(e.type() + ": " + ex.getMessage()); }
    }
    List<LabRules.Validated> okLabs = new ArrayList<>();
    for (Entry e : labs) {
      try { okLabs.add(LabRules.validate(e.type(), e.value(), labsAt)); }
      catch (BadRequest ex) { errors.add(e.type() + ": " + ex.getMessage()); }
    }
    if (types(vitals).size() != vitals.size() || types(labs).size() != labs.size()) errors.add("Each type can appear only once per request.");
    if (!errors.isEmpty()) throw new BadRequest(String.join("; ", errors));

    List<Long> vitalIds = new ArrayList<>();
    List<Long> labIds = new ArrayList<>();
    tx.executeWithoutResult(s -> {
      for (VitalRules.Validated v : okVitals) {
        long rowId = care.insert("insert into vital_observation(encounter_id,observed_at,type,numeric_value,unit,source) values(?,?,?,?,?,?)",
          encounter, Timestamp.from(v.observedAt()), v.type(), v.value(), v.unit(), source);
        vitalIds.add(rowId);
        care.audit(actor, "VITALS_RECORDED", "vital_observation", rowId);
        flags.evaluate(encounter, rowId, v.type(), v.value());
      }
      for (LabRules.Validated l : okLabs) {
        long rowId = care.insert("insert into lab_result(encounter_id,type,numeric_value,unit,measured_at,entered_by,source) values(?,?,?,?,?,?,?)",
          encounter, l.type(), l.value(), l.unit(), Timestamp.from(l.measuredAt()), actor, source);
        labIds.add(rowId);
        care.audit(actor, "LAB_RESULT_RECORDED", "lab_result", rowId);
      }
      Map<String,Object> detail = new LinkedHashMap<>();
      detail.put("vitals", types(vitals));
      detail.put("labs", types(labs));
      detail.put("source", source);
      care.event(encounter, actor, "MEASUREMENTS_RECORDED", okVitals.size() + " vital(s) and " + okLabs.size() + " lab result(s) recorded", Json.write(detail));
    });
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("vitalIds", vitalIds);
    out.put("labIds", labIds);
    return out;
  }

  private static List<String> types(List<Entry> entries) {
    return entries.stream().map(Entry::type).distinct().toList();
  }

  private static Instant time(String raw, String field, List<String> errors) {
    if (raw == null || raw.isBlank()) { errors.add(field + ": enter the time the values were taken"); return Instant.now(); }
    try {
      Instant t = Instant.parse(raw.trim());
      if (t.isAfter(Instant.now().plus(5, ChronoUnit.MINUTES))) errors.add(field + ": time must be in the past");
      else if (t.isBefore(Instant.now().minus(7, ChronoUnit.DAYS))) errors.add(field + ": time is too far back (more than 7 days)");
      return t;
    } catch (DateTimeParseException e) {
      errors.add(field + ": use an ISO-8601 time such as 2026-11-18T14:00:00Z");
      return Instant.now();
    }
  }

  @Operation(summary = "Lab results (doctor)", description = "Active lab results of an assigned encounter, newest first.")
  @GetMapping("/doctor/me/encounters/{id}/labs")
  List<Map<String,Object>> doctorLabs(@PathVariable long id, Authentication auth) {
    care.assignedEncounter(id, care.actor(auth));
    return labs(id);
  }

  @Operation(summary = "Lab results (nursing)", description = "Active lab results of a nurse-assigned encounter, newest first.")
  @GetMapping("/nurse/me/encounters/{id}/labs")
  List<Map<String,Object>> nurseLabs(@PathVariable long id, Authentication auth) {
    nurseEncounter(id, care.actor(auth));
    return labs(id);
  }

  private List<Map<String,Object>> labs(long encounter) {
    return care.db().queryForList("select l.id,l.type,l.numeric_value as value,l.unit,date_format(l.measured_at,'%Y-%m-%dT%TZ') as measuredAt,"
      + "l.source,u.display_name as enteredBy from lab_result l join app_user u on u.id=l.entered_by "
      + "where l.encounter_id=? and l.status='ACTIVE' order by l.measured_at desc, l.id desc limit 500", encounter);
  }

  // ---------------------------------------------------------------- patient sex
  @Operation(summary = "Record the patient's sex (doctor)", description = "FEMALE, MALE or null (not recorded). Assigned patients only.")
  @PatchMapping("/doctor/me/patients/{patientId}/sex")
  Map<String,Object> doctorSex(@PathVariable long patientId, @RequestBody SexInput input, Authentication auth) {
    long doctor = care.actor(auth);
    doctorPatient(patientId, doctor);
    return setSex(patientId, doctor, input);
  }

  @Operation(summary = "Record the patient's sex (nursing)", description = "Same as the doctor path, for nurse-assigned patients.")
  @PatchMapping("/nurse/me/patients/{patientId}/sex")
  Map<String,Object> nurseSex(@PathVariable long patientId, @RequestBody SexInput input, Authentication auth) {
    long nurse = care.actor(auth);
    nursePatient(patientId, nurse);
    return setSex(patientId, nurse, input);
  }

  private Map<String,Object> setSex(long patient, long actor, SexInput input) {
    String sex = input == null || input.sex() == null || input.sex().isBlank() ? null : input.sex().trim().toUpperCase();
    if (sex != null && !sex.equals("FEMALE") && !sex.equals("MALE")) throw new BadRequest("sex must be FEMALE, MALE or null");
    care.db().update("update patient_profile set sex=? where user_id=?", sex, patient);
    care.audit(actor, "PATIENT_SEX_RECORDED", "patient_profile", patient);
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("patientId", patient);
    out.put("sex", sex);
    return out;
  }

  // ---------------------------------------------------------------- risk
  @Operation(summary = "Estimate deterioration risk", description = "Builds the request from the encounter's timestamped vitals and labs and the patient's "
    + "age and sex, calls the deterioration worker and stores a new immutable estimate: COMPLETED, ABSTAINED (required vitals missing) or FAILED "
    + "(`retryable` says whether trying again can help).")
  @PostMapping("/doctor/me/encounters/{id}/deterioration-risk")
  Map<String,Object> assess(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    return risk.assess(id, doctor);
  }

  @Operation(summary = "Latest deterioration risk (doctor)", description = "Probability, band, threshold, top factors, missing inputs, NEWS2-lite and review. 404 when none.")
  @GetMapping("/doctor/me/encounters/{id}/deterioration-risk")
  Map<String,Object> latest(@PathVariable long id, Authentication auth) {
    care.assignedEncounter(id, care.actor(auth));
    Map<String,Object> latest = risk.latest(id, true);
    if (latest == null) throw new NotFound();
    return latest;
  }

  @Operation(summary = "Deterioration model status", description = "Whether the deterioration worker is ready, its model version, alarm threshold "
    + "and the locked set B evaluation figures. Never exposes the worker URL or token.")
  @GetMapping("/doctor/me/deterioration/model")
  Map<String,Object> model(Authentication auth) {
    care.actor(auth);
    return risk.modelStatus();
  }

  @Operation(summary = "Deterioration risk over time", description = "Every estimate of the encounter, oldest first, for the risk chart (at most 200).")
  @GetMapping("/doctor/me/encounters/{id}/deterioration-risk/history")
  List<Map<String,Object>> history(@PathVariable long id, Authentication auth) {
    care.assignedEncounter(id, care.actor(auth));
    return risk.history(id);
  }

  @Operation(summary = "Latest deterioration risk (nursing)", description = "Band, completeness and missing inputs only: no probability and no factors. 404 when none.")
  @GetMapping("/nurse/me/encounters/{id}/deterioration-risk")
  Map<String,Object> nurseLatest(@PathVariable long id, Authentication auth) {
    nurseEncounter(id, care.actor(auth));
    Map<String,Object> latest = risk.latest(id, false);
    if (latest == null) throw new NotFound();
    return latest;
  }

  @Operation(summary = "Review a deterioration estimate", description = "ACCEPTED or REJECTED with an optional comment; audited and added to the encounter timeline.")
  @PostMapping("/doctor/me/encounters/{id}/deterioration-risk/{jobId}/review")
  Map<String,Object> review(@PathVariable long id, @PathVariable long jobId, @Valid @RequestBody ReviewInput input, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    return risk.review(id, jobId, doctor, input.decision().trim().toUpperCase(), input.comment());
  }
}

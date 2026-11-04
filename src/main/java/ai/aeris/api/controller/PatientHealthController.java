package ai.aeris.api.controller;

import ai.aeris.api.common.Json;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.domain.PatientGuidanceRules;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.dto.PatientHealthDtos.ReportInput;
import ai.aeris.api.dto.PatientHealthDtos.ShareInput;
import ai.aeris.api.dto.PatientHealthDtos.VitalInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Patient health tools: home vitals log, the educational symptom guide, and
 * sharing reports with the care team. Everything is self-scoped, audited, and
 * clearly educational — never a diagnosis.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "07 · Patient portal")
public class PatientHealthController {
  // type -> {min,max,unit}
  private static final Map<String,double[]> HOME_RANGES = Map.of(
    "SPO2", new double[]{70,100,1},
    "HEART_RATE", new double[]{30,230,2},
    "RESP_RATE", new double[]{6,60,2},
    "TEMPERATURE", new double[]{33,43,3},
    "WEIGHT", new double[]{20,400,5});
  private static final Map<Integer,String> UNIT_LABEL = Map.of(1,"%",2,"bpm",3,"C",5,"kg");
  private final CareRepository care;
  PatientHealthController(CareRepository care) { this.care = care; }
  // ————— Home vitals log —————

  @Operation(summary = "My health log", description = "Self-reported vitals, newest first, with range feedback.")
  @GetMapping("/patient/me/vitals")
  List<Map<String,Object>> vitals(Authentication auth) {
    long patient = care.actor(auth);
    care.audit(patient,"PATIENT_VITALS_READ","app_user",patient);
    return care.db().queryForList(
      "select id,type,numeric_value,unit,device_note,shared,date_format(recorded_at,'%Y-%m-%dT%TZ') as recorded_at from patient_vitals_entry where patient_id=? order by recorded_at desc limit 120",patient);
  }

  @Operation(summary = "Add a vital entry", description = "Validated against the shared range rules; no diagnosis is produced.")
  @PostMapping("/patient/me/vitals") @Transactional
  Map<String,Object> addVital(@Valid @RequestBody VitalInput input,Authentication auth) {
    long patient = care.actor(auth);
    String type = input.type().trim().toUpperCase();
    double[] range = HOME_RANGES.get(type);
    if (range == null) throw new BadRequest("Unsupported measurement type");
    if (input.value() < range[0] || input.value() > range[1]) throw new BadRequest("Value outside plausible range for "+type);
    Instant recorded = parse(input.recordedAt());
    if (recorded.isAfter(Instant.now().plus(5,ChronoUnit.HOURS))) throw new BadRequest("Measurement time cannot be in the future");
    if (recorded.isBefore(Instant.now().minus(365,ChronoUnit.DAYS))) throw new BadRequest("Measurement time is too far back");
    String unit = UNIT_LABEL.get((int) range[2]);
    long id = care.insert("insert into patient_vitals_entry(patient_id,type,numeric_value,unit,device_note,recorded_at) values(?,?,?,?,?,?)",
      patient,type,input.value(),unit,(input.deviceNote()==null||input.deviceNote().isBlank())?null:input.deviceNote().trim(),java.sql.Timestamp.from(recorded));
    care.audit(patient,"PATIENT_VITALS_ADDED","patient_vitals_entry",id);
    return Map.of("id",id,"type",type,"unit",unit);
  }

  @Operation(summary = "Delete a vital entry", description = "Own entries only.")
  @DeleteMapping("/patient/me/vitals/{id}") @Transactional
  void removeVital(@PathVariable long id,Authentication auth) {
    long patient = care.actor(auth);
    care.one("select id from patient_vitals_entry where id=? and patient_id=? for update",id,patient);
    care.db().update("delete from patient_vitals_entry where id=? and patient_id=?",id,patient);
    care.audit(patient,"PATIENT_VITALS_REMOVED","patient_vitals_entry",id);
  }

  // ————— Educational symptom guide —————

  @Operation(summary = "Symptom guide", description = "Deterministic guidance-v1 rules with emergency red flags. Never a diagnosis.")
  @PostMapping("/patient/me/reports/symptom-check") @Transactional
  Map<String,Object> symptomCheck(@Valid @RequestBody ReportInput input,Authentication auth) {
    long patient = care.actor(auth);
    List<String> symptoms = input.symptoms().stream().map(s -> s == null ? "" : s.trim().toUpperCase()).filter(s -> !s.isEmpty()).distinct().toList();
    for (String symptom : symptoms) if (!PatientGuidanceRules.SYMPTOMS.contains(symptom)) throw new BadRequest("Unknown symptom: "+symptom);
    Map<String,Double> snapshot = new LinkedHashMap<>();
    List<Map<String,Object>> recent = care.db().queryForList(
      "select type,numeric_value from patient_vitals_entry where patient_id=? and shared=1 and recorded_at > UTC_TIMESTAMP(6) - interval 72 hour order by recorded_at desc",patient);
    for (Map<String,Object> row : recent) { snapshot.putIfAbsent((String) row.get("type"),((Number) row.get("numeric_value")).doubleValue()); }
    Map<String,Object> report = PatientGuidanceRules.evaluate(new PatientGuidanceRules.Input(symptoms,input.durationDays(),snapshot));
    Map<String,Object> reportInput = new LinkedHashMap<>();
    reportInput.put("symptoms",symptoms);
    reportInput.put("durationDays",input.durationDays());
    reportInput.put("note",(input.note()==null||input.note().isBlank())?null:input.note().trim());
    long id = care.insert("insert into patient_report(patient_id,kind,input_json,report_json,rule_version,status) values(?,'SYMPTOM_CHECK',?,?,?,'DRAFT')",
      patient,Json.write(reportInput),
      Json.write(report),PatientGuidanceRules.VERSION);
    care.audit(patient,"PATIENT_REPORT_CREATED","patient_report",id);
    return Map.of("id",id,"report",report);
  }

  @Operation(summary = "My symptom reports", description = "Own reports with sharing state.")
  @GetMapping("/patient/me/reports")
  List<Map<String,Object>> myReports(Authentication auth) {
    long patient = care.actor(auth);
    List<Map<String,Object>> rows = care.db().queryForList(
      "select r.id,r.kind,r.report_json,r.rule_version,r.status,date_format(r.created_at,'%Y-%m-%dT%TZ') as created_at,date_format(r.shared_at,'%Y-%m-%dT%TZ') as shared_at,u.display_name as shared_with "
      + "from patient_report r left join doctor_profile dp on dp.user_id=r.shared_with_doctor_id left join app_user u on u.id=dp.user_id "
      + "where r.patient_id=? order by r.created_at desc limit 40",patient);
    for (Map<String,Object> row : rows) row.put("report_json", Json.read(String.valueOf(row.get("report_json"))));
    return rows;
  }

  @Operation(summary = "Share a report with the care team", description = "Own reports only; creates a doctor-visible inbox item.")
  @PostMapping("/patient/me/reports/{id}/share") @Transactional
  Map<String,Object> share(@PathVariable long id,@RequestBody ShareInput input,Authentication auth) {
    long patient = care.actor(auth);
    care.one("select id,status from patient_report where id=? and patient_id=? for update",id,patient);
    long doctorId;
    if (input!=null && input.doctorId()!=null) {
      care.one("select a.doctor_id from doctor_patient_assignment a join app_user u on u.id=a.doctor_id where a.patient_id=? and a.doctor_id=? and u.active=true",patient,input.doctorId());
      doctorId = input.doctorId();
    } else {
      Map<String,Object> first = care.one("select a.doctor_id from doctor_patient_assignment a join app_user u on u.id=a.doctor_id where a.patient_id=? and u.active=true order by a.assigned_at limit 1",patient);
      doctorId = care.number(first,"doctor_id");
    }
    care.db().update("update patient_report set status='SHARED',shared_with_doctor_id=?,shared_at=UTC_TIMESTAMP(6) where id=?",doctorId,id);
    care.notify(doctorId,"REPORT_SHARED","A patient shared a health report","Open the patient fiche to read their educational report and home measurements.");
    care.audit(patient,"PATIENT_REPORT_SHARED","patient_report",id);
    return Map.of("id",id,"status","SHARED","sharedWith",doctorId);
  }

  // ————— Doctor-facing views of shared patient tooling —————

  @Operation(summary = "Shared report inbox", description = "Reports shared with the caller by their patients.")
  @GetMapping("/doctor/me/patient-reports")
  List<Map<String,Object>> sharedInbox(Authentication auth) {
    long doctor = care.actor(auth);
    return care.db().queryForList(
      "select r.id,r.kind,r.status,JSON_UNQUOTE(JSON_EXTRACT(r.report_json,'$.urgency')) as urgency,JSON_UNQUOTE(JSON_EXTRACT(r.report_json,'$.headline')) as headline, "
      + "date_format(r.created_at,'%Y-%m-%dT%TZ') as created_at,u.display_name as patient_name "
      + "from patient_report r join app_user u on u.id=r.patient_id where r.shared_with_doctor_id=? order by r.created_at desc limit 40",doctor);
  }

  @Operation(summary = "Shared report detail", description = "Assigned patients only.")
  @GetMapping("/doctor/me/patient-reports/{id}")
  Map<String,Object> sharedReport(@PathVariable long id,Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> row = care.one(
      "select r.id,r.kind,r.input_json,r.report_json,r.rule_version,r.status,date_format(r.created_at,'%Y-%m-%dT%TZ') as created_at,u.display_name as patient_name "
      + "from patient_report r join app_user u on u.id=r.patient_id where r.id=? and r.shared_with_doctor_id=?",id,doctor);
    care.audit(doctor,"PATIENT_REPORT_READ","patient_report",id);
    Map<String,Object> out = new LinkedHashMap<>(row);
    out.put("input_json", row.get("input_json") == null ? null : Json.read(String.valueOf(row.get("input_json"))));
    out.put("report_json", Json.read(String.valueOf(row.get("report_json"))));
    return out;
  }

  private Instant parse(String raw) {
    if (raw == null || raw.isBlank()) throw new BadRequest("Missing timestamp");
    try { String text = raw.trim(); if (text.endsWith("Z")) return Instant.parse(text); }
    catch (Exception e) { throw new BadRequest("Invalid timestamp format (use ISO 8601 UTC)"); }
    throw new BadRequest("Invalid timestamp format (use ISO 8601 UTC)");
  }
}

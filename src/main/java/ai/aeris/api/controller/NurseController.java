package ai.aeris.api.controller;

import ai.aeris.api.common.Json;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.domain.VitalRules;
import ai.aeris.api.domain.VitalsFlags;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.ChartAssembler;
import ai.aeris.api.service.HeartRiskService;
import ai.aeris.api.dto.NurseDtos.IntakeInput;
import ai.aeris.api.dto.NurseDtos.VitalInput;
import ai.aeris.api.dto.EvidenceDtos.AttachResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Nursing workspace: assigned-patient chart read, emergency intake, vitals entry
 * and audio upload. Deliberately narrow: no notes authoring, no diagnoses or
 * prescriptions, no releases, no lifecycle transitions — those stay clinician-owned.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "09 · Nurse")
public class NurseController {
  private final CareRepository care;
  private final EvidenceController evidence;
  private final ChartAssembler chart;
  private final VitalsFlags flags;
  private final HeartRiskService heartRisk;
  NurseController(CareRepository care, EvidenceController evidence, ChartAssembler chart, VitalsFlags flags, HeartRiskService heartRisk) { this.care = care; this.evidence = evidence; this.chart = chart; this.flags = flags; this.heartRisk = heartRisk; }
  private Map<String,Object> nurseEncounter(long id,long nurse) {
    return care.one("select e.id,e.organization_id,e.patient_id,e.doctor_id,e.visit_type,e.status,e.chief_complaint,e.plan_text,e.follow_up_at,e.occurred_at,e.version,u.display_name as patient_name,p.birth_date "
      + "from encounter e join app_user u on u.id=e.patient_id join patient_profile p on p.user_id=e.patient_id "
      + "join nurse_patient_assignment n on n.patient_id=e.patient_id where e.id=? and n.nurse_id=?",id,nurse);
  }

  @Operation(summary = "Nursing encounter list", description = "Nurse-assigned encounters only.")
  @GetMapping("/nurse/me/encounters")
  List<Map<String,Object>> list(@RequestParam(required=false) String status,Authentication auth) {
    long nurse = care.actor(auth);
    List<Object> args = new ArrayList<>(List.of((Object) nurse));
    String where = "exists (select 1 from nurse_patient_assignment n where n.nurse_id=? and n.patient_id=e.patient_id)";
    if (status != null && !status.isBlank()) {
      if (!status.matches("[A-Z_]{3,16}")) throw new BadRequest("Invalid status filter");
      where += " and e.status=?";
      args.add(status);
    }
    args.add(50);
    return care.db().queryForList(
      "select e.id,e.patient_id,u.display_name as patient_name,date_format(p.birth_date,'%Y-%m-%d') as birth_date,date_format(e.occurred_at,'%Y-%m-%dT%TZ') as occurred_at,date_format(e.follow_up_at,'%Y-%m-%dT%TZ') as follow_up_at,e.visit_type,e.status,e.chief_complaint,(select max(happened_at) from encounter_event ev where ev.encounter_id=e.id) as last_event_at,(select count(*) from vital_observation v where v.encounter_id=e.id) as vitals_count,(select v.numeric_value from vital_observation v where v.encounter_id=e.id and v.type='SPO2' order by v.observed_at desc limit 1) as latest_spo2 "
      + "from encounter e join app_user u on u.id=e.patient_id join patient_profile p on p.user_id=e.patient_id where " + where + " order by e.occurred_at desc, e.id desc limit ?", args.toArray());
  }

  @Operation(summary = "Nursing encounter view", description = "Read-only chart for an assigned encounter.")
  @GetMapping("/nurse/me/encounters/{id}")
  Map<String,Object> chart(@PathVariable long id,Authentication auth) {
    long nurse = care.actor(auth);
    Map<String,Object> encounter = nurseEncounter(id,nurse);
    care.audit(nurse,"NURSE_CHART_READ","encounter",id);
    return chart.nursingChartFor(encounter);
  }

  @Operation(summary = "Latest cardiac risk estimate (read-only)", description = "Nursing view of the latest heart-risk assessment for an assigned encounter: "
    + "status, probability, reference positions, model and caveats. No inputs, factors or hashes, and nurses cannot run an assessment. 404 when none exists.")
  @GetMapping("/nurse/me/encounters/{id}/heart-risk")
  Map<String,Object> heartRisk(@PathVariable long id, Authentication auth) {
    long nurse = care.actor(auth);
    nurseEncounter(id, nurse);
    Map<String,Object> latest = heartRisk.latest(id, false);
    if (latest == null) throw new NotFound();
    return latest;
  }

  @Operation(summary = "Register an encounter", description = "Intake fields only; nurses cannot diagnose or prescribe.")
  @PostMapping("/nurse/me/encounters") @Transactional
  Map<String,Object> intake(@Valid @RequestBody IntakeInput input,Authentication auth) {
    long nurse = care.actor(auth);
    String visitType = (input.visitType()==null||input.visitType().isBlank())?"EMERGENCY":input.visitType().toUpperCase();
    if (!EncounterController.VISIT_TYPES.contains(visitType)) throw new BadRequest("Unsupported visit type");
    Instant occurred = (input.occurredAt()==null||input.occurredAt().isBlank())?Instant.now():parseInstant(input.occurredAt());
    if (occurred.isAfter(Instant.now().plus(5,ChronoUnit.HOURS))) throw new BadRequest("Encounter time cannot be in the future");
    care.one("select n.patient_id from nurse_patient_assignment n join app_user u on u.id=n.patient_id where n.nurse_id=? and n.patient_id=? and u.active=true",nurse,input.patientId());
    // The treating doctor is the patient's clinician of record: the assigned doctor who saw them most recently.
    List<Map<String,Object>> doctors = care.db().queryForList(
      "select a.doctor_id from doctor_patient_assignment a join app_user d on d.id=a.doctor_id and d.active=true "
      + "left join encounter e on e.doctor_id=a.doctor_id and e.patient_id=a.patient_id "
      + "where a.patient_id=? group by a.doctor_id order by max(e.occurred_at) is null, max(e.occurred_at) desc, a.doctor_id limit 1",input.patientId());
    if (doctors.isEmpty()) throw new BadRequest("This patient has no assigned doctor yet. Ask an administrator to assign one.");
    long doctor = ((Number) doctors.get(0).get("doctor_id")).longValue();
    long id = care.insert("insert into encounter(organization_id,patient_id,doctor_id,visit_type,status,chief_complaint,occurred_at) select u.organization_id,?,?,?,'OPEN',?,? from app_user u where u.id=?",
      input.patientId(),doctor,visitType,input.chiefComplaint().trim(),Timestamp.from(occurred),input.patientId());
    care.event(id,nurse,"ENCOUNTER_CREATED",visitType+" encounter registered by nursing",Json.write(Map.of("chiefComplaint",input.chiefComplaint().trim())));
    care.audit(nurse,"ENCOUNTER_REGISTERED","encounter",id);
    return Map.of("id",id,"status","OPEN");
  }

  @Operation(summary = "Record vitals (nursing)", description = "Same vital rules and flags as the doctor path.")
  @PostMapping("/nurse/me/encounters/{id}/vitals") @Transactional
  Map<String,Object> addVital(@PathVariable long id,@Valid @RequestBody VitalInput input,Authentication auth) {
    long nurse = care.actor(auth);
    nurseEncounter(id,nurse);
    VitalRules.Validated vital = VitalRules.validate(input.type(),input.value(),input.unit(),parseInstant(input.observedAt()));
    if (vital.observedAt().isAfter(Instant.now())) throw new BadRequest("Observation time must be in the past");
    if (vital.observedAt().isBefore(Instant.now().minus(7,ChronoUnit.DAYS))) throw new BadRequest("Observation time is too far back");
    String source = (input.source()==null||input.source().isBlank())?"nursing entry":input.source().trim();
    long rowId = care.insert("insert into vital_observation(encounter_id,observed_at,type,numeric_value,unit,source) values(?,?,?,?,?,?)",id,Timestamp.from(vital.observedAt()),vital.type(),vital.value(),vital.unit(),source);
    Map<String,Object> detail = new java.util.LinkedHashMap<>();
    detail.put("type",vital.type());
    detail.put("value",vital.value());
    detail.put("unit",vital.unit());
    detail.put("observedAt",vital.observedAt().toString());
    detail.put("source",source);
    care.event(id,nurse,"VITALS_RECORDED",vital.type()+" recorded by nursing",Json.write(detail));
    care.audit(nurse,"VITALS_RECORDED","vital_observation",rowId);
    flags.evaluate(id,rowId,vital.type(),vital.value());
    return Map.of("id",rowId,"type",vital.type(),"unit",vital.unit());
  }

  @Operation(summary = "Attach audio (nursing)", description = "Delegates to the shared evidence pipeline, including lung-sound analysis and the optional `device` stethoscope.")
  @PostMapping(value="/nurse/me/encounters/{id}/audio", consumes="multipart/form-data") @Transactional
  AttachResponse uploadAudio(@PathVariable long id,@RequestPart("file") MultipartFile file,
      @RequestParam(defaultValue="AUSCULTATION") String kind,@RequestParam(required=false) String recordedAt,
      @RequestParam(required=false) String bodyLocation,@RequestParam(required=false) Double durationSeconds,
      @RequestParam(required=false) String note,@RequestParam(required=false) String device,Authentication auth) throws Exception {
    long nurse = care.actor(auth);
    Map<String,Object> encounter = nurseEncounter(id,nurse);
    return evidence.attachAudio(encounter,nurse,file,kind,recordedAt,bodyLocation,durationSeconds,note,device);
  }

  @Operation(summary = "Read evidence (nursing)", description = "Scope-checked stream for assigned encounters.")
  @GetMapping("/nurse/me/media/{resource}/{id}")
  ResponseEntity<org.springframework.core.io.FileSystemResource> download(@PathVariable String resource,@PathVariable long id,Authentication auth) {
    long nurse = care.actor(auth);
    if (!resource.equals("imaging") && !resource.equals("audio")) throw new NotFound();
    String table = resource.equals("imaging")?"imaging_study":"audio_recording";
    Map<String,Object> row = care.one("select t.id,t.content_type,t.file_ref,t.original_name,t.status from " + table + " t join encounter e on e.id=t.encounter_id join nurse_patient_assignment n on n.patient_id=e.patient_id where t.id=? and n.nurse_id=?",id,nurse);
    return evidence.stream(row,resource,nurse);
  }

  private Instant parseInstant(String raw) {
    if (raw == null || raw.isBlank()) throw new BadRequest("Missing timestamp");
    try { String text = raw.trim(); if (text.endsWith("Z")) return Instant.parse(text); }
    catch (Exception e) { throw new BadRequest("Invalid timestamp format (use ISO 8601 UTC)"); }
    throw new BadRequest("Invalid timestamp format (use ISO 8601 UTC)");
  }
}

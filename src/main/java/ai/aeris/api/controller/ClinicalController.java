package ai.aeris.api.controller;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.dto.ClinicalDtos.DiagnosisInput;
import ai.aeris.api.dto.ClinicalDtos.PrescriptionInput;
import ai.aeris.api.dto.ClinicalDtos.ReleaseInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "03 · Doctor — diagnoses & prescriptions")
public class ClinicalController {
  private final CareRepository care;
  ClinicalController(CareRepository care) {this.care=care;}
  @Operation(summary = "Add a diagnosis", description = "Draft on an assigned encounter; coded (ICD-style) or free text. Audited.")
  @PostMapping("/doctor/me/diagnoses") @Transactional Map<String,Object> addDiagnosis(@Valid @RequestBody DiagnosisInput input,Authentication auth) {
    long doctor=care.actor(auth);care.assignedEncounter(input.encounterId(),doctor);
    if(!input.status().equals("WORKING")&&!input.status().equals("CONFIRMED"))throw new BadRequest("Invalid diagnosis status");
    long id=care.insert("insert into diagnosis(encounter_id,author_id,code_system,code,description,status) values(?,?,?,?,?,?)",input.encounterId(),doctor,input.codeSystem(),input.code(),input.description().trim(),input.status());
    care.audit(doctor,"DIAGNOSIS_CREATED","diagnosis",id);return Map.of("id",id);
  }
  @Operation(summary = "Edit a diagnosis", description = "Optimistic version check; only the authoring doctor and open states.")
  @PatchMapping("/doctor/me/diagnoses/{id}") @Transactional Map<String,Object> editDiagnosis(@PathVariable long id,@Valid @RequestBody DiagnosisInput input,Authentication auth) {
    long doctor=care.actor(auth);care.assignedEncounter(input.encounterId(),doctor);
    care.one("select d.id from diagnosis d where d.id=? and d.encounter_id=? and d.author_id=? and d.status<>'RETRACTED' for update",id,input.encounterId(),doctor);
    if(!input.status().equals("WORKING")&&!input.status().equals("CONFIRMED"))throw new BadRequest("Invalid diagnosis status");
    care.db().update("update diagnosis set code_system=?,code=?,description=?,status=?,released_at=null,version=version+1 where id=?",input.codeSystem(),input.code(),input.description().trim(),input.status(),id);
    care.audit(doctor,"DIAGNOSIS_UPDATED","diagnosis",id);return Map.of("id",id);
  }
  @Operation(summary = "Retract a diagnosis", description = "Soft retraction; the row is never physically deleted.")
  @DeleteMapping("/doctor/me/diagnoses/{id}") @Transactional void retractDiagnosis(@PathVariable long id,Authentication auth) {
    long doctor=care.actor(auth);care.one("select d.id from diagnosis d join encounter e on e.id=d.encounter_id join doctor_patient_assignment a on a.doctor_id=e.doctor_id and a.patient_id=e.patient_id where d.id=? and d.author_id=? and e.doctor_id=? for update",id,doctor,doctor);
    care.db().update("update diagnosis set status='RETRACTED',version=version+1 where id=?",id);care.audit(doctor,"DIAGNOSIS_RETRACTED","diagnosis",id);
  }
  @Operation(summary = "Release a diagnosis to the patient", description = "Makes the confirmed diagnosis visible in the patient record.")
  @PostMapping("/doctor/me/diagnoses/{id}/release") @Transactional Map<String,Object> releaseDiagnosis(@PathVariable long id,Authentication auth) {
    long doctor=care.actor(auth);Map<String,Object> dx=care.one("select d.id,d.status from diagnosis d join encounter e on e.id=d.encounter_id join doctor_patient_assignment a on a.doctor_id=e.doctor_id and a.patient_id=e.patient_id where d.id=? and d.author_id=? and e.doctor_id=? for update",id,doctor,doctor);
    if(!"CONFIRMED".equals(dx.get("status")))throw new Conflict("Only confirmed diagnoses can be shared");
    care.db().update("update diagnosis set released_at=UTC_TIMESTAMP(6),version=version+1 where id=?",id);care.audit(doctor,"DIAGNOSIS_RELEASED","diagnosis",id);care.notify(care.number(care.one("select e.patient_id from diagnosis d join encounter e on e.id=d.encounter_id where d.id=?",id),"patient_id"),"DIAGNOSIS_RELEASED","New information in your records","Your care team shared a confirmed diagnosis with you.");return Map.of("id",id,"released",true);
  }
  @Operation(summary = "Draft a prescription", description = "Items with dose/route/frequency text; draft until signed.")
  @PostMapping("/doctor/me/prescriptions") @Transactional Map<String,Object> draftPrescription(@Valid @RequestBody PrescriptionInput input,Authentication auth) {
    long doctor=care.actor(auth);care.assignedEncounter(input.encounterId(),doctor);
    long id=care.insert("insert into prescription(encounter_id,author_id,status) values(?,?,'DRAFT')",input.encounterId(),doctor);
    care.insert("insert into prescription_item(prescription_id,item_name,dose_text,route_text,frequency_text,duration_text,instructions) values(?,?,?,?,?,?,?)",id,input.itemName().trim(),input.doseText(),input.routeText(),input.frequencyText(),input.durationText(),input.instructions());
    care.audit(doctor,"PRESCRIPTION_DRAFTED","prescription",id);return Map.of("id",id,"status","DRAFT");
  }
  private Map<String,Object> ownedPrescription(long id,long doctor) {
    return care.one("select r.id,r.status,r.encounter_id from prescription r join encounter e on e.id=r.encounter_id join doctor_patient_assignment a on a.doctor_id=e.doctor_id and a.patient_id=e.patient_id where r.id=? and r.author_id=? and e.doctor_id=? for update",id,doctor,doctor);
  }
  @Operation(summary = "Edit a prescription", description = "Only drafts; signed prescriptions are immutable.")
  @PatchMapping("/doctor/me/prescriptions/{id}") @Transactional Map<String,Object> editPrescription(@PathVariable long id,@Valid @RequestBody PrescriptionInput input,Authentication auth) {
    long doctor=care.actor(auth);Map<String,Object> rx=ownedPrescription(id,doctor);
    if(!"DRAFT".equals(rx.get("status"))||care.number(rx,"encounter_id")!=input.encounterId())throw new Conflict("Only matching drafts can be edited");
    care.db().update("update prescription_item set item_name=?,dose_text=?,route_text=?,frequency_text=?,duration_text=?,instructions=? where prescription_id=?",input.itemName().trim(),input.doseText(),input.routeText(),input.frequencyText(),input.durationText(),input.instructions(),id);
    care.db().update("update prescription set version=version+1 where id=?",id);care.audit(doctor,"PRESCRIPTION_EDITED","prescription",id);return Map.of("id",id);
  }
  @Operation(summary = "Sign a prescription", description = "Freezes content and records the signer and timestamp.")
  @PostMapping("/doctor/me/prescriptions/{id}/sign") @Transactional Map<String,Object> signPrescription(@PathVariable long id,Authentication auth) {
    long doctor=care.actor(auth);Map<String,Object> rx=ownedPrescription(id,doctor);
    if(!"DRAFT".equals(rx.get("status")))throw new Conflict("Only drafts can be signed");
    care.db().update("update prescription set status='SIGNED',signed_at=UTC_TIMESTAMP(6),version=version+1 where id=?",id);care.audit(doctor,"PRESCRIPTION_SIGNED","prescription",id);return Map.of("id",id,"status","SIGNED");
  }
  @Operation(summary = "Void a prescription", description = "Soft void with audit; never a physical delete.")
  @DeleteMapping("/doctor/me/prescriptions/{id}") @Transactional void voidPrescription(@PathVariable long id,Authentication auth) {
    long doctor=care.actor(auth);ownedPrescription(id,doctor);
    care.db().update("update prescription set status='VOID',version=version+1 where id=?",id);care.audit(doctor,"PRESCRIPTION_VOIDED","prescription",id);
  }
  @Operation(summary = "Release a prescription", description = "Patients see signed, released prescriptions only.")
  @PostMapping("/doctor/me/prescriptions/{id}/release") @Transactional Map<String,Object> releasePrescription(@PathVariable long id,Authentication auth) {
    long doctor=care.actor(auth);Map<String,Object> rx=ownedPrescription(id,doctor);
    if(!"SIGNED".equals(rx.get("status")))throw new Conflict("Only signed prescriptions can be shared");
    care.db().update("update prescription set released_at=UTC_TIMESTAMP(6),version=version+1 where id=?",id);care.audit(doctor,"PRESCRIPTION_RELEASED","prescription",id);care.notify(care.number(care.one("select e.patient_id from prescription r join encounter e on e.id=r.encounter_id where r.id=?",id),"patient_id"),"PRESCRIPTION_RELEASED","New information in your records","A prescription was shared with you in My records.");return Map.of("id",id,"released",true);
  }
  @Operation(summary = "Release the visit summary", description = "Publishes the patient-visible summary for the encounter.")
  @PostMapping("/doctor/me/encounters/{id}/release") @Transactional Map<String,Object> release(@PathVariable long id,@Valid @RequestBody ReleaseInput input,Authentication auth) {
    long doctor=care.actor(auth);care.assignedEncounter(id,doctor);
    Integer count=care.db().queryForObject("select count(*) from patient_release where encounter_id=?",Integer.class,id);
    if(count!=null&&count>0)throw new Conflict("Summary already released; amend through a documented correction workflow");
    long release=care.insert("insert into patient_release(encounter_id,released_by,summary_text,released_at) values(?,?,?,UTC_TIMESTAMP(6))",id,doctor,input.summary().trim());
    care.db().update("update diagnosis set released_at=UTC_TIMESTAMP(6) where encounter_id=? and status='CONFIRMED' and released_at is null",id);
    care.db().update("update prescription set released_at=UTC_TIMESTAMP(6) where encounter_id=? and status='SIGNED' and released_at is null",id);
    care.audit(doctor,"PATIENT_SUMMARY_RELEASED","patient_release",release);care.notify(care.number(care.one("select patient_id from encounter where id=?",id),"patient_id"),"SUMMARY_RELEASED","Your visit summary is ready","Your care team shared a summary with you in My records.");return Map.of("id",release);
  }
  @Operation(summary = "My care team", description = "Assigned, active clinicians for the caller.")
  @GetMapping("/patient/me/care-team") List<Map<String,Object>> careTeam(Authentication auth) {
    long patient=care.actor(auth);
    return care.db().queryForList("select u.id,u.display_name,s.name as specialty,d.location_label from doctor_patient_assignment a join app_user u on u.id=a.doctor_id join doctor_profile d on d.user_id=u.id left join specialty s on s.id=d.specialty_id where a.patient_id=? and u.active=true order by u.display_name",patient);
  }
  @Operation(summary = "My records", description = "Released summaries, confirmed released diagnoses and signed released prescriptions only.")
  @GetMapping("/patient/me/records") Map<String,Object> myRecords(Authentication auth) {
    long patient=care.actor(auth);care.audit(patient,"PATIENT_RECORD_READ","app_user",patient);
    return Map.of("summaries",care.db().queryForList("select r.id as release_id,e.id as encounter_id,r.summary_text,r.released_at from patient_release r join encounter e on e.id=r.encounter_id where e.patient_id=? order by r.released_at desc",patient),
      "diagnoses",care.db().queryForList("select d.description,d.code_system,d.code,d.created_at from diagnosis d join encounter e on e.id=d.encounter_id where e.patient_id=? and d.status='CONFIRMED' and d.released_at is not null order by d.created_at desc",patient),
      "prescriptions",care.db().queryForList("select p.id,i.item_name,i.dose_text,i.route_text,i.frequency_text,i.duration_text,i.instructions,p.signed_at from prescription p join prescription_item i on i.prescription_id=p.id join encounter e on e.id=p.encounter_id where e.patient_id=? and p.status='SIGNED' and p.released_at is not null order by p.signed_at desc",patient));
  }
}

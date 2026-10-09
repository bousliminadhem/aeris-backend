package ai.aeris.api;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.ApiErrors.*;

/**
 * Prescription refill requests. Patients ask their assigned clinician; decisions
 * are clinician-owned and audited; both sides are notified through the
 * backend-owned notification center.
 */
@RestController
@RequestMapping("/api/v1")
public class RefillController {
  private final CareRepository care;
  RefillController(CareRepository care) { this.care = care; }

  record RefillInput(@NotNull Long doctorId,@NotBlank @Size(min=2,max=240) String medicationName,@Size(max=500) String note) {}
  record DecisionInput(@NotBlank String action,@Size(max=500) String note) {}

  @GetMapping("/patient/me/refills")
  List<Map<String,Object>> mine(Authentication auth) {
    long patient = care.actor(auth);
    return care.db.queryForList(
      "select r.id,r.medication_name,r.note,r.status,r.decision_note,date_format(r.decided_at,'%Y-%m-%dT%TZ') as decided_at,date_format(r.created_at,'%Y-%m-%dT%TZ') as created_at,u.display_name as doctor_name "
      + "from refill_request r join app_user u on u.id=r.doctor_id where r.patient_id=? order by r.created_at desc limit 50", patient);
  }

  @PostMapping("/patient/me/refills") @Transactional
  Map<String,Object> request(@Valid @RequestBody RefillInput input,Authentication auth) {
    long patient = care.actor(auth);
    care.one("select a.patient_id from doctor_patient_assignment a join app_user u on u.id=a.doctor_id where a.patient_id=? and a.doctor_id=? and u.active=true",patient,input.doctorId());
    long id = care.insert("insert into refill_request(organization_id,patient_id,doctor_id,medication_name,note) select u.organization_id,?,?,?,? from app_user u where u.id=?",
      patient,input.doctorId(),input.medicationName().trim(),(input.note()==null||input.note().isBlank())?null:input.note().trim(),input.doctorId());
    care.notify(input.doctorId(),"REFILL_REQUESTED","Refill request from your patient",input.medicationName().trim());
    care.audit(patient,"REFILL_REQUESTED","refill_request",id);
    return Map.of("id",id,"status","REQUESTED");
  }

  @GetMapping("/doctor/me/refills")
  List<Map<String,Object>> inbox(Authentication auth) {
    long doctor = care.actor(auth);
    return care.db.queryForList(
      "select r.id,r.medication_name,r.note,r.status,r.decision_note,date_format(r.created_at,'%Y-%m-%dT%TZ') as created_at,u.display_name as patient_name "
      + "from refill_request r join app_user u on u.id=r.patient_id where r.doctor_id=? order by r.status='REQUESTED' desc, r.created_at desc limit 50", doctor);
  }

  @PatchMapping("/doctor/me/refills/{id}") @Transactional
  Map<String,Object> decide(@PathVariable long id,@RequestBody DecisionInput input,Authentication auth) {
    long doctor = care.actor(auth);
    String action = input.action()==null?"":input.action().trim().toUpperCase();
    if (!action.equals("APPROVE")&&!action.equals("DENY")&&!action.equals("FULFILL")) throw new BadRequest("Unsupported decision");
    Map<String,Object> row = care.one("select id,status,patient_id,medication_name from refill_request where id=? and doctor_id=? for update",id,doctor);
    String current = (String) row.get("status");
    String next;
    switch (action) {
      case "APPROVE" -> { if (!current.equals("REQUESTED")) throw new Conflict("Only requested refills can be approved"); next="APPROVED"; }
      case "DENY" -> { if (!current.equals("REQUESTED")) throw new Conflict("Only requested refills can be denied"); next="DENIED"; }
      default -> { if (!current.equals("APPROVED")) throw new Conflict("Only approved refills can be marked fulfilled"); next="FULFILLED"; }
    }
    care.db.update("update refill_request set status=?,decision_note=?,decided_by=?,decided_at=UTC_TIMESTAMP(6),version=version+1 where id=?",next,(input.note()==null||input.note().isBlank())?null:input.note().trim(),doctor,id);
    care.notify(care.number(row,"patient_id"),"REFILL_DECIDED","Update on your refill request",((String) row.get("medication_name"))+" — "+next.toLowerCase());
    care.audit(doctor,"REFILL_"+next,"refill_request",id);
    return Map.of("id",id,"status",next);
  }
}

package ai.aeris.api;

import java.util.List;
import java.util.Map;
import java.util.Set;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.ApiErrors.*;

/**
 * Patient-authored background context (the "fiche"): allergies, medications, conditions,
 * surgery/family history, smoking, plus questions and concerns for the care team.
 * Provenance is always preserved: rows carry who entered them and when; edits bump version.
 */
@RestController
@RequestMapping("/api/v1")
public class PatientContextController {
  static final Set<String> CATEGORIES = Set.of("ALLERGY","MEDICATION","CONDITION","SURGERY_HISTORY","FAMILY_HISTORY","SMOKING","QUESTION","CONCERN");
  private static final Set<String> STATUSES = Set.of("ACTIVE","RESOLVED","RETRACTED");
  private final CareRepository care;
  PatientContextController(CareRepository care) { this.care = care; }

  record EntryInput(@NotBlank @Size(min=3,max=16) String category,@NotBlank @Size(min=2,max=160) String label,@Size(max=1000) String detail) {}
  record EditInput(@Size(min=2,max=160) String label,@Size(max=1000) String detail,@NotBlank @Size(min=6,max=10) String status) {}

  @GetMapping("/patient/me/context")
  List<Map<String,Object>> mine(Authentication auth) {
    long patient = care.actor(auth);
    care.audit(patient,"PATIENT_CONTEXT_READ","app_user",patient);
    return care.db.queryForList("select c.id,c.category,c.label,c.detail,c.status,c.entered_by_role,c.version,date_format(c.recorded_at,'%Y-%m-%dT%TZ') as recorded_at,date_format(c.updated_at,'%Y-%m-%dT%TZ') as updated_at from patient_context_entry c where c.patient_id=? and c.status<>'RETRACTED' order by c.recorded_at desc",patient);
  }

  @PostMapping("/patient/me/context") @Transactional
  Map<String,Object> add(@Valid @RequestBody EntryInput input,Authentication auth) {
    long patient = care.actor(auth);
    String category = input.category().toUpperCase();
    if (!CATEGORIES.contains(category)) throw new BadRequest("Unsupported context category");
    long id = care.insert("insert into patient_context_entry(patient_id,category,label,detail,recorded_by,entered_by_role) values(?,?,?,?,?,'PATIENT')",
      patient,category,input.label().trim(),(input.detail()==null||input.detail().isBlank())?null:input.detail().trim(),patient);
    care.audit(patient,"PATIENT_CONTEXT_ADDED","patient_context_entry",id);
    return Map.of("id",id,"status","ACTIVE");
  }

  @PatchMapping("/patient/me/context/{id}") @Transactional
  Map<String,Object> edit(@PathVariable long id,@Valid @RequestBody EditInput input,Authentication auth) {
    long patient = care.actor(auth);
    String status = input.status().toUpperCase();
    if (!STATUSES.contains(status)) throw new BadRequest("Unsupported context status");
    Map<String,Object> row = care.one("select id,label,detail from patient_context_entry where id=? and patient_id=? and recorded_by=? for update",id,patient,patient);
    String label = (input.label()==null||input.label().isBlank()) ? (String) row.get("label") : input.label().trim();
    String detail = input.detail()==null ? (String) row.get("detail") : (input.detail().isBlank()?null:input.detail().trim());
    int count = care.db.update("update patient_context_entry set label=?,detail=?,status=?,version=version+1 where id=?",label,detail,status,id);
    if (count!=1) throw new Conflict("Context entry could not be updated");
    care.audit(patient,"PATIENT_CONTEXT_UPDATED","patient_context_entry",id);
    return Map.of("id",id,"status",status);
  }

  @DeleteMapping("/patient/me/context/{id}") @Transactional
  void retract(@PathVariable long id,Authentication auth) {
    long patient = care.actor(auth);
    care.one("select id from patient_context_entry where id=? and patient_id=? and recorded_by=? for update",id,patient,patient);
    care.db.update("update patient_context_entry set status='RETRACTED',version=version+1 where id=?",id);
    care.audit(patient,"PATIENT_CONTEXT_RETRACTED","patient_context_entry",id);
  }
}

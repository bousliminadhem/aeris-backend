package ai.aeris.api;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.ApiErrors.*;

/**
 * Structured note templates. Organization templates (owner NULL) are shared and
 * read-only for clinicians; each clinician may additionally keep personal ones.
 */
@RestController
@RequestMapping("/api/v1")
public class NoteTemplateController {
  private final CareRepository care;
  NoteTemplateController(CareRepository care) { this.care = care; }

  record TemplateInput(@NotBlank @Size(min=2,max=120) String title,@NotBlank @Size(min=4,max=10000) String body,@Size(max=24) String visitType) {}

  @GetMapping("/doctor/me/note-templates")
  List<Map<String,Object>> list(@RequestParam(required=false) String visitType,Authentication auth) {
    long doctor = care.actor(auth);
    long organizationId = care.number(care.one("select organization_id from app_user where id=?",doctor),"organization_id");
    String sql = "select t.id,t.title,t.body,t.visit_type,(t.owner_id is null) as shared,date_format(t.created_at,'%Y-%m-%dT%TZ') as created_at from note_template t where t.organization_id=? and (t.owner_id is null or t.owner_id=?)";
    if (visitType != null && !visitType.isBlank()) {
      if (!visitType.matches("[A-Z_]{3,16}")) throw new BadRequest("Invalid visit type filter");
      sql += " and (t.visit_type is null or t.visit_type=?)";
      return care.db.queryForList(sql + " order by shared desc, t.title", organizationId, doctor, visitType);
    }
    return care.db.queryForList(sql + " order by shared desc, t.title", organizationId, doctor);
  }

  @PostMapping("/doctor/me/note-templates") @Transactional
  Map<String,Object> create(@Valid @RequestBody TemplateInput input,Authentication auth) {
    long doctor = care.actor(auth);
    String visitType = normalize(input.visitType());
    long organizationId = care.number(care.one("select organization_id from app_user where id=?",doctor),"organization_id");
    long id = care.insert("insert into note_template(organization_id,owner_id,title,body,visit_type) values(?,?,?,?,?)",organizationId,doctor,input.title().trim(),input.body().trim(),visitType);
    care.audit(doctor,"NOTE_TEMPLATE_CREATED","note_template",id);
    return Map.of("id",id);
  }

  @PatchMapping("/doctor/me/note-templates/{id}") @Transactional
  Map<String,Object> edit(@PathVariable long id,@Valid @RequestBody TemplateInput input,Authentication auth) {
    long doctor = care.actor(auth);
    care.one("select id from note_template where id=? and owner_id=?",id,doctor);
    care.db.update("update note_template set title=?,body=?,visit_type=? where id=? and owner_id=?",input.title().trim(),input.body().trim(),normalize(input.visitType()),id,doctor);
    care.audit(doctor,"NOTE_TEMPLATE_UPDATED","note_template",id);
    return Map.of("id",id);
  }

  @DeleteMapping("/doctor/me/note-templates/{id}") @Transactional
  void delete(@PathVariable long id,Authentication auth) {
    long doctor = care.actor(auth);
    care.one("select id from note_template where id=? and owner_id=?",id,doctor);
    care.db.update("delete from note_template where id=? and owner_id=?",id,doctor);
    care.audit(doctor,"NOTE_TEMPLATE_DELETED","note_template",id);
  }

  private String normalize(String visitType) {
    if (visitType == null || visitType.isBlank()) return null;
    String value = visitType.trim().toUpperCase();
    if (!EncounterController.VISIT_TYPES.contains(value)) throw new BadRequest("Unsupported visit type");
    return value;
  }
}

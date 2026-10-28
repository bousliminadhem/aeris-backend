package ai.aeris.api.controller;

import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ai.aeris.api.common.ApiErrors;
import ai.aeris.api.repository.CareRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Clinician view of the patient fiche: demographics, background context (patient- and
 * clinician-entered, provenance preserved), and the encounter history for this relationship.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "06 · Doctor — patients & documents")
public class FicheController {
  private final CareRepository care;
  FicheController(CareRepository care) { this.care = care; }

  @Operation(summary = "Longitudinal patient fiche", description = "Assigned patients only: context, vitals, shared reports and encounter history.")
  @GetMapping("/doctor/me/patients/{id}")
  Map<String,Object> fiche(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> patient = care.one(
      "select u.id,u.display_name,u.email,date_format(p.birth_date,'%Y-%m-%d') as birth_date,u.phone,p.preferred_language,p.emergency_contact_name,p.emergency_contact_phone "
      + "from doctor_patient_assignment a join patient_profile p on p.user_id=a.patient_id join app_user u on u.id=a.patient_id "
      + "where a.doctor_id=? and a.patient_id=?", doctor, id);
    care.audit(doctor, "PATIENT_FICHE_READ", "app_user", id);
    Map<String,Object> out = new java.util.LinkedHashMap<>(patient);
    out.put("context", care.db().queryForList(
      "select c.id,c.category,c.label,c.detail,c.status,c.entered_by_role,c.version,date_format(c.recorded_at,'%Y-%m-%dT%TZ') as recorded_at "
      + "from patient_context_entry c where c.patient_id=? and c.status<>'RETRACTED' order by c.recorded_at desc", id));
    out.put("patientVitals", care.db().queryForList(
      "select v.id,v.type,v.numeric_value,v.unit,v.device_note,date_format(v.recorded_at,'%Y-%m-%dT%TZ') as recorded_at "
      + "from patient_vitals_entry v where v.patient_id=? and v.shared=1 order by v.recorded_at desc limit 40", id));
    out.put("sharedReports", care.db().queryForList(
      "select r.id,r.kind,r.status,JSON_UNQUOTE(JSON_EXTRACT(r.report_json,'$.urgency')) as urgency,JSON_UNQUOTE(JSON_EXTRACT(r.report_json,'$.headline')) as headline, "
      + "date_format(r.created_at,'%Y-%m-%dT%TZ') as created_at "
      + "from patient_report r where r.patient_id=? and r.status='SHARED' and r.shared_with_doctor_id=? order by r.created_at desc limit 20", id, doctor));
    out.put("encounters", care.db().queryForList(
      "select e.id,e.visit_type,e.status,e.chief_complaint,date_format(e.occurred_at,'%Y-%m-%dT%TZ') as occurred_at "
      + "from encounter e where e.patient_id=? and e.doctor_id=? order by e.occurred_at desc limit 10", id, doctor));
    return out;
  }

  @Operation(summary = "Patient roster", description = "Patients assigned to the caller.")
  @GetMapping("/doctor/me/patients")
  List<Map<String,Object>> roster(@org.springframework.web.bind.annotation.RequestParam(required=false) String q, Authentication auth) {
    long doctor = care.actor(auth);
    if (q != null && q.length() > 80) throw new ApiErrors.BadRequest("Search query too long");
    String like = (q == null || q.isBlank()) ? null : q.trim() + "%";
    String sql = "select u.id,u.display_name,p.birth_date,u.phone,p.preferred_language "
      + "from doctor_patient_assignment a join app_user u on u.id=a.patient_id join patient_profile p on p.user_id=u.id "
      + "where a.doctor_id=?" + (like == null ? "" : " and u.display_name like ?") + " order by u.display_name";
    return like == null ? care.db().queryForList(sql, doctor) : care.db().queryForList(sql, doctor, like);
  }
}

package ai.aeris.api.controller;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import ai.aeris.api.repository.CareRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Cross-cutting views built only from records the caller may already read.
 *
 * <ul>
 *   <li>Doctor worklist: everything waiting on the clinician's decision, one actionable list.</li>
 *   <li>Patient timeline: the patient's own care history (released content only), newest first.</li>
 * </ul>
 * Both are deterministic queries (no model output) and add no new authority.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "17 · Care overview")
public class CareOverviewController {
  private static final String TS = "'%Y-%m-%dT%TZ'";
  private final CareRepository care;
  CareOverviewController(CareRepository care) { this.care = care; }

  @Operation(summary = "Decisions pending", description = "Unsigned prescriptions, working diagnoses, decided encounters not yet shared, unread patient messages, pending refills and appointment requests, plus open encounters without vitals in the last 6 hours.")
  @GetMapping("/doctor/me/worklist")
  Map<String,Object> worklist(Authentication auth) {
    long doctor = care.actor(auth);
    List<Map<String,Object>> items = new ArrayList<>();
    add(items, "PRESCRIPTION_UNSIGNED", "select r.id as ref,e.id as encounter_id,u.display_name as patient_name,concat('Unsigned: ',i.item_name) as label,date_format(r.created_at," + TS + ") as since "
      + "from prescription r join prescription_item i on i.prescription_id=r.id join encounter e on e.id=r.encounter_id join app_user u on u.id=e.patient_id where e.doctor_id=? and r.status='DRAFT'", doctor);
    add(items, "DIAGNOSIS_WORKING", "select d.id as ref,e.id as encounter_id,u.display_name as patient_name,concat('Working diagnosis: ',d.description) as label,date_format(d.created_at," + TS + ") as since "
      + "from diagnosis d join encounter e on e.id=d.encounter_id join app_user u on u.id=e.patient_id where e.doctor_id=? and d.status='WORKING'", doctor);
    add(items, "SUMMARY_NOT_SHARED", "select e.id as ref,e.id as encounter_id,u.display_name as patient_name,concat(lower(e.status),' encounter has no patient summary yet') as label,date_format(e.occurred_at," + TS + ") as since "
      + "from encounter e join app_user u on u.id=e.patient_id left join patient_release r on r.encounter_id=e.id where e.doctor_id=? and e.status in ('DECIDED','CLOSED') and r.id is null", doctor);
    add(items, "VITALS_STALE", "select e.id as ref,e.id as encounter_id,u.display_name as patient_name,concat('No vitals in 6 h: ',e.chief_complaint) as label,date_format(coalesce(max(v.observed_at),e.occurred_at)," + TS + ") as since "
      + "from encounter e join app_user u on u.id=e.patient_id left join vital_observation v on v.encounter_id=e.id where e.doctor_id=? and e.status in ('OPEN','REVIEWING') and e.occurred_at > UTC_TIMESTAMP(6) - interval 72 hour "
      + "group by e.id,u.display_name,e.occurred_at having max(v.observed_at) is null or max(v.observed_at) < UTC_TIMESTAMP(6) - interval 6 hour", doctor);
    add(items, "MESSAGE_UNREAD", "select t.id as ref,t.encounter_id,u.display_name as patient_name,concat('Message: ',t.subject) as label,date_format(min(m.created_at)," + TS + ") as since "
      + "from care_thread t join app_user u on u.id=t.patient_id join care_message m on m.thread_id=t.id and m.sender_role='PATIENT' and m.read_at is null "
      + "join doctor_patient_assignment a on a.doctor_id=t.doctor_id and a.patient_id=t.patient_id where t.doctor_id=? group by t.id,t.encounter_id,u.display_name,t.subject", doctor);
    add(items, "REFILL_REQUESTED", "select r.id as ref,null as encounter_id,u.display_name as patient_name,concat('Refill: ',r.medication_name) as label,date_format(r.created_at," + TS + ") as since "
      + "from refill_request r join app_user u on u.id=r.patient_id where r.doctor_id=? and r.status='REQUESTED'", doctor);
    add(items, "APPOINTMENT_REQUESTED", "select a.id as ref,null as encounter_id,u.display_name as patient_name,'Appointment request awaiting confirmation' as label,date_format(a.requested_at," + TS + ") as since "
      + "from appointment a join app_user u on u.id=a.patient_id where a.doctor_id=? and a.status='REQUESTED'", doctor);
    items.sort(Comparator.comparing((Map<String,Object> m) -> String.valueOf(m.get("since"))));
    Map<String,Long> counts = new LinkedHashMap<>();
    for (Map<String,Object> item : items) counts.merge(String.valueOf(item.get("kind")), 1L, Long::sum);
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("total", items.size());
    out.put("counts", counts);
    out.put("items", items.size() > 200 ? items.subList(0, 200) : items);
    return out;
  }

  @Operation(summary = "My care timeline", description = "Released visit summaries, shared diagnoses and prescriptions, appointments, refills, symptom guides and conversations, newest first. Never includes unreleased clinical content.")
  @GetMapping("/patient/me/timeline")
  List<Map<String,Object>> timeline(Authentication auth) {
    long patient = care.actor(auth);
    List<Map<String,Object>> items = new ArrayList<>();
    add(items, "VISIT_SUMMARY", "select r.id as ref,e.id as encounter_id,'Visit summary shared' as label,u.display_name as detail,date_format(r.released_at," + TS + ") as at "
      + "from patient_release r join encounter e on e.id=r.encounter_id join app_user u on u.id=r.released_by where e.patient_id=?", patient);
    add(items, "DIAGNOSIS", "select d.id as ref,d.encounter_id,d.description as label,'Confirmed by your clinician' as detail,date_format(d.released_at," + TS + ") as at "
      + "from diagnosis d join encounter e on e.id=d.encounter_id where e.patient_id=? and d.status='CONFIRMED' and d.released_at is not null", patient);
    add(items, "PRESCRIPTION", "select p.id as ref,p.encounter_id,i.item_name as label,'Signed prescription' as detail,date_format(p.released_at," + TS + ") as at "
      + "from prescription p join prescription_item i on i.prescription_id=p.id join encounter e on e.id=p.encounter_id where e.patient_id=? and p.status='SIGNED' and p.released_at is not null", patient);
    add(items, "APPOINTMENT", "select a.id as ref,null as encounter_id,concat('Appointment ',lower(a.status)) as label,u.display_name as detail,date_format(coalesce(s.starts_at_utc,a.requested_at)," + TS + ") as at "
      + "from appointment a join app_user u on u.id=a.doctor_id left join availability_slot s on s.id=a.slot_id where a.patient_id=?", patient);
    add(items, "REFILL", "select r.id as ref,null as encounter_id,concat('Refill ',lower(r.status),': ',r.medication_name) as label,u.display_name as detail,date_format(coalesce(r.decided_at,r.created_at)," + TS + ") as at "
      + "from refill_request r join app_user u on u.id=r.doctor_id where r.patient_id=?", patient);
    add(items, "SYMPTOM_GUIDE", "select id as ref,null as encounter_id,'Symptom guide completed' as label,if(status='SHARED','Shared with your doctor','Kept private') as detail,date_format(created_at," + TS + ") as at "
      + "from patient_report where patient_id=?", patient);
    add(items, "CONVERSATION", "select t.id as ref,t.encounter_id,concat('Conversation: ',t.subject) as label,u.display_name as detail,date_format(t.created_at," + TS + ") as at "
      + "from care_thread t join app_user u on u.id=t.doctor_id where t.patient_id=?", patient);
    items.sort(Comparator.comparing((Map<String,Object> m) -> String.valueOf(m.get("at"))).reversed());
    care.audit(patient, "PATIENT_TIMELINE_READ", "app_user", patient);
    return items.size() > 300 ? items.subList(0, 300) : items;
  }

  private void add(List<Map<String,Object>> items, String kind, String sql, Object... args) {
    for (Map<String,Object> row : care.db().queryForList(sql, args)) {
      Map<String,Object> item = new LinkedHashMap<>();
      item.put("kind", kind);
      item.putAll(row);
      items.add(item);
    }
  }
}

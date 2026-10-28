package ai.aeris.api.controller;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ai.aeris.api.repository.CareRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Clinician digest: real "needs attention" counters and the latest timeline
 * activity, all strictly scoped to the signed-in doctor's own work.
 */
@RestController
@Tag(name = "12 · Notifications, templates & digest")
public class DigestController {
  private final CareRepository care;
  DigestController(CareRepository care) { this.care = care; }

  @Operation(summary = "Daily digest", description = "Assigned-encounter counters and recent activity for the caller.")
  @GetMapping("/api/v1/doctor/me/digest")
  Map<String,Object> digest(Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("appointmentsRequested", count("select count(*) from appointment where doctor_id=? and status='REQUESTED'", doctor));
    out.put("encountersOpen", count("select count(*) from encounter where doctor_id=? and status='OPEN'", doctor));
    out.put("encountersReviewing", count("select count(*) from encounter where doctor_id=? and status='REVIEWING'", doctor));
    out.put("encountersDecided", count("select count(*) from encounter where doctor_id=? and status='DECIDED'", doctor));
    out.put("patientsAssigned", count("select count(*) from doctor_patient_assignment where doctor_id=?", doctor));
    out.put("patientContextRecent", care.db().queryForObject(
      "select count(*) from patient_context_entry c join doctor_patient_assignment a on a.patient_id=c.patient_id where a.doctor_id=? and c.entered_by_role='PATIENT' and c.recorded_at > UTC_TIMESTAMP(6) - interval 7 day and c.status<>'RETRACTED'", Integer.class, doctor));
    out.put("events", care.db().queryForList(
      "select ev.id,ev.encounter_id,ev.event_type,ev.label,date_format(ev.happened_at,'%Y-%m-%dT%TZ') as happened_at,actor.display_name as actor_name "
      + "from encounter_event ev join encounter e on e.id=ev.encounter_id left join app_user actor on actor.id=ev.actor_id "
      + "where e.doctor_id=? order by ev.happened_at desc limit 8", doctor));
    care.audit(doctor, "DIGEST_READ", "app_user", doctor);
    return out;
  }

  private long count(String sql, Object... args) {
    Long value = care.db().queryForObject(sql, Long.class, args);
    return value == null ? 0 : value;
  }
}

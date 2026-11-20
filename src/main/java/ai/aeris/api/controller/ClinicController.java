package ai.aeris.api.controller;

import ai.aeris.api.common.Json;
import ai.aeris.api.dto.ClinicDtos.AdmitInput;
import ai.aeris.api.dto.ClinicDtos.CheckInInput;
import ai.aeris.api.dto.ClinicDtos.DischargeInput;
import ai.aeris.api.dto.ClinicDtos.RoundsInput;
import ai.aeris.api.dto.ClinicDtos.TransferInput;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.ClinicService;
import ai.aeris.api.service.NurseAccessService;
import ai.aeris.api.service.ClinicService.Viewer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;

/**
 * Clinic flows: the ward board, admissions (admit, transfer, discharge, round interval), nurse
 * rounds and shift handoff, outpatient arrivals and check-in, and the patient's own stay.
 * Every route re-checks the caller's assignment; occupants of other patients' beds stay anonymous.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "16 · Clinic — rooms, admissions, rounds")
public class ClinicController {
  private static final String ADMISSION_VIEW =
    "select a.id,a.encounter_id,a.patient_id,a.status,a.reason,a.observation_hours,a.discharge_note,"
    + "date_format(a.admitted_at,'%Y-%m-%dT%TZ') admitted_at,date_format(a.discharged_at,'%Y-%m-%dT%TZ') discharged_at,"
    + "u.id unit_id,u.code unit_code,u.name unit_name,u.kind unit_kind,r.code room_code,b.id bed_id,b.label bed_label,"
    + "du.display_name attending_doctor,timestampdiff(HOUR,a.admitted_at,coalesce(a.discharged_at,UTC_TIMESTAMP())) hours_admitted "
    + "from admission a join care_unit u on u.id=a.unit_id left join bed b on b.id=a.bed_id left join room r on r.id=b.room_id "
    + "join app_user du on du.id=a.attending_doctor_id ";

  private final CareRepository care;
  private final ClinicService clinic;
  private final NurseAccessService access;

  ClinicController(CareRepository care, ClinicService clinic, NurseAccessService access) { this.care = care; this.clinic = clinic; this.access = access; }

  // ------------------------------------------------------------------ doctor
  @Operation(summary = "Ward board", description = "Every unit, room and bed of the clinic. Beds of the doctor's own patients show the patient, day of stay, "
    + "round timing and the deterioration estimate; other occupied beds only show 'occupied'. Consultation rooms show the patient checked in.")
  @GetMapping("/doctor/me/ward")
  Map<String,Object> doctorWard(Authentication auth) {
    long doctor = care.actor(auth);
    Set<Long> mine = new HashSet<>(care.db().queryForList("select patient_id from doctor_patient_assignment where doctor_id=?", Long.class, doctor));
    return Map.of("units", clinic.board(clinic.organization(doctor), null, Viewer.DOCTOR, mine::contains));
  }

  @Operation(summary = "Free beds", description = "Available beds per inpatient unit (emergency, ward, ICU), for admitting or transferring a patient.")
  @GetMapping("/doctor/me/beds/available")
  List<Map<String,Object>> freeBeds(Authentication auth) {
    long doctor = care.actor(auth);
    List<Map<String,Object>> rows = care.db().queryForList(
      "select u.id unit_id,u.name unit_name,u.kind,u.observation_hours,b.id bed_id,r.code room_code,b.label bed_label "
      + "from care_unit u join room r on r.unit_id=u.id and r.active join bed b on b.room_id=r.id "
      + "where u.organization_id=? and u.active and u.kind<>'OUTPATIENT' and b.status='AVAILABLE' "
      + "and not exists (select 1 from admission a where a.active_bed=b.id) "
      + "order by field(u.kind,'ICU','WARD','EMERGENCY'),u.code,r.code,b.label", clinic.organization(doctor));
    Map<Object, Map<String,Object>> units = new LinkedHashMap<>();
    for (Map<String,Object> r : rows) {
      Map<String,Object> u = units.computeIfAbsent(r.get("unit_id"), k -> {
        Map<String,Object> m = new LinkedHashMap<>();
        m.put("unitId", r.get("unit_id")); m.put("unitName", r.get("unit_name")); m.put("kind", r.get("kind"));
        m.put("observationHours", r.get("observation_hours")); m.put("beds", new ArrayList<Map<String,Object>>());
        return m;
      });
      @SuppressWarnings("unchecked") List<Map<String,Object>> beds = (List<Map<String,Object>>) u.get("beds");
      beds.add(Map.of("id", r.get("bed_id"), "label", r.get("room_code") + " " + r.get("bed_label")));
    }
    return new ArrayList<>(units.values());
  }

  @Operation(summary = "Stay of an encounter", description = "The admission wrapping this encounter (current or past) with its bed history, or admission=null.")
  @GetMapping("/doctor/me/encounters/{id}/admission")
  Map<String,Object> encounterAdmission(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    List<Map<String,Object>> rows = care.db().queryForList(ADMISSION_VIEW + "where a.encounter_id=?", id);
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("admission", rows.isEmpty() ? null : admissionView(rows.get(0), true));
    return out;
  }

  @Operation(summary = "Admit the patient", description = "Admits the encounter's patient to an inpatient unit and bed. The encounter becomes INPATIENT, the bed OCCUPIED, "
    + "the unit's nurses get access and are notified. Refused if the patient is already admitted or the bed was just taken (409).")
  @PostMapping("/doctor/me/encounters/{id}/admit") @Transactional
  Map<String,Object> admit(@PathVariable long id, @Valid @RequestBody AdmitInput in, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> enc = care.writableEncounter(id, doctor);
    long patient = care.number(enc, "patient_id");
    if (care.db().queryForObject("select count(*) from admission where active_patient=?", Long.class, patient) > 0)
      throw new Conflict("This patient is already admitted. Transfer them instead.");
    if (care.db().queryForObject("select count(*) from admission where encounter_id=?", Long.class, id) > 0)
      throw new Conflict("This encounter already had a stay. Open a new encounter for a new admission.");
    Map<String,Object> unit = care.one("select id,name,kind,observation_hours from care_unit where id=? and organization_id=? and active", in.unitId(), enc.get("organization_id"));
    if ("OUTPATIENT".equals(unit.get("kind"))) throw new BadRequest("Patients are admitted to an emergency, ward or ICU unit, not the outpatient clinic");
    if (in.bedId() == null) throw new BadRequest("Choose a bed");
    String bed = takeBed(in.bedId(), in.unitId());
    int hours = in.observationHours() != null ? in.observationHours() : ((Number) unit.get("observation_hours")).intValue();
    long admission = care.insert("insert into admission(organization_id,patient_id,encounter_id,unit_id,bed_id,attending_doctor_id,reason,observation_hours,admitted_at,admitted_by) "
      + "values(?,?,?,?,?,?,?,?,UTC_TIMESTAMP(6),?)", enc.get("organization_id"), patient, id, in.unitId(), in.bedId(), care.number(enc, "doctor_id"), in.reason().trim(), hours, doctor);
    care.db().update("insert into bed_assignment(admission_id,bed_id,from_at,moved_by,reason) values(?,?,UTC_TIMESTAMP(6),?,?)", admission, in.bedId(), doctor, "Admission");
    care.db().update("update encounter set visit_type='INPATIENT',version=version+1 where id=?", id);
    access.grantUnitNurses(in.unitId(), patient);
    String where = unit.get("name") + " · " + bed;
    care.event(id, doctor, "PATIENT_ADMITTED", "Admitted to " + where, Json.write(Map.of("admissionId", admission, "unitId", in.unitId(), "bedId", in.bedId(), "observationHours", hours)));
    care.audit(doctor, "PATIENT_ADMITTED", "admission", admission);
    notifyUnitNurses(in.unitId(), "New admission · " + bed, enc.get("patient_name") + " was admitted to " + where + ". Rounds every " + hours + " h.");
    return Map.of("admissionId", admission, "bed", bed);
  }

  @Operation(summary = "Move the patient to another bed", description = "Any free bed of an inpatient unit. The old bed goes to CLEANING; the move is kept in the bed history.")
  @PostMapping("/doctor/me/admissions/{id}/transfer") @Transactional
  Map<String,Object> transfer(@PathVariable long id, @Valid @RequestBody TransferInput in, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> a = activeAdmission(id, doctor);
    Map<String,Object> unit = care.one("select u.id,u.name,u.kind,u.observation_hours from bed b join room r on r.id=b.room_id join care_unit u on u.id=r.unit_id "
      + "where b.id=? and u.organization_id=? and u.active", in.bedId(), a.get("organization_id"));
    if ("OUTPATIENT".equals(unit.get("kind"))) throw new BadRequest("Choose a bed in an emergency, ward or ICU unit");
    if (Long.valueOf(in.bedId()).equals(a.get("bed_id") == null ? null : ((Number) a.get("bed_id")).longValue())) throw new BadRequest("The patient is already in this bed");
    long unitId = ((Number) unit.get("id")).longValue();
    String bed = takeBed(in.bedId(), unitId);
    releaseBed(id, a.get("bed_id"));
    boolean unitChanged = unitId != ((Number) a.get("unit_id")).longValue();
    care.db().update("update admission set bed_id=?,unit_id=?,observation_hours=?,version=version+1 where id=?", in.bedId(), unitId,
      unitChanged ? unit.get("observation_hours") : a.get("observation_hours"), id);
    care.db().update("insert into bed_assignment(admission_id,bed_id,from_at,moved_by,reason) values(?,?,UTC_TIMESTAMP(6),?,?)", id, in.bedId(), doctor,
      in.reason() == null || in.reason().isBlank() ? "Transfer" : in.reason().trim());
    long patient = care.number(a, "patient_id");
    access.grantUnitNurses(unitId, patient);
    access.revokeStale(doctor);
    String where = unit.get("name") + " · " + bed;
    care.event(care.number(a, "encounter_id"), doctor, "PATIENT_TRANSFERRED", "Moved to " + where, Json.write(Map.of("admissionId", id, "bedId", in.bedId())));
    care.audit(doctor, "PATIENT_TRANSFERRED", "admission", id);
    if (unitChanged) notifyUnitNurses(unitId, "Transfer in · " + bed, a.get("patient_name") + " was moved to " + where + ".");
    return Map.of("admissionId", id, "bed", bed);
  }

  @Operation(summary = "Discharge the patient", description = "Ends the stay; the bed goes to CLEANING. The encounter stays open so the doctor can finish notes, letters and release.")
  @PostMapping("/doctor/me/admissions/{id}/discharge") @Transactional
  Map<String,Object> discharge(@PathVariable long id, @Valid @RequestBody DischargeInput in, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> a = activeAdmission(id, doctor);
    releaseBed(id, a.get("bed_id"));
    care.db().update("update admission set status='DISCHARGED',discharged_at=UTC_TIMESTAMP(6),discharged_by=?,discharge_note=?,version=version+1 where id=? and status='ADMITTED'",
      doctor, in.note() == null || in.note().isBlank() ? null : in.note().trim(), id);
    care.event(care.number(a, "encounter_id"), doctor, "PATIENT_DISCHARGED", "Discharged from " + a.get("unit_name"), Json.write(Map.of("admissionId", id)));
    care.audit(doctor, "PATIENT_DISCHARGED", "admission", id);
    access.revokeStale(doctor);
    return Map.of("admissionId", id, "status", "DISCHARGED");
  }

  @Operation(summary = "Change the round interval", description = "Hours between nurse measurements for this stay (1-24).")
  @PatchMapping("/doctor/me/admissions/{id}/rounds") @Transactional
  Map<String,Object> rounds(@PathVariable long id, @Valid @RequestBody RoundsInput in, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> a = activeAdmission(id, doctor);
    care.db().update("update admission set observation_hours=?,version=version+1 where id=?", in.observationHours(), id);
    care.event(care.number(a, "encounter_id"), doctor, "PLAN_UPDATED", "Rounds every " + in.observationHours() + " h", null);
    care.audit(doctor, "ROUND_INTERVAL_CHANGED", "admission", id);
    return Map.of("admissionId", id, "observationHours", in.observationHours());
  }

  // ------------------------------------------------------------------ nurse
  @Operation(summary = "My units", description = "Units the nurse covers, with beds. The nurse's patients show day of stay, last measurement, when the next round is due "
    + "(ON_TIME, DUE within 30 min, OVERDUE) and the deterioration band (never the probability).")
  @GetMapping("/nurse/me/ward")
  Map<String,Object> nurseWard(Authentication auth) {
    long nurse = care.actor(auth);
    Set<Long> mine = new HashSet<>(care.db().queryForList("select patient_id from nurse_patient_assignment where nurse_id=?", Long.class, nurse));
    return Map.of("units", clinic.board(clinic.organization(nurse), clinic.nurseUnits(nurse), Viewer.NURSE, mine::contains));
  }

  @Operation(summary = "Bed cleaned", description = "Moves a bed of a covered unit from CLEANING to AVAILABLE.")
  @PostMapping("/nurse/me/beds/{id}/ready") @Transactional
  Map<String,Object> bedReady(@PathVariable long id, Authentication auth) {
    long nurse = care.actor(auth);
    care.one("select b.id from bed b join room r on r.id=b.room_id join nurse_unit_assignment n on n.unit_id=r.unit_id where b.id=? and n.nurse_id=?", id, nurse);
    if (care.db().update("update bed set status='AVAILABLE' where id=? and status='CLEANING'", id) == 0) throw new Conflict("This bed is not waiting for cleaning");
    care.audit(nurse, "BED_READY", "bed", id);
    return Map.of("id", id, "status", "AVAILABLE");
  }

  @Operation(summary = "Shift handoff", description = "For each patient admitted in the nurse's units: bed, day of stay, band now and at the start of the window, "
    + "measurements, flags and timeline events in the last {hours} (1-24, default 12), latest vitals and next round.")
  @GetMapping("/nurse/me/handoff")
  Map<String,Object> handoff(@RequestParam(defaultValue = "12") int hours, Authentication auth) {
    long nurse = care.actor(auth);
    if (hours < 1 || hours > 24) throw new BadRequest("hours must be between 1 and 24");
    Set<Long> mine = new HashSet<>(care.db().queryForList("select patient_id from nurse_patient_assignment where nurse_id=?", Long.class, nurse));
    List<Map<String,Object>> patients = new ArrayList<>();
    for (Map<String,Object> unit : clinic.board(clinic.organization(nurse), clinic.nurseUnits(nurse), Viewer.NURSE, mine::contains))
      for (Object roomObj : (List<?>) unit.get("rooms"))
        for (Object bedObj : (List<?>) ((Map<?, ?>) roomObj).get("beds")) {
          @SuppressWarnings("unchecked") Map<String,Object> stay = (Map<String,Object>) ((Map<?, ?>) bedObj).get("stay");
          if (stay == null || !Boolean.TRUE.equals(stay.get("visible"))) continue;
          long enc = ((Number) stay.get("encounterId")).longValue();
          Map<String,Object> p = new LinkedHashMap<>(stay);
          p.put("unit", unit.get("name"));
          p.put("bed", ((Map<?, ?>) roomObj).get("code") + " " + ((Map<?, ?>) bedObj).get("label"));
          p.put("measurements", care.db().queryForObject("select count(*) from vital_observation where encounter_id=? and observed_at>=UTC_TIMESTAMP()-interval ? hour", Long.class, enc, hours)
            + care.db().queryForObject("select count(*) from lab_result where encounter_id=? and status='ACTIVE' and measured_at>=UTC_TIMESTAMP()-interval ? hour", Long.class, enc, hours));
          p.put("flags", care.db().queryForList("select severity,message,date_format(created_at,'%Y-%m-%dT%TZ') at from observation_flag where encounter_id=? and created_at>=UTC_TIMESTAMP()-interval ? hour order by created_at desc limit 5", enc, hours));
          p.put("events", care.db().queryForList("select event_type type,label,date_format(happened_at,'%Y-%m-%dT%TZ') at from encounter_event where encounter_id=? and happened_at>=UTC_TIMESTAMP()-interval ? hour and event_type<>'MEASUREMENTS_RECORDED' order by happened_at desc limit 6", enc, hours));
          List<String> before = care.db().queryForList("select json_unquote(json_extract(r.result_json,'$.risk_band')) from ai_job j join ai_result r on r.job_id=j.id "
            + "where j.encounter_id=? and j.feature_key='deterioration_6h' and j.status='COMPLETED' and j.completed_at<=UTC_TIMESTAMP()-interval ? hour order by j.id desc limit 1", String.class, enc, hours);
          p.put("bandBefore", before.isEmpty() ? null : before.get(0));
          p.put("latestVitals", care.db().queryForList("select v.type,v.numeric_value value,v.unit from vital_observation v where v.encounter_id=? and v.type in ('HEART_RATE','SPO2','RESP_RATE','TEMPERATURE','BP_SYSTOLIC') "
            + "and v.observed_at=(select max(x.observed_at) from vital_observation x where x.encounter_id=v.encounter_id and x.type=v.type) order by field(v.type,'HEART_RATE','SPO2','RESP_RATE','TEMPERATURE','BP_SYSTOLIC')", enc));
          patients.add(p);
        }
    care.audit(nurse, "NURSE_HANDOFF_READ", "nurse", nurse);
    return Map.of("hours", hours, "patients", patients);
  }

  @Operation(summary = "Today's arrivals", description = "Confirmed appointments of today (UTC) for a nurse covering an outpatient unit, with check-in state, "
    + "and the consultation rooms of those units (busy when a checked-in visit is still open).")
  @GetMapping("/nurse/me/arrivals")
  Map<String,Object> arrivals(Authentication auth) {
    long nurse = care.actor(auth);
    List<Long> units = care.db().queryForList("select u.id from nurse_unit_assignment n join care_unit u on u.id=n.unit_id where n.nurse_id=? and u.kind='OUTPATIENT' and u.active", Long.class, nurse);
    if (units.isEmpty()) return Map.of("covers", false, "appointments", List.of(), "rooms", List.of());
    String in = String.join(",", units.stream().map(String::valueOf).toList());
    List<Map<String,Object>> appointments = care.db().queryForList(
      "select a.id,date_format(s.starts_at_utc,'%Y-%m-%dT%TZ') starts_at,a.reason,pu.display_name patient_name,pp.birth_date,du.display_name doctor_name,"
      + "e.id encounter_id,date_format(e.checked_in_at,'%Y-%m-%dT%TZ') checked_in_at,rm.code room_code "
      + "from appointment a join availability_slot s on s.id=a.slot_id join app_user pu on pu.id=a.patient_id join patient_profile pp on pp.user_id=a.patient_id "
      + "join app_user du on du.id=a.doctor_id left join encounter e on e.appointment_id=a.id left join room rm on rm.id=e.room_id "
      + "where a.organization_id=? and a.status='CONFIRMED' and date(s.starts_at_utc)=UTC_DATE() order by s.starts_at_utc", clinic.organization(nurse));
    for (Map<String,Object> a : appointments) a.put("age", ClinicService.age(a.remove("birth_date")));
    List<Map<String,Object>> rooms = care.db().queryForList(
      "select r.id,r.code,u.name unit_name,exists(select 1 from encounter e where e.room_id=r.id and e.status in ('OPEN','REVIEWING') and e.checked_in_at>=UTC_TIMESTAMP()-interval 12 hour) busy "
      + "from room r join care_unit u on u.id=r.unit_id where r.unit_id in (" + in + ") and r.kind in ('CONSULTATION','TRIAGE') and r.active order by r.code");
    return Map.of("covers", true, "appointments", appointments, "rooms", rooms);
  }

  @Operation(summary = "Check a patient in", description = "Opens an OUTPATIENT encounter for a confirmed appointment of today, in a consultation room of a covered unit. "
    + "The doctor is notified; the nurse can then record vitals. One check-in per appointment (409 otherwise). "
    + "The nurse sees the patient only while the visit is open, for at most " + NurseAccessService.GRACE_HOURS + " h.")
  @PostMapping("/nurse/me/appointments/{id}/check-in") @Transactional
  Map<String,Object> checkIn(@PathVariable long id, @Valid @RequestBody CheckInInput in, Authentication auth) {
    long nurse = care.actor(auth);
    Map<String,Object> appt = care.one("select a.id,a.organization_id,a.patient_id,a.doctor_id,a.reason,pu.display_name patient_name from appointment a "
      + "join availability_slot s on s.id=a.slot_id join app_user pu on pu.id=a.patient_id "
      + "where a.id=? and a.organization_id=? and a.status='CONFIRMED' and date(s.starts_at_utc)=UTC_DATE()", id, clinic.organization(nurse));
    Map<String,Object> room = care.one("select r.id,r.code from room r join care_unit u on u.id=r.unit_id join nurse_unit_assignment n on n.unit_id=u.id "
      + "where r.id=? and n.nurse_id=? and u.kind='OUTPATIENT' and r.kind in ('CONSULTATION','TRIAGE') and r.active", in.roomId(), nurse);
    if (care.db().queryForObject("select count(*) from encounter where appointment_id=?", Long.class, id) > 0) throw new Conflict("This patient is already checked in");
    String reason = String.valueOf(appt.get("reason")).trim();
    long enc = care.insert("insert into encounter(organization_id,patient_id,doctor_id,appointment_id,visit_type,status,chief_complaint,occurred_at,room_id,checked_in_at) "
      + "values(?,?,?,?,'OUTPATIENT','OPEN',?,UTC_TIMESTAMP(6),?,UTC_TIMESTAMP(6))", appt.get("organization_id"), appt.get("patient_id"), appt.get("doctor_id"), id,
      reason.length() >= 4 ? reason : "Outpatient visit", in.roomId());
    long patient = care.number(appt, "patient_id");
    care.db().update("insert ignore into doctor_patient_assignment(doctor_id,patient_id) values(?,?)", appt.get("doctor_id"), patient);
    access.grantCheckIn(nurse, patient, nurse);
    care.event(enc, nurse, "ENCOUNTER_CREATED", "OUTPATIENT encounter opened at check-in", null);
    care.event(enc, nurse, "PATIENT_CHECKED_IN", "Checked in · room " + room.get("code"), Json.write(Map.of("appointmentId", id, "roomId", in.roomId())));
    care.audit(nurse, "PATIENT_CHECKED_IN", "encounter", enc);
    care.notify(care.number(appt, "doctor_id"), "PATIENT_CHECKED_IN", "Patient arrived · room " + room.get("code"), appt.get("patient_name") + " is checked in and waiting.");
    return Map.of("encounterId", enc, "room", room.get("code"));
  }

  // ------------------------------------------------------------------ patient
  @Operation(summary = "My stay", description = "The patient's current admission (unit, room, bed, doctor, since when), today's checked-in visit, and past stays. No risk estimates.")
  @GetMapping("/patient/me/stay")
  Map<String,Object> myStay(Authentication auth) {
    long patient = care.actor(auth);
    List<Map<String,Object>> rows = care.db().queryForList(ADMISSION_VIEW + "where a.patient_id=? order by a.admitted_at desc limit 10", patient);
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("current", rows.stream().filter(r -> "ADMITTED".equals(r.get("status"))).findFirst().map(this::patientStay).orElse(null));
    out.put("past", rows.stream().filter(r -> "DISCHARGED".equals(r.get("status"))).map(this::patientStay).toList());
    List<Map<String,Object>> visit = care.db().queryForList("select r.code room_code,u.name unit_name,du.display_name doctor_name,date_format(e.checked_in_at,'%Y-%m-%dT%TZ') checked_in_at "
      + "from encounter e join room r on r.id=e.room_id join care_unit u on u.id=r.unit_id join app_user du on du.id=e.doctor_id "
      + "where e.patient_id=? and e.status in ('OPEN','REVIEWING') and e.checked_in_at>=UTC_TIMESTAMP()-interval 12 hour order by e.checked_in_at desc limit 1", patient);
    out.put("visit", visit.isEmpty() ? null : visit.get(0));
    return out;
  }

  // ------------------------------------------------------------------ helpers
  /** Marks a free bed of the unit OCCUPIED; 409 if someone took it a moment ago. Returns "ROOM BED". */
  private String takeBed(long bedId, long unitId) {
    Map<String,Object> b = care.one("select b.id,b.label,r.code room_code from bed b join room r on r.id=b.room_id where b.id=? and r.unit_id=? and r.active", bedId, unitId);
    if (care.db().update("update bed set status='OCCUPIED' where id=? and status='AVAILABLE'", bedId) == 0)
      throw new Conflict("This bed is no longer free. Choose another one.");
    return b.get("room_code") + " " + b.get("label");
  }

  private void releaseBed(long admission, Object bedId) {
    care.db().update("update bed_assignment set to_at=UTC_TIMESTAMP(6) where admission_id=? and to_at is null", admission);
    if (bedId != null) care.db().update("update bed set status='CLEANING' where id=?", bedId);
  }

  private Map<String,Object> activeAdmission(long id, long doctor) {
    Map<String,Object> a = care.one("select a.*,u.name unit_name,pu.display_name patient_name from admission a join encounter e on e.id=a.encounter_id "
      + "join care_unit u on u.id=a.unit_id join app_user pu on pu.id=a.patient_id where a.id=? and e.doctor_id=? for update", id, doctor);
    if (!"ADMITTED".equals(a.get("status"))) throw new Conflict("This stay has already ended");
    return a;
  }

  private void notifyUnitNurses(long unitId, String title, String body) {
    for (Long nurse : care.db().queryForList("select n.nurse_id from nurse_unit_assignment n join app_user u on u.id=n.nurse_id where n.unit_id=? and u.active", Long.class, unitId))
      care.notify(nurse, "PATIENT_ADMITTED", title, body);
  }

  /** The patient's own view of a stay: where, who and since when. The admission reason is clinician
   *  text that has not been released, so it stays out (like notes before release). */
  private Map<String,Object> patientStay(Map<String,Object> r) {
    Map<String,Object> v = admissionView(r, false);
    v.remove("reason");
    return v;
  }

  private Map<String,Object> admissionView(Map<String,Object> r, boolean withBeds) {
    Map<String,Object> v = new LinkedHashMap<>();
    v.put("id", r.get("id"));
    v.put("status", r.get("status"));
    v.put("unitId", r.get("unit_id"));
    v.put("unit", r.get("unit_name"));
    v.put("unitKind", r.get("unit_kind"));
    v.put("room", r.get("room_code"));
    v.put("bed", r.get("bed_label"));
    v.put("bedId", r.get("bed_id"));
    v.put("reason", r.get("reason"));
    v.put("attendingDoctor", r.get("attending_doctor"));
    v.put("admittedAt", r.get("admitted_at"));
    v.put("dischargedAt", r.get("discharged_at"));
    v.put("dayOfStay", ((Number) r.get("hours_admitted")).longValue() / 24 + 1);
    v.put("observationHours", r.get("observation_hours"));
    if (withBeds) {
      v.put("dischargeNote", r.get("discharge_note"));
      v.put("encounterId", r.get("encounter_id"));
      v.put("bedHistory", care.db().queryForList("select concat(rm.code,' ',b.label) bed,u.name unit,date_format(x.from_at,'%Y-%m-%dT%TZ') from_at,date_format(x.to_at,'%Y-%m-%dT%TZ') to_at,x.reason "
        + "from bed_assignment x join bed b on b.id=x.bed_id join room rm on rm.id=b.room_id join care_unit u on u.id=rm.unit_id where x.admission_id=? order by x.from_at", r.get("id")));
    }
    return v;
  }
}

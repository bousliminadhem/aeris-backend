package ai.aeris.api.controller;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.AvailabilityService;
import ai.aeris.api.dto.AvailabilityDtos.RuleEdit;
import ai.aeris.api.dto.AvailabilityDtos.RuleInput;
import ai.aeris.api.dto.AvailabilityDtos.UnavailabilityInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Doctor-managed availability: weekly rules, unavailability periods, and the
 * resulting slot board. Patients only ever see OPEN future slots; slots with an
 * appointment (RESERVED) and blocked slots never appear in the patient directory.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "04 · Doctor — availability")
public class AvailabilityController {
  private final CareRepository care;
  private final AvailabilityService availability;
  AvailabilityController(CareRepository care, AvailabilityService availability) { this.care = care; this.availability = availability; }
  @Operation(summary = "Calendar day view", description = "Returns the créneaux for one date with booked patient/status, so the doctor can toggle availability.")
  @GetMapping("/doctor/me/availability/day")
  Map<String,Object> day(@RequestParam(required=false) String date,Authentication auth) {
    long doctor = care.actor(auth);
    availability.ensureGenerated(doctor);
    java.time.LocalDate target;
    if (date == null || date.isBlank()) { target = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1); }
    else { try { target = java.time.LocalDate.parse(date.trim()); } catch (Exception e) { throw new BadRequest("Invalid date (use YYYY-MM-DD)"); } }
    if (target.isBefore(java.time.LocalDate.now(java.time.ZoneOffset.UTC))) throw new BadRequest("Pick today or a future date");
    if (target.isAfter(java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(180))) throw new BadRequest("Day view covers 180 days ahead");
    java.sql.Timestamp start = java.sql.Timestamp.valueOf(target.atStartOfDay());
    java.sql.Timestamp end = java.sql.Timestamp.valueOf(target.plusDays(1).atStartOfDay());
    care.audit(doctor, "AVAILABILITY_DAY_READ", "app_user", doctor);
    Map<String,Object> out = new java.util.LinkedHashMap<>();
    out.put("date", target.toString());
    out.put("slots", care.db().queryForList(
      "select s.id,date_format(s.starts_at_utc,'%Y-%m-%dT%TZ') as starts_at_utc,date_format(s.ends_at_utc,'%Y-%m-%dT%TZ') as ends_at_utc,s.state,a.status as booked_status,u.display_name as booked_patient "
      + "from availability_slot s left join appointment a on a.slot_id=s.id and a.status in ('REQUESTED','CONFIRMED','RESCHEDULE_PROPOSED') left join app_user u on u.id=a.patient_id "
      + "where s.doctor_id=? and s.starts_at_utc>=? and s.starts_at_utc<? order by s.starts_at_utc", doctor, start, end));
    return out;
  }

  @Operation(summary = "Availability board", description = "Weekly rules, unavailability periods and the generated horizon of slots.")
  @GetMapping("/doctor/me/availability")
  Map<String,Object> board(Authentication auth) {
    long doctor = care.actor(auth);
    availability.ensureGenerated(doctor);
    care.audit(doctor, "AVAILABILITY_READ", "app_user", doctor);
    Map<String,Object> out = new java.util.LinkedHashMap<>();
    out.put("horizonDays", AvailabilityService.HORIZON_DAYS);
    out.put("rules", care.db().queryForList("select id,weekday,start_minute,end_minute,slot_minutes,zone_id,date_format(effective_from,'%Y-%m-%d') as effective_from,date_format(effective_to,'%Y-%m-%d') as effective_to,state,version from availability_rule where doctor_id=? order by weekday,start_minute", doctor));
    out.put("unavailability", care.db().queryForList("select id,date_format(starts_at_utc,'%Y-%m-%dT%TZ') as starts_at_utc,date_format(ends_at_utc,'%Y-%m-%dT%TZ') as ends_at_utc,reason,date_format(created_at,'%Y-%m-%dT%TZ') as created_at from unavailability where doctor_id=? and ends_at_utc>UTC_TIMESTAMP(6) order by starts_at_utc", doctor));
    out.put("slots", care.db().queryForList(
      "select s.id,date_format(s.starts_at_utc,'%Y-%m-%dT%TZ') as starts_at_utc,date_format(s.ends_at_utc,'%Y-%m-%dT%TZ') as ends_at_utc,s.state,a.status as booked_status "
      + "from availability_slot s left join appointment a on a.slot_id=s.id and a.status in ('REQUESTED','CONFIRMED','RESCHEDULE_PROPOSED') "
      + "where s.doctor_id=? and s.starts_at_utc>UTC_TIMESTAMP(6) order by s.starts_at_utc limit 300", doctor));
    return out;
  }

  @Operation(summary = "Create a weekly rule", description = "Idempotent hourly generation materializes slots for the next 28 days.")
  @PostMapping("/doctor/me/availability/rules") @Transactional
  Map<String,Object> addRule(@Valid @RequestBody RuleInput input, Authentication auth) {
    long doctor = care.actor(auth);
    try { java.time.ZoneId.of(input.zoneId()); } catch (Exception e) { throw new BadRequest("Invalid IANA time zone"); }
    LocalDate from = parseDate(input.effectiveFrom());
    LocalDate to = parseDate(input.effectiveTo());
    if (from != null && to != null && to.isBefore(from)) throw new BadRequest("Effective end precedes start");
    long id = care.insert("insert into availability_rule(doctor_id,weekday,start_minute,end_minute,slot_minutes,zone_id,effective_from,effective_to) values(?,?,?,?,?,?,?,?)",
      doctor, input.weekday(), input.startMinute(), input.endMinute(), input.slotMinutes(), input.zoneId(), from == null ? null : java.sql.Date.valueOf(from), to == null ? null : java.sql.Date.valueOf(to));
    care.audit(doctor, "AVAILABILITY_RULE_CREATED", "availability_rule", id);
    int generated = availability.ensureGenerated(doctor);
    return Map.of("id", id, "generated", generated);
  }

  @Operation(summary = "Edit a weekly rule", description = "Versioned update; future generation follows the new rule.")
  @PatchMapping("/doctor/me/availability/rules/{id}") @Transactional
  Map<String,Object> editRule(@PathVariable long id, @RequestBody RuleEdit input, Authentication auth) {
    long doctor = care.actor(auth);
    care.one("select id from availability_rule where id=? and doctor_id=? for update", id, doctor);
    if (input.state() != null && !input.state().isBlank()) {
      String state = input.state().trim().toUpperCase();
      if (!state.equals("ACTIVE") && !state.equals("PAUSED")) throw new BadRequest("Rule state must be ACTIVE or PAUSED");
      care.db().update("update availability_rule set state=?,version=version+1 where id=?", state, id);
    }
    if (input.startMinute() != null && input.endMinute() != null && input.slotMinutes() != null) {
      if (input.endMinute() <= input.startMinute() || input.slotMinutes() < 10 || input.slotMinutes() > 120) throw new BadRequest("Invalid rule window");
      care.db().update("update availability_rule set start_minute=?,end_minute=?,slot_minutes=?,version=version+1 where id=?", input.startMinute(), input.endMinute(), input.slotMinutes(), id);
    }
    care.audit(doctor, "AVAILABILITY_RULE_UPDATED", "availability_rule", id);
    int generated = availability.ensureGenerated(doctor);
    return Map.of("id", id, "generated", generated);
  }

  @Operation(summary = "Delete a weekly rule", description = "Stops future generation; existing slots are preserved.")
  @DeleteMapping("/doctor/me/availability/rules/{id}") @Transactional
  void deleteRule(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    care.one("select id from availability_rule where id=? and doctor_id=? for update", id, doctor);
    care.db().update("delete from availability_rule where id=? and doctor_id=?", id, doctor);
    care.audit(doctor, "AVAILABILITY_RULE_DELETED", "availability_rule", id);
  }

  @Operation(summary = "Block a period", description = "Creates an unavailability window that removes conflicts from the calendar.")
  @PostMapping("/doctor/me/availability/unavailability") @Transactional
  Map<String,Object> addUnavailability(@Valid @RequestBody UnavailabilityInput input, Authentication auth) {
    long doctor = care.actor(auth);
    Instant start = AvailabilityService.parseIso(input.startsAt(), "start time");
    Instant end = AvailabilityService.parseIso(input.endsAt(), "end time");
    if (!end.isAfter(start)) throw new BadRequest("End must be after start");
    if (start.isBefore(Instant.now().minusSeconds(60))) throw new BadRequest("Unavailability must be in the future");
    if (end.isAfter(Instant.now().plus(180, java.time.temporal.ChronoUnit.DAYS))) throw new BadRequest("Unavailability is too far out");
    long id = care.insert("insert into unavailability(doctor_id,starts_at_utc,ends_at_utc,reason) values(?,?,?,?)", doctor, java.sql.Timestamp.from(start), java.sql.Timestamp.from(end), (input.reason()==null||input.reason().isBlank())?null:input.reason().trim());
    int blocked = availability.blockOverlaps(doctor, start, end);
    care.audit(doctor, "UNAVAILABILITY_CREATED", "unavailability", id);
    return Map.of("id", id, "blockedSlots", blocked);
  }

  @Operation(summary = "Remove an unavailability period", description = "Future generation may refill the period.")
  @DeleteMapping("/doctor/me/availability/unavailability/{id}") @Transactional
  Map<String,Object> deleteUnavailability(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> row = care.one("select id,starts_at_utc,ends_at_utc from unavailability where id=? and doctor_id=? for update", id, doctor);
    Instant start = AvailabilityService.toInstant(row.get("starts_at_utc"));
    Instant end = AvailabilityService.toInstant(row.get("ends_at_utc"));
    care.db().update("delete from unavailability where id=? and doctor_id=?", id, doctor);
    int reopened = availability.reopenOverlaps(doctor, start, end);
    care.audit(doctor, "UNAVAILABILITY_DELETED", "unavailability", id);
    return Map.of("id", id, "reopenedSlots", reopened);
  }

  private LocalDate parseDate(String raw) {
    if (raw == null || raw.isBlank()) return null;
    try { return LocalDate.parse(raw.trim()); } catch (Exception e) { throw new BadRequest("Invalid date (use YYYY-MM-DD)"); }
  }
}

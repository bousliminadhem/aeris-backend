package ai.aeris.api.controller;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.dto.SchedulingDtos.BatchState;
import ai.aeris.api.dto.SchedulingDtos.BookRequest;
import ai.aeris.api.dto.SchedulingDtos.Decision;
import ai.aeris.api.dto.SchedulingDtos.SlotRequest;
import ai.aeris.api.dto.SchedulingDtos.SlotState;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "05 · Scheduling")
public class SchedulingController {
  private final CareRepository care;
  SchedulingController(CareRepository care) { this.care=care; }
  private long actor(Authentication auth) { return care.actor(auth); }

  @Operation(summary = "My appointments", description = "Patient appointments with proposed alternatives.")
  @GetMapping("/patient/me/appointments") List<Map<String,Object>> patientAppointments(Authentication auth) {
    return care.db().queryForList("select a.id,a.doctor_id,u.display_name as doctor_name,a.slot_id,s.starts_at_utc,s.ends_at_utc,a.status,a.reason,a.clinician_note,p.starts_at_utc as proposed_at_utc,a.updated_at from appointment a join app_user u on u.id=a.doctor_id join availability_slot s on s.id=a.slot_id left join availability_slot p on p.id=a.proposed_slot_id where a.patient_id=? order by s.starts_at_utc desc",actor(auth));
  }
  @Operation(summary = "Doctor appointments", description = "Appointments for the caller, newest first.")
  @GetMapping("/doctor/me/appointments") List<Map<String,Object>> doctorAppointments(Authentication auth) {
    return care.db().queryForList("select a.id,a.patient_id,u.display_name as patient_name,a.slot_id,s.starts_at_utc,s.ends_at_utc,a.status,a.reason,a.clinician_note,p.starts_at_utc as proposed_at_utc,a.updated_at from appointment a join app_user u on u.id=a.patient_id join availability_slot s on s.id=a.slot_id left join availability_slot p on p.id=a.proposed_slot_id where a.doctor_id=? order by s.starts_at_utc desc",actor(auth));
  }
  @Operation(summary = "Request an appointment", description = "Books an OPEN slot; serialized on the slot row. Pending doctor confirmation.")
  @PostMapping("/patient/me/appointments") @Transactional Map<String,Object> book(@Valid @RequestBody BookRequest body,Authentication auth) {
    long patient=actor(auth);
    Map<String,Object> slot=care.one("select s.id,s.doctor_id,s.starts_at_utc,s.state,u.organization_id from availability_slot s join app_user u on u.id=s.doctor_id where s.id=? for update",body.slotId());
    if(!"OPEN".equals(slot.get("state"))) throw new Conflict("Slot is unavailable");
    Instant starts=((LocalDateTime)slot.get("starts_at_utc")).toInstant(ZoneOffset.UTC);
    if(starts.isBefore(Instant.now().plus(1,ChronoUnit.HOURS))) throw new BadRequest("Choose a time at least one hour ahead");
    long doctor=care.number(slot,"doctor_id"); long org=care.number(slot,"organization_id");
    care.one("select p.user_id from patient_profile p join app_user u on u.id=p.user_id where p.user_id=? and u.organization_id=? and u.active=true",patient,org);
    long id=care.insert("insert into appointment(organization_id,patient_id,doctor_id,slot_id,status,reason) values(?,?,?,?,'REQUESTED',?)",org,patient,doctor,body.slotId(),body.reason().trim());
    care.db().update("update availability_slot set state='RESERVED',version=version+1 where id=?",body.slotId());
    care.audit(patient,"APPOINTMENT_REQUESTED","appointment",id);
    return Map.of("id",id,"status","REQUESTED");
  }
  @Operation(summary = "Create a slot", description = "Manual slot creation with overlap protection.")
  @PostMapping("/doctor/me/slots") @Transactional Map<String,Object> addSlot(@Valid @RequestBody SlotRequest body,Authentication auth) {
    long doctor=actor(auth);
    if(body.startsAt().isBefore(Instant.now().plus(1,ChronoUnit.HOURS)) || body.startsAt().isAfter(Instant.now().plus(180,ChronoUnit.DAYS))) throw new BadRequest("Slot must be between one hour and 180 days from now");
    try { java.time.ZoneId.of(body.zoneId()); } catch(Exception e) { throw new BadRequest("Invalid IANA time zone"); }
    care.one("select user_id from doctor_profile where user_id=? for update",doctor);
    Timestamp from=Timestamp.from(body.startsAt()); Timestamp to=Timestamp.from(body.startsAt().plus(30,ChronoUnit.MINUTES));
    Integer overlaps=care.db().queryForObject("select count(*) from availability_slot where doctor_id=? and state<>'BLOCKED' and starts_at_utc<? and ends_at_utc>?",Integer.class,doctor,to,from);
    if(overlaps!=null && overlaps>0) throw new Conflict("Slot overlaps existing availability");
    long id=care.insert("insert into availability_slot(doctor_id,starts_at_utc,ends_at_utc,zone_id) values(?,?,?,?)",doctor,from,to,body.zoneId());
    care.audit(doctor,"SLOT_CREATED","availability_slot",id);
    return Map.of("id",id,"status","OPEN");
  }
  @Operation(summary = "My future slots", description = "OPEN/BLOCKED/RESERVED slots after now.")
  @GetMapping("/doctor/me/slots") List<Map<String,Object>> mySlots(Authentication auth) {
    return care.db().queryForList("select id,starts_at_utc,ends_at_utc,zone_id,state,version from availability_slot where doctor_id=? and starts_at_utc>UTC_TIMESTAMP(6) order by starts_at_utc",actor(auth));
  }
  /** Doctor toggles a créneau OPEN↔BLOCKED from the day calendar. Booked slots can never be toggled. */
  @Operation(summary = "Toggle a créneau", description = "OPEN to BLOCKED and back. Booked slots refuse the change.")
  @PatchMapping("/doctor/me/slots/{id}/state") @Transactional
  Map<String,Object> setSlotState(@PathVariable long id,@Valid @RequestBody SlotState body,Authentication auth) {
    long doctor=actor(auth);
    Map<String,Object> slot=care.one("select id,state from availability_slot where id=? and doctor_id=? for update",id,doctor);
    String state=body.state().trim().toUpperCase();
    if(!state.equals("OPEN")&&!state.equals("BLOCKED")) throw new BadRequest("State must be OPEN or BLOCKED");
    String current=(String)slot.get("state");
    if(!current.equals("OPEN")&&!current.equals("BLOCKED")) throw new Conflict("Booked slots cannot be toggled — resolve the appointment first");
    if(current.equals(state)) throw new Conflict("Slot is already "+state.toLowerCase());
    care.db().update("update availability_slot set state=?,version=version+1 where id=?",state,id);
    care.audit(doctor,state.equals("BLOCKED")?"SLOT_MARKED_UNAVAILABLE":"SLOT_REOPENED","availability_slot",id);
    return Map.of("id",id,"state",state);
  }
  @Operation(summary = "Remove an open slot", description = "Only OPEN slots can be removed; reserved slots require resolving the appointment.")
  @DeleteMapping("/doctor/me/slots/{id}") @Transactional void blockSlot(@PathVariable long id,Authentication auth) {
    long doctor=actor(auth);Map<String,Object> slot=care.one("select id,state from availability_slot where id=? and doctor_id=? for update",id,doctor);
    if(!"OPEN".equals(slot.get("state"))) throw new Conflict("Resolve the appointment before removing this slot");
    care.db().update("update availability_slot set state='BLOCKED',version=version+1 where id=?",id);care.audit(doctor,"SLOT_BLOCKED","availability_slot",id);
  }
  /** Batch drag-select state change: owner-scoped, booked slots skipped, single audited event. */
  @Operation(summary = "Batch toggle créneaux", description = "Drag-select support. Ownership checked per slot, booked slots skipped, one audited event.")
  @PostMapping("/doctor/me/slots/batch-state") @Transactional
  Map<String,Object> batchState(@Valid @RequestBody BatchState body,Authentication auth) {
    long doctor=actor(auth);
    String state=body.state().trim().toUpperCase();
    if(!state.equals("OPEN")&&!state.equals("BLOCKED")) throw new BadRequest("State must be OPEN or BLOCKED");
    java.util.List<Long> wanted=body.ids().stream().distinct().collect(java.util.stream.Collectors.toList());
    if(wanted.size()>200) throw new BadRequest("Select at most 200 créneaux per batch");
    Map<Long,String> owned=new java.util.HashMap<>();
    for(int from=0;from<wanted.size();from+=100) {
      java.util.List<Long> chunk=wanted.subList(from,Math.min(from+100,wanted.size()));
      String in=chunk.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
      care.db().query("select id,state from availability_slot where id in ("+in+") and doctor_id=? for update",
        rs -> { try { owned.put(rs.getLong(1),rs.getString(2)); } catch (java.sql.SQLException e) { throw new IllegalStateException(e); } },doctor);
    }
    java.util.List<Long> updated=new java.util.ArrayList<>();
    java.util.List<java.util.Map<String,String>> skipped=new java.util.ArrayList<>();
    for(Long id:wanted) {
      String current=owned.get(id);
      if(current==null) skipped.add(java.util.Map.of("id",String.valueOf(id),"reason","unknown"));
      else if(!current.equals("OPEN")&&!current.equals("BLOCKED")) skipped.add(java.util.Map.of("id",String.valueOf(id),"reason","booked"));
      else if(current.equals(state)) skipped.add(java.util.Map.of("id",String.valueOf(id),"reason","already "+state.toLowerCase()));
      else { care.db().update("update availability_slot set state=?,version=version+1 where id=?",state,id); updated.add(id); }
    }
    if(!updated.isEmpty()) care.audit(doctor,"SLOT_BATCH_"+(state.equals("BLOCKED")?"BLOCKED":"OPENED"),"availability_slot",updated.get(0));
    return java.util.Map.of("updated",updated,"skipped",skipped);
  }
  @Operation(summary = "Decide an appointment", description = "Confirm, decline or propose another slot.")
  @PatchMapping("/doctor/me/appointments/{id}") @Transactional Map<String,Object> doctorDecision(@PathVariable long id,@Valid @RequestBody Decision body,Authentication auth) {
    return transition(id,body,actor(auth),true);
  }
  @Operation(summary = "Patient appointment decision", description = "Accept a proposed slot or cancel.")
  @PatchMapping("/patient/me/appointments/{id}") @Transactional Map<String,Object> patientDecision(@PathVariable long id,@Valid @RequestBody Decision body,Authentication auth) {
    return transition(id,body,actor(auth),false);
  }
  private Map<String,Object> transition(long id,Decision body,long actor,boolean doctor) {
    Map<String,Object> a=care.one("select id,doctor_id,patient_id,slot_id,proposed_slot_id,proposed_by,status from appointment where id=? and "+(doctor?"doctor_id":"patient_id")+"=? for update",id,actor);
    String status=(String)a.get("status"),action=body.action().toUpperCase();
    long slot=care.number(a,"slot_id");Long proposed=a.get("proposed_slot_id")==null?null:care.number(a,"proposed_slot_id");
    long doctorId=care.number(a,"doctor_id"); String next;
    switch(action) {
      case "CONFIRM" -> { if(!doctor||!status.equals("REQUESTED")) throw new Conflict("Invalid transition"); next="CONFIRMED";
        care.db().update("insert ignore into doctor_patient_assignment(doctor_id,patient_id) values(?,?)",doctorId,care.number(a,"patient_id"));
      }
      case "DECLINE" -> { if(!doctor||!status.equals("REQUESTED")) throw new Conflict("Invalid transition"); next="DECLINED"; release(slot); }
      case "CANCEL" -> { if(!status.equals("REQUESTED")&&!status.equals("CONFIRMED")&&!status.equals("RESCHEDULE_PROPOSED")) throw new Conflict("Invalid transition"); next="CANCELED";release(slot);if(proposed!=null)release(proposed); }
      case "COMPLETE" -> { if(!doctor||!status.equals("CONFIRMED")) throw new Conflict("Invalid transition"); next="COMPLETED"; }
      case "PROPOSE" -> { if(!status.equals("CONFIRMED")&&!status.equals("REQUESTED")) throw new Conflict("Invalid transition");if(body.proposedSlotId()==null)throw new BadRequest("Proposed slot required"); reserveProposal(body.proposedSlotId(),doctorId);next="RESCHEDULE_PROPOSED"; }
      case "ACCEPT_PROPOSAL" -> { if(proposed==null||!status.equals("RESCHEDULE_PROPOSED")||care.number(a,"proposed_by")==actor) throw new Conflict("No proposal to accept");next="CONFIRMED";release(slot);slot=proposed;proposed=null; }
      case "REJECT_PROPOSAL" -> { if(proposed==null||!status.equals("RESCHEDULE_PROPOSED")||care.number(a,"proposed_by")==actor) throw new Conflict("No proposal to reject");release(proposed);proposed=null;next="CONFIRMED"; }
      default -> throw new BadRequest("Unknown action");
    }
    if(action.equals("PROPOSE")) proposed=body.proposedSlotId();
    care.db().update("update appointment set status=?,slot_id=?,proposed_slot_id=?,proposed_by=?,clinician_note=?,version=version+1 where id=?",next,slot,proposed,action.equals("PROPOSE")?actor:null,body.note(),id);
    care.audit(actor,"APPOINTMENT_"+action,"appointment",id);
    long counterpart = doctor?care.number(a,"patient_id"):doctorId;
    care.notify(counterpart,"APPOINTMENT_UPDATED","Appointment update","Your appointment request is now "+next.toLowerCase().replaceAll("_"," ")+".");
    return Map.of("id",id,"status",next);
  }
  private void reserveProposal(long id,long doctor) {
    Map<String,Object> slot=care.one("select state,starts_at_utc from availability_slot where id=? and doctor_id=? for update",id,doctor);
    if(!"OPEN".equals(slot.get("state")))throw new Conflict("Proposed slot unavailable");
    if(((LocalDateTime)slot.get("starts_at_utc")).toInstant(ZoneOffset.UTC).isBefore(Instant.now().plus(Duration.ofHours(1))))throw new BadRequest("Proposed time is too soon");
    care.db().update("update availability_slot set state='RESERVED',version=version+1 where id=?",id);
  }
  private void release(long id) { care.db().update("update availability_slot set state='OPEN',version=version+1 where id=?",id); }
}

package ai.aeris.api.controller;

import ai.aeris.api.common.Json;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.domain.VitalRules;
import ai.aeris.api.domain.VitalsFlags;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.ChartAssembler;
import ai.aeris.api.service.NoteEntityService;
import ai.aeris.api.dto.EncounterDtos.CreateInput;
import ai.aeris.api.dto.EncounterDtos.NoteInput;
import ai.aeris.api.dto.EncounterDtos.ReassignInput;
import ai.aeris.api.dto.EncounterDtos.UpdateInput;
import ai.aeris.api.dto.EncounterDtos.VitalInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Assigned clinician encounters: scoped list/intake, lifecycle, notes, vitals.
 * Scope rule: a doctor may only read or write encounters where encounter.doctor_id = actor.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "02 · Doctor — encounters")
public class EncounterController {
  static final Set<String> VISIT_TYPES = Set.of("EMERGENCY","FOLLOW_UP","CONSULTATION","OUTPATIENT","INPATIENT");
  private static final Map<String,Set<String>> NEXT_STATUS = Map.of(
    "OPEN", Set.of("REVIEWING"),
    "REVIEWING", Set.of("OPEN","DECIDED"),
    "DECIDED", Set.of("REVIEWING","CLOSED"),
    "CLOSED", Set.of("REVIEWING"));

  static final int PAGE_SIZE = 20;
  private final CareRepository care;
  private final ChartAssembler chart;
  private final VitalsFlags flags;
  private final NoteEntityService noteEntities;
  EncounterController(CareRepository care,ChartAssembler chart,VitalsFlags flags,NoteEntityService noteEntities) { this.care = care; this.chart = chart; this.flags = flags; this.noteEntities = noteEntities; }
  @Operation(summary = "Triage queue", description = "Encounters assigned to the caller, newest first.")
  @GetMapping("/doctor/me/encounters")
  List<Map<String,Object>> list(@RequestParam(required=false) String status,@RequestParam(required=false) String q,@RequestParam(required=false) String cursor,Authentication auth) {
    long doctor = care.actor(auth);
    StringBuilder where = new StringBuilder("e.doctor_id=?");
    List<Object> args = new ArrayList<>(List.of((Object) doctor));
    if (status != null && !status.isBlank()) {
      if (!status.matches("[A-Z_]{3,16}")) throw new BadRequest("Invalid status filter");
      where.append(" and e.status=?");
      args.add(status);
    }
    if (q != null && !q.isBlank()) {
      if (q.length() > 80) throw new BadRequest("Search query too long");
      where.append(" and (u.display_name like ? or e.chief_complaint like ?)");
      args.add(q.trim() + "%");
      args.add("%" + q.trim() + "%");
    }
    if (cursor != null && !cursor.isBlank()) {
      long[] spot = decodeCursor(cursor);
      Timestamp at = new Timestamp(spot[0]);
      where.append(" and (e.occurred_at < ? or (e.occurred_at = ? and e.id < ?))");
      args.add(at);
      args.add(at);
      args.add(spot[1]);
    }
    args.add(PAGE_SIZE + 1);
    List<Map<String,Object>> rows = care.db().queryForList(
      "select e.id,e.patient_id,u.display_name as patient_name,date_format(p.birth_date,'%Y-%m-%d') as birth_date,date_format(e.occurred_at,'%Y-%m-%dT%TZ') as occurred_at,date_format(e.follow_up_at,'%Y-%m-%dT%TZ') as follow_up_at,e.visit_type,e.status,e.chief_complaint,(select max(happened_at) from encounter_event ev where ev.encounter_id=e.id) as last_event_at,(select count(*) from vital_observation v where v.encounter_id=e.id) as vitals_count,(select v.numeric_value from vital_observation v where v.encounter_id=e.id and v.type='SPO2' order by v.observed_at desc limit 1) as latest_spo2 from encounter e join app_user u on u.id=e.patient_id join patient_profile p on p.user_id=e.patient_id where " + where + " order by e.occurred_at desc, e.id desc limit ?", args.toArray());
    boolean more = rows.size() > PAGE_SIZE;
    if (more) rows = rows.subList(0, PAGE_SIZE);
    if (!rows.isEmpty()) {
      Map<String,Object> last = rows.get(rows.size() - 1);
      last.put("nextCursor", more ? encodeCursor((String) last.get("occurred_at"), care.number(last, "id")) : null);
      last.put("hasMore", more);
    }
    return rows;
  }

  @Operation(summary = "Create an encounter", description = "Visit-type allowlist; emits an encounter event and audit row.")
  @PostMapping("/doctor/me/encounters") @Transactional
  Map<String,Object> create(@Valid @RequestBody CreateInput input,Authentication auth) {
    long doctor = care.actor(auth);
    String visitType = (input.visitType() == null || input.visitType().isBlank()) ? "FOLLOW_UP" : input.visitType().toUpperCase();
    if (!VISIT_TYPES.contains(visitType)) throw new BadRequest("Unsupported visit type");
    Instant occurred = (input.occurredAt() == null || input.occurredAt().isBlank()) ? Instant.now() : parseInstant(input.occurredAt());
    if (occurred.isAfter(Instant.now().plus(5, ChronoUnit.HOURS))) throw new BadRequest("Encounter time cannot be in the future");
    care.one("select a.patient_id from doctor_patient_assignment a join app_user u on u.id=a.patient_id where a.doctor_id=? and a.patient_id=? and u.active=true", doctor, input.patientId());
    long id = care.insert("insert into encounter(organization_id,patient_id,doctor_id,visit_type,status,chief_complaint,plan_text,occurred_at) select u.organization_id,?,?,?,'OPEN',?,?,? from app_user u where u.id=?",
      input.patientId(),doctor,visitType,input.chiefComplaint().trim(),(input.planText()==null||input.planText().isBlank())?null:input.planText().trim(),Timestamp.from(occurred),input.patientId());
    care.db().update("insert ignore into doctor_patient_assignment(doctor_id,patient_id) values(?,?)",doctor,input.patientId());
    care.event(id,doctor,"ENCOUNTER_CREATED",visitType+" encounter opened",Json.write(Map.of("chiefComplaint",input.chiefComplaint().trim())));
    care.audit(doctor,"ENCOUNTER_CREATED","encounter",id);
    return Map.of("id",id,"status","OPEN");
  }

  @Operation(summary = "Open the clinical chart", description = "Aggregated chart (vitals, notes, diagnoses, prescriptions, imaging, audio, context, events, flags). Assigned only.")
  @GetMapping("/doctor/me/encounters/{id}")
  Map<String,Object> chart(@PathVariable long id,Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> encounter = care.assignedEncounter(id,doctor);
    care.audit(doctor,"CHART_READ","encounter",id);
    return chart.chartFor(encounter);
  }

  @Operation(summary = "Update an encounter", description = "Optimistic version check on editable fields.")
  @PatchMapping("/doctor/me/encounters/{id}") @Transactional
  Map<String,Object> update(@PathVariable long id,@RequestBody UpdateInput input,Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id,doctor);
    // Lock the row so concurrent transitions serialise, then honour the version the client read.
    Map<String,Object> encounter = care.one("select id,status,version from encounter where id=? for update",id);
    if (input.version()!=null && input.version()!=care.number(encounter,"version"))
      throw new Conflict("This encounter changed since you opened it. Reload to see the latest version.");
    boolean touched = false;
    String statusOut = (String) encounter.get("status");
    if (input.status() != null && !input.status().isBlank()) {
      String next = input.status().toUpperCase();
      String current = statusOut;
      if (!NEXT_STATUS.getOrDefault(current,Set.of()).contains(next)) throw new Conflict("Status cannot move from "+current+" to "+next);
      care.db().update("update encounter set status=? where id=?",next,id);
      statusOut = next;
      Map<String,String> detail = new java.util.LinkedHashMap<>();
      detail.put("from",current);
      detail.put("to",next);
      if (input.reason() != null && !input.reason().isBlank()) detail.put("reason",input.reason().trim());
      care.event(id,doctor,"STATUS_CHANGED",current+" -> "+next,Json.write(detail));
      care.audit(doctor,"ENCOUNTER_STATUS_"+next,"encounter",id);
      touched = true;
    }
    if (input.planText() != null) {
      String plan = input.planText().trim();
      care.db().update("update encounter set plan_text=? where id=?",plan.isEmpty()?null:plan,id);
      Map<String,String> detail = new java.util.LinkedHashMap<>();
      detail.put("plan",plan.isEmpty()?null:plan);
      care.event(id,doctor,"PLAN_UPDATED","Care plan updated",Json.write(detail));
      care.audit(doctor,"ENCOUNTER_PLAN_UPDATED","encounter",id);
      touched = true;
    }
    if (input.followUpAt() != null && !input.followUpAt().isBlank()) {
      Instant when = parseInstant(input.followUpAt());
      if (when.isAfter(Instant.now().plus(180,ChronoUnit.DAYS))) throw new BadRequest("Follow-up date is too far in the future");
      care.db().update("update encounter set follow_up_at=? where id=?",Timestamp.from(when),id);
      care.event(id,doctor,"PLAN_UPDATED","Follow-up planned",Json.write(Map.of("followUpAt",input.followUpAt().trim())));
      care.audit(doctor,"ENCOUNTER_FOLLOW_UP_SET","encounter",id);
      touched = true;
    }
    if (!touched) throw new BadRequest("Nothing to update");
    care.db().update("update encounter set version=version+1 where id=?",id);
    return Map.of("id",id,"status",statusOut,"version",care.number(encounter,"version")+1);
  }
  @Operation(summary = "Reassign to another clinician", description = "Reason required; both doctors are audited and the previous clinician loses access.")
  @PostMapping("/doctor/me/encounters/{id}/reassign") @Transactional
  Map<String,Object> reassign(@PathVariable long id,@Valid @RequestBody ReassignInput input,Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id,doctor);
    care.one("select id from encounter where id=? for update",id);
    Map<String,Object> successor = care.one(
      "select u.id,u.display_name from app_user u join doctor_profile dp on dp.user_id=u.id where u.id=? and u.active=true and u.role='DOCTOR' and u.organization_id=(select organization_id from app_user where id=?)",
      input.newDoctorId(),doctor);
    if (care.number(successor,"id")==doctor) throw new BadRequest("The encounter already belongs to you");
    care.db().update("update encounter set doctor_id=?,version=version+1 where id=?",input.newDoctorId(),id);
    care.db().update("insert ignore into doctor_patient_assignment(doctor_id,patient_id) select ?,patient_id from encounter where id=?",input.newDoctorId(),id);
    // The previous clinician keeps the patient only while they still treat them in another encounter.
    care.db().update("delete a from doctor_patient_assignment a join encounter e on e.id=? and e.patient_id=a.patient_id "
      + "where a.doctor_id=? and not exists (select 1 from encounter o where o.patient_id=a.patient_id and o.doctor_id=a.doctor_id)",id,doctor);
    care.event(id,doctor,"ENCOUNTER_REASSIGNED","Encounter transferred to "+successor.get("display_name"),Json.write(Map.of("fromDoctorId",doctor,"toDoctorId",input.newDoctorId(),"reason",input.reason().trim())));
    care.audit(doctor,"ENCOUNTER_REASSIGNED_OUT","encounter",id);
    care.audit(doctor,"ENCOUNTER_REASSIGNED_IN","app_user",input.newDoctorId());
    return Map.of("id",id,"doctorId",input.newDoctorId());
  }

  @Operation(summary = "Add a clinical note", description = "Author stamped from the token; versioned.")
  @PostMapping("/doctor/me/encounters/{id}/notes") @Transactional
  Map<String,Object> addNote(@PathVariable long id,@Valid @RequestBody NoteInput input,Authentication auth) {
    long doctor = care.actor(auth);
    care.writableEncounter(id,doctor);
    long noteId = care.insert("insert into clinical_note(encounter_id,author_id,body,status) values(?,?,?,'DRAFT')",id,doctor,input.body().trim());
    care.event(id,doctor,"NOTE_ADDED","Clinical note added",Json.write(Map.of("noteId",noteId)));
    care.audit(doctor,"CLINICAL_NOTE_ADDED","clinical_note",noteId);
    noteEntities.enqueue(noteId, doctor);
    return Map.of("id",noteId,"status","DRAFT");
  }

  @Operation(summary = "Record vitals", description = "Validated by the shared vital rules; deterministic observation flags fire automatically.")
  @PostMapping("/doctor/me/encounters/{id}/vitals") @Transactional
  Map<String,Object> addVital(@PathVariable long id,@Valid @RequestBody VitalInput input,Authentication auth) {
    long doctor = care.actor(auth);
    care.writableEncounter(id,doctor);
    VitalRules.Validated vital = VitalRules.validate(input.type(),input.value(),input.unit(),parseInstant(input.observedAt()));
    if (vital.observedAt().isAfter(Instant.now())) throw new BadRequest("Observation time must be in the past");
    if (vital.observedAt().isBefore(Instant.now().minus(7,ChronoUnit.DAYS))) throw new BadRequest("Observation time is too far back");
    String source = (input.source()==null||input.source().isBlank())?"point of care":input.source().trim();
    long rowId = care.insert("insert into vital_observation(encounter_id,observed_at,type,numeric_value,unit,source) values(?,?,?,?,?,?)",id,Timestamp.from(vital.observedAt()),vital.type(),vital.value(),vital.unit(),source);
    Map<String,Object> detail = new java.util.LinkedHashMap<>();
    detail.put("type",vital.type());
    detail.put("value",vital.value());
    detail.put("unit",vital.unit());
    detail.put("observedAt",vital.observedAt().toString());
    detail.put("source",source);
    care.event(id,doctor,"VITALS_RECORDED",vital.type()+" recorded",Json.write(detail));
    care.audit(doctor,"VITALS_RECORDED","vital_observation",rowId);
    flags.evaluate(id,rowId,vital.type(),vital.value());
    return Map.of("id",rowId,"type",vital.type(),"unit",vital.unit());
  }

  private String encodeCursor(String occurredIso,long id) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString((occurredIso+"|"+id).getBytes(StandardCharsets.UTF_8));
  }
  private long[] decodeCursor(String raw) {
    try {
      String text = new String(Base64.getUrlDecoder().decode(raw),StandardCharsets.UTF_8);
      String[] parts = text.split("\\|");
      if (parts.length != 2 || parts[1].isBlank() || !parts[1].chars().allMatch(Character::isDigit)) throw new BadRequest("Invalid cursor");
      return new long[]{ Instant.parse(parts[0]).toEpochMilli(),Long.parseLong(parts[1]) };
    } catch (BadRequest e) { throw e; }
    catch (Exception e) { throw new BadRequest("Invalid pagination cursor"); }
  }
  Instant parseInstant(String raw) {
    if (raw == null || raw.isBlank()) throw new BadRequest("Missing timestamp");
    String text = raw.trim();
    try { if (text.endsWith("Z") || text.contains("+")) return Instant.parse(text); }
    catch (Exception e) { throw new BadRequest("Invalid timestamp format (use ISO 8601 UTC)"); }
    throw new BadRequest("Invalid timestamp format (use ISO 8601 UTC)");
  }

}

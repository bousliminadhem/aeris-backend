package ai.aeris.api.controller;

import ai.aeris.api.dto.ClinicDtos.BedInput;
import ai.aeris.api.dto.ClinicDtos.BedStatusInput;
import ai.aeris.api.dto.ClinicDtos.NurseInput;
import ai.aeris.api.dto.ClinicDtos.RoomInput;
import ai.aeris.api.dto.ClinicDtos.UnitInput;
import ai.aeris.api.dto.ClinicDtos.UnitPatch;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.ClinicService;
import ai.aeris.api.service.NurseAccessService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;

/**
 * Admin facility setup: care units, rooms, beds and which nurses cover which unit. Admins see
 * occupancy (occupied / free) but never who is in a bed.
 */
@RestController
@RequestMapping("/api/v1/admin/facility")
@Tag(name = "10 · Administrator")
public class FacilityAdminController {
  private final CareRepository care;
  private final ClinicService clinic;
  private final NurseAccessService access;

  FacilityAdminController(CareRepository care, ClinicService clinic, NurseAccessService access) { this.care = care; this.clinic = clinic; this.access = access; }

  @Operation(summary = "Facility layout", description = "Units with their rooms, beds (status, occupied or not), covering nurses, and the nurse directory.")
  @GetMapping
  Map<String,Object> layout(Authentication auth) {
    long admin = care.actor(auth);
    long org = clinic.organization(admin);
    List<Map<String,Object>> units = clinic.board(org, null, ClinicService.Viewer.ADMIN, p -> false);
    for (Map<String,Object> u : units)
      u.put("nurses", care.db().queryForList("select n.id,n.display_name name from nurse_unit_assignment a join app_user n on n.id=a.nurse_id where a.unit_id=? order by n.display_name", u.get("id")));
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("units", units);
    out.put("inactiveUnits", care.db().queryForList("select id,code,name,kind from care_unit where organization_id=? and not active order by code", org));
    out.put("nurses", care.db().queryForList("select id,display_name name,email from app_user where organization_id=? and role='NURSE' and active order by display_name", org));
    return out;
  }

  @Operation(summary = "Create a care unit", description = "kind: OUTPATIENT, EMERGENCY, WARD or ICU. observationHours: default interval between nurse rounds (1-24, by kind if omitted).")
  @PostMapping("/units") @Transactional
  Map<String,Object> createUnit(@Valid @RequestBody UnitInput in, Authentication auth) {
    long admin = care.actor(auth);
    String kind = in.kind().toUpperCase();
    if (!ClinicService.UNIT_KINDS.contains(kind)) throw new BadRequest("Unit kind must be OUTPATIENT, EMERGENCY, WARD or ICU");
    String code = code(in.code());
    int hours = in.observationHours() != null ? in.observationHours() : kind.equals("ICU") || kind.equals("EMERGENCY") ? 1 : 4;
    if (care.db().queryForObject("select count(*) from care_unit where organization_id=? and code=?", Long.class, clinic.organization(admin), code) > 0)
      throw new Conflict("A unit with code " + code + " already exists");
    long id = care.insert("insert into care_unit(organization_id,code,name,kind,floor_label,observation_hours) select organization_id,?,?,?,?,? from app_user where id=?",
      code, in.name().trim(), kind, blank(in.floorLabel()), hours, admin);
    care.audit(admin, "CARE_UNIT_CREATED", "care_unit", id);
    return Map.of("id", id);
  }

  @Operation(summary = "Update a care unit", description = "Name, floor, default round interval, or active=false to hide it (refused while patients are admitted there).")
  @PatchMapping("/units/{id}") @Transactional
  Map<String,Object> updateUnit(@PathVariable long id, @Valid @RequestBody UnitPatch in, Authentication auth) {
    long admin = care.actor(auth);
    unit(id, admin);
    if (Boolean.FALSE.equals(in.active()) && care.db().queryForObject("select count(*) from admission where unit_id=? and status='ADMITTED'", Long.class, id) > 0)
      throw new Conflict("Patients are admitted in this unit: transfer or discharge them first");
    care.db().update("update care_unit set name=coalesce(?,name),floor_label=coalesce(?,floor_label),observation_hours=coalesce(?,observation_hours),active=coalesce(?,active) where id=?",
      in.name() == null ? null : in.name().trim(), blank(in.floorLabel()), in.observationHours(), in.active(), id);
    care.audit(admin, "CARE_UNIT_UPDATED", "care_unit", id);
    return Map.of("id", id);
  }

  @Operation(summary = "Add a room", description = "kind: CONSULTATION, TRIAGE, WARD or ICU; beds: how many beds to create (A, B, C...). Consultation and triage rooms usually have none.")
  @PostMapping("/units/{id}/rooms") @Transactional
  Map<String,Object> createRoom(@PathVariable long id, @Valid @RequestBody RoomInput in, Authentication auth) {
    long admin = care.actor(auth);
    unit(id, admin);
    String kind = in.kind().toUpperCase();
    if (!ClinicService.ROOM_KINDS.contains(kind)) throw new BadRequest("Room kind must be CONSULTATION, TRIAGE, WARD or ICU");
    String code = code(in.code());
    if (care.db().queryForObject("select count(*) from room where unit_id=? and code=?", Long.class, id, code) > 0)
      throw new Conflict("Room " + code + " already exists in this unit");
    long room = care.insert("insert into room(unit_id,code,kind) values(?,?,?)", id, code, kind);
    int beds = in.beds() == null ? 0 : in.beds();
    for (int i = 0; i < beds; i++) care.db().update("insert into bed(room_id,label) values(?,?)", room, String.valueOf((char) ('A' + i)));
    care.audit(admin, "ROOM_CREATED", "room", room);
    return Map.of("id", room, "beds", beds);
  }

  @Operation(summary = "Add a bed to a room")
  @PostMapping("/rooms/{id}/beds") @Transactional
  Map<String,Object> createBed(@PathVariable long id, @Valid @RequestBody BedInput in, Authentication auth) {
    long admin = care.actor(auth);
    care.one("select r.id from room r join care_unit u on u.id=r.unit_id where r.id=? and u.organization_id=?", id, clinic.organization(admin));
    String label = code(in.label());
    if (care.db().queryForObject("select count(*) from bed where room_id=? and label=?", Long.class, id, label) > 0) throw new Conflict("Bed " + label + " already exists in this room");
    long bed = care.insert("insert into bed(room_id,label) values(?,?)", id, label);
    care.audit(admin, "BED_CREATED", "bed", bed);
    return Map.of("id", bed);
  }

  @Operation(summary = "Set a bed's status", description = "AVAILABLE, CLEANING or OUT_OF_SERVICE. Refused while a patient is in the bed; OCCUPIED only follows an admission.")
  @PatchMapping("/beds/{id}") @Transactional
  Map<String,Object> bedStatus(@PathVariable long id, @Valid @RequestBody BedStatusInput in, Authentication auth) {
    long admin = care.actor(auth);
    String status = in.status().toUpperCase();
    if (!ClinicService.MANUAL_BED_STATES.contains(status)) throw new BadRequest("Status must be AVAILABLE, CLEANING or OUT_OF_SERVICE");
    care.one("select b.id from bed b join room r on r.id=b.room_id join care_unit u on u.id=r.unit_id where b.id=? and u.organization_id=?", id, clinic.organization(admin));
    if (care.db().queryForObject("select count(*) from admission where active_bed=?", Long.class, id) > 0) throw new Conflict("A patient is in this bed");
    care.db().update("update bed set status=? where id=?", status, id);
    care.audit(admin, "BED_STATUS_CHANGED", "bed", id);
    return Map.of("id", id, "status", status);
  }

  @Operation(summary = "Assign a nurse to a unit", description = "The nurse gets access to the patients currently admitted in the unit, and to every later admission.")
  @PostMapping("/units/{id}/nurses") @Transactional
  Map<String,Object> addNurse(@PathVariable long id, @Valid @RequestBody NurseInput in, Authentication auth) {
    long admin = care.actor(auth);
    unit(id, admin);
    care.one("select id from app_user where id=? and role='NURSE' and active and organization_id=?", in.nurseId(), clinic.organization(admin));
    care.db().update("insert ignore into nurse_unit_assignment(nurse_id,unit_id) values(?,?)", in.nurseId(), id);
    access.grantUnitPatients(id, in.nurseId());
    care.audit(admin, "NURSE_UNIT_ASSIGNED", "care_unit", id);
    return Map.of("unitId", id, "nurseId", in.nurseId());
  }

  @Operation(summary = "Remove a nurse from a unit", description = "Future admissions no longer grant access, and access that came only from covering this unit ends now. Standing assignments are kept.")
  @DeleteMapping("/units/{id}/nurses/{nurseId}") @Transactional
  Map<String,Object> removeNurse(@PathVariable long id, @PathVariable long nurseId, Authentication auth) {
    long admin = care.actor(auth);
    unit(id, admin);
    care.db().update("delete from nurse_unit_assignment where nurse_id=? and unit_id=?", nurseId, id);
    care.audit(admin, "NURSE_UNIT_REMOVED", "care_unit", id);
    access.revokeStale(admin);
    return Map.of("unitId", id, "nurseId", nurseId);
  }

  private Map<String,Object> unit(long id, long admin) {
    return care.one("select id,kind from care_unit where id=? and organization_id=?", id, clinic.organization(admin));
  }
  private static String code(String raw) {
    String c = raw.trim().toUpperCase();
    if (!c.matches("[A-Z0-9][A-Z0-9-]{0,15}")) throw new BadRequest("Codes use letters, digits and dashes (max 16)");
    return c;
  }
  private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}

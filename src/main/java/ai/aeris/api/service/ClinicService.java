package ai.aeris.api.service;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongPredicate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Clinic layout read models: the bed board (units -> rooms -> beds with their current stay),
 * round timing and the access grants that follow a patient's admission.
 *
 * <p>Privacy: a bed's occupant is described only to staff assigned to that patient; everyone
 * else sees "occupied". Doctors get the deterioration probability, nurses the band only,
 * admins and patients never see it.
 */
@Service
public class ClinicService {
  public static final Set<String> UNIT_KINDS = Set.of("OUTPATIENT", "EMERGENCY", "WARD", "ICU");
  public static final Set<String> ROOM_KINDS = Set.of("CONSULTATION", "TRIAGE", "WARD", "ICU");
  /** Bed states staff may set by hand; OCCUPIED only follows an admission. */
  public static final Set<String> MANUAL_BED_STATES = Set.of("AVAILABLE", "CLEANING", "OUT_OF_SERVICE");
  private static final int DUE_SOON_MINUTES = 30;

  private final JdbcTemplate db;
  private final DeteriorationRiskService risk;

  public ClinicService(JdbcTemplate db, DeteriorationRiskService risk) { this.db = db; this.risk = risk; }

  public enum Viewer { ADMIN, DOCTOR, NURSE }

  /** Every bed of the organization's active units (or only {@code unitIds} when given), with its stay. */
  public List<Map<String,Object>> board(long organization, List<Long> unitIds, Viewer viewer, LongPredicate canSeePatient) {
    List<Object> args = new ArrayList<>(List.of(organization));
    String filter = "";
    if (unitIds != null) {
      if (unitIds.isEmpty()) return List.of();
      filter = " and u.id in (" + String.join(",", unitIds.stream().map(id -> "?").toList()) + ")";
      args.addAll(unitIds);
    }
    List<Map<String,Object>> rows = db.queryForList(
      "select u.id unit_id,u.code unit_code,u.name unit_name,u.kind unit_kind,u.floor_label,u.observation_hours unit_obs,"
      + "r.id room_id,r.code room_code,r.kind room_kind,b.id bed_id,b.label bed_label,b.status bed_status,"
      + "a.id admission_id,a.patient_id,a.encounter_id,a.reason,a.observation_hours,"
      + "date_format(a.admitted_at,'%Y-%m-%dT%TZ') admitted_at,timestampdiff(HOUR,a.admitted_at,UTC_TIMESTAMP()) hours_admitted,"
      + "pu.display_name patient_name,pp.birth_date,pp.sex,du.display_name doctor_name,a.attending_doctor_id,"
      + "date_format(lv.at,'%Y-%m-%dT%TZ') last_vitals_at,"
      + "timestampdiff(MINUTE,UTC_TIMESTAMP(),date_add(coalesce(lv.at,a.admitted_at),interval a.observation_hours hour)) minutes_to_due "
      + "from care_unit u join room r on r.unit_id=u.id and r.active left join bed b on b.room_id=r.id "
      + "left join admission a on a.active_bed=b.id "
      + "left join (select encounter_id,max(observed_at) at from vital_observation group by encounter_id) lv on lv.encounter_id=a.encounter_id "
      + "left join app_user pu on pu.id=a.patient_id left join patient_profile pp on pp.user_id=a.patient_id "
      + "left join app_user du on du.id=a.attending_doctor_id "
      + "where u.organization_id=? and u.active" + filter
      + " order by field(u.kind,'ICU','WARD','EMERGENCY','OUTPATIENT'),u.code,r.code,b.label", args.toArray());

    Map<Long, Map<String,Object>> units = new LinkedHashMap<>();
    Map<Long, Map<String,Object>> rooms = new LinkedHashMap<>();
    for (Map<String,Object> r : rows) {
      long unitId = ((Number) r.get("unit_id")).longValue();
      Map<String,Object> unit = units.computeIfAbsent(unitId, k -> {
        Map<String,Object> u = new LinkedHashMap<>();
        u.put("id", unitId); u.put("code", r.get("unit_code")); u.put("name", r.get("unit_name")); u.put("kind", r.get("unit_kind"));
        u.put("floorLabel", r.get("floor_label")); u.put("observationHours", r.get("unit_obs")); u.put("rooms", new ArrayList<>());
        return u;
      });
      long roomId = ((Number) r.get("room_id")).longValue();
      Map<String,Object> room = rooms.computeIfAbsent(roomId, k -> {
        Map<String,Object> m = new LinkedHashMap<>();
        m.put("id", roomId); m.put("code", r.get("room_code")); m.put("kind", r.get("room_kind")); m.put("beds", new ArrayList<>());
        @SuppressWarnings("unchecked") List<Map<String,Object>> list = (List<Map<String,Object>>) unit.get("rooms");
        list.add(m);
        return m;
      });
      if (r.get("bed_id") == null) continue;
      Map<String,Object> bed = new LinkedHashMap<>();
      bed.put("id", r.get("bed_id"));
      bed.put("label", r.get("bed_label"));
      bed.put("status", r.get("bed_status"));
      bed.put("stay", r.get("admission_id") == null ? null : stay(r, viewer, canSeePatient));
      @SuppressWarnings("unchecked") List<Map<String,Object>> beds = (List<Map<String,Object>>) room.get("beds");
      beds.add(bed);
    }
    for (Map<String,Object> room : rooms.values())
      if (!"WARD".equals(room.get("kind")) && !"ICU".equals(room.get("kind"))) room.put("visit", visit(((Number) room.get("id")).longValue(), viewer, canSeePatient));
    for (Map<String,Object> unit : units.values()) unit.put("summary", summary(unit));
    return new ArrayList<>(units.values());
  }

  private Map<String,Object> stay(Map<String,Object> r, Viewer viewer, LongPredicate canSeePatient) {
    Map<String,Object> s = new LinkedHashMap<>();
    long patient = ((Number) r.get("patient_id")).longValue();
    boolean visible = viewer != Viewer.ADMIN && canSeePatient.test(patient);
    s.put("visible", visible);
    if (!visible) return s;   // occupied, nothing more for staff not caring for this patient
    long hours = ((Number) r.get("hours_admitted")).longValue();
    s.put("admissionId", r.get("admission_id"));
    s.put("encounterId", r.get("encounter_id"));
    s.put("patientId", patient);
    s.put("patientName", r.get("patient_name"));
    s.put("age", age(r.get("birth_date")));
    s.put("sex", r.get("sex"));
    s.put("reason", r.get("reason"));
    s.put("attendingDoctor", r.get("doctor_name"));
    s.put("admittedAt", r.get("admitted_at"));
    s.put("dayOfStay", hours / 24 + 1);
    s.put("observationHours", r.get("observation_hours"));
    s.put("lastVitalsAt", r.get("last_vitals_at"));
    long due = ((Number) r.get("minutes_to_due")).longValue();
    s.put("minutesToDue", due);
    s.put("rounds", due < 0 ? "OVERDUE" : due <= DUE_SOON_MINUTES ? "DUE" : "ON_TIME");
    s.put("risk", riskSummary(((Number) r.get("encounter_id")).longValue(), viewer == Viewer.DOCTOR));
    return s;
  }

  /** The outpatient currently checked in to a consultation or triage room (last 12 h, encounter still open), if any. */
  private Map<String,Object> visit(long roomId, Viewer viewer, LongPredicate canSeePatient) {
    List<Map<String,Object>> rows = db.queryForList(
      "select e.id,e.patient_id,u.display_name patient_name,du.display_name doctor_name,e.status,date_format(e.checked_in_at,'%Y-%m-%dT%TZ') checked_in_at "
      + "from encounter e join app_user u on u.id=e.patient_id join app_user du on du.id=e.doctor_id "
      + "where e.room_id=? and e.status in ('OPEN','REVIEWING') and e.checked_in_at>=UTC_TIMESTAMP()-interval 12 hour order by e.checked_in_at desc limit 1", roomId);
    if (rows.isEmpty()) return null;
    Map<String,Object> r = rows.get(0);
    Map<String,Object> v = new LinkedHashMap<>();
    boolean visible = viewer != Viewer.ADMIN && canSeePatient.test(((Number) r.get("patient_id")).longValue());
    v.put("visible", visible);
    v.put("checkedInAt", r.get("checked_in_at"));
    if (visible) {
      v.put("encounterId", r.get("id"));
      v.put("patientName", r.get("patient_name"));
      v.put("doctor", r.get("doctor_name"));
      v.put("status", r.get("status"));
    }
    return v;
  }

  /** Latest deterioration estimate: doctors get the probability, nurses the band only. */
  public Map<String,Object> riskSummary(long encounterId, boolean full) {
    Map<String,Object> latest = risk.latest(encounterId, full);
    if (latest == null) return null;
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("status", latest.get("status"));
    out.put("riskBand", latest.get("riskBand"));
    out.put("completedAt", latest.get("completedAt"));
    if (full) out.put("calibratedRisk", latest.get("calibratedRisk"));
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Map<String,Object> summary(Map<String,Object> unit) {
    int beds = 0, occupied = 0, available = 0, cleaning = 0, overdue = 0, high = 0;
    for (Map<String,Object> room : (List<Map<String,Object>>) unit.get("rooms"))
      for (Map<String,Object> bed : (List<Map<String,Object>>) room.get("beds")) {
        beds++;
        String status = String.valueOf(bed.get("status"));
        Map<String,Object> stay = (Map<String,Object>) bed.get("stay");
        if (stay != null) {
          occupied++;
          if ("OVERDUE".equals(stay.get("rounds"))) overdue++;
          Map<String,Object> risk = (Map<String,Object>) stay.get("risk");
          if (risk != null && "high".equals(risk.get("riskBand"))) high++;
        } else if ("AVAILABLE".equals(status)) available++;
        else if ("CLEANING".equals(status)) cleaning++;
      }
    Map<String,Object> s = new LinkedHashMap<>();
    s.put("beds", beds); s.put("occupied", occupied); s.put("available", available); s.put("cleaning", cleaning);
    s.put("roundsOverdue", overdue); s.put("highRisk", high);
    return s;
  }

  public static Integer age(Object birthDate) {
    if (birthDate == null) return null;
    LocalDate born = birthDate instanceof java.sql.Date d ? d.toLocalDate() : LocalDate.parse(String.valueOf(birthDate).substring(0, 10));
    return Period.between(born, LocalDate.now()).getYears();
  }

  /** Nurses covering a unit get access to every patient admitted there (the usual nurse checks then apply). */
  public void grantUnitNurses(long unitId, long patientId) {
    db.update("insert ignore into nurse_patient_assignment(nurse_id,patient_id) select nurse_id,? from nurse_unit_assignment where unit_id=?", patientId, unitId);
  }

  /** A nurse who starts covering a unit gets access to the patients already admitted there. */
  public void grantUnitPatients(long unitId, long nurseId) {
    db.update("insert ignore into nurse_patient_assignment(nurse_id,patient_id) select ?,patient_id from admission where unit_id=? and status='ADMITTED'", nurseId, unitId);
  }

  public List<Long> nurseUnits(long nurse) {
    return db.queryForList("select unit_id from nurse_unit_assignment where nurse_id=? order by unit_id", Long.class, nurse);
  }

  public long organization(long user) {
    return db.queryForObject("select organization_id from app_user where id=?", Long.class, user);
  }
}

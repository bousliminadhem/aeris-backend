package ai.aeris.api.service;

import ai.aeris.api.common.Json;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Nurse access to a patient that comes from the clinic layout (covering a unit, checking a patient
 * in) rather than from a standing assignment.
 *
 * <p>Rule: a UNIT or CHECK_IN grant is kept only while the nurse still covers a unit where
 * <ul>
 *   <li>the patient is in a bed now, or left a bed of that unit less than {@value #GRACE_HOURS} h ago
 *       (transfer or discharge: the outgoing shift can still read and hand over), or</li>
 *   <li>the patient has an open outpatient visit checked in to a room of that unit in the last
 *       {@value #GRACE_HOURS} h.</li>
 * </ul>
 * Anything else is removed and audited. Standing assignments ({@code source IS NULL}) are never touched.
 * {@link #revokeStale} runs after the actions that can end a grant and on a timer for the time limits.
 */
@Service
public class NurseAccessService {
  public static final int GRACE_HOURS = 12;

  private static final String JUSTIFIED =
    "exists (select 1 from admission a join bed_assignment x on x.admission_id=a.id join bed b on b.id=x.bed_id join room r on r.id=b.room_id "
    + "join nurse_unit_assignment nu on nu.unit_id=r.unit_id where a.patient_id=g.patient_id and nu.nurse_id=g.nurse_id "
    + "and (x.to_at is null or x.to_at>=UTC_TIMESTAMP(6)-interval " + GRACE_HOURS + " hour)) "
    + "or exists (select 1 from encounter e join room r on r.id=e.room_id join nurse_unit_assignment nu on nu.unit_id=r.unit_id "
    + "where e.patient_id=g.patient_id and nu.nurse_id=g.nurse_id and e.status in ('OPEN','REVIEWING') "
    + "and e.checked_in_at>=UTC_TIMESTAMP(6)-interval " + GRACE_HOURS + " hour)";

  private final JdbcTemplate db;

  public NurseAccessService(JdbcTemplate db) { this.db = db; }

  /** Nurses covering a unit get access to a patient admitted (or moved) there. */
  public void grantUnitNurses(long unitId, long patientId) {
    db.update("insert ignore into nurse_patient_assignment(nurse_id,patient_id,source) select nurse_id,?,'UNIT' from nurse_unit_assignment where unit_id=?", patientId, unitId);
  }

  /** A nurse who starts covering a unit gets access to the patients already admitted there. */
  public void grantUnitPatients(long unitId, long nurseId) {
    db.update("insert ignore into nurse_patient_assignment(nurse_id,patient_id,source) select ?,patient_id,'UNIT' from admission where unit_id=? and status='ADMITTED'", nurseId, unitId);
  }

  /** The nurse who checks a patient in can see them for that visit. Returns true when access is new. */
  public boolean grantCheckIn(long nurseId, long patientId, long actor) {
    boolean added = db.update("insert ignore into nurse_patient_assignment(nurse_id,patient_id,source) values(?,?,'CHECK_IN')", nurseId, patientId) > 0;
    if (added) audit(actor, "NURSE_ACCESS_GRANTED", nurseId, patientId, "CHECK_IN");
    return added;
  }

  /**
   * Removes every UNIT or CHECK_IN grant the rule above no longer justifies and audits each one.
   * {@code actor} is the user whose action ended it, or 0 for the timer (then the nurse is recorded
   * as actor, since audit rows need one, with {@code "by":"system"}). Returns how many were removed.
   */
  public int revokeStale(long actor) {
    List<Map<String,Object>> stale = db.queryForList(
      "select g.nurse_id,g.patient_id,g.source from nurse_patient_assignment g where g.source is not null and not (" + JUSTIFIED + ")");
    int removed = 0;
    for (Map<String,Object> g : stale) {
      long nurse = ((Number) g.get("nurse_id")).longValue(), patient = ((Number) g.get("patient_id")).longValue();
      if (db.update("delete from nurse_patient_assignment where nurse_id=? and patient_id=? and source is not null", nurse, patient) == 0) continue;
      audit(actor == 0 ? nurse : actor, "NURSE_ACCESS_REVOKED", nurse, patient, String.valueOf(g.get("source")) + (actor == 0 ? ",system" : ""));
      removed++;
    }
    return removed;
  }

  /** Ends grants whose time limit passed (a discharge or an open visit more than {@value #GRACE_HOURS} h old). */
  @Scheduled(fixedDelayString = "${aeris.nurse-access.sweep-ms:300000}", initialDelayString = "${aeris.nurse-access.sweep-ms:300000}")
  public void sweep() { revokeStale(0); }

  private void audit(long actor, String action, long nurse, long patient, String source) {
    db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,'app_user',?,? from app_user where id=?",
      actor, action, patient, Json.write(Map.of("nurseId", nurse, "source", source)), patient);
  }
}

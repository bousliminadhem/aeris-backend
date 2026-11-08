package ai.aeris.api.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;
import static ai.aeris.api.common.ApiErrors.BadRequest;
import ai.aeris.api.repository.CareRepository;

/**
 * Availability engine.
 *
 * Slot lifecycle: OPEN (bookable, patient-visible) -> RESERVED (appointment exists,
 * instantly patient-invisible) -> BLOCKED (doctor marked unavailable, patient-invisible).
 * Booking serializes on the slot row (SELECT ... FOR UPDATE + state check), so double
 * booking is impossible; decline/cancel/reject release a slot back to OPEN, completion
 * consumes it.
 *
 * Generation: weekly rules expand into concrete OPEN slots over a rolling horizon.
 * Expansion is idempotent (INSERT IGNORE on the unique doctor+start key) and skips
 * past times and unavailability windows. Concurrent page loads used to deadlock on the
 * unique-key gap locks, so generation first locks the doctor row (the same lock manual
 * slot creation takes), inserts only slots that do not exist yet, and the callers retry
 * once if MySQL still picks a deadlock victim. Unavailability periods immediately block
 * every overlapping OPEN slot; deleting one re-opens future slots it had blocked.
 */
@Component
public class AvailabilityService {
  public static final int HORIZON_DAYS = 28;
  private final CareRepository care;
  private final TransactionTemplate tx;
  public AvailabilityService(CareRepository care, PlatformTransactionManager txManager) {
    this.care = care; this.tx = new TransactionTemplate(txManager);
  }

  /** Expands rules into slots. Joins the caller's transaction, or runs its own and retries a deadlock victim. */
  public int ensureGenerated(long doctor) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) return generate(doctor);
    for (int attempt = 1; ; attempt++) {
      try {
        Integer created = tx.execute(status -> generate(doctor));
        return created == null ? 0 : created;
      } catch (PessimisticLockingFailureException e) {
        if (attempt >= 3) throw e;
      }
    }
  }

  private int generate(long doctor) {
    care.db().queryForList("select user_id from doctor_profile where user_id=? for update", doctor);
    java.util.Set<Instant> existing = new java.util.HashSet<>();
    care.db().queryForList("select starts_at_utc from availability_slot where doctor_id=? and starts_at_utc>=UTC_TIMESTAMP(6)", doctor)
      .forEach(r -> existing.add(toInstant(r.get("starts_at_utc"))));
    List<Map<String,Object>> rules = care.db().queryForList(
      "select id,weekday,start_minute,end_minute,slot_minutes,zone_id,effective_from,effective_to from availability_rule where doctor_id=? and state='ACTIVE'", doctor);
    List<Map<String,Object>> blockedWindows = care.db().queryForList(
      "select starts_at_utc,ends_at_utc from unavailability where doctor_id=? and ends_at_utc > UTC_TIMESTAMP(6)", doctor);
    Instant earliest = Instant.now().plus(Duration.ofMinutes(30));
    LocalDate today = LocalDate.ofInstant(earliest, ZoneId.of("UTC"));
    int created = 0;
    for (Map<String,Object> rule : rules) {
      int weekday = ((Number) rule.get("weekday")).intValue();
      int startMinute = ((Number) rule.get("start_minute")).intValue();
      int endMinute = ((Number) rule.get("end_minute")).intValue();
      int slotMinutes = ((Number) rule.get("slot_minutes")).intValue();
      ZoneId zone;
      try { zone = ZoneId.of((String) rule.get("zone_id")); } catch (Exception e) { continue; }
      LocalDate from = rule.get("effective_from") == null ? null : ((java.sql.Date) rule.get("effective_from")).toLocalDate();
      LocalDate to = rule.get("effective_to") == null ? null : ((java.sql.Date) rule.get("effective_to")).toLocalDate();
      for (int day = 0; day <= HORIZON_DAYS; day++) {
        LocalDate date = today.plusDays(day);
        if (date.getDayOfWeek().getValue() != weekday) continue;
        if (from != null && date.isBefore(from)) continue;
        if (to != null && date.isAfter(to)) continue;
        for (int minute = startMinute; minute + slotMinutes <= endMinute; minute += slotMinutes) {
          ZonedDateTime localStart = date.atStartOfDay(zone).plusMinutes(minute);
          Instant start = localStart.toInstant();
          if (start.isBefore(earliest)) continue;
          Instant end = start.plus(Duration.ofMinutes(slotMinutes));
          boolean overlapsUnavailability = blockedWindows.stream().anyMatch(w -> {
            Instant blockStart = toInstant(w.get("starts_at_utc"));
            Instant blockEnd = toInstant(w.get("ends_at_utc"));
            return start.isBefore(blockEnd) && end.isAfter(blockStart);
          });
          if (overlapsUnavailability || !existing.add(start)) continue;
          created += care.db().update(
            "insert ignore into availability_slot(doctor_id,starts_at_utc,ends_at_utc,zone_id,state) values(?,?,?,?,'OPEN')",
            doctor, Timestamp.from(start), Timestamp.from(end), ((String) rule.get("zone_id")));
        }
      }
    }
    return created;
  }

  @Transactional
  public int blockOverlaps(long doctor, Instant start, Instant end) {
    return care.db().update(
      "update availability_slot set state='BLOCKED',version=version+1 where doctor_id=? and state='OPEN' and starts_at_utc<? and ends_at_utc>?",
      doctor, Timestamp.from(end), Timestamp.from(start));
  }

  @Transactional
  public int reopenOverlaps(long doctor, Instant start, Instant end) {
    return care.db().update(
      "update availability_slot set state='OPEN',version=version+1 where doctor_id=? and state='BLOCKED' and starts_at_utc>UTC_TIMESTAMP(6) and starts_at_utc<? and ends_at_utc>?",
      doctor, Timestamp.from(end), Timestamp.from(start));
  }

  /** Connector/J may return DATETIME(6) as LocalDateTime or Timestamp depending on config. */
  public static Instant toInstant(Object value) {
    if (value instanceof Timestamp t) return t.toInstant();
    if (value instanceof java.time.LocalDateTime dt) return dt.toInstant(ZoneOffset.UTC);
    if (value instanceof Instant i) return i;
    throw new IllegalStateException("Unexpected datetime value from database");
  }

  public static Instant parseIso(String raw, String field) {
    if (raw == null || raw.isBlank()) throw new BadRequest("Missing " + field);
    try { return Instant.parse(raw.trim()); } catch (Exception e) { throw new BadRequest("Invalid " + field + " (use ISO 8601 UTC)"); }
  }
}

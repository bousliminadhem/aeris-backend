package ai.aeris.api.controller;

import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Backend-owned notification center. Notifications are created inside the
 * transaction that caused them (appointment decisions, releases, refills) and
 * are read through role-scoped endpoints. Calm copy only.
 */
@RestController
@Tag(name = "12 · Notifications, templates & digest")
public class NotificationController {
  private final CareRepository care;
  NotificationController(CareRepository care) { this.care = care; }

  @Operation(summary = "Patient notifications", description = "Backend-owned, calm copy; newest first.")
  @GetMapping("/api/v1/patient/me/notifications")
  Map<String,Object> patientNotifications(Authentication auth) {
    long patient = care.actor(auth);
    return box(patient);
  }

  @Operation(summary = "Doctor notifications", description = "Backend-owned notifications for the caller.")
  @GetMapping("/api/v1/doctor/me/notifications")
  Map<String,Object> doctorNotifications(Authentication auth) {
    long doctor = care.actor(auth);
    return box(doctor);
  }

  @Operation(summary = "Mark a patient notification read", description = "Own notifications only.")
  @PatchMapping("/api/v1/patient/me/notifications/{id}/read") @Transactional
  Map<String,Object> patientMarkRead(@PathVariable long id,Authentication auth) {
    long patient = care.actor(auth);
    return markRead(id, patient);
  }

  @Operation(summary = "Mark a doctor notification read", description = "Own notifications only.")
  @PatchMapping("/api/v1/doctor/me/notifications/{id}/read") @Transactional
  Map<String,Object> doctorMarkRead(@PathVariable long id,Authentication auth) {
    long doctor = care.actor(auth);
    return markRead(id, doctor);
  }

  @Operation(summary = "Mark all patient notifications read", description = "Bulk update for the caller.")
  @PostMapping("/api/v1/patient/me/notifications/read-all") @Transactional
  Map<String,Object> patientReadAll(Authentication auth) {
    long patient = care.actor(auth);
    return readAll(patient);
  }

  @Operation(summary = "Mark all doctor notifications read", description = "Bulk update for the caller.")
  @PostMapping("/api/v1/doctor/me/notifications/read-all") @Transactional
  Map<String,Object> doctorReadAll(Authentication auth) {
    long doctor = care.actor(auth);
    return readAll(doctor);
  }

  @Operation(summary = "Nurse notifications", description = "Backend-owned notifications for the caller (admissions and transfers into covered units).")
  @GetMapping("/api/v1/nurse/me/notifications")
  Map<String,Object> nurseNotifications(Authentication auth) {
    return box(care.actor(auth));
  }

  @Operation(summary = "Mark a nurse notification read", description = "Own notifications only.")
  @PatchMapping("/api/v1/nurse/me/notifications/{id}/read") @Transactional
  Map<String,Object> nurseMarkRead(@PathVariable long id,Authentication auth) {
    return markRead(id, care.actor(auth));
  }

  @Operation(summary = "Mark all nurse notifications read", description = "Bulk update for the caller.")
  @PostMapping("/api/v1/nurse/me/notifications/read-all") @Transactional
  Map<String,Object> nurseReadAll(Authentication auth) {
    return readAll(care.actor(auth));
  }

  private Map<String,Object> box(long recipient) {
    Long unread = care.db().queryForObject("select count(*) from notification where recipient_id=? and read_at is null", Long.class, recipient);
    List<Map<String,Object>> items = care.db().queryForList(
      "select id,kind,title,body,read_at is null as unread,date_format(created_at,'%Y-%m-%dT%TZ') as created_at "
      + "from notification where recipient_id=? order by created_at desc limit 50", recipient);
    return Map.of("unreadCount", unread == null ? 0 : unread, "items", items);
  }

  private Map<String,Object> markRead(long id, long recipient) {
    care.one("select id from notification where id=? and recipient_id=?", id, recipient);
    int count = care.db().update("update notification set read_at=UTC_TIMESTAMP(6) where id=? and recipient_id=? and read_at is null", id, recipient);
    return Map.of("id", id, "marked", count);
  }

  private Map<String,Object> readAll(long recipient) {
    int count = care.db().update("update notification set read_at=UTC_TIMESTAMP(6) where recipient_id=? and read_at is null", recipient);
    care.audit(recipient, "NOTIFICATIONS_READ_ALL", "app_user", recipient);
    return Map.of("marked", count);
  }
}

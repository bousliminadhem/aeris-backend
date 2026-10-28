package ai.aeris.api.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ai.aeris.api.repository.CareRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Patient-facing care discovery: enhanced directory (clinic location, city,
 * synthetic rating summary), full doctor detail with reviews and availability,
 * all scoped to the organization.
 */
@RestController
@RequestMapping("/api/v1/doctors")
@Tag(name = "08 · Care discovery")
public class DoctorDirectoryController {
  private final CareRepository care;
  DoctorDirectoryController(CareRepository care) { this.care = care; }

  @Operation(summary = "Care directory", description = "Published doctors with ratings, location, distance inputs and the next available créneau.")
  @GetMapping("/me/directory")
  List<Map<String,Object>> patientDirectory(Authentication auth) {
    long actor = care.actor(auth);
    List<Map<String,Object>> rows = care.db().queryForList(
      "select u.id,u.display_name as name,s.name as specialty,d.public_bio,d.languages,d.location_label,d.clinic_name,d.city,d.latitude,d.longitude,d.accepting_requests,(u.avatar_file_ref is not null) as has_avatar, "
      + "rs.average as rating_average,rs.total as rating_total "
      + "from app_user u join doctor_profile d on d.user_id=u.id join specialty s on s.id=d.specialty_id "
      + "left join doctor_rating_summary rs on rs.doctor_id=u.id "
      + "where u.organization_id=(select organization_id from app_user where id=?) and u.active=true and d.accepting_requests=true order by u.display_name",actor);
    attachNextAvailable(rows);
    return rows;
  }

  /** Grouped queries (no N+1): soonest OPEN créneau + open count over the next 7 days per doctor. */
  private void attachNextAvailable(List<Map<String,Object>> rows) {
    if (rows.isEmpty()) return;
    String ids = rows.stream().map(r -> String.valueOf(r.get("id"))).distinct().collect(java.util.stream.Collectors.joining(","));
    Map<Long,Object> next = new java.util.HashMap<>();
    care.db().query("select doctor_id,min(date_format(starts_at_utc,'%Y-%m-%dT%TZ')) as next_at from availability_slot where doctor_id in ("+ids+") and state='OPEN' and starts_at_utc>UTC_TIMESTAMP(6) group by doctor_id",
      rs -> { try { next.put(rs.getLong(1),rs.getString(2)); } catch (java.sql.SQLException e) { throw new IllegalStateException(e); } });
    Map<Long,Integer> openWeek = new java.util.HashMap<>();
    care.db().query("select doctor_id,count(*) from availability_slot where doctor_id in ("+ids+") and state='OPEN' and starts_at_utc>UTC_TIMESTAMP(6) and starts_at_utc<UTC_TIMESTAMP(6)+interval 7 day group by doctor_id",
      rs -> { try { openWeek.put(rs.getLong(1),rs.getInt(2)); } catch (java.sql.SQLException e) { throw new IllegalStateException(e); } });
    for (Map<String,Object> row : rows) {
      long id = ((Number) row.get("id")).longValue();
      row.put("next_available",next.get(id));
      row.put("open_week",openWeek.getOrDefault(id,0));
    }
  }

  @Operation(summary = "Doctor details", description = "Full profile, reviews, OPEN slots and next availability. Audited read.")
  @GetMapping("/{id}/details")
  Map<String,Object> details(@PathVariable long id,Authentication auth) {
    long actor = care.actor(auth);
    Map<String,Object> doctor = new LinkedHashMap<>(care.one(
      "select u.id,u.display_name as name,s.name as specialty,d.public_bio,d.languages,d.location_label,d.clinic_name,d.city,d.latitude,d.longitude,d.accepting_requests,(u.avatar_file_ref is not null) as has_avatar, "
      + "rs.average as rating_average,rs.total as rating_total, "
      + "(select min(date_format(s.starts_at_utc,'%Y-%m-%dT%TZ')) from availability_slot s where s.doctor_id=u.id and s.state='OPEN' and s.starts_at_utc>UTC_TIMESTAMP(6)) as next_available, "
      + "(select count(*) from availability_slot s where s.doctor_id=u.id and s.state='OPEN' and s.starts_at_utc>UTC_TIMESTAMP(6) and s.starts_at_utc<UTC_TIMESTAMP(6)+interval 7 day) as open_week "
      + "from app_user u join doctor_profile d on d.user_id=u.id join specialty s on s.id=d.specialty_id "
      + "left join doctor_rating_summary rs on rs.doctor_id=u.id "
      + "where u.id=? and u.organization_id=(select organization_id from app_user where id=?) and u.active=true",id,actor));
    care.audit(actor,"DOCTOR_PROFILE_READ","app_user",id);
    doctor.put("reviews",care.db().queryForList(
      "select stars,author_label,comment,date_format(created_at,'%Y-%m-%dT%TZ') as created_at from doctor_rating_review where doctor_id=? order by created_at desc limit 6",id));
    doctor.put("slots",care.db().queryForList(
      "select id,date_format(starts_at_utc,'%Y-%m-%dT%TZ') as starts_at_utc,date_format(ends_at_utc,'%Y-%m-%dT%TZ') as ends_at_utc from availability_slot "
      + "where doctor_id=? and state='OPEN' and starts_at_utc>UTC_TIMESTAMP(6) order by starts_at_utc limit 60",id));
    return doctor;
  }
}

package ai.aeris.api.controller;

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

@RestController
@RequestMapping("/api/v1/doctors")
@Tag(name = "08 · Care discovery")
public class DirectoryController {
  private final CareRepository care;
  DirectoryController(CareRepository care) { this.care=care; }

  @Operation(summary = "Legacy doctor list", description = "Simple published-doctor projection. Prefer /doctors/me/directory.")
  @GetMapping List<Map<String,Object>> all(Authentication auth) {
    long actor=care.actor(auth);
    return care.db().queryForList("select u.id,u.display_name as name,s.name as specialty,d.public_bio,d.languages,d.location_label from app_user u join doctor_profile d on d.user_id=u.id join specialty s on s.id=d.specialty_id where u.organization_id=(select organization_id from app_user where id=?) and u.active=true and d.accepting_requests=true order by u.display_name",actor);
  }
  @Operation(summary = "Open slots for a doctor", description = "OPEN slots only, next 100, organization-scoped.")
  @GetMapping("/{id}/slots") List<Map<String,Object>> slots(@PathVariable long id,Authentication auth) {
    long actor=care.actor(auth);
    care.one("select u.id from app_user u join doctor_profile d on d.user_id=u.id where u.id=? and u.organization_id=(select organization_id from app_user where id=?) and u.active=true and d.accepting_requests=true",id,actor);
    return care.db().queryForList("select id,starts_at_utc,ends_at_utc,zone_id from availability_slot where doctor_id=? and state='OPEN' and starts_at_utc>UTC_TIMESTAMP(6) order by starts_at_utc limit 100",id);
  }
}

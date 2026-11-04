package ai.aeris.api.controller;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.repository.EvidenceStore;
import ai.aeris.api.dto.ProfileSetupDtos.PublishInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Profile onboarding: completeness checklist per role (admin has none — its
 * account is the base record), publish-to-directory gate for clinicians, and
 * profile picture upload/serve. Setup is skippable: nothing here blocks
 * sign-in; banners nudge until done.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "01 · Authentication & account")
public class ProfileSetupController {
  private static final Map<String,String> PATIENT_FIELDS = Map.of(
    "phone","Phone number","birth_date","Date of birth","emergency_contact_name","Emergency contact name",
    "emergency_contact_phone","Emergency contact phone","city","City");
  private static final Map<String,String> DOCTOR_FIELDS = Map.of(
    "license_number","License number","professional_title","Professional title","public_bio","Public bio",
    "languages","Languages spoken","location_label","Practice location","clinic_name","Clinic name","city","City");
  private final EvidenceStore store;
  private final CareRepository care;
  private final JdbcTemplate db;
  private final long avatarMaxBytes;
  ProfileSetupController(EvidenceStore store, CareRepository care, JdbcTemplate db,
      @Value("${aeris.media.avatar-max-bytes:6291456}") long avatarMaxBytes) {
    this.store = store; this.care = care; this.db = db; this.avatarMaxBytes = avatarMaxBytes;
  }
  @Operation(summary = "Profile completeness", description = "Role-scoped checklist. Doctors also receive the count of active weekly availability rules.")
  @GetMapping("/account/me/completion")
  Map<String,Object> completion(Authentication auth) {
    long actor = care.actor(auth);
    Map<String,Object> row = care.one("select role,(avatar_file_ref is not null) as has_avatar from app_user where id=?",actor);
    String role = (String) row.get("role");
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("role",role);
    out.put("avatar",row.get("has_avatar"));
    List<Map<String,Object>> missing = new ArrayList<>();
    if (role.equals("PATIENT")||role.equals("DOCTOR")) {
      String table = role.equals("PATIENT") ? "patient_profile" : "doctor_profile";
      Map<String,Object> profile = care.one("select p.*,u.phone from "+table+" p join app_user u on u.id=p.user_id where p.user_id=?",actor);
      Map<String,String> fields = role.equals("PATIENT") ? PATIENT_FIELDS : DOCTOR_FIELDS;
      fields.forEach((key,label) -> {
        Object value = profile.get(key);
        if (value==null || String.valueOf(value).isBlank()) missing.add(Map.of("key",key,"label",label));
      });
    }
    out.put("complete",missing.isEmpty());
    out.put("missing",missing);
    if (role.equals("DOCTOR")) {
      Integer rules = db.queryForObject("select count(*) from availability_rule where doctor_id=? and state='ACTIVE'",Integer.class,actor);
      out.put("rules",rules==null?0:rules);
    }
    return out;
  }

  @Operation(summary = "Publish to the patient directory", description = "Doctors only; requires a complete checklist. Audited.")
  @PostMapping("/account/me/publish") @Transactional
  Map<String,Object> publish(@jakarta.validation.Valid @RequestBody PublishInput input,Authentication auth) {
    long doctor = care.actor(auth);
    String role = (String) care.one("select role from app_user where id=?",doctor).get("role");
    if (!role.equals("DOCTOR")) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "Only clinician profiles can be published to the directory");
    if (input.accepting()) {
      Map<String,Object> completion = completion(auth);
      if (!((Boolean) completion.get("complete"))) throw new Conflict("Finish the profile checklist before publishing");
    }
    db.update("update doctor_profile set accepting_requests=? where user_id=?",input.accepting(),doctor);
    care.audit(doctor,input.accepting()?"DOCTOR_DIRECTORY_PUBLISHED":"DOCTOR_DIRECTORY_UNPUBLISHED","app_user",doctor);
    return Map.of("accepting",input.accepting());
  }

  @Operation(summary = "Upload a profile picture", description = "multipart/form-data; JPEG, PNG or WebP up to 8 MB. Replaces the previous file.")
  @PostMapping(value="/account/me/avatar",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @Transactional
  Map<String,Object> avatar(@RequestPart("file") MultipartFile file,Authentication auth) throws IOException {
    long actor = care.actor(auth);
    if (file==null||file.isEmpty()) throw new BadRequest("Attached file is empty");
    if (file.getSize()>avatarMaxBytes) throw new BadRequest("Picture exceeds the size limit (8 MB)");
    String contentType = file.getContentType()==null?"":file.getContentType().toLowerCase(java.util.Locale.ROOT);
    if (!"image/jpeg".equals(contentType)&&!"image/png".equals(contentType)&&!"image/webp".equals(contentType)) throw new BadRequest("Picture must be JPEG, PNG or WebP");
    Map<String,Object> row = care.one("select avatar_file_ref from app_user where id=? for update",actor);
    String previous = (String) row.get("avatar_file_ref");
    String ref = store.saveAvatar(actor,file);
    db.update("update app_user set avatar_file_ref=?,avatar_content_type=? where id=?",ref,contentType,actor);
    if (previous!=null) { Path old = store.resolveAny(previous); if (old!=null&&Files.exists(old)) Files.deleteIfExists(old); }
    care.audit(actor,"AVATAR_UPDATED","app_user",actor);
    return Map.of("avatar",true);
  }

  @Operation(summary = "Remove my profile picture", description = "Deletes the stored file and clears the reference.")
  @DeleteMapping("/account/me/avatar") @Transactional
  void removeAvatar(Authentication auth) throws IOException {
    long actor = care.actor(auth);
    Map<String,Object> row = care.one("select avatar_file_ref from app_user where id=? for update",actor);
    String previous = (String) row.get("avatar_file_ref");
    if (previous!=null) { Path old = store.resolveAny(previous); if (old!=null&&Files.exists(old)) Files.deleteIfExists(old); }
    db.update("update app_user set avatar_file_ref=null,avatar_content_type=null where id=?",actor);
    care.audit(actor,"AVATAR_REMOVED","app_user",actor);
  }

  @Operation(summary = "Read a profile picture", description = "Same organization only; returned inline with the stored content type.")
  @GetMapping("/account/avatar/{userId}")
  ResponseEntity<FileSystemResource> avatar(@PathVariable long userId,Authentication auth) {
    long actor = care.actor(auth);
    Map<String,Object> target = care.one("select organization_id,avatar_file_ref,avatar_content_type from app_user where id=?",userId);
    long actorOrg = care.number(care.one("select organization_id from app_user where id=?",actor),"organization_id");
    if (actorOrg!=care.number(target,"organization_id")) throw new NotFound();
    String ref = (String) target.get("avatar_file_ref");
    Path file = store.resolveAny(ref);
    if (file==null||!Files.exists(file)) throw new NotFound();
    MediaType type;
    try { type = MediaType.parseMediaType((String) target.get("avatar_content_type")); } catch (Exception e) { type = MediaType.APPLICATION_OCTET_STREAM; }
    return ResponseEntity.ok().contentType(type).body(new FileSystemResource(file));
  }
}

package ai.aeris.api.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.security.AuthThrottle;
import ai.aeris.api.dto.AccountDtos.PasswordChange;
import ai.aeris.api.dto.AccountDtos.Profile;
import ai.aeris.api.dto.AuthDtos.Login;
import ai.aeris.api.dto.AuthDtos.Refresh;
import ai.aeris.api.dto.AuthDtos.Register;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;

@RestController
@Tag(name = "01 · Authentication & account")
public class AccountController {
  private final JdbcTemplate db;
  private final CareRepository care;
  private final PasswordEncoder passwords;
  private final JwtEncoder jwt;
  private final AuthThrottle throttle;
  private final boolean publicSignup;
  private final SecureRandom random = new SecureRandom();
  AccountController(JdbcTemplate db,CareRepository care,PasswordEncoder passwords,JwtEncoder jwt,AuthThrottle throttle,@Value("${aeris.auth.public-signup}") boolean publicSignup) {
    this.db=db;this.care=care;this.passwords=passwords;this.jwt=jwt;this.throttle=throttle;this.publicSignup=publicSignup;
  }
  @Operation(summary = "Sign in", description = "Returns a 15-minute access JWT and a single-use refresh token. Per-email throttle: 5 failures lock the account for 15 minutes.")
@SecurityRequirements
  @PostMapping("/api/v1/auth/login")
  Map<String,Object> login(@RequestBody Login body) {
    String email=body.email()==null?"":body.email().trim().toLowerCase();
    throttle.check(email);
    List<Map<String,Object>> rows=db.queryForList("select id,email,display_name,role,password_hash,token_version from app_user where email=? and active=true",email);
    String presented=body.password()==null?"":body.password();
    // Unknown accounts still pay for one BCrypt comparison so response time does not reveal which emails exist.
    String stored=rows.size()==1&&rows.get(0).get("password_hash")!=null?(String)rows.get(0).get("password_hash"):timingDecoy();
    if(!passwords.matches(presented,stored)||rows.size()!=1) {
      throttle.failure(email);
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid credentials");
    }
    throttle.success(email);
    return issue(rows.get(0));
  }

  @Operation(summary = "Register a patient", description = "Public patient self-registration only. Password policy: 12+ characters with upper, lower, digit and symbol.")
@SecurityRequirements
  @PostMapping("/api/v1/auth/register") @Transactional
  Map<String,Object> register(@RequestBody Register body) {
    if(!publicSignup) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Patient registration is disabled");
    String email=body.email()==null?"":body.email().trim().toLowerCase();
    String name=body.displayName()==null?"":body.displayName().trim();
    if(!email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$") || name.length()<2 || name.length()>160 || !strong(body.password())) throw new BadRequest("Valid name, email and a strong password are required");
    java.sql.Date birth=null;
    if(body.birthDate()!=null&&!body.birthDate().isBlank()) {
      try { birth=java.sql.Date.valueOf(body.birthDate()); } catch(Exception e) { throw new BadRequest("Invalid birth date"); }
      if(birth.toLocalDate().isAfter(java.time.LocalDate.now())) throw new BadRequest("Invalid birth date");
    }
    long id=care.insert("insert into app_user(organization_id,email,display_name,role,password_hash) values (1,?,?,?,?)",email,name,"PATIENT",passwords.encode(body.password()));
    db.update("insert into patient_profile(user_id,birth_date,preferred_language) values (?,?,?)",id,birth,"en");
    care.audit(id,"ACCOUNT_REGISTER","app_user",id);
    return issue(care.one("select id,email,display_name,role,token_version from app_user where id=?",id));
  }

  @Operation(summary = "Rotate session", description = "Exchanges a valid refresh token for a new token pair. Reuse of a rotated token revokes the session family.")
@SecurityRequirements
  @PostMapping("/api/v1/auth/refresh") @Transactional(noRollbackFor = ResponseStatusException.class)
  Map<String,Object> refresh(@RequestBody Refresh body) {
    if(body.refreshToken()==null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    var rows=db.queryForList("select s.id,s.user_id from refresh_session s join app_user u on u.id=s.user_id where s.token_hash=? and s.revoked_at is null and s.expires_at>UTC_TIMESTAMP(6) and u.active=true for update",hash(body.refreshToken()));
    if(rows.size()!=1) {
      // A rotated (already revoked) token being presented again signals theft: end every session of that account.
      var reused=db.queryForList("select user_id from refresh_session where token_hash=? and revoked_at is not null",hash(body.refreshToken()));
      if(!reused.isEmpty()) {
        long victim=((Number)reused.get(0).get("user_id")).longValue();
        db.update("update refresh_session set revoked_at=UTC_TIMESTAMP(6) where user_id=? and revoked_at is null",victim);
        db.update("update app_user set token_version=token_version+1 where id=?",victim);
        care.audit(victim,"REFRESH_REUSE_DETECTED","app_user",victim);
      }
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Session expired");
    }
    long session=((Number)rows.get(0).get("id")).longValue(), user=((Number)rows.get(0).get("user_id")).longValue();
    db.update("update refresh_session set revoked_at=UTC_TIMESTAMP(6) where id=?",session);
    return issue(care.one("select id,email,display_name,role,token_version from app_user where id=?",user));
  }

  @Operation(summary = "Sign out", description = "Revokes the current refresh session. Access tokens expire on their own within 15 minutes.")
  @PostMapping("/api/v1/auth/logout")
  void logout(@RequestBody Refresh body) { if(body.refreshToken()!=null) db.update("update refresh_session set revoked_at=UTC_TIMESTAMP(6) where token_hash=?",hash(body.refreshToken())); }

  @Operation(summary = "Current account", description = "Role-scoped profile projection including avatar presence and doctor directory state.")
  @GetMapping("/api/v1/account/me")
  Map<String,Object> me(Authentication auth) {
    long id=care.actor(auth);
    var row=care.one("select u.id,u.email,u.display_name,u.role,u.phone,(u.avatar_file_ref is not null) as has_avatar,p.birth_date,p.preferred_language,p.emergency_contact_name,p.emergency_contact_phone,p.city,d.professional_title,d.license_number,d.accepting_requests,d.clinic_name,d.city as clinic_city,d.public_bio,d.languages,d.location_label,s.name as specialty from app_user u left join patient_profile p on p.user_id=u.id left join doctor_profile d on d.user_id=u.id left join specialty s on s.id=d.specialty_id where u.id=?",id);
    return row;
  }

  @Operation(summary = "Update my profile", description = "Role-scoped fields only (patient contacts vs doctor professional fields). Audited.")
  @PatchMapping("/api/v1/account/me") @Transactional
  Map<String,Object> update(Authentication auth,@RequestBody Profile body) {
    long id=care.actor(auth);
    String name=body.displayName()==null?"":body.displayName().trim();
    if(name.length()<2||name.length()>160) throw new BadRequest("Name must contain 2 to 160 characters");
    db.update("update app_user set display_name=?,phone=? where id=?",name,shortText(body.phone(),40),id);
    String role=(String)care.one("select role from app_user where id=?",id).get("role");
    if("PATIENT".equals(role)) db.update("update patient_profile set preferred_language=?,emergency_contact_name=?,emergency_contact_phone=?,city=? where user_id=?",shortText(body.preferredLanguage(),12),shortText(body.emergencyContactName(),160),shortText(body.emergencyContactPhone(),40),shortText(body.city(),120),id);
    if("DOCTOR".equals(role)) db.update("update doctor_profile set public_bio=?,languages=?,location_label=?,professional_title=?,license_number=?,clinic_name=?,city=? where user_id=?",shortText(body.publicBio(),1000),shortText(body.languages(),240),shortText(body.locationLabel(),160),shortText(body.professionalTitle(),120),shortText(body.licenseNumber(),80),shortText(body.clinicName(),160),shortText(body.city(),120),id);
    care.audit(id,"PROFILE_UPDATE","app_user",id);
    return me(auth);
  }

  @Operation(summary = "Change password", description = "Requires the current password; increments token_version so every existing session is signed out.")
  @PostMapping("/api/v1/account/password") @Transactional
  void password(Authentication auth,@RequestBody PasswordChange body) {
    long id=care.actor(auth);
    String current=(String)care.one("select password_hash from app_user where id=?",id).get("password_hash");
    if(current==null||!passwords.matches(body.currentPassword()==null?"":body.currentPassword(),current)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Current password is incorrect");
    if(!strong(body.newPassword())) throw new BadRequest("Use at least 12 characters with upper and lower case, a number and a symbol");
    db.update("update app_user set password_hash=?,token_version=token_version+1 where id=?",passwords.encode(body.newPassword()),id);
    db.update("update refresh_session set revoked_at=UTC_TIMESTAMP(6) where user_id=? and revoked_at is null",id);
    care.audit(id,"PASSWORD_CHANGE","app_user",id);
  }

  private Map<String,Object> issue(Map<String,Object> user) {
    long id=((Number)user.get("id")).longValue();
    Instant now=Instant.now();
    var claims=JwtClaimsSet.builder().issuer("aeris-api").subject(String.valueOf(id)).issuedAt(now).expiresAt(now.plus(15,ChronoUnit.MINUTES)).claim("email",user.get("email")).claim("role",user.get("role")).claim("ver",((Number)user.get("token_version")).longValue()).build();
    String access=jwt.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
    byte[] bytes=new byte[48];random.nextBytes(bytes);
    String refresh=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    db.update("insert into refresh_session(user_id,token_hash,expires_at) values (?,?,?)",id,hash(refresh),java.sql.Timestamp.from(now.plus(30,ChronoUnit.DAYS)));
    return Map.of("accessToken",access,"refreshToken",refresh,"expiresIn",900,"user",Map.of("id",id,"email",user.get("email"),"displayName",user.get("display_name"),"role",user.get("role")));
  }
  private volatile String decoyHash;
  private String timingDecoy() {
    String value=decoyHash;
    if(value==null){value=passwords.encode("aeris-timing-decoy-"+random.nextInt());decoyHash=value;}
    return value;
  }
  private String hash(String value) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
    catch(Exception e) { throw new IllegalStateException(e); }
  }
  private boolean strong(String value) { return value!=null&&value.length()>=12&&value.length()<=128&&value.matches(".*[A-Z].*")&&value.matches(".*[a-z].*")&&value.matches(".*[0-9].*")&&value.matches(".*[^A-Za-z0-9].*"); }
  private String shortText(String value,int max) { if(value==null)return null;String text=value.trim();if(text.length()>max)throw new BadRequest("Field is too long");return text.isEmpty()?null:text; }
}

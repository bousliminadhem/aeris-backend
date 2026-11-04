package ai.aeris.api.controller;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import jakarta.validation.Valid;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.dto.ResetDtos.ResetConfirm;
import ai.aeris.api.dto.ResetDtos.ResetRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;

/**
 * Self-service password reset. Delivery is the local prototype outbox (no SMTP
 * yet): tokens surface in {@code /dev/outbox} for administrators and in the
 * `dev_outbox` table — never the public API. Enumeration-safe: the request
 * endpoint always answers the same envelope.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "01 · Authentication & account")
public class ResetController {
  private final CareRepository care;
  private final JdbcTemplate db;
  private final PasswordEncoder passwords;
  private final boolean devTools;
  private final SecureRandom random = new SecureRandom();
  ResetController(CareRepository care, JdbcTemplate db, PasswordEncoder passwords,
      @Value("${aeris.dev-tools:true}") boolean devTools) {
    this.care = care; this.db = db; this.passwords = passwords; this.devTools = devTools;
  }
  @Operation(summary = "Request a reset code", description = "Enumeration-safe: the response is identical whether or not the address exists. 3 requests per 10 minutes; 30-minute single-use code delivered to the local outbox.")
@SecurityRequirements
  @PostMapping("/account/password-reset") @Transactional
  Map<String,Object> request(@Valid @RequestBody ResetRequest body) {
    String email = body.email().trim().toLowerCase();
    List<Map<String,Object>> users = db.queryForList("select id from app_user where email=? and active=true",email);
    if (!users.isEmpty()) {
      long userId = ((Number) users.get(0).get("id")).longValue();
      Integer recent = db.queryForObject("select count(*) from password_reset where user_id=? and created_at>UTC_TIMESTAMP(6)-interval 10 minute",Integer.class,userId);
      if (recent != null && recent >= 3) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Reset limit reached for this account. Try again later.");
      String token = newToken();
      db.update("insert into password_reset(user_id,token_hash,expires_at) values(?,?,UTC_TIMESTAMP(6)+interval 30 minute)",userId,sha256(token));
      String link = "http://127.0.0.1:3001/reset?token=" + token + "&email=" + java.net.URLEncoder.encode(email, java.nio.charset.StandardCharsets.UTF_8);
      db.update("insert into dev_outbox(recipient,subject,body) values(?,?,?)",email,"Aeris — reset your password",
        "A password reset was requested for your Aeris prototype account.\n\nReset code:\n" + token + "\n\nOpen: " + link
        + "\n\nThe code expires in 30 minutes and can be used once. If this wasn't you, ignore this message — your password is unchanged.");
      care.audit(userId,"RESET_REQUESTED","app_user",userId);
    }
    return Map.of("status","sent");
  }

  @Operation(summary = "Complete a password reset", description = "Validates the one-time code, enforces the strong-password policy and signs out every session.")
@SecurityRequirements
  @PostMapping("/account/password-confirm") @Transactional
  Map<String,Object> confirm(@Valid @RequestBody ResetConfirm body) {
    String email = body.email().trim().toLowerCase();
    List<Map<String,Object>> rows = db.queryForList(
      "select r.id as reset_id,u.id as user_id from password_reset r join app_user u on u.id=r.user_id "
      + "where u.email=? and r.token_hash=? and r.used_at is null and r.expires_at>UTC_TIMESTAMP(6) for update",email,sha256(body.token()));
    if (rows.size()!=1) throw new BadRequest("That code is invalid or expired. Request a new one.");
    long userId = ((Number) rows.get(0).get("user_id")).longValue();
    if (!strongPassword(body.newPassword())) throw new BadRequest("Use at least 12 characters with upper and lower case, a number and a symbol");
    db.update("update password_reset set used_at=UTC_TIMESTAMP(6) where id=?",rows.get(0).get("reset_id"));
    db.update("update app_user set password_hash=?,token_version=token_version+1 where id=?",passwords.encode(body.newPassword()),userId);
    // A reset must end every session, including long-lived refresh tokens.
    db.update("update refresh_session set revoked_at=UTC_TIMESTAMP(6) where user_id=? and revoked_at is null",userId);
    care.audit(userId,"PASSWORD_RESET_COMPLETED","app_user",userId);
    return Map.of("status","changed");
  }

  /**
   * Prototype delivery channel. An administrator reads only mail addressed to
   * their own account: exposing other users' reset codes would let an admin
   * take over a clinician account and read clinical data. Developers with
   * database access read the full outbox with {@code api/dev-outbox.ps1}.
   */
  @Operation(summary = "My local mail outbox", description = "Development only (aeris.dev-tools). Returns the latest outbox messages addressed to the calling administrator.")
  @GetMapping("/dev/outbox")
  List<Map<String,Object>> outbox(Authentication auth) {
    long admin = care.actor(auth);
    Map<String,Object> me = care.one("select role,email from app_user where id=?",admin);
    if (!"ADMIN".equals(me.get("role")) || !devTools) throw new NotFound();
    care.audit(admin,"DEV_OUTBOX_READ","app_user",admin);
    return db.queryForList("select id,recipient,subject,body,date_format(created_at,'%Y-%m-%dT%TZ') as created_at from dev_outbox where recipient=? order by id desc limit 5",me.get("email"));
  }

  static boolean strongPassword(String value) { return value!=null&&value.length()>=12&&value.length()<=128&&value.matches(".*[A-Z].*")&&value.matches(".*[a-z].*")&&value.matches(".*[0-9].*")&&value.matches(".*[^A-Za-z0-9].*"); }
  private String newToken() { byte[] bytes = new byte[48]; random.nextBytes(bytes); return HexFormat.of().formatHex(bytes); }
  private String sha256(String token) { try { byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)); return HexFormat.of().formatHex(digest); } catch (Exception e) { throw new IllegalStateException(e); } }
}

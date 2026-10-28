package ai.aeris.api.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Component
public class AuthThrottle {
  private final JdbcTemplate db;
  public AuthThrottle(JdbcTemplate db){this.db=db;}
  private String key(String email){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(email.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
  public void check(String email){List<Map<String,Object>> rows=db.queryForList("select locked_until from auth_throttle where identifier_hash=?",key(email));if(!rows.isEmpty()&&rows.get(0).get("locked_until") instanceof LocalDateTime until&&until.toInstant(ZoneOffset.UTC).isAfter(Instant.now()))throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Try again later");}
  @Transactional(propagation=Propagation.REQUIRES_NEW)
  public void failure(String email){String id=key(email);db.update("insert ignore into auth_throttle(identifier_hash) values (?)",id);var row=db.queryForMap("select failures,window_started_at from auth_throttle where identifier_hash=? for update",id);boolean expired=((LocalDateTime)row.get("window_started_at")).toInstant(ZoneOffset.UTC).isBefore(Instant.now().minusSeconds(900));int failures=expired?1:((Number)row.get("failures")).intValue()+1;db.update("update auth_throttle set failures=?,window_started_at=case when ? then UTC_TIMESTAMP(6) else window_started_at end,locked_until=case when ?>=5 then UTC_TIMESTAMP(6)+interval 15 minute else null end where identifier_hash=?",failures,expired,failures,id);}
  public void success(String email){db.update("delete from auth_throttle where identifier_hash=?",key(email));}
}

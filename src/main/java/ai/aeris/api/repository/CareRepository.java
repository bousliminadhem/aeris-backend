package ai.aeris.api.repository;

import java.util.List;
import java.util.Map;
import java.sql.PreparedStatement;
import java.sql.Statement;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import static ai.aeris.api.common.ApiErrors.*;

@Component
public class CareRepository {
  private final JdbcTemplate db;
  public CareRepository(JdbcTemplate db) { this.db = db; }
  public JdbcTemplate db() { return db; }
  public long actor(Authentication auth) {
    List<Long> ids = db.query("select id from app_user where email=? and active=true", (rs,n)->rs.getLong(1), auth.getName());
    if (ids.isEmpty()) throw new NotFound();
    return ids.get(0);
  }
  public Map<String,Object> one(String sql, Object... args) {
    List<Map<String,Object>> rows = db.queryForList(sql,args);
    if (rows.isEmpty()) throw new NotFound();
    return rows.get(0);
  }
  public long number(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
  public long insert(String sql, Object... args) {
    GeneratedKeyHolder key = new GeneratedKeyHolder();
    db.update(connection -> { PreparedStatement statement=connection.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS); for(int i=0;i<args.length;i++) statement.setObject(i+1,args[i]); return statement; },key);
    if(key.getKey()==null) throw new IllegalStateException("Missing generated ID");
    return key.getKey().longValue();
  }
  public void audit(long actor, String action, String subject, long id) {
    db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id) select organization_id,?,?,?,? from app_user where id=?", actor, action, subject, id, actor);
  }
  /** Backend-owned notification, created inside the owning transaction. Calm copy only. */
  public void notify(long recipient, String kind, String title, String body) {
    db.update("insert into notification(organization_id,recipient_id,kind,title,body) select organization_id,?,?,?,? from app_user where id=?", recipient, kind, title, (body==null||body.isBlank())?null:body.trim(), recipient);
  }
  public void event(long encounter, long actor, String type, String label, String details) {
    db.update("insert into encounter_event(encounter_id,organization_id,actor_id,event_type,label,details_json) select id,organization_id,?,?,?,? from encounter where id=?",
      actor==0?null:actor, type, (label==null||label.isBlank())?null:label.trim(), (details==null||details.isBlank())?null:details, encounter);
  }
  public Map<String,Object> assignedEncounter(long encounter, long doctor) {
    return one("select e.id,e.organization_id,e.patient_id,e.doctor_id,e.appointment_id,e.visit_type,e.status,e.chief_complaint,e.plan_text,e.follow_up_at,e.occurred_at,e.version,u.display_name as patient_name,p.birth_date from encounter e join app_user u on u.id=e.patient_id join patient_profile p on p.user_id=e.patient_id where e.id=? and e.doctor_id=?", encounter, doctor);
  }
  /**
   * Assigned encounter that still accepts clinical changes. A CLOSED encounter is
   * read-only until the clinician moves it back to REVIEWING.
   */
  public Map<String,Object> writableEncounter(long encounter, long doctor) {
    Map<String,Object> row = assignedEncounter(encounter, doctor);
    if ("CLOSED".equals(row.get("status"))) throw new ai.aeris.api.common.ApiErrors.Conflict("This encounter is closed. Reopen it to add or change information.");
    return row;
  }
}

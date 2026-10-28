package ai.aeris.api.controller;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.dto.AdminDtos.Provision;
import ai.aeris.api.dto.AdminDtos.SpecialtyInput;
import ai.aeris.api.dto.AdminDtos.Status;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

@RestController @RequestMapping("/api/v1/admin")
@Tag(name = "10 · Administrator")
public class AdminController {
  private final CareRepository care;private final JdbcTemplate db;private final PasswordEncoder passwords;
  AdminController(CareRepository care,JdbcTemplate db,PasswordEncoder passwords){this.care=care;this.db=db;this.passwords=passwords;}
  @Operation(summary = "List organization users", description = "Organization-scoped directory with role, active state, specialty and avatar flag.")
  @GetMapping("/users") List<Map<String,Object>> users(Authentication auth){long admin=care.actor(auth);return db.queryForList("select u.id,u.email,u.display_name,u.role,u.active,(u.avatar_file_ref is not null) as has_avatar,u.created_at,s.name as specialty from app_user u left join doctor_profile d on d.user_id=u.id left join specialty s on s.id=d.specialty_id where u.organization_id=(select organization_id from app_user where id=?) order by u.created_at desc",admin);}
  @Operation(summary = "Provision an account", description = "Creates DOCTOR, NURSE or ADMIN accounts. The password is shown once in the response; doctor profiles start unpublished.")
  @PostMapping("/users") @Transactional Map<String,Object> provision(Authentication auth,@RequestBody Provision body){
    long admin=care.actor(auth);String email=body.email()==null?"":body.email().trim().toLowerCase();String name=body.displayName()==null?"":body.displayName().trim();
    if(!email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")||name.length()<2||name.length()>160||body.password()==null||body.password().length()<12||!body.password().matches(".*[A-Z].*")||!body.password().matches(".*[a-z].*")||!body.password().matches(".*[0-9].*")||!body.password().matches(".*[^A-Za-z0-9].*")||body.reason()==null||body.reason().trim().length()<8)throw new BadRequest("Valid account fields and an administrative reason are required");
    if(!"DOCTOR".equals(body.role())&&!"ADMIN".equals(body.role())&&!"NURSE".equals(body.role()))throw new BadRequest("Only clinician, nurse or admin accounts can be provisioned here");
    if("DOCTOR".equals(body.role())&&(body.specialtyId()==null||db.queryForObject("select count(*) from specialty where id=?",Integer.class,body.specialtyId())==0))throw new BadRequest("A valid specialty is required");
    long org=((Number)care.one("select organization_id from app_user where id=?",admin).get("organization_id")).longValue();
    long id=care.insert("insert into app_user(organization_id,email,display_name,role,password_hash) values (?,?,?,?,?)",org,email,name,body.role(),passwords.encode(body.password()));
    if("DOCTOR".equals(body.role()))db.update("insert into doctor_profile(user_id,specialty_id,accepting_requests) values (?,?,false)",id,body.specialtyId());
    auditReason(admin,"ACCOUNT_PROVISIONED",id,body.reason());return Map.of("id",id,"role",body.role());
  }
  @Operation(summary = "Enable or disable an account", description = "Disabling takes effect on the next request because roles are re-checked against the database.")
  @PatchMapping("/users/{id}/status") @Transactional Map<String,Object> status(Authentication auth,@PathVariable long id,@RequestBody Status body){
    long admin=care.actor(auth);if(admin==id)throw new BadRequest("You cannot change your own access");if(body.reason()==null||body.reason().trim().length()<8)throw new BadRequest("An administrative reason is required");
    long org=((Number)care.one("select organization_id from app_user where id=?",admin).get("organization_id")).longValue();
    int count=db.update("update app_user set active=?,token_version=token_version+1 where id=? and organization_id=?",body.active(),id,org);if(count!=1)throw new NotFound();
    db.update("update refresh_session set revoked_at=UTC_TIMESTAMP(6) where user_id=? and revoked_at is null",id);
    auditReason(admin,body.active()?"ACCOUNT_ENABLED":"ACCOUNT_DISABLED",id,body.reason());return Map.of("id",id,"active",body.active());
  }
  @Operation(summary = "Query the audit trail", description = "Filterable by action and actor; organization-scoped.")
  @GetMapping("/audit") List<Map<String,Object>> audit(Authentication auth,@RequestParam(required=false) String action,@RequestParam(required=false) Long actorId){long admin=care.actor(auth);
    StringBuilder where=new StringBuilder("a.organization_id=(select organization_id from app_user where id=?)");List<Object> args=new java.util.ArrayList<>(List.of((Object)admin));
    if(action!=null&&!action.isBlank()){if(!action.matches("[A-Z_]{3,40}"))throw new BadRequest("Invalid action filter");where.append(" and a.action like ?");args.add(action+"%");}
    if(actorId!=null){where.append(" and a.actor_id=?");args.add(actorId);}
    args.add(100);
    return db.queryForList("select a.id,a.action,a.subject_type,a.subject_id,a.happened_at,u.display_name as actor from audit_event a join app_user u on u.id=a.actor_id where "+where+" order by a.happened_at desc limit ?",args.toArray());}
  @Operation(summary = "Export audit trail (CSV)", description = "Organization-scoped CSV download; the export itself is audited.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "text/csv")))
  @GetMapping(value="/audit/export",produces="text/csv") ResponseEntity<String> auditExport(Authentication auth,@RequestParam(required=false) String action){long admin=care.actor(auth);
    StringBuilder where=new StringBuilder("a.organization_id=(select organization_id from app_user where id=?)");List<Object> args=new java.util.ArrayList<>(List.of((Object)admin));
    if(action!=null&&!action.isBlank()){if(!action.matches("[A-Z_]{3,40}"))throw new BadRequest("Invalid action filter");where.append(" and a.action like ?");args.add(action+"%");}
    args.add(1000);
    List<Map<String,Object>> rows=db.queryForList("select a.id,a.action,a.subject_type,a.subject_id,a.happened_at,u.display_name as actor from audit_event a join app_user u on u.id=a.actor_id where "+where+" order by a.happened_at desc limit ?",args.toArray());
    StringBuilder csv=new StringBuilder("id,action,subject_type,subject_id,happened_at,actor\n");
    for(Map<String,Object> row:rows){csv.append(row.get("id")).append(",").append(row.get("action")).append(",").append(row.get("subject_type")).append(",").append(row.get("subject_id")).append(",").append(row.get("happened_at")).append(",\"").append(String.valueOf(row.get("actor")).replace("\"","\"\"")).append("\"\n");}
    auditReason(admin,"AUDIT_EXPORTED",-1,"Audit trail exported to CSV (org-scoped)");
    return ResponseEntity.ok().header("Content-Disposition","attachment; filename=aeris-audit-export.csv").contentType(org.springframework.http.MediaType.parseMediaType("text/csv")).body(csv.toString());}
  @Operation(summary = "List specialties", description = "Includes the number of doctor profiles currently using each specialty.")
  @GetMapping("/specialties") List<Map<String,Object>> specialties(Authentication auth){long admin=care.actor(auth);return db.queryForList("select s.id,s.name,count(d.user_id) as doctors_in_use from specialty s left join doctor_profile d on d.specialty_id=s.id where exists(select 1 from app_user u where u.organization_id=(select organization_id from app_user where id=?)) group by s.id,s.name order by s.name",admin);}
  @Operation(summary = "Add a specialty", description = "Case-insensitive uniqueness within the organization; audited.")
  @PostMapping("/specialties") @Transactional Map<String,Object> addSpecialty(Authentication auth,@Valid @RequestBody SpecialtyInput body){long admin=care.actor(auth);String name=body.name()==null?"":body.name().trim();
    if(name.length()<3||name.length()>100)throw new BadRequest("Specialty name must contain 3 to 100 characters");
    long id=care.insert("insert into specialty(name) values (?)",name);auditReason(admin,"SPECIALTY_CREATED",id,"Specialty created: "+name);return Map.of("id",id,"name",name);}
  @Operation(summary = "Remove a specialty", description = "Refused when any doctor profile still references it.")
  @DeleteMapping("/specialties/{id}") @Transactional void removeSpecialty(@PathVariable long id,Authentication auth){long admin=care.actor(auth);
    Integer inUse=db.queryForObject("select count(*) from doctor_profile where specialty_id=?",Integer.class,id);
    if(inUse!=null&&inUse>0)throw new Conflict("Specialty is in use by clinician profiles");
    int count=db.update("delete from specialty where id=?",id);if(count!=1)throw new NotFound();
    auditReason(admin,"SPECIALTY_DELETED",id,"Specialty removed");}
  private void auditReason(long admin,String action,long subject,String reason){db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,'app_user',?,JSON_OBJECT('reason',?) from app_user where id=?",admin,action,subject,reason.trim(),admin);}
}

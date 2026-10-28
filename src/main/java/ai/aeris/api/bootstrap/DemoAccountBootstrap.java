package ai.aeris.api.bootstrap;

import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class DemoAccountBootstrap implements CommandLineRunner {
  private final JdbcTemplate db;
  private final PasswordEncoder encoder;
  private final String doctor,patient,admin,nurse;
  public DemoAccountBootstrap(JdbcTemplate db,PasswordEncoder encoder,@Value("${aeris.demo.doctor-password}") String doctor,@Value("${aeris.demo.patient-password}") String patient,@Value("${aeris.demo.admin-password}") String admin,@Value("${aeris.demo.nurse-password:}") String nurse) {
    this.db=db;this.encoder=encoder;this.doctor=doctor;this.patient=patient;this.admin=admin;
    // Demo-only fallback: the seeded nurse reuses the clinician password unless a dedicated one is configured.
    this.nurse=(nurse==null||nurse.isBlank())?doctor:nurse;
  }
  @Override public void run(String... args) {
    for(var item:Map.of("doctor@aeris.test",doctor,"moreau@aeris.test",doctor,"haddad@aeris.test",doctor,"patient@aeris.test",patient,"admin@aeris.test",admin,"nurse@aeris.test",nurse).entrySet()) {
      if(item.getValue()!=null&&!item.getValue().isBlank()) db.update("update app_user set password_hash=? where email=? and password_hash is null",encoder.encode(item.getValue()),item.getKey());
    }
  }
}

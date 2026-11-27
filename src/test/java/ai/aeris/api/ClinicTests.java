package ai.aeris.api;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import ai.aeris.api.service.NurseAccessService;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Clinic layout, admissions, nurse rounds/handoff, outpatient check-in and the patient's stay,
 * end to end on the seeded demo layout (V21). Each test uses its own new QA patient so the demo
 * patients' stays are never touched; stays end with a discharge and beds are put back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@EnabledIfEnvironmentVariable(named = "AERIS_DOCTOR_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "AERIS_ADMIN_PASSWORD", matches = ".+")
@SuppressWarnings({"rawtypes", "unchecked"})
class ClinicTests {
  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;
  @Autowired NurseAccessService access;
  private long patient;
  private String patientEmail;
  private String patientName;
  private static final String PASSWORD = "Qa-Clinic-Pass-2026!";

  @BeforeEach void newPatient() {
    String tag = UUID.randomUUID().toString().substring(0, 8);
    patientEmail = "qa-clinic-" + tag + "@aeris.test";
    patientName = "QA Clinic Patient " + tag;
    ResponseEntity<Map> r = rest.postForEntity("/api/v1/auth/register",
      Map.of("email", patientEmail, "password", PASSWORD, "displayName", patientName, "birthDate", "1970-03-02"), Map.class);
    assertTrue(r.getStatusCode().is2xxSuccessful(), String.valueOf(r.getBody()));
    patient = jdbc.queryForObject("select id from app_user where email=?", Long.class, patientEmail);
    jdbc.update("insert ignore into doctor_patient_assignment(doctor_id,patient_id) select id,? from app_user where email='doctor@aeris.test'", patient);
  }

  // ---------------- helpers ----------------
  private HttpHeaders bearer(String token) {
    HttpHeaders h = new HttpHeaders();
    h.set("Authorization", "Bearer " + token);
    h.setContentType(MediaType.APPLICATION_JSON);
    return h;
  }
  private String login(String email, String password) {
    ResponseEntity<Map> r = rest.postForEntity("/api/v1/auth/login", Map.of("email", email, "password", password), Map.class);
    assertEquals(HttpStatus.OK, r.getStatusCode(), "login " + email);
    return (String) r.getBody().get("accessToken");
  }
  private String doctor() { return login("doctor@aeris.test", System.getenv("AERIS_DOCTOR_PASSWORD")); }
  private String admin() { return login("admin@aeris.test", System.getenv("AERIS_ADMIN_PASSWORD")); }
  private String nurse() {
    String pw = System.getenv("AERIS_NURSE_PASSWORD");
    return login("nurse@aeris.test", pw == null || pw.isBlank() ? System.getenv("AERIS_DOCTOR_PASSWORD") : pw);
  }
  private ResponseEntity<Map> call(HttpMethod method, String path, String token, Object body) {
    return rest.exchange(path, method, new HttpEntity<>(body, bearer(token)), Map.class);
  }
  private ResponseEntity<List> list(String path, String token) {
    return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(bearer(token)), List.class);
  }
  private long encounter(String token) {
    ResponseEntity<Map> r = call(HttpMethod.POST, "/api/v1/doctor/me/encounters", token,
      Map.of("patientId", patient, "chiefComplaint", "QA clinic — synthetic", "visitType", "EMERGENCY"));
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    return ((Number) r.getBody().get("id")).longValue();
  }
  /** First free bed of a unit kind, from the doctor's free-beds list. */
  private long[] freeBed(String doctor, String kind) {
    for (Object o : list("/api/v1/doctor/me/beds/available", doctor).getBody()) {
      Map u = (Map) o;
      if (kind.equals(u.get("kind")) && !((List) u.get("beds")).isEmpty())
        return new long[]{((Number) u.get("unitId")).longValue(), ((Number) ((Map) ((List) u.get("beds")).get(0)).get("id")).longValue()};
    }
    fail("no free " + kind + " bed in the demo layout");
    return null;
  }
  private String bedStatus(long bed) { return jdbc.queryForObject("select status from bed where id=?", String.class, bed); }
  private long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }

  // ---------------- tests ----------------
  @Test void admitTransferDischargeKeepsBedsAndHistoryConsistent() {
    String doctor = doctor(), nurse = nurse();
    long enc = encounter(doctor);
    long[] icu = freeBed(doctor, "ICU");
    long nurseId = jdbc.queryForObject("select id from app_user where email='nurse@aeris.test'", Long.class);
    long notesBefore = count("select count(*) from notification where recipient_id=? and kind='PATIENT_ADMITTED'", nurseId);

    ResponseEntity<Map> r = call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + enc + "/admit", doctor,
      Map.of("unitId", icu[0], "bedId", icu[1], "reason", "QA sepsis watch"));
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    long admission = ((Number) r.getBody().get("admissionId")).longValue();
    assertEquals("OCCUPIED", bedStatus(icu[1]));
    assertEquals("INPATIENT", jdbc.queryForObject("select visit_type from encounter where id=?", String.class, enc));
    assertEquals(1, count("select count(*) from nurse_patient_assignment where nurse_id=? and patient_id=?", nurseId, patient), "ICU nurses get access");
    assertEquals(notesBefore + 1, count("select count(*) from notification where recipient_id=? and kind='PATIENT_ADMITTED'", nurseId));

    // one stay at a time, one patient per bed
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + encounter(doctor) + "/admit", doctor,
      Map.of("unitId", icu[0], "bedId", icu[1], "reason", "again")).getStatusCode());

    // the ward board names the doctor's own patient; the nurse's view has the band only (no probability field)
    assertTrue(String.valueOf(call(HttpMethod.GET, "/api/v1/doctor/me/ward", doctor, null).getBody()).contains(patientName));
    Map nurseWard = call(HttpMethod.GET, "/api/v1/nurse/me/ward", nurse, null).getBody();
    assertTrue(String.valueOf(nurseWard).contains(patientName));
    assertFalse(String.valueOf(nurseWard).contains("calibratedRisk"));
    assertTrue(String.valueOf(call(HttpMethod.GET, "/api/v1/nurse/me/handoff?hours=12", nurse, null).getBody()).contains(patientName));

    long[] ward = freeBed(doctor, "WARD");
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/doctor/me/admissions/" + admission + "/transfer", doctor,
      Map.of("bedId", ward[1], "reason", "Stepped down")).getStatusCode());
    assertEquals("CLEANING", bedStatus(icu[1]));
    assertEquals("OCCUPIED", bedStatus(ward[1]));
    Map stay = (Map) call(HttpMethod.GET, "/api/v1/doctor/me/encounters/" + enc + "/admission", doctor, null).getBody().get("admission");
    assertEquals(2, ((List) stay.get("bedHistory")).size());
    assertEquals(4, ((Number) stay.get("observationHours")).intValue(), "the ward's default round interval applies after a unit change");

    // the patient sees where they are, never a risk
    Map mine = call(HttpMethod.GET, "/api/v1/patient/me/stay", login(patientEmail, PASSWORD), null).getBody();
    assertNotNull(mine.get("current"));
    assertFalse(String.valueOf(mine).toLowerCase().contains("risk"));
    assertFalse(String.valueOf(mine).contains("QA sepsis watch"), "the admission reason is unreleased clinician text");

    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/doctor/me/admissions/" + admission + "/discharge", doctor, Map.of("note", "QA done")).getStatusCode());
    assertEquals("CLEANING", bedStatus(ward[1]));
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.POST, "/api/v1/doctor/me/admissions/" + admission + "/discharge", doctor, Map.of()).getStatusCode());

    // nurses put cleaned beds back
    for (long bed : new long[]{icu[1], ward[1]}) {
      assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/nurse/me/beds/" + bed + "/ready", nurse, null).getStatusCode());
      assertEquals("AVAILABLE", bedStatus(bed));
    }
  }

  @Test void outpatientCheckInOpensAnEncounterInTheRoom() {
    String nurse = nurse();
    long doctorId = jdbc.queryForObject("select id from app_user where email='doctor@aeris.test'", Long.class);
    Instant start = Instant.now().truncatedTo(ChronoUnit.MINUTES);
    // keep the slot inside today (UTC) whatever time the test runs
    if (!start.truncatedTo(ChronoUnit.DAYS).equals(start.plus(20, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.DAYS))) start = start.minus(30, ChronoUnit.MINUTES);
    jdbc.update("insert into availability_slot(doctor_id,starts_at_utc,ends_at_utc,zone_id,state) values(?,?,?,'UTC','RESERVED')",
      doctorId, java.sql.Timestamp.from(start), java.sql.Timestamp.from(start.plus(20, ChronoUnit.MINUTES)));
    long slot = jdbc.queryForObject("select max(id) from availability_slot where doctor_id=?", Long.class, doctorId);
    jdbc.update("insert into appointment(organization_id,patient_id,doctor_id,slot_id,status,reason) values(1,?,?,?,'CONFIRMED','QA cough for two weeks')", patient, doctorId, slot);
    long appt = jdbc.queryForObject("select id from appointment where slot_id=?", Long.class, slot);

    Map arrivals = call(HttpMethod.GET, "/api/v1/nurse/me/arrivals", nurse, null).getBody();
    assertEquals(true, arrivals.get("covers"));
    assertTrue(String.valueOf(arrivals.get("appointments")).contains(patientName));
    long room = ((Number) ((Map) ((List) arrivals.get("rooms")).get(0)).get("id")).longValue();

    ResponseEntity<Map> r = call(HttpMethod.POST, "/api/v1/nurse/me/appointments/" + appt + "/check-in", nurse, Map.of("roomId", room));
    assertEquals(HttpStatus.OK, r.getStatusCode(), String.valueOf(r.getBody()));
    long enc = ((Number) r.getBody().get("encounterId")).longValue();
    Map row = jdbc.queryForMap("select visit_type,room_id,checked_in_at from encounter where id=?", enc);
    assertEquals("OUTPATIENT", row.get("visit_type"));
    assertEquals(room, ((Number) row.get("room_id")).longValue());
    assertNotNull(row.get("checked_in_at"));
    assertEquals(1, count("select count(*) from notification where recipient_id=? and kind='PATIENT_CHECKED_IN' and body like ?", doctorId, patientName + " %"));
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.POST, "/api/v1/nurse/me/appointments/" + appt + "/check-in", nurse, Map.of("roomId", room)).getStatusCode());
    assertNotNull(call(HttpMethod.GET, "/api/v1/patient/me/stay", login(patientEmail, PASSWORD), null).getBody().get("visit"));
    long nurseId = jdbc.queryForObject("select id from app_user where email='nurse@aeris.test'", Long.class);
    assertEquals("CHECK_IN", jdbc.queryForObject("select source from nurse_patient_assignment where nurse_id=? and patient_id=?", String.class, nurseId, patient),
      "check-in gives the nurse visit-scoped access, not a standing assignment");
    assertEquals(HttpStatus.OK, call(HttpMethod.GET, "/api/v1/nurse/me/encounters/" + enc, nurse, null).getStatusCode());

    // close the visit and the appointment so the demo arrivals list and rooms are left as they were
    jdbc.update("update encounter set status='CLOSED' where id=?", enc);
    jdbc.update("update appointment set status='COMPLETED' where id=?", appt);

    // once the visit is over, nothing justifies the nurse's access any more
    assertTrue(access.revokeStale(0) >= 1);
    assertEquals(0, count("select count(*) from nurse_patient_assignment where nurse_id=? and patient_id=?", nurseId, patient));
    assertEquals(HttpStatus.NOT_FOUND, call(HttpMethod.GET, "/api/v1/nurse/me/encounters/" + enc, nurse, null).getStatusCode());
    assertEquals(1, count("select count(*) from audit_event where action='NURSE_ACCESS_REVOKED' and subject_id=?", patient));
  }

  @Test void nurseAccessFromAUnitEndsWithTheUnit() {
    String doctor = doctor(), nurse = nurse(), admin = admin();
    long nurseId = jdbc.queryForObject("select id from app_user where email='nurse@aeris.test'", Long.class);
    long enc = encounter(doctor);
    long[] icu = freeBed(doctor, "ICU");
    long admission = ((Number) call(HttpMethod.POST, "/api/v1/doctor/me/encounters/" + enc + "/admit", doctor,
      Map.of("unitId", icu[0], "bedId", icu[1], "reason", "QA access")).getBody().get("admissionId")).longValue();
    assertEquals("UNIT", jdbc.queryForObject("select source from nurse_patient_assignment where nurse_id=? and patient_id=?", String.class, nurseId, patient));
    assertEquals(HttpStatus.OK, call(HttpMethod.GET, "/api/v1/nurse/me/encounters/" + enc, nurse, null).getStatusCode());

    // taken off the unit: the access that came from it ends at once; put back: it returns
    try {
      assertEquals(HttpStatus.OK, call(HttpMethod.DELETE, "/api/v1/admin/facility/units/" + icu[0] + "/nurses/" + nurseId, admin, null).getStatusCode());
      assertEquals(HttpStatus.NOT_FOUND, call(HttpMethod.GET, "/api/v1/nurse/me/encounters/" + enc, nurse, null).getStatusCode());
    } finally {
      assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/admin/facility/units/" + icu[0] + "/nurses", admin, Map.of("nurseId", nurseId)).getStatusCode());
    }
    assertEquals(HttpStatus.OK, call(HttpMethod.GET, "/api/v1/nurse/me/encounters/" + enc, nurse, null).getStatusCode());

    // discharged: the outgoing shift keeps access for the grace period, then it ends
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/doctor/me/admissions/" + admission + "/discharge", doctor, Map.of()).getStatusCode());
    assertEquals(HttpStatus.OK, call(HttpMethod.GET, "/api/v1/nurse/me/encounters/" + enc, nurse, null).getStatusCode());
    jdbc.update("update bed_assignment set to_at=UTC_TIMESTAMP(6)-interval ? hour where admission_id=?", NurseAccessService.GRACE_HOURS + 1, admission);
    access.revokeStale(0);
    assertEquals(HttpStatus.NOT_FOUND, call(HttpMethod.GET, "/api/v1/nurse/me/encounters/" + enc, nurse, null).getStatusCode());
    assertTrue(count("select count(*) from audit_event where action='NURSE_ACCESS_REVOKED' and subject_id=?", patient) >= 2);

    // standing assignments are never touched
    jdbc.update("insert into nurse_patient_assignment(nurse_id,patient_id) values(?,?)", nurseId, patient);
    access.revokeStale(0);
    assertEquals(1, count("select count(*) from nurse_patient_assignment where nurse_id=? and patient_id=? and source is null", nurseId, patient));
    jdbc.update("delete from nurse_patient_assignment where nurse_id=? and patient_id=?", nurseId, patient);

    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/nurse/me/beds/" + icu[1] + "/ready", nurse, null).getStatusCode());
  }

  @Test void adminBuildsTheLayoutButNeverSeesWhoIsInABed() {
    String admin = admin();
    String code = "QA" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    ResponseEntity<Map> unit = call(HttpMethod.POST, "/api/v1/admin/facility/units", admin, Map.of("code", code, "name", "QA unit", "kind", "WARD"));
    assertEquals(HttpStatus.OK, unit.getStatusCode(), String.valueOf(unit.getBody()));
    long unitId = ((Number) unit.getBody().get("id")).longValue();
    assertEquals(HttpStatus.CONFLICT, call(HttpMethod.POST, "/api/v1/admin/facility/units", admin, Map.of("code", code, "name", "dup", "kind", "WARD")).getStatusCode());
    assertEquals(HttpStatus.BAD_REQUEST, call(HttpMethod.POST, "/api/v1/admin/facility/units", admin, Map.of("code", code + "X", "name", "bad", "kind", "SPA")).getStatusCode());
    ResponseEntity<Map> room = call(HttpMethod.POST, "/api/v1/admin/facility/units/" + unitId + "/rooms", admin, Map.of("code", "301", "kind", "WARD", "beds", 3));
    assertEquals(3, ((Number) room.getBody().get("beds")).intValue());
    long nurseId = jdbc.queryForObject("select id from app_user where email='nurse@aeris.test'", Long.class);
    assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/admin/facility/units/" + unitId + "/nurses", admin, Map.of("nurseId", nurseId)).getStatusCode());

    Map layout = call(HttpMethod.GET, "/api/v1/admin/facility", admin, null).getBody();
    assertTrue(String.valueOf(layout).contains(code));
    assertFalse(String.valueOf(layout).contains("patientName"), "admins see occupancy only");
    assertEquals(HttpStatus.FORBIDDEN, call(HttpMethod.GET, "/api/v1/admin/facility", doctor(), null).getStatusCode());

    assertEquals(HttpStatus.OK, call(HttpMethod.DELETE, "/api/v1/admin/facility/units/" + unitId + "/nurses/" + nurseId, admin, null).getStatusCode());
    assertEquals(HttpStatus.OK, call(HttpMethod.PATCH, "/api/v1/admin/facility/units/" + unitId, admin, Map.of("active", false)).getStatusCode());
    assertTrue(String.valueOf(call(HttpMethod.GET, "/api/v1/admin/facility", admin, null).getBody().get("inactiveUnits")).contains(code));
    // the QA unit never held a patient: remove it entirely so the demo layout stays clean
    jdbc.update("delete b from bed b join room r on r.id=b.room_id where r.unit_id=?", unitId);
    jdbc.update("delete from room where unit_id=?", unitId);
    jdbc.update("delete from care_unit where id=?", unitId);
  }
}

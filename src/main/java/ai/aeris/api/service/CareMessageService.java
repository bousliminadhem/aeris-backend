package ai.aeris.api.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ai.aeris.api.common.Json;
import ai.aeris.api.dto.CareMessageDtos.Attachment;
import ai.aeris.api.repository.CareRepository;
import static ai.aeris.api.common.ApiErrors.*;

/**
 * Asynchronous care-team messages between a patient and an assigned doctor.
 *
 * <p>Rules: a thread exists only between a patient and a doctor who is currently
 * assigned to them; anything else is a non-disclosing 404. Messages are
 * append-only. An attachment is copied into the message as a frozen snapshot at
 * send time, so the doctor reads exactly what the patient saw, even if the
 * source changes later. Every mutation is audited and notifies the other party.
 */
@Service
public class CareMessageService {
  private static final String THREAD_COLUMNS = "t.id,t.subject,t.status,t.encounter_id,t.patient_id,t.doctor_id,"
    + "date_format(t.created_at,'%Y-%m-%dT%TZ') as created_at,date_format(t.last_message_at,'%Y-%m-%dT%TZ') as last_message_at,"
    + "pu.display_name as patient_name,du.display_name as doctor_name,"
    + "(select m.body from care_message m where m.thread_id=t.id order by m.id desc limit 1) as last_message,"
    + "(select m.sender_role from care_message m where m.thread_id=t.id order by m.id desc limit 1) as last_sender_role";
  private static final String THREAD_FROM = " from care_thread t join app_user pu on pu.id=t.patient_id join app_user du on du.id=t.doctor_id"
    + " join doctor_patient_assignment a on a.doctor_id=t.doctor_id and a.patient_id=t.patient_id";

  private final CareRepository care;
  public CareMessageService(CareRepository care) { this.care = care; }

  // ---------------- reads ----------------

  public List<Map<String,Object>> patientThreads(long patient) {
    return care.db().queryForList("select " + THREAD_COLUMNS
      + ",(select count(*) from care_message m where m.thread_id=t.id and m.sender_role='DOCTOR' and m.read_at is null) as unread"
      + THREAD_FROM + " where t.patient_id=? order by t.last_message_at desc limit 100", patient);
  }

  public List<Map<String,Object>> doctorThreads(long doctor, String status) {
    boolean filter = status != null && (status.equals("OPEN") || status.equals("CLOSED"));
    String sql = "select " + THREAD_COLUMNS
      + ",(select count(*) from care_message m where m.thread_id=t.id and m.sender_role='PATIENT' and m.read_at is null) as unread"
      + THREAD_FROM + " where t.doctor_id=?" + (filter ? " and t.status=?" : "") + " order by t.last_message_at desc limit 100";
    return filter ? care.db().queryForList(sql, doctor, status) : care.db().queryForList(sql, doctor);
  }

  /** Opens a thread as the patient and marks the doctor's messages read. */
  @Transactional
  public Map<String,Object> patientThread(long patient, long threadId) {
    Map<String,Object> thread = care.one("select " + THREAD_COLUMNS + THREAD_FROM + " where t.id=? and t.patient_id=?", threadId, patient);
    care.db().update("update care_message set read_at=UTC_TIMESTAMP(6) where thread_id=? and sender_role='DOCTOR' and read_at is null", threadId);
    return withMessages(thread);
  }

  /** Opens a thread as the doctor and marks the patient's messages read. Reading clinical correspondence is audited. */
  @Transactional
  public Map<String,Object> doctorThread(long doctor, long threadId) {
    Map<String,Object> thread = care.one("select " + THREAD_COLUMNS + THREAD_FROM + " where t.id=? and t.doctor_id=?", threadId, doctor);
    care.db().update("update care_message set read_at=UTC_TIMESTAMP(6) where thread_id=? and sender_role='PATIENT' and read_at is null", threadId);
    care.audit(doctor, "CARE_THREAD_READ", "care_thread", threadId);
    return withMessages(thread);
  }

  // ---------------- writes ----------------

  @Transactional
  public Map<String,Object> startAsPatient(long patient, long doctor, String subject, String body, Attachment attachment) {
    care.one("select a.doctor_id from doctor_patient_assignment a join app_user u on u.id=a.doctor_id and u.active=true where a.doctor_id=? and a.patient_id=?", doctor, patient);
    long thread = care.insert("insert into care_thread(organization_id,patient_id,doctor_id,subject,created_by) select organization_id,?,?,?,? from app_user where id=?",
      patient, doctor, subject.trim(), patient, patient);
    care.audit(patient, "CARE_THREAD_OPENED", "care_thread", thread);
    append(thread, patient, "PATIENT", body, attachment, patient, doctor);
    return Map.of("id", thread);
  }

  @Transactional
  public Map<String,Object> startAsDoctor(long doctor, long patient, String subject, String body, Long encounterId) {
    care.one("select a.patient_id from doctor_patient_assignment a where a.doctor_id=? and a.patient_id=?", doctor, patient);
    if (encounterId != null) care.one("select id from encounter where id=? and doctor_id=? and patient_id=?", encounterId, doctor, patient);
    long thread = care.insert("insert into care_thread(organization_id,patient_id,doctor_id,encounter_id,subject,created_by) select organization_id,?,?,?,?,? from app_user where id=?",
      patient, doctor, encounterId, subject.trim(), doctor, doctor);
    care.audit(doctor, "CARE_THREAD_OPENED", "care_thread", thread);
    append(thread, doctor, "DOCTOR", body, null, patient, doctor);
    return Map.of("id", thread);
  }

  @Transactional
  public Map<String,Object> replyAsPatient(long patient, long threadId, String body, Attachment attachment) {
    Map<String,Object> thread = care.one("select t.id,t.status,t.doctor_id" + THREAD_FROM + " where t.id=? and t.patient_id=? for update", threadId, patient);
    if ("CLOSED".equals(thread.get("status"))) throw new Conflict("This conversation was closed by your care team. Start a new one if you need to.");
    return append(threadId, patient, "PATIENT", body, attachment, patient, care.number(thread, "doctor_id"));
  }

  @Transactional
  public Map<String,Object> replyAsDoctor(long doctor, long threadId, String body) {
    Map<String,Object> thread = care.one("select t.id,t.status,t.patient_id" + THREAD_FROM + " where t.id=? and t.doctor_id=? for update", threadId, doctor);
    if ("CLOSED".equals(thread.get("status"))) throw new Conflict("Reopen this conversation before replying.");
    return append(threadId, doctor, "DOCTOR", body, null, care.number(thread, "patient_id"), doctor);
  }

  @Transactional
  public Map<String,Object> setStatus(long doctor, long threadId, String status) {
    care.one("select t.id" + THREAD_FROM + " where t.id=? and t.doctor_id=? for update", threadId, doctor);
    care.db().update("update care_thread set status=?,version=version+1 where id=?", status, threadId);
    care.audit(doctor, "CARE_THREAD_" + status, "care_thread", threadId);
    return Map.of("id", threadId, "status", status);
  }

  // ---------------- internals ----------------

  private Map<String,Object> append(long thread, long sender, String role, String body, Attachment attachment, long patient, long doctor) {
    String text = body.trim();
    if (text.isEmpty()) throw new BadRequest("Write a message first");
    String kind = null; Long ref = null; String snapshot = null;
    if (attachment != null) {
      if (!"PATIENT".equals(role)) throw new BadRequest("Only patients attach shared items");
      kind = attachment.kind();
      ref = attachment.ref();
      snapshot = Json.write(snapshot(patient, kind, ref));
    }
    long id = care.insert("insert into care_message(thread_id,sender_id,sender_role,body,attachment_kind,attachment_ref,attachment_json) values(?,?,?,?,?,?,?)",
      thread, sender, role, text, kind, ref, snapshot);
    care.db().update("update care_thread set last_message_at=UTC_TIMESTAMP(6) where id=?", thread);
    care.audit(sender, kind == null ? "CARE_MESSAGE_SENT" : "CARE_MESSAGE_SHARED_" + kind, "care_message", id);
    long recipient = "PATIENT".equals(role) ? doctor : patient;
    care.notify(recipient, "MESSAGE_RECEIVED", "PATIENT".equals(role) ? "New message from a patient" : "New message from your care team",
      kind == null ? "Open Messages to read and reply." : "A shared item is attached. Open Messages to review it.");
    return Map.of("id", id, "threadId", thread);
  }

  /** Copies the shared source into the message, after checking that the patient owns it. */
  private Map<String,Object> snapshot(long patient, String kind, Long ref) {
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("kind", kind);
    switch (kind) {
      case "ASSISTANT_ANSWER" -> {
        if (ref == null) throw new BadRequest("Choose the answer to share");
        Map<String,Object> answer = care.one("select m.id,m.session_id,m.content,m.citations_json,m.model_version,m.prompt_version,date_format(m.created_at,'%Y-%m-%dT%TZ') as created_at "
          + "from chat_message m join chat_session s on s.id=m.session_id where m.id=? and m.sender='ASSISTANT' and s.user_id=? and s.persona='PATIENT'", ref, patient);
        List<Map<String,Object>> question = care.db().queryForList("select content from chat_message where session_id=? and sender='USER' order by id limit 1", answer.get("session_id"));
        out.put("question", question.isEmpty() ? null : question.get(0).get("content"));
        out.put("answer", answer.get("content"));
        out.put("citations", answer.get("citations_json") == null ? null : Json.read(String.valueOf(answer.get("citations_json"))));
        out.put("model", answer.get("model_version"));
        out.put("promptVersion", answer.get("prompt_version"));
        out.put("answeredAt", answer.get("created_at"));
        out.put("provenance", "AI companion answer generated from the patient's released record. Not reviewed by a clinician.");
      }
      case "SYMPTOM_REPORT" -> {
        if (ref == null) throw new BadRequest("Choose the report to share");
        Map<String,Object> report = care.one("select id,report_json,rule_version,date_format(created_at,'%Y-%m-%dT%TZ') as created_at from patient_report where id=? and patient_id=?", ref, patient);
        out.put("reportId", report.get("id"));
        out.put("report", Json.read(String.valueOf(report.get("report_json"))));
        out.put("ruleVersion", report.get("rule_version"));
        out.put("createdAt", report.get("created_at"));
        out.put("provenance", "Educational rule-based symptom guide (" + report.get("rule_version") + "). Not a diagnosis.");
      }
      case "VITALS_SNAPSHOT" -> {
        out.put("readings", care.db().queryForList("select type,numeric_value,unit,device_note,date_format(recorded_at,'%Y-%m-%dT%TZ') as recorded_at from patient_vitals_entry where patient_id=? order by recorded_at desc limit 20", patient));
        out.put("provenance", "Home readings entered by the patient.");
      }
      default -> throw new BadRequest("Unsupported attachment");
    }
    return out;
  }

  private Map<String,Object> withMessages(Map<String,Object> thread) {
    Map<String,Object> out = new LinkedHashMap<>(thread);
    List<Map<String,Object>> messages = care.db().queryForList("select m.id,m.sender_role,u.display_name as sender_name,m.body,m.attachment_kind,m.attachment_json,"
      + "date_format(m.created_at,'%Y-%m-%dT%TZ') as created_at,date_format(m.read_at,'%Y-%m-%dT%TZ') as read_at from care_message m join app_user u on u.id=m.sender_id where m.thread_id=? order by m.id", thread.get("id"));
    for (Map<String,Object> m : messages) {
      Object raw = m.remove("attachment_json");
      m.put("attachment", raw == null ? null : Json.read(String.valueOf(raw)));
    }
    out.put("messages", messages);
    return out;
  }
}

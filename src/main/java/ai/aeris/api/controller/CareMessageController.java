package ai.aeris.api.controller;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import ai.aeris.api.dto.CareMessageDtos.DoctorThreadInput;
import ai.aeris.api.dto.CareMessageDtos.MessageInput;
import ai.aeris.api.dto.CareMessageDtos.PatientThreadInput;
import ai.aeris.api.dto.CareMessageDtos.ThreadStatusInput;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.CareMessageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Care-team messages. Patients write to a currently assigned doctor and may
 * attach a frozen snapshot of a companion answer, a symptom-guide report or
 * their recent home readings. No automated replies: every answer is written
 * by a clinician. Out-of-scope threads return a non-disclosing 404.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "16 · Care-team messages")
public class CareMessageController {
  private final CareRepository care;
  private final CareMessageService messages;
  CareMessageController(CareRepository care, CareMessageService messages) { this.care = care; this.messages = messages; }

  @Operation(summary = "My conversations", description = "Threads with my assigned doctors, newest first, with unread counts.")
  @GetMapping("/patient/me/threads")
  List<Map<String,Object>> patientThreads(Authentication auth) { return messages.patientThreads(care.actor(auth)); }

  @Operation(summary = "Start a conversation", description = "Doctor must currently be assigned to me. Optional attachment: ASSISTANT_ANSWER (ref = companion message id), SYMPTOM_REPORT (ref = report id) or VITALS_SNAPSHOT.")
  @PostMapping("/patient/me/threads")
  Map<String,Object> patientStart(@Valid @RequestBody PatientThreadInput input, Authentication auth) {
    return messages.startAsPatient(care.actor(auth), input.doctorId(), input.subject(), input.body(), input.attachment());
  }

  @Operation(summary = "Read a conversation", description = "Marks my care team's messages as read.")
  @GetMapping("/patient/me/threads/{id}")
  Map<String,Object> patientThread(@PathVariable long id, Authentication auth) { return messages.patientThread(care.actor(auth), id); }

  @Operation(summary = "Reply in a conversation", description = "Refused (409) when the care team closed the conversation.")
  @PostMapping("/patient/me/threads/{id}/messages")
  Map<String,Object> patientReply(@PathVariable long id, @Valid @RequestBody MessageInput input, Authentication auth) {
    return messages.replyAsPatient(care.actor(auth), id, input.body(), input.attachment());
  }

  @Operation(summary = "Patient conversations inbox", description = "Threads with my assigned patients. Optional status=OPEN|CLOSED.")
  @GetMapping("/doctor/me/threads")
  List<Map<String,Object>> doctorThreads(@RequestParam(required = false) String status, Authentication auth) {
    return messages.doctorThreads(care.actor(auth), status);
  }

  @Operation(summary = "Message a patient", description = "Patient must be assigned to me; optional encounter link.")
  @PostMapping("/doctor/me/threads")
  Map<String,Object> doctorStart(@Valid @RequestBody DoctorThreadInput input, Authentication auth) {
    return messages.startAsDoctor(care.actor(auth), input.patientId(), input.subject(), input.body(), input.encounterId());
  }

  @Operation(summary = "Read a patient conversation", description = "Includes frozen attachments with their provenance. Audited.")
  @GetMapping("/doctor/me/threads/{id}")
  Map<String,Object> doctorThread(@PathVariable long id, Authentication auth) { return messages.doctorThread(care.actor(auth), id); }

  @Operation(summary = "Reply to a patient", description = "Clinician-written reply; the patient is notified.")
  @PostMapping("/doctor/me/threads/{id}/messages")
  Map<String,Object> doctorReply(@PathVariable long id, @Valid @RequestBody MessageInput input, Authentication auth) {
    return messages.replyAsDoctor(care.actor(auth), id, input.body());
  }

  @Operation(summary = "Close or reopen a conversation", description = "Closed conversations accept no new patient messages.")
  @PatchMapping("/doctor/me/threads/{id}")
  Map<String,Object> doctorStatus(@PathVariable long id, @Valid @RequestBody ThreadStatusInput input, Authentication auth) {
    return messages.setStatus(care.actor(auth), id, input.status());
  }
}

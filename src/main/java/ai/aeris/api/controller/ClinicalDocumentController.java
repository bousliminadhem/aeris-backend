package ai.aeris.api.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.fasterxml.jackson.databind.ObjectMapper;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.common.Json;
import ai.aeris.api.dto.DocumentDtos.LetterDraftInput;
import ai.aeris.api.dto.DocumentDtos.LetterInput;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.GroundedContext;
import ai.aeris.api.service.LlmService;
import ai.aeris.api.service.PdfService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Clinical documents a clinic hands out: the visit fiche, the prescription,
 * the patient's own health summary and clinician letters (referral, care
 * handoff, attendance certificate).
 *
 * PDFs render stored records only. The assistant can draft a visit explainer
 * or a letter, but a draft is returned to the clinician and never stored or
 * shown to a patient: it reaches a document only after the clinician edits and
 * submits it as their own text. Patients get released content only.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "06 · Doctor — patients & documents")
public class ClinicalDocumentController {
  private final CareRepository care;
  private final PdfService pdf;
  private final GroundedContext grounded;
  private final LlmService llm;
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String FOOTER = "Aeris is a research prototype using synthetic demonstration records. It is not clinically validated and not for real patient care.";
  ClinicalDocumentController(CareRepository care, PdfService pdf, GroundedContext grounded, LlmService llm) {
    this.care = care; this.pdf = pdf; this.grounded = grounded; this.llm = llm;
  }

  // ————— Visit fiche —————

  @Operation(summary = "My visit fiche (PDF)", description = "The released visit explainer with the diagnoses and prescriptions shared for that visit. Own records only.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/patient/me/records/{releaseId}/visit.pdf")
  ResponseEntity<byte[]> myVisitPdf(@PathVariable long releaseId, Authentication auth) {
    long patient = care.actor(auth);
    Map<String,Object> release = care.one(RELEASE_SQL + "where r.id=? and e.patient_id=?", releaseId, patient);
    care.audit(patient, "VISIT_PDF_EXPORTED_SELF", "patient_release", releaseId);
    return visitPdf(release);
  }

  @Operation(summary = "Visit fiche (PDF, doctor)", description = "Exactly what the patient received for this encounter. 409 until the visit summary is shared.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/doctor/me/encounters/{id}/visit.pdf")
  ResponseEntity<byte[]> visitPdfForDoctor(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    List<Map<String,Object>> rows = care.db().queryForList(RELEASE_SQL + "where e.id=? and e.doctor_id=?", id, doctor);
    if (rows.isEmpty()) throw new Conflict("Share the visit summary with the patient first; the visit fiche is what they receive.");
    care.audit(doctor, "VISIT_PDF_EXPORTED", "patient_release", care.number(rows.get(0), "release_id"));
    return visitPdf(rows.get(0));
  }

  private static final String RELEASE_SQL =
    "select r.id as release_id,e.id as encounter_id,r.summary_text,r.findings_text,r.next_steps_text,r.warning_signs_text,"
    + "date_format(r.released_at,'%Y-%m-%dT%TZ') as released_at,date_format(e.occurred_at,'%Y-%m-%dT%TZ') as visit_at,e.visit_type,e.chief_complaint,"
    + "date_format(e.follow_up_at,'%Y-%m-%dT%TZ') as follow_up_at,u.display_name as patient_name,date_format(p.birth_date,'%Y-%m-%d') as birth_date,"
    + "c.display_name as clinician,d.professional_title,d.location_label "
    + "from patient_release r join encounter e on e.id=r.encounter_id join app_user u on u.id=e.patient_id left join patient_profile p on p.user_id=e.patient_id "
    + "join app_user c on c.id=r.released_by left join doctor_profile d on d.user_id=r.released_by ";

  private ResponseEntity<byte[]> visitPdf(Map<String,Object> release) {
    long encounterId = care.number(release, "encounter_id");
    List<Map<String,Object>> diagnoses = care.db().queryForList(
      "select description,code_system,code from diagnosis where encounter_id=? and status='CONFIRMED' and released_at is not null order by created_at", encounterId);
    List<Map<String,Object>> items = care.db().queryForList(
      "select i.item_name,i.dose_text,i.route_text,i.frequency_text,i.duration_text,i.instructions from prescription p join prescription_item i on i.prescription_id=p.id "
      + "where p.encounter_id=? and p.status='SIGNED' and p.released_at is not null order by p.signed_at,i.id", encounterId);

    StringBuilder body = new StringBuilder();
    body.append(kv("Patient", release.get("patient_name"))).append(kv("Date of birth", release.get("birth_date")))
      .append(kv("Visit", when(release.get("visit_at")) + " · " + label(release.get("visit_type"))))
      .append(kv("Clinician", clinicianLine(release))).append(kv("Reason for visit", release.get("chief_complaint")))
      .append(kv("Shared", when(release.get("released_at"))));
    body.append("<h2>Summary</h2>").append(paragraphs(release.get("summary_text")));
    section(body, "What we found", release.get("findings_text"));
    if (!diagnoses.isEmpty()) {
      body.append("<h2>Diagnoses shared with you</h2><ul>");
      for (Map<String,Object> d : diagnoses) body.append("<li><b>").append(PdfService.esc((String) d.get("description"))).append("</b>")
        .append(d.get("code") == null ? "" : " <span style=\"color:#6f8a80\">· " + PdfService.esc((String) d.get("code_system")) + " " + PdfService.esc((String) d.get("code")) + "</span>").append("</li>");
      body.append("</ul>");
    }
    if (!items.isEmpty()) body.append("<h2>Medicines prescribed</h2>").append(itemsTable(items));
    section(body, "What happens next", release.get("next_steps_text"));
    if (release.get("follow_up_at") != null) body.append("<div class=\"callout\"><b>Follow-up:</b> ").append(when(release.get("follow_up_at"))).append("</div>");
    if (blank(release.get("warning_signs_text"))) {
      body.append("<div class=\"callout warn\"><b>Seek care urgently</b> if your breathing gets much worse, your lips turn bluish, or you feel confused or very drowsy. Call your local emergency number.</div>");
    } else {
      body.append("<div class=\"callout warn\"><b>Seek care urgently if:</b><br/>").append(PdfService.esc((String) release.get("warning_signs_text")).replace("\n", "<br/>")).append("</div>");
    }
    String html = pdf.shell("Visit fiche — " + release.get("patient_name"),
      PdfService.esc("Visit of " + when(release.get("visit_at")) + " · " + release.get("clinician") + " · " + stamp()),
      body.toString(), FOOTER + " Written by your care team; contact them for any medical decision.");
    return pdfResponse(html, "aeris-visit-" + encounterId + ".pdf");
  }

  // ————— Prescription —————

  @Operation(summary = "Prescription (PDF, doctor)", description = "Signed prescription on an assigned encounter. 409 for drafts and voided prescriptions.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/doctor/me/prescriptions/{id}/prescription.pdf")
  ResponseEntity<byte[]> prescriptionPdfForDoctor(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> rx = care.one(PRESCRIPTION_SQL + "where p.id=? and e.doctor_id=?", id, doctor);
    if (!"SIGNED".equals(rx.get("status"))) throw new Conflict("Only a signed prescription can be printed.");
    care.audit(doctor, "PRESCRIPTION_PDF_EXPORTED", "prescription", id);
    return prescriptionPdf(rx);
  }

  @Operation(summary = "My prescription (PDF)", description = "Signed prescriptions shared with the caller only.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/patient/me/prescriptions/{id}/prescription.pdf")
  ResponseEntity<byte[]> myPrescriptionPdf(@PathVariable long id, Authentication auth) {
    long patient = care.actor(auth);
    Map<String,Object> rx = care.one(PRESCRIPTION_SQL + "where p.id=? and e.patient_id=? and p.status='SIGNED' and p.released_at is not null", id, patient);
    care.audit(patient, "PRESCRIPTION_PDF_EXPORTED_SELF", "prescription", id);
    return prescriptionPdf(rx);
  }

  private static final String PRESCRIPTION_SQL =
    "select p.id,p.encounter_id,p.status,date_format(p.signed_at,'%Y-%m-%dT%TZ') as signed_at,u.display_name as patient_name,date_format(pp.birth_date,'%Y-%m-%d') as birth_date,"
    + "c.display_name as clinician,d.professional_title,d.license_number,d.location_label "
    + "from prescription p join encounter e on e.id=p.encounter_id join app_user u on u.id=e.patient_id left join patient_profile pp on pp.user_id=e.patient_id "
    + "join app_user c on c.id=p.author_id left join doctor_profile d on d.user_id=p.author_id ";

  private ResponseEntity<byte[]> prescriptionPdf(Map<String,Object> rx) {
    long id = care.number(rx, "id");
    List<Map<String,Object>> items = care.db().queryForList(
      "select item_name,dose_text,route_text,frequency_text,duration_text,instructions from prescription_item where prescription_id=? order by id", id);
    StringBuilder body = new StringBuilder();
    body.append(kv("Prescriber", clinicianLine(rx))).append(kv("Licence", rx.get("license_number"))).append(kv("Practice", rx.get("location_label")))
      .append(kv("Patient", rx.get("patient_name"))).append(kv("Date of birth", rx.get("birth_date"))).append(kv("Prescription", "RX-" + String.format("%05d", id)));
    body.append("<h2>Medicines</h2>").append(itemsTable(items));
    body.append("<div class=\"sig\">Signed electronically by <b>").append(PdfService.esc((String) rx.get("clinician"))).append("</b> on <b>")
      .append(when(rx.get("signed_at"))).append("</b> · encounter #").append(rx.get("encounter_id")).append("</div>");
    body.append("<div class=\"callout warn\"><b>Not valid for dispensing.</b> This document comes from a research prototype with synthetic data. A pharmacy needs a prescription issued through a regulated system.</div>");
    String html = pdf.shell("Prescription — " + rx.get("patient_name"),
      PdfService.esc(rx.get("clinician") + " · signed " + when(rx.get("signed_at")) + " · " + stamp()), body.toString(), FOOTER);
    return pdfResponse(html, "aeris-prescription-" + id + ".pdf");
  }

  // ————— Patient health summary —————

  @Operation(summary = "My health summary (PDF)", description = "The caller's own profile, care team, background, shared diagnoses and prescriptions, visits, appointments and home readings. Released content only.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/patient/me/health-summary.pdf")
  ResponseEntity<byte[]> healthSummaryPdf(Authentication auth) {
    long patient = care.actor(auth);
    Map<String,Object> me = care.one(
      "select u.display_name,u.phone,date_format(p.birth_date,'%Y-%m-%d') as birth_date,p.preferred_language,p.emergency_contact_name,p.emergency_contact_phone "
      + "from app_user u left join patient_profile p on p.user_id=u.id where u.id=?", patient);
    care.audit(patient, "HEALTH_SUMMARY_PDF_EXPORTED", "app_user", patient);
    List<Map<String,Object>> team = care.db().queryForList(
      "select u.display_name,s.name as specialty,d.location_label from doctor_patient_assignment a join app_user u on u.id=a.doctor_id join doctor_profile d on d.user_id=u.id "
      + "left join specialty s on s.id=d.specialty_id where a.patient_id=? and u.active=true order by u.display_name", patient);
    List<Map<String,Object>> background = care.db().queryForList(
      "select category,label,detail from patient_context_entry where patient_id=? and status<>'RETRACTED' order by category,recorded_at desc", patient);
    List<Map<String,Object>> diagnoses = care.db().queryForList(
      "select d.description,d.code_system,d.code,date_format(d.released_at,'%Y-%m-%dT%TZ') as released_at from diagnosis d join encounter e on e.id=d.encounter_id "
      + "where e.patient_id=? and d.status='CONFIRMED' and d.released_at is not null order by d.released_at desc", patient);
    List<Map<String,Object>> medicines = care.db().queryForList(
      "select i.item_name,i.dose_text,i.route_text,i.frequency_text,i.duration_text,i.instructions from prescription p join prescription_item i on i.prescription_id=p.id "
      + "join encounter e on e.id=p.encounter_id where e.patient_id=? and p.status='SIGNED' and p.released_at is not null order by p.signed_at desc limit 20", patient);
    List<Map<String,Object>> visits = care.db().queryForList(
      "select date_format(e.occurred_at,'%Y-%m-%dT%TZ') as visit_at,u.display_name as clinician,r.summary_text from patient_release r join encounter e on e.id=r.encounter_id "
      + "join app_user u on u.id=r.released_by where e.patient_id=? order by e.occurred_at desc limit 8", patient);
    List<Map<String,Object>> appointments = care.db().queryForList(
      "select date_format(s.starts_at_utc,'%Y-%m-%dT%TZ') as starts_at,a.status,u.display_name as clinician from appointment a join availability_slot s on s.id=a.slot_id "
      + "join app_user u on u.id=a.doctor_id where a.patient_id=? and a.status in ('REQUESTED','CONFIRMED','RESCHEDULE_PROPOSED') and s.starts_at_utc>UTC_TIMESTAMP() order by s.starts_at_utc limit 6", patient);
    List<Map<String,Object>> readings = care.db().queryForList(
      "select v.type,v.unit,count(*) as n,min(v.numeric_value) as low,max(v.numeric_value) as high,"
      + "(select x.numeric_value from patient_vitals_entry x where x.patient_id=v.patient_id and x.type=v.type order by x.recorded_at desc limit 1) as latest,"
      + "date_format(max(v.recorded_at),'%Y-%m-%dT%TZ') as latest_at from patient_vitals_entry v "
      + "where v.patient_id=? and v.recorded_at>UTC_TIMESTAMP() - interval 30 day group by v.patient_id,v.type,v.unit order by v.type", patient);

    StringBuilder body = new StringBuilder();
    body.append(kv("Name", me.get("display_name"))).append(kv("Date of birth", me.get("birth_date"))).append(kv("Phone", me.get("phone")))
      .append(kv("Language", me.get("preferred_language"))).append(kv("Emergency contact", me.get("emergency_contact_name"))).append(kv("Emergency phone", me.get("emergency_contact_phone")));
    body.append("<h2>Care team</h2>");
    if (team.isEmpty()) body.append(empty("No clinician is assigned yet."));
    else { body.append("<table><tr><th>Clinician</th><th>Specialty</th><th>Location</th></tr>");
      for (Map<String,Object> t : team) body.append(row(t.get("display_name"), t.get("specialty"), t.get("location_label")));
      body.append("</table>"); }
    body.append("<h2>Background</h2>");
    if (background.isEmpty()) body.append(empty("No allergies, conditions or medicines recorded."));
    else { body.append("<table><tr><th>Category</th><th>Entry</th><th>Detail</th></tr>");
      for (Map<String,Object> b : background) body.append(row(label(b.get("category")), b.get("label"), b.get("detail")));
      body.append("</table>"); }
    body.append("<h2>Diagnoses shared with you</h2>");
    if (diagnoses.isEmpty()) body.append(empty("Your care team has not shared a diagnosis."));
    else { body.append("<table><tr><th>Diagnosis</th><th>Code</th><th>Shared</th></tr>");
      for (Map<String,Object> d : diagnoses) body.append(row(d.get("description"), d.get("code") == null ? null : d.get("code_system") + " " + d.get("code"), PdfService.iso(d.get("released_at"))));
      body.append("</table>"); }
    body.append("<h2>Medicines prescribed to you</h2>");
    body.append(medicines.isEmpty() ? empty("No prescriptions have been shared with you.") : itemsTable(medicines));
    body.append("<h2>Recent visits</h2>");
    if (visits.isEmpty()) body.append(empty("No visit summaries have been shared yet."));
    for (Map<String,Object> v : visits) body.append("<h3>").append(when(v.get("visit_at"))).append(" · ").append(PdfService.esc((String) v.get("clinician"))).append("</h3>").append(paragraphs(v.get("summary_text")));
    body.append("<h2>Upcoming appointments</h2>");
    if (appointments.isEmpty()) body.append(empty("No upcoming appointments."));
    else { body.append("<table><tr><th>When</th><th>Clinician</th><th>Status</th></tr>");
      for (Map<String,Object> a : appointments) body.append(row(when(a.get("starts_at")), a.get("clinician"), label(a.get("status"))));
      body.append("</table>"); }
    body.append("<h2>Home readings · last 30 days</h2>");
    if (readings.isEmpty()) body.append(empty("No home readings in the last 30 days."));
    else { body.append("<table><tr><th>Reading</th><th>Latest</th><th>Range</th><th>Count</th><th>Last entered</th></tr>");
      for (Map<String,Object> r : readings) body.append(row(label(r.get("type")), r.get("latest") + " " + r.get("unit"), r.get("low") + " – " + r.get("high") + " " + r.get("unit"), r.get("n"), when(r.get("latest_at"))));
      body.append("</table><p class=\"footer-note\">Readings you entered at home. They are not checked by a clinician unless you share them.</p>"); }
    String html = pdf.shell("Health summary — " + me.get("display_name"), PdfService.esc("Prepared for you · " + stamp()), body.toString(),
      FOOTER + " Only information your care team shared with you, and what you entered yourself, is included.");
    return pdfResponse(html, "aeris-health-summary.pdf");
  }

  // ————— Assistant drafts (returned to the clinician, never stored) —————

  @Operation(summary = "Draft the visit explainer", description = "Assistant draft of the four explainer sections from the chart. Returned for the clinician to edit; nothing is stored or shared. 503 without an assistant.")
  @PostMapping("/doctor/me/encounters/{id}/release/draft")
  Map<String,Object> draftExplainer(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    care.writableEncounter(id, doctor);
    Integer released = care.db().queryForObject("select count(*) from patient_release where encounter_id=?", Integer.class, id);
    if (released != null && released > 0) throw new Conflict("The visit summary is already shared.");
    Map<String,Object> packet = draftPacket(doctor, id);
    String system = "You draft a patient-facing visit explainer for a clinician to edit before sharing. Use only facts in the JSON packet. "
      + "Plain, calm language a patient understands (reading age about 12). Never invent findings, diagnoses, doses, numbers, risks or probabilities; "
      + "mention a diagnosis only if it is in confirmedDiagnoses, and a medicine only if it is in signedPrescriptions; never suggest any other medicine, "
      + "including over-the-counter ones. Do not describe an examination or its results unless notes or vitals in the packet record them. "
      + "Warning signs may be general safety-net signs for the documented complaint, without numeric thresholds. No citations, no markdown. "
      + "Reply with one JSON object and nothing else: {\"summary\": 2-4 sentences, \"findings\": what the visit showed, \"nextSteps\": what happens next and what the patient should do, "
      + "\"warningSigns\": short list of reasons to seek urgent care, one per line}. Use an empty string for a section the packet cannot support.";
    Map<String,Object> completion = complete(doctor, system, packet, "Draft the visit explainer for this encounter.");
    Map<String,Object> draft = parseObject(String.valueOf(completion.get("content")));
    recordDraft(doctor, id, "VISIT_EXPLAINER_DRAFT", String.valueOf(completion.get("model")));
    LinkedHashMap<String,Object> out = new LinkedHashMap<>();
    out.put("summary", clip(draft.get("summary"), 5000));
    out.put("findings", clip(draft.get("findings"), 3000));
    out.put("nextSteps", clip(draft.get("nextSteps"), 3000));
    out.put("warningSigns", clip(draft.get("warningSigns"), 2000));
    out.put("model", completion.get("model"));
    out.put("notice", "Assistant draft. Check every sentence against the chart; nothing is shared until you submit.");
    return out;
  }

  @Operation(summary = "Draft a clinician letter", description = "Assistant draft of a referral, care handoff or attendance certificate from the chart. Returned for the clinician to edit; nothing is stored. 503 without an assistant.")
  @PostMapping("/doctor/me/encounters/{id}/letter/draft")
  Map<String,Object> draftLetter(@PathVariable long id, @Valid @RequestBody LetterDraftInput input, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    Map<String,Object> packet = draftPacket(doctor, id);
    Map<String,Object> clinician = care.one("select display_name from app_user where id=?", doctor);
    String brief = switch (input.kind()) {
      case "REFERRAL" -> "a referral letter to a colleague: reason for referral, relevant history and findings, current treatment, the question for the specialist";
      case "HANDOFF" -> "a care handoff note to the next treating clinician: situation, background, assessment as documented, open actions";
      default -> "a short attendance certificate stating that the patient attended a consultation on the visit date; no clinical details";
    };
    String system = "You draft " + brief + " for Dr. " + clinician.get("display_name") + " to edit and sign. Use only facts in the JSON packet; "
      + "never invent findings, diagnoses, doses, numbers or risks; if the packet lacks something, leave a bracketed placeholder like [add allergy status]. "
      + "Professional, concise (120-260 words, attendance certificate under 80). Plain text paragraphs, no markdown, no citations, no salutation header or signature block "
      + "(the document adds them). Reply with one JSON object and nothing else: {\"subject\": short subject line, \"body\": the letter text}.";
    String task = "Recipient: " + (blank(input.recipient()) ? "not specified" : input.recipient().trim())
      + ". Purpose noted by the clinician: " + (blank(input.purpose()) ? "none" : input.purpose().trim());
    Map<String,Object> completion = complete(doctor, system, packet, task);
    Map<String,Object> draft = parseObject(String.valueOf(completion.get("content")));
    recordDraft(doctor, id, "LETTER_DRAFT_" + input.kind(), String.valueOf(completion.get("model")));
    LinkedHashMap<String,Object> out = new LinkedHashMap<>();
    out.put("subject", clip(draft.get("subject"), 160));
    out.put("body", clip(draft.get("body"), 6000));
    out.put("model", completion.get("model"));
    out.put("notice", "Assistant draft. Replace every [placeholder] and check each fact before you issue it.");
    return out;
  }

  // ————— Clinician letter —————

  @Operation(summary = "Issue a clinician letter (PDF)", description = "Renders the clinician's own text as a signed letter on an assigned encounter. Audited.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @PostMapping("/doctor/me/encounters/{id}/letter.pdf")
  ResponseEntity<byte[]> letterPdf(@PathVariable long id, @Valid @RequestBody LetterInput input, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> encounter = care.assignedEncounter(id, doctor);
    if (input.body().matches("(?s).*\\[[^\\]]{2,60}\\].*")) throw new BadRequest("Replace the [placeholders] in the letter before issuing it.");
    Map<String,Object> clinician = care.one(
      "select u.display_name as clinician,d.professional_title,d.license_number,d.location_label from app_user u left join doctor_profile d on d.user_id=u.id where u.id=?", doctor);
    care.audit(doctor, "CLINICAL_LETTER_ISSUED_" + input.kind(), "encounter", id);
    String title = switch (input.kind()) { case "REFERRAL" -> "Referral letter"; case "HANDOFF" -> "Care handoff"; default -> "Attendance certificate"; };
    StringBuilder body = new StringBuilder();
    body.append(kv("From", clinicianLine(clinician))).append(kv("Practice", clinician.get("location_label"))).append(kv("Date", PdfService.iso(java.time.Instant.now().toString())))
      .append(kv("To", blank(input.recipient()) ? "To whom it may concern" : input.recipient().trim()))
      .append(kv("Patient", encounter.get("patient_name"))).append(kv("Date of birth", PdfService.iso(encounter.get("birth_date"))));
    body.append("<h2>").append(PdfService.esc(input.subject().trim())).append("</h2>").append(paragraphs(input.body()));
    body.append("<div class=\"sig\">").append(PdfService.esc((String) clinician.get("clinician")))
      .append(clinician.get("license_number") == null ? "" : " · licence " + PdfService.esc((String) clinician.get("license_number")))
      .append("<br/>Signature: ______________________</div>");
    String provenance = Boolean.TRUE.equals(input.assistantDrafted())
      ? " Drafted with the Aeris assistant, then edited and approved by the signing clinician." : "";
    String html = pdf.shell(title + " — " + encounter.get("patient_name"),
      PdfService.esc("Encounter #" + id + " · " + clinician.get("clinician") + " · " + stamp()), body.toString(), FOOTER + provenance);
    return pdfResponse(html, "aeris-" + input.kind().toLowerCase() + "-" + id + ".pdf");
  }

  // ————— helpers —————

  /** The doctor packet plus the decisions the patient may hear about (confirmed diagnoses, signed prescriptions). */
  private Map<String,Object> draftPacket(long doctor, long encounterId) {
    LinkedHashMap<String,Object> packet = new LinkedHashMap<>(grounded.doctorPacket(doctor, encounterId));
    packet.put("confirmedDiagnoses", care.db().queryForList(
      "select description,code from diagnosis where encounter_id=? and status='CONFIRMED' order by created_at", encounterId));
    packet.put("signedPrescriptions", care.db().queryForList(
      "select i.item_name,i.dose_text,i.frequency_text,i.duration_text,i.instructions from prescription p join prescription_item i on i.prescription_id=p.id where p.encounter_id=? and p.status='SIGNED'", encounterId));
    return packet;
  }

  private Map<String,Object> complete(long doctor, String system, Map<String,Object> packet, String task) {
    if (!llm.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Drafting assistant is not configured");
    llm.limit(doctor);
    List<Map<String,String>> messages = new ArrayList<>();
    messages.add(Map.of("role", "system", "content", system));
    messages.add(Map.of("role", "user", "content", "CONTEXT PACKET (JSON):\n" + Json.write(packet) + "\n\nTASK: " + task));
    return llm.complete(messages);
  }

  private void recordDraft(long doctor, long encounterId, String feature, String model) {
    care.insert("insert into ai_job(encounter_id,feature_key,model_version,prompt_version,status,completed_at) values(?,?,?,?,'COMPLETED',UTC_TIMESTAMP(6))",
      encounterId, feature, model, "drafts-v1");
    care.audit(doctor, "ASSISTANT_DRAFT_CREATED", "encounter", encounterId);
  }

  /** The model is asked for one JSON object; tolerate code fences or stray text around it. */
  @SuppressWarnings("unchecked")
  private static Map<String,Object> parseObject(String content) {
    int start = content.indexOf('{'), end = content.lastIndexOf('}');
    if (start < 0 || end <= start) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The assistant returned no usable draft. Try again.");
    try { return MAPPER.readValue(content.substring(start, end + 1), Map.class); }
    catch (Exception e) { throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The assistant returned no usable draft. Try again."); }
  }

  private static String clip(Object value, int max) {
    if (value == null) return "";
    String text = value instanceof List<?> list ? String.join("\n", list.stream().map(String::valueOf).toList()) : String.valueOf(value);
    text = text.strip();
    return text.length() > max ? text.substring(0, max) : text;
  }

  private ResponseEntity<byte[]> pdfResponse(String html, String filename) {
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
      .header("Content-Disposition", "inline; filename=\"" + filename + "\"")
      .header("Cache-Control", "no-store")
      .body(pdf.render(html));
  }

  private static String itemsTable(List<Map<String,Object>> items) {
    StringBuilder t = new StringBuilder("<table><tr><th>Medicine</th><th>Dose</th><th>Route</th><th>How often</th><th>For how long</th></tr>");
    for (Map<String,Object> i : items) {
      t.append("<tr><td class=\"n\">").append(PdfService.esc((String) i.get("item_name"))).append("</td><td>").append(dash(i.get("dose_text")))
        .append("</td><td>").append(dash(i.get("route_text"))).append("</td><td>").append(dash(i.get("frequency_text")))
        .append("</td><td>").append(dash(i.get("duration_text"))).append("</td></tr>");
      if (!blank(i.get("instructions"))) t.append("<tr><td colspan=\"5\" style=\"color:#4d6560\">").append(PdfService.esc((String) i.get("instructions"))).append("</td></tr>");
    }
    return t.append("</table>").toString();
  }

  private static String clinicianLine(Map<String,Object> row) {
    Object title = row.get("professional_title");
    return row.get("clinician") + (title == null || String.valueOf(title).isBlank() ? "" : ", " + title);
  }
  private static String kv(String label, Object value) {
    return "<div class=\"kv\"><b>" + PdfService.esc(label) + "</b><span>" + PdfService.esc(blank(value) ? "—" : String.valueOf(value)) + "</span></div>";
  }
  private static String row(Object... cells) {
    StringBuilder r = new StringBuilder("<tr>");
    for (Object c : cells) r.append("<td>").append(dash(c)).append("</td>");
    return r.append("</tr>").toString();
  }
  private static void section(StringBuilder body, String title, Object text) {
    if (!blank(text)) body.append("<h2>").append(PdfService.esc(title)).append("</h2>").append(paragraphs(text));
  }
  private static String paragraphs(Object text) {
    StringBuilder out = new StringBuilder();
    for (String p : String.valueOf(text).strip().split("\\n\\s*\\n")) out.append("<p>").append(PdfService.esc(p.strip()).replace("\n", "<br/>")).append("</p>");
    return out.toString();
  }
  /** Stored times are UTC; documents say so. */
  private static String when(Object raw) { String t = PdfService.dateTime(raw); return "—".equals(t) ? t : t + " UTC"; }
  private static String empty(String text) { return "<div class=\"callout\">" + PdfService.esc(text) + "</div>"; }
  private static String dash(Object value) { return blank(value) ? "—" : PdfService.esc(String.valueOf(value)); }
  private static String label(Object value) { return value == null ? "—" : String.valueOf(value).replace('_', ' ').toLowerCase(); }
  private static boolean blank(Object value) { return value == null || String.valueOf(value).isBlank(); }
  private static String stamp() {
    return "generated " + java.time.LocalDate.now(java.time.ZoneOffset.UTC) + " · ref " + java.util.UUID.randomUUID().toString().substring(0, 8);
  }
}

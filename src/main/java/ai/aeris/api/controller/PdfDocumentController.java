package ai.aeris.api.controller;

import ai.aeris.api.common.Json;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.ChartAssembler;
import ai.aeris.api.service.GroundedContext;
import ai.aeris.api.service.LlmService;
import ai.aeris.api.service.PdfService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

/**
 * Branded medical PDF documents, rendered from real records only:
 * the full patient fiche, the per-encounter diagnostic document (including
 * rule-based signals and the LLM narrative slot, which stays honest until the
 * grounded service is live), and the patient's shared educational report.
 * Every export is audited and assignment-checked.
 */
@RestController
@Tag(name = "06 · Doctor — patients & documents")
public class PdfDocumentController {
  private final CareRepository care;
  private final PdfService pdf;
  private final ChartAssembler chart;
  private final GroundedContext grounded;
  private final LlmService llm;
  PdfDocumentController(CareRepository care, PdfService pdf, ChartAssembler chart, GroundedContext grounded, LlmService llm) {
    this.care = care; this.pdf = pdf; this.chart = chart; this.grounded = grounded; this.llm = llm;
  }

  /** Real grounded narrative when the assistant is configured; honest status block otherwise. */
  private String narrative(long actor, long encounterId, String task, Map<String,Object> packet) {
    if (!llm.available()) {
      return "<div class=\"ai-block\"><span class=\"tag\">AI narrative — grounded service status</span><p>No narrative service is configured in this prototype. This slot will carry a clinician-reviewed, citation-checked narrative once the bounded LLM service passes its safety evaluation. No narrative is fabricated here.</p></div>";
    }
    try {
      List<Map<String,String>> messages = List.of(
        Map.of("role","system","content","You are Aeris's document narrative writer for a respiratory triage research prototype. Ground strictly in the provided JSON packet: no invented values, findings, risks, or guideline text; no diagnosis; calm decision-support tone; 70-130 words; cite (S1)… markers from the packet's citationIds only. If the packet is insufficient for a claim, omit the claim."),
        Map.of("role","user","content","CONTEXT PACKET:\n" + Json.write(packet) + "\n\nTASK: " + task));
      Map<String,Object> completion = llm.complete(messages);
      String model = String.valueOf(completion.get("model"));
      if (encounterId > 0) {
        care.insert("insert into ai_job(encounter_id,feature_key,model_version,prompt_version,status,completed_at) values(?,'PDF_NARRATIVE',?,?,'COMPLETED',UTC_TIMESTAMP(6))",
          encounterId, model, AssistantController.PROMPT_VERSION);
      } else {
        care.audit(actor, "PDF_NARRATIVE_GENERATED", "app_user", actor);
      }
      return "<div class=\"ai-block\"><span class=\"tag\">AI narrative · " + PdfService.esc(model) + " · clinician review pending</span><p>"
        + PdfService.esc(String.valueOf(completion.get("content"))).replace("\n","<br/>") + "</p></div>";
    } catch (Exception e) {
      return "<div class=\"ai-block\"><span class=\"tag\">AI narrative — unavailable</span><p>The narrative assistant is busy or unavailable right now; the record data below is complete and authoritative.</p></div>";
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String,Object> parseJson(Object raw) {
    if (raw instanceof Map) return (Map<String,Object>) raw;
    try { return new com.fasterxml.jackson.databind.ObjectMapper().readValue(String.valueOf(raw), Map.class); }
    catch (Exception e) { throw new IllegalStateException("Could not read report payload"); }
  }

  private static String generatedStamp() {
    return "Generated " + java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).toLocalDate() + " · document ID " + java.util.UUID.randomUUID().toString().substring(0, 8);
  }

  private String kv(String label, Object value) {
    return "<div class=\"kv\"><b>" + PdfService.esc(label) + "</b><span>" + PdfService.esc(value == null ? "—" : String.valueOf(value)) + "</span></div>";
  }

  private String aiNarrativeSlot(String context) {
    return "<div class=\"ai-block\"><span class=\"tag\">AI narrative — grounded service status</span>"
      + "<p>The grounded narrative service (" + PdfService.esc(context) + ") is not connected in this prototype. This slot will carry a clinician-reviewed, citation-checked narrative once the bounded LLM service passes its safety evaluation. No narrative is fabricated here.</p></div>";
  }

  private static final String FOOTER = "Aeris is a research prototype using synthetic demonstration records. It is not clinically validated, not a diagnostic device, and not for real patient care.";

  // ————— 1. Full patient fiche —————

  @Operation(summary = "Patient fiche (PDF)", description = "Branded A4 longitudinal fiche. AI narrative is grounded or explicitly unavailable; never invented.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/api/v1/doctor/me/patients/{id}/fiche.pdf")
  ResponseEntity<byte[]> fichePdf(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> patient = care.one(
      "select u.id,u.display_name,date_format(p.birth_date,'%Y-%m-%d') as birth_date,u.phone,p.preferred_language,p.emergency_contact_name,p.emergency_contact_phone "
      + "from doctor_patient_assignment a join patient_profile p on p.user_id=a.patient_id join app_user u on u.id=a.patient_id where a.doctor_id=? and a.patient_id=?",doctor,id);
    care.audit(doctor,"FICHE_PDF_EXPORTED","app_user",id);
    Map<String,Object> clinician = care.one("select display_name from app_user where id=?",doctor);
    List<Map<String,Object>> context = care.db().queryForList(
      "select c.category,c.label,c.detail,c.status,c.entered_by_role,date_format(c.recorded_at,'%Y-%m-%dT%TZ') as recorded_at from patient_context_entry c where c.patient_id=? and c.status<>'RETRACTED' order by c.recorded_at desc",id);
    List<Map<String,Object>> vitals = care.db().queryForList(
      "select v.type,v.numeric_value,v.unit,v.device_note,date_format(v.recorded_at,'%Y-%m-%dT%TZ') as recorded_at,'PATIENT' as origin from patient_vitals_entry v where v.patient_id=? and v.shared=1 "
      + "union all select o.type,o.numeric_value,o.unit,o.source,date_format(o.observed_at,'%Y-%m-%dT%TZ'),'CLINICAL' from vital_observation o join encounter e on e.id=o.encounter_id where e.patient_id=? and e.doctor_id=? "
      + "order by recorded_at desc limit 60",id,id,doctor);
    List<Map<String,Object>> encounters = care.db().queryForList(
      "select e.id,e.visit_type,e.status,e.chief_complaint,date_format(e.occurred_at,'%Y-%m-%dT%TZ') as occurred_at from encounter e where e.patient_id=? and e.doctor_id=? order by e.occurred_at desc limit 15",id,doctor);

      StringBuilder body = new StringBuilder();
      body.append("<h2>Patient identification</h2>");
      body.append(kv("Full name",patient.get("display_name")));
      body.append(kv("Date of birth",patient.get("birth_date")));
      body.append(kv("Phone",patient.get("phone")));
      body.append(kv("Preferred language",patient.get("preferred_language")));
      body.append(kv("Emergency contact",patient.get("emergency_contact_name")));
      body.append(kv("Emergency phone",patient.get("emergency_contact_phone")));
      body.append(kv("Following clinician",clinician.get("display_name")));
      body.append(kv("Record ID","PT-" + String.format("%04d", id)));
      body.append(kv("Document",generatedStamp()));

      body.append("<h2>Background context (provenance preserved)</h2>");
      if (context.isEmpty()) body.append("<div class=\"callout\">No background context entries recorded.</div>");
      else { body.append("<table><tr><th>Category</th><th>Entry</th><th>Detail</th><th>Recorded by</th><th>Date</th></tr>");
        for (Map<String,Object> c : context) body.append("<tr><td>").append(PdfService.esc(String.valueOf(c.get("category")).replace('_',' ')))
          .append("</td><td class=\"n\">").append(PdfService.esc((String) c.get("label")))
          .append("</td><td>").append(PdfService.esc((String) c.get("detail")))
          .append("</td><td>").append(PdfService.esc(String.valueOf(c.get("entered_by_role")).replace('_',' ')))
          .append("</td><td>").append(PdfService.iso(c.get("recorded_at"))).append("</td></tr>");
        body.append("</table>"); }

      body.append("<h2>Measurements (clinical + patient-entered)</h2>");
      if (vitals.isEmpty()) body.append("<div class=\"callout\">No measurements recorded.</div>");
      else { body.append("<table><tr><th>Date</th><th>Type</th><th>Value</th><th>Origin</th><th>Source</th></tr>");
        for (Map<String,Object> v : vitals) body.append("<tr><td>").append(PdfService.dateTime(v.get("recorded_at")))
          .append("</td><td>").append(PdfService.esc(String.valueOf(v.get("type")).replace('_',' ')))
          .append("</td><td class=\"n\">").append(v.get("numeric_value")).append(" ").append(PdfService.esc((String) v.get("unit")))
          .append("</td><td>").append("<span class=\"pill ").append("PATIENT".equals(v.get("origin")) ? "warn" : "ok").append("\">").append((String) v.get("origin")).append("</span>")
          .append("</td><td>").append(PdfService.esc(String.valueOf(v.get("device_note") == null ? v.get("source") : v.get("device_note")))).append("</td></tr>");
        body.append("</table>"); }

      body.append("<h2>Encounter history</h2><table><tr><th>Date</th><th>Type</th><th>Status</th><th>Chief complaint</th></tr>");
      for (Map<String,Object> e : encounters) body.append("<tr><td>").append(PdfService.dateTime(e.get("occurred_at")))
        .append("</td><td>").append(PdfService.esc(String.valueOf(e.get("visit_type")).replace('_',' ')))
        .append("</td><td>").append(PdfService.esc(String.valueOf(e.get("status")).replace('_',' ')))
        .append("</td><td>").append(PdfService.esc((String) e.get("chief_complaint"))).append("</td></tr>");
      body.append("</table>");
      body.append(narrative(id>0?doctor:0,0,"Write the longitudinal care narrative: what the record shows across visits, measurements and context — neutral, factual, cited",grounded.longitudinalPacket(doctor,id)));

      String html = pdf.shell("Patient fiche — " + patient.get("display_name"),
        "Longitudinal record · " + clinician.get("display_name") + " · " + generatedStamp(),
        body.toString(), FOOTER + " Exported by " + clinician.get("display_name") + ".");
      return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
        .header("Content-Disposition","inline; filename=\"aeris-fiche-" + id + ".pdf\"")
        .body(pdf.render(html));
  }

  // ————— 2. Per-encounter diagnostic document —————

  @Operation(summary = "Diagnostic document (PDF)", description = "Encounter bundle with vitals, flags, diagnoses and plan. Assigned only.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/api/v1/doctor/me/encounters/{id}/diagnostic.pdf")
  ResponseEntity<byte[]> diagnosticPdf(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> encounter = care.assignedEncounter(id, doctor);
    care.audit(doctor,"DIAGNOSTIC_PDF_EXPORTED","encounter",id);
    Map<String,Object> chartData = chart.chartFor(encounter);
    Map<String,Object> clinician = care.one("select display_name from app_user where id=?",doctor);
    long encounterId = care.number(encounter,"id");

    StringBuilder body = new StringBuilder();
    body.append("<div class=\"kv\"><b>Patient</b><span>").append(PdfService.esc((String) encounter.get("patient_name"))).append("</span></div>");
    body.append("<div class=\"kv\"><b>Date of birth</b><span>").append(PdfService.iso(encounter.get("birth_date"))).append("</span></div>");
    body.append("<div class=\"kv\"><b>Encounter</b><span>#").append(encounterId).append(" · ").append(PdfService.esc(String.valueOf(encounter.get("visit_type")).replace('_',' '))).append("</span></div>");
    body.append("<div class=\"kv\"><b>Occurred</b><span>").append(PdfService.dateTime(encounter.get("occurred_at"))).append("</span></div>");
    body.append("<div class=\"kv\"><b>Status</b><span>").append(PdfService.esc(String.valueOf(encounter.get("status")).replace('_',' '))).append("</span></div>");
    body.append("<div class=\"kv\"><b>Chief complaint</b><span>").append(PdfService.esc((String) encounter.get("chief_complaint"))).append("</span></div>");
    body.append("<div class=\"callout\"><b>Care plan.</b> ").append(encounter.get("plan_text") == null ? "No care plan recorded yet." : PdfService.esc((String) encounter.get("plan_text")))
      .append(" Follow-up: ").append(PdfService.dateTime(encounter.get("follow_up_at"))).append("</div>");

    body.append("<h2>Vital observations</h2><table><tr><th>Time</th><th>Type</th><th>Value</th><th>Source</th></tr>");
    List<Map<String,Object>> vitals = (List<Map<String,Object>>) chartData.get("vitals");
    for (Map<String,Object> v : vitals) body.append("<tr><td>").append(PdfService.dateTime(v.get("observed_at")))
      .append("</td><td>").append(PdfService.esc(String.valueOf(v.get("type")).replace('_',' ')))
      .append("</td><td class=\"n\">").append(v.get("numeric_value")).append(" ").append(PdfService.esc((String) v.get("unit")))
      .append("</td><td>").append(PdfService.esc((String) v.get("source"))).append("</td></tr>");
    if (vitals.isEmpty()) body.append("<tr><td colspan=\"4\">No observations recorded.</td></tr>");
    body.append("</table>");

    List<Map<String,Object>> flags = (List<Map<String,Object>>) chartData.get("flags");
    body.append("<h2>Rule-based signals</h2>");
    if (flags.isEmpty()) body.append("<div class=\"callout\">No rule-based signals raised. Transparent thresholds (SpO2 below 90%, RR above 24, HR above 120, fever, 6-hour oxygen drop) run on every recorded vital.</div>");
    else { body.append("<table><tr><th>Signal</th><th>Message</th><th>Rule set</th><th>Raised</th></tr>");
      for (Map<String,Object> f : flags) body.append("<tr><td><span class=\"pill warn\">").append(PdfService.esc(String.valueOf(f.get("flag_type")).replace('_',' ')))
        .append("</span></td><td>").append(PdfService.esc((String) f.get("message")))
        .append("</td><td class=\"mono\">").append(PdfService.esc((String) f.get("rule_version")))
        .append("</td><td>").append(PdfService.dateTime(f.get("created_at"))).append("</td></tr>");
      body.append("</table>"); }

    body.append(narrative(doctor, encounterId, "Synthesise this encounter for pre-review: snapshot, notable series and signals, gaps between the streams — factual, cited", grounded.doctorPacket(doctor, encounterId)));

    body.append("<h2>Clinical notes</h2>");
    List<Map<String,Object>> notes = (List<Map<String,Object>>) chartData.get("notes");
    if (notes.isEmpty()) body.append("<div class=\"callout\">No clinician notes recorded.</div>");
    for (Map<String,Object> n : notes) body.append("<h3>").append(PdfService.esc((String) n.get("author"))).append(" · ").append(PdfService.dateTime(n.get("created_at"))).append("</h3><p>").append(PdfService.esc((String) n.get("body"))).append("</p>");

    body.append("<h2>Diagnoses</h2><table><tr><th>Description</th><th>Code</th><th>Status</th><th>Recorded</th></tr>");
    List<Map<String,Object>> diagnoses = (List<Map<String,Object>>) chartData.get("diagnoses");
    for (Map<String,Object> d : diagnoses) body.append("<tr><td class=\"n\">").append(PdfService.esc((String) d.get("description")))
      .append("</td><td>").append(d.get("code")==null?"—":PdfService.esc((String) d.get("code")))
      .append("</td><td>").append("<span class=\"pill ").append("CONFIRMED".equals(d.get("status"))?"ok":"muted").append("\">").append(PdfService.esc((String) d.get("status"))).append("</span>")
      .append("</td><td>").append(PdfService.iso(d.get("created_at"))).append("</td></tr>");
    if (diagnoses.isEmpty()) body.append("<tr><td colspan=\"4\">No diagnoses recorded.</td></tr>");
    body.append("</table>");

    body.append("<h2>Prescriptions</h2><table><tr><th>Medication</th><th>Dose</th><th>Frequency</th><th>Status</th></tr>");
    List<Map<String,Object>> prescriptions = (List<Map<String,Object>>) chartData.get("prescriptions");
    for (Map<String,Object> p : prescriptions) body.append("<tr><td class=\"n\">").append(PdfService.esc((String) p.get("item_name")))
      .append("</td><td>").append(PdfService.esc((String) p.get("dose_text")))
      .append("</td><td>").append(PdfService.esc((String) p.get("frequency_text")))
      .append("</td><td>").append("<span class=\"pill ").append("SIGNED".equals(p.get("status"))?"ok":"muted").append("\">").append(PdfService.esc((String) p.get("status"))).append("</span></td></tr>");
    if (prescriptions.isEmpty()) body.append("<tr><td colspan=\"4\">No prescriptions recorded.</td></tr>");
    body.append("</table>");

    List<Map<String,Object>> events = (List<Map<String,Object>>) chartData.get("events");
    body.append("<h2>Review timeline</h2><table><tr><th>When</th><th>Event</th><th>Actor</th></tr>");
    for (Map<String,Object> ev : events) body.append("<tr><td>").append(PdfService.dateTime(ev.get("happened_at")))
      .append("</td><td>").append(PdfService.esc(ev.get("label") == null ? String.valueOf(ev.get("event_type")).replace('_',' ') : (String) ev.get("label")))
      .append("</td><td>").append(PdfService.esc((String) ev.get("actor_name"))).append("</td></tr>");
    if (events.isEmpty()) body.append("<tr><td colspan=\"3\">No timeline events.</td></tr>");
    body.append("</table>");

    body.append("<div class=\"sig\">Clinician of record: <b>").append(PdfService.esc((String) clinician.get("display_name")))
      .append("</b> · Review status: <b>").append(PdfService.esc(String.valueOf(encounter.get("status")).replace('_',' ')))
      .append("</b> · Signature: ______________________</div>");

    String html = pdf.shell("Diagnostic report — " + encounter.get("patient_name"),
      "Encounter #" + encounterId + " · " + clinician.get("display_name") + " · " + generatedStamp(),
      body.toString(), FOOTER + " Experimental AI outputs, when present, always carry model version, timestamp and clinician review status.");
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
      .header("Content-Disposition","inline; filename=\"aeris-diagnostic-" + encounterId + ".pdf\"")
      .body(pdf.render(html));
  }

  // ————— 3. Patient educational report (symptom guide) —————

  @Operation(summary = "Shared report (PDF, doctor)", description = "Doctor-side rendering of a shared patient report.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/api/v1/doctor/me/patient-reports/{id}/report.pdf")
  ResponseEntity<byte[]> sharedReportPdf(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    return sharedReportPdfFor(doctor, id, true);
  }

  @Operation(summary = "My report (PDF, patient)", description = "Own report only.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "application/pdf")))
  @GetMapping("/api/v1/patient/me/reports/{id}/report.pdf")
  ResponseEntity<byte[]> myReportPdf(@PathVariable long id, Authentication auth) {
    long patient = care.actor(auth);
    return sharedReportPdfFor(patient, id, false);
  }

  private ResponseEntity<byte[]> sharedReportPdfFor(long actor, long id, boolean asDoctor) {
    Map<String,Object> row = care.one(asDoctor
      ? "select r.*,u.display_name as patient_name from patient_report r join app_user u on u.id=r.patient_id where r.id=? and r.shared_with_doctor_id=?"
      : "select r.*,u.display_name as patient_name from patient_report r join app_user u on u.id=r.patient_id where r.id=? and r.patient_id=?", id, actor);
    care.audit(actor, asDoctor ? "PATIENT_REPORT_PDF_EXPORTED" : "PATIENT_REPORT_PDF_EXPORTED_SELF", "patient_report", id);
    @SuppressWarnings("unchecked")
    Map<String,Object> report = parseJson(row.get("report_json"));
    StringBuilder body = new StringBuilder();
    body.append("<div class=\"kv\"><b>Patient</b><span>").append(PdfService.esc((String) row.get("patient_name"))).append("</span></div>");
    body.append("<div class=\"kv\"><b>Generated</b><span>").append(PdfService.dateTime(row.get("created_at"))).append("</span></div>");
    body.append("<div class=\"kv\"><b>Rule set</b><span>").append(PdfService.esc((String) row.get("rule_version"))).append("</span></div>");
    String urgency = String.valueOf(report.get("urgency"));
    body.append("<div class=\"callout ").append("urgent".equals(urgency) ? "warn" : "").append("\"><b>").append(PdfService.esc((String) report.get("headline")))
      .append("</b> <span class=\"pill ").append("urgent".equals(urgency) ? "alert" : "soon".equals(urgency) ? "warn" : "ok").append("\">").append(urgency).append("</span></div>");
    body.append("<h2>What this guide suggests</h2><ul>");
    for (Object line : (List<Object>) report.get("guidance")) body.append("<li>").append(PdfService.esc(String.valueOf(line))).append("</li>");
    body.append("</ul><h2>Understanding the words</h2><ul>");
    for (Object line : (List<Object>) report.get("education")) body.append("<li>").append(PdfService.esc(String.valueOf(line))).append("</li>");
    body.append("</ul>");
    Object snapshot = report.get("vitalsSnapshot");
    if (snapshot != null) { body.append("<h2>Home measurements included</h2><p class=\"mono\">").append(PdfService.esc(String.valueOf(snapshot))).append("</p>"); }
    body.append("<h2>Symptoms reported</h2><p>").append(PdfService.esc(String.valueOf(report.get("symptomsReported")))).append(" · duration ").append(report.get("durationDays")).append(" day(s)</p>");
    LinkedHashMap<String,Object> guidePacket = new LinkedHashMap<>();
    guidePacket.put("patientGeneratedReport", report);
    guidePacket.put("citations", List.of(Map.of("id","S1","label","Patient-generated educational guide","detail","rule set " + row.get("rule_version"))));
    guidePacket.put("citationIds", List.of("S1"));
    // The cover note is unreviewed model text: clinicians see it labelled as such, patients never do.
    if (asDoctor) body.append(narrative(actor, 0, "Re-express this patient-generated guide as a short professional cover note for the document: what it is, what it shows, what the receiving clinician should keep in mind — grounded in the report only, cited (S1)", guidePacket));
    body.append("<div class=\"callout\"><b>Educational report — not a diagnosis.</b> ").append(PdfService.esc((String) report.get("disclaimer"))).append("</div>");
    String html = pdf.shell("Health report — " + row.get("patient_name"),
      "Patient-generated educational guide · " + generatedStamp(), body.toString(), FOOTER);
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
      .header("Content-Disposition","inline; filename=\"aeris-health-report-" + id + ".pdf\"")
      .body(pdf.render(html));
  }
}

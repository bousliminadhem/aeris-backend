package ai.aeris.api.controller;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import ai.aeris.api.repository.CareRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

/**
 * Print-friendly view of a released visit summary for the signed-in patient.
 * Static sanitized HTML with a print stylesheet — patients can save or print it
 * to share with other clinicians. Only explicitly released content is included.
 */
@RestController
@Tag(name = "07 · Patient portal")
public class PrintController {
  private final CareRepository care;
  PrintController(CareRepository care) { this.care = care; }

  private static String esc(String raw) {
    if (raw == null) return "";
    return raw.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");
  }

  @Operation(summary = "Printable visit summary", description = "HTML print view of a released summary; own records only.", responses = @ApiResponse(responseCode = "200", description = "Binary document", content = @Content(mediaType = "text/html")))
  @GetMapping("/api/v1/patient/me/records/{releaseId}/print")
  ResponseEntity<String> print(@PathVariable long releaseId, Authentication auth) {
    long patient = care.actor(auth);
    Map<String,Object> release = care.one(
      "select r.id,r.encounter_id,r.summary_text,r.findings_text,r.next_steps_text,r.warning_signs_text,date_format(r.released_at,'%Y-%m-%dT%TZ') as released_at,u.display_name as patient_name "
      + "from patient_release r join encounter e on e.id=r.encounter_id join app_user u on u.id=e.patient_id "
      + "where r.id=? and e.patient_id=?", releaseId, patient);
    care.audit(patient, "PATIENT_RECORD_PRINTED", "patient_release", releaseId);
    List<Map<String,Object>> diagnoses = care.db().queryForList(
      "select d.description,d.code_system,d.code,date_format(d.created_at,'%Y-%m-%d') as created_at from diagnosis d join encounter e on e.id=d.encounter_id "
      + "where e.patient_id=? and e.id=? and d.status='CONFIRMED' and d.released_at is not null order by d.created_at desc", patient, release.get("encounter_id"));
    List<Map<String,Object>> prescriptions = care.db().queryForList(
      "select i.item_name,i.dose_text,i.frequency_text,i.duration_text,i.instructions,date_format(p.signed_at,'%Y-%m-%d') as signed_at from prescription p "
      + "join prescription_item i on i.prescription_id=p.id join encounter e on e.id=p.encounter_id "
      + "where e.patient_id=? and e.id=? and p.status='SIGNED' and p.released_at is not null order by p.signed_at desc", patient, release.get("encounter_id"));
    StringBuilder html = new StringBuilder();
    html.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>Aeris — visit summary</title><style>");
    html.append("body{font-family:Georgia,serif;color:#1c2b2b;margin:48px auto;max-width:720px;line-height:1.6}");
    html.append("h1{font-size:26px;letter-spacing:.04em;font-weight:400;margin:0}h2{font-size:15px;letter-spacing:.08em;text-transform:uppercase;color:#3d6c60;margin:34px 0 10px;border-bottom:1px solid #d9e5df;padding-bottom:6px}");
    html.append(".meta{color:#5c6f6a;font-size:13px;margin:6px 0 0}.notice{background:#eef6f2;border:1px solid #d5e6dd;border-radius:8px;padding:12px 16px;font-size:12.5px;color:#40685d;margin-top:36px}");
    html.append("li{margin:6px 0}.small{font-size:12px;color:#5c6f6a}");
    html.append("@media print{body{margin:12mm}}</style></head><body>");
    html.append("<h1>Visit summary</h1><p class=\"meta\">Prepared for ").append(esc((String) release.get("patient_name")));
    html.append(" · released ").append(esc((String) release.get("released_at"))).append("</p>");
    html.append("<h2>Care-team summary</h2><p>").append(esc((String) release.get("summary_text"))).append("</p>");
    section(html, "What we found", release.get("findings_text"));
    section(html, "What happens next", release.get("next_steps_text"));
    section(html, "Seek care urgently if", release.get("warning_signs_text"));
    if (!diagnoses.isEmpty()) {
      html.append("<h2>Confirmed diagnoses shared with you</h2><ul>");
      diagnoses.forEach(d -> {
        String code = d.get("code") == null ? "" : " <span class=\"small\">(" + esc((String) d.get("code_system")) + " " + esc((String) d.get("code")) + ")</span>";
        html.append("<li>").append(esc((String) d.get("description"))).append(code)
          .append(" <span class=\"small\">· ").append(esc((String) d.get("created_at"))).append("</span></li>");
      });
      html.append("</ul>");
    }
    if (!prescriptions.isEmpty()) {
      html.append("<h2>Prescriptions shared with you</h2><ul>");
      prescriptions.forEach(p -> html.append("<li><strong>").append(esc((String) p.get("item_name"))).append("</strong>")
        .append(p.get("dose_text") != null ? " — " + esc((String) p.get("dose_text")) : "")
        .append(p.get("frequency_text") != null ? " · " + esc((String) p.get("frequency_text")) : "")
        .append(p.get("duration_text") != null ? " · " + esc((String) p.get("duration_text")) : "")
        .append(p.get("instructions") != null ? "<br><span class=\"small\">" + esc((String) p.get("instructions")) + "</span>" : "")
        .append("</li>"));
      html.append("</ul>");
    }
    html.append("<div class=\"notice\"><strong>Educational summary only — not a diagnosis.</strong> This document reflects what your care team released through the Aeris research prototype (synthetic demonstration data). Contact your care team for medical decisions.</div>");
    html.append("</body></html>");
    return ResponseEntity.ok().contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8)).body(html.toString());
  }
  private void section(StringBuilder html, String title, Object text) {
    if (text == null || String.valueOf(text).isBlank()) return;
    html.append("<h2>").append(esc(title)).append("</h2><p>").append(esc(String.valueOf(text))).append("</p>");
  }
}

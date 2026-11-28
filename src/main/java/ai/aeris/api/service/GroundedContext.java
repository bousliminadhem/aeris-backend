package ai.aeris.api.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import ai.aeris.api.repository.CareRepository;

/**
 * Grounded context packets for the assistant. Each packet is assembled from
 * authorized records only, carries stable source IDs, and ships with a
 * citations list the model must reference as (S1)…(Sn). The model receives
 * data — never authorization; scope is enforced before any packet is built.
 */
@Component
public class GroundedContext {
  private final CareRepository care;
  private final ChartAssembler chart;
  private final HeartRiskService heartRisk;
  private final AudioAnalysisService audioAnalysis;
  public GroundedContext(CareRepository care, ChartAssembler chart, HeartRiskService heartRisk, AudioAnalysisService audioAnalysis) {
    this.care = care; this.chart = chart; this.heartRisk = heartRisk; this.audioAnalysis = audioAnalysis;
  }

  /** Doctor persona packet for one assigned encounter (or the queue digest when none). */
  public Map<String,Object> doctorPacket(long doctor, Long encounterId) {
    List<Map<String,Object>> citations = new ArrayList<>();
    LinkedHashMap<String,Object> packet = new LinkedHashMap<>();
    if (encounterId == null) {
      List<Map<String,Object>> rows = care.db().queryForList(
        "select e.id,u.display_name as patient_name,e.visit_type,e.status,e.chief_complaint,date_format(e.occurred_at,'%Y-%m-%dT%TZ') as occurred_at "
        + "from encounter e join app_user u on u.id=e.patient_id where e.doctor_id=? order by e.occurred_at desc limit 12",doctor);
      StringBuilder text = new StringBuilder();
      for (Map<String,Object> r : rows) text.append("#").append(care.number(r,"id")).append(" ").append(r.get("patient_name")).append(" (").append(r.get("status")).append(": ").append(r.get("chief_complaint")).append(" · ").append(r.get("occurred_at")).append("); ");
      citations.add(Map.of("id","S1","label","Assigned encounter list","detail",rows.size()+" encounters"));
      packet.put("mode","QUEUE");
      packet.put("encountersText",text.toString());
      packet.put("citationIds",new ArrayList<>(List.of("S1")));
      packet.put("citations",citations);
      return packet;
    }
    Map<String,Object> encounter = care.assignedEncounter(encounterId,doctor);
    Map<String,Object> full = chart.chartFor(encounter);
    packet.put("mode","ENCOUNTER");
    LinkedHashMap<String,Object> fo = new LinkedHashMap<>();
    fo.put("id",care.number(full,"id"));
    fo.put("patient",full.get("patient_name"));
    fo.put("birthDate",full.get("birth_date"));
    fo.put("visitType",full.get("visit_type"));
    fo.put("status",full.get("status"));
    fo.put("chiefComplaint",full.get("chief_complaint"));
    fo.put("occurredAt",text(full.get("occurred_at")));
    fo.put("plan",full.get("plan_text"));
    fo.put("followUpAt",text(full.get("follow_up_at")));
    packet.put("encounter",fo);
    List<Map<String,Object>> vitals = (List<Map<String,Object>>) full.get("vitals");
    LinkedHashMap<String,Object> vsum = new LinkedHashMap<>();
    String spo2Text = summarize(vitals,"SPO2");
    String hrText = summarize(vitals,"HEART_RATE");
    String rrText = summarize(vitals,"RESP_RATE");
    String tempText = summarize(vitals,"TEMPERATURE");
    vsum.put("SPO2",nullSafe(spo2Text)); vsum.put("HEART_RATE",nullSafe(hrText)); vsum.put("RESP_RATE",nullSafe(rrText)); vsum.put("TEMPERATURE",nullSafe(tempText));
    packet.put("vitalsSummary",vsum);
    int vIndex = 2;
    for (String type : new String[]{"SPO2","HEART_RATE","RESP_RATE","TEMPERATURE"}) {
      if (!nullSafe((String) vsum.get(type)).isEmpty()) { citations.add(Map.of("id","S"+vIndex,"label",type+" series","detail",vsum.get(type))); vIndex++; }
    }
    List<Map<String,Object>> flags = (List<Map<String,Object>>) full.get("flags");
    if (!flags.isEmpty()) { citations.add(Map.of("id","S"+vIndex,"label","Rule-based signals","detail",flags.size()+" active")); packet.put("flags",flags); vIndex++; }
    List<Map<String,Object>> notes = (List<Map<String,Object>>) full.get("notes");
    if (!notes.isEmpty()) { StringBuilder t = new StringBuilder(); for (Map<String,Object> n : notes) t.append("[").append(n.get("author")).append(" ").append(n.get("created_at")).append("]: ").append(n.get("body")).append(" | "); packet.put("notesText",t.toString()); citations.add(Map.of("id","S"+vIndex,"label","Clinician notes","detail",notes.size()+" notes")); vIndex++; }
    List<Map<String,Object>> imaging = (List<Map<String,Object>>) full.get("imaging");
    if (!imaging.isEmpty()) {
      List<Map<String,Object>> imagingEvidence = new ArrayList<>();
      for (Map<String,Object> study : imaging) {
        Map<String,Object> analysis = study.get("analysis") instanceof Map<?,?> raw ? (Map<String,Object>) raw : null;
        LinkedHashMap<String,Object> entry = new LinkedHashMap<>();
        entry.put("studyId", study.get("id")); entry.put("viewPosition", study.get("view_position"));
        entry.put("analysisStatus", analysis == null ? "NOT_AVAILABLE" : analysis.get("status"));
        if (analysis != null) {
          entry.put("summaryText", analysis.get("summaryText")); entry.put("flagged", analysis.get("flagged"));
          entry.put("findings", analysis.get("findings")); entry.put("modelVersion", analysis.get("modelVersion"));
          entry.put("simulated", Boolean.TRUE.equals(analysis.get("simulated")));
          entry.put("simulationNotice", analysis.get("simulationNotice"));
        }
        imagingEvidence.add(entry);
        if (analysis != null && "COMPLETED".equals(analysis.get("status"))) {
          String id = "S" + (citations.size() + 2);
          citations.add(Map.of("id", id,
              "label", Boolean.TRUE.equals(analysis.get("simulated")) ? "SIMULATED CXR demo findings" : "CXR analysis",
              "detail", imagingCitationDetail(analysis)));
          entry.put("citationId", id);
        }
      }
      packet.put("imagingEvidence",imagingEvidence);
    }
    List<Map<String,Object>> audio = (List<Map<String,Object>>) full.get("audio");
    Map<Long,Map<String,Object>> audioAnalyses = audioAnalysis.analysesFor(encounterId, true);
    if (!audio.isEmpty() || audioAnalyses.values().stream().anyMatch(a -> Boolean.TRUE.equals(a.get("encounterLevel")))) {
      List<Map<String,Object>> audioEvidence = new ArrayList<>();
      for (Map<String,Object> recording : audio) {
        Map<String,Object> analysis = recording.get("analysis") instanceof Map<?,?> raw ? (Map<String,Object>) raw : null;
        LinkedHashMap<String,Object> entry = new LinkedHashMap<>();
        entry.put("recordingId", recording.get("id")); entry.put("bodyLocation", recording.get("body_location"));
        entry.put("recordedAt", recording.get("recorded_at"));
        entry.put("analysisStatus", analysis == null ? "NOT_AVAILABLE" : analysis.get("status"));
        if (analysis != null) {
          entry.put("summaryText", analysis.get("summaryText")); entry.put("summary", analysis.get("summary"));
          entry.put("segments", analysis.get("segments")); entry.put("modelVersion", analysis.get("modelVersion"));
          entry.put("device", analysis.get("device")); entry.put("quality", analysis.get("quality"));
          entry.put("simulated", Boolean.TRUE.equals(analysis.get("simulated")));
          entry.put("simulationNotice", analysis.get("simulationNotice")); entry.put("simulationPreset", analysis.get("simulationPreset"));
        }
        audioEvidence.add(entry);
        if (analysis != null && "COMPLETED".equals(analysis.get("status"))) {
          String citationId = "S" + (citations.size() + 2); boolean simulated = Boolean.TRUE.equals(analysis.get("simulated"));
          citations.add(Map.of("id", citationId, "label", simulated ? "SIMULATED lung-sound demo findings" : "Lung-sound analysis",
              "detail", String.valueOf(analysis.get("summaryText")) + (simulated ? " Synthetic example; no audio model ran." : "")));
          entry.put("citationId", citationId);
        }
      }
      for (Map<String,Object> analysis : audioAnalyses.values()) {
        if (!Boolean.TRUE.equals(analysis.get("encounterLevel"))) continue;
        LinkedHashMap<String,Object> entry = new LinkedHashMap<>(); entry.put("recordingId", null);
        entry.put("analysisStatus", analysis.get("status")); entry.put("summaryText", analysis.get("summaryText"));
        entry.put("summary", analysis.get("summary")); entry.put("modelVersion", analysis.get("modelVersion"));
        entry.put("device", analysis.get("device")); entry.put("quality", analysis.get("quality"));
        entry.put("simulated", Boolean.TRUE.equals(analysis.get("simulated")));
        entry.put("simulationNotice", analysis.get("simulationNotice")); entry.put("simulationPreset", analysis.get("simulationPreset"));
        String citationId = "S" + (citations.size() + 2);
        citations.add(Map.of("id", citationId, "label", "SIMULATED lung-sound demo findings",
            "detail", String.valueOf(analysis.get("summaryText")) + " Synthetic example; no audio model ran."));
        entry.put("citationId", citationId); audioEvidence.add(entry);
      }
      packet.put("audioEvidence", audioEvidence);
    }
    packet.put("aiResultsStatus", imaging.stream().anyMatch(i -> i.get("analysis") instanceof Map<?,?> a && "COMPLETED".equals(a.get("status")))
        ? "Use only the listed imaging evidence; SIMULATED results are demo fixtures, not image interpretations. Do not invent findings, probabilities, heatmaps, or risk scores."
        : "No imaging analysis result is available. Do not invent findings, probabilities, heatmaps, or risk scores.");
    packet.put("lungSoundResultsStatus", audio.isEmpty() && audioAnalyses.values().stream().noneMatch(a -> Boolean.TRUE.equals(a.get("encounterLevel")))
        ? "No lung-sound recording or analysis result is attached to this encounter. Do not infer findings."
        : "Use only completed audioEvidence entries. Simulated entries are synthetic examples, not recordings or patient findings.");
    Map<String,Object> cardiacAssessment = heartRisk.latest(encounterId, true);
    if (cardiacAssessment != null) {
      LinkedHashMap<String,Object> evidence = new LinkedHashMap<>(cardiacAssessment);
      packet.put("cardiacRiskAssessment", evidence);
      if ("COMPLETED".equals(cardiacAssessment.get("status"))) {
        String citationId = "S" + (citations.size() + 2);
        boolean simulated = Boolean.TRUE.equals(cardiacAssessment.get("simulated"));
        String detail = (simulated ? "Synthetic cardiac-risk demo assessment; " : "Cardiac-risk assessment; ")
            + "status " + cardiacAssessment.get("status") + ", profile " + cardiacAssessment.get("profile")
            + ", score " + cardiacAssessment.get("probability")
            + (simulated ? "; no model ran; values are hypothetical demo data" : "");
        citations.add(Map.of("id", citationId,
            "label", simulated ? "SIMULATED cardiac-risk demo" : "Cardiac-risk assessment",
            "detail", detail));
        evidence.put("citationId", citationId);
      }
    }
    packet.put("citationIds",new ArrayList<>(citations.stream().map(c -> c.get("id")).toList()));
    packet.put("citations",citations);
    return packet;
  }

  private String imagingCitationDetail(Map<String,Object> analysis) {
    StringBuilder detail = new StringBuilder(String.valueOf(analysis.get("summaryText")));
    Object rawFindings = analysis.get("findings");
    if (rawFindings instanceof List<?> findings) {
      for (Object raw : findings) {
        if (!(raw instanceof Map<?,?> finding)) continue;
        detail.append("; ").append(finding.get("name")).append(": ").append(finding.get("label"));
        Object probability = finding.get("probability");
        if (probability instanceof Number n) detail.append(" (").append(Math.round(n.doubleValue() * 100)).append("%)");
      }
    }
    if (Boolean.TRUE.equals(analysis.get("simulated"))) detail.append(" — synthetic demo values; not image evidence");
    return detail.toString();
  }

  /** Longitudinal mini-packet for fiche narratives (context entries + measurements + encounter history). */
  public Map<String,Object> longitudinalPacket(long doctor, long patientId) {
    List<Map<String,Object>> citations = new ArrayList<>();
    LinkedHashMap<String,Object> packet = new LinkedHashMap<>();
    Map<String,Object> patient = care.one("select display_name from app_user where id=?",patientId);
    packet.put("patient", patient.get("display_name"));
    List<Map<String,Object>> context = care.db().queryForList(
      "select c.category,c.label,c.detail,c.entered_by_role from patient_context_entry c where c.patient_id=? and c.status<>'RETRACTED' order by c.recorded_at desc limit 15",patientId);
    if (!context.isEmpty()) { packet.put("backgroundContext",context); citations.add(Map.of("id","S1","label","Background entries","detail",context.size()+" provenance-tagged entries")); }
    List<Map<String,Object>> measurements = care.db().queryForList(
      "select v.type,v.numeric_value,v.unit,date_format(v.recorded_at,'%Y-%m-%dT%TZ') as recorded_at,'PATIENT' as origin from patient_vitals_entry v where v.patient_id=? and v.shared=1 "
      + "union all select o.type,o.numeric_value,o.unit,date_format(o.observed_at,'%Y-%m-%dT%TZ'),'CLINICAL' from vital_observation o join encounter e on e.id=o.encounter_id where e.patient_id=? and e.doctor_id=? order by recorded_at desc limit 40",
      patientId,patientId,doctor);
    if (!measurements.isEmpty()) { packet.put("recentMeasurements",measurements); citations.add(Map.of("id","S2","label","Measurements","detail",measurements.size()+" clinical + patient-entered")); }
    List<Map<String,Object>> encounters = care.db().queryForList(
      "select e.id,e.status,e.chief_complaint,date_format(e.occurred_at,'%Y-%m-%dT%TZ') as occurred_at from encounter e where e.patient_id=? and e.doctor_id=? order by e.occurred_at desc limit 10",patientId,doctor);
    if (!encounters.isEmpty()) { packet.put("encounterHistory",encounters); citations.add(Map.of("id","S3","label","Encounter history","detail",encounters.size()+" encounters")); }
    packet.put("rule", "No trained-model outputs exist in this prototype; do not invent findings, risks, or guideline text; facts only from the packet, cited (S1) etc.");
    packet.put("citations",citations);
    packet.put("citationIds",new ArrayList<>(citations.stream().map(c -> c.get("id")).toList()));
    return packet;
  }

  /** Patient persona packet: only released content + own profile basics. */
  public Map<String,Object> patientPacket(long patient) {
    List<Map<String,Object>> citations = new ArrayList<>();
    LinkedHashMap<String,Object> packet = new LinkedHashMap<>();
    Map<String,Object> account = care.one("select display_name,phone from app_user where id=?",patient);
    List<Map<String,Object>> summaries = care.db().queryForList(
      "select r.summary_text,date_format(r.released_at,'%Y-%m-%dT%TZ') as released_at from patient_release r join encounter e on e.id=r.encounter_id where e.patient_id=? order by r.released_at desc limit 5",patient);
    if (!summaries.isEmpty()) { StringBuilder t = new StringBuilder(); for (Map<String,Object> s : summaries) t.append("[released ").append(s.get("released_at")).append("]: ").append(s.get("summary_text")).append(" | "); packet.put("releasedSummariesText",t.toString()); citations.add(Map.of("id","S1","label","Care-team summaries","detail",summaries.size()+" released summaries")); }
    List<Map<String,Object>> releasedDx = care.db().queryForList(
      "select d.description,d.created_at from diagnosis d join encounter e on e.id=d.encounter_id where e.patient_id=? and d.status='CONFIRMED' and d.released_at is not null order by d.created_at desc limit 5",patient);
    if (!releasedDx.isEmpty()) { packet.put("releasedDiagnoses",releasedDx); citations.add(Map.of("id","S2","label","Shared diagnoses","detail",releasedDx.size()+" entries")); }
    List<Map<String,Object>> context = care.db().queryForList(
      "select c.category,c.label,c.detail from patient_context_entry c where c.patient_id=? and c.status<>'RETRACTED' order by c.recorded_at desc limit 12",patient);
    if (!context.isEmpty()) { packet.put("contextEntries",context); citations.add(Map.of("id","S3","label","Background entries","detail",context.size()+" entries")); }
    List<Map<String,Object>> appts = care.db().queryForList(
      "select a.status,date_format(s.starts_at_utc,'%Y-%m-%dT%TZ') as starts_at_utc from appointment a join availability_slot s on s.id=a.slot_id where a.patient_id=? and a.status in ('REQUESTED','CONFIRMED','RESCHEDULE_PROPOSED') order by s.starts_at_utc limit 3",patient);
    if (!appts.isEmpty()) { packet.put("activeAppointments",appts); citations.add(Map.of("id","S4","label","Appointments","detail",appts.size()+" upcoming or requested")); }
    packet.put("patientFirstName",String.valueOf(account.get("display_name")).split(" ")[0]);
    packet.put("constraints","Never diagnosis, medication advice, doses, or interpretations beyond the released text. No other patients' data exists in this context. If information is missing, say so and point to the care team.");
    packet.put("citations",citations);
    packet.put("citationIds",new ArrayList<>(citations.stream().map(c -> c.get("id")).toList()));
    return packet;
  }

  /** Admin packet: aggregated counts only — never clinical content. */
  public Map<String,Object> adminPacket(long admin) {
    LinkedHashMap<String,Object> packet = new LinkedHashMap<>();
    List<Map<String,Object>> counts = care.db().queryForList(
      "select role,count(*) as n from app_user where organization_id=(select organization_id from app_user where id=?) group by role",admin);
    Long active = care.db().queryForObject("select count(*) from app_user where organization_id=(select organization_id from app_user where id=?) and active=true",Long.class,admin);
    Long disabled = care.db().queryForObject("select count(*) from app_user where organization_id=(select organization_id from app_user where id=?) and active=false",Long.class,admin);
    Long encounters = care.db().queryForObject("select count(*) from encounter where organization_id=(select organization_id from app_user where id=?)",Long.class,admin);
    Long events = care.db().queryForObject("select count(*) from audit_event where organization_id=(select organization_id from app_user where id=?) and happened_at > UTC_TIMESTAMP(6) - interval 7 day",Long.class,admin);
    packet.put("roleCounts",counts);
    packet.put("activeAccounts",active);
    packet.put("disabledAccounts",disabled);
    packet.put("totalEncounters",encounters);
    packet.put("auditEventsLast7Days",events);
    packet.put("citations",List.of(Map.of("id","S1","label","Workspace counters","detail","aggregated, no clinical content")));
    packet.put("citationIds",List.of("S1"));
    return packet;
  }

  private String summarize(List<Map<String,Object>> vitals,String type) {
    List<Map<String,Object>> series = vitals.stream().filter(v -> type.equals(v.get("type"))).toList();
    if (series.isEmpty()) return "";
    Map<String,Object> first = series.get(0);
    Map<String,Object> last = series.get(series.size()-1);
    String unit = String.valueOf(first.get("unit"));
    return series.size()+" readings ("+first.get("observed_at")+" → "+last.get("observed_at")+"); latest "+last.get("numeric_value")+" "+unit+"; range "+series.stream().mapToDouble(v -> ((Number) v.get("numeric_value")).doubleValue()).summaryStatistics().getMin()+"–"+series.stream().mapToDouble(v -> ((Number) v.get("numeric_value")).doubleValue()).summaryStatistics().getMax();
  }

  private String nullSafe(String text) { return text == null ? "" : text; }
  /** DATETIME(6) rows surface as LocalDateTime; the packet is JSON-only, so stringify (values are stored UTC). */
  public static String text(Object value) {
    if (value == null) return null;
    if (value instanceof java.time.LocalDateTime dt) return dt.toInstant(java.time.ZoneOffset.UTC).toString();
    if (value instanceof java.sql.Timestamp t) return t.toInstant().toString();
    return String.valueOf(value);
  }
}

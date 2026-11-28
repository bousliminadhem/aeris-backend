package ai.aeris.api.service;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Assembles the full encounter chart (evidence, decisions, context, timeline).
 * Shared by the clinician and nursing read paths so both surfaces see the same
 * shapes; scope checks stay in the controllers that call this.
 */
@Component
public class ChartAssembler {
  private final JdbcTemplate db;
  private final AudioAnalysisService audioAnalysis;
  private final ImagingAnalysisService imagingAnalysis;
  public ChartAssembler(JdbcTemplate db, AudioAnalysisService audioAnalysis, ImagingAnalysisService imagingAnalysis) {
    this.db = db; this.audioAnalysis = audioAnalysis; this.imagingAnalysis = imagingAnalysis;
  }

  /** Full clinician chart: evidence, decisions, context, timeline and the released summary. */
  public Map<String,Object> chartFor(Map<String,Object> encounter) {
    Map<String,Object> out = baseChart(encounter);
    long id = ((Number) encounter.get("id")).longValue();
    attachAudioAnalyses(out, id, true);
    attachImagingAnalyses(out, id, true);
    var release = db.queryForList("select r.id,r.summary_text,r.findings_text,r.next_steps_text,r.warning_signs_text,date_format(r.released_at,'%Y-%m-%dT%TZ') as released_at,u.display_name as released_by from patient_release r join app_user u on u.id=r.released_by where r.encounter_id=?", id);
    out.put("release", release.isEmpty() ? null : release.get(0));
    return out;
  }

  /**
   * Nursing chart. Nurses read evidence, vitals, context and the timeline but not
   * clinician notes, diagnoses or prescriptions (dossier table 9).
   */
  public Map<String,Object> nursingChartFor(Map<String,Object> encounter) {
    Map<String,Object> out = baseChart(encounter);
    out.remove("notes"); out.remove("diagnoses"); out.remove("prescriptions"); out.remove("noteEntities");
    // Nurses see the analysis status and its one-line summary only, not scores or segments.
    attachAudioAnalyses(out, ((Number) encounter.get("id")).longValue(), false);
    attachImagingAnalyses(out, ((Number) encounter.get("id")).longValue(), false);
    return out;
  }

  @SuppressWarnings("unchecked")
  private void attachAudioAnalyses(Map<String,Object> chart, long encounterId, boolean full) {
    var audio = (java.util.List<Map<String,Object>>) chart.get("audio");
    chart.put("audio", AudioAnalysisService.withAnalyses(audio, audioAnalysis.analysesFor(encounterId, full)));
    if (full) chart.put("audioDemo", audioAnalysis.analysesFor(encounterId, true).values().stream().filter(a -> Boolean.TRUE.equals(a.get("encounterLevel"))).toList());
  }

  @SuppressWarnings("unchecked")
  private void attachImagingAnalyses(Map<String,Object> chart, long encounterId, boolean full) {
    var imaging = (java.util.List<Map<String,Object>>) chart.get("imaging");
    chart.put("imaging", ImagingAnalysisService.withAnalyses(imaging, imagingAnalysis.analysesFor(encounterId, full)));
  }

  private Map<String,Object> baseChart(Map<String,Object> encounter) {
    long id = ((Number) encounter.get("id")).longValue();
    long patientId = ((Number) encounter.get("patient_id")).longValue();
    Map<String,Object> out = new LinkedHashMap<>(encounter);
    out.put("vitals",db.queryForList("select id,date_format(observed_at,'%Y-%m-%dT%TZ') as observed_at,type,numeric_value,unit,source from vital_observation where encounter_id=? order by observed_at",id));
    out.put("notes",db.queryForList("select n.id,n.author_id,u.display_name as author,n.body,n.status,n.version,date_format(n.created_at,'%Y-%m-%dT%TZ') as created_at from clinical_note n join app_user u on u.id=n.author_id where n.encounter_id=? order by n.created_at desc",id));
    out.put("diagnoses",db.queryForList("select id,description,code_system,code,status,date_format(released_at,'%Y-%m-%dT%TZ') as released_at,version,date_format(created_at,'%Y-%m-%dT%TZ') as created_at from diagnosis where encounter_id=? and status<>'RETRACTED' order by created_at desc",id));
    out.put("prescriptions",db.queryForList("select r.id,r.status,date_format(r.signed_at,'%Y-%m-%dT%TZ') as signed_at,date_format(r.released_at,'%Y-%m-%dT%TZ') as released_at,r.version,i.item_name,i.dose_text,i.route_text,i.frequency_text,i.duration_text,i.instructions from prescription r join prescription_item i on i.prescription_id=r.id where r.encounter_id=? and r.status<>'VOID' order by r.created_at desc",id));
    out.put("imaging",db.queryForList("select id,modality,view_position,date_format(acquired_at,'%Y-%m-%dT%TZ') as acquired_at,original_name,content_type,file_size_bytes,note,status,date_format(created_at,'%Y-%m-%dT%TZ') as created_at from imaging_study where encounter_id=? order by created_at desc",id));
    out.put("audio",db.queryForList("select id,kind,body_location,device,date_format(recorded_at,'%Y-%m-%dT%TZ') as recorded_at,original_name,content_type,file_size_bytes,duration_seconds,note,status,date_format(created_at,'%Y-%m-%dT%TZ') as created_at from audio_recording where encounter_id=? order by created_at desc",id));
    out.put("patientContext",db.queryForList("select c.id,c.category,c.label,c.detail,c.status,c.entered_by_role,c.version,date_format(c.recorded_at,'%Y-%m-%dT%TZ') as recorded_at from patient_context_entry c where c.patient_id=? and c.status<>'RETRACTED' order by c.recorded_at desc",patientId));
    out.put("events",db.queryForList("select ev.id,ev.event_type,ev.label,date_format(ev.happened_at,'%Y-%m-%dT%TZ') as happened_at,actor.display_name as actor_name from encounter_event ev left join app_user actor on actor.id=ev.actor_id where ev.encounter_id=? order by ev.happened_at desc limit 100",id));
    out.put("flags",db.queryForList("select f.id,f.flag_type,f.severity,f.message,f.rule_version,date_format(f.created_at,'%Y-%m-%dT%TZ') as created_at from observation_flag f where f.encounter_id=? order by f.created_at desc limit 20",id));
    out.put("noteEntities",db.queryForList("select id,note_id,entity_type,text,normalized,negation,uncertainty,temporality,section,start_offset,end_offset,confidence,model_version from note_entity where encounter_id=? order by note_id,start_offset,id",id));
    return out;
  }
}

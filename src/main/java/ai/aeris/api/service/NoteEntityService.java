package ai.aeris.api.service;

import ai.aeris.api.dto.GuidelineDtos.EntityBatch;
import ai.aeris.api.dto.GuidelineDtos.EntityItem;
import ai.aeris.api.repository.CareRepository;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Storage for clinical note entity extraction (the NLP/RAG workstream's write
 * path). The research worker posts a normalised entity batch per note and model
 * version; the same model version is replaced atomically so reruns are
 * idempotent. Extraction results are advisory and always shown with their model
 * version.
 */
@Service
public class NoteEntityService {
  private final CareRepository care;

  public NoteEntityService(CareRepository care) { this.care = care; }

  public List<Map<String, Object>> forNote(long doctor, long noteId) {
    Map<String, Object> note = scopedNote(doctor, noteId);
    return care.db().queryForList(
        "select id,note_id,entity_type,text,normalized,negation,uncertainty,temporality,section,"
            + "start_offset,end_offset,confidence,model_version,date_format(created_at,'%Y-%m-%dT%TZ') as created_at "
            + "from note_entity where note_id=? order by start_offset, id", note.get("id"));
  }

  public List<Map<String, Object>> forEncounter(long doctor, long encounterId) {
    care.one("select e.id from encounter e where e.id=? and e.doctor_id=?", encounterId, doctor);
    return care.db().queryForList(
        "select id,note_id,entity_type,text,normalized,negation,uncertainty,temporality,section,"
            + "start_offset,end_offset,confidence,model_version from note_entity where encounter_id=? "
            + "order by note_id,start_offset,id", encounterId);
  }

  @Transactional
  public int replaceForNote(long doctor, long noteId, EntityBatch batch) {
    Map<String, Object> note = scopedNote(doctor, noteId);
    long encounterId = care.number(note, "encounter_id");
    String version = batch.modelVersion().trim();
    care.db().update("delete from note_entity where note_id=? and model_version=?", noteId, version);
    int inserted = 0;
    for (EntityItem entity : batch.entities()) {
      care.db().update("insert into note_entity(note_id,encounter_id,entity_type,text,normalized,negation,uncertainty,"
              + "temporality,section,start_offset,end_offset,confidence,model_version) values(?,?,?,?,?,?,?,?,?,?,?,?,?)",
          noteId, encounterId, entity.type().trim().toUpperCase(), entity.text().trim(), entity.normalized(),
          Boolean.TRUE.equals(entity.negation()), Boolean.TRUE.equals(entity.uncertainty()), entity.temporality(),
          entity.section(), entity.startOffset(), entity.endOffset(), entity.confidence(), version);
      inserted++;
    }
    care.audit(doctor, "NOTE_ENTITIES_STORED", "clinical_note", noteId);
    return inserted;
  }

  private Map<String, Object> scopedNote(long doctor, long noteId) {
    return care.one("select n.id,n.encounter_id from clinical_note n join encounter e on e.id=n.encounter_id "
        + "where n.id=? and e.doctor_id=?", noteId, doctor);
  }
}

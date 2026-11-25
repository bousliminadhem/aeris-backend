package ai.aeris.api.service;

import ai.aeris.api.common.Json;
import ai.aeris.api.dto.GuidelineDtos.EntityBatch;
import ai.aeris.api.dto.GuidelineDtos.EntityItem;
import ai.aeris.api.repository.CareRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Storage for clinical note entity extraction (NLP write path) plus tracked
 * {@code ai_job} rows (feature {@code NOTE_NER}) for retry/idempotency/audit
 * parity with Audio and HeartRisk.
 */
@Service
public class NoteEntityService {
  public static final String FEATURE = "NOTE_NER";
  public static final String SUBJECT = "clinical_note";

  private static final Logger log = LoggerFactory.getLogger(NoteEntityService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final CareRepository care;
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final String url;
  private final String token;
  private final int timeoutSeconds;
  private final boolean nerEnabled;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
    Thread t = new Thread(r, "note-ner");
    t.setDaemon(true);
    return t;
  });
  private final java.util.Set<Long> inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();

  private final GuidelineRetrievalService guidelineRetrievalService;

  public NoteEntityService(CareRepository care, JdbcTemplate db, PlatformTransactionManager txManager,
      GuidelineRetrievalService guidelineRetrievalService,
      @Value("${aeris.nlp-worker.url:http://localhost:8014}") String url,
      @Value("${aeris.nlp-worker.token:}") String token,
      @Value("${aeris.nlp-worker.timeout-seconds:5}") int timeoutSeconds,
      @Value("${aeris.nlp-worker.ner.enabled:true}") boolean nerEnabled) {
    this.care = care;
    this.db = db;
    this.tx = new TransactionTemplate(txManager);
    this.guidelineRetrievalService = guidelineRetrievalService;
    this.url = url.replaceAll("/+$", "");
    this.token = token == null ? "" : token.trim();
    this.timeoutSeconds = timeoutSeconds;
    this.nerEnabled = nerEnabled;
  }

  // ---------- storage (existing path) ----------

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

  @org.springframework.transaction.annotation.Transactional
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
    db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,?,?,? from app_user where id=?",
        doctor, "NOTE_ENTITIES_STORED", "clinical_note", noteId, Json.write(Map.of("noteId", noteId, "modelVersion", version, "entities", inserted)), doctor);

    // --- RAG-NER BRIDGE: Triggered on every ingest (both manual worker POST and async background job) ---
    triggerRagNerBridge(doctor, encounterId, noteId, batch.entities());

    return inserted;
  }

  public void triggerRagNerBridge(long doctor, long encounterId, long noteId, List<EntityItem> items) {
    if (!guidelineRetrievalService.enabled()) {
      log.debug("RAG-NER bridge: guideline retrieval disabled");
      return;
    }
    if (items == null || items.isEmpty()) return;

    for (EntityItem item : items) {
      boolean isCondition = "CONDITION".equalsIgnoreCase(item.type());
      boolean isNotNegated = !Boolean.TRUE.equals(item.negation());
      boolean isCurrent = item.temporality() == null || "CURRENT".equalsIgnoreCase(item.temporality());

      if (isCondition && isNotNegated && isCurrent) {
        String query = (item.normalized() != null && !item.normalized().isBlank()) ? item.normalized() : item.text();
        if (query == null || query.isBlank()) continue;
        log.info("RAG-NER bridge: Triggering guideline retrieval for condition '{}' (query: '{}') on note {}", item.text(), query, noteId);
        try {
          List<Map<String, Object>> guidelines = guidelineRetrievalService.searchForUser(query, 3, doctor);
          log.info("RAG-NER bridge: Retrieved {} guideline chunks for query '{}'", guidelines.size(), query);
          if (!guidelines.isEmpty()) {
            saveSuggestedGuidelines(encounterId, noteId, item.text(), guidelines);
          }
        } catch (Exception e) {
          log.warn("RAG-NER bridge failed to retrieve guidelines for '{}': {}", query, e.getMessage());
        }
      }
    }
  }

  private Map<String, Object> scopedNote(long doctor, long noteId) {
    return care.one("select n.id,n.encounter_id from clinical_note n join encounter e on e.id=n.encounter_id "
        + "where n.id=? and e.doctor_id=?", noteId, doctor);
  }

  // ---------- job tracking ----------

  /**
   * Queues NER extraction for a clinical note. Call inside the transaction that
   * wrote the note; the job only starts once that transaction commits.
   */
  public Long enqueue(long noteId, long actor) {
    Map<String, Object> note = db.queryForMap("select id,encounter_id,author_id,body from clinical_note where id=?", noteId);
    long encounterId = ((Number) note.get("encounter_id")).longValue();
    var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
    db.update(c -> {
      var s = c.prepareStatement("insert into ai_job(encounter_id,feature_key,subject_type,subject_id,requested_by,status) values(?,?,?,?,?,'QUEUED')",
          java.sql.Statement.RETURN_GENERATED_KEYS);
      s.setLong(1, encounterId); s.setString(2, FEATURE); s.setString(3, SUBJECT); s.setLong(4, noteId); s.setLong(5, actor);
      return s;
    }, key);
    long jobId = key.getKey().longValue();
    db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,?,?,? from app_user where id=?",
        actor, "NOTE_NER_QUEUED", "ai_job", jobId, Json.write(Map.of("noteId", noteId)), actor);
    submitAfterCommit(jobId);
    return jobId;
  }

  private void submitAfterCommit(long jobId) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override public void afterCommit() { inFlight.add(jobId); executor.submit(() -> process(jobId)); }
      });
    } else {
      inFlight.add(jobId);
      executor.submit(() -> process(jobId));
    }
  }

  void process(long jobId) {
    try { run(jobId); } finally { inFlight.remove(jobId); }
  }

  private void run(long jobId) {
    int claimed = db.update("update ai_job set status='PROCESSING', started_at=UTC_TIMESTAMP(6) where id=? and status='QUEUED'", jobId);
    if (claimed == 0) return;
    Map<String, Object> job = db.queryForMap("select id,encounter_id,subject_id,requested_by from ai_job where id=?", jobId);
    long noteId = ((Number) job.get("subject_id")).longValue();
    long encounterId = ((Number) job.get("encounter_id")).longValue();
    long actor = ((Number) job.get("requested_by")).longValue();
    if (!nerEnabled) { fail(jobId, encounterId, actor, "WORKER_UNAVAILABLE", "NER is turned off on this server."); return; }
    if (token == null || token.isBlank()) {
      log.warn("nlp-worker token not configured — skipping note entity extraction");
      fail(jobId, encounterId, actor, "WORKER_UNAVAILABLE", "NLP worker token is not configured on this server.");
      return;
    }
    try {
      Map<String, Object> note = db.queryForMap("select body,author_id from clinical_note where id=?", noteId);
      String text = String.valueOf(note.get("body"));
      long doctor = actor;
      try { doctor = ((Number) note.get("author_id")).longValue(); } catch (Exception ignored) { }
      HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url + "/extract"))
          .timeout(Duration.ofSeconds(timeoutSeconds))
          .header("Content-Type", "application/json")
          .header("X-Aeris-Worker-Token", token)
          .header("Authorization", "Bearer " + token)
          .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(Map.of("jobId", jobId, "noteId", noteId, "text", text))));
      HttpResponse<String> response = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        fail(jobId, encounterId, actor, "WORKER_ERROR", "NER service returned HTTP " + response.statusCode());
        return;
      }
      Map<String, Object> parsed;
      try { parsed = MAPPER.readValue(response.body(), Map.class); } catch (Exception e) { parsed = Map.of(); }
      Object mv = parsed.get("modelVersion");
      if (mv == null) mv = parsed.get("model_version");
      String modelVersion = mv == null ? "ner-v1" : String.valueOf(mv);
      Object entities = parsed.get("entities");
      if (entities instanceof List<?> list && !list.isEmpty()) {
        try {
          List<EntityItem> items = new ArrayList<>();
          for (Object o : list) {
            if (!(o instanceof Map<?, ?> raw)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) raw;
            items.add(new EntityItem(
                String.valueOf(m.getOrDefault("type", "ENTITY")),
                String.valueOf(m.getOrDefault("text", "")),
                m.get("normalized") == null ? null : String.valueOf(m.get("normalized")),
                Boolean.TRUE.equals(m.get("negation")),
                Boolean.TRUE.equals(m.get("uncertainty")),
                m.get("temporality") == null ? null : String.valueOf(m.get("temporality")),
                m.get("section") == null ? null : String.valueOf(m.get("section")),
                m.get("startOffset") instanceof Number n ? n.intValue() : (m.get("start_offset") instanceof Number n2 ? n2.intValue() : null),
                m.get("endOffset") instanceof Number n ? n.intValue() : (m.get("end_offset") instanceof Number n2 ? n2.intValue() : null),
                m.get("confidence") instanceof Number n ? n.doubleValue() : null));
          }
          EntityBatch batch = new EntityBatch(modelVersion, items);
          replaceForNote(doctor, noteId, batch);
        } catch (Exception e) {
          log.warn("NER entity store failed for note {}: {}", noteId, e.getMessage());
        }
      }
      tx.executeWithoutResult(s -> {
        db.update("update ai_job set status='COMPLETED',model_version=?,completed_at=UTC_TIMESTAMP(6),error_code=null,error_message=null where id=?",
            modelVersion, jobId);
        db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,?,?,? from app_user where id=?",
            actor, "NOTE_NER_COMPLETED", "ai_job", jobId, Json.write(Map.of("noteId", noteId, "modelVersion", modelVersion)), actor);
      });
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      db.update("update ai_job set status='QUEUED' where id=? and status='PROCESSING'", jobId);
    } catch (Exception e) {
      log.warn("NER job {} failed: {}", jobId, e.getMessage());
      fail(jobId, encounterId, actor, "WORKER_UNAVAILABLE", "The NER service is unavailable (" + e.getMessage() + ").");
    }
  }

  private void fail(long jobId, long encounterId, long actor, String code, String message) {
    tx.executeWithoutResult(s -> {
      db.update("update ai_job set status='FAILED',error_code=?,error_message=?,completed_at=UTC_TIMESTAMP(6) where id=?", code, message, jobId);
      db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,?,?,? from app_user where id=?",
          actor, "NOTE_NER_FAILED", "ai_job", jobId, Json.write(Map.of("jobId", jobId, "code", code)), actor);
    });
  }

  private void saveSuggestedGuidelines(long encounterId, long noteId, String triggerEntity, List<Map<String, Object>> guidelines) {
    try {
      for (Map<String, Object> chunk : guidelines) {
        long chunkId = ((Number) chunk.get("chunkId")).longValue();
        double score = chunk.get("score") != null ? ((Number) chunk.get("score")).doubleValue() : 0.0;

        db.update("insert ignore into note_guideline_suggestion (note_id, encounter_id, chunk_id, trigger_entity, relevance_score) "
                + "values (?, ?, ?, ?, ?)",
            noteId, encounterId, chunkId, triggerEntity, score);
      }
      log.info("Saved {} guideline suggestions triggered by '{}' for note {}", guidelines.size(), triggerEntity, noteId);
    } catch (Exception e) {
      log.warn("Failed to save guideline suggestions for note {}: {}", noteId, e.getMessage());
    }
  }

  public List<Map<String, Object>> suggestionsForNote(long doctor, long noteId) {
    Map<String, Object> note = scopedNote(doctor, noteId);
    return db.queryForList(
        "select s.id, s.note_id, s.encounter_id, s.chunk_id, s.trigger_entity, s.relevance_score, "
            + "date_format(s.created_at,'%Y-%m-%dT%TZ') as created_at, c.section, c.content, d.title as document_title "
            + "from note_guideline_suggestion s "
            + "join guideline_chunk c on c.id=s.chunk_id "
            + "join guideline_document d on d.id=c.document_id "
            + "where s.note_id=? order by s.relevance_score desc, s.id asc", note.get("id"));
  }
}

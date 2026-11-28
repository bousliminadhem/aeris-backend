package ai.aeris.api.service;

import ai.aeris.api.common.Json;
import ai.aeris.api.repository.EvidenceStore;
import ai.aeris.api.service.CxrWorkerClient.WorkerException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
 * Chest X-ray analysis through the CXR worker (FastAPI, port 8016; model
 * {@code aeris-cxr-m1-densenet121-ens3}, evaluated once on the NIH official test, macro AUROC 0.755).
 *
 * <p>Same lifecycle as {@link AudioAnalysisService}: a job is queued inside the upload
 * transaction and run by a single-thread executor after commit, so the upload never waits
 * for inference. Only frontal PNG/JPEG studies are sent: DICOM is not supported by this model
 * version and LATERAL views are outside its intended use, so those never create a job.
 *
 * <p>Each job ends in one terminal state. COMPLETED and ABSTAINED keep the worker's full JSON in
 * an immutable {@code ai_result}; the Grad-CAM overlays of flagged findings are copied into the
 * evidence store at completion (the worker only keeps recent overlays in memory), so the chart
 * never depends on the worker being up. A re-run is a new job; results are never overwritten.
 */
@Service
public class ImagingAnalysisService {
  public static final String FEATURE = "CHEST_XRAY";
  public static final String SUBJECT = "imaging_study";
  /** Uploads the worker decodes; DICOM is accepted for storage but not analysed in this version. */
  public static final Set<String> ANALYSABLE_TYPES = Set.of("image/png", "image/jpeg");
  private static final Logger log = LoggerFactory.getLogger(ImagingAnalysisService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final JdbcTemplate db;
  private final EvidenceStore store;
  private final TransactionTemplate tx;
  private final CxrWorkerClient worker;
  private final boolean enabled;
  private final boolean simulationEnabled;
  private final long[] backoffMs;
  private final int timeoutSeconds;
  private final boolean recoverOnStart;
  private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
    Thread t = new Thread(r, "imaging-analysis");
    t.setDaemon(true);
    return t;
  });
  private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
    Thread t = new Thread(r, "imaging-analysis-sweep");
    t.setDaemon(true);
    return t;
  });
  private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

  public ImagingAnalysisService(JdbcTemplate db, EvidenceStore store, PlatformTransactionManager txManager, CxrWorkerClient worker,
      @Value("${aeris.cxr-worker.enabled:true}") boolean enabled,
      @Value("${aeris.cxr-worker.retry-backoff-ms:3000,10000,30000}") long[] backoffMs,
      @Value("${aeris.cxr-worker.timeout-seconds:60}") int timeoutSeconds,
      @Value("${aeris.cxr-worker.recover-on-start:true}") boolean recoverOnStart,
      @Value("${aeris.cxr-worker.simulation.enabled:false}") boolean simulationEnabled) {
    this.db = db;
    this.store = store;
    this.tx = new TransactionTemplate(txManager);
    this.worker = worker;
    this.enabled = enabled;
    this.simulationEnabled = simulationEnabled;
    this.backoffMs = backoffMs;
    this.timeoutSeconds = timeoutSeconds;
    this.recoverOnStart = recoverOnStart;
  }

  // ------------------------------------------------------------------ queueing

  /** Why a study is not sent to the model, or null when it is analysable. */
  public static String notAnalysableReason(String contentType, String viewPosition) {
    if (!ANALYSABLE_TYPES.contains(contentType)) return "DICOM_NOT_SUPPORTED";
    if ("LATERAL".equals(viewPosition)) return "LATERAL_VIEW";
    return null;
  }

  /**
   * Queues analysis of a chest study. Idempotent: an existing pending or finished job is returned.
   * Returns null for studies the model does not analyse (DICOM, LATERAL). Call inside the transaction
   * that wrote the study; the job starts once it commits.
   */
  public Long enqueue(long imagingId, long actor) {
    Map<String,Object> study = db.queryForMap("select id,encounter_id,content_type,view_position from imaging_study where id=? for update", imagingId);
    if (notAnalysableReason((String) study.get("content_type"), (String) study.get("view_position")) != null) return null;
    List<Map<String,Object>> existing = db.queryForList(
      "select id from ai_job where feature_key=? and subject_type=? and subject_id=? and status<>'FAILED' order by id desc limit 1",
      FEATURE, SUBJECT, imagingId);
    if (!existing.isEmpty()) return ((Number) existing.get(0).get("id")).longValue();
    long encounterId = ((Number) study.get("encounter_id")).longValue();
    var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
    db.update(c -> {
      var s = c.prepareStatement("insert into ai_job(encounter_id,feature_key,subject_type,subject_id,requested_by,status) values(?,?,?,?,?,'QUEUED')",
        java.sql.Statement.RETURN_GENERATED_KEYS);
      s.setLong(1, encounterId); s.setString(2, FEATURE); s.setString(3, SUBJECT); s.setLong(4, imagingId); s.setLong(5, actor);
      return s;
    }, key);
    long jobId = key.getKey().longValue();
    audit(actor, "IMAGING_ANALYSIS_QUEUED", jobId, Map.of("imagingId", imagingId));
    submitAfterCommit(jobId);
    return jobId;
  }

  /** Create a visibly synthetic result for demo use when no real analysis exists. */
  public Map<String,Object> simulate(long imagingId, long actor, String preset) {
    if (!simulationEnabled) throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "CXR simulation is disabled");
    if (!Set.of("PNEUMONIA", "PNEUMOTHORAX", "CLEAR").contains(preset)) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, "Unsupported simulation preset");
    }
    try {
      return tx.execute(status -> {
        Map<String,Object> study = db.queryForMap("select id,encounter_id,content_type,view_position from imaging_study where id=? for update", imagingId);
        if (notAnalysableReason((String) study.get("content_type"), (String) study.get("view_position")) != null) {
          throw new org.springframework.web.server.ResponseStatusException(
              org.springframework.http.HttpStatus.CONFLICT, "This study cannot be used for the CXR demo");
        }
        List<Map<String,Object>> existing = db.queryForList(
            "select id,status from ai_job where feature_key=? and subject_type=? and subject_id=? order by id desc limit 1",
            FEATURE, SUBJECT, imagingId);
        if (!existing.isEmpty() && !"FAILED".equals(existing.get(0).get("status"))) {
          throw new org.springframework.web.server.ResponseStatusException(
              org.springframework.http.HttpStatus.CONFLICT, "An analysis already exists for this image");
        }
        long encounterId = ((Number) study.get("encounter_id")).longValue();
        Long organizationId = db.queryForObject("select organization_id from app_user where id=?", Long.class, actor);
        Long authorized = db.queryForObject("select count(*) from encounter where id=? and doctor_id=? and organization_id=?", Long.class, encounterId, actor, organizationId);
        if (authorized == null || authorized == 0) throw new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.NOT_FOUND, "Study not found");

        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.update(c -> {
          var s = c.prepareStatement("insert into ai_job(encounter_id,feature_key,subject_type,subject_id,requested_by,status,model_version,completed_at) values(?,?,?,?,?,'COMPLETED','SIMULATED-CXR-v1',UTC_TIMESTAMP(6))", java.sql.Statement.RETURN_GENERATED_KEYS);
          s.setLong(1, encounterId); s.setString(2, FEATURE); s.setString(3, SUBJECT); s.setLong(4, imagingId); s.setLong(5, actor);
          return s;
        }, key);
        long jobId = key.getKey().longValue();
        List<Map<String,Object>> findings = syntheticFindings(preset);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("status", "COMPLETED"); result.put("jobId", String.valueOf(jobId));
        result.put("modelVersion", "SIMULATED-CXR-v1"); result.put("preprocessingVersion", "synthetic-fixture-v1");
        result.put("findings", findings); result.put("qualityFlags", List.of()); result.put("heatmapRefs", List.of());
        result.put("simulated", true); result.put("simulationPreset", preset);
        Map<String,Object> refs = Map.of("imaging_study_id", imagingId, "simulated", true, "simulationPreset", preset);
        db.update("insert into ai_result(job_id,source_refs,result_json) values(?,?,?)", jobId, Json.write(refs), Json.write(result));
        db.update("update imaging_study set status='READY' where id=?", imagingId);
        Map<String,Object> details = Map.of("imagingId", imagingId, "jobId", jobId, "simulated", true, "preset", preset);
        event(encounterId, actor, "IMAGING_ANALYZED", "Synthetic CXR demo result", Json.write(details));
        audit(actor, "IMAGING_SIMULATED", jobId, details);
        return Map.of("jobId", jobId, "status", "COMPLETED", "modelVersion", "SIMULATED-CXR-v1", "simulated", true);
      });
    } catch (org.springframework.dao.DuplicateKeyException e) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.CONFLICT, "An analysis already exists for this image");
    }
  }

  private List<Map<String,Object>> syntheticFindings(String preset) {
    Map<String,Double> probs = switch (preset) {
      case "PNEUMONIA" -> Map.of("Pneumonia", .86, "Pneumothorax", .07, "Atelectasis", .22, "Consolidation", .71, "Edema", .11);
      case "PNEUMOTHORAX" -> Map.of("Pneumonia", .09, "Pneumothorax", .88, "Atelectasis", .18, "Consolidation", .12, "Edema", .08);
      default -> Map.of("Pneumonia", .08, "Pneumothorax", .06, "Atelectasis", .11, "Consolidation", .07, "Edema", .09);
    };
    List<Map<String,Object>> out = new ArrayList<>();
    for (String name : CxrResult.TARGETS) {
      double p = probs.get(name), threshold = .5;
      out.add(Map.of("name", name, "probability", p, "score", p, "threshold", threshold,
          "label", p >= threshold ? "positive" : "negative", "calibrated", false, "simulated", true));
    }
    return out;
  }

  public Map<String,Object> latestJob(long imagingId) {
    List<Map<String,Object>> rows = db.queryForList(
      "select id,status from ai_job where feature_key=? and subject_type=? and subject_id=? order by id desc limit 1", FEATURE, SUBJECT, imagingId);
    return rows.isEmpty() ? null : rows.get(0);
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

  @EventListener(ApplicationReadyEvent.class)
  void recover() {
    if (!recoverOnStart) return;
    sweeper.scheduleWithFixedDelay(this::sweep, 0, 60, TimeUnit.SECONDS);
  }

  /** Resumes abandoned jobs (stale QUEUED/PROCESSING) without stealing live work; the claim in run() prevents doubles. */
  void sweep() {
    try {
      long backoffTotal = 0;
      for (long b : backoffMs) backoffTotal += b / 1000;
      long staleProcessing = (timeoutSeconds + 10L) * (backoffMs.length + 1) + backoffTotal + 60;
      db.update("update ai_job set status='QUEUED' where feature_key=? and status='PROCESSING' and started_at < UTC_TIMESTAMP(6) - interval ? second",
        FEATURE, staleProcessing);
      List<Long> queued = db.queryForList(
        "select id from ai_job where feature_key=? and status='QUEUED' and requested_at < UTC_TIMESTAMP(6) - interval 60 second order by id", Long.class, FEATURE);
      int resumed = 0;
      for (Long id : queued) if (inFlight.add(id)) { executor.submit(() -> process(id)); resumed++; }
      if (resumed > 0) log.info("Resuming {} abandoned imaging analysis job(s)", resumed);
    } catch (Exception e) {
      log.warn("Imaging job sweep failed: {}", e.getMessage());
    }
  }

  @PreDestroy
  void stop() {
    sweeper.shutdownNow();
    executor.shutdownNow();
    try { executor.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
  }

  // ---------------------------------------------------------------- processing

  void process(long jobId) {
    try { run(jobId); } finally { inFlight.remove(jobId); }
  }

  private void run(long jobId) {
    int claimed = db.update("update ai_job set status='PROCESSING', started_at=UTC_TIMESTAMP(6) where id=? and status='QUEUED'", jobId);
    if (claimed == 0) return;
    Map<String,Object> job = db.queryForMap(
      "select j.id,j.encounter_id,j.subject_id,j.requested_by,i.content_type,i.file_ref from ai_job j join imaging_study i on i.id=j.subject_id where j.id=?", jobId);
    if (!enabled) { fail(job, "WORKER_UNAVAILABLE", "Imaging analysis is turned off on this server."); return; }
    try {
      Path original = store.resolve((String) job.get("file_ref"));
      if (original == null || !Files.exists(original)) throw new WorkerException(false, "FILE_MISSING", "The stored image could not be found.");
      byte[] bytes = Files.readAllBytes(original);
      String contentType = (String) job.get("content_type");
      String fileName = "study." + (contentType.equals("image/png") ? "png" : "jpg");
      String body = null;
      WorkerException last = null;
      for (int attempt = 0; attempt <= backoffMs.length; attempt++) {
        if (attempt > 0) Thread.sleep(backoffMs[attempt - 1]);
        db.update("update ai_job set attempts=attempts+1 where id=?", jobId);
        try {
          worker.checkReady();
          body = worker.predict(bytes, fileName, contentType, jobId);
          break;
        } catch (WorkerException e) {
          if (!e.retryable) throw e;
          last = e;
          log.info("Imaging job {} attempt {} not done: {}", jobId, attempt + 1, e.getMessage());
        }
      }
      if (body == null) throw new WorkerException(false, "WORKER_UNAVAILABLE",
        "The imaging analysis service is unavailable" + (last == null ? "." : " (" + last.getMessage() + ")."));
      CxrResult result = CxrResult.parse(body, jobId);
      complete(job, result, copyOverlays(job, result));
    } catch (WorkerException e) {
      fail(job, e.code, e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      db.update("update ai_job set status='QUEUED' where id=? and status='PROCESSING'", jobId);
    } catch (Exception e) {
      log.warn("Imaging job {} failed unexpectedly", jobId, e);
      fail(job, "INTERNAL_ERROR", "The analysis could not be completed.");
    }
  }

  /**
   * Copies the overlays of flagged findings into the evidence store. An overlay that cannot be
   * fetched is skipped (the result stands; the chart shows "overlay unavailable"), never retried.
   */
  private Map<String,String> copyOverlays(Map<String,Object> job, CxrResult result) throws InterruptedException {
    Map<String,String> refs = new LinkedHashMap<>();
    long encounterId = ((Number) job.get("encounter_id")).longValue();
    for (String finding : result.flaggedFindings()) {
      try {
        byte[] png = worker.heatmap(result.workerJobId(), finding);
        refs.put(finding, store.saveBytes("heatmaps", encounterId, "png", png));
      } catch (WorkerException | java.io.IOException e) {
        log.info("Imaging job {}: overlay for {} not stored ({})", job.get("id"), finding, e.getMessage());
      }
    }
    return refs;
  }

  private void complete(Map<String,Object> job, CxrResult result, Map<String,String> overlays) {
    long jobId = ((Number) job.get("id")).longValue();
    long encounterId = ((Number) job.get("encounter_id")).longValue();
    long imagingId = ((Number) job.get("subject_id")).longValue();
    long actor = ((Number) job.get("requested_by")).longValue();
    Map<String,Object> refs = new LinkedHashMap<>();
    refs.put("imaging_study_id", imagingId);
    refs.put("input_sha256", result.inputHash());
    refs.put("worker_job_id", result.workerJobId());
    refs.put("heatmaps", overlays);
    tx.executeWithoutResult(s -> {
      db.update("insert into ai_result(job_id,source_refs,result_json) values(?,?,?)", jobId, Json.write(refs), result.raw());
      db.update("update ai_job set status=?,model_version=?,completed_at=UTC_TIMESTAMP(6),error_code=null,error_message=null where id=?",
        result.status(), result.modelVersion(), jobId);
      db.update("update imaging_study set status='READY' where id=?", imagingId);
      Map<String,Object> detail = new LinkedHashMap<>();
      detail.put("imagingId", imagingId);
      detail.put("jobId", jobId);
      detail.put("status", result.status());
      detail.put("modelVersion", result.modelVersion());
      detail.put("flagged", result.flaggedFindings());
      event(encounterId, actor, "IMAGING_ANALYZED",
        result.status().equals("ABSTAINED") ? "Chest image not analysable" : "Chest image analysed", Json.write(detail));
      audit(actor, "IMAGING_ANALYZED", jobId, detail);
    });
  }

  private void fail(Map<String,Object> job, String code, String message) {
    long jobId = ((Number) job.get("id")).longValue();
    long encounterId = ((Number) job.get("encounter_id")).longValue();
    long actor = ((Number) job.get("requested_by")).longValue();
    Map<String,Object> detail = new LinkedHashMap<>();
    detail.put("imagingId", job.get("subject_id"));
    detail.put("jobId", jobId);
    detail.put("code", code);
    tx.executeWithoutResult(s -> {
      db.update("update ai_job set status='FAILED',error_code=?,error_message=?,completed_at=UTC_TIMESTAMP(6) where id=?", code, message, jobId);
      event(encounterId, actor, "IMAGING_ANALYSIS_FAILED", "Chest image analysis failed", Json.write(detail));
      audit(actor, "IMAGING_ANALYSIS_FAILED", jobId, detail);
    });
  }

  private void event(long encounterId, long actor, String type, String label, String details) {
    db.update("insert into encounter_event(encounter_id,organization_id,actor_id,event_type,label,details_json) select id,organization_id,?,?,?,? from encounter where id=?",
      actor, type, label, details, encounterId);
  }

  private void audit(long actor, String action, long jobId, Map<String,Object> detail) {
    db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,?,?,? from app_user where id=?",
      actor, action, "ai_job", jobId, Json.write(detail), actor);
  }

  // ------------------------------------------------------------------- status

  private volatile Map<String,Object> cachedStatus;
  private volatile Instant cachedAt = Instant.EPOCH;

  /** Live worker readiness for the model page (cached 15 s). Never exposes the URL or token. */
  public Map<String,Object> workerStatus() {
    if (cachedStatus != null && cachedAt.isAfter(Instant.now().minusSeconds(15))) return cachedStatus;
    Map<String,Object> out = new LinkedHashMap<>();
    out.put("enabled", enabled);
    if (enabled) out.putAll(worker.readiness());
    else { out.put("state", "UNAVAILABLE"); out.put("modelVersion", null); }
    out.put("checkedAt", Instant.now().toString());
    out.put("queued", db.queryForObject("select count(*) from ai_job where feature_key=? and status in ('QUEUED','PROCESSING')", Long.class, FEATURE));
    cachedStatus = out;
    cachedAt = Instant.now();
    return out;
  }

  // -------------------------------------------------------------- chart views

  /** Latest analysis per study of an encounter, keyed by imaging id. {@code full} = clinician view. */
  public Map<Long,Map<String,Object>> analysesFor(long encounterId, boolean full) {
    List<Map<String,Object>> rows = db.queryForList(
      "select j.id,j.subject_id,j.status,j.model_version,j.error_code,j.error_message,"
      + "date_format(j.requested_at,'%Y-%m-%dT%TZ') as requested_at,date_format(j.completed_at,'%Y-%m-%dT%TZ') as completed_at,"
      + "r.result_json,r.source_refs from ai_job j left join ai_result r on r.job_id=j.id "
      + "where j.encounter_id=? and j.feature_key=? and j.subject_type=? order by j.id desc", encounterId, FEATURE, SUBJECT);
    Map<Long,Map<String,Object>> out = new LinkedHashMap<>();
    for (Map<String,Object> row : rows) {
      long imagingId = ((Number) row.get("subject_id")).longValue();
      if (!out.containsKey(imagingId)) out.put(imagingId, view(row, imagingId, full));
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private Map<String,Object> view(Map<String,Object> row, long imagingId, boolean full) {
    Map<String,Object> v = new LinkedHashMap<>();
    v.put("jobId", row.get("id"));
    v.put("status", row.get("status"));
    v.put("modelVersion", row.get("model_version"));
    v.put("requestedAt", row.get("requested_at"));
    v.put("completedAt", row.get("completed_at"));
    v.put("errorCode", row.get("error_code"));
    v.put("errorMessage", row.get("error_message"));
    Map<String,Object> result = readJson(row.get("result_json"));
    Map<String,Object> refs = readJson(row.get("source_refs"));
    List<String> flagged = new ArrayList<>();
    if (result != null && result.get("findings") instanceof List<?> fs) {
      for (Object o : fs) if (o instanceof Map<?,?> f && "positive".equals(f.get("label")) && CxrResult.TARGETS.contains(String.valueOf(f.get("name")))) flagged.add(String.valueOf(f.get("name")));
    }
    v.put("flagged", flagged);
    boolean simulated = result != null && Boolean.TRUE.equals(result.get("simulated"));
    v.put("summaryText", simulated
        ? "Synthetic example flags: " + (flagged.isEmpty() ? "none" : String.join(", ", flagged)) + ". Not an image interpretation."
        : CxrResult.sentence(String.valueOf(row.get("status")), flagged, String.valueOf(row.get("error_code"))));
    if (full && result != null) {
      v.put("findings", result.getOrDefault("findings", List.of()));
      v.put("simulated", simulated);
      if (simulated) v.put("simulationNotice", "SIMULATED DEMO DATA — not an image interpretation");
      v.put("qualityFlags", result.getOrDefault("qualityFlags", List.of()));
      v.put("preprocessingVersion", result.get("preprocessingVersion"));
      v.put("inputSha256", result.get("inputHash"));
      v.put("latencyMs", result.get("latencyMs"));
      Map<String,Object> maps = refs != null && refs.get("heatmaps") instanceof Map<?,?> h ? (Map<String,Object>) h : Map.of();
      List<Map<String,Object>> overlays = new ArrayList<>();
      for (String finding : flagged) {
        Map<String,Object> o = new LinkedHashMap<>();
        o.put("finding", finding);
        o.put("available", maps.containsKey(finding));
        if (maps.containsKey(finding)) o.put("path", "doctor/me/media/imaging/" + imagingId + "/heatmaps/" + finding);
        overlays.add(o);
      }
      v.put("overlays", overlays);
      v.put("intendedUse", "Research prototype. Flags frontal chest radiographs for clinician review; not a diagnosis.");
    }
    if (!full) { v.remove("errorMessage"); v.remove("requestedAt"); }
    return v;
  }

  /** File reference of a stored overlay for the latest finished analysis of a study, or null. */
  @SuppressWarnings("unchecked")
  public String overlayRef(long imagingId, String finding) {
    List<Map<String,Object>> rows = db.queryForList(
      "select r.source_refs from ai_job j join ai_result r on r.job_id=j.id where j.feature_key=? and j.subject_type=? and j.subject_id=? order by j.id desc limit 1",
      FEATURE, SUBJECT, imagingId);
    if (rows.isEmpty()) return null;
    Map<String,Object> refs = readJson(rows.get(0).get("source_refs"));
    if (refs == null || !(refs.get("heatmaps") instanceof Map<?,?> h)) return null;
    Object ref = ((Map<String,Object>) h).get(finding);
    return ref == null ? null : String.valueOf(ref);
  }

  public static List<Map<String,Object>> withAnalyses(List<Map<String,Object>> imaging, Map<Long,Map<String,Object>> analyses) {
    List<Map<String,Object>> out = new ArrayList<>(imaging.size());
    for (Map<String,Object> row : imaging) {
      Map<String,Object> copy = new LinkedHashMap<>(row);
      long id = ((Number) row.get("id")).longValue();
      copy.put("analysis", analyses.get(id));
      copy.put("analysisSkipped", notAnalysableReason((String) row.get("content_type"), (String) row.get("view_position")));
      out.add(copy);
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Map<String,Object> readJson(Object raw) {
    if (raw == null) return null;
    try { return MAPPER.readValue(String.valueOf(raw), Map.class); } catch (Exception e) { return null; }
  }
}

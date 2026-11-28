package ai.aeris.api.service;

import ai.aeris.api.common.Json;
import ai.aeris.api.repository.EvidenceStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
 * Lung-sound analysis through the respiratory-audio worker (FastAPI, port 8012).
 *
 * <p>Only AUSCULTATION recordings are queued; VOICE is never sent. Jobs are queued
 * inside the upload transaction and handed to a single-thread executor after commit,
 * so the upload request never waits for inference (~26 s on CPU) and the worker,
 * which holds one model lock, receives one request at a time. Only the audio bytes,
 * the stethoscope and the job id leave the API: no patient identifiers.
 *
 * <p>Each job ends in exactly one terminal state. COMPLETED and ABSTAINED store the
 * worker's full JSON in an immutable {@code ai_result}; FAILED stores the worker's
 * error code. 5xx, NOT_READY, timeouts and refused connections retry with backoff;
 * other 4xx answers fail at once. A re-run is a new job; results are never overwritten.
 */
@Service
public class AudioAnalysisService {
  public static final String FEATURE = "RESPIRATORY_AUDIO";
  public static final String SUBJECT = "audio_recording";
  /** Stethoscopes the worker knows; anything else is sent as "unknown" (no device field). */
  public static final Set<String> DEVICES = Set.of("Litt3200", "LittC2SE", "Meditron", "AKGC417L");
  /** Formats the worker decodes directly; the others are converted to WAV with ffmpeg first. */
  private static final Set<String> NATIVE_TYPES = Set.of("audio/wav", "audio/wave", "audio/x-wav", "audio/mpeg");
  private static final Logger log = LoggerFactory.getLogger(AudioAnalysisService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final JdbcTemplate db;
  private final EvidenceStore store;
  private final TransactionTemplate tx;
  private final String url;
  private final String token;
  private final int timeoutSeconds;
  private final boolean enabled;
  private final boolean simulationEnabled;
  private final long[] backoffMs;
  private final boolean recoverOnStart;
  private final String ffmpeg;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
    Thread t = new Thread(r, "audio-analysis");
    t.setDaemon(true);
    return t;
  });
  private final java.util.concurrent.ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
    Thread t = new Thread(r, "audio-analysis-sweep");
    t.setDaemon(true);
    return t;
  });
  /** Job ids already handed to this instance's executor. */
  private final java.util.Set<Long> inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();

  public AudioAnalysisService(JdbcTemplate db, EvidenceStore store, PlatformTransactionManager txManager,
      @Value("${aeris.audio-worker.url:http://localhost:8012}") String url,
      @Value("${aeris.audio-worker.token:}") String token,
      @Value("${aeris.audio-worker.timeout-seconds:180}") int timeoutSeconds,
      @Value("${aeris.audio-worker.enabled:true}") boolean enabled,
      @Value("${aeris.audio-worker.retry-backoff-ms:3000,10000,30000}") long[] backoffMs,
      @Value("${aeris.audio-worker.recover-on-start:true}") boolean recoverOnStart,
      @Value("${aeris.audio-worker.ffmpeg:ffmpeg}") String ffmpeg,
      @Value("${aeris.audio-worker.simulation.enabled:false}") boolean simulationEnabled) {
    this.db = db;
    this.store = store;
    this.tx = new TransactionTemplate(txManager);
    this.url = url.replaceAll("/+$", "");
    this.token = token == null ? "" : token.trim();
    this.timeoutSeconds = timeoutSeconds;
    this.enabled = enabled;
    this.backoffMs = backoffMs;
    this.recoverOnStart = recoverOnStart;
    this.ffmpeg = ffmpeg;
    this.simulationEnabled = simulationEnabled;
  }

  // ------------------------------------------------------------------ queueing

  /**
   * Queues analysis of a lung-sound recording. Idempotent: an existing job that is
   * pending or finished for this recording is returned instead of a new one. VOICE
   * recordings return null. Call inside the transaction that wrote the recording;
   * the job only starts once that transaction commits.
   */
  public Long enqueue(long audioId, long actor) {
    Map<String,Object> rec = db.queryForMap("select id,encounter_id,kind from audio_recording where id=?", audioId);
    if (!"AUSCULTATION".equals(rec.get("kind"))) return null;
    List<Map<String,Object>> existing = db.queryForList(
      "select id,status from ai_job where feature_key=? and subject_type=? and subject_id=? and status<>'FAILED' order by id desc limit 1",
      FEATURE, SUBJECT, audioId);
    if (!existing.isEmpty()) return ((Number) existing.get(0).get("id")).longValue();
    long encounterId = ((Number) rec.get("encounter_id")).longValue();
    var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
    db.update(c -> {
      var s = c.prepareStatement("insert into ai_job(encounter_id,feature_key,subject_type,subject_id,requested_by,status) values(?,?,?,?,?,'QUEUED')",
        java.sql.Statement.RETURN_GENERATED_KEYS);
      s.setLong(1, encounterId); s.setString(2, FEATURE); s.setString(3, SUBJECT); s.setLong(4, audioId); s.setLong(5, actor);
      return s;
    }, key);
    long jobId = key.getKey().longValue();
    db.update("insert into audit_event(organization_id,actor_id,action,subject_type,subject_id,details_json) select organization_id,?,?,?,?,? from app_user where id=?",
      actor, "AUDIO_ANALYSIS_QUEUED", "ai_job", jobId, Json.write(Map.of("audioId", audioId)), actor);
    submitAfterCommit(jobId);
    return jobId;
  }

  /** Latest job for a recording, used by the re-run endpoint. */
  public Map<String,Object> latestJob(long audioId) {
    List<Map<String,Object>> rows = db.queryForList(
      "select id,status from ai_job where feature_key=? and subject_type=? and subject_id=? order by id desc limit 1", FEATURE, SUBJECT, audioId);
    return rows.isEmpty() ? null : rows.get(0);
  }

  /** Re-queues a recording whose latest job FAILED: a new job, the old one stays as history. */
  public long rerun(long audioId, long actor) {
    Long job = enqueue(audioId, actor);
    if (job == null) throw new IllegalStateException("Voice recordings are not analysed");
    return job;
  }

  /** Store a synthetic lung-sound fixture against an existing auscultation recording; never calls the worker. */
  public Map<String,Object> simulate(long encounterId, long audioId, long actor, String preset) {
    if (!simulationEnabled) throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Lung-sound simulation is disabled");
    if (!Set.of("WHEEZES", "CRACKLES", "CLEAR").contains(preset)) throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.BAD_REQUEST, "Unsupported lung-sound demo preset");
    return tx.execute(status -> {
      Map<String,Object> audio = db.queryForMap("select id,encounter_id,kind,device from audio_recording where id=? and encounter_id=? for update", audioId, encounterId);
      if (!"AUSCULTATION".equals(audio.get("kind"))) throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.CONFLICT, "Only lung-sound recordings can use this demo");
      List<Map<String,Object>> existing = db.queryForList("select id,status from ai_job where feature_key=? and subject_type=? and subject_id=? order by id desc limit 1", FEATURE, SUBJECT, audioId);
      if (!existing.isEmpty() && !"FAILED".equals(existing.get(0).get("status"))) throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.CONFLICT, "An analysis already exists for this recording");
      Long organizationId = db.queryForObject("select organization_id from app_user where id=?", Long.class, actor);
      Long authorized = db.queryForObject("select count(*) from encounter where id=? and doctor_id=? and organization_id=?", Long.class, encounterId, actor, organizationId);
      if (authorized == null || authorized == 0) throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.NOT_FOUND, "Recording not found");
      var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
      db.update(c -> { var s = c.prepareStatement("insert into ai_job(encounter_id,feature_key,subject_type,subject_id,requested_by,status,model_version,completed_at) values(?,?,?,?,?,'COMPLETED','SIMULATED-AUDIO-v1',UTC_TIMESTAMP(6))", java.sql.Statement.RETURN_GENERATED_KEYS);
        s.setLong(1, encounterId); s.setString(2, FEATURE); s.setString(3, SUBJECT); s.setLong(4, audioId); s.setLong(5, actor); return s; }, key);
      long jobId = key.getKey().longValue();
      boolean wheezes = "WHEEZES".equals(preset), crackles = "CRACKLES".equals(preset);
      Map<String,Object> summary = Map.of("wheezes_present", wheezes, "crackles_present", crackles,
          "low_confidence_outputs", List.of(), "segments", List.of());
      Map<String,Object> result = new LinkedHashMap<>(); result.put("status", "COMPLETED"); result.put("job_id", String.valueOf(jobId));
      result.put("provenance", Map.of("model_version", "SIMULATED-AUDIO-v1")); result.put("recording_summary", summary);
      result.put("device", audio.get("device")); result.put("device_validated", false); result.put("segments", List.of());
      result.put("quality", Map.of("duration_s", 0)); result.put("intended_use", "Interface and assistant-citation demo only; not for clinical use.");
      result.put("simulated", true); result.put("simulation_preset", preset);
      Map<String,Object> refs = Map.of("audio_recording_id", audioId, "simulated", true, "simulation_preset", preset);
      String body = Json.write(result);
      db.update("insert into ai_result(job_id,source_refs,result_json) values(?,?,?)", jobId, Json.write(refs), body);
      db.update("update audio_recording set status='READY' where id=?", audioId);
      Map<String,Object> detail = Map.of("audioId", audioId, "jobId", jobId, "simulated", true, "preset", preset);
      event(encounterId, actor, "AUDIO_ANALYZED", "Synthetic lung-sound demo result", Json.write(detail)); audit(actor, "AUDIO_SIMULATED", jobId, detail);
      return Map.of("jobId", jobId, "status", "COMPLETED", "modelVersion", "SIMULATED-AUDIO-v1", "simulated", true);
    });
  }

  /** Create a synthetic result directly for an encounter, without requiring or reading an audio file. */
  public Map<String,Object> simulateEncounter(long encounterId, long actor, String preset) {
    if (!simulationEnabled) throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Lung-sound simulation is disabled");
    if (!Set.of("WHEEZES", "CRACKLES", "CLEAR").contains(preset)) throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.BAD_REQUEST, "Unsupported lung-sound demo preset");
    return tx.execute(status -> {
      Long organizationId = db.queryForObject("select organization_id from app_user where id=?", Long.class, actor);
      Long authorized = db.queryForObject("select count(*) from encounter where id=? and doctor_id=? and organization_id=?", Long.class, encounterId, actor, organizationId);
      if (authorized == null || authorized == 0) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "Encounter not found");
      Map<String,Object> result = audioDemoResult(preset, null);
      var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
      db.update(c -> { var s = c.prepareStatement("insert into ai_job(encounter_id,feature_key,subject_type,subject_id,requested_by,status,model_version,completed_at) values(?,?,?,?,?,'COMPLETED','SIMULATED-AUDIO-v1',UTC_TIMESTAMP(6))", java.sql.Statement.RETURN_GENERATED_KEYS);
        s.setLong(1, encounterId); s.setString(2, FEATURE); s.setString(3, "encounter_demo"); s.setLong(4, encounterId); s.setLong(5, actor); return s; }, key);
      long jobId = key.getKey().longValue(); result.put("job_id", String.valueOf(jobId));
      db.update("insert into ai_result(job_id,source_refs,result_json) values(?,?,?)", jobId, Json.write(Map.of("simulated", true, "simulation_preset", preset)), Json.write(result));
      Map<String,Object> detail = Map.of("jobId", jobId, "simulated", true, "preset", preset);
      event(encounterId, actor, "AUDIO_ANALYZED", "Synthetic lung-sound demo result", Json.write(detail)); audit(actor, "AUDIO_SIMULATED", jobId, detail);
      return Map.of("jobId", jobId, "status", "COMPLETED", "modelVersion", "SIMULATED-AUDIO-v1", "simulated", true);
    });
  }

  private Map<String,Object> audioDemoResult(String preset, Object device) {
    boolean wheezes = "WHEEZES".equals(preset), crackles = "CRACKLES".equals(preset);
    Map<String,Object> summary = Map.of("wheezes_present", wheezes, "crackles_present", crackles, "low_confidence_outputs", List.of(), "segments", List.of());
    Map<String,Object> result = new LinkedHashMap<>(); result.put("status", "COMPLETED");
    result.put("provenance", Map.of("model_version", "SIMULATED-AUDIO-v1")); result.put("recording_summary", summary);
    result.put("device", device); result.put("device_validated", false); result.put("segments", List.of());
    result.put("quality", Map.of("duration_s", 0)); result.put("intended_use", "Interface and assistant-citation demo only; not for clinical use.");
    result.put("simulated", true); result.put("simulation_preset", preset); return result;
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

  /**
   * Jobs abandoned by a stopped or crashed API resume: on start and then every minute.
   * Only abandoned jobs are touched (QUEUED for over a minute and not queued here, or
   * PROCESSING for longer than every attempt could take), so a second instance sharing
   * the database never steals live work. The atomic claim in process() prevents doubles.
   */
  @EventListener(ApplicationReadyEvent.class)
  void recover() {
    if (!recoverOnStart) return;
    sweeper.scheduleWithFixedDelay(this::sweep, 0, 60, TimeUnit.SECONDS);
  }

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
      if (resumed > 0) log.info("Resuming {} abandoned lung-sound analysis job(s)", resumed);
    } catch (Exception e) {
      log.warn("Lung-sound job sweep failed: {}", e.getMessage());
    }
  }

  @PreDestroy
  void stop() {
    sweeper.shutdownNow();
    executor.shutdownNow();
    try { executor.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
  }

  // ---------------------------------------------------------------- processing

  /** Thrown for answers that end the job at once (4xx, missing file, bad conversion). */
  static final class Fatal extends Exception {
    final String code;
    Fatal(String code, String message) { super(message); this.code = code; }
  }
  /** Thrown for answers worth retrying (5xx, NOT_READY, timeout, connection refused). */
  static final class Transient extends Exception {
    Transient(String message) { super(message); }
  }

  void process(long jobId) {
    try { run(jobId); } finally { inFlight.remove(jobId); }
  }

  private void run(long jobId) {
    // Claim the job: only one runner moves it from QUEUED to PROCESSING.
    int claimed = db.update("update ai_job set status='PROCESSING', started_at=UTC_TIMESTAMP(6) where id=? and status='QUEUED'", jobId);
    if (claimed == 0) return;
    Map<String,Object> job = db.queryForMap(
      "select j.id,j.encounter_id,j.subject_id,j.subject_type,j.requested_by,a.content_type,a.file_ref,a.device from ai_job j left join audio_recording a on a.id=j.subject_id where j.id=?", jobId);
    if ("encounter_demo".equals(job.get("subject_type"))) { fail(job, "INVALID_SUBJECT", "Synthetic encounter-level audio jobs are not processed by the worker."); return; }
    long audioId = ((Number) job.get("subject_id")).longValue();
    if (!enabled) { fail(job, "WORKER_UNAVAILABLE", "Audio analysis is turned off on this server."); return; }
    Path wav = null;
    try {
      Path original = store.resolve((String) job.get("file_ref"));
      if (original == null || !Files.exists(original)) throw new Fatal("FILE_MISSING", "The stored recording could not be found.");
      String contentType = (String) job.get("content_type");
      Path upload = original;
      if (!NATIVE_TYPES.contains(contentType)) { wav = toWav(original); upload = wav; }
      byte[] bytes = Files.readAllBytes(upload);
      String fileName = "recording." + (upload == original ? extension(original) : "wav");
      String body = null;
      Transient last = null;
      for (int attempt = 0; attempt <= backoffMs.length; attempt++) {
        if (attempt > 0) {
          Thread.sleep(backoffMs[attempt - 1]);
        }
        db.update("update ai_job set attempts=attempts+1 where id=?", jobId);
        try {
          checkReady();
          body = predict(bytes, fileName, (String) job.get("device"), jobId);
          break;
        } catch (Transient e) {
          last = e;
          log.info("Audio job {} attempt {} not done: {}", jobId, attempt + 1, e.getMessage());
        }
      }
      if (body == null) throw new Fatal("WORKER_UNAVAILABLE", "The audio analysis service is unavailable" + (last == null ? "." : " (" + last.getMessage() + ")."));
      complete(job, audioId, body);
    } catch (Fatal e) {
      fail(job, e.code, e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      // The API is shutting down: leave the job for recover() on the next start.
      db.update("update ai_job set status='QUEUED' where id=? and status='PROCESSING'", jobId);
    } catch (Exception e) {
      log.warn("Audio job {} failed unexpectedly", jobId, e);
      fail(job, "INTERNAL_ERROR", "The analysis could not be completed.");
    } finally {
      if (wav != null) try { Files.deleteIfExists(wav); } catch (IOException ignored) { }
    }
  }

  private void checkReady() throws Fatal, Transient, InterruptedException {
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + "/ready")).timeout(Duration.ofSeconds(10)).GET();
    if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
    HttpResponse<String> response = send(request.build());
    if (response.statusCode() == 200) return;
    classify(response);
    throw new IllegalStateException("unreachable");
  }

  private String predict(byte[] bytes, String fileName, String device, long jobId) throws Fatal, Transient, InterruptedException {
    String boundary = "aeris-" + UUID.randomUUID();
    ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length + 1024);
    try {
      writePart(out, boundary, "job_id", String.valueOf(jobId));
      if (device != null && DEVICES.contains(device)) writePart(out, boundary, "device", device);
      out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n"
        + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
      out.write(bytes);
      out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) { throw new IllegalStateException(e); }
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + "/predict/audio"))
      .timeout(Duration.ofSeconds(timeoutSeconds))
      .header("Content-Type", "multipart/form-data; boundary=" + boundary)
      .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
    if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
    HttpResponse<String> response = send(request.build());
    if (response.statusCode() == 200) return response.body();
    classify(response);
    throw new IllegalStateException("unreachable");
  }

  private static void writePart(ByteArrayOutputStream out, String boundary, String name, String value) throws IOException {
    out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n").getBytes(StandardCharsets.UTF_8));
  }

  private HttpResponse<String> send(HttpRequest request) throws Transient, InterruptedException {
    try {
      return http.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (java.net.http.HttpTimeoutException e) {
      throw new Transient("timed out");
    } catch (IOException e) {
      throw new Transient("not reachable");
    }
  }

  /** Maps a non-200 answer to retry (5xx) or fail now (4xx), keeping the worker's error code. */
  private void classify(HttpResponse<String> response) throws Fatal, Transient {
    int status = response.statusCode();
    String code = "WORKER_ERROR";
    try {
      Object detail = MAPPER.readValue(response.body(), Map.class).get("detail");
      if (detail instanceof Map<?,?> map && map.get("code") instanceof String c && c.matches("[A-Z_]{2,40}")) code = c;
    } catch (Exception ignored) { }
    if (status >= 500) throw new Transient(status == 503 ? "model not ready" : "HTTP " + status);
    if (status == 401 || status == 403) throw new Fatal("WORKER_AUTH", "The audio analysis service rejected the server's credentials.");
    throw new Fatal(code, messageFor(code));
  }

  static String messageFor(String code) {
    return switch (code) {
      case "UNSUPPORTED_AUDIO", "CONVERSION_FAILED" -> "This audio format could not be read. Upload a WAV recording.";
      case "RECORDING_TOO_LONG" -> "The recording is longer than 3 minutes. Upload a shorter clip.";
      case "FILE_TOO_LARGE" -> "The file is too large to analyse. Upload a shorter clip.";
      case "EMPTY_FILE" -> "The recording is empty.";
      case "BAD_CYCLES" -> "The breath-cycle marks were not valid.";
      default -> "The analysis service rejected the recording.";
    };
  }

  private Path toWav(Path original) throws Fatal, InterruptedException {
    Path target;
    try { target = Files.createTempFile("aeris-audio-", ".wav"); }
    catch (IOException e) { throw new Fatal("CONVERSION_FAILED", messageFor("CONVERSION_FAILED")); }
    // Mono PCM WAV at the original sample rate: resampling would hide a too-low rate from the worker's quality checks.
    ProcessBuilder pb = new ProcessBuilder(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
      "-i", original.toString(), "-vn", "-ac", "1", "-c:a", "pcm_s16le", target.toString()).redirectErrorStream(true);
    try {
      Process p = pb.start();
      byte[] output = p.getInputStream().readAllBytes();
      if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new Fatal("CONVERSION_FAILED", messageFor("CONVERSION_FAILED")); }
      if (p.exitValue() != 0 || Files.size(target) <= 44) {
        log.info("ffmpeg could not convert an audio upload: {}", new String(output, StandardCharsets.UTF_8).trim());
        Files.deleteIfExists(target);
        throw new Fatal("CONVERSION_FAILED", messageFor("CONVERSION_FAILED"));
      }
      return target;
    } catch (IOException e) {
      try { Files.deleteIfExists(target); } catch (IOException ignored) { }
      throw new Fatal("CONVERSION_FAILED", messageFor("CONVERSION_FAILED"));
    }
  }

  private static String extension(Path path) {
    String name = path.getFileName().toString();
    return name.substring(name.lastIndexOf('.') + 1);
  }

  private void complete(Map<String,Object> job, long audioId, String body) throws Fatal {
    Map<String,Object> result;
    try { result = MAPPER.readValue(body, Map.class); }
    catch (Exception e) { throw new Fatal("BAD_RESPONSE", "The analysis service returned an unreadable answer."); }
    String status = String.valueOf(result.get("status"));
    if (!status.equals("COMPLETED") && !status.equals("ABSTAINED")) throw new Fatal("BAD_RESPONSE", "The analysis service returned an unknown status.");
    Object provenance = result.get("provenance");
    String modelVersion = provenance instanceof Map<?,?> p && p.get("model_version") != null ? String.valueOf(p.get("model_version")) : null;
    if (modelVersion == null) throw new Fatal("BAD_RESPONSE", "The analysis answer has no model version.");
    long jobId = ((Number) job.get("id")).longValue();
    long encounterId = ((Number) job.get("encounter_id")).longValue();
    long actor = ((Number) job.get("requested_by")).longValue();
    Map<String,Object> refs = new LinkedHashMap<>();
    refs.put("audio_recording_id", audioId);
    refs.put("input_sha256", result.get("input_sha256"));
    // The worker measures the decoded length; keep it when the uploader did not give one
    // (some WAV headers report no usable duration to browsers until played through).
    Double measured = result.get("quality") instanceof Map<?,?> q && q.get("duration_s") instanceof Number n ? n.doubleValue() : null;
    tx.executeWithoutResult(s -> {
      db.update("insert into ai_result(job_id,source_refs,result_json) values(?,?,?)", jobId, Json.write(refs), body);
      db.update("update ai_job set status=?,model_version=?,completed_at=UTC_TIMESTAMP(6),error_code=null,error_message=null where id=?", status, modelVersion, jobId);
      db.update("update audio_recording set status='READY',duration_seconds=coalesce(duration_seconds,?) where id=?", measured, audioId);
      Map<String,Object> detail = new LinkedHashMap<>();
      detail.put("audioId", audioId);
      detail.put("jobId", jobId);
      detail.put("status", status);
      detail.put("modelVersion", modelVersion);
      event(encounterId, actor, "AUDIO_ANALYZED",
        status.equals("ABSTAINED") ? "Lung-sound recording not analysable" : "Lung sounds analysed", Json.write(detail));
      audit(actor, "AUDIO_ANALYZED", jobId, detail);
    });
  }

  private void fail(Map<String,Object> job, String code, String message) {
    long jobId = ((Number) job.get("id")).longValue();
    long encounterId = ((Number) job.get("encounter_id")).longValue();
    long actor = ((Number) job.get("requested_by")).longValue();
    Map<String,Object> detail = new LinkedHashMap<>();
    detail.put("audioId", job.get("subject_id"));
    detail.put("jobId", jobId);
    detail.put("code", code);
    tx.executeWithoutResult(s -> {
      db.update("update ai_job set status='FAILED',error_code=?,error_message=?,completed_at=UTC_TIMESTAMP(6) where id=?", code, message, jobId);
      event(encounterId, actor, "AUDIO_ANALYSIS_FAILED", "Lung-sound analysis failed", Json.write(detail));
      audit(actor, "AUDIO_ANALYSIS_FAILED", jobId, detail);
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
    String state = "UNAVAILABLE";
    String modelVersion = null;
    if (enabled) {
      try {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + "/ready")).timeout(Duration.ofSeconds(4)).GET();
        if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) {
          state = "READY";
          Object version = MAPPER.readValue(response.body(), Map.class).get("model_version");
          modelVersion = version == null ? null : String.valueOf(version);
        } else if (response.statusCode() == 503) state = "LOADING";
        else if (response.statusCode() == 401) state = "MISCONFIGURED";
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (Exception ignored) { }
    }
    out.put("state", state);
    out.put("modelVersion", modelVersion);
    out.put("checkedAt", Instant.now().toString());
    out.put("queued", db.queryForObject("select count(*) from ai_job where feature_key=? and status in ('QUEUED','PROCESSING')", Long.class, FEATURE));
    cachedStatus = out;
    cachedAt = Instant.now();
    return out;
  }

  // -------------------------------------------------------------- chart views

  /**
   * Latest analysis per lung-sound recording of an encounter, keyed by audio id.
   * {@code full} is the clinician view; otherwise only the status and the plain
   * summary sentence (nursing view).
   */
  public Map<Long,Map<String,Object>> analysesFor(long encounterId, boolean full) {
    List<Map<String,Object>> rows = db.queryForList(
      "select j.id,j.subject_id,j.subject_type,j.status,j.model_version,j.error_code,j.error_message,"
      + "date_format(j.requested_at,'%Y-%m-%dT%TZ') as requested_at,date_format(j.completed_at,'%Y-%m-%dT%TZ') as completed_at,"
      + "r.result_json from ai_job j left join ai_result r on r.job_id=j.id "
      + "where j.encounter_id=? and j.feature_key=? and j.subject_type in (?, 'encounter_demo') order by j.id desc", encounterId, FEATURE, SUBJECT);
    Map<Long,Map<String,Object>> out = new LinkedHashMap<>();
    for (Map<String,Object> row : rows) {
      if (row.get("subject_id") == null) { out.put(-((Number) row.get("id")).longValue(), view(row, full)); continue; }
      long audioId = ((Number) row.get("subject_id")).longValue();
      if (out.containsKey(audioId)) continue;
      out.put(audioId, view(row, full));
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private Map<String,Object> view(Map<String,Object> row, boolean full) {
    Map<String,Object> v = new LinkedHashMap<>();
    v.put("jobId", row.get("id"));
    v.put("status", row.get("status"));
    v.put("modelVersion", row.get("model_version"));
    v.put("requestedAt", row.get("requested_at"));
    v.put("completedAt", row.get("completed_at"));
    v.put("errorCode", row.get("error_code"));
    v.put("errorMessage", row.get("error_message"));
    Map<String,Object> result = null;
    if (row.get("result_json") != null) {
      try { result = MAPPER.readValue(String.valueOf(row.get("result_json")), Map.class); } catch (Exception ignored) { }
    }
    v.put("summaryText", AudioFindingsText.sentence(String.valueOf(row.get("status")), result, String.valueOf(row.get("error_code"))));
    if ("encounter_demo".equals(row.get("subject_type"))) v.put("encounterLevel", true);
    if (result != null && Boolean.TRUE.equals(result.get("simulated"))) {
      v.put("simulated", true); v.put("simulationPreset", result.get("simulation_preset"));
      v.put("simulationNotice", "Synthetic demo finding; no lung-sound model ran.");
    }
    if (full && result != null) {
      v.put("device", result.get("device"));
      v.put("deviceValidated", result.get("device_validated"));
      v.put("abstainReasons", result.getOrDefault("abstain_reasons", List.of()));
      v.put("summary", result.get("recording_summary"));
      v.put("segments", result.getOrDefault("segments", List.of()));
      v.put("quality", result.get("quality"));
      v.put("intendedUse", result.get("intended_use"));
      v.put("latencyMs", result.get("latency_ms"));
      v.put("inputSha256", result.get("input_sha256"));
    }
    if (!full) { v.remove("errorMessage"); v.remove("requestedAt"); }
    return v;
  }

  /** Copy of a list so callers can add analysis without touching JDBC rows. */
  public static List<Map<String,Object>> withAnalyses(List<Map<String,Object>> audio, Map<Long,Map<String,Object>> analyses) {
    List<Map<String,Object>> out = new ArrayList<>(audio.size());
    for (Map<String,Object> row : audio) {
      Map<String,Object> copy = new LinkedHashMap<>(row);
      copy.put("analysis", analyses.get(((Number) row.get("id")).longValue()));
      out.add(copy);
    }
    return out;
  }
}

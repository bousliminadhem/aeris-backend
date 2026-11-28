package ai.aeris.api.controller;

import ai.aeris.api.common.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.repository.EvidenceStore;
import ai.aeris.api.service.AudioAnalysisService;
import ai.aeris.api.service.ImagingAnalysisService;
import ai.aeris.api.dto.EvidenceDtos.AttachResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Clinician evidence attachments: chest imaging and auscultation/voice audio
 * per assigned encounter. Byte streams always require a fresh server-side
 * assignment check; storage rules live in {@link EvidenceStore}.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "06 · Doctor — patients & documents")
public class EvidenceController {
  private final CareRepository care;
  private final EvidenceStore store;
  private final long imagingMaxBytes;
  private final long audioMaxBytes;
  private final AudioAnalysisService analysis;
  private final ImagingAnalysisService imagingAnalysis;
  EvidenceController(CareRepository care, EvidenceStore store, AudioAnalysisService analysis, ImagingAnalysisService imagingAnalysis,
      @Value("${aeris.media.imaging-max-bytes:26214400}") long imagingMax,
      @Value("${aeris.media.audio-max-bytes:15728640}") long audioMax) {
    this.care = care;
    this.store = store;
    this.analysis = analysis;
    this.imagingAnalysis = imagingAnalysis;
    this.imagingMaxBytes = imagingMax;
    this.audioMaxBytes = audioMax;
  }
  @Operation(summary = "Attach chest imaging", description = "multipart/form-data; JPEG, PNG or DICOM up to 25 MB. Stored privately and audited. "
    + "Frontal PNG/JPEG studies are queued for the chest X-ray model after the upload commits; DICOM and LATERAL studies are stored but not analysed.")
  @PostMapping(value="/doctor/me/encounters/{id}/imaging", consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @Transactional
  AttachResponse uploadImaging(@PathVariable long id, @RequestPart("file") MultipartFile file,
      @RequestParam(required=false) String viewPosition, @RequestParam(required=false) String acquiredAt,
      @RequestParam(required=false) String note, Authentication auth) throws Exception {
    long doctor = care.actor(auth);
    Map<String,Object> encounter = care.writableEncounter(id, doctor);
    return attachImaging(encounter, doctor, file, viewPosition, acquiredAt, note);
  }

  @Operation(summary = "Attach lung sounds or voice intake", description = "multipart/form-data; WAV, MP3, M4A or WebM. Stored privately and audited. "
    + "Lung sounds (AUSCULTATION) are queued for analysis by the respiratory-audio model after the upload commits; voice recordings are never sent. "
    + "Optional `device`: Litt3200, LittC2SE, Meditron or AKGC417L (omit for other/unknown).")
  @PostMapping(value="/doctor/me/encounters/{id}/audio", consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @Transactional
  AttachResponse uploadAudio(@PathVariable long id, @RequestPart("file") MultipartFile file,
      @RequestParam(defaultValue="AUSCULTATION") String kind, @RequestParam(required=false) String recordedAt,
      @RequestParam(required=false) String bodyLocation, @RequestParam(required=false) Double durationSeconds,
      @RequestParam(required=false) String note, @RequestParam(required=false) String device, Authentication auth) throws Exception {
    long doctor = care.actor(auth);
    Map<String,Object> encounter = care.writableEncounter(id, doctor);
    return attachAudio(encounter, doctor, file, kind, recordedAt, bodyLocation, durationSeconds, note, device);
  }

  @Operation(summary = "Re-run lung-sound analysis", description = "Queues a new analysis job for a lung-sound recording whose latest job FAILED. "
    + "Earlier jobs and results are kept unchanged. 409 when the latest job is pending or finished, or for voice recordings.")
  @PostMapping("/doctor/me/encounters/{id}/audio/{audioId}/analysis") @Transactional
  Map<String,Object> rerunAnalysis(@PathVariable long id, @PathVariable long audioId, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    Map<String,Object> audio = care.one("select id,kind from audio_recording where id=? and encounter_id=?", audioId, id);
    if (!"AUSCULTATION".equals(audio.get("kind"))) throw new Conflict("Voice recordings are not analysed by the lung-sound model.");
    Map<String,Object> latest = analysis.latestJob(audioId);
    if (latest != null && !"FAILED".equals(latest.get("status"))) throw new Conflict("This recording already has an analysis that is pending or finished.");
    long job = analysis.rerun(audioId, doctor);
    care.audit(doctor, "AUDIO_ANALYSIS_RERUN", "audio_recording", audioId);
    return Map.of("jobId", job, "status", "QUEUED");
  }

  public record AudioSimulationInput(@jakarta.validation.constraints.NotBlank String preset) {}

  @Operation(summary = "Create synthetic lung-sound demo findings", description = "Stores fabricated auscultation findings for assistant and interface demos; no audio model is run.")
  @PostMapping("/doctor/me/encounters/{id}/audio/{audioId}/simulation")
  Map<String,Object> simulateAudio(@PathVariable long id, @PathVariable long audioId, @Valid @RequestBody AudioSimulationInput input, Authentication auth) {
    long doctor = care.actor(auth); care.assignedEncounter(id, doctor);
    care.one("select id from audio_recording where id=? and encounter_id=?", audioId, id);
    return analysis.simulate(id, audioId, doctor, input.preset().trim().toUpperCase(java.util.Locale.ROOT));
  }

  @Operation(summary = "Load synthetic lung-sound demo findings", description = "Creates encounter-level fabricated auscultation findings without requiring an uploaded recording or running an audio model.")
  @PostMapping("/doctor/me/encounters/{id}/audio/simulation")
  Map<String,Object> simulateEncounterAudio(@PathVariable long id, @Valid @RequestBody AudioSimulationInput input, Authentication auth) {
    long doctor = care.actor(auth); care.assignedEncounter(id, doctor);
    return analysis.simulateEncounter(id, doctor, input.preset().trim().toUpperCase(java.util.Locale.ROOT));
  }

  @Operation(summary = "Lung-sound model status", description = "Whether the respiratory-audio worker is ready, its model version and the number of pending jobs.")
  @GetMapping("/doctor/me/audio-analysis/status")
  Map<String,Object> analysisStatus(Authentication auth) {
    care.actor(auth);
    return analysis.workerStatus();
  }

  /** Shared by clinician and nurse upload paths. Callers must already enforce encounter scope. */
  AttachResponse attachImaging(Map<String,Object> encounter, long actor, MultipartFile file,
      String viewPosition, String acquiredAt, String note) throws Exception {
    if (file == null || file.isEmpty()) throw new BadRequest("Attached file is empty");
    if (file.getSize() > imagingMaxBytes) throw new BadRequest("Imaging file exceeds the size limit");
    String contentType = EvidenceStore.contentTypeKey(file);
    if (!EvidenceStore.IMAGING_TYPES.containsKey(contentType)) throw new BadRequest("Imaging uploads must be JPEG, PNG or DICOM");
    String position = (viewPosition == null || viewPosition.isBlank()) ? null : viewPosition.trim().toUpperCase();
    if (position != null && !Set.of("PA","AP","LATERAL","OTHER").contains(position)) throw new BadRequest("Unsupported view position");
    Instant acquired = parse(acquiredAt);
    long encounterId = care.number(encounter, "id");
    long organizationId = care.number(encounter, "organization_id");
    String fileRef = store.save("imaging", encounterId, contentType, file);
    long studyId = care.insert(
      "insert into imaging_study(encounter_id,organization_id,uploaded_by,modality,view_position,acquired_at,original_name,content_type,file_size_bytes,file_ref,status) values(?,?,?,'CXR',?,?,?,?,?,?,'ATTACHED')",
      encounterId, organizationId, actor, position, acquired == null ? null : java.sql.Timestamp.from(acquired),
      safeName(file), contentType, file.getSize(), fileRef);
    care.event(encounterId, actor, "IMAGING_ATTACHED", "Chest imaging attached", Json.write(Map.of("imagingId", studyId)));
    care.audit(actor, "IMAGING_ATTACHED", "imaging_study", studyId);
    // Frontal PNG/JPEG only; the job starts after this transaction commits, never inside the request.
    imagingAnalysis.enqueue(studyId, actor);
    return new AttachResponse(studyId, "ATTACHED", contentType, safeName(file), file.getSize());
  }

  /** Shared by clinician and nurse upload paths. Callers must already enforce encounter scope. */
  AttachResponse attachAudio(Map<String,Object> encounter, long actor, MultipartFile file,
      String kind, String recordedAt, String bodyLocation, Double durationSeconds, String note, String device) throws Exception {
    if (file == null || file.isEmpty()) throw new BadRequest("Attached file is empty");
    if (file.getSize() > audioMaxBytes) throw new BadRequest("Audio file exceeds the size limit");
    String audioKind = kind == null ? "" : kind.trim().toUpperCase();
    if (!Set.of("AUSCULTATION","VOICE").contains(audioKind)) throw new BadRequest("Unsupported audio kind");
    String contentType = EvidenceStore.contentTypeKey(file);
    if (!EvidenceStore.AUDIO_TYPES.containsKey(contentType)) throw new BadRequest("Audio uploads must be WAV, MP3, M4A or WebM");
    if (durationSeconds != null && (durationSeconds <= 0 || durationSeconds > 1800)) throw new BadRequest("Duration outside plausible range");
    String stethoscope = (device == null || device.isBlank()) ? null : device.trim();
    if (stethoscope != null && !AudioAnalysisService.DEVICES.contains(stethoscope)) throw new BadRequest("Unsupported stethoscope");
    if (audioKind.equals("VOICE")) stethoscope = null;
    Instant recorded = parse(recordedAt);
    long encounterId = care.number(encounter, "id");
    long organizationId = care.number(encounter, "organization_id");
    String fileRef = store.save("audio", encounterId, contentType, file);
    long rowId = care.insert(
      "insert into audio_recording(encounter_id,organization_id,uploaded_by,kind,recorded_at,body_location,device,original_name,content_type,file_size_bytes,file_ref,duration_seconds,status) values(?,?,?,?,?,?,?,?,?,?,?,?,'ATTACHED')",
      encounterId, organizationId, actor, audioKind, recorded == null ? null : java.sql.Timestamp.from(recorded),
      (bodyLocation == null || bodyLocation.isBlank()) ? null : bodyLocation.trim(), stethoscope,
      safeName(file), contentType, file.getSize(), fileRef, durationSeconds);
    care.event(encounterId, actor, "AUDIO_ATTACHED", (audioKind.equals("VOICE") ? "Voice intake" : "Lung sounds") + " attached", Json.write(Map.of("audioId", rowId)));
    care.audit(actor, "AUDIO_ATTACHED", "audio_recording", rowId);
    // Lung sounds only; the job starts after this transaction commits, never inside the request.
    if (audioKind.equals("AUSCULTATION")) analysis.enqueue(rowId, actor);
    return new AttachResponse(rowId, "ATTACHED", contentType, safeName(file), file.getSize());
  }

  @Operation(summary = "Read stored evidence", description = "Scope-checked stream for imaging/audio belonging to the caller's encounters.")
  @GetMapping("/doctor/me/media/{resource}/{id}")
  ResponseEntity<FileSystemResource> download(@PathVariable String resource, @PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    Map<String,Object> row = mediaRow(resource, id, doctor);
    return stream(row, resource, doctor);
  }

  /** Scope-checked media row lookup shared by clinician and nurse paths. */
  Map<String,Object> mediaRow(String resource, long id, long actor) {
    if (!resource.equals("imaging") && !resource.equals("audio")) throw new NotFound();
    String table = resource.equals("imaging") ? "imaging_study" : "audio_recording";
    return care.one(
      "select t.id,t.content_type,t.file_ref,t.original_name,t.status from " + table + " t join encounter e on e.id=t.encounter_id where t.id=? and e.doctor_id=?", id, actor);
  }

  ResponseEntity<FileSystemResource> stream(Map<String,Object> row, String resource, long actor) {
    String fileRef = (String) row.get("file_ref");
    Path target = store.resolve(fileRef);
    if (target == null || !Files.exists(target)) throw new NotFound();
    care.audit(actor, "MEDIA_FILE_READ", resource, ((Number) row.get("id")).longValue());
    MediaType mediaType;
    try { mediaType = MediaType.parseMediaType((String) row.get("content_type")); }
    catch (Exception e) { mediaType = MediaType.APPLICATION_OCTET_STREAM; }
    String fileName = row.get("original_name") == null ? fileRef.substring(fileRef.lastIndexOf('/') + 1) : (String) row.get("original_name");
    return ResponseEntity.ok()
      .header("Content-Type", mediaType.toString())
      .header("Content-Disposition", "inline; filename=\"" + fileName.replace("\"", "") + "\"")
      .body(new FileSystemResource(target));
  }

  private Instant parse(String raw) {
    if (raw == null || raw.isBlank()) return null;
    try { if (raw.trim().endsWith("Z")) return Instant.parse(raw.trim()); }
    catch (Exception ignored) { }
    throw new BadRequest("Invalid timestamp format (use ISO 8601 UTC)");
  }

  private String safeName(MultipartFile file) {
    String name = file.getOriginalFilename();
    if (name == null || name.isBlank()) return null;
    name = name.replace('\\','_').replace('/','_').replaceAll("[^A-Za-z0-9 ._-]","").trim();
    if (name.isBlank()) return null;
    return name.substring(0, Math.min(240, name.length()));
  }
}

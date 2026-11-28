package ai.aeris.api.controller;

import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.repository.EvidenceStore;
import ai.aeris.api.service.CxrResult;
import ai.aeris.api.service.ImagingAnalysisService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import static ai.aeris.api.common.ApiErrors.*;

/**
 * Chest X-ray model endpoints for clinicians: re-run, worker status and the stored model
 * focus overlays. Results themselves travel inside the encounter chart (imaging[].analysis),
 * like the lung-sound analysis. The browser never reaches the worker.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "06 · Doctor — patients & documents")
public class ImagingAnalysisController {
  private final CareRepository care;
  private final EvidenceStore store;
  private final ImagingAnalysisService analysis;

  ImagingAnalysisController(CareRepository care, EvidenceStore store, ImagingAnalysisService analysis) {
    this.care = care;
    this.store = store;
    this.analysis = analysis;
  }

  @Operation(summary = "Run or re-run chest X-ray analysis", description = "Queues a new analysis job for a frontal PNG/JPEG study that has no job yet "
    + "or whose latest job FAILED. Earlier jobs and results are kept unchanged. 409 when a job is pending or finished, or for DICOM/LATERAL studies.")
  @PostMapping("/doctor/me/encounters/{id}/imaging/{imagingId}/analysis") @Transactional
  Map<String,Object> rerun(@PathVariable long id, @PathVariable long imagingId, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    Map<String,Object> study = care.one("select id,content_type,view_position from imaging_study where id=? and encounter_id=?", imagingId, id);
    String reason = ImagingAnalysisService.notAnalysableReason((String) study.get("content_type"), (String) study.get("view_position"));
    if (reason != null) throw new Conflict(reason.equals("LATERAL_VIEW")
      ? "Lateral views are outside the chest X-ray model's intended use."
      : "DICOM studies are not analysed by this model version; upload a PNG or JPEG export.");
    Map<String,Object> latest = analysis.latestJob(imagingId);
    if (latest != null && !"FAILED".equals(latest.get("status"))) throw new Conflict("This study already has an analysis that is pending or finished.");
    Long job = analysis.enqueue(imagingId, doctor);
    care.audit(doctor, "IMAGING_ANALYSIS_RERUN", "imaging_study", imagingId);
    return Map.of("jobId", job, "status", "QUEUED");
  }

  public record SimulationInput(@NotBlank String preset) {}

  @Operation(summary = "Create synthetic CXR demo findings", description = "Demo only. Writes an explicitly simulated result for an uploaded frontal image; never reads or interprets the image.")
  @PostMapping("/doctor/me/encounters/{id}/imaging/{imagingId}/simulation") @Transactional
  Map<String,Object> simulate(@PathVariable long id, @PathVariable long imagingId,
      @Valid @RequestBody SimulationInput input, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    care.one("select id from imaging_study where id=? and encounter_id=?", imagingId, id);
    return analysis.simulate(imagingId, doctor, input.preset().trim().toUpperCase(java.util.Locale.ROOT));
  }

  @Operation(summary = "Chest X-ray model status", description = "Whether the CXR worker is ready, its model version and the number of pending jobs.")
  @GetMapping("/doctor/me/imaging-analysis/status")
  Map<String,Object> status(Authentication auth) {
    care.actor(auth);
    return analysis.workerStatus();
  }

  @Operation(summary = "Model focus overlay", description = "Grad-CAM overlay (RGBA PNG, same geometry as the study) for a flagged finding of the "
    + "latest finished analysis. Scope-checked and audited like the study itself. Overlays explain the score; they are not localisation evidence.")
  @GetMapping("/doctor/me/media/imaging/{imagingId}/heatmaps/{finding}")
  ResponseEntity<FileSystemResource> overlay(@PathVariable long imagingId, @PathVariable String finding, Authentication auth) {
    long doctor = care.actor(auth);
    if (!CxrResult.TARGETS.contains(finding)) throw new NotFound();
    care.one("select i.id from imaging_study i join encounter e on e.id=i.encounter_id where i.id=? and e.doctor_id=?", imagingId, doctor);
    String ref = analysis.overlayRef(imagingId, finding);
    Path target = ref == null ? null : store.resolve(ref);
    if (target == null || !Files.exists(target)) throw new NotFound();
    care.audit(doctor, "MEDIA_FILE_READ", "imaging_heatmap", imagingId);
    return ResponseEntity.ok()
      .header("Content-Type", "image/png")
      .header("Cache-Control", "private, max-age=300")
      .header("Content-Disposition", "inline; filename=\"overlay-" + finding + ".png\"")
      .body(new FileSystemResource(target));
  }
}

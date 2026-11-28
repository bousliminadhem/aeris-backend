package ai.aeris.api.controller;

import static ai.aeris.api.common.ApiErrors.*;

import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.HeartRiskService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/**
 * Cardiac risk estimate for an assigned encounter (heart-risk worker, synchronous).
 * Doctor only: the route sits under /doctor/**, so nurses and patients get 403 here;
 * nurses read the latest result through /nurse/me/encounters/{id}/heart-risk.
 * Patients never see this model's output.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "06 · Doctor — patients & documents")
public class HeartRiskController {
  private final CareRepository care;
  private final HeartRiskService heartRisk;
  HeartRiskController(CareRepository care, HeartRiskService heartRisk) { this.care = care; this.heartRisk = heartRisk; }

  @Operation(summary = "Estimate cardiac risk", description = "Sends the clinical values (worker field names; null when not measured) to the heart-risk "
    + "worker and stores a new immutable assessment. Returns the stored row: COMPLETED, ABSTAINED (missing or out-of-range values) or FAILED "
    + "(service unavailable, misconfigured or a platform error; `retryable` says whether trying again can help). 400 for unknown fields or wrong types.")
  @PostMapping("/doctor/me/encounters/{id}/heart-risk")
  Map<String,Object> assess(@PathVariable long id, @RequestBody(required = false) Map<String,Object> body, Authentication auth) {
    long doctor = care.actor(auth);
    care.writableEncounter(id, doctor);
    return heartRisk.assess(id, HeartRiskService.normalise(body), doctor);
  }

  public record SimulationInput(String preset) {}

  @Operation(summary = "Create synthetic cardiac-risk demo assessment", description = "Demo only. Stores a fabricated tabular example; no cardiac risk model is run and no patient values are read.")
  @PostMapping("/doctor/me/encounters/{id}/heart-risk/simulation")
  Map<String,Object> simulate(@PathVariable long id, @RequestBody SimulationInput input, Authentication auth) {
    long doctor = care.actor(auth);
    care.writableEncounter(id, doctor);
    return heartRisk.simulate(id, doctor, input == null || input.preset() == null ? "" : input.preset().trim().toUpperCase(java.util.Locale.ROOT));
  }

  @Operation(summary = "Latest cardiac risk estimate", description = "The most recent assessment for an assigned encounter, with the inputs sent. 404 when none exists.")
  @GetMapping("/doctor/me/encounters/{id}/heart-risk")
  Map<String,Object> latest(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    Map<String,Object> latest = heartRisk.latest(id, true);
    if (latest == null) throw new NotFound();
    return latest;
  }

  @Operation(summary = "Cardiac risk history", description = "Every assessment for an assigned encounter, newest first (at most 50). Read-only.")
  @GetMapping("/doctor/me/encounters/{id}/heart-risk/history")
  List<Map<String,Object>> history(@PathVariable long id, Authentication auth) {
    long doctor = care.actor(auth);
    care.assignedEncounter(id, doctor);
    return heartRisk.history(id);
  }

  @Operation(summary = "Heart-risk model status", description = "Whether the heart-risk worker is ready, its model version and profiles, and the published "
    + "figures read from the model package manifest. Never exposes the worker URL or token.")
  @GetMapping("/doctor/me/heart-risk/model")
  Map<String,Object> model(Authentication auth) {
    care.actor(auth);
    return heartRisk.modelStatus();
  }
}

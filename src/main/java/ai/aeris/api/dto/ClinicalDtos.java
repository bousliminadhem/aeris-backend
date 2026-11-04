package ai.aeris.api.dto;

import jakarta.validation.constraints.*;

/** Request payloads for Clinical endpoints. */
public final class ClinicalDtos {
  private ClinicalDtos() {}

  public record DiagnosisInput(@NotNull Long encounterId,@NotBlank @Size(max=240) String description,@Size(max=40) String codeSystem,@Size(max=40) String code,@NotBlank String status) {}

  public record PrescriptionInput(@NotNull Long encounterId,@NotBlank @Size(max=240) String itemName,@Size(max=160) String doseText,@Size(max=100) String routeText,@Size(max=160) String frequencyText,@Size(max=160) String durationText,@Size(max=500) String instructions) {}

  /** Structured visit explainer. Only {@code summary} is required; each section is the clinician's own words. */
  public record ReleaseInput(@NotBlank @Size(max=5000) String summary, @Size(max=3000) String findings,
      @Size(max=3000) String nextSteps, @Size(max=2000) String warningSigns) {}
}

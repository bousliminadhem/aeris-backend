package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Nurse endpoints. */
public final class NurseDtos {
  private NurseDtos() {}

  public record IntakeInput(@NotNull Long patientId,@NotBlank @Size(min=4,max=500) String chiefComplaint,@Size(max=24) String visitType,@Size(max=32) String occurredAt) {}

  public record VitalInput(@NotBlank String type,@NotNull Double value,@Size(max=24) String unit,@NotBlank String observedAt,@Size(max=100) String source) {}
}

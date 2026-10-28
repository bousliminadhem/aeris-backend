package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Encounter endpoints. */
public final class EncounterDtos {
  private EncounterDtos() {}

  public record CreateInput(@NotNull Long patientId,@NotBlank @Size(min=4,max=500) String chiefComplaint,@Size(max=24) String visitType,@Size(max=32) String occurredAt,@Size(max=2000) String planText) {}

  public record UpdateInput(@Size(max=16) String status,@Size(max=2000) String planText,@Size(max=32) String followUpAt,@Size(max=400) String reason) {}

  public record NoteInput(@NotBlank @Size(min=5,max=20000) String body) {}

  public record VitalInput(@NotBlank String type,@NotNull Double value,@Size(max=24) String unit,@NotBlank String observedAt,@Size(max=100) String source) {}

  public record ReassignInput(@NotNull Long newDoctorId,@NotBlank @Size(min=8,max=400) String reason) {}
}

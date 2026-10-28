package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for PatientHealth endpoints. */
public final class PatientHealthDtos {
  private PatientHealthDtos() {}

  public record VitalInput(@NotBlank String type,@NotNull Double value,@Size(max=120) String deviceNote,@NotBlank String recordedAt) {}

  public record ReportInput(@NotEmpty List<String> symptoms,@NotNull @Min(0) @Max(365) Integer durationDays,@Size(max=500) String note) {}

  public record ShareInput(Long doctorId) {}
}

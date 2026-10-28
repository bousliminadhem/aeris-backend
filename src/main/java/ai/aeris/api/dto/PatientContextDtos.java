package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for PatientContext endpoints. */
public final class PatientContextDtos {
  private PatientContextDtos() {}

  public record EntryInput(@NotBlank @Size(min=3,max=16) String category,@NotBlank @Size(min=2,max=160) String label,@Size(max=1000) String detail) {}

  public record EditInput(@Size(min=2,max=160) String label,@Size(max=1000) String detail,@NotBlank @Size(min=6,max=10) String status) {}
}

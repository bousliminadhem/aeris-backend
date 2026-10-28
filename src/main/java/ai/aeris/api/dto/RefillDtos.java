package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Refill endpoints. */
public final class RefillDtos {
  private RefillDtos() {}

  public record RefillInput(@NotNull Long doctorId,@NotBlank @Size(min=2,max=240) String medicationName,@Size(max=500) String note) {}

  public record DecisionInput(@NotBlank String action,@Size(max=500) String note) {}
}

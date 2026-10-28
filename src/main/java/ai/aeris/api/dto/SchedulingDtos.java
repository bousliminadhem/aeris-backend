package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Scheduling endpoints. */
public final class SchedulingDtos {
  private SchedulingDtos() {}

  public record BookRequest(@NotNull Long slotId,@NotBlank @Size(min=5,max=500) String reason) {}

  public record SlotRequest(@NotNull Instant startsAt,@NotBlank String zoneId) {}

  public record Decision(@NotBlank String action,Long proposedSlotId,@Size(max=500) String note) {}

  public record SlotState(@NotBlank String state) {}

  public record BatchState(@jakarta.validation.constraints.NotEmpty java.util.List<Long> ids,@NotBlank String state) {}
}

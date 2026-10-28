package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Availability endpoints. */
public final class AvailabilityDtos {
  private AvailabilityDtos() {}

  public record RuleInput(@NotNull @Min(1) @Max(7) Integer weekday,@NotNull @Min(0) @Max(1439) Integer startMinute,@NotNull @Min(1) @Max(1440) Integer endMinute,@NotNull @Min(10) @Max(120) Integer slotMinutes,@NotNull String zoneId,String effectiveFrom,String effectiveTo) {}

  public record RuleEdit(Integer startMinute,Integer endMinute,Integer slotMinutes,String state) {}

  public record UnavailabilityInput(@NotNull String startsAt,@NotNull String endsAt,@Size(max=240) String reason) {}
}

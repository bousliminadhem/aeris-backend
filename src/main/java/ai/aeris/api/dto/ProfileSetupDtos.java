package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for ProfileSetup endpoints. */
public final class ProfileSetupDtos {
  private ProfileSetupDtos() {}

  public record PublishInput(@jakarta.validation.constraints.NotNull Boolean accepting) {}
}

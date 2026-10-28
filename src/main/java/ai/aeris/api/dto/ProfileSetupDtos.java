package ai.aeris.api.dto;

import jakarta.validation.constraints.*;

/** Request payloads for ProfileSetup endpoints. */
public final class ProfileSetupDtos {
  private ProfileSetupDtos() {}

  public record PublishInput(@jakarta.validation.constraints.NotNull Boolean accepting) {}
}

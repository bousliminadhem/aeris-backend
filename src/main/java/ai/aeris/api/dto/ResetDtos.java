package ai.aeris.api.dto;

import jakarta.validation.constraints.*;

/** Request payloads for Reset endpoints. */
public final class ResetDtos {
  private ResetDtos() {}

  public record ResetRequest(@jakarta.validation.constraints.Email @jakarta.validation.constraints.NotBlank String email) {}

  public record ResetConfirm(@jakarta.validation.constraints.Email @jakarta.validation.constraints.NotBlank String email,@jakarta.validation.constraints.NotBlank String token,@jakarta.validation.constraints.NotBlank String newPassword) {}
}

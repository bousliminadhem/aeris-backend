package ai.aeris.api.dto;

import jakarta.validation.constraints.*;

/** Request payloads for Account endpoints. */
public final class AuthDtos {
  private AuthDtos() {}

  public record Login(String email,String password) {}

  public record Register(String email,String password,String displayName,String birthDate) {}

  public record Refresh(String refreshToken) {}
}

package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Account endpoints. */
public final class AuthDtos {
  private AuthDtos() {}

  public record Login(String email,String password) {}

  public record Register(String email,String password,String displayName,String birthDate) {}

  public record Refresh(String refreshToken) {}
}

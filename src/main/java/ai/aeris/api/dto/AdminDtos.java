package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Admin endpoints. */
public final class AdminDtos {
  private AdminDtos() {}

  public record Provision(String email,String displayName,String role,String password,Long specialtyId,String reason) {}

  public record Status(boolean active,String reason) {}

  public record SpecialtyInput(@NotBlank String name) {}
}

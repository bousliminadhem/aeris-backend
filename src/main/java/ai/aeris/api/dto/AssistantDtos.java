package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Assistant endpoints. */
public final class AssistantDtos {
  private AssistantDtos() {}

  public record AskInput(@NotBlank @Size(min=4,max=800) String message,Long encounterId) {}
}

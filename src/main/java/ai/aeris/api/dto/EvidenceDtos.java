package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request payloads for Evidence endpoints. */
public final class EvidenceDtos {
  private EvidenceDtos() {}

  public record AttachResponse(long id,String status,String contentType,String originalName,Long fileSizeBytes) {}
}

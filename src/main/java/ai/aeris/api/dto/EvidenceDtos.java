package ai.aeris.api.dto;

import jakarta.validation.constraints.*;

/** Request payloads for Evidence endpoints. */
public final class EvidenceDtos {
  private EvidenceDtos() {}

  public record AttachResponse(long id,String status,String contentType,String originalName,Long fileSizeBytes) {}
}

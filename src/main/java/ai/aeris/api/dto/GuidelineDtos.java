package ai.aeris.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

/** Payloads for the guideline corpus (RAG) and clinical note entity extraction. */
public final class GuidelineDtos {
  private GuidelineDtos() {}

  public record DocumentInput(
      @NotBlank @Size(max = 240) String title,
      @Size(max = 160) String publisher,
      @Min(1900) @Max(2100) Integer publicationYear,
      @Size(max = 80) String edition,
      @Size(max = 600) String sourceUrl,
      @Size(max = 160) String licence,
      @Size(max = 4000) String notes,
      @Pattern(regexp = "DRAFT|APPROVED|RETIRED") String status) {}

  public record DocumentPatch(
      @Size(max = 240) String title,
      @Size(max = 160) String publisher,
      @Min(1900) @Max(2100) Integer publicationYear,
      @Size(max = 80) String edition,
      @Size(max = 600) String sourceUrl,
      @Size(max = 160) String licence,
      @Size(max = 4000) String notes,
      @Pattern(regexp = "DRAFT|APPROVED|RETIRED") String status) {}

  public record ImportInput(@NotBlank @Size(min = 40, max = 400000) String text, @Size(max = 240) String section) {}

  public record ChunkInput(
      @NotNull @Min(0) Integer ordinal,
      @NotBlank @Size(max = 20000) String content,
      @Size(max = 240) String section,
      @Size(max = 80) String strength) {}

  public record EntityItem(
      @NotBlank @Size(max = 60) String type,
      @NotBlank @Size(max = 400) String text,
      @Size(max = 400) String normalized,
      Boolean negation,
      Boolean uncertainty,
      @Size(max = 40) String temporality,
      @Size(max = 120) String section,
      Integer startOffset,
      Integer endOffset,
      Double confidence) {}

  public record EntityBatch(@NotBlank @Size(max = 80) String modelVersion, @NotEmpty List<@Valid EntityItem> entities) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record RagResultItem(Long chunkId, Double score) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record RagSearchResponse(List<RagResultItem> results, Boolean indexed) {}
}

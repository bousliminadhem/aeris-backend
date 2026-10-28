package ai.aeris.api.dto;

import jakarta.validation.constraints.*;

/** Request payloads for NoteTemplate endpoints. */
public final class NoteTemplateDtos {
  private NoteTemplateDtos() {}

  public record TemplateInput(@NotBlank @Size(min=2,max=120) String title,@NotBlank @Size(min=4,max=10000) String body,@Size(max=24) String visitType) {}
}

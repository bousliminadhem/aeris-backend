package ai.aeris.api.dto;

import jakarta.validation.constraints.*;

/** Request payloads for clinical documents and assistant drafts. */
public final class DocumentDtos {
  private DocumentDtos() {}

  /** Letter kinds a clinician can issue from an encounter. */
  public static final String LETTER_KINDS = "REFERRAL|HANDOFF|ATTENDANCE";

  /** What the assistant should draft a letter for. Nothing is stored. */
  public record LetterDraftInput(@NotBlank @Pattern(regexp = LETTER_KINDS) String kind,
      @Size(max=160) String recipient, @Size(max=400) String purpose) {}

  /** The clinician-approved letter text. The PDF renders exactly this, never a model draft. */
  public record LetterInput(@NotBlank @Pattern(regexp = LETTER_KINDS) String kind,
      @Size(max=160) String recipient, @NotBlank @Size(max=160) String subject,
      @NotBlank @Size(max=6000) String body, Boolean assistantDrafted) {}
}

package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

/** Request payloads for care-team messaging. */
public final class CareMessageDtos {
  private CareMessageDtos() {}

  /**
   * Something the sender shares alongside a message. {@code kind} is
   * ASSISTANT_ANSWER (a companion answer the patient received), SYMPTOM_REPORT
   * (a symptom-guide report) or VITALS_SNAPSHOT (recent home readings; no ref).
   */
  public record Attachment(@NotBlank @Pattern(regexp="ASSISTANT_ANSWER|SYMPTOM_REPORT|VITALS_SNAPSHOT") String kind, Long ref) {}

  public record PatientThreadInput(@NotNull Long doctorId, @NotBlank @Size(min=3,max=160) String subject,
      @NotBlank @Size(max=4000) String body, @Valid Attachment attachment) {}

  public record DoctorThreadInput(@NotNull Long patientId, @NotBlank @Size(min=3,max=160) String subject,
      @NotBlank @Size(max=4000) String body, Long encounterId) {}

  public record MessageInput(@NotBlank @Size(max=4000) String body, @Valid Attachment attachment) {}

  public record ThreadStatusInput(@NotBlank @Pattern(regexp="OPEN|CLOSED") String status) {}
}

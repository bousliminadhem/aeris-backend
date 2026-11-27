package ai.aeris.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Requests of the deterioration early-warning module (measurements, review, patient sex). */
public final class DeteriorationDtos {
  private DeteriorationDtos() { }

  /** One value of the form: an AERIS type (HEART_RATE, LACTATE, ...) and a number in its unit. */
  public record Entry(@NotBlank String type, @NotNull Double value) { }

  /**
   * Vitals and labs entered together. Vitals share {@code vitalsAt}, labs share {@code labsAt}
   * (the sample time); either list may be empty. {@code updateRisk}: run an estimate after saving.
   */
  public record MeasurementBatch(@Valid @Size(max = 7) List<Entry> vitals, String vitalsAt,
                                 @Valid @Size(max = 13) List<Entry> labs, String labsAt,
                                 @Size(max = 100) String source, Boolean updateRisk) { }

  public record ReviewInput(@NotBlank String decision, @Size(max = 500) String comment) { }

  /** FEMALE, MALE or null (not recorded). */
  public record SexInput(String sex) { }
}

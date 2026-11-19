package ai.aeris.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Requests of the clinic layout (units, rooms, beds), admissions and outpatient check-in. */
public final class ClinicDtos {
  private ClinicDtos() { }

  public record UnitInput(@NotBlank @Size(max = 16) String code, @NotBlank @Size(min = 2, max = 120) String name, @NotBlank String kind,
                          @Size(max = 40) String floorLabel, @Min(1) @Max(24) Integer observationHours) { }
  public record UnitPatch(@Size(min = 2, max = 120) String name, @Size(max = 40) String floorLabel,
                          @Min(1) @Max(24) Integer observationHours, Boolean active) { }
  /** A room and, optionally, how many beds to create in it (labelled A, B, C...). */
  public record RoomInput(@NotBlank @Size(max = 16) String code, @NotBlank String kind, @Min(0) @Max(8) Integer beds) { }
  public record BedInput(@NotBlank @Size(max = 16) String label) { }
  public record BedStatusInput(@NotBlank String status) { }
  public record NurseInput(@NotNull Long nurseId) { }

  public record AdmitInput(@NotNull Long unitId, Long bedId, @NotBlank @Size(min = 3, max = 500) String reason,
                           @Min(1) @Max(24) Integer observationHours) { }
  public record TransferInput(@NotNull Long bedId, @Size(max = 300) String reason) { }
  public record DischargeInput(@Size(max = 1000) String note) { }
  public record RoundsInput(@NotNull @Min(1) @Max(24) Integer observationHours) { }
  public record CheckInInput(@NotNull Long roomId) { }
}

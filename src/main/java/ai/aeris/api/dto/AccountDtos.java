package ai.aeris.api.dto;

import jakarta.validation.constraints.*;

/** Request payloads for Account endpoints. */
public final class AccountDtos {
  private AccountDtos() {}

  public record Profile(String displayName,String phone,String preferredLanguage,String emergencyContactName,String emergencyContactPhone,String publicBio,String languages,String locationLabel,String professionalTitle,String licenseNumber,String clinicName,String city) {}

  public record PasswordChange(String currentPassword,String newPassword) {}
}

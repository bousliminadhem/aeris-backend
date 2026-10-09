-- V14: onboarding completeness + profile pictures
ALTER TABLE app_user
  ADD COLUMN avatar_file_ref VARCHAR(160) NULL,
  ADD COLUMN avatar_content_type VARCHAR(120) NULL;
ALTER TABLE patient_profile ADD COLUMN city VARCHAR(120) NULL;

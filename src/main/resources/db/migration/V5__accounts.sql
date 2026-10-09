ALTER TABLE app_user ADD COLUMN password_hash VARCHAR(120) NULL, ADD COLUMN phone VARCHAR(40) NULL, ADD COLUMN token_version BIGINT NOT NULL DEFAULT 0, ADD COLUMN updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6);
ALTER TABLE doctor_profile ADD COLUMN license_number VARCHAR(80) NULL, ADD COLUMN professional_title VARCHAR(120) NULL;
ALTER TABLE patient_profile ADD COLUMN emergency_contact_name VARCHAR(160) NULL, ADD COLUMN emergency_contact_phone VARCHAR(40) NULL;
CREATE TABLE refresh_session (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, user_id BIGINT NOT NULL, token_hash CHAR(64) NOT NULL, expires_at DATETIME(6) NOT NULL, revoked_at DATETIME(6) NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_refresh_hash(token_hash), KEY ix_refresh_user(user_id,revoked_at), CONSTRAINT fk_refresh_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB;

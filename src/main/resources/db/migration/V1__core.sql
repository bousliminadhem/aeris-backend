CREATE TABLE organization (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, name VARCHAR(160) NOT NULL, region_code VARCHAR(12) NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB;
CREATE TABLE app_user (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, organization_id BIGINT NOT NULL, email VARCHAR(254) NOT NULL, display_name VARCHAR(160) NOT NULL, role VARCHAR(20) NOT NULL, active BOOLEAN NOT NULL DEFAULT TRUE,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), UNIQUE KEY uk_user_email(email),
 CONSTRAINT fk_user_org FOREIGN KEY (organization_id) REFERENCES organization(id), CONSTRAINT ck_user_role CHECK (role IN ('DOCTOR','PATIENT','ADMIN'))
) ENGINE=InnoDB;
CREATE TABLE specialty (id BIGINT PRIMARY KEY AUTO_INCREMENT, name VARCHAR(100) NOT NULL UNIQUE) ENGINE=InnoDB;
CREATE TABLE doctor_profile (
 user_id BIGINT PRIMARY KEY, specialty_id BIGINT NOT NULL, public_bio VARCHAR(1000), languages VARCHAR(240), location_label VARCHAR(160), accepting_requests BOOLEAN NOT NULL DEFAULT TRUE,
 CONSTRAINT fk_doctor_user FOREIGN KEY (user_id) REFERENCES app_user(id), CONSTRAINT fk_doctor_specialty FOREIGN KEY (specialty_id) REFERENCES specialty(id)
) ENGINE=InnoDB;
CREATE TABLE patient_profile (
 user_id BIGINT PRIMARY KEY, birth_date DATE, preferred_language VARCHAR(12), CONSTRAINT fk_patient_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB;
CREATE TABLE doctor_patient_assignment (
 doctor_id BIGINT NOT NULL, patient_id BIGINT NOT NULL, assigned_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), PRIMARY KEY (doctor_id, patient_id),
 CONSTRAINT fk_assignment_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id), CONSTRAINT fk_assignment_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id)
) ENGINE=InnoDB;
CREATE TABLE availability_slot (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, doctor_id BIGINT NOT NULL, starts_at_utc DATETIME(6) NOT NULL, ends_at_utc DATETIME(6) NOT NULL, zone_id VARCHAR(64) NOT NULL, state VARCHAR(20) NOT NULL DEFAULT 'OPEN', version BIGINT NOT NULL DEFAULT 0,
 UNIQUE KEY uk_doctor_start(doctor_id,starts_at_utc), CONSTRAINT fk_slot_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id),
 CONSTRAINT ck_slot_time CHECK (ends_at_utc > starts_at_utc), CONSTRAINT ck_slot_state CHECK (state IN ('OPEN','RESERVED','BLOCKED'))
) ENGINE=InnoDB;
CREATE TABLE appointment (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, organization_id BIGINT NOT NULL, patient_id BIGINT NOT NULL, doctor_id BIGINT NOT NULL, slot_id BIGINT NOT NULL, proposed_slot_id BIGINT NULL, proposed_by BIGINT NULL,
 status VARCHAR(32) NOT NULL, reason VARCHAR(500) NOT NULL, clinician_note VARCHAR(500), version BIGINT NOT NULL DEFAULT 0, requested_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 KEY ix_appt_doctor(doctor_id,status), KEY ix_appt_patient(patient_id,status), KEY ix_appt_slot(slot_id),
 CONSTRAINT fk_appt_org FOREIGN KEY (organization_id) REFERENCES organization(id), CONSTRAINT fk_appt_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id), CONSTRAINT fk_appt_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id),
 CONSTRAINT fk_appt_slot FOREIGN KEY (slot_id) REFERENCES availability_slot(id), CONSTRAINT fk_appt_proposed FOREIGN KEY (proposed_slot_id) REFERENCES availability_slot(id), CONSTRAINT fk_appt_proposer FOREIGN KEY (proposed_by) REFERENCES app_user(id),
 CONSTRAINT ck_appt_status CHECK (status IN ('REQUESTED','CONFIRMED','RESCHEDULE_PROPOSED','DECLINED','CANCELED','COMPLETED'))
) ENGINE=InnoDB;
CREATE TABLE encounter (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, organization_id BIGINT NOT NULL, patient_id BIGINT NOT NULL, doctor_id BIGINT NOT NULL, appointment_id BIGINT NULL, visit_type VARCHAR(32) NOT NULL DEFAULT 'FOLLOW_UP', status VARCHAR(24) NOT NULL DEFAULT 'OPEN', chief_complaint VARCHAR(500), occurred_at DATETIME(6) NOT NULL,
 CONSTRAINT fk_enc_org FOREIGN KEY (organization_id) REFERENCES organization(id), CONSTRAINT fk_enc_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id), CONSTRAINT fk_enc_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id), CONSTRAINT fk_enc_appt FOREIGN KEY (appointment_id) REFERENCES appointment(id)
) ENGINE=InnoDB;
CREATE TABLE vital_observation (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, encounter_id BIGINT NOT NULL, observed_at DATETIME(6) NOT NULL, type VARCHAR(40) NOT NULL, numeric_value DECIMAL(10,3) NOT NULL, unit VARCHAR(24) NOT NULL, source VARCHAR(100) NOT NULL,
 KEY ix_vital_encounter_time(encounter_id,observed_at), CONSTRAINT fk_vital_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id)
) ENGINE=InnoDB;
CREATE TABLE clinical_note (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, encounter_id BIGINT NOT NULL, author_id BIGINT NOT NULL, body TEXT NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'DRAFT', version BIGINT NOT NULL DEFAULT 0, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 CONSTRAINT fk_note_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id), CONSTRAINT fk_note_author FOREIGN KEY (author_id) REFERENCES app_user(id)
) ENGINE=InnoDB;
CREATE TABLE diagnosis (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, encounter_id BIGINT NOT NULL, author_id BIGINT NOT NULL, code_system VARCHAR(40), code VARCHAR(40), description VARCHAR(240) NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'WORKING', version BIGINT NOT NULL DEFAULT 0, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 CONSTRAINT fk_dx_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id), CONSTRAINT fk_dx_author FOREIGN KEY (author_id) REFERENCES app_user(id), CONSTRAINT ck_dx_status CHECK (status IN ('WORKING','CONFIRMED','RETRACTED'))
) ENGINE=InnoDB;
CREATE TABLE prescription (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, encounter_id BIGINT NOT NULL, author_id BIGINT NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'DRAFT', signed_at DATETIME(6), released_at DATETIME(6), version BIGINT NOT NULL DEFAULT 0, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 CONSTRAINT fk_rx_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id), CONSTRAINT fk_rx_author FOREIGN KEY (author_id) REFERENCES app_user(id), CONSTRAINT ck_rx_status CHECK (status IN ('DRAFT','SIGNED','VOID'))
) ENGINE=InnoDB;
CREATE TABLE prescription_item (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, prescription_id BIGINT NOT NULL, item_name VARCHAR(240) NOT NULL, dose_text VARCHAR(160), route_text VARCHAR(100), frequency_text VARCHAR(160), duration_text VARCHAR(160), instructions VARCHAR(500),
 CONSTRAINT fk_rx_item FOREIGN KEY (prescription_id) REFERENCES prescription(id)
) ENGINE=InnoDB;
CREATE TABLE patient_release (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, encounter_id BIGINT NOT NULL, released_by BIGINT NOT NULL, summary_text TEXT NOT NULL, released_at DATETIME(6) NOT NULL, UNIQUE KEY uk_release_encounter(encounter_id),
 CONSTRAINT fk_release_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id), CONSTRAINT fk_release_actor FOREIGN KEY (released_by) REFERENCES app_user(id)
) ENGINE=InnoDB;
CREATE TABLE ai_job (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, encounter_id BIGINT NOT NULL, feature_key VARCHAR(80) NOT NULL, model_version VARCHAR(80), prompt_version VARCHAR(80), status VARCHAR(24) NOT NULL, requested_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), completed_at DATETIME(6),
 CONSTRAINT fk_ai_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id)
) ENGINE=InnoDB;
CREATE TABLE ai_result (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, job_id BIGINT NOT NULL, source_refs JSON NOT NULL, result_json JSON NOT NULL, clinician_review_status VARCHAR(24) NOT NULL DEFAULT 'PENDING', created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 CONSTRAINT fk_ai_result_job FOREIGN KEY (job_id) REFERENCES ai_job(id)
) ENGINE=InnoDB;
CREATE TABLE audit_event (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, organization_id BIGINT NOT NULL, actor_id BIGINT NOT NULL, action VARCHAR(80) NOT NULL, subject_type VARCHAR(80) NOT NULL, subject_id BIGINT NOT NULL, happened_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), correlation_id VARCHAR(80), details_json JSON,
 KEY ix_audit_subject(subject_type,subject_id,happened_at), CONSTRAINT fk_audit_org FOREIGN KEY (organization_id) REFERENCES organization(id), CONSTRAINT fk_audit_actor FOREIGN KEY (actor_id) REFERENCES app_user(id)
) ENGINE=InnoDB;

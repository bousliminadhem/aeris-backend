-- V7: clinical core foundation
-- Encounter lifecycle + unified event timeline + patient context (fiche) + evidence attachments + note templates.
-- Additive only; existing rows stay valid (encounter status 'OPEN' remains a valid initial state).

ALTER TABLE encounter
  ADD COLUMN plan_text VARCHAR(2000) NULL,
  ADD COLUMN follow_up_at DATETIME(6) NULL,
  ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
  ADD COLUMN updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6);
ALTER TABLE encounter
  ADD KEY ix_enc_doctor(doctor_id, occurred_at),
  ADD KEY ix_enc_patient(patient_id, occurred_at);

CREATE TABLE encounter_event (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  encounter_id BIGINT NOT NULL,
  organization_id BIGINT NOT NULL,
  actor_id BIGINT NULL,
  event_type VARCHAR(48) NOT NULL,
  label VARCHAR(240) NULL,
  details_json JSON NULL,
  happened_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_ee_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id),
  CONSTRAINT fk_ee_actor FOREIGN KEY (actor_id) REFERENCES app_user(id),
  CONSTRAINT fk_ee_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT ck_ee_type CHECK (event_type IN ('ENCOUNTER_CREATED','STATUS_CHANGED','PLAN_UPDATED','NOTE_ADDED','VITALS_RECORDED','IMAGING_ATTACHED','AUDIO_ATTACHED','PATIENT_CONTEXT_NOTED','SUMMARY_RELEASED','CLINICIAN_REVIEWED')),
  KEY ix_ee_enc(encounter_id, happened_at)
) ENGINE=InnoDB;

CREATE TABLE patient_context_entry (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  patient_id BIGINT NOT NULL,
  category VARCHAR(24) NOT NULL,
  label VARCHAR(160) NOT NULL,
  detail VARCHAR(1000) NULL,
  recorded_by BIGINT NOT NULL,
  entered_by_role VARCHAR(16) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  version BIGINT NOT NULL DEFAULT 0,
  recorded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_ctx_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id),
  CONSTRAINT fk_ctx_author FOREIGN KEY (recorded_by) REFERENCES app_user(id),
  CONSTRAINT ck_ctx_category CHECK (category IN ('ALLERGY','MEDICATION','CONDITION','SURGERY_HISTORY','FAMILY_HISTORY','SMOKING','QUESTION','CONCERN')),
  CONSTRAINT ck_ctx_byrole CHECK (entered_by_role IN ('PATIENT','DOCTOR','NURSE')),
  CONSTRAINT ck_ctx_status CHECK (status IN ('ACTIVE','RESOLVED','RETRACTED')),
  KEY ix_ctx_patient(patient_id, category, status)
) ENGINE=InnoDB;

CREATE TABLE imaging_study (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  encounter_id BIGINT NOT NULL,
  organization_id BIGINT NOT NULL,
  uploaded_by BIGINT NOT NULL,
  modality VARCHAR(24) NOT NULL DEFAULT 'CXR',
  view_position VARCHAR(24) NULL,
  acquired_at DATETIME(6) NULL,
  original_name VARCHAR(240) NULL,
  content_type VARCHAR(120) NOT NULL,
  file_size_bytes BIGINT NOT NULL,
  file_ref VARCHAR(160) NOT NULL,
  note VARCHAR(500) NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ATTACHED',
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_img_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id),
  CONSTRAINT fk_img_actor FOREIGN KEY (uploaded_by) REFERENCES app_user(id),
  CONSTRAINT fk_img_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT ck_img_status CHECK (status IN ('ATTACHED','READY','FAILED','UNAVAILABLE')),
  KEY ix_img_enc(encounter_id, created_at),
  UNIQUE KEY uk_img_ref(file_ref)
) ENGINE=InnoDB;

CREATE TABLE audio_recording (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  encounter_id BIGINT NOT NULL,
  organization_id BIGINT NOT NULL,
  uploaded_by BIGINT NOT NULL,
  kind VARCHAR(16) NOT NULL DEFAULT 'AUSCULTATION',
  recorded_at DATETIME(6) NULL,
  body_location VARCHAR(80) NULL,
  original_name VARCHAR(240) NULL,
  content_type VARCHAR(120) NOT NULL,
  file_size_bytes BIGINT NOT NULL,
  file_ref VARCHAR(160) NOT NULL,
  duration_seconds DECIMAL(8,2) NULL,
  note VARCHAR(500) NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ATTACHED',
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_aud_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id),
  CONSTRAINT fk_aud_actor FOREIGN KEY (uploaded_by) REFERENCES app_user(id),
  CONSTRAINT fk_aud_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT ck_aud_kind CHECK (kind IN ('AUSCULTATION','VOICE')),
  CONSTRAINT ck_aud_status CHECK (status IN ('ATTACHED','READY','FAILED','UNAVAILABLE')),
  KEY ix_aud_enc(encounter_id, created_at),
  UNIQUE KEY uk_aud_ref(file_ref)
) ENGINE=InnoDB;

CREATE TABLE note_template (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  organization_id BIGINT NOT NULL,
  owner_id BIGINT NULL,
  title VARCHAR(120) NOT NULL,
  body TEXT NOT NULL,
  visit_type VARCHAR(32) NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_tpl_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT fk_tpl_owner FOREIGN KEY (owner_id) REFERENCES app_user(id),
  KEY ix_tpl_org(organization_id, visit_type)
) ENGINE=InnoDB;

-- V17: care-team messages, structured visit explainer, and complete clinical timeline.
-- Additive only. Widened CHECK constraints keep every value that existing rows use.

-- 1. Clinical decisions now write encounter_event rows (diagnoses, prescriptions).
ALTER TABLE encounter_event DROP CHECK ck_ee_type;
ALTER TABLE encounter_event ADD CONSTRAINT ck_ee_type CHECK (event_type IN
 ('ENCOUNTER_CREATED','STATUS_CHANGED','PLAN_UPDATED','NOTE_ADDED','VITALS_RECORDED','IMAGING_ATTACHED','AUDIO_ATTACHED',
  'PATIENT_CONTEXT_NOTED','SUMMARY_RELEASED','CLINICIAN_REVIEWED','ENCOUNTER_REASSIGNED','FLAG_RAISED',
  'DIAGNOSIS_RECORDED','DIAGNOSIS_RETRACTED','DIAGNOSIS_RELEASED',
  'PRESCRIPTION_DRAFTED','PRESCRIPTION_SIGNED','PRESCRIPTION_VOIDED','PRESCRIPTION_RELEASED'));

-- 2. Encounter lifecycle values are enforced by the database as well as the service.
ALTER TABLE encounter ADD CONSTRAINT ck_enc_status CHECK (status IN ('OPEN','REVIEWING','DECIDED','CLOSED'));

-- 3. Notifications for messages and patient shares (REPORT_SHARED replaces the misuse of REFILL_REQUESTED).
ALTER TABLE notification DROP CHECK ck_notif_kind;
ALTER TABLE notification ADD CONSTRAINT ck_notif_kind CHECK (kind IN
 ('APPOINTMENT_UPDATED','SUMMARY_RELEASED','DIAGNOSIS_RELEASED','PRESCRIPTION_RELEASED','REFILL_REQUESTED','REFILL_DECIDED',
  'MESSAGE_RECEIVED','REPORT_SHARED'));

-- 4. Structured visit explainer: the clinician writes each section; the patient sees exactly this text.
ALTER TABLE patient_release
  ADD COLUMN findings_text TEXT NULL AFTER summary_text,
  ADD COLUMN next_steps_text TEXT NULL AFTER findings_text,
  ADD COLUMN warning_signs_text TEXT NULL AFTER next_steps_text;

-- 5. Care-team messages: one thread per topic between a patient and an assigned doctor.
CREATE TABLE care_thread (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  organization_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL,
  doctor_id BIGINT NOT NULL,
  encounter_id BIGINT NULL,
  subject VARCHAR(160) NOT NULL,
  status VARCHAR(12) NOT NULL DEFAULT 'OPEN',
  created_by BIGINT NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  last_message_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  version INT NOT NULL DEFAULT 0,
  CONSTRAINT fk_ct_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT fk_ct_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id),
  CONSTRAINT fk_ct_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id),
  CONSTRAINT fk_ct_encounter FOREIGN KEY (encounter_id) REFERENCES encounter(id),
  CONSTRAINT fk_ct_creator FOREIGN KEY (created_by) REFERENCES app_user(id),
  CONSTRAINT ck_ct_status CHECK (status IN ('OPEN','CLOSED')),
  KEY ix_ct_patient (patient_id, last_message_at),
  KEY ix_ct_doctor (doctor_id, status, last_message_at)
) ENGINE=InnoDB;

-- Messages are append-only. An attachment is a frozen snapshot of what the sender shared
-- (for example a companion answer), so the doctor reads exactly what the patient saw.
CREATE TABLE care_message (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  thread_id BIGINT NOT NULL,
  sender_id BIGINT NOT NULL,
  sender_role VARCHAR(12) NOT NULL,
  body VARCHAR(4000) NOT NULL,
  attachment_kind VARCHAR(24) NULL,
  attachment_ref BIGINT NULL,
  attachment_json JSON NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  read_at TIMESTAMP(6) NULL,
  CONSTRAINT fk_cmsg_thread FOREIGN KEY (thread_id) REFERENCES care_thread(id),
  CONSTRAINT fk_cmsg_sender FOREIGN KEY (sender_id) REFERENCES app_user(id),
  CONSTRAINT ck_cmsg_role CHECK (sender_role IN ('PATIENT','DOCTOR')),
  CONSTRAINT ck_cmsg_attachment CHECK (attachment_kind IS NULL OR attachment_kind IN ('ASSISTANT_ANSWER','SYMPTOM_REPORT','VITALS_SNAPSHOT')),
  KEY ix_cmsg_thread (thread_id, created_at)
) ENGINE=InnoDB;

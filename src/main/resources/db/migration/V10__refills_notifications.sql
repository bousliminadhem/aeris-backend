-- V10: prescription refill requests + backend-owned notification center

CREATE TABLE refill_request (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  organization_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL,
  doctor_id BIGINT NOT NULL,
  medication_name VARCHAR(240) NOT NULL,
  note VARCHAR(500) NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'REQUESTED',
  decision_note VARCHAR(500) NULL,
  decided_by BIGINT NULL,
  decided_at DATETIME(6) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_refill_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT fk_refill_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id),
  CONSTRAINT fk_refill_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id),
  CONSTRAINT fk_refill_decider FOREIGN KEY (decided_by) REFERENCES app_user(id),
  CONSTRAINT ck_refill_status CHECK (status IN ('REQUESTED','APPROVED','DENIED','FULFILLED')),
  KEY ix_refill_doctor(doctor_id, status),
  KEY ix_refill_patient(patient_id, status)
) ENGINE=InnoDB;

CREATE TABLE notification (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  organization_id BIGINT NOT NULL,
  recipient_id BIGINT NOT NULL,
  kind VARCHAR(40) NOT NULL,
  title VARCHAR(200) NOT NULL,
  body VARCHAR(500) NULL,
  read_at DATETIME(6) NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_notif_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT fk_notif_recipient FOREIGN KEY (recipient_id) REFERENCES app_user(id),
  CONSTRAINT ck_notif_kind CHECK (kind IN ('APPOINTMENT_UPDATED','SUMMARY_RELEASED','DIAGNOSIS_RELEASED','PRESCRIPTION_RELEASED','REFILL_REQUESTED','REFILL_DECIDED')),
  KEY ix_notif_recipient(recipient_id, read_at, created_at)
) ENGINE=InnoDB;

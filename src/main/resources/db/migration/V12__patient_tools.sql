-- V12: patient-facing care discovery + health log + shareable educational reports
-- Framing: patient tools are educational and rule-based, never diagnostic. Ratings are
-- seeded synthetic summaries (disclosed). Patient-entered vitals feed the future ML work.

ALTER TABLE doctor_profile
  ADD COLUMN clinic_name VARCHAR(160) NULL,
  ADD COLUMN city VARCHAR(120) NULL,
  ADD COLUMN latitude DECIMAL(9,6) NULL,
  ADD COLUMN longitude DECIMAL(9,6) NULL;

CREATE TABLE doctor_rating_summary (
  doctor_id BIGINT PRIMARY KEY,
  average DECIMAL(2,1) NOT NULL,
  total INT NOT NULL,
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_rate_doc FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id),
  CONSTRAINT ck_rate_avg CHECK (average BETWEEN 1.0 AND 5.0)
) ENGINE=InnoDB;

CREATE TABLE doctor_rating_review (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  doctor_id BIGINT NOT NULL,
  stars TINYINT NOT NULL,
  author_label VARCHAR(80) NOT NULL DEFAULT 'Synthetic patient',
  comment VARCHAR(400) NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_review_doc FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id),
  CONSTRAINT ck_review_stars CHECK (stars BETWEEN 1 AND 5)
) ENGINE=InnoDB;

CREATE TABLE patient_vitals_entry (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  patient_id BIGINT NOT NULL,
  type VARCHAR(40) NOT NULL,
  numeric_value DECIMAL(10,3) NOT NULL,
  unit VARCHAR(24) NOT NULL,
  device_note VARCHAR(120) NULL,
  shared TINYINT(1) NOT NULL DEFAULT 1,
  recorded_at DATETIME(6) NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_pv_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id),
  CONSTRAINT ck_pv_type CHECK (type IN ('SPO2','HEART_RATE','RESP_RATE','TEMPERATURE','WEIGHT')),
  KEY ix_pv_patient(patient_id, type, recorded_at)
) ENGINE=InnoDB;

CREATE TABLE patient_report (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  patient_id BIGINT NOT NULL,
  kind VARCHAR(24) NOT NULL DEFAULT 'SYMPTOM_CHECK',
  input_json JSON NOT NULL,
  report_json JSON NOT NULL,
  rule_version VARCHAR(24) NOT NULL DEFAULT 'guidance-v1',
  status VARCHAR(12) NOT NULL DEFAULT 'DRAFT',
  shared_with_doctor_id BIGINT NULL,
  shared_at DATETIME(6) NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_pr_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id),
  CONSTRAINT fk_pr_doctor FOREIGN KEY (shared_with_doctor_id) REFERENCES doctor_profile(user_id),
  CONSTRAINT ck_pr_kind CHECK (kind IN ('SYMPTOM_CHECK')),
  CONSTRAINT ck_pr_status CHECK (status IN ('DRAFT','SHARED')),
  KEY ix_pr_patient(patient_id, created_at),
  KEY ix_pr_doctor(shared_with_doctor_id, created_at)
) ENGINE=InnoDB;

-- Synthetic seed: clinic locations around Tunis, ratings, sample reviews.
UPDATE doctor_profile SET clinic_name='Central Clinic', city='Tunis', latitude=36.806500, longitude=10.181500 WHERE user_id=1;
UPDATE doctor_profile SET clinic_name='North Health Centre', city='Ariana', latitude=36.862500, longitude=10.195600 WHERE user_id=4;
UPDATE doctor_profile SET clinic_name='Riverside Practice', city='La Marsa', latitude=36.878300, longitude=10.324700 WHERE user_id=5;

INSERT INTO doctor_rating_summary(doctor_id,average,total) VALUES (1,4.8,26),(4,4.6,19),(5,4.7,33);
INSERT INTO doctor_rating_review(doctor_id,stars,author_label,comment) VALUES
 (1,5,'Synthetic patient','Explained every step of the respiratory assessment with patience.'),
 (1,4,'Synthetic patient','Short wait, thorough follow-up plan, clear explanations.'),
 (4,5,'Synthetic patient','Helped me understand my inhaler technique properly.'),
 (4,4,'Synthetic patient','Very knowledgeable; clinic can be busy at peak hours.'),
 (5,5,'Synthetic patient','Coordinated my referral quickly and kindly.'),
 (5,4,'Synthetic patient','Great listener; follows up on time.');

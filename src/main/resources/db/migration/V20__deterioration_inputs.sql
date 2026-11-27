-- Deterioration early-warning module: the inputs the model needs that AERIS did not store yet.
-- Additive only: one nullable column on an existing table and one new table.

-- Sex recorded at birth (the model and the cardiac risk model use it). NULL = not recorded.
ALTER TABLE patient_profile
  ADD COLUMN sex VARCHAR(8) NULL,
  ADD CONSTRAINT ck_patient_sex CHECK (sex IS NULL OR sex IN ('FEMALE','MALE'));

-- Timestamped lab results of an encounter (one row per value, like vital_observation).
-- Types, units and plausible ranges are enforced by LabRules; retracted, never deleted.
CREATE TABLE lab_result (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  encounter_id BIGINT NOT NULL,
  type VARCHAR(40) NOT NULL,
  numeric_value DECIMAL(12,4) NOT NULL,
  unit VARCHAR(24) NOT NULL,
  measured_at DATETIME(6) NOT NULL,
  entered_by BIGINT NOT NULL,
  source VARCHAR(100) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY ix_lab_encounter_time (encounter_id, measured_at),
  CONSTRAINT fk_lab_encounter FOREIGN KEY (encounter_id) REFERENCES encounter(id),
  CONSTRAINT fk_lab_entered_by FOREIGN KEY (entered_by) REFERENCES app_user(id),
  CONSTRAINT ck_lab_status CHECK (status IN ('ACTIVE','RETRACTED'))
) ENGINE=InnoDB;

-- Timeline: one event when a batch of vitals/labs is saved (keeps every value earlier migrations allow).
ALTER TABLE encounter_event DROP CHECK ck_ee_type;
ALTER TABLE encounter_event ADD CONSTRAINT ck_ee_type CHECK (event_type IN
 ('ENCOUNTER_CREATED','STATUS_CHANGED','PLAN_UPDATED','NOTE_ADDED','VITALS_RECORDED','IMAGING_ATTACHED','AUDIO_ATTACHED',
  'PATIENT_CONTEXT_NOTED','SUMMARY_RELEASED','CLINICIAN_REVIEWED','ENCOUNTER_REASSIGNED','FLAG_RAISED',
  'DIAGNOSIS_RECORDED','DIAGNOSIS_RETRACTED','DIAGNOSIS_RELEASED',
  'PRESCRIPTION_DRAFTED','PRESCRIPTION_SIGNED','PRESCRIPTION_VOIDED','PRESCRIPTION_RELEASED',
  'AUDIO_ANALYZED','AUDIO_ANALYSIS_FAILED',
  'IMAGING_ANALYZED','IMAGING_ANALYSIS_FAILED',
  'MEASUREMENTS_RECORDED'));

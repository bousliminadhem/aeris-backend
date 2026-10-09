-- V11: rule-based vitals flags + encounter reassignment + admin tooling
-- Flags are transparent rule-based prompts (threshold/trend), never model output and never "AI".

ALTER TABLE encounter_event DROP CHECK ck_ee_type;
ALTER TABLE encounter_event ADD CONSTRAINT ck_ee_type CHECK (event_type IN
 ('ENCOUNTER_CREATED','STATUS_CHANGED','PLAN_UPDATED','NOTE_ADDED','VITALS_RECORDED','IMAGING_ATTACHED','AUDIO_ATTACHED','PATIENT_CONTEXT_NOTED','SUMMARY_RELEASED','CLINICIAN_REVIEWED','ENCOUNTER_REASSIGNED','FLAG_RAISED'));

CREATE TABLE observation_flag (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  encounter_id BIGINT NOT NULL,
  observation_id BIGINT NULL,
  flag_type VARCHAR(32) NOT NULL,
  severity VARCHAR(12) NOT NULL DEFAULT 'ATTENTION',
  message VARCHAR(240) NOT NULL,
  rule_version VARCHAR(24) NOT NULL DEFAULT 'rules-v1',
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_flag_enc FOREIGN KEY (encounter_id) REFERENCES encounter(id),
  CONSTRAINT fk_flag_obs FOREIGN KEY (observation_id) REFERENCES vital_observation(id),
  CONSTRAINT ck_flag_type CHECK (flag_type IN ('LOW_SPO2','HIGH_RESP_RATE','HIGH_HEART_RATE','FEVER','SPO2_TREND_DROP')),
  CONSTRAINT ck_flag_severity CHECK (severity IN ('INFO','ATTENTION')),
  KEY ix_flag_enc(encounter_id, created_at)
) ENGINE=InnoDB;

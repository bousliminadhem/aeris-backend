-- V18: lung-sound analysis by the respiratory-audio worker (docs/engineering/AUDIO_WORKER_INTEGRATION.md).
-- Additive only. Widened CHECK constraints keep every value that existing rows use.

-- 1. The stethoscope used for a lung-sound recording; NULL means other or unknown.
ALTER TABLE audio_recording ADD COLUMN device VARCHAR(40) NULL AFTER body_location;
ALTER TABLE audio_recording ADD CONSTRAINT ck_aud_device CHECK (device IS NULL OR device IN ('Litt3200','LittC2SE','Meditron','AKGC417L'));

-- 2. Model jobs name the record they analyse, who asked, and why they failed.
--    Results stay immutable in ai_result; a re-run is a new job.
ALTER TABLE ai_job
  ADD COLUMN subject_type VARCHAR(40) NULL AFTER feature_key,
  ADD COLUMN subject_id BIGINT NULL AFTER subject_type,
  ADD COLUMN requested_by BIGINT NULL AFTER subject_id,
  ADD COLUMN attempts INT NOT NULL DEFAULT 0 AFTER status,
  ADD COLUMN error_code VARCHAR(40) NULL AFTER attempts,
  ADD COLUMN error_message VARCHAR(500) NULL AFTER error_code,
  ADD COLUMN started_at DATETIME(6) NULL AFTER requested_at,
  ADD KEY ix_ai_job_subject(subject_type, subject_id, id),
  ADD KEY ix_ai_job_status(feature_key, status),
  ADD CONSTRAINT fk_ai_job_requested_by FOREIGN KEY (requested_by) REFERENCES app_user(id);

-- 3. Timeline entries for analysis outcomes.
ALTER TABLE encounter_event DROP CHECK ck_ee_type;
ALTER TABLE encounter_event ADD CONSTRAINT ck_ee_type CHECK (event_type IN
 ('ENCOUNTER_CREATED','STATUS_CHANGED','PLAN_UPDATED','NOTE_ADDED','VITALS_RECORDED','IMAGING_ATTACHED','AUDIO_ATTACHED',
  'PATIENT_CONTEXT_NOTED','SUMMARY_RELEASED','CLINICIAN_REVIEWED','ENCOUNTER_REASSIGNED','FLAG_RAISED',
  'DIAGNOSIS_RECORDED','DIAGNOSIS_RETRACTED','DIAGNOSIS_RELEASED',
  'PRESCRIPTION_DRAFTED','PRESCRIPTION_SIGNED','PRESCRIPTION_VOIDED','PRESCRIPTION_RELEASED',
  'AUDIO_ANALYZED','AUDIO_ANALYSIS_FAILED'));

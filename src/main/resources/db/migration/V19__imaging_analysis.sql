-- V19: chest X-ray analysis by the CXR worker (computer_vision repo, FastAPI port 8014).
-- Additive only. ai_job already carries subject/attempts/error columns since V18; results stay
-- immutable in ai_result (worker JSON + source_refs with input hash and stored overlay refs).
-- The widened CHECK keeps every event type that existing rows use (list copied from V18).

ALTER TABLE encounter_event DROP CHECK ck_ee_type;
ALTER TABLE encounter_event ADD CONSTRAINT ck_ee_type CHECK (event_type IN
 ('ENCOUNTER_CREATED','STATUS_CHANGED','PLAN_UPDATED','NOTE_ADDED','VITALS_RECORDED','IMAGING_ATTACHED','AUDIO_ATTACHED',
  'PATIENT_CONTEXT_NOTED','SUMMARY_RELEASED','CLINICIAN_REVIEWED','ENCOUNTER_REASSIGNED','FLAG_RAISED',
  'DIAGNOSIS_RECORDED','DIAGNOSIS_RETRACTED','DIAGNOSIS_RELEASED',
  'PRESCRIPTION_DRAFTED','PRESCRIPTION_SIGNED','PRESCRIPTION_VOIDED','PRESCRIPTION_RELEASED',
  'AUDIO_ANALYZED','AUDIO_ANALYSIS_FAILED',
  'IMAGING_ANALYZED','IMAGING_ANALYSIS_FAILED'));

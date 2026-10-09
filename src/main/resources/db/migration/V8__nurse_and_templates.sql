-- V8: nurse role + note templates
-- Nurse is a limited clinical role: assigned-patient chart read, vitals entry, audio upload,
-- emergency intake. No notes authoring, no diagnoses/prescriptions, no release, no status moves.
-- Statements are idempotent: this migration may re-run after a partially applied attempt
-- (the demo account intentionally has no DROP privilege).

ALTER TABLE app_user DROP CHECK ck_user_role;
ALTER TABLE app_user ADD CONSTRAINT ck_user_role CHECK (role IN ('DOCTOR','PATIENT','ADMIN','NURSE'));

CREATE TABLE IF NOT EXISTS nurse_patient_assignment (
  nurse_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL,
  assigned_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (nurse_id, patient_id),
  CONSTRAINT fk_nurse_assign_nurse FOREIGN KEY (nurse_id) REFERENCES app_user(id),
  CONSTRAINT fk_nurse_assign_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id)
) ENGINE=InnoDB;

-- Idempotent seed: do not hardcode auto-increment IDs (QA accounts may already occupy IDs).
INSERT INTO app_user(organization_id,email,display_name,role)
SELECT 1,'nurse@aeris.test','Nora Ben Salah','NURSE'
WHERE NOT EXISTS (SELECT 1 FROM app_user WHERE email='nurse@aeris.test');
INSERT INTO nurse_patient_assignment(nurse_id,patient_id)
SELECT u.id,2 FROM app_user u
WHERE u.email='nurse@aeris.test'
  AND NOT EXISTS (SELECT 1 FROM nurse_patient_assignment n WHERE n.nurse_id=u.id AND n.patient_id=2);

INSERT INTO note_template(organization_id,owner_id,title,body,visit_type)
SELECT 1,NULL,'SOAP — emergency respiratory',
'Subjective: onset, duration, character of dyspnoea; chest pain; cough; sputum; fever.
Objective: vitals (SpO2, RR, HR, BP, T); auscultation findings; work of breathing; imaging summary.
Assessment: working impression with differentials considered.
Plan: investigations, treatment started, escalation criteria, follow-up.','EMERGENCY'
WHERE NOT EXISTS (SELECT 1 FROM note_template WHERE title='SOAP — emergency respiratory');
INSERT INTO note_template(organization_id,owner_id,title,body,visit_type)
SELECT 1,NULL,'Follow-up structure',
'Interval history since last visit:
Symptom change:
Adherence and tolerance:
Objective review (latest vitals, imaging):
Plan and next follow-up:','FOLLOW_UP'
WHERE NOT EXISTS (SELECT 1 FROM note_template WHERE title='Follow-up structure');
INSERT INTO note_template(organization_id,owner_id,title,body,visit_type)
SELECT 1,NULL,'Consultation intake',
'Presenting complaint:
History of presenting complaint:
Past medical history:
Medications and allergies:
Social and smoking history:
Assessment:
Plan:',NULL
WHERE NOT EXISTS (SELECT 1 FROM note_template WHERE title='Consultation intake');

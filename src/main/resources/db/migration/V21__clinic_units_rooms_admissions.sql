-- Clinic layout and inpatient stays: units -> rooms -> beds, admissions with bed history,
-- nurses assigned to units, outpatient check-in. Additive only: new tables, two nullable
-- columns on encounter, and widened check lists. Encounters stay the unit of clinical work;
-- an admission wraps the encounter of a patient who stays.

CREATE TABLE care_unit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  organization_id BIGINT NOT NULL,
  code VARCHAR(16) NOT NULL,
  name VARCHAR(120) NOT NULL,
  kind VARCHAR(16) NOT NULL,
  floor_label VARCHAR(40) NULL,
  -- default interval between nurse rounds for patients admitted here (hours)
  observation_hours INT NOT NULL DEFAULT 4,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_unit_code (organization_id, code),
  CONSTRAINT fk_unit_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT ck_unit_kind CHECK (kind IN ('OUTPATIENT','EMERGENCY','WARD','ICU')),
  CONSTRAINT ck_unit_obs CHECK (observation_hours BETWEEN 1 AND 24)
) ENGINE=InnoDB;

CREATE TABLE room (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  unit_id BIGINT NOT NULL,
  code VARCHAR(16) NOT NULL,
  kind VARCHAR(16) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_room_code (unit_id, code),
  CONSTRAINT fk_room_unit FOREIGN KEY (unit_id) REFERENCES care_unit(id),
  CONSTRAINT ck_room_kind CHECK (kind IN ('CONSULTATION','TRIAGE','WARD','ICU'))
) ENGINE=InnoDB;

CREATE TABLE bed (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  room_id BIGINT NOT NULL,
  label VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'AVAILABLE',
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_bed_label (room_id, label),
  CONSTRAINT fk_bed_room FOREIGN KEY (room_id) REFERENCES room(id),
  CONSTRAINT ck_bed_status CHECK (status IN ('AVAILABLE','OCCUPIED','CLEANING','OUT_OF_SERVICE'))
) ENGINE=InnoDB;

-- One stay. The generated columns make "one active stay per patient" and "one patient per bed"
-- database rules, not just application checks.
CREATE TABLE admission (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  organization_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL,
  encounter_id BIGINT NOT NULL,
  unit_id BIGINT NOT NULL,
  bed_id BIGINT NULL,
  attending_doctor_id BIGINT NOT NULL,
  reason VARCHAR(500) NOT NULL,
  observation_hours INT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ADMITTED',
  admitted_at DATETIME(6) NOT NULL,
  admitted_by BIGINT NOT NULL,
  discharged_at DATETIME(6) NULL,
  discharged_by BIGINT NULL,
  discharge_note VARCHAR(1000) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  active_patient BIGINT GENERATED ALWAYS AS (IF(status = 'ADMITTED', patient_id, NULL)) STORED,
  active_bed BIGINT GENERATED ALWAYS AS (IF(status = 'ADMITTED', bed_id, NULL)) STORED,
  UNIQUE KEY uq_adm_encounter (encounter_id),
  UNIQUE KEY uq_adm_active_patient (active_patient),
  UNIQUE KEY uq_adm_active_bed (active_bed),
  KEY ix_adm_unit (unit_id, status),
  CONSTRAINT fk_adm_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT fk_adm_patient FOREIGN KEY (patient_id) REFERENCES patient_profile(user_id),
  CONSTRAINT fk_adm_encounter FOREIGN KEY (encounter_id) REFERENCES encounter(id),
  CONSTRAINT fk_adm_unit FOREIGN KEY (unit_id) REFERENCES care_unit(id),
  CONSTRAINT fk_adm_bed FOREIGN KEY (bed_id) REFERENCES bed(id),
  CONSTRAINT fk_adm_doctor FOREIGN KEY (attending_doctor_id) REFERENCES doctor_profile(user_id),
  CONSTRAINT fk_adm_by FOREIGN KEY (admitted_by) REFERENCES app_user(id),
  CONSTRAINT fk_adm_discharged_by FOREIGN KEY (discharged_by) REFERENCES app_user(id),
  CONSTRAINT ck_adm_status CHECK (status IN ('ADMITTED','DISCHARGED')),
  CONSTRAINT ck_adm_obs CHECK (observation_hours BETWEEN 1 AND 24)
) ENGINE=InnoDB;

-- Bed history of a stay: every move is kept (to_at NULL = current bed).
CREATE TABLE bed_assignment (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  admission_id BIGINT NOT NULL,
  bed_id BIGINT NOT NULL,
  from_at DATETIME(6) NOT NULL,
  to_at DATETIME(6) NULL,
  moved_by BIGINT NOT NULL,
  reason VARCHAR(300) NULL,
  KEY ix_ba_admission (admission_id, from_at),
  CONSTRAINT fk_ba_admission FOREIGN KEY (admission_id) REFERENCES admission(id),
  CONSTRAINT fk_ba_bed FOREIGN KEY (bed_id) REFERENCES bed(id),
  CONSTRAINT fk_ba_by FOREIGN KEY (moved_by) REFERENCES app_user(id)
) ENGINE=InnoDB;

-- A nurse covers a unit. Access control still goes through nurse_patient_assignment: admitting
-- a patient to a unit grants its nurses, and covering a unit grants its current patients.
CREATE TABLE nurse_unit_assignment (
  nurse_id BIGINT NOT NULL,
  unit_id BIGINT NOT NULL,
  assigned_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (nurse_id, unit_id),
  CONSTRAINT fk_nua_nurse FOREIGN KEY (nurse_id) REFERENCES app_user(id),
  CONSTRAINT fk_nua_unit FOREIGN KEY (unit_id) REFERENCES care_unit(id)
) ENGINE=InnoDB;

-- Outpatient visits: the consultation room and the check-in time.
ALTER TABLE encounter
  ADD COLUMN room_id BIGINT NULL,
  ADD COLUMN checked_in_at DATETIME(6) NULL,
  ADD CONSTRAINT fk_enc_room FOREIGN KEY (room_id) REFERENCES room(id);

-- Timeline and notifications (every value earlier migrations allow is kept).
ALTER TABLE encounter_event DROP CHECK ck_ee_type;
ALTER TABLE encounter_event ADD CONSTRAINT ck_ee_type CHECK (event_type IN
 ('ENCOUNTER_CREATED','STATUS_CHANGED','PLAN_UPDATED','NOTE_ADDED','VITALS_RECORDED','IMAGING_ATTACHED','AUDIO_ATTACHED',
  'PATIENT_CONTEXT_NOTED','SUMMARY_RELEASED','CLINICIAN_REVIEWED','ENCOUNTER_REASSIGNED','FLAG_RAISED',
  'DIAGNOSIS_RECORDED','DIAGNOSIS_RETRACTED','DIAGNOSIS_RELEASED',
  'PRESCRIPTION_DRAFTED','PRESCRIPTION_SIGNED','PRESCRIPTION_VOIDED','PRESCRIPTION_RELEASED',
  'AUDIO_ANALYZED','AUDIO_ANALYSIS_FAILED',
  'IMAGING_ANALYZED','IMAGING_ANALYSIS_FAILED',
  'MEASUREMENTS_RECORDED',
  'PATIENT_ADMITTED','PATIENT_TRANSFERRED','PATIENT_DISCHARGED','PATIENT_CHECKED_IN','DETERIORATION_ALERT'));

ALTER TABLE notification DROP CHECK ck_notif_kind;
ALTER TABLE notification ADD CONSTRAINT ck_notif_kind CHECK (kind IN
 ('APPOINTMENT_UPDATED','SUMMARY_RELEASED','DIAGNOSIS_RELEASED','PRESCRIPTION_RELEASED','REFILL_REQUESTED','REFILL_DECIDED',
  'MESSAGE_RECEIVED','REPORT_SHARED',
  'PATIENT_ADMITTED','PATIENT_CHECKED_IN','DETERIORATION_ALERT'));

-- Synthetic demo layout for organization 1 (idempotent; no hard-coded auto-increment ids).
INSERT INTO care_unit(organization_id,code,name,kind,floor_label,observation_hours)
SELECT 1,c.code,c.name,c.kind,c.floor_label,c.obs FROM (
  SELECT 'OPD' code,'Outpatient clinic' name,'OUTPATIENT' kind,'Ground floor' floor_label,4 obs UNION ALL
  SELECT 'ED','Emergency department','EMERGENCY','Ground floor',1 UNION ALL
  SELECT 'MED','Medicine ward','WARD','2nd floor',4 UNION ALL
  SELECT 'ICU','Intensive care unit','ICU','3rd floor',1) c
WHERE EXISTS (SELECT 1 FROM organization WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM care_unit u WHERE u.organization_id=1 AND u.code=c.code);

INSERT INTO room(unit_id,code,kind)
SELECT u.id,r.code,r.kind FROM care_unit u JOIN (
  SELECT 'OPD' unit,'C1' code,'CONSULTATION' kind UNION ALL SELECT 'OPD','C2','CONSULTATION' UNION ALL SELECT 'OPD','C3','CONSULTATION' UNION ALL
  SELECT 'ED','T1','TRIAGE' UNION ALL SELECT 'ED','B1','WARD' UNION ALL
  SELECT 'MED','201','WARD' UNION ALL SELECT 'MED','202','WARD' UNION ALL SELECT 'MED','203','WARD' UNION ALL
  SELECT 'ICU','ICU-1','ICU' UNION ALL SELECT 'ICU','ICU-2','ICU' UNION ALL SELECT 'ICU','ICU-3','ICU' UNION ALL SELECT 'ICU','ICU-4','ICU') r
  ON r.unit=u.code AND u.organization_id=1
WHERE NOT EXISTS (SELECT 1 FROM room x WHERE x.unit_id=u.id AND x.code=r.code);

-- Beds: two per ward room and per emergency bay, one per ICU box. Consultation and triage rooms have none.
INSERT INTO bed(room_id,label)
SELECT r.id,b.label FROM room r JOIN care_unit u ON u.id=r.unit_id AND u.organization_id=1
JOIN (SELECT 'A' label UNION ALL SELECT 'B') b ON (r.kind='WARD' OR (r.kind='ICU' AND b.label='A'))
WHERE NOT EXISTS (SELECT 1 FROM bed x WHERE x.room_id=r.id AND x.label=b.label);

INSERT INTO nurse_unit_assignment(nurse_id,unit_id)
SELECT n.id,u.id FROM app_user n JOIN care_unit u ON u.organization_id=n.organization_id
WHERE n.email='nurse@aeris.test' AND n.role='NURSE'
  AND NOT EXISTS (SELECT 1 FROM nurse_unit_assignment x WHERE x.nurse_id=n.id AND x.unit_id=u.id);

ALTER TABLE diagnosis ADD COLUMN released_at DATETIME(6) NULL;
UPDATE diagnosis d JOIN patient_release r ON r.encounter_id=d.encounter_id SET d.released_at=r.released_at WHERE d.status='CONFIRMED' AND d.created_at<=r.released_at;

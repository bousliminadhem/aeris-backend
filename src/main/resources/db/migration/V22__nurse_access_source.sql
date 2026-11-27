-- Nurse access that follows the clinic layout must also end with it.
-- Additive only: one nullable column. NULL = a standing assignment (seeded or set by hand), never
-- revoked automatically. 'UNIT' = granted because the nurse covers the patient's unit, 'CHECK_IN' =
-- granted because the nurse checked the patient in for today's visit. NurseAccessService removes a
-- UNIT or CHECK_IN grant once nothing justifies it any more (see that class for the rule).
ALTER TABLE nurse_patient_assignment
  ADD COLUMN source VARCHAR(16) NULL,
  ADD CONSTRAINT ck_npa_source CHECK (source IS NULL OR source IN ('UNIT','CHECK_IN'));

-- Before this migration only the V21 clinic flows created grants, so every row added after V21 was
-- installed is a unit or check-in grant. Rows from before V21 stay standing assignments.
UPDATE nurse_patient_assignment g
   SET g.source = 'UNIT'
 WHERE g.source IS NULL
   AND g.assigned_at >= (SELECT h.installed_on FROM flyway_schema_history h WHERE h.version = '21' AND h.success = 1);

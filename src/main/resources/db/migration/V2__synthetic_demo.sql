INSERT INTO organization(id,name,region_code) VALUES (1,'Aeris Synthetic Research','DEMO');
INSERT INTO specialty(id,name) VALUES (1,'Emergency medicine'),(2,'Pulmonology'),(3,'Primary care');
INSERT INTO app_user(id,organization_id,email,display_name,role) VALUES
 (1,1,'doctor@aeris.test','Dr. Elena Park','DOCTOR'),
 (2,1,'patient@aeris.test','Maya Laurent','PATIENT'),
 (3,1,'admin@aeris.test','Alex Morgan','ADMIN'),
 (4,1,'moreau@aeris.test','Dr. Camille Moreau','DOCTOR'),
 (5,1,'haddad@aeris.test','Dr. Sami Haddad','DOCTOR');
INSERT INTO doctor_profile(user_id,specialty_id,public_bio,languages,location_label) VALUES
 (1,1,'Respiratory assessment and urgent follow-up','English, French','Central Clinic · remote'),
 (4,2,'Breathing concerns and long-term lung care','French, English','North Health Centre · remote'),
 (5,3,'Ongoing care and referral coordination','Arabic, French, English','Riverside Practice · remote');
INSERT INTO patient_profile(user_id,birth_date,preferred_language) VALUES (2,'1968-04-12','en');
INSERT INTO doctor_patient_assignment(doctor_id,patient_id) VALUES (1,2);
INSERT INTO availability_slot(doctor_id,starts_at_utc,ends_at_utc,zone_id) VALUES
 (1, UTC_TIMESTAMP(6) + INTERVAL 2 DAY, UTC_TIMESTAMP(6) + INTERVAL 2 DAY + INTERVAL 30 MINUTE,'UTC'),
 (1, UTC_TIMESTAMP(6) + INTERVAL 3 DAY, UTC_TIMESTAMP(6) + INTERVAL 3 DAY + INTERVAL 30 MINUTE,'UTC'),
 (4, UTC_TIMESTAMP(6) + INTERVAL 4 DAY, UTC_TIMESTAMP(6) + INTERVAL 4 DAY + INTERVAL 30 MINUTE,'UTC');
INSERT INTO encounter(id,organization_id,patient_id,doctor_id,visit_type,status,chief_complaint,occurred_at) VALUES
 (1,1,2,1,'EMERGENCY','OPEN','Shortness of breath and chest tightness',UTC_TIMESTAMP(6));
INSERT INTO vital_observation(encounter_id,observed_at,type,numeric_value,unit,source) VALUES
 (1,UTC_TIMESTAMP(6) - INTERVAL 2 HOUR,'SPO2',93,'percent','synthetic monitor'),
 (1,UTC_TIMESTAMP(6) - INTERVAL 1 HOUR,'SPO2',91,'percent','synthetic monitor'),
 (1,UTC_TIMESTAMP(6),'SPO2',89,'percent','synthetic monitor');

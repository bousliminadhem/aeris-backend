-- V9: recurring availability rules + doctor unavailability periods
-- Slot state machine (existing availability_slot.state): OPEN -> RESERVED (appointment) -> BLOCKED (unavailable).
-- Patients only ever see OPEN future slots; RESERVED slots (appointment exists) and BLOCKED
-- slots (doctor unavailable) are hidden by construction. Booking holds SELECT ... FOR UPDATE,
-- so a slot can never be double-booked.

CREATE TABLE availability_rule (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  doctor_id BIGINT NOT NULL,
  weekday TINYINT NOT NULL,
  start_minute SMALLINT NOT NULL,
  end_minute SMALLINT NOT NULL,
  slot_minutes SMALLINT NOT NULL DEFAULT 30,
  zone_id VARCHAR(64) NOT NULL,
  effective_from DATE NULL,
  effective_to DATE NULL,
  state VARCHAR(10) NOT NULL DEFAULT 'ACTIVE',
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_rule_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id),
  CONSTRAINT ck_rule_weekday CHECK (weekday BETWEEN 1 AND 7),
  CONSTRAINT ck_rule_minutes CHECK (end_minute > start_minute AND start_minute >= 0 AND end_minute <= 1440),
  CONSTRAINT ck_rule_slotlen CHECK (slot_minutes BETWEEN 10 AND 120),
  CONSTRAINT ck_rule_state CHECK (state IN ('ACTIVE','PAUSED')),
  KEY ix_rule_doctor(doctor_id, weekday, state)
) ENGINE=InnoDB;

CREATE TABLE unavailability (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  doctor_id BIGINT NOT NULL,
  starts_at_utc DATETIME(6) NOT NULL,
  ends_at_utc DATETIME(6) NOT NULL,
  reason VARCHAR(240) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_unavail_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profile(user_id),
  CONSTRAINT ck_unavail_time CHECK (ends_at_utc > starts_at_utc),
  KEY ix_unavail_doctor(doctor_id, starts_at_utc)
) ENGINE=InnoDB;

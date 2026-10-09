-- V13: grounded assistant sessions + messages
-- Every exchange persists the user question, the grounded answer, the exact citations
-- used, and the model/prompt versions — full auditability (FR-10/FR-12/FR-13).

CREATE TABLE chat_session (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  persona VARCHAR(16) NOT NULL,
  encounter_id BIGINT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_cs_user FOREIGN KEY (user_id) REFERENCES app_user(id),
  CONSTRAINT fk_cs_encounter FOREIGN KEY (encounter_id) REFERENCES encounter(id),
  CONSTRAINT ck_cs_persona CHECK (persona IN ('DOCTOR','PATIENT','ADMIN')),
  KEY ix_cs_user(user_id, created_at)
) ENGINE=InnoDB;

CREATE TABLE chat_message (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL,
  sender VARCHAR(12) NOT NULL,
  content VARCHAR(6000) NOT NULL,
  citations_json JSON NULL,
  model_version VARCHAR(80) NULL,
  prompt_version VARCHAR(24) NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_cm_session FOREIGN KEY (session_id) REFERENCES chat_session(id),
  CONSTRAINT ck_cm_sender CHECK (sender IN ('USER','ASSISTANT')),
  KEY ix_cm_session(session_id, created_at)
) ENGINE=InnoDB;

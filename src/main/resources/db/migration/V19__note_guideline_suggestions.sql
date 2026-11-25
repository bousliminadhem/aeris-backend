-- V19: guideline suggestions triggered by clinical note NER entities
CREATE TABLE IF NOT EXISTS note_guideline_suggestion(
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  note_id BIGINT NOT NULL,
  encounter_id BIGINT NOT NULL,
  chunk_id BIGINT NOT NULL,
  trigger_entity VARCHAR(400) NOT NULL,
  relevance_score DOUBLE NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_ngs_note FOREIGN KEY (note_id) REFERENCES clinical_note(id) ON DELETE CASCADE,
  CONSTRAINT fk_ngs_encounter FOREIGN KEY (encounter_id) REFERENCES encounter(id) ON DELETE CASCADE,
  CONSTRAINT fk_ngs_chunk FOREIGN KEY (chunk_id) REFERENCES guideline_chunk(id) ON DELETE CASCADE,
  UNIQUE KEY uq_note_chunk (note_id, chunk_id),
  KEY ix_ngs_encounter (encounter_id)
) ENGINE=InnoDB;

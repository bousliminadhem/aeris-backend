-- V16: guideline corpus (RAG) + clinical note entity extraction storage
-- Corpus is organization-scoped, versioned and explicitly approved before retrieval.
CREATE TABLE guideline_document(
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  organization_id BIGINT NOT NULL,
  title VARCHAR(240) NOT NULL,
  publisher VARCHAR(160) NULL,
  publication_year INT NULL,
  edition VARCHAR(80) NULL,
  source_url VARCHAR(600) NULL,
  licence VARCHAR(160) NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
  notes TEXT NULL,
  created_by BIGINT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT guideline_document_org FOREIGN KEY (organization_id) REFERENCES organization(id),
  CONSTRAINT guideline_document_status CHECK (status IN ('DRAFT','APPROVED','RETIRED'))
) ENGINE=InnoDB;

CREATE TABLE guideline_chunk(
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  document_id BIGINT NOT NULL,
  section VARCHAR(240) NULL,
  ordinal INT NOT NULL,
  content MEDIUMTEXT NOT NULL,
  token_count INT NOT NULL,
  strength VARCHAR(80) NULL,
  content_hash CHAR(64) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT guideline_chunk_doc FOREIGN KEY (document_id) REFERENCES guideline_document(id) ON DELETE CASCADE,
  CONSTRAINT guideline_chunk_status CHECK (status IN ('ACTIVE','RETIRED')),
  KEY guideline_chunk_doc_idx(document_id, ordinal),
  FULLTEXT KEY guideline_chunk_ft(content)
) ENGINE=InnoDB;

CREATE TABLE note_entity(
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  note_id BIGINT NOT NULL,
  encounter_id BIGINT NOT NULL,
  entity_type VARCHAR(60) NOT NULL,
  text VARCHAR(400) NOT NULL,
  normalized VARCHAR(400) NULL,
  negation BOOLEAN NOT NULL DEFAULT FALSE,
  uncertainty BOOLEAN NOT NULL DEFAULT FALSE,
  temporality VARCHAR(40) NULL,
  section VARCHAR(120) NULL,
  start_offset INT NULL,
  end_offset INT NULL,
  confidence DOUBLE NULL,
  model_version VARCHAR(80) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT note_entity_note FOREIGN KEY (note_id) REFERENCES clinical_note(id) ON DELETE CASCADE,
  CONSTRAINT note_entity_encounter FOREIGN KEY (encounter_id) REFERENCES encounter(id) ON DELETE CASCADE,
  KEY note_entity_note_idx(note_id, entity_type)
) ENGINE=InnoDB;

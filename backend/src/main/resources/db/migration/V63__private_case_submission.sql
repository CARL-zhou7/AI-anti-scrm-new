CREATE TABLE case_topic (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  author_id BIGINT UNSIGNED NOT NULL,
  category VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  current_draft_id BIGINT UNSIGNED,
  followup_count INT UNSIGNED NOT NULL,
  row_version INT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_topic_author (id, author_id),
  KEY ix_submission_activity (author_id, updated_at, id),
  FOREIGN KEY (author_id) REFERENCES sys_user(id),
  CHECK (followup_count <= 5)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE case_version (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  topic_id BIGINT UNSIGNED NOT NULL,
  version_no INT UNSIGNED NOT NULL,
  parent_id BIGINT UNSIGNED,
  created_by BIGINT UNSIGNED NOT NULL,
  private_text TEXT NOT NULL,
  reported_amount_yuan INT UNSIGNED,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_case_version_no (topic_id, version_no),
  UNIQUE KEY uq_case_version_topic (topic_id, id),
  UNIQUE KEY uq_case_version_owner (id, created_by),
  FOREIGN KEY (topic_id, created_by) REFERENCES case_topic(id, author_id),
  FOREIGN KEY (topic_id, parent_id) REFERENCES case_version(topic_id, id),
  CHECK ((version_no = 1 AND parent_id IS NULL) OR (version_no > 1 AND parent_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

ALTER TABLE case_topic ADD CONSTRAINT fk_case_current_draft
  FOREIGN KEY (id, current_draft_id) REFERENCES case_version(topic_id, id);

CREATE TABLE case_evidence (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  version_id BIGINT UNSIGNED NOT NULL,
  owner_id BIGINT UNSIGNED NOT NULL,
  source_type VARCHAR(32) NOT NULL,
  locator TEXT,
  private_quote TEXT NOT NULL,
  status VARCHAR(32) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY ix_case_evidence (version_id, status, id),
  FOREIGN KEY (version_id, owner_id) REFERENCES case_version(id, created_by),
  CHECK (source_type IN ('DOCUMENT', 'LINK', 'TESTIMONY', 'TEACHING'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE command_receipt (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  actor_scope VARCHAR(64) NOT NULL,
  operation VARCHAR(96) NOT NULL,
  request_key CHAR(36) NOT NULL,
  request_hash BINARY(32) NOT NULL,
  result_ref VARCHAR(128) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_command (actor_scope, operation, request_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE domain_job (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  kind VARCHAR(32) NOT NULL,
  business_key VARCHAR(128) NOT NULL,
  payload_ref VARCHAR(128) NOT NULL,
  status VARCHAR(32) NOT NULL,
  attempts INT UNSIGNED NOT NULL,
  run_after DATETIME(3) NOT NULL,
  lease_generation INT UNSIGNED NOT NULL DEFAULT 0,
  lease_until DATETIME(3),
  last_error_code VARCHAR(64),
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_domain_job (kind, business_key),
  KEY ix_domain_due (status, run_after)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE voice_transcript (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  owner_id BIGINT UNSIGNED NOT NULL,
  purpose VARCHAR(16) NOT NULL,
  job_id BIGINT UNSIGNED,
  status VARCHAR(16) NOT NULL,
  audio_ref VARCHAR(512) NOT NULL,
  mime_type VARCHAR(64) NOT NULL,
  byte_size BIGINT UNSIGNED NOT NULL,
  transcript_text MEDIUMTEXT,
  expires_at DATETIME(3) NOT NULL,
  error_code VARCHAR(64),
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_voice_job (job_id),
  KEY ix_voice_owner (owner_id, expires_at),
  FOREIGN KEY (owner_id) REFERENCES sys_user(id),
  CHECK (purpose IN ('SUBMISSION', 'REVERSE')),
  CHECK (status IN ('PENDING', 'READY', 'FAILED', 'EXPIRED')),
  CHECK (byte_size > 0 AND byte_size <= 10485760)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

ALTER TABLE case_version
  ADD COLUMN answers_json JSON NULL AFTER reported_amount_yuan,
  ADD COLUMN transcript_id BIGINT UNSIGNED NULL AFTER answers_json,
  ADD KEY ix_case_version_transcript (transcript_id),
  ADD CONSTRAINT fk_case_version_transcript
    FOREIGN KEY (transcript_id) REFERENCES voice_transcript(id);

CREATE TABLE case_check (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  version_id BIGINT UNSIGNED NOT NULL,
  kind VARCHAR(16) NOT NULL,
  attempt INT UNSIGNED NOT NULL,
  verdict VARCHAR(16) NOT NULL,
  stars TINYINT UNSIGNED,
  missing_json JSON,
  questions_json JSON,
  reason TEXT,
  quote_refs_json JSON,
  followup_count INT UNSIGNED NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_case_check_attempt (version_id, kind, attempt),
  KEY ix_case_check_version (version_id, kind, id),
  FOREIGN KEY (version_id) REFERENCES case_version(id),
  CHECK (kind IN ('CONTENT', 'COMPLETENESS')),
  CHECK (verdict IN ('PENDING', 'PASS', 'REJECT', 'HOLD')),
  CHECK (stars IS NULL OR (stars BETWEEN 1 AND 5)),
  CHECK (followup_count <= 5)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE admin_issue (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  reporter_id BIGINT UNSIGNED NOT NULL,
  kind VARCHAR(16) NOT NULL,
  target_ref VARCHAR(128) NOT NULL,
  topic_id BIGINT UNSIGNED NOT NULL,
  version_id BIGINT UNSIGNED NOT NULL,
  reason TEXT NOT NULL,
  status VARCHAR(16) NOT NULL,
  row_version INT UNSIGNED NOT NULL DEFAULT 0,
  assignee_id BIGINT UNSIGNED,
  resolution TEXT,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY ix_issue_owner (reporter_id, version_id, status),
  KEY ix_issue_queue (status, created_at),
  FOREIGN KEY (reporter_id) REFERENCES sys_user(id),
  FOREIGN KEY (assignee_id) REFERENCES sys_user(id),
  FOREIGN KEY (topic_id) REFERENCES case_topic(id),
  FOREIGN KEY (version_id) REFERENCES case_version(id),
  CHECK (kind IN ('APPEAL')),
  CHECK (status IN ('OPEN', 'IN_PROGRESS', 'RESOLVED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

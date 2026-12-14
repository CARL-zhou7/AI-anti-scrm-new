CREATE TABLE community_case (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  topic_id BIGINT UNSIGNED NOT NULL,
  source_version_id BIGINT UNSIGNED NOT NULL,
  author_id BIGINT UNSIGNED NOT NULL,
  category VARCHAR(32) NOT NULL,
  redacted_text TEXT NOT NULL,
  redacted_sources JSON NOT NULL,
  stars TINYINT UNSIGNED NOT NULL,
  redaction_policy VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL,
  admitted_at DATETIME(3) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_community_topic (topic_id),
  KEY ix_community_feed (status, admitted_at, id),
  KEY ix_community_category (category, status, admitted_at),
  KEY ix_community_version (source_version_id),
  FOREIGN KEY (topic_id) REFERENCES case_topic(id),
  FOREIGN KEY (source_version_id) REFERENCES case_version(id),
  FOREIGN KEY (author_id) REFERENCES sys_user(id),
  CHECK (stars BETWEEN 3 AND 5),
  CHECK (status IN ('VISIBLE', 'RESTRICTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_comment (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  topic_id BIGINT UNSIGNED NOT NULL,
  author_id BIGINT UNSIGNED NOT NULL,
  body TEXT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY ix_community_comment_feed (topic_id, created_at, id),
  KEY ix_community_comment_author (author_id, created_at),
  FOREIGN KEY (topic_id) REFERENCES case_topic(id),
  FOREIGN KEY (author_id) REFERENCES sys_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_like (
  topic_id BIGINT UNSIGNED NOT NULL,
  user_id BIGINT UNSIGNED NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (topic_id, user_id),
  KEY ix_community_like_stats (topic_id, created_at),
  KEY ix_community_like_user (user_id, created_at),
  FOREIGN KEY (topic_id) REFERENCES case_topic(id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_contribution (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  topic_id BIGINT UNSIGNED NOT NULL,
  case_version_id BIGINT UNSIGNED NOT NULL,
  base_version_id BIGINT UNSIGNED NOT NULL,
  author_id BIGINT UNSIGNED NOT NULL,
  body TEXT NOT NULL,
  source_refs JSON NOT NULL,
  source_comment_id BIGINT UNSIGNED,
  status VARCHAR(16) NOT NULL,
  job_id BIGINT UNSIGNED,
  error_code VARCHAR(64),
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_contribution_comment (source_comment_id),
  KEY ix_contribution_feed (topic_id, created_at, id),
  KEY ix_contribution_author (author_id, created_at),
  KEY ix_contribution_status (status, updated_at),
  FOREIGN KEY (topic_id) REFERENCES case_topic(id),
  FOREIGN KEY (case_version_id) REFERENCES case_version(id),
  FOREIGN KEY (base_version_id) REFERENCES case_version(id),
  FOREIGN KEY (author_id) REFERENCES sys_user(id),
  FOREIGN KEY (source_comment_id) REFERENCES community_comment(id),
  CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

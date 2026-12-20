CREATE TABLE community_review_context (
  review_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  base_review_id BIGINT UNSIGNED NULL,
  candidate_text TEXT NOT NULL,
  report_json JSON NOT NULL,
  publication_status VARCHAR(24) NOT NULL DEFAULT 'WAITING',
  FOREIGN KEY (review_id) REFERENCES review_item(id),
  CHECK (publication_status IN ('WAITING','PUBLISHED','BLOCKED','NOT_APPLICABLE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_case_publication (
  case_version_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  review_id BIGINT UNSIGNED NOT NULL UNIQUE,
  published_at DATETIME(3) NOT NULL,
  FOREIGN KEY (case_version_id) REFERENCES case_version(id),
  FOREIGN KEY (review_id) REFERENCES community_review_context(review_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_review_notice (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT UNSIGNED NOT NULL,
  topic_id BIGINT UNSIGNED NOT NULL,
  review_id BIGINT UNSIGNED NOT NULL,
  kind VARCHAR(24) NOT NULL,
  read_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL,
  UNIQUE KEY uq_community_notice (user_id,review_id,kind),
  KEY ix_community_notice_inbox (user_id,id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id),
  FOREIGN KEY (review_id) REFERENCES review_item(id),
  CHECK (kind IN ('CANDIDATE','PUBLISHED','BASE_CHANGED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_contribution_assessment (
  contribution_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  code VARCHAR(64) NOT NULL,
  reason VARCHAR(2000) NOT NULL,
  moderation_approved_by BIGINT UNSIGNED NULL,
  moderation_reviewed_at DATETIME(3) NULL,
  FOREIGN KEY (moderation_approved_by) REFERENCES sys_user(id),
  FOREIGN KEY (contribution_id) REFERENCES community_contribution(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

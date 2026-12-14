ALTER TABLE community_case
  ADD COLUMN approved_title VARCHAR(120) NULL,
  ADD COLUMN approved_title_version_id BIGINT UNSIGNED NULL,
  ADD CONSTRAINT fk_community_title_version FOREIGN KEY (topic_id, approved_title_version_id)
    REFERENCES case_version(topic_id, id),
  ADD CONSTRAINT ck_community_title_pair CHECK (
    (approved_title IS NULL) = (approved_title_version_id IS NULL)
  );

ALTER TABLE review_item
  ADD UNIQUE KEY uq_review_outcome_binding (id, proposal_id, case_version_id, frozen_hash);

CREATE TABLE community_case_outcome (
  review_id BIGINT UNSIGNED NOT NULL,
  proposal_id BIGINT UNSIGNED NOT NULL,
  topic_id BIGINT UNSIGNED NOT NULL,
  case_version_id BIGINT UNSIGNED NOT NULL,
  frozen_hash CHAR(64) NOT NULL,
  approved_title VARCHAR(120) NOT NULL,
  state VARCHAR(16) NOT NULL,
  approved_by BIGINT UNSIGNED NOT NULL,
  approved_at DATETIME(3) NOT NULL,
  withdrawn_at DATETIME(3) NULL,
  PRIMARY KEY (review_id),
  UNIQUE KEY uq_community_outcome_proposal (proposal_id),
  KEY ix_community_outcome_case (topic_id, case_version_id, state),
  CONSTRAINT fk_community_outcome_topic FOREIGN KEY (topic_id) REFERENCES community_case(topic_id),
  CONSTRAINT fk_community_outcome_version FOREIGN KEY (topic_id, case_version_id)
    REFERENCES case_version(topic_id, id),
  CONSTRAINT fk_community_outcome_review FOREIGN KEY (review_id, proposal_id, case_version_id, frozen_hash)
    REFERENCES review_item(id, proposal_id, case_version_id, frozen_hash),
  CONSTRAINT fk_community_outcome_approver FOREIGN KEY (approved_by) REFERENCES sys_user(id),
  CONSTRAINT ck_community_outcome_state CHECK (
    (state = 'ACTIVE' AND withdrawn_at IS NULL) OR (state = 'WITHDRAWN' AND withdrawn_at IS NOT NULL)
  )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

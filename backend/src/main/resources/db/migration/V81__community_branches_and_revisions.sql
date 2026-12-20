CREATE TABLE community_branch (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
  topic_id BIGINT UNSIGNED NOT NULL,
  parent_revision_id BIGINT UNSIGNED NULL,
  name VARCHAR(120) NOT NULL,
  reason TEXT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
  head_revision_id BIGINT UNSIGNED NULL,
  created_by BIGINT UNSIGNED NOT NULL,
  created_at DATETIME(3) NOT NULL,
  main_topic_id BIGINT UNSIGNED GENERATED ALWAYS AS (CASE WHEN parent_revision_id IS NULL THEN topic_id ELSE NULL END) STORED,
  UNIQUE KEY uq_community_main (main_topic_id),
  FOREIGN KEY (topic_id) REFERENCES case_topic(id),
  FOREIGN KEY (created_by) REFERENCES sys_user(id),
  CHECK (status IN ('DRAFT','ACTIVE','SUSPENDED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_revision (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
  branch_id BIGINT UNSIGNED NOT NULL,
  parent_revision_id BIGINT UNSIGNED NULL,
  base_revision_id BIGINT UNSIGNED NULL,
  review_id BIGINT UNSIGNED NOT NULL UNIQUE,
  text TEXT NOT NULL,
  summary VARCHAR(2000) NOT NULL,
  modes_json JSON NOT NULL,
  created_at DATETIME(3) NOT NULL,
  FOREIGN KEY (branch_id) REFERENCES community_branch(id),
  FOREIGN KEY (review_id) REFERENCES review_item(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_contribution_context (
  contribution_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  branch_id BIGINT UNSIGNED NOT NULL,
  base_revision_id BIGINT UNSIGNED NULL,
  draft_branch_id BIGINT UNSIGNED NULL,
  metadata_json JSON NOT NULL,
  FOREIGN KEY (contribution_id) REFERENCES community_contribution(id),
  FOREIGN KEY (branch_id) REFERENCES community_branch(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_review_binding (
  review_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  action VARCHAR(8) NOT NULL,
  branch_id BIGINT UNSIGNED NOT NULL,
  base_revision_id BIGINT UNSIGNED NULL,
  draft_branch_id BIGINT UNSIGNED NULL,
  base_text TEXT NOT NULL,
  application_status VARCHAR(24) NOT NULL DEFAULT 'WAITING',
  result_revision_id BIGINT UNSIGNED NULL,
  revalidates_review_id BIGINT UNSIGNED NULL UNIQUE,
  FOREIGN KEY (review_id) REFERENCES review_item(id),
  FOREIGN KEY (branch_id) REFERENCES community_branch(id),
  FOREIGN KEY (revalidates_review_id) REFERENCES review_item(id),
  CHECK (action IN ('INITIAL','AMEND','FORK')),
  CHECK (application_status IN ('WAITING','APPLIED','REVIEW_REQUIRED','NOT_APPLICABLE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE proposal_contribution (
  proposal_id BIGINT UNSIGNED NOT NULL,
  contribution_id BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (proposal_id,contribution_id),
  KEY ix_proposal_contributor (contribution_id,proposal_id),
  FOREIGN KEY (proposal_id) REFERENCES material_proposal(id),
  FOREIGN KEY (contribution_id) REFERENCES community_contribution(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE community_proposal_relation (
  contribution_id BIGINT UNSIGNED NOT NULL,
  related_id BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (contribution_id,related_id),
  FOREIGN KEY (contribution_id) REFERENCES community_contribution(id),
  FOREIGN KEY (related_id) REFERENCES community_contribution(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

ALTER TABLE community_branch
  ADD FOREIGN KEY (parent_revision_id) REFERENCES community_revision(id),
  ADD FOREIGN KEY (head_revision_id) REFERENCES community_revision(id);
ALTER TABLE community_revision
  ADD FOREIGN KEY (parent_revision_id) REFERENCES community_revision(id),
  ADD FOREIGN KEY (base_revision_id) REFERENCES community_revision(id);
ALTER TABLE community_contribution_context
  ADD FOREIGN KEY (base_revision_id) REFERENCES community_revision(id),
  ADD FOREIGN KEY (draft_branch_id) REFERENCES community_branch(id);
ALTER TABLE community_review_binding
  ADD FOREIGN KEY (base_revision_id) REFERENCES community_revision(id),
  ADD FOREIGN KEY (draft_branch_id) REFERENCES community_branch(id),
  ADD FOREIGN KEY (result_revision_id) REFERENCES community_revision(id);

ALTER TABLE community_comment ADD COLUMN contribution_id BIGINT UNSIGNED NULL,
  ADD KEY ix_proposal_discussion (contribution_id,created_at,id),
  ADD FOREIGN KEY (contribution_id) REFERENCES community_contribution(id);

ALTER TABLE community_review_notice DROP CHECK community_review_notice_chk_1,
  ADD CHECK (kind IN ('CANDIDATE','PUBLISHED','BASE_CHANGED','SETTLED'));

INSERT INTO community_branch(topic_id,name,reason,status,created_by,created_at)
SELECT topic_id,'主分支','初始案例确认','DRAFT',author_id,admitted_at FROM community_case;

-- Keep the original ballots and connect published snapshots to the main branch.
INSERT INTO community_review_binding(review_id,action,branch_id,base_text,application_status)
SELECT r.id,'INITIAL',b.id,cc.redacted_text,
       CASE r.status WHEN 'OPEN' THEN 'WAITING' WHEN 'PASSED' THEN 'APPLIED' ELSE 'NOT_APPLICABLE' END
FROM community_case cc JOIN community_branch b ON b.topic_id=cc.topic_id
JOIN review_item r ON r.case_version_id=cc.source_version_id
JOIN material_proposal p ON p.id=r.proposal_id AND p.source_contribution_id IS NULL
WHERE r.kind='FACT' AND r.direction_key='fact' AND r.revision=1;

INSERT INTO community_revision(branch_id,review_id,text,summary,modes_json,created_at)
SELECT w.branch_id,w.review_id,w.base_text,'初始案例确认',JSON_ARRAY(),r.closed_at
FROM community_review_binding w JOIN review_item r ON r.id=w.review_id
WHERE r.status='PASSED';
UPDATE community_review_binding w JOIN community_revision r ON r.review_id=w.review_id
SET w.result_revision_id=r.id;
UPDATE community_branch b JOIN community_revision r ON r.branch_id=b.id SET b.head_revision_id=r.id,b.status='ACTIVE';

INSERT INTO community_revision(branch_id,review_id,text,summary,modes_json,created_at)
SELECT b.id,c.review_id,c.candidate_text,'迁移前已采纳的社区版本',JSON_ARRAY(),d.decided_at
FROM community_review_context c JOIN review_item r ON r.id=c.review_id
JOIN review_decision d ON d.review_id=r.id AND d.decision='PASS'
JOIN community_case cc ON cc.source_version_id=r.case_version_id
JOIN community_branch b ON b.topic_id=cc.topic_id
WHERE c.publication_status='PUBLISHED' AND r.kind='FACT'
ORDER BY d.decided_at,r.id;
UPDATE community_revision r JOIN community_review_context c ON c.review_id=r.review_id
JOIN community_branch b ON b.id=r.branch_id
LEFT JOIN community_revision base ON base.review_id=c.base_review_id AND base.branch_id=r.branch_id
SET r.parent_revision_id=COALESCE(base.id,b.head_revision_id),
    r.base_revision_id=COALESCE(base.id,b.head_revision_id);
INSERT INTO community_review_binding(review_id,action,branch_id,base_revision_id,base_text,application_status,result_revision_id)
SELECT r.review_id,'AMEND',r.branch_id,r.base_revision_id,COALESCE(base.text,cc.redacted_text),'APPLIED',r.id
FROM community_revision r JOIN community_review_context c ON c.review_id=r.review_id
JOIN community_branch b ON b.id=r.branch_id JOIN community_case cc ON cc.topic_id=b.topic_id
LEFT JOIN community_revision base ON base.id=r.base_revision_id;
UPDATE community_branch b JOIN community_case cc ON cc.topic_id=b.topic_id
JOIN community_case_publication p ON p.case_version_id=cc.source_version_id
JOIN community_revision r ON r.review_id=p.review_id AND r.branch_id=b.id
SET b.head_revision_id=r.id,b.status='ACTIVE';

INSERT INTO proposal_contribution(proposal_id,contribution_id)
SELECT id,source_contribution_id FROM material_proposal WHERE source_contribution_id IS NOT NULL;

-- V68: moderation state for community comments. Only VISIBLE comments render and count toward the ranking;
-- PENDING comments could not be proven safe and are displayed through a placeholder; HIDDEN comments are excluded.
-- Forward-only additive migration.

ALTER TABLE community_comment
  ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'VISIBLE' AFTER body,
  ADD KEY ix_community_comment_status (topic_id, status, created_at, id),
  ADD CONSTRAINT ck_community_comment_status CHECK (status IN ('VISIBLE', 'PENDING', 'HIDDEN'));

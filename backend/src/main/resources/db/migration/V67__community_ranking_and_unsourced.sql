-- V67: unsourced admission marker, adaptation applicable modes, weighted ranking support.
-- Forward-only additive migration.

ALTER TABLE community_case
  ADD COLUMN unsourced TINYINT(1) NOT NULL DEFAULT 0 AFTER stars;

ALTER TABLE material_proposal
  ADD COLUMN applicable_modes_json JSON NULL AFTER evidence_json;

ALTER TABLE review_item
  ADD COLUMN applicable_modes_json JSON NULL AFTER evidence_json,
  ADD COLUMN unsourced TINYINT(1) NOT NULL DEFAULT 0 AFTER applicable_modes_json;

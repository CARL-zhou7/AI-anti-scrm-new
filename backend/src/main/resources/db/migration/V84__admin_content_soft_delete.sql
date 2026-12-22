ALTER TABLE fraud_scenario
  ADD COLUMN deleted_at DATETIME(3) NULL,
  ADD COLUMN watch_enabled TINYINT(1) NOT NULL DEFAULT 1,
  ADD COLUMN reverse_enabled TINYINT(1) NOT NULL DEFAULT 1;
ALTER TABLE scammer_profile ADD COLUMN deleted_at DATETIME(3) NULL;
ALTER TABLE victim_profile ADD COLUMN deleted_at DATETIME(3) NULL;

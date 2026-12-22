ALTER TABLE community_comment
  ADD COLUMN voice_duration_ms INT UNSIGNED NULL,
  ADD COLUMN voice_wav MEDIUMBLOB NULL;

ALTER TABLE voice_transcript
  DROP CHECK voice_transcript_chk_1,
  ADD CONSTRAINT ck_voice_transcript_purpose CHECK (purpose IN ('SUBMISSION', 'REVERSE', 'DISCUSSION'));

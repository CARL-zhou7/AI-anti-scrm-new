ALTER TABLE voice_transcript
  DROP CHECK ck_voice_transcript_purpose,
  ADD CONSTRAINT ck_voice_transcript_purpose CHECK (purpose IN ('SUBMISSION', 'REVERSE', 'DISCUSSION', 'CHAT'));

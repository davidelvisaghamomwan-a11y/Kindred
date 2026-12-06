-- Per-participant private R2 references for archived video-call audio chunks.
-- Each participant receives a separately owned private object key so existing
-- owner-scoped signing remains safe without making call audio public.
CREATE TABLE IF NOT EXISTS call_audio_chunks (
  call_id TEXT NOT NULL REFERENCES calls(id) ON DELETE CASCADE,
  match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
  sender_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  participant_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  seq INTEGER NOT NULL,
  sample_rate_hz INTEGER,
  object_key TEXT NOT NULL UNIQUE,
  byte_size INTEGER NOT NULL,
  sha256 TEXT NOT NULL,
  created_at TEXT,
  PRIMARY KEY (call_id, sender_uid, participant_uid, seq)
);
CREATE INDEX IF NOT EXISTS idx_call_audio_chunks_call_seq
  ON call_audio_chunks(call_id, sender_uid, seq);

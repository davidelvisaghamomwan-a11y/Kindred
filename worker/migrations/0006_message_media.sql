-- Participant-scoped private R2 references for legacy message media.
CREATE TABLE IF NOT EXISTS message_media (
  message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
  match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
  sender_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  participant_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  object_key TEXT NOT NULL UNIQUE,
  content_type TEXT NOT NULL,
  byte_size INTEGER NOT NULL,
  sha256 TEXT NOT NULL,
  created_at TEXT,
  PRIMARY KEY (message_id, participant_uid)
);
CREATE INDEX IF NOT EXISTS idx_message_media_match
  ON message_media(match_id, message_id);

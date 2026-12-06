-- Kindred — Story canvas metadata
-- Stores draggable text/emoji/sticker coordinates and styles separately from the
-- baked media so a story can be re-rendered or edited later. Existing rows keep
-- an empty array and the API falls back to stickers_json for compatibility.

ALTER TABLE stories ADD COLUMN overlays_json TEXT NOT NULL DEFAULT '[]';

CREATE INDEX IF NOT EXISTS idx_stories_archive
  ON stories(user_id, expires_at_ms DESC);

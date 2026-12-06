-- Preserve operational/test-community records that were archived from Firestore.
-- These tables are intentionally separate from user-facing activity and social tables.
CREATE TABLE IF NOT EXISTS dismissed_activity (
  user_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  activity_id TEXT NOT NULL,
  dismissed_at TEXT NOT NULL,
  payload TEXT NOT NULL DEFAULT '{}',
  PRIMARY KEY (user_uid, activity_id)
);

CREATE TABLE IF NOT EXISTS test_activity_logs (
  id TEXT PRIMARY KEY,
  community_id TEXT,
  actor_uid TEXT,
  target_uid TEXT,
  action_type TEXT,
  status TEXT,
  run_id TEXT,
  created_at_ms INTEGER,
  summary TEXT,
  actor_name TEXT,
  error_message TEXT,
  payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_test_activity_logs_community_created
  ON test_activity_logs(community_id, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS test_deletion_jobs (
  id TEXT PRIMARY KEY,
  community_id TEXT,
  status TEXT,
  scope TEXT,
  started_at_ms INTEGER,
  updated_at_ms INTEGER,
  total_targets INTEGER,
  deleted_docs_count INTEGER,
  deleted_media_count INTEGER,
  deleted_auth_count INTEGER,
  payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_test_deletion_jobs_community_updated
  ON test_deletion_jobs(community_id, updated_at_ms DESC);

CREATE TABLE IF NOT EXISTS test_media_assets (
  id TEXT PRIMARY KEY,
  owner_uid TEXT,
  object_key TEXT,
  media_url TEXT,
  cloudinary_public_id TEXT,
  resource_type TEXT,
  category TEXT,
  test_community_id TEXT,
  created_at_ms INTEGER,
  payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_test_media_assets_community
  ON test_media_assets(test_community_id, created_at_ms DESC);

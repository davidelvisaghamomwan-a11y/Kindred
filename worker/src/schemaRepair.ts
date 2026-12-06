import type { D1DatabaseLike } from "./types.ts";

/**
 * Repairs the engagement tables that older Kindred D1 databases may not have.
 *
 * Migration 0001 contains these tables, but some early deployments were
 * bootstrapped before the full schema was applied. The feed reads
 * content_likes/content_saves, so a missing table made the whole Home feed
 * fail with "D1_ERROR: no such table: content_likes".
 *
 * This is idempotent and runs at most once per Worker isolate. The canonical
 * fix remains the D1 migration; this keeps existing databases serving while
 * an operator applies it.
 */
const ENGAGEMENT_SCHEMA_SQL = `
CREATE TABLE IF NOT EXISTS content_likes (
  id TEXT PRIMARY KEY,
  target_type TEXT NOT NULL,
  target_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(target_type, target_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_content_likes_target ON content_likes(target_type, target_id);
CREATE INDEX IF NOT EXISTS idx_content_likes_user ON content_likes(user_id, target_type);

CREATE TABLE IF NOT EXISTS content_saves (
  id TEXT PRIMARY KEY,
  target_type TEXT NOT NULL,
  target_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(target_type, target_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_content_saves_target ON content_saves(target_type, target_id);
CREATE INDEX IF NOT EXISTS idx_content_saves_user ON content_saves(user_id, target_type, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS comments (
  id TEXT PRIMARY KEY,
  target_type TEXT NOT NULL,
  target_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  author_name TEXT NOT NULL DEFAULT '',
  author_username TEXT NOT NULL DEFAULT '',
  author_photo_url TEXT NOT NULL DEFAULT '',
  author_verified INTEGER NOT NULL DEFAULT 0,
  text TEXT NOT NULL DEFAULT '',
  reply_to_comment_id TEXT NOT NULL DEFAULT '',
  reply_to_author_name TEXT NOT NULL DEFAULT '',
  like_count INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_comments_target ON comments(target_type, target_id, created_at_ms ASC);
CREATE INDEX IF NOT EXISTS idx_comments_user ON comments(user_id);

CREATE TABLE IF NOT EXISTS comment_likes (
  id TEXT PRIMARY KEY,
  comment_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(comment_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_comment_likes_comment ON comment_likes(comment_id);
`;

const repairedDatabases = new WeakSet<D1DatabaseLike>();

export async function ensureEngagementTables(db: D1DatabaseLike): Promise<void> {
  if (repairedDatabases.has(db)) return;
  try {
    await db.exec(ENGAGEMENT_SCHEMA_SQL);
    repairedDatabases.add(db);
  } catch {
    // If DDL is not permitted on this binding, let the actual read/write
    // surface the normal D1 error instead of replacing it with a DDL error.
  }
}

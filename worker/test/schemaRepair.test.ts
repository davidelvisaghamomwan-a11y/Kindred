import assert from "node:assert/strict";
import { test } from "node:test";
import { SqliteD1Database } from "./d1TestHarness.ts";
import { ensureEngagementTables } from "../src/schemaRepair.ts";

test("Repairs missing content_likes/content_saves tables for older D1 databases", async () => {
  const db = new SqliteD1Database();

  await db.exec(`
    DROP TABLE IF EXISTS content_likes;
    DROP TABLE IF EXISTS content_saves;
    DROP TABLE IF EXISTS comments;
    DROP TABLE IF EXISTS comment_likes;
  `);

  await ensureEngagementTables(db);

  const likes = await db.prepare(`SELECT COUNT(*) AS count FROM content_likes`).first<{ count: number }>();
  const saves = await db.prepare(`SELECT COUNT(*) AS count FROM content_saves`).first<{ count: number }>();
  const comments = await db.prepare(`SELECT COUNT(*) AS count FROM comments`).first<{ count: number }>();
  assert.equal(Number(likes?.count ?? -1), 0);
  assert.equal(Number(saves?.count ?? -1), 0);
  assert.equal(Number(comments?.count ?? -1), 0);

  // Running the repair again must be a no-op and preserve rows.
  await db.prepare(
    `INSERT INTO content_likes (id, target_type, target_id, user_id, created_at_ms) VALUES (?, 'POST', ?, ?, ?)`
  ).bind("like_1", "post_1", "alice", 1).run();
  await ensureEngagementTables(db);
  const persisted = await db.prepare(`SELECT COUNT(*) AS count FROM content_likes`).first<{ count: number }>();
  assert.equal(Number(persisted?.count ?? -1), 1);
});

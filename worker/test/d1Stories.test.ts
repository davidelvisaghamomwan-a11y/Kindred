import assert from "node:assert/strict";
import test from "node:test";
import { d1StoryIsActive, getD1HighlightedStoryMediaKeys, isD1StoryStorageKey, purgeExpiredD1Stories } from "../src/d1Stories.ts";
import type { Env } from "../src/types.ts";

test("D1 stories are active only before their server expiry timestamp", () => {
  assert.equal(d1StoryIsActive(2000, 1999), true);
  assert.equal(d1StoryIsActive(2000, 2000), false);
  assert.equal(d1StoryIsActive(1000, 2000), false);
  assert.equal(d1StoryIsActive("2000", 1999), false);
});

test("D1 story media keys must belong to the owner's stories folder", () => {
  assert.equal(isD1StoryStorageKey("u1", "users/u1/stories/story.jpg"), true);
  assert.equal(isD1StoryStorageKey("u1", "users/u1/stories/story_thumb.jpg"), true);
  assert.equal(isD1StoryStorageKey("u1", "users/u2/stories/story.jpg"), false);
  assert.equal(isD1StoryStorageKey("u1", "users/u1/feed_posts/post.jpg"), false);
  assert.equal(isD1StoryStorageKey("u1", "https://cdn.example.test/story.jpg"), false);
  assert.equal(isD1StoryStorageKey("u1", "data:image/jpeg;base64,AAAA"), false);
  assert.equal(isD1StoryStorageKey("u1", "users/u1/stories/../secret.jpg"), false);
  assert.equal(isD1StoryStorageKey("u1", "users/u1/stories//secret.jpg"), false);
});

test("scheduled story cleanup deletes only owner-scoped R2 keys and expired D1 rows", async () => {
  const deletedKeys: string[] = [];
  const deletedRows: string[] = [];
  const db = {
    prepare(sql: string) {
      return {
        bind(...values: unknown[]) {
          return {
            all: async () => ({
              results: sql.includes("story_highlights")
                ? [{
                    payload: JSON.stringify({
                      storyItems: [{ mediaStoragePath: "users/u1/stories/story.jpg" }],
                    }),
                  }]
                : [{
                    id: "story-1",
                    author_uid: "u1",
                    payload: JSON.stringify({
                      mediaStoragePath: "users/u1/stories/story.jpg",
                      thumbnailStoragePath: "users/u1/stories/thumb.jpg",
                    }),
                  }],
            }),
            run: async () => {
              if (sql.startsWith("DELETE FROM stories")) deletedRows.push(String(values[0]));
              return { success: true };
            },
          };
        },
      };
    },
  };
  const env = {
    DB: db,
    KINDRED_PUBLIC: { delete: async (keys: string[]) => { deletedKeys.push(...keys); } },
  } as unknown as Env;
  const count = await purgeExpiredD1Stories(env, 10_000);
  assert.equal(count, 1);
  assert.deepEqual(deletedKeys, ["users/u1/stories/thumb.jpg"]);
  assert.deepEqual(deletedRows, ["story-1"]);
});

test("highlight media references protect story R2 objects from expiry cleanup", async () => {
  const db = {
    prepare() {
      return {
        bind() {
          return {
            all: async () => ({
              results: [{
                payload: JSON.stringify({
                  coverStoragePath: "users/u1/stories/highlight_cover.jpg",
                  storyItems: [
                    { mediaStoragePath: "users/u1/stories/saved.jpg", thumbnailStoragePath: "users/u1/stories/saved_thumb.jpg" },
                  ],
                }),
              }],
            }),
          };
        },
      };
    },
  } as unknown as D1Database;
  const keys = await getD1HighlightedStoryMediaKeys(db, "u1");
  assert.equal(keys.has("users/u1/stories/saved.jpg"), true);
  assert.equal(keys.has("users/u1/stories/saved_thumb.jpg"), true);
  assert.equal(keys.has("users/u1/stories/highlight_cover.jpg"), true);
});

import assert from "node:assert/strict";
import test from "node:test";
import { d1StoryIsActive, isD1StoryStorageKey } from "../src/d1Stories.ts";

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

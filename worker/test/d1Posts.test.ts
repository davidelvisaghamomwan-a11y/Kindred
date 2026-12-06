import assert from "node:assert/strict";
import test from "node:test";
import { d1PostVisibilityAllowed, isD1PostMediaOwnedBy, isValidD1PostStorageKey, parseD1PostCursor, sanitizeD1AuthorFields } from "../src/d1Posts.ts";
import type { D1Database } from "@cloudflare/workers-types";

test("public post visibility permits signed-in viewers", () => {
  assert.equal(d1PostVisibilityAllowed("EVERYONE", false), true);
});

test("private post visibility requires an approved follower", () => {
  assert.equal(d1PostVisibilityAllowed("FOLLOWERS_ONLY", false), false);
  assert.equal(d1PostVisibilityAllowed("FOLLOWERS_ONLY", true), true);
  assert.equal(d1PostVisibilityAllowed("FRIENDS_ONLY", false), false);
  assert.equal(d1PostVisibilityAllowed("MATCHES_AND_FRIENDS", false), false);
});

test("moderators and administrators retain moderation visibility", () => {
  assert.equal(d1PostVisibilityAllowed("FOLLOWERS_ONLY", false, true), true);
});

test("unknown post visibility fails closed", () => {
  assert.equal(d1PostVisibilityAllowed("UNKNOWN", true), false);
});

test("post media references accept R2 object keys only", () => {
  assert.equal(isValidD1PostStorageKey("users/u1/feed_posts/p1.jpg"), true);
  assert.equal(isValidD1PostStorageKey("users/u1/reels/r1.mp4"), true);
  assert.equal(isValidD1PostStorageKey("https://cdn.example.test/p1.jpg"), false);
  assert.equal(isValidD1PostStorageKey("data:image/jpeg;base64,AAAA"), false);
  assert.equal(isValidD1PostStorageKey("../private/p1.jpg"), false);
  assert.equal(isValidD1PostStorageKey("/users/u1/feed_posts/p1.jpg"), false);
  assert.equal(isValidD1PostStorageKey("users\\u1\\feed_posts\\p1.jpg"), false);
});

test("post media references must belong to the authenticated owner's feed or reels folder", () => {
  assert.equal(isD1PostMediaOwnedBy("u1", "users/u1/feed_posts/p1.jpg"), true);
  assert.equal(isD1PostMediaOwnedBy("u1", "users/u1/reels/r1.mp4"), true);
  assert.equal(isD1PostMediaOwnedBy("u1", "users/u2/feed_posts/p1.jpg"), false);
  assert.equal(isD1PostMediaOwnedBy("u1", "users/u1/verification/selfie.jpg"), false);
});

test("D1 feed cursors preserve timestamp and ID for stable pagination", () => {
  assert.deepEqual(parseD1PostCursor("2026-12-06T00:00:00.000Z|post-9"), {
    createdAt: "2026-12-06T00:00:00.000Z",
    id: "post-9",
  });
  assert.deepEqual(parseD1PostCursor(null), { createdAt: null, id: null });
});

test("D1 feed cursors reject malformed or oversized values", () => {
  assert.throws(() => parseD1PostCursor("missing-id"));
  assert.throws(() => parseD1PostCursor("x".repeat(257)));
});

test("D1 post author photos and info respect their independent profile visibility settings", async () => {
  const db = {
    prepare(sql: string) {
      return {
        bind() {
          return {
            first: async () => sql.includes("photos_visibility")
              ? { photos_visibility: "FOLLOWERS_ONLY", info_visibility: "FRIENDS_ONLY" }
              : null,
          };
        },
      };
    },
  } as unknown as D1Database;
  const result = await sanitizeD1AuthorFields(
    db,
    "viewer",
    "author",
    { authorPhoto: "users/author/profile_pictures/avatar.jpg", authorCountry: "Italy", authorCity: "Rome" },
    false
  );
  assert.equal(result.authorPhoto, null);
  assert.equal(result.authorCountry, null);
  assert.equal(result.authorCity, null);
});

test("D1 moderator/admin profile reads retain all author fields", async () => {
  const db = {} as D1Database;
  const original = { authorPhoto: "users/author/profile_pictures/avatar.jpg", authorCountry: "Italy" };
  const result = await sanitizeD1AuthorFields(db, "moderator", "author", original, true);
  assert.deepEqual(result, original);
});

import assert from "node:assert/strict";
import test from "node:test";
import { profileVisibilityAllowed, serializeD1Profile } from "../src/d1Social.ts";
import { HttpError } from "../src/types.ts";

function expectHttpError(fn: () => unknown, status: number, code: string): void {
  assert.throws(fn, (error: unknown) =>
    error instanceof HttpError && error.status === status && error.code === code
  );
}

test("D1 profile serializer accepts compact metadata and R2 references", () => {
  const profile = {
    displayName: "Kindred Member",
    photoDataUrl: "https://cdn.example.test/profile/avatar.jpg",
    photoStoragePath: "profiles/user-1/avatar.jpg",
    profilePhotos: ["https://cdn.example.test/profile/one.jpg"],
  };
  assert.deepEqual(JSON.parse(serializeD1Profile(profile)), profile);
});

test("D1 profile serializer rejects inline base64 photo data", () => {
  expectHttpError(
    () => serializeD1Profile({ photoDataUrl: "data:image/jpeg;base64,AAAA" }),
    413,
    "INLINE_MEDIA_NOT_ALLOWED",
  );
});

test("D1 profile serializer rejects inline media inside photo arrays", () => {
  expectHttpError(
    () => serializeD1Profile({ profilePhotos: ["data:image/png;base64,AAAA"] }),
    413,
    "INLINE_MEDIA_NOT_ALLOWED",
  );
});

test("D1 profile serializer rejects more than twelve profile photo references", () => {
  expectHttpError(
    () => serializeD1Profile({ profilePhotos: Array.from({ length: 13 }, (_, i) => `profiles/u/${i}.jpg`) }),
    400,
    "TOO_MANY_PROFILE_PHOTOS",
  );
});

test("D1 profile serializer rejects oversized metadata", () => {
  expectHttpError(
    () => serializeD1Profile({ bio: "x".repeat(33_000) }),
    413,
    "PROFILE_TOO_LARGE",
  );
});

test("D1 profile serializer rejects malformed photo references", () => {
  expectHttpError(
    () => serializeD1Profile({ photoDataUrl: { url: "https://example.test/a.jpg" } }),
    400,
    "INVALID_PROFILE_MEDIA",
  );
});

test("FOLLOWERS_ONLY visibility does not grant access to friends or direct matches", () => {
  assert.equal(profileVisibilityAllowed("FOLLOWERS_ONLY", true, false, false), true);
  assert.equal(profileVisibilityAllowed("FOLLOWERS_ONLY", false, true, false), false);
  assert.equal(profileVisibilityAllowed("FOLLOWERS_ONLY", false, false, true), false);
});

test("FRIENDS_ONLY visibility preserves follower and friendship access", () => {
  assert.equal(profileVisibilityAllowed("FRIENDS_ONLY", true, false, false), true);
  assert.equal(profileVisibilityAllowed("FRIENDS_ONLY", false, true, false), true);
  assert.equal(profileVisibilityAllowed("FRIENDS_ONLY", false, false, true), false);
});

test("MATCHES_AND_FRIENDS visibility allows followers, friends and matches", () => {
  assert.equal(profileVisibilityAllowed("MATCHES_AND_FRIENDS", true, false, false), true);
  assert.equal(profileVisibilityAllowed("MATCHES_AND_FRIENDS", false, true, false), true);
  assert.equal(profileVisibilityAllowed("MATCHES_AND_FRIENDS", false, false, true), true);
});

test("Unknown profile visibility values fail closed", () => {
  assert.equal(profileVisibilityAllowed("UNKNOWN", true, true, true), false);
});

test("moderators and administrators retain visibility to restricted profile sections", () => {
  assert.equal(profileVisibilityAllowed("FOLLOWERS_ONLY", false, false, false, true), true);
  assert.equal(profileVisibilityAllowed("FRIENDS_ONLY", false, false, false, true), true);
  assert.equal(profileVisibilityAllowed("MATCHES_AND_FRIENDS", false, false, false, true), true);
});

test("ordinary users do not receive staff visibility bypass", () => {
  assert.equal(profileVisibilityAllowed("FOLLOWERS_ONLY", false, false, false, false), false);
  assert.equal(profileVisibilityAllowed("FRIENDS_ONLY", false, false, false, false), false);
  assert.equal(profileVisibilityAllowed("MATCHES_AND_FRIENDS", false, false, false, false), false);
});

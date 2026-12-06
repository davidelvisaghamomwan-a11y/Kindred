import assert from "node:assert/strict";
import { test } from "node:test";
import { createPresignedPut, presignConfigured } from "../src/r2Presign.ts";
import type { Env } from "../src/types.ts";

function envWithPresign(): Env {
  return {
    FIREBASE_PROJECT_ID: "test-project",
    KINDRED_PUBLIC: {
      put: async () => undefined,
      get: async () => null,
      head: async () => null,
      delete: async () => undefined,
    },
    R2_ACCOUNT_ID: "test-account",
    R2_ACCESS_KEY_ID: "test-access-key",
    R2_SECRET_ACCESS_KEY: "test-secret-key",
    R2_PUBLIC_BUCKET_NAME: "kindred-media",
  };
}

test("Signs a short-lived direct R2 PUT URL with scoped object path", async () => {
  const env = envWithPresign();
  assert.equal(presignConfigured(env), true);

  const signed = await createPresignedPut(env, "users/alice/stories/story_1.webp", "image/webp");

  assert.equal(signed.objectKey, "users/alice/stories/story_1.webp");
  assert.equal(signed.contentType, "image/webp");
  assert.equal(signed.expiresIn, 900);
  const url = new URL(signed.uploadUrl);
  assert.equal(url.protocol, "https:");
  assert.match(url.host, /^test-account\.r2\.cloudflarestorage\.com$/);
  assert.match(url.pathname, /^\/kindred-media\/users\/alice\/stories\/story_1\.webp$/);
  assert.equal(url.searchParams.get("X-Amz-Algorithm"), "AWS4-HMAC-SHA256");
  assert.equal(url.searchParams.get("X-Amz-Expires"), "900");
  assert.ok(url.searchParams.get("X-Amz-Signature"));
});

test("Refuses to invent credentials when R2 S3 signing is not configured", async () => {
  const env = envWithPresign();
  delete env.R2_ACCESS_KEY_ID;
  assert.equal(presignConfigured(env), false);

  await assert.rejects(
    () => createPresignedPut(env, "users/alice/stories/story_1.jpg", "image/jpeg"),
    (error: unknown) =>
      error instanceof Error &&
      "code" in error &&
      (error as { code?: string }).code === "PRESIGN_UNAVAILABLE"
  );
});

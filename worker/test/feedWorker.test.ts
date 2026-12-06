import assert from "node:assert/strict";
import test from "node:test";
import { handleFeedRequest, refreshFeedSnapshots } from "../src/feedWorker.ts";
import type { Env, KVNamespaceLike } from "../src/types.ts";
import type { FirebaseAdminBackend } from "../src/firebaseAdmin.ts";

test("feed offload refuses public access until per-viewer privacy filtering is implemented", async () => {
  const response = await handleFeedRequest(
    new Request("https://kindred.example.workers.dev/feed", { method: "GET" }),
    {} as Env,
  );
  assert.equal(response.status, 503);
  assert.equal(response.headers.get("Cache-Control"), "no-store");
  const body = await response.json() as { error?: string };
  assert.equal(body.error, "FEED_OFFLOAD_NOT_READY");
});

test("feed offload keeps preflight support without exposing cached data", async () => {
  const response = await handleFeedRequest(
    new Request("https://kindred.example.workers.dev/feed", { method: "OPTIONS" }),
    {} as Env,
  );
  assert.equal(response.status, 204);
});

test("feed snapshot refresh removes all legacy unfiltered KV snapshots", async () => {
  const deleted: string[] = [];
  const kv: KVNamespaceLike = {
    get: async () => null,
    put: async () => undefined,
    delete: async (key) => { deleted.push(key); },
  };
  const env = { FEED_KV: kv } as unknown as Env;
  await refreshFeedSnapshots(env, {} as FirebaseAdminBackend);
  assert.deepEqual(deleted.sort(), ["discovery_profiles", "feed_posts", "video_reels"]);
});

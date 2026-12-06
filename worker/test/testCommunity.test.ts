import assert from "node:assert/strict";
import test from "node:test";
import { clearJwksCacheForTests } from "../src/firebaseAuth.ts";
import { clearGoogleAuthCacheForTests } from "../src/googleAuth.ts";
import { handleRequest, handleScheduled } from "../src/index.ts";
import { DEFAULT_TEST_COMMUNITY_ID, FICTIONAL_TEST_PROFILES } from "../src/testCommunityData.ts";
import { runScheduledActivityTick } from "../src/testCommunityService.ts";
import {
  DELETE_COMMUNITY_CONFIRMATION,
  deleteSelectedTestAccounts,
  deleteTestCommunity,
} from "../src/testCommunityDeletion.ts";
import type {
  AuthUserRecord,
  CreateAuthUserInput,
  FirebaseAuthAdminBackend,
} from "../src/firebaseAdmin.ts";
import { D1TestCommunityStore } from "../src/testCommunityStore.ts";
import type { TestCommunityStore } from "../src/testCommunityStore.ts";
import { SqliteD1Database } from "./d1TestHarness.ts";
import type {
  Env,
  R2BucketLike,
  R2HttpMetadataSpec,
  R2ObjectBodyLike,
  R2RangeSpec,
} from "../src/types.ts";

class MemoryR2Bucket implements R2BucketLike {
  readonly store = new Map<string, { bytes: Uint8Array; customMetadata?: Record<string, string> }>();

  async put(
    key: string,
    value: ArrayBuffer | Uint8Array | ReadableStream<Uint8Array> | string,
    options?: {
      httpMetadata?: R2HttpMetadataSpec;
      customMetadata?: Record<string, string>;
    }
  ): Promise<unknown> {
    let bytes: Uint8Array;
    if (value instanceof Uint8Array) {
      bytes = new Uint8Array(value);
    } else if (value instanceof ArrayBuffer) {
      bytes = new Uint8Array(value);
    } else if (typeof value === "string") {
      bytes = new TextEncoder().encode(value);
    } else {
      bytes = new Uint8Array();
    }
    this.store.set(key, { bytes, customMetadata: options?.customMetadata });
    return { key, size: bytes.byteLength };
  }

  async head(key: string): Promise<R2ObjectBodyLike | null> {
    const entry = this.store.get(key);
    if (!entry) return null;
    return {
      key,
      size: entry.bytes.byteLength,
      etag: `"etag-${key}"`,
      httpEtag: `"etag-${key}"`,
      customMetadata: entry.customMetadata,
      body: null,
      async arrayBuffer() {
        return entry.bytes.buffer.slice(0) as ArrayBuffer;
      },
    };
  }

  async get(key: string, _options?: { range?: R2RangeSpec }): Promise<R2ObjectBodyLike | null> {
    return this.head(key);
  }

  async delete(keys: string | string[]): Promise<void> {
    for (const k of Array.isArray(keys) ? keys : [keys]) {
      this.store.delete(k);
    }
  }
}

/**
 * Firebase Auth admin double. Firestore is intentionally absent: Test Community
 * data lives in Cloudflare D1 through D1TestCommunityStore.
 */
class MemoryAuthAdmin implements FirebaseAuthAdminBackend {
  readonly authUsers = new Map<string, AuthUserRecord & { password?: string }>();
  failDeleteUids = new Set<string>();

  async createAuthUser(input: CreateAuthUserInput): Promise<AuthUserRecord> {
    const uid = input.uid ?? `auth_${this.authUsers.size + 1}`;
    const rec: AuthUserRecord & { password?: string } = {
      uid,
      email: input.email,
      displayName: input.displayName,
      photoUrl: input.photoUrl,
      password: input.password,
    };
    this.authUsers.set(uid, rec);
    return { uid, email: rec.email, displayName: rec.displayName, photoUrl: rec.photoUrl };
  }

  async lookupAuthUserByEmail(email: string): Promise<AuthUserRecord | null> {
    const clean = email.trim().toLowerCase();
    for (const u of this.authUsers.values()) {
      if (u.email.toLowerCase() === clean) {
        return { uid: u.uid, email: u.email, displayName: u.displayName, photoUrl: u.photoUrl };
      }
    }
    return null;
  }

  async deleteAuthUser(uid: string): Promise<void> {
    if (this.failDeleteUids.has(uid)) {
      throw new Error(`Simulated auth deletion failure for ${uid}`);
    }
    this.authUsers.delete(uid);
  }
}

function uint8ToBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function uint8ToBase64(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

async function generateTestRsaKeys() {
  const keyPair = (await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  )) as CryptoKeyPair;
  const publicJwk = (await crypto.subtle.exportKey("jwk", keyPair.publicKey)) as JsonWebKey & {
    kid?: string;
    alg?: string;
    use?: string;
  };
  publicJwk.kid = "tc-kid-1";
  publicJwk.alg = "RS256";
  publicJwk.use = "sig";
  const exportedPrivateKey = await crypto.subtle.exportKey("pkcs8", keyPair.privateKey);
  if (!(exportedPrivateKey instanceof ArrayBuffer)) {
    throw new Error("Expected ArrayBuffer from pkcs8 exportKey");
  }
  const pkcs8Base64 = uint8ToBase64(new Uint8Array(exportedPrivateKey));
  const privateKeyPem = `-----BEGIN PRIVATE KEY-----\n${pkcs8Base64}\n-----END PRIVATE KEY-----`;
  return { ...keyPair, publicJwk, privateKeyPem };
}

async function signJwt(
  privateKey: CryptoKey,
  uid: string,
  email: string,
  nowSec = 1_760_000_000,
  emailVerified = true
): Promise<string> {
  const projectId = "gen-lang-client-0075373033";
  const header = uint8ToBase64Url(
    new TextEncoder().encode(JSON.stringify({ alg: "RS256", kid: "tc-kid-1", typ: "JWT" }))
  );
  const payload = uint8ToBase64Url(
    new TextEncoder().encode(
      JSON.stringify({
        iss: `https://securetoken.google.com/${projectId}`,
        aud: projectId,
        sub: uid,
        user_id: uid,
        email,
        email_verified: emailVerified,
        iat: nowSec - 60,
        auth_time: nowSec - 60,
        exp: nowSec + 3600,
      })
    )
  );
  const sig = await crypto.subtle.sign(
    { name: "RSASSA-PKCS1-v1_5" },
    privateKey,
    new TextEncoder().encode(`${header}.${payload}`)
  );
  return `${header}.${payload}.${uint8ToBase64Url(new Uint8Array(sig))}`;
}

function createEnvAndFetcher(publicJwk: JsonWebKey, failCloudinaryUpload = false) {
  const publicBucket = new MemoryR2Bucket();
  const privateBucket = new MemoryR2Bucket();
  const deletedCloudinaryKeys: string[] = [];
  const requestedUrls: string[] = [];
  const db = new SqliteD1Database();
  const store = new D1TestCommunityStore(db);
  const authAdmin = new MemoryAuthAdmin();

  const env: Env = {
    DB: db,
    KINDRED_PUBLIC: publicBucket,
    KINDRED_PRIVATE: privateBucket,
    FIREBASE_PROJECT_ID: "gen-lang-client-0075373033",
    ADMIN_EMAILS: "davidelvisaghamomwan@gmail.com",
    CLOUDINARY_CLOUD_NAME: "kindred-demo",
    CLOUDINARY_API_KEY: "1234567890",
    CLOUDINARY_API_SECRET: "super-secret-cloudinary-key",
    MEDIA_SIGNING_SECRET: "test-hmac-signing-secret-at-least-32-chars",
    PUBLIC_WORKER_URL: "https://kindred-media-api.davidelvisaghamomwan.workers.dev",
  };

  const fetcher: typeof fetch = async (input, _init) => {
    const url =
      typeof input === "string"
        ? input
        : input instanceof URL
          ? input.toString()
          : input.url;
    requestedUrls.push(url);
    if (url.includes("firestore.googleapis.com")) {
      throw new Error(`Firestore request is forbidden: ${url}`);
    }
    if (url.includes("jwk")) {
      return new Response(JSON.stringify({ keys: [publicJwk] }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    }
    if (url.includes("/image/destroy") || url.includes("/video/destroy")) {
      deletedCloudinaryKeys.push(url);
      return new Response(JSON.stringify({ result: "ok" }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    }
    if (url.includes("api.cloudinary.com")) {
      if (failCloudinaryUpload) {
        return new Response("Simulated Cloudinary outage", { status: 503 });
      }
      return new Response(
        JSON.stringify({
          public_id: "mock-cloudinary-id",
          secure_url: "https://res.cloudinary.com/kindred-demo/image/upload/mock.png",
        }),
        { status: 200, headers: { "content-type": "application/json" } }
      );
    }
    return new Response("Not found", { status: 404 });
  };

  return { env, db, store, authAdmin, publicBucket, fetcher, deletedCloudinaryKeys, requestedUrls };
}

async function countStoredDocs(store: TestCommunityStore, collection: string): Promise<number> {
  const docs = await store.listCollection(collection, 500);
  return docs.length;
}

test("FICTIONAL_TEST_PROFILES contains 50 adult unique global accounts without location tags", () => {
  assert.equal(FICTIONAL_TEST_PROFILES.length, 50);
  const coordClusters = new Set(
    FICTIONAL_TEST_PROFILES.map((p) => `${p.coarseLatitude.toFixed(1)},${p.coarseLongitude.toFixed(1)}`)
  );
  const usernames = new Set(FICTIONAL_TEST_PROFILES.map((p) => p.username));
  const uids = new Set(FICTIONAL_TEST_PROFILES.map((p) => p.uid));
  const emails = new Set(FICTIONAL_TEST_PROFILES.map((p) => p.email));

  assert.ok(coordClusters.size >= 25, `Expected at least 25 geographic clusters, got ${coordClusters.size}`);
  assert.equal(usernames.size, 50);
  assert.equal(uids.size, 50);
  assert.equal(emails.size, 50);
  for (const profile of FICTIONAL_TEST_PROFILES) {
    assert.ok(profile.age >= 18, `Account ${profile.uid} must be 18+`);
    assert.ok(profile.email.endsWith("@test-community.kindred.invalid"));
    assert.ok(profile.interests.length >= 2);
    assert.equal("cityLabel" in profile, false);
    assert.equal("country" in profile, false);
  }
});

test("Admin test-community endpoints reject unauthenticated, ordinary, and test accounts", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, store, authAdmin, fetcher } = createEnvAndFetcher(keys.publicJwk);

  const unauthRes = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview"),
    env,
    { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 }
  );
  assert.equal(unauthRes.status, 401);

  const regularJwt = await signJwt(keys.privateKey, "user_regular_1", "user@example.com");
  const regularRes = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview", {
      headers: { Authorization: `Bearer ${regularJwt}` },
    }),
    env,
    { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 }
  );
  assert.equal(regularRes.status, 403);

  const testJwt = await signJwt(keys.privateKey, "tc_global_01", "tc1@test-community.kindred.invalid");
  const testRes = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview", {
      headers: { Authorization: `Bearer ${testJwt}` },
    }),
    env,
    { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 }
  );
  assert.equal(testRes.status, 403);

  const adminJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");
  const adminRes = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview", {
      headers: { Authorization: `Bearer ${adminJwt}` },
    }),
    env,
    { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 }
  );
  assert.equal(adminRes.status, 200);
});

test("Generate creates 50 idempotent non-verified accounts with R2+Cloudinary avatars and no stored passwords in D1", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, store, authAdmin, publicBucket, fetcher, requestedUrls } = createEnvAndFetcher(keys.publicJwk);
  const adminJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");

  const genRes1 = await handleRequest(
    new Request("https://worker.test/admin/test-community/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminJwt}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ seedInitialActivity: true }),
    }),
    env,
    {
      adminBackend: authAdmin,
      testCommunityStore: store,
      fetcher,
      nowSec: () => 1_760_000_000,
      nowMs: () => 1_760_000_000_000,
    }
  );
  assert.equal(genRes1.status, 200);
  const genJson1 = (await genRes1.json()) as {
    createdCount: number;
    totalAccounts: number;
    seededActivity?: { actionsSucceeded: number };
  };
  assert.equal(genJson1.createdCount, 50);
  assert.equal(genJson1.totalAccounts, 50);
  assert.equal(authAdmin.authUsers.size, 50);
  assert.ok((genJson1.seededActivity?.actionsSucceeded ?? 0) > 0);
  assert.ok(publicBucket.store.size >= 50);
  assert.equal(await countStoredDocs(store, "publicProfiles"), 50);
  assert.equal(await countStoredDocs(store, "testCommunityAccounts"), 50);
  assert.equal(requestedUrls.filter((u) => u.includes("firestore.googleapis.com")).length, 0);

  // Every created profile has isTestAccount=true, isVerified=false, verifiedTier='', no password, no location tags.
  for (const profileSeed of FICTIONAL_TEST_PROFILES) {
    const pubDoc = await store.getDocument(`publicProfiles/${profileSeed.uid}`);
    const privDoc = await store.getDocument(`users/${profileSeed.uid}`);
    assert.ok(pubDoc);
    assert.ok(privDoc);
    assert.equal(pubDoc.data.isTestAccount, true);
    assert.equal(pubDoc.data.isVerified, false);
    assert.equal(pubDoc.data.verifiedTier, "");
    assert.equal(pubDoc.data.testCommunityId, DEFAULT_TEST_COMMUNITY_ID);
    assert.equal("password" in pubDoc.data, false);
    assert.equal("password" in privDoc.data, false);
    assert.equal("cityLabel" in pubDoc.data, false);
    assert.equal("country" in pubDoc.data, false);
    assert.equal(pubDoc.data.pageInfo, "");
  }

  // Stored rows really live in the D1 test-community table, not in a remote collection.
  const dbRow = await env.DB!.prepare(
    `SELECT COUNT(*) AS total FROM test_community_documents WHERE collection = 'publicProfiles'`
  ).first<{ total: number }>();
  assert.equal(Number(dbRow?.total ?? 0), 50);

  // Idempotent second run must create 0 duplicates
  const genRes2 = await handleRequest(
    new Request("https://worker.test/admin/test-community/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminJwt}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ seedInitialActivity: false }),
    }),
    env,
    {
      adminBackend: authAdmin,
      testCommunityStore: store,
      fetcher,
      nowSec: () => 1_760_000_000,
      nowMs: () => 1_760_000_060_000,
    }
  );
  const genJson2 = (await genRes2.json()) as { createdCount: number; existingCount: number; totalAccounts: number };
  assert.equal(genJson2.createdCount, 0);
  assert.equal(genJson2.existingCount, 50);
  assert.equal(genJson2.totalAccounts, 50);
});

test("Automation respects PAUSE/STOP/RESUME, prevents concurrent lock contention, and logs failed actions gracefully", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, store, authAdmin, fetcher } = createEnvAndFetcher(keys.publicJwk);
  const adminJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");

  await handleRequest(
    new Request("https://worker.test/admin/test-community/generate", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ seedInitialActivity: false }),
    }),
    env,
    {
      adminBackend: authAdmin,
      testCommunityStore: store,
      fetcher,
      nowSec: () => 1_760_000_000,
      nowMs: () => 1_760_000_000_000,
    }
  );

  // Pause automation and verify cron does not execute actions
  await handleRequest(
    new Request("https://worker.test/admin/test-community/control", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ action: "PAUSE" }),
    }),
    env,
    { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 }
  );

  const pausedTick = await runScheduledActivityTick({
    env,
    store,
    workerOrigin: "https://kindred-media-api.davidelvisaghamomwan.workers.dev",
    forceManual: false,
    fetcher,
    nowMs: 1_760_000_050_000,
  });
  assert.equal(pausedTick.executed, false);
  assert.equal(pausedTick.reason, "AUTOMATION_PAUSED");

  // Resume automation and run multiple scheduled cycles via handleScheduled
  await handleRequest(
    new Request("https://worker.test/admin/test-community/control", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ action: "RESUME" }),
    }),
    env,
    { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 }
  );

  await handleScheduled({ scheduledTime: 1_760_000_100_000 }, env, undefined, {
    adminBackend: authAdmin,
    testCommunityStore: store,
    fetcher,
    nowMs: () => 1_760_000_100_000,
  });
  await handleScheduled({ scheduledTime: 1_760_000_200_000 }, env, undefined, {
    adminBackend: authAdmin,
    testCommunityStore: store,
    fetcher,
    nowMs: () => 1_760_000_200_000,
  });

  // Confirm lock contention rejects overlapping run while lease is active
  await store.patchDocument(`testCommunities/${DEFAULT_TEST_COMMUNITY_ID}`, {
    lockOwnerId: "active_worker_1",
    lockExpiresAtMs: 1_760_000_500_000,
  });
  const lockedTick = await runScheduledActivityTick({
    env,
    store,
    workerOrigin: "https://kindred-media-api.davidelvisaghamomwan.workers.dev",
    forceManual: false,
    fetcher,
    nowMs: 1_760_000_300_000,
  });
  assert.equal(lockedTick.executed, false);
  assert.equal(lockedTick.reason, "LOCKED_BY_ACTIVE_RUN");

  // Confirm summary metrics increased across social activity types
  const summaryDoc = await store.getDocument(`testCommunities/${DEFAULT_TEST_COMMUNITY_ID}`);
  assert.ok(summaryDoc);
  assert.ok((summaryDoc.data.totalFollowsCount as number) >= 1);
  assert.ok((summaryDoc.data.totalPostsCount as number) >= 1);
});

test("Deletion requires exact confirmation, protects genuine users, removes R2/Cloudinary/D1/Auth, and supports resume", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, store, authAdmin, publicBucket, fetcher, deletedCloudinaryKeys, requestedUrls } =
    createEnvAndFetcher(keys.publicJwk);
  const adminJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");

  // Seed genuine user who must NEVER be deleted
  await store.setDocument("publicProfiles/genuine_user_1", {
    userId: "genuine_user_1",
    displayName: "Genuine User",
    isTestAccount: false,
    isVerified: true,
    verifiedTier: "BLUE_MONTHLY",
  });
  await store.setDocument("users/genuine_user_1", { userId: "genuine_user_1", isTestAccount: false });
  await authAdmin.createAuthUser({
    uid: "genuine_user_1",
    email: "genuine@example.com",
    password: "pw",
    displayName: "Genuine User",
  });

  // Generate 50 test accounts + run 2 activity ticks
  await handleRequest(
    new Request("https://worker.test/admin/test-community/generate", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ seedInitialActivity: true }),
    }),
    env,
    {
      adminBackend: authAdmin,
      testCommunityStore: store,
      fetcher,
      nowSec: () => 1_760_000_000,
      nowMs: () => 1_760_000_000_000,
    }
  );

  // Refuses genuine user inside selected deletion
  const genuineReport = await deleteSelectedTestAccounts({
    env,
    store,
    authAdmin,
    targetUids: ["genuine_user_1"],
    fetcher,
  });
  assert.equal(genuineReport.status, "PARTIAL_FAILURE");
  assert.equal(genuineReport.failedUids.length, 1);
  assert.ok(await store.getDocument("publicProfiles/genuine_user_1"));
  assert.ok(authAdmin.authUsers.has("genuine_user_1"));

  // Wrong confirmation rejected
  await assert.rejects(() =>
    deleteTestCommunity({
      env,
      store,
      authAdmin,
      confirmationText: "wrong phrase",
      fetcher,
    })
  );

  // Single test account deletion works cleanly
  const singleReport = await deleteSelectedTestAccounts({
    env,
    store,
    authAdmin,
    targetUids: ["tc_global_01"],
    fetcher,
  });
  assert.equal(singleReport.status, "COMPLETED");
  assert.equal(await store.getDocument("publicProfiles/tc_global_01"), null);
  assert.equal(authAdmin.authUsers.has("tc_global_01"), false);

  // Simulate transient auth failure on tc_global_50, then resume deletion job
  authAdmin.failDeleteUids.add("tc_global_50");
  const partialReport = await deleteTestCommunity({
    env,
    store,
    authAdmin,
    confirmationText: DELETE_COMMUNITY_CONFIRMATION,
    fetcher,
    nowMs: 1_760_001_000_000,
  });
  assert.equal(partialReport.status, "PARTIAL_FAILURE");
  assert.deepEqual(partialReport.failedUids, ["tc_global_50"]);
  assert.equal(partialReport.completedUids.length, 48);

  // Clear simulated failure and resume job
  authAdmin.failDeleteUids.delete("tc_global_50");
  const resumedReport = await deleteTestCommunity({
    env,
    store,
    authAdmin,
    confirmationText: DELETE_COMMUNITY_CONFIRMATION,
    resumeJobId: partialReport.jobId,
    fetcher,
    nowMs: 1_760_001_050_000,
  });
  assert.equal(resumedReport.status, "COMPLETED");
  assert.equal(resumedReport.failedUids.length, 0);
  assert.equal(resumedReport.completedUids.length, 49);

  // All 50 test accounts, posts, stories, mediaAssets, and R2 objects are gone, while genuine_user_1 remains untouched!
  const remainingProfiles = await store.listCollection("publicProfiles", 200);
  assert.equal(remainingProfiles.length, 1);
  assert.equal(remainingProfiles[0].id, "genuine_user_1");
  assert.equal(authAdmin.authUsers.size, 1);
  assert.ok(authAdmin.authUsers.has("genuine_user_1"));
  assert.equal(publicBucket.store.size, 0);
  assert.ok(deletedCloudinaryKeys.length >= 50);
  assert.equal(requestedUrls.filter((u) => u.includes("firestore.googleapis.com")).length, 0);
});

test("HttpFirebaseAdminBackend preserves globalThis fetch receiver, writes Test Community data only to D1, and enforces the generation lock", async () => {
  clearJwksCacheForTests();
  clearGoogleAuthCacheForTests();

  const keys = await generateTestRsaKeys();
  const { env: baseEnv, db, publicBucket } = createEnvAndFetcher(keys.publicJwk);
  const env: Env = {
    ...baseEnv,
    GOOGLE_SERVICE_ACCOUNT_JSON: JSON.stringify({
      client_email: "kindred-test@gen-lang-client-0075373033.iam.gserviceaccount.com",
      private_key: keys.privateKeyPem,
      token_uri: "https://oauth2.googleapis.com/token",
      project_id: "gen-lang-client-0075373033",
    }),
  };
  const adminJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");

  const authUsers = new Map<string, { localId: string; email: string }>();
  let strictFetchCalls = 0;
  let firestoreCalls = 0;

  const originalFetch = globalThis.fetch;
  function strictMockFetch(
    this: unknown,
    input: RequestInfo | URL,
    init?: RequestInit
  ): Promise<Response> {
    if (this !== globalThis) {
      throw new TypeError("Illegal invocation: function called with incorrect 'this' reference.");
    }
    strictFetchCalls++;

    const urlStr =
      typeof input === "string"
        ? input
        : input instanceof URL
          ? input.toString()
          : input.url;

    if (urlStr.includes("firestore.googleapis.com")) {
      firestoreCalls++;
      return Promise.resolve(new Response("Firestore must not be called", { status: 500 }));
    }

    if (urlStr.includes("jwk")) {
      return Promise.resolve(
        new Response(JSON.stringify({ keys: [keys.publicJwk] }), {
          status: 200,
          headers: { "content-type": "application/json" },
        })
      );
    }

    if (urlStr === "https://oauth2.googleapis.com/token") {
      return Promise.resolve(
        new Response(JSON.stringify({ access_token: "test-oauth-access-token", expires_in: 3600 }), {
          status: 200,
          headers: { "content-type": "application/json" },
        })
      );
    }

    if (urlStr.includes("api.cloudinary.com")) {
      return Promise.resolve(
        new Response(
          JSON.stringify({
            public_id: "mock-cloudinary-id",
            secure_url: "https://res.cloudinary.com/kindred-demo/image/upload/mock.png",
          }),
          { status: 200, headers: { "content-type": "application/json" } }
        )
      );
    }

    if (urlStr.includes("identitytoolkit.googleapis.com/v1/projects/")) {
      const payload = JSON.parse(typeof init?.body === "string" ? init.body : "{}") as {
        localId?: string;
        email?: string;
        displayName?: string;
        photoUrl?: string;
      };
      if (urlStr.endsWith("/accounts")) {
        const localId = payload.localId ?? `uid_${authUsers.size + 1}`;
        const email = payload.email ?? "";
        authUsers.set(localId, { localId, email });
        return Promise.resolve(
          new Response(
            JSON.stringify({
              localId,
              email,
              displayName: payload.displayName,
              photoUrl: payload.photoUrl,
            }),
            { status: 200, headers: { "content-type": "application/json" } }
          )
        );
      }
      return Promise.resolve(new Response(JSON.stringify({ users: [] }), { status: 200 }));
    }

    return Promise.resolve(new Response(`Unexpected URL: ${urlStr}`, { status: 404 }));
  }

  globalThis.fetch = strictMockFetch as typeof fetch;
  try {
    // Do NOT pass deps.adminBackend, deps.testCommunityStore or deps.fetcher so the real
    // HttpFirebaseAdminBackend, D1TestCommunityStore and globalThis.fetch run.
    const genRes1 = await handleRequest(
      new Request("https://worker.test/admin/test-community/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminJwt}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ seedInitialActivity: false }),
      }),
      env,
      { nowSec: () => 1_760_000_000, nowMs: () => 1_760_000_000_000 }
    );
    assert.equal(genRes1.status, 200);
    const genJson1 = (await genRes1.json()) as {
      ok: boolean;
      createdCount: number;
      existingCount: number;
      totalAccounts: number;
    };
    assert.equal(genJson1.ok, true);
    assert.equal(genJson1.createdCount, 50);
    assert.equal(genJson1.existingCount, 0);
    assert.equal(genJson1.totalAccounts, 50);
    assert.equal(authUsers.size, 50);
    assert.ok(publicBucket.store.size >= 50);
    assert.ok(strictFetchCalls > 100);
    assert.equal(firestoreCalls, 0, "generate must never call Firestore");

    const store = new D1TestCommunityStore(db);
    const samplePub = await store.getDocument("publicProfiles/tc_global_01");
    assert.ok(samplePub);
    assert.equal(samplePub.data.isTestAccount, true);
    assert.equal(samplePub.data.isVerified, false);
    const samplePriv = await store.getDocument("users/tc_global_01");
    assert.ok(samplePriv);
    assert.ok(String(samplePriv.data.email).endsWith("@test-community.kindred.invalid"));

    // Retry while all 50 exist creates 0 duplicates and releases lock cleanly
    const genRes2 = await handleRequest(
      new Request("https://worker.test/admin/test-community/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminJwt}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ seedInitialActivity: false }),
      }),
      env,
      { nowSec: () => 1_760_000_000, nowMs: () => 1_760_000_060_000 }
    );
    assert.equal(genRes2.status, 200);
    const genJson2 = (await genRes2.json()) as { createdCount: number; existingCount: number; totalAccounts: number };
    assert.equal(genJson2.createdCount, 0);
    assert.equal(genJson2.existingCount, 50);
    assert.equal(genJson2.totalAccounts, 50);

    // Concurrent generation request while an active lock exists must fail with 409 GENERATION_IN_PROGRESS
    const lockedStore = new D1TestCommunityStore(db);
    await lockedStore.patchDocument(`testCommunities/${DEFAULT_TEST_COMMUNITY_ID}`, {
      lockOwnerId: "gen_in_flight",
      lockExpiresAtMs: 1_760_000_200_000,
    });

    const lockedRes = await handleRequest(
      new Request("https://worker.test/admin/test-community/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminJwt}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ seedInitialActivity: false }),
      }),
      env,
      { nowSec: () => 1_760_000_000, nowMs: () => 1_760_000_100_000 }
    );
    assert.equal(lockedRes.status, 409);
    const lockedJson = (await lockedRes.json()) as { error: string };
    assert.equal(lockedJson.error, "GENERATION_IN_PROGRESS");
    assert.equal(firestoreCalls, 0, "no Test Community operation may call Firestore");
  } finally {
    globalThis.fetch = originalFetch;
    clearGoogleAuthCacheForTests();
    clearJwksCacheForTests();
  }
});

test("D1 admin_users grants verified moderators access to both admin gates and rejects unverified or non-admin identities", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, store, authAdmin, fetcher } = createEnvAndFetcher(keys.publicJwk);

  // uid-only grant mirrors a retired Firestore admins/{uid} document.
  await env.DB!.prepare(
    `INSERT INTO admin_users (uid, email, role, created_at_ms, updated_at_ms) VALUES (?, ?, ?, ?, ?)`
  )
    .bind("mod_uid_1", "", "MODERATOR", 1, 1)
    .run();
  // email grant with a different uid still matches case-insensitively.
  await env.DB!.prepare(
    `INSERT INTO admin_users (uid, email, role, created_at_ms, updated_at_ms) VALUES (?, ?, ?, ?, ?)`
  )
    .bind("legacy_uid_2", "Mod2@Example.com", "ADMIN", 1, 1)
    .run();
  // Unsupported roles grant nothing.
  await env.DB!.prepare(
    `INSERT INTO admin_users (uid, email, role, created_at_ms, updated_at_ms) VALUES (?, ?, ?, ?, ?)`
  )
    .bind("mod_uid_3", "mod3@example.com", "MEMBER", 1, 1)
    .run();

  const callAdminRoutes = async (jwt: string) => {
    const deps = { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 };
    const overview = await handleRequest(
      new Request("https://worker.test/admin/test-community/overview", {
        headers: { Authorization: `Bearer ${jwt}` },
      }),
      env,
      deps
    );
    const d1Admin = await handleRequest(
      new Request("https://worker.test/api/v1/admin/overview", {
        headers: { Authorization: `Bearer ${jwt}` },
      }),
      env,
      deps
    );
    return { overview: overview.status, d1Admin: d1Admin.status };
  };

  // uid grant, email not listed in ADMIN_EMAILS
  const modJwt = await signJwt(keys.privateKey, "mod_uid_1", "mod1@example.com");
  assert.deepEqual(await callAdminRoutes(modJwt), { overview: 200, d1Admin: 200 });

  // email grant matches a different uid, case-insensitively
  const emailJwt = await signJwt(keys.privateKey, "mod_uid_2", "mod2@example.com");
  assert.deepEqual(await callAdminRoutes(emailJwt), { overview: 200, d1Admin: 200 });

  // verified email is mandatory even with a uid grant
  const unverifiedJwt = await signJwt(
    keys.privateKey,
    "mod_uid_1",
    "mod1@example.com",
    1_760_000_000,
    false
  );
  assert.deepEqual(await callAdminRoutes(unverifiedJwt), { overview: 403, d1Admin: 403 });

  // non-admin role and unknown identities are rejected
  const memberJwt = await signJwt(keys.privateKey, "mod_uid_3", "mod3@example.com");
  assert.deepEqual(await callAdminRoutes(memberJwt), { overview: 403, d1Admin: 403 });
  const strangerJwt = await signJwt(keys.privateKey, "user_regular_2", "user2@example.com");
  assert.deepEqual(await callAdminRoutes(strangerJwt), { overview: 403, d1Admin: 403 });
});

test("Admin role endpoints grant, change and revoke admin_users by uid or email and are admin-only", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, store, authAdmin, fetcher } = createEnvAndFetcher(keys.publicJwk);
  const ownerJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");

  const roleCall = (
    method: "POST" | "PUT" | "DELETE",
    body: Record<string, unknown> | null,
    jwt: string = ownerJwt
  ) =>
    handleRequest(
      new Request("https://worker.test/api/v1/admin/roles", {
        method,
        headers: { Authorization: `Bearer ${jwt}`, "Content-Type": "application/json" },
        ...(body ? { body: JSON.stringify(body) } : {}),
      }),
      env,
      { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 }
    );

  // Grant by uid, the equivalent of a retired Firestore admins/{uid} document.
  const grantRes = await roleCall("POST", { uid: "ported_mod_1", email: "ported1@example.com", role: "MODERATOR" });
  assert.equal(grantRes.status, 200);
  const grantJson = (await grantRes.json()) as { admin: { uid: string; email: string; role: string } };
  assert.deepEqual(grantJson.admin, { uid: "ported_mod_1", email: "ported1@example.com", role: "MODERATOR" });

  // The ported moderator can immediately use both admin gates.
  const portedJwt = await signJwt(keys.privateKey, "ported_mod_1", "ported1@example.com");
  const deps = { adminBackend: authAdmin, testCommunityStore: store, fetcher, nowSec: () => 1_760_000_000 };
  const d1Overview = await handleRequest(
    new Request("https://worker.test/api/v1/admin/overview", { headers: { Authorization: `Bearer ${portedJwt}` } }),
    env,
    deps
  );
  assert.equal(d1Overview.status, 200);
  const workerOverview = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview", {
      headers: { Authorization: `Bearer ${portedJwt}` },
    }),
    env,
    deps
  );
  assert.equal(workerOverview.status, 200);

  // Change the role by uid without clearing the stored email.
  const changeRes = await roleCall("POST", { uid: "ported_mod_1", role: "ADMIN" });
  assert.equal(changeRes.status, 200);
  const changedRow = await env.DB!.prepare(`SELECT uid, email, role FROM admin_users WHERE uid = ?`)
    .bind("ported_mod_1")
    .first<{ uid: string; email: string; role: string }>();
  assert.equal(changedRow?.uid, "ported_mod_1");
  assert.equal(changedRow?.email, "ported1@example.com");
  assert.equal(changedRow?.role, "ADMIN");

  // Grant by email only, then change that grant by email.
  const emailGrantRes = await roleCall("POST", { email: "Ported2@Example.com", role: "MODERATOR" });
  assert.equal(emailGrantRes.status, 200);
  const emailGrantJson = (await emailGrantRes.json()) as { admin: { uid: string; email: string; role: string } };
  assert.equal(emailGrantJson.admin.uid, "email:ported2@example.com");
  assert.equal(emailGrantJson.admin.email, "ported2@example.com");

  const emailChangeRes = await roleCall("PUT", { email: "ported2@example.com", role: "ADMIN" });
  assert.equal(emailChangeRes.status, 200);
  const emailChanged = await env.DB!.prepare(`SELECT uid, role FROM admin_users WHERE email = ?`)
    .bind("ported2@example.com")
    .first<{ uid: string; role: string }>();
  assert.equal(emailChanged?.uid, "email:ported2@example.com");
  assert.equal(emailChanged?.role, "ADMIN");

  const ported2Jwt = await signJwt(keys.privateKey, "mod_uid_2", "ported2@example.com");
  const ported2Overview = await handleRequest(
    new Request("https://worker.test/api/v1/admin/overview", { headers: { Authorization: `Bearer ${ported2Jwt}` } }),
    env,
    deps
  );
  assert.equal(ported2Overview.status, 200);

  // Revoke by email removes the grant and access with it.
  const revokeEmailRes = await roleCall("DELETE", { email: "ported2@example.com" });
  assert.equal(revokeEmailRes.status, 200);
  const revokeEmailJson = (await revokeEmailRes.json()) as { revoked: number };
  assert.equal(revokeEmailJson.revoked, 1);
  const ported2After = await handleRequest(
    new Request("https://worker.test/api/v1/admin/overview", { headers: { Authorization: `Bearer ${ported2Jwt}` } }),
    env,
    deps
  );
  assert.equal(ported2After.status, 403);

  // Revoke by uid also removes access.
  const revokeUidRes = await roleCall("DELETE", { uid: "ported_mod_1" });
  assert.equal(revokeUidRes.status, 200);
  const revokeUidJson = (await revokeUidRes.json()) as { revoked: number };
  assert.equal(revokeUidJson.revoked, 1);
  const portedAfter = await handleRequest(
    new Request("https://worker.test/api/v1/admin/overview", { headers: { Authorization: `Bearer ${portedJwt}` } }),
    env,
    deps
  );
  assert.equal(portedAfter.status, 403);

  // Validation failures.
  assert.equal((await roleCall("POST", { uid: "someone", role: "SUPERUSER" })).status, 400);
  assert.equal((await roleCall("POST", { uid: "someone", email: "not-an-email" })).status, 400);
  assert.equal((await roleCall("POST", { role: "ADMIN" })).status, 400);
  assert.equal((await roleCall("DELETE", null)).status, 400);

  // Only admins may manage roles, and a verified email is required.
  const strangerJwt = await signJwt(keys.privateKey, "user_regular_2", "user2@example.com");
  assert.equal((await roleCall("POST", { uid: "escalated_user", role: "ADMIN" }, strangerJwt)).status, 403);
  assert.equal((await roleCall("DELETE", { uid: "admin" }, strangerJwt)).status, 403);
  const unverifiedOwnerJwt = await signJwt(
    keys.privateKey,
    "admin_uid_1",
    "davidelvisaghamomwan@gmail.com",
    1_760_000_000,
    false
  );
  assert.equal((await roleCall("POST", { uid: "escalated_user", role: "ADMIN" }, unverifiedOwnerJwt)).status, 403);

  // Revoking an unknown target is idempotent rather than an error.
  const unknownRevoke = await roleCall("DELETE", { uid: "never_granted" });
  assert.equal(unknownRevoke.status, 200);
  assert.equal(((await unknownRevoke.json()) as { revoked: number }).revoked, 0);
});

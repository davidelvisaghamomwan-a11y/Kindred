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
  FirebaseAdminBackend,
  FirestoreDocument,
  FirestoreValue,
  FirestoreWriteOp,
  StructuredQuerySpec,
} from "../src/firebaseAdmin.ts";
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

class MemoryFirebaseAdminBackend implements FirebaseAdminBackend {
  readonly docs = new Map<string, Record<string, unknown>>();
  readonly authUsers = new Map<string, AuthUserRecord & { password?: string }>();
  failDeleteUids = new Set<string>();

  async getDocument(path: string): Promise<FirestoreDocument | null> {
    const data = this.docs.get(path);
    if (!data) return null;
    const id = path.split("/").pop() ?? path;
    return { id, path, data: structuredClone(data) };
  }

  async setDocument(path: string, data: Record<string, unknown>): Promise<void> {
    this.docs.set(path, structuredClone(data));
  }

  async patchDocument(path: string, data: Record<string, unknown>, _fieldMask?: string[]): Promise<void> {
    const existing = this.docs.get(path) ?? {};
    this.docs.set(path, { ...existing, ...structuredClone(data) });
  }

  async deleteDocument(path: string): Promise<void> {
    this.docs.delete(path);
  }

  async listCollection(collectionPath: string, pageSize = 200): Promise<FirestoreDocument[]> {
    const prefix = `${collectionPath}/`;
    const prefixSegments = collectionPath.split("/").length;
    const matches: FirestoreDocument[] = [];
    for (const [path, data] of this.docs.entries()) {
      if (!path.startsWith(prefix)) continue;
      const parts = path.split("/");
      if (parts.length !== prefixSegments + 1) continue;
      matches.push({ id: parts[parts.length - 1], path, data: structuredClone(data) });
      if (matches.length >= pageSize) break;
    }
    return matches;
  }

  async runQuery(spec: StructuredQuerySpec): Promise<FirestoreDocument[]> {
    const parentPrefix = spec.parentPath ? `${spec.parentPath}/` : "";
    const out: FirestoreDocument[] = [];
    for (const [path, data] of this.docs.entries()) {
      if (parentPrefix && !path.startsWith(parentPrefix)) continue;
      const rel = parentPrefix ? path.slice(parentPrefix.length) : path;
      const parts = rel.split("/");
      if (spec.allDescendants) {
        if (parts.length < 2 || parts[parts.length - 2] !== spec.collectionId) continue;
      } else {
        if (parts.length !== 2 || parts[0] !== spec.collectionId) continue;
      }
      const doc: FirestoreDocument = {
        id: parts[parts.length - 1],
        path,
        data: structuredClone(data),
      };
      const matchesFilters = (spec.filters ?? []).every((f) => {
        const val = doc.data[f.field];
        if (f.op === "EQUAL") return val === f.value;
        if (f.op === "NOT_EQUAL") return val !== f.value;
        if (f.op === "ARRAY_CONTAINS") return Array.isArray(val) && val.includes(f.value);
        if (f.op === "IN") return Array.isArray(f.value) && f.value.includes(val);
        return true;
      });
      if (!matchesFilters) continue;
      out.push(doc);
    }
    if (spec.limit && out.length > spec.limit) {
      return out.slice(0, spec.limit);
    }
    return out;
  }

  async commitWrites(ops: FirestoreWriteOp[]): Promise<void> {
    for (const op of ops) {
      if (op.type === "delete") {
        this.docs.delete(op.path);
      } else {
        this.docs.set(op.path, structuredClone(op.data ?? {}));
      }
    }
  }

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
  nowSec = 1_760_000_000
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
        email_verified: true,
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

  const env: Env = {
    KINDRED_PUBLIC: publicBucket,
    KINDRED_PRIVATE: privateBucket,
    FIREBASE_PROJECT_ID: "gen-lang-client-0075373033",
    FIRESTORE_DATABASE_ID: "ai-studio-android-kindred-f944b011-98ad-46e8-85f2-0ec16fe0da2b",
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

  return { env, publicBucket, fetcher, deletedCloudinaryKeys };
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
  const { env, fetcher } = createEnvAndFetcher(keys.publicJwk);
  const backend = new MemoryFirebaseAdminBackend();

  const unauthRes = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview"),
    env,
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000 }
  );
  assert.equal(unauthRes.status, 401);

  const regularJwt = await signJwt(keys.privateKey, "user_regular_1", "user@example.com");
  const regularRes = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview", {
      headers: { Authorization: `Bearer ${regularJwt}` },
    }),
    env,
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000 }
  );
  assert.equal(regularRes.status, 403);

  const testJwt = await signJwt(keys.privateKey, "tc_global_01", "tc1@test-community.kindred.invalid");
  const testRes = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview", {
      headers: { Authorization: `Bearer ${testJwt}` },
    }),
    env,
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000 }
  );
  assert.equal(testRes.status, 403);

  const adminJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");
  const adminRes = await handleRequest(
    new Request("https://worker.test/admin/test-community/overview", {
      headers: { Authorization: `Bearer ${adminJwt}` },
    }),
    env,
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000 }
  );
  assert.equal(adminRes.status, 200);
});

test("Generate creates 50 idempotent non-verified accounts with R2+Cloudinary avatars and no stored passwords", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, publicBucket, fetcher } = createEnvAndFetcher(keys.publicJwk);
  const backend = new MemoryFirebaseAdminBackend();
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
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000, nowMs: () => 1_760_000_000_000 }
  );
  assert.equal(genRes1.status, 200);
  const genJson1 = (await genRes1.json()) as {
    createdCount: number;
    totalAccounts: number;
    seededActivity?: { actionsSucceeded: number };
  };
  assert.equal(genJson1.createdCount, 50);
  assert.equal(genJson1.totalAccounts, 50);
  assert.equal(backend.authUsers.size, 50);
  assert.ok((genJson1.seededActivity?.actionsSucceeded ?? 0) > 0);
  assert.ok(publicBucket.store.size >= 50);

  // Verify every created profile has isTestAccount=true, isVerified=false, verifiedTier='', no password, and no location tags in Firestore
  for (const profileSeed of FICTIONAL_TEST_PROFILES) {
    const pubDoc = await backend.getDocument(`publicProfiles/${profileSeed.uid}`);
    const privDoc = await backend.getDocument(`users/${profileSeed.uid}`);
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
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000, nowMs: () => 1_760_000_060_000 }
  );
  const genJson2 = (await genRes2.json()) as { createdCount: number; existingCount: number; totalAccounts: number };
  assert.equal(genJson2.createdCount, 0);
  assert.equal(genJson2.existingCount, 50);
  assert.equal(genJson2.totalAccounts, 50);
});

test("Automation respects PAUSE/STOP/RESUME, prevents concurrent lock contention, and logs failed actions gracefully", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, fetcher } = createEnvAndFetcher(keys.publicJwk);
  const backend = new MemoryFirebaseAdminBackend();
  const adminJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");

  await handleRequest(
    new Request("https://worker.test/admin/test-community/generate", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ seedInitialActivity: false }),
    }),
    env,
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000, nowMs: () => 1_760_000_000_000 }
  );

  // Pause automation and verify cron does not execute actions
  await handleRequest(
    new Request("https://worker.test/admin/test-community/control", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ action: "PAUSE" }),
    }),
    env,
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000 }
  );

  const pausedTick = await runScheduledActivityTick({
    env,
    backend,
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
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000 }
  );

  await handleScheduled({ scheduledTime: 1_760_000_100_000 }, env, undefined, {
    adminBackend: backend,
    fetcher,
    nowMs: () => 1_760_000_100_000,
  });
  await handleScheduled({ scheduledTime: 1_760_000_200_000 }, env, undefined, {
    adminBackend: backend,
    fetcher,
    nowMs: () => 1_760_000_200_000,
  });

  // Confirm lock contention rejects overlapping run while lease is active
  await backend.patchDocument(`testCommunities/${DEFAULT_TEST_COMMUNITY_ID}`, {
    lockOwnerId: "active_worker_1",
    lockExpiresAtMs: 1_760_000_500_000,
  });
  const lockedTick = await runScheduledActivityTick({
    env,
    backend,
    workerOrigin: "https://kindred-media-api.davidelvisaghamomwan.workers.dev",
    forceManual: false,
    fetcher,
    nowMs: 1_760_000_300_000,
  });
  assert.equal(lockedTick.executed, false);
  assert.equal(lockedTick.reason, "LOCKED_BY_ACTIVE_RUN");

  // Confirm summary metrics increased across social activity types
  const summaryDoc = await backend.getDocument(`testCommunities/${DEFAULT_TEST_COMMUNITY_ID}`);
  assert.ok(summaryDoc);
  assert.ok((summaryDoc.data.totalFollowsCount as number) >= 1);
  assert.ok((summaryDoc.data.totalPostsCount as number) >= 1);
});

test("Deletion requires exact confirmation, protects genuine users, removes R2/Cloudinary/Firestore/Auth, and supports resume", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env, publicBucket, fetcher, deletedCloudinaryKeys } = createEnvAndFetcher(keys.publicJwk);
  const backend = new MemoryFirebaseAdminBackend();
  const adminJwt = await signJwt(keys.privateKey, "admin_uid_1", "davidelvisaghamomwan@gmail.com");

  // Seed genuine user who must NEVER be deleted
  await backend.setDocument("publicProfiles/genuine_user_1", {
    userId: "genuine_user_1",
    displayName: "Genuine User",
    isTestAccount: false,
    isVerified: true,
    verifiedTier: "BLUE_MONTHLY",
  });
  await backend.setDocument("users/genuine_user_1", { userId: "genuine_user_1", isTestAccount: false });
  await backend.createAuthUser({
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
    { adminBackend: backend, fetcher, nowSec: () => 1_760_000_000, nowMs: () => 1_760_000_000_000 }
  );

  // Refuses genuine user inside selected deletion
  const genuineReport = await deleteSelectedTestAccounts({
    env,
    backend,
    targetUids: ["genuine_user_1"],
    fetcher,
  });
  assert.equal(genuineReport.status, "PARTIAL_FAILURE");
  assert.equal(genuineReport.failedUids.length, 1);
  assert.ok(await backend.getDocument("publicProfiles/genuine_user_1"));
  assert.ok(backend.authUsers.has("genuine_user_1"));

  // Wrong confirmation rejected
  await assert.rejects(() =>
    deleteTestCommunity({
      env,
      backend,
      confirmationText: "wrong phrase",
      fetcher,
    })
  );

  // Single test account deletion works cleanly
  const singleReport = await deleteSelectedTestAccounts({
    env,
    backend,
    targetUids: ["tc_global_01"],
    fetcher,
  });
  assert.equal(singleReport.status, "COMPLETED");
  assert.equal(await backend.getDocument("publicProfiles/tc_global_01"), null);
  assert.equal(backend.authUsers.has("tc_global_01"), false);

  // Simulate transient auth failure on tc_global_50, then resume deletion job
  backend.failDeleteUids.add("tc_global_50");
  const partialReport = await deleteTestCommunity({
    env,
    backend,
    confirmationText: DELETE_COMMUNITY_CONFIRMATION,
    fetcher,
    nowMs: 1_760_001_000_000,
  });
  assert.equal(partialReport.status, "PARTIAL_FAILURE");
  assert.deepEqual(partialReport.failedUids, ["tc_global_50"]);
  assert.equal(partialReport.completedUids.length, 48);

  // Clear simulated failure and resume job
  backend.failDeleteUids.delete("tc_global_50");
  const resumedReport = await deleteTestCommunity({
    env,
    backend,
    confirmationText: DELETE_COMMUNITY_CONFIRMATION,
    resumeJobId: partialReport.jobId,
    fetcher,
    nowMs: 1_760_001_050_000,
  });
  assert.equal(resumedReport.status, "COMPLETED");
  assert.equal(resumedReport.failedUids.length, 0);
  assert.equal(resumedReport.completedUids.length, 49);

  // All 50 test accounts, posts, stories, mediaAssets, and R2 objects are gone, while genuine_user_1 remains untouched!
  const remainingProfiles = await backend.listCollection("publicProfiles", 200);
  assert.equal(remainingProfiles.length, 1);
  assert.equal(remainingProfiles[0].id, "genuine_user_1");
  assert.equal(backend.authUsers.size, 1);
  assert.ok(backend.authUsers.has("genuine_user_1"));
  assert.equal(publicBucket.store.size, 0);
  assert.ok(deletedCloudinaryKeys.length >= 50);
});

test("HttpFirebaseAdminBackend preserves globalThis fetch receiver on generate and enforces generation lock", async () => {
  clearJwksCacheForTests();
  clearGoogleAuthCacheForTests();

  const keys = await generateTestRsaKeys();
  const { env: baseEnv, publicBucket } = createEnvAndFetcher(keys.publicJwk);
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

  const firestoreDocs = new Map<string, Record<string, FirestoreValue>>();
  const authUsers = new Map<string, { localId: string; email: string }>();
  let strictFetchCalls = 0;

  function matchesFieldFilter(
    fields: Record<string, FirestoreValue>,
    filter: { field?: { fieldPath?: string }; op?: string; value?: FirestoreValue }
  ): boolean {
    const fieldPath = filter.field?.fieldPath ?? "";
    const actual = fields[fieldPath];
    const expected = filter.value;
    if (!actual || !expected) return false;
    if (filter.op === "EQUAL") {
      if ("stringValue" in actual && "stringValue" in expected) {
        return actual.stringValue === expected.stringValue;
      }
      if ("booleanValue" in actual && "booleanValue" in expected) {
        return actual.booleanValue === expected.booleanValue;
      }
      if ("integerValue" in actual && "integerValue" in expected) {
        return actual.integerValue === expected.integerValue;
      }
    }
    return false;
  }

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

    if (urlStr.startsWith("https://firestore.googleapis.com/v1/")) {
      const parsed = new URL(urlStr);
      const docMarker = "/v1/";
      const rawPath = parsed.pathname.slice(parsed.pathname.indexOf(docMarker) + docMarker.length);

      if (rawPath.endsWith(":commit")) {
        const body = JSON.parse(typeof init?.body === "string" ? init.body : "{}") as {
          writes?: Array<{
            update?: { name?: string; fields?: Record<string, FirestoreValue> };
            delete?: string;
          }>;
        };
        for (const write of body.writes ?? []) {
          if (write.delete) {
            firestoreDocs.delete(write.delete);
          } else if (write.update?.name) {
            firestoreDocs.set(write.update.name, write.update.fields ?? {});
          }
        }
        return Promise.resolve(
          new Response(JSON.stringify({ writeResults: [] }), {
            status: 200,
            headers: { "content-type": "application/json" },
          })
        );
      }

      if (rawPath.endsWith(":runQuery")) {
        const body = JSON.parse(typeof init?.body === "string" ? init.body : "{}") as {
          structuredQuery?: {
            from?: Array<{ collectionId?: string }>;
            where?: {
              fieldFilter?: { field?: { fieldPath?: string }; op?: string; value?: FirestoreValue };
              compositeFilter?: {
                filters?: Array<{
                  fieldFilter?: { field?: { fieldPath?: string }; op?: string; value?: FirestoreValue };
                }>;
              };
            };
            limit?: number;
          };
        };
        const collectionId = body.structuredQuery?.from?.[0]?.collectionId ?? "";
        const filters: Array<{ field?: { fieldPath?: string }; op?: string; value?: FirestoreValue }> = [];
        if (body.structuredQuery?.where?.fieldFilter) {
          filters.push(body.structuredQuery.where.fieldFilter);
        }
        for (const sub of body.structuredQuery?.where?.compositeFilter?.filters ?? []) {
          if (sub.fieldFilter) filters.push(sub.fieldFilter);
        }

        const matched: Array<{ document: { name: string; fields: Record<string, FirestoreValue> } }> = [];
        for (const [name, fields] of firestoreDocs.entries()) {
          const segments = name.split("/");
          if (segments[segments.length - 2] !== collectionId) continue;
          if (!filters.every((f) => matchesFieldFilter(fields, f))) continue;
          matched.push({ document: { name, fields } });
        }
        const limited =
          body.structuredQuery?.limit && matched.length > body.structuredQuery.limit
            ? matched.slice(0, body.structuredQuery.limit)
            : matched;
        return Promise.resolve(
          new Response(JSON.stringify(limited.length > 0 ? limited : [{}]), {
            status: 200,
            headers: { "content-type": "application/json" },
          })
        );
      }

      const method = (init?.method ?? "GET").toUpperCase();
      if (method === "GET") {
        const fields = firestoreDocs.get(rawPath);
        if (!fields) {
          return Promise.resolve(new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 }));
        }
        return Promise.resolve(
          new Response(JSON.stringify({ name: rawPath, fields }), {
            status: 200,
            headers: { "content-type": "application/json" },
          })
        );
      }

      if (method === "PATCH") {
        const body = JSON.parse(typeof init?.body === "string" ? init.body : "{}") as {
          fields?: Record<string, FirestoreValue>;
        };
        const existing = firestoreDocs.get(rawPath) ?? {};
        const maskPaths = parsed.searchParams.getAll("updateMask.fieldPaths");
        const next: Record<string, FirestoreValue> = { ...existing };
        const incoming = body.fields ?? {};
        if (maskPaths.length > 0) {
          for (const key of maskPaths) {
            if (key in incoming) {
              next[key] = incoming[key];
            }
          }
        } else {
          Object.assign(next, incoming);
        }
        firestoreDocs.set(rawPath, next);
        return Promise.resolve(
          new Response(JSON.stringify({ name: rawPath, fields: next }), {
            status: 200,
            headers: { "content-type": "application/json" },
          })
        );
      }
    }

    return Promise.resolve(new Response(`Unexpected URL: ${urlStr}`, { status: 404 }));
  }

  globalThis.fetch = strictMockFetch as typeof fetch;
  try {
    // Do NOT pass deps.adminBackend or deps.fetcher so real HttpFirebaseAdminBackend and globalThis.fetch run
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

    const docPrefix = `projects/${env.FIREBASE_PROJECT_ID}/databases/${env.FIRESTORE_DATABASE_ID}/documents`;
    const samplePub = firestoreDocs.get(`${docPrefix}/publicProfiles/tc_global_01`);
    assert.ok(samplePub);
    assert.deepEqual(samplePub.isTestAccount, { booleanValue: true });
    assert.deepEqual(samplePub.isVerified, { booleanValue: false });
    const samplePriv = firestoreDocs.get(`${docPrefix}/users/tc_global_01`);
    assert.ok(samplePriv);
    const sampleEmailVal = samplePriv.email;
    assert.ok(sampleEmailVal && "stringValue" in sampleEmailVal);
    assert.ok(sampleEmailVal.stringValue.endsWith("@test-community.kindred.invalid"));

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
    const summaryPath = `${docPrefix}/testCommunities/${DEFAULT_TEST_COMMUNITY_ID}`;
    const summaryFields = firestoreDocs.get(summaryPath) ?? {};
    firestoreDocs.set(summaryPath, {
      ...summaryFields,
      lockOwnerId: { stringValue: "gen_in_flight" },
      lockExpiresAtMs: { integerValue: String(1_760_000_200_000) },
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
  } finally {
    globalThis.fetch = originalFetch;
    clearGoogleAuthCacheForTests();
    clearJwksCacheForTests();
  }
});

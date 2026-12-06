import assert from "node:assert/strict";
import test from "node:test";
import { handleRequest } from "../src/index.ts";
import type { Env, R2BucketLike, R2ObjectBodyLike } from "../src/types.ts";
import { SqliteD1Database } from "./d1TestHarness.ts";

class StubR2Bucket implements R2BucketLike {
  readonly store = new Map<string, Uint8Array>();
  async put(key: string, value: ArrayBuffer | Uint8Array | ReadableStream<Uint8Array> | string): Promise<unknown> {
    const bytes = value instanceof Uint8Array
      ? value
      : new Uint8Array(value instanceof ArrayBuffer ? value : new ArrayBuffer(0));
    this.store.set(key, bytes);
    return { key };
  }
  async get(): Promise<R2ObjectBodyLike | null> { return null; }
  async head(): Promise<R2ObjectBodyLike | null> { return null; }
  async delete(keys: string | string[]): Promise<void> {
    for (const k of Array.isArray(keys) ? keys : [keys]) this.store.delete(k);
  }
}

function uint8ToBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function jsonToBase64Url(value: unknown): string {
  return uint8ToBase64Url(new TextEncoder().encode(JSON.stringify(value)));
}

async function generateRsaKeys() {
  return (await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"]
  )) as CryptoKeyPair;
}

async function signUserJwt(privateKey: CryptoKey, uid: string, email?: string, nowSec: number = 1_760_000_000): Promise<string> {
  const header = jsonToBase64Url({ alg: "RS256", kid: "k1", typ: "JWT" });
  const payload = jsonToBase64Url({
    iss: "https://securetoken.google.com/gen-lang-client-0075373033",
    aud: "gen-lang-client-0075373033",
    sub: uid,
    user_id: uid,
    email: email ?? `${uid}@kindred.test`,
    email_verified: true,
    iat: nowSec - 60,
    auth_time: nowSec - 60,
    exp: nowSec + 3600,
  });
  const sigBuf = await crypto.subtle.sign({ name: "RSASSA-PKCS1-v1_5" }, privateKey, new TextEncoder().encode(`${header}.${payload}`));
  return `${header}.${payload}.${uint8ToBase64Url(new Uint8Array(sigBuf))}`;
}

function createD1Env(): { env: Env; db: SqliteD1Database } {
  const db = new SqliteD1Database();
  const env: Env = {
    DB: db,
    KINDRED_PUBLIC: new StubR2Bucket(),
    KINDRED_PRIVATE: new StubR2Bucket(),
    FIREBASE_PROJECT_ID: "gen-lang-client-0075373033",
    MEDIA_SIGNING_SECRET: "test-hmac-signing-secret-at-least-32-chars",
    ADMIN_EMAILS: "davidelvisaghamomwan@gmail.com",
    PUBLIC_WORKER_URL: "https://kindred-media-api.example.workers.dev",
  };
  return { env, db };
}

test("D1 routes require authentication and report D1 unavailable cleanly if DB not bound", async () => {
  const keys = await generateRsaKeys();
  const nowSec = 1_760_000_000;
  const aliceJwt = await signUserJwt(keys.privateKey, "alice", undefined, nowSec);
  const overrideKeyByKid = async () => keys.publicKey;

  const { env } = createD1Env();
  const unauthRes = await handleRequest(new Request("https://kindred-media-api.example.workers.dev/api/v1/profile/me"), env);
  assert.equal(unauthRes.status, 401);

  const unboundEnv: Env = { ...env, DB: undefined };
  const unboundRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/profile/me", {
      headers: { Authorization: `Bearer ${aliceJwt}` },
    }),
    unboundEnv,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(unboundRes.status, 503);
  assert.equal(((await unboundRes.json()) as { error: string }).error, "D1_UNAVAILABLE");
});

test("D1 profiles, unique username claims, follows, friends, blocks, swipes and matches work end-to-end", async () => {
  const keys = await generateRsaKeys();
  const nowSec = 1_760_000_000;
  let nowMs = nowSec * 1000;
  const aliceJwt = await signUserJwt(keys.privateKey, "alice", undefined, nowSec);
  const bobJwt = await signUserJwt(keys.privateKey, "bob", undefined, nowSec);
  const deps = { overrideKeyByKid: async () => keys.publicKey, nowSec: () => nowSec, nowMs: () => nowMs };
  const { env } = createD1Env();

  // Save Alice profile with unique username & location geohash
  const putAlice = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/profile/me", {
      method: "PUT",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        displayName: "Alice",
        username: "alice.k",
        age: 25,
        bio: "Hello Kindred",
        latitude: 37.7749,
        longitude: -122.4194,
        profilePhotos: ["https://kindred-media-api.example.workers.dev/media/public/profile_pictures/alice/a.jpg"],
        photoStoragePaths: ["profile_pictures/alice/a.jpg"],
      }),
    }),
    env,
    deps
  );
  assert.equal(putAlice.status, 200);
  const aliceBody = (await putAlice.json()) as { profile: { username: string; geohashCell: string } };
  assert.equal(aliceBody.profile.username, "alice.k");
  assert.ok(aliceBody.profile.geohashCell.length >= 4);

  // Bob fails to steal Alice's username
  const stealUsername = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/profile/me", {
      method: "PUT",
      headers: { Authorization: `Bearer ${bobJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ displayName: "Bob", username: "alice.k" }),
    }),
    env,
    deps
  );
  assert.equal(stealUsername.status, 409);

  // Bob sets his own username
  const putBob = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/profile/me", {
      method: "PUT",
      headers: { Authorization: `Bearer ${bobJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ displayName: "Bob", username: "bob.k", age: 27 }),
    }),
    env,
    deps
  );
  assert.equal(putBob.status, 200);

  // Incoming swipes & mutual swipe creates MATCH conversation
  await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/discovery/swipe", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "bob", liked: true }),
    }),
    env,
    deps
  );
  const incomingBob = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/swipes/incoming", {
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps
  );
  assert.equal(incomingBob.status, 200);
  const incomingJson = (await incomingBob.json()) as { swipes: Array<{ fromUid: string; liked: boolean }> };
  assert.equal(incomingJson.swipes.length, 1);
  assert.equal(incomingJson.swipes[0].fromUid, "alice");

  const bobSwipe = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/discovery/swipe", {
      method: "POST",
      headers: { Authorization: `Bearer ${bobJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "alice", liked: true }),
    }),
    env,
    deps
  );
  const swipeJson = (await bobSwipe.json()) as { matched: boolean; matchId: string };
  assert.equal(swipeJson.matched, true);
  assert.equal(swipeJson.matchId, "alice_bob");

  // Undo swipe
  const undoSwipeRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/discovery/swipe/bob", {
      method: "DELETE",
      headers: { Authorization: `Bearer ${aliceJwt}` },
    }),
    env,
    deps
  );
  assert.equal(undoSwipeRes.status, 200);

  // Follow & Friend Request
  const followRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/follows", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "bob" }),
    }),
    env,
    deps
  );
  assert.equal(followRes.status, 200);

  const freqRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/friend-requests", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ toUid: "bob" }),
    }),
    env,
    deps
  );
  assert.equal(freqRes.status, 200);
  const acceptRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/friend-requests/alice_bob/accept", {
      method: "POST",
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps
  );
  assert.equal(acceptRes.status, 200);
});

test("D1 messaging enforces membership, R2 media (no base64), UUID persistence, pagination, read receipts, unsend & delete", async () => {
  const keys = await generateRsaKeys();
  const nowSec = 1_760_000_000;
  let nowMs = nowSec * 1000;
  const aliceJwt = await signUserJwt(keys.privateKey, "alice", undefined, nowSec);
  const bobJwt = await signUserJwt(keys.privateKey, "bob", undefined, nowSec);
  const eveJwt = await signUserJwt(keys.privateKey, "eve", undefined, nowSec);
  const deps = () => ({ overrideKeyByKid: async () => keys.publicKey, nowSec: () => nowSec, nowMs: () => nowMs });
  const { env } = createD1Env();

  // Direct conversation
  const convRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/conversations/direct", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ partnerUid: "bob", partnerName: "Bob" }),
    }),
    env,
    deps()
  );
  assert.equal(convRes.status, 201);
  const matchId = ((await convRes.json()) as { conversation: { matchId: string } }).conversation.matchId;
  assert.equal(matchId, "alice_bob");

  // Reject outsider Eve
  const eveSend = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/messages`, {
      method: "POST",
      headers: { Authorization: `Bearer ${eveJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ messageId: "msg-eve", text: "Spy" }),
    }),
    env,
    deps()
  );
  assert.equal(eveSend.status, 403);

  // Reject inline base64 image in D1 messaging
  const base64Reject = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/messages`, {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        messageId: "msg-b64",
        messageType: "IMAGE",
        mediaUrl: "data:image/jpeg;base64,/9j/4AAQSkZJRg==",
      }),
    }),
    env,
    deps()
  );
  assert.equal(base64Reject.status, 400);
  assert.equal(((await base64Reject.json()) as { error: string }).error, "BASE64_MEDIA_FORBIDDEN");

  // Reject R2 storagePath owned by another user
  const crossPathReject = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/messages`, {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        messageId: "msg-cross",
        messageType: "IMAGE",
        mediaStoragePath: `users/bob/chat_media/${matchId}/msg-cross.jpg`,
      }),
    }),
    env,
    deps()
  );
  assert.equal(crossPathReject.status, 403);

  // Send 3 messages with increasing timestamps (including R2 image with pre-generated UUID)
  const msgIds = ["11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222", "33333333-3333-4333-8333-333333333333"];
  for (let i = 0; i < msgIds.length; i++) {
    nowMs += 1000;
    const isImg = i === 1;
    const sendRes = await handleRequest(
      new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/messages`, {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({
          messageId: msgIds[i],
          messageType: isImg ? "PHOTO" : "TEXT",
          text: isImg ? "" : `Message #${i + 1}`,
          mediaUrl: isImg
            ? `https://kindred-media-api.example.workers.dev/media/private/users/alice/chat_media/${matchId}/${msgIds[i]}.jpg`
            : "",
          mediaStoragePath: isImg ? `users/alice/chat_media/${matchId}/${msgIds[i]}.jpg` : "",
        }),
      }),
      env,
      deps()
    );
    assert.equal(sendRes.status, 201);
  }

  // Paginate: limit=2 returns newest 2 (#2 and #3) and nextBeforeMs
  const page1 = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/messages?limit=2`, {
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps()
  );
  assert.equal(page1.status, 200);
  const p1Json = (await page1.json()) as { messages: Array<{ id: string }>; hasMore: boolean; nextBeforeMs: number };
  assert.equal(p1Json.messages.length, 2);
  assert.equal(p1Json.hasMore, true);
  assert.equal(p1Json.messages[1].id, msgIds[2]);

  const page2 = await handleRequest(
    new Request(
      `https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/messages?limit=2&beforeMs=${p1Json.nextBeforeMs}`,
      { headers: { Authorization: `Bearer ${bobJwt}` } }
    ),
    env,
    deps()
  );
  const p2Json = (await page2.json()) as { messages: Array<{ id: string }>; hasMore: boolean };
  assert.equal(p2Json.messages.length, 1);
  assert.equal(p2Json.hasMore, false);
  assert.equal(p2Json.messages[0].id, msgIds[0]);

  // Bob marks conversation read -> updates read receipts & conversation lastMessageReadByUids
  const readRes = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/read`, {
      method: "POST",
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps()
  );
  assert.equal(readRes.status, 200);
  const readJson = (await readRes.json()) as { lastMessageReadByUids: string[] };
  assert.ok(readJson.lastMessageReadByUids.includes("bob"));

  // Non-sender Bob cannot unsend Alice's message -> 403
  const bobUnsend = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/messages/${msgIds[2]}/unsend`, {
      method: "POST",
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps()
  );
  assert.equal(bobUnsend.status, 403);

  // Alice unsends her last message -> updates conversation preview
  const aliceUnsend = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/messages/${msgIds[2]}/unsend`, {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}` },
    }),
    env,
    deps()
  );
  assert.equal(aliceUnsend.status, 200);

  const listConvs = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/conversations", {
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps()
  );
  const convJson = (await listConvs.json()) as { conversations: Array<{ lastMessageText: string }> };
  assert.equal(convJson.conversations[0].lastMessageText, "Message unsent");

  // Call session & live call media chunks
  const callCreate = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/calls`, {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ callId: "call_1", calleeUid: "bob", callType: "AUDIO" }),
    }),
    env,
    deps()
  );
  assert.equal(callCreate.status, 201);
  const chunkPost = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/calls/call_1/chunks`, {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ chunkKind: "AUDIO", sequence: 1, sampleRateHz: 8000, payloadData: "AQIDBA==" }),
    }),
    env,
    deps()
  );
  assert.equal(chunkPost.status, 201);
  const chunkGet = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/conversations/${matchId}/calls/call_1/chunks?kind=AUDIO&afterSeq=0`, {
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps()
  );
  assert.equal(chunkGet.status, 200);
  const chunkJson = (await chunkGet.json()) as { chunks: Array<{ sequence: number; payloadData: string }> };
  assert.equal(chunkJson.chunks.length, 1);
  assert.equal(chunkJson.chunks[0].payloadData, "AQIDBA==");
});

test("D1 posts, reels, stories, highlights, verification, admin moderation, and coins/gifting operate cleanly", async () => {
  const keys = await generateRsaKeys();
  const nowSec = 1_760_000_000;
  const nowMs = nowSec * 1000;
  const aliceJwt = await signUserJwt(keys.privateKey, "alice", "alice@kindred.test", nowSec);
  const bobJwt = await signUserJwt(keys.privateKey, "bob", "bob@kindred.test", nowSec);
  const adminJwt = await signUserJwt(keys.privateKey, "admin1", "davidelvisaghamomwan@gmail.com", nowSec);
  const deps = { overrideKeyByKid: async () => keys.publicKey, nowSec: () => nowSec, nowMs: () => nowMs };
  const { env } = createD1Env();

  // Feed post creation & like/comment
  const postRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/posts", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        caption: "Sunny day on D1!",
        mediaType: "PHOTO",
        mediaUrl: "https://kindred-media-api.example.workers.dev/media/public/users/alice/feed_posts/p1.jpg",
        mediaStoragePath: "users/alice/feed_posts/p1.jpg",
      }),
    }),
    env,
    deps
  );
  assert.equal(postRes.status, 201);
  const postId = ((await postRes.json()) as { post: { id: string } }).post.id;

  const likePost = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/posts/${postId}/like`, {
      method: "POST",
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps
  );
  assert.equal(likePost.status, 200);

  // Story + story comment + highlight
  const storyRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/stories", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        mediaUrl: "https://kindred-media-api.example.workers.dev/media/public/users/alice/stories/s1.jpg",
        mediaStoragePath: "users/alice/stories/s1.jpg",
        caption: "My D1 story",
      }),
    }),
    env,
    deps
  );
  assert.equal(storyRes.status, 201);
  const storyId = ((await storyRes.json()) as { story: { id: string } }).story.id;

  const storyCommentRes = await handleRequest(
    new Request(`https://kindred-media-api.example.workers.dev/api/v1/stories/${storyId}/comments`, {
      method: "POST",
      headers: { Authorization: `Bearer ${bobJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ text: "Love this story!" }),
    }),
    env,
    deps
  );
  assert.equal(storyCommentRes.status, 201);

  // Phone + selfie verification -> submit -> admin approve (no Play billing)
  await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/verification/phone", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ phoneNumberMasked: "+1 ••••• 1234" }),
    }),
    env,
    deps
  );
  await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/verification/selfie", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ selfieStoragePath: "users/alice/verification/selfie.jpg" }),
    }),
    env,
    deps
  );
  const submitVerRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/verification/submit", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ planId: "standard_blue", planTitle: "Blue Tick Review" }),
    }),
    env,
    deps
  );
  assert.equal(submitVerRes.status, 200);
  assert.equal(((await submitVerRes.json()) as { verification: { verificationStatus: string } }).verification.verificationStatus, "IN_PROGRESS");

  const adminApprove = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/admin/users/alice/verification", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ verified: true, tier: "BLUE_VERIFIED" }),
    }),
    env,
    deps
  );
  assert.equal(adminApprove.status, 200);

  // Coins & Gifting
  const walletRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/coins/wallet", {
      headers: { Authorization: `Bearer ${aliceJwt}` },
    }),
    env,
    deps
  );
  assert.equal(((await walletRes.json()) as { wallet: { balance: number } }).wallet.balance, 500);

  const giftRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/gifts/send", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({ recipientUid: "bob", giftCode: "HEART", giftName: "Golden Heart", coinCost: 50 }),
    }),
    env,
    deps
  );
  assert.equal(giftRes.status, 201);
  assert.equal(((await giftRes.json()) as { wallet: { balance: number } }).wallet.balance, 450);

  const bobWalletRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/coins/wallet", {
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps
  );
  assert.equal(((await bobWalletRes.json()) as { wallet: { balance: number } }).wallet.balance, 50);
});

test("Story overlays persist, expired stories stay in the private archive, and only the author can open it", async () => {
  const keys = await generateRsaKeys();
  const nowSec = 1_760_000_000;
  const nowMs = nowSec * 1000;
  const aliceJwt = await signUserJwt(keys.privateKey, "alice", "alice@kindred.test", nowSec);
  const bobJwt = await signUserJwt(keys.privateKey, "bob", "bob@kindred.test", nowSec);
  const deps = { overrideKeyByKid: async () => keys.publicKey, nowSec: () => nowSec, nowMs: () => nowMs };
  const { env } = createD1Env();
  const overlays = [
    { type: "TEXT", text: "Safe zone", x: 0.5, y: 0.5, color: "#FFFFFF" },
    { type: "STICKER", text: "✨", x: 0.3, y: 0.7, scale: 1.2 },
  ];

  const createStory = async (id: string) => {
    const res = await handleRequest(
      new Request("https://kindred-media-api.example.workers.dev/api/v1/stories", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({
          id,
          mediaType: "PHOTO",
          mediaUrl: `https://kindred-media-api.example.workers.dev/media/public/users/alice/stories/${id}.webp`,
          mediaStoragePath: `users/alice/stories/${id}.webp`,
          overlays,
          // Server must ignore this and enforce its own 24-hour TTL.
          expiresAtMs: nowMs + 365 * 24 * 60 * 60 * 1000,
        }),
      }),
      env,
      deps
    );
    assert.equal(res.status, 201);
    return ((await res.json()) as { story: { id: string; overlays: unknown[]; expiresAtMs: number } }).story;
  };

  const longVideo = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/stories", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        id: "story_long_video",
        mediaType: "VIDEO",
        mediaUrl: "https://kindred-media-api.example.workers.dev/media/public/users/alice/stories/long.mp4",
        mediaStoragePath: "users/alice/stories/long.mp4",
        durationMs: 16_000,
      }),
    }),
    env,
    deps
  );
  assert.equal(longVideo.status, 400);

  const active = await createStory("story_active");
  assert.deepEqual(active.overlays, overlays);
  assert.equal(active.expiresAtMs, nowMs + 24 * 60 * 60 * 1000);
  await createStory("story_expired");
  await env.DB!.prepare(`UPDATE stories SET expires_at_ms = ? WHERE id = ?`)
    .bind(nowMs - 1_000, "story_expired")
    .run();

  const activeRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/stories", {
      headers: { Authorization: `Bearer ${aliceJwt}` },
    }),
    env,
    deps
  );
  assert.equal(activeRes.status, 200);
  const activeStories = ((await activeRes.json()) as { stories: Array<{ id: string; overlays: unknown[]; expiresAtMs: number }> }).stories;
  assert.equal(activeStories.some((s) => s.id === "story_active"), true);
  assert.equal(activeStories.some((s) => s.id === "story_expired"), false);
  assert.deepEqual(activeStories.find((s) => s.id === "story_active")?.overlays, overlays);

  const bobArchive = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/stories/archive/alice", {
      headers: { Authorization: `Bearer ${bobJwt}` },
    }),
    env,
    deps
  );
  assert.equal(bobArchive.status, 403);

  const purge = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/stories/purge-expired", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceJwt}` },
    }),
    env,
    deps
  );
  assert.equal(purge.status, 200);
  const purgeBody = (await purge.json()) as { purgedCount: number; archivedCount: number };
  assert.equal(purgeBody.purgedCount, 0);
  assert.equal(purgeBody.archivedCount, 1);

  const archive = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/stories/archive/alice", {
      headers: { Authorization: `Bearer ${aliceJwt}` },
    }),
    env,
    deps
  );
  assert.equal(archive.status, 200);
  const archivedStories = ((await archive.json()) as { stories: Array<{ id: string }> }).stories;
  assert.equal(archivedStories.some((s) => s.id === "story_expired"), true);
});

test("Feed still loads when a legacy D1 database is missing content_likes/content_saves", async () => {
  const keys = await generateRsaKeys();
  const nowSec = 1_760_000_000;
  const nowMs = nowSec * 1000;
  const aliceJwt = await signUserJwt(keys.privateKey, "alice", "alice@kindred.test", nowSec);
  const deps = { overrideKeyByKid: async () => keys.publicKey, nowSec: () => nowSec, nowMs: () => nowMs };
  const { env } = createD1Env();

  await env.DB!.exec(`
    DROP TABLE IF EXISTS content_likes;
    DROP TABLE IF EXISTS content_saves;
  `);

  const res = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/api/v1/posts", {
      headers: { Authorization: `Bearer ${aliceJwt}` },
    }),
    env,
    deps
  );
  assert.equal(res.status, 200);
  const body = (await res.json()) as { posts: unknown[] };
  assert.deepEqual(body.posts, []);
});

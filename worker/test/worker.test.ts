import assert from "node:assert/strict";
import test from "node:test";
import { clearJwksCacheForTests } from "../src/firebaseAuth.ts";
import { handleRequest } from "../src/index.ts";
import type {
  Env,
  R2BucketLike,
  R2HttpMetadataSpec,
  R2ObjectBodyLike,
  R2RangeSpec,
} from "../src/types.ts";

interface StoredR2Entry {
  bytes: Uint8Array;
  httpMetadata?: R2HttpMetadataSpec;
  customMetadata?: Record<string, string>;
  etag: string;
}

class MemoryR2Bucket implements R2BucketLike {
  readonly store = new Map<string, StoredR2Entry>();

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
      const chunks: Uint8Array[] = [];
      const reader = value.getReader();
      while (true) {
        const { done, value: chunk } = await reader.read();
        if (done) break;
        if (chunk) chunks.push(chunk);
      }
      const total = chunks.reduce((acc, c) => acc + c.byteLength, 0);
      bytes = new Uint8Array(total);
      let off = 0;
      for (const c of chunks) {
        bytes.set(c, off);
        off += c.byteLength;
      }
    }

    this.store.set(key, {
      bytes,
      httpMetadata: options?.httpMetadata,
      customMetadata: options?.customMetadata,
      etag: `"etag-${key}-${bytes.byteLength}"`,
    });
    return { key, size: bytes.byteLength };
  }

  async head(key: string): Promise<R2ObjectBodyLike | null> {
    const entry = this.store.get(key);
    if (!entry) return null;
    return {
      key,
      size: entry.bytes.byteLength,
      etag: entry.etag,
      httpEtag: entry.etag,
      httpMetadata: entry.httpMetadata,
      customMetadata: entry.customMetadata,
      body: null,
      async arrayBuffer() {
        return entry.bytes.buffer.slice(
          entry.bytes.byteOffset,
          entry.bytes.byteOffset + entry.bytes.byteLength
        ) as ArrayBuffer;
      },
    };
  }

  async get(key: string, options?: { range?: R2RangeSpec }): Promise<R2ObjectBodyLike | null> {
    const entry = this.store.get(key);
    if (!entry) return null;
    const offset = options?.range?.offset ?? 0;
    const length = options?.range?.length ?? entry.bytes.byteLength - offset;
    const slice = entry.bytes.slice(offset, offset + length);
    return {
      key,
      size: slice.byteLength,
      etag: entry.etag,
      httpEtag: entry.etag,
      httpMetadata: entry.httpMetadata,
      customMetadata: entry.customMetadata,
      body: new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(slice);
          controller.close();
        },
      }),
      async arrayBuffer() {
        return slice.buffer.slice(slice.byteOffset, slice.byteOffset + slice.byteLength) as ArrayBuffer;
      },
    };
  }

  async delete(keys: string | string[]): Promise<void> {
    const list = Array.isArray(keys) ? keys : [keys];
    for (const k of list) {
      this.store.delete(k);
    }
  }
}

function uint8ToBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function jsonToBase64Url(value: unknown): string {
  return uint8ToBase64Url(new TextEncoder().encode(JSON.stringify(value)));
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
  publicJwk.kid = "test-kid-1";
  publicJwk.alg = "RS256";
  publicJwk.use = "sig";
  return { ...keyPair, publicJwk };
}

async function signJwt(
  privateKey: CryptoKey,
  uid: string,
  options: {
    projectId?: string;
    kid?: string;
    alg?: string;
    expOffsetSec?: number;
    iatOffsetSec?: number;
    nowSec?: number;
  } = {}
): Promise<string> {
  const projectId = options.projectId ?? "gen-lang-client-0075373033";
  const nowSec = options.nowSec ?? 1_760_000_000;
  const header = {
    alg: options.alg ?? "RS256",
    kid: options.kid ?? "test-kid-1",
    typ: "JWT",
  };
  const payload = {
    iss: `https://securetoken.google.com/${projectId}`,
    aud: projectId,
    sub: uid,
    user_id: uid,
    email: `${uid}@kindred.test`,
    email_verified: true,
    iat: nowSec + (options.iatOffsetSec ?? -60),
    auth_time: nowSec + (options.iatOffsetSec ?? -60),
    exp: nowSec + (options.expOffsetSec ?? 3600),
  };
  const encodedHeader = jsonToBase64Url(header);
  const encodedPayload = jsonToBase64Url(payload);
  const input = new TextEncoder().encode(`${encodedHeader}.${encodedPayload}`);
  const sigBuf = await crypto.subtle.sign({ name: "RSASSA-PKCS1-v1_5" }, privateKey, input);
  return `${encodedHeader}.${encodedPayload}.${uint8ToBase64Url(new Uint8Array(sigBuf))}`;
}

function makeJpegBytes(extraTail: number[] = [0x01, 0x02, 0x03, 0x04]): Uint8Array {
  return new Uint8Array([0xff, 0xd8, 0xff, 0xe0, ...extraTail, 0xff, 0xd9]);
}

function makePngBytes(): Uint8Array {
  return new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00]);
}

function makeMp4Bytes(extraTail: number[] = [0x00, 0x00, 0x00, 0x01]): Uint8Array {
  // 00 00 00 18 'f' 't' 'y' 'p' 'm' 'p' '4' '2'
  return new Uint8Array([
    0x00, 0x00, 0x00, 0x18,
    0x66, 0x74, 0x79, 0x70,
    0x6d, 0x70, 0x34, 0x32,
    ...extraTail,
  ]);
}

function createBaseEnv(overrides: Partial<Env> = {}): {
  env: Env;
  publicBucket: MemoryR2Bucket;
  privateBucket: MemoryR2Bucket;
} {
  const publicBucket = new MemoryR2Bucket();
  const privateBucket = new MemoryR2Bucket();
  const env: Env = {
    KINDRED_PUBLIC: publicBucket,
    KINDRED_PRIVATE: privateBucket,
    FIREBASE_PROJECT_ID: "gen-lang-client-0075373033",
    CLOUDINARY_CLOUD_NAME: "kindred-demo",
    CLOUDINARY_API_KEY: "1234567890",
    CLOUDINARY_API_SECRET: "super-secret-cloudinary-key",
    MEDIA_SIGNING_SECRET: "test-hmac-signing-secret-at-least-32-chars",
    PRIVATE_URL_TTL_SECONDS: "3600",
    PUBLIC_WORKER_URL: "https://kindred-media-api.example.workers.dev",
    ...overrides,
  };
  return { env, publicBucket, privateBucket };
}

test("GET /health returns capability flags", async () => {
  const { env } = createBaseEnv();
  const res = await handleRequest(new Request("https://kindred-media-api.example.workers.dev/health"), env);
  assert.equal(res.status, 200);
  const body = (await res.json()) as Record<string, unknown>;
  assert.equal(body.ok, true);
  assert.equal(body.service, "kindred-media-api");
  assert.equal(body.publicBucketBound, true);
  assert.equal(body.privateBucketBound, true);
  assert.equal(body.cloudinaryConfigured, true);
  assert.equal(body.signingConfigured, true);
  assert.equal(body.d1DatabaseBound, false);
});

test("GET /admin/infrastructure/metrics requires authentication before exposing infrastructure data", async () => {
  const { env } = createBaseEnv();
  const res = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/admin/infrastructure/metrics"),
    env
  );
  assert.equal(res.status, 401);
  const body = (await res.json()) as Record<string, unknown>;
  assert.equal(body.ok, false);
});

test("Firebase ID token verification supports JWKS fetch and rejects expired/invalid/wrong-aud tokens", async () => {
  clearJwksCacheForTests();
  const keys = await generateTestRsaKeys();
  const { env } = createBaseEnv();
  const nowSec = 1_760_000_000;

  let jwksFetchCount = 0;
  const mockFetch: typeof fetch = async (input) => {
    const url = String(input);
    if (url.includes("securetoken@system.gserviceaccount.com")) {
      jwksFetchCount++;
      return new Response(JSON.stringify({ keys: [keys.publicJwk] }), {
        status: 200,
        headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=300" },
      });
    }
    if (url.includes("api.cloudinary.com")) {
      return new Response(
        JSON.stringify({ public_id: "kindred/profile_pictures/userA/avatar", version: 42 }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    }
    throw new Error(`Unexpected fetch URL: ${url}`);
  };

  // Missing Authorization header
  const noAuthRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", { method: "POST" }),
    env,
    { fetcher: mockFetch, nowSec: () => nowSec }
  );
  assert.equal(noAuthRes.status, 401);

  // Valid token via mocked JWKS
  const validJwt = await signJwt(keys.privateKey, "userA", { nowSec });
  const okRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${validJwt}`,
        "X-Object-Key": "profile_pictures/userA/avatar.jpg",
        "Content-Type": "image/jpeg",
      },
      body: makeJpegBytes(),
    }),
    env,
    { fetcher: mockFetch, nowSec: () => nowSec }
  );
  assert.equal(okRes.status, 200);
  assert.equal(jwksFetchCount, 1);

  // Expired token
  const expiredJwt = await signJwt(keys.privateKey, "userA", { nowSec, expOffsetSec: -10 });
  const expRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${expiredJwt}`,
        "X-Object-Key": "profile_pictures/userA/avatar.jpg",
        "Content-Type": "image/jpeg",
      },
      body: makeJpegBytes(),
    }),
    env,
    { fetcher: mockFetch, nowSec: () => nowSec }
  );
  assert.equal(expRes.status, 401);
  assert.equal(((await expRes.json()) as { error: string }).error, "TOKEN_EXPIRED");

  // Wrong project / audience
  const wrongAudJwt = await signJwt(keys.privateKey, "userA", {
    nowSec,
    projectId: "other-project",
  });
  const wrongAudRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${wrongAudJwt}`,
        "X-Object-Key": "profile_pictures/userA/avatar.jpg",
        "Content-Type": "image/jpeg",
      },
      body: makeJpegBytes(),
    }),
    env,
    { fetcher: mockFetch, nowSec: () => nowSec }
  );
  assert.equal(wrongAudRes.status, 401);

  // Tampered signature
  const jwtParts = validJwt.split(".");
  const tamperedJwt = `${jwtParts[0]}.${jwtParts[1]}.tamperedSignatureBytes`;
  const tamperedRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${tamperedJwt}`,
        "X-Object-Key": "profile_pictures/userA/avatar.jpg",
        "Content-Type": "image/jpeg",
      },
      body: makeJpegBytes(),
    }),
    env,
    { fetcher: mockFetch, nowSec: () => nowSec }
  );
  assert.equal(tamperedRes.status, 401);
});

test("Validation blocks cross-user paths, traversal, disallowed MIME, magic-byte spoofing, and oversize uploads", async () => {
  const keys = await generateTestRsaKeys();
  const { env } = createBaseEnv();
  const nowSec = 1_760_000_000;
  const userAToken = await signJwt(keys.privateKey, "userA", { nowSec });
  const overrideKeyByKid = async (kid: string) => (kid === "test-kid-1" ? keys.publicKey : null);

  // Cross-user path upload
  const crossUserRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "X-Object-Key": "profile_pictures/userB/hack.jpg",
        "Content-Type": "image/jpeg",
      },
      body: makeJpegBytes(),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(crossUserRes.status, 403);
  assert.equal(((await crossUserRes.json()) as { error: string }).error, "FORBIDDEN_PATH");

  // Traversal path
  const traversalRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "X-Object-Key": "users/userA/../userB/feed_posts/bad.jpg",
        "Content-Type": "image/jpeg",
      },
      body: makeJpegBytes(),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(traversalRes.status, 400);

  // Disallowed MIME
  const badMimeRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "X-Object-Key": "users/userA/feed_posts/script.js",
        "Content-Type": "application/javascript",
      },
      body: new TextEncoder().encode("alert(1)"),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(badMimeRes.status, 415);

  // Magic byte spoof (PNG bytes declared as image/jpeg)
  const spoofRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "X-Object-Key": "users/userA/feed_posts/spoof.jpg",
        "Content-Type": "image/jpeg",
      },
      body: makePngBytes(),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(spoofRes.status, 400);
  assert.equal(((await spoofRes.json()) as { error: string }).error, "INVALID_MEDIA_FILE");

  // Declared oversize Content-Length (>15 MB for images)
  const bigRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "X-Object-Key": "users/userA/feed_posts/huge.jpg",
        "Content-Type": "image/jpeg",
        "Content-Length": String(16 * 1024 * 1024),
      },
      body: makeJpegBytes(),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(bigRes.status, 413);
});

test("Public photo and reel video upload store original in KINDRED_PUBLIC R2, optimize via Cloudinary, and support Range + Delete", async () => {
  const keys = await generateTestRsaKeys();
  const { env, publicBucket, privateBucket } = createBaseEnv();
  const nowSec = 1_760_000_000;
  const userAToken = await signJwt(keys.privateKey, "userA", { nowSec });
  const overrideKeyByKid = async (kid: string) => (kid === "test-kid-1" ? keys.publicKey : null);

  const cloudinaryCalls: Array<{ url: string; publicId: string; signature: string }> = [];
  const mockFetch: typeof fetch = async (input, init) => {
    const url = String(input);
    const form = init?.body as FormData;
    cloudinaryCalls.push({
      url,
      publicId: String(form.get("public_id") ?? ""),
      signature: String(form.get("signature") ?? ""),
    });
    if (url.endsWith("/video/upload")) {
      return new Response(
        JSON.stringify({ public_id: "kindred/users/userA/reels/reel_1", version: 101 }),
        { status: 200 }
      );
    }
    if (url.endsWith("/image/upload")) {
      return new Response(
        JSON.stringify({ public_id: "kindred/users/userA/feed_posts/photo_1", version: 202 }),
        { status: 200 }
      );
    }
    if (url.endsWith("/destroy")) {
      return new Response(JSON.stringify({ result: "ok" }), { status: 200 });
    }
    throw new Error(`Unexpected URL ${url}`);
  };

  // Upload public feed image via multipart/form-data
  const photoForm = new FormData();
  photoForm.append("objectKey", "users/userA/feed_posts/photo_1.jpg");
  photoForm.append("contentType", "image/jpeg");
  photoForm.append("file", new Blob([makeJpegBytes([0x11, 0x22, 0x33, 0x44])], { type: "image/jpeg" }), "photo_1.jpg");

  const photoRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: { Authorization: `Bearer ${userAToken}` },
      body: photoForm,
    }),
    env,
    { fetcher: mockFetch, overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(photoRes.status, 200);
  const photoJson = (await photoRes.json()) as Record<string, unknown>;
  assert.equal(photoJson.visibility, "public");
  assert.equal(photoJson.bucketBinding, "KINDRED_PUBLIC");
  assert.equal(photoJson.cloudinaryOptimized, true);
  assert.equal(
    photoJson.mediaUrl,
    "https://res.cloudinary.com/kindred-demo/image/upload/f_auto,q_auto,c_limit,w_1440/v202/kindred/users/userA/feed_posts/photo_1"
  );
  assert.equal(
    photoJson.thumbnailUrl,
    "https://res.cloudinary.com/kindred-demo/image/upload/f_auto,q_auto,c_limit,w_480/v202/kindred/users/userA/feed_posts/photo_1"
  );
  assert.equal(
    photoJson.originalUrl,
    "https://kindred-media-api.example.workers.dev/media/public/users/userA/feed_posts/photo_1.jpg"
  );
  assert.ok(publicBucket.store.has("users/userA/feed_posts/photo_1.jpg"));
  assert.equal(privateBucket.store.size, 0);

  // Upload public reel video via binary stream
  const reelBytes = makeMp4Bytes([0x10, 0x20, 0x30, 0x40, 0x50, 0x60]);
  const reelRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "X-Object-Key": "users/userA/reels/reel_1.mp4",
        "Content-Type": "video/mp4",
      },
      body: reelBytes,
    }),
    env,
    { fetcher: mockFetch, overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(reelRes.status, 200);
  const reelJson = (await reelRes.json()) as Record<string, unknown>;
  assert.equal(reelJson.mediaKind, "video");
  assert.equal(
    reelJson.mediaUrl,
    "https://res.cloudinary.com/kindred-demo/video/upload/f_auto,q_auto,vc_auto/v101/kindred/users/userA/reels/reel_1.mp4"
  );
  assert.equal(
    reelJson.thumbnailUrl,
    "https://res.cloudinary.com/kindred-demo/video/upload/so_0,w_720,c_limit,f_jpg,q_auto/v101/kindred/users/userA/reels/reel_1.jpg"
  );
  assert.equal(cloudinaryCalls.length, 2);

  // HTTP Range retrieval on R2 public endpoint
  const rangeRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/public/users/userA/reels/reel_1.mp4", {
      headers: { Range: "bytes=4-7" },
    }),
    env
  );
  assert.equal(rangeRes.status, 206);
  assert.equal(rangeRes.headers.get("Content-Range"), `bytes 4-7/${reelBytes.byteLength}`);
  const slice = new Uint8Array(await rangeRes.arrayBuffer());
  assert.equal(new TextDecoder().decode(slice), "ftyp");

  // Delete public photo removes from R2 + calls Cloudinary destroy
  const delRes = await handleRequest(
    new Request(
      "https://kindred-media-api.example.workers.dev/media/object?key=users/userA/feed_posts/photo_1.jpg",
      {
        method: "DELETE",
        headers: { Authorization: `Bearer ${userAToken}` },
      }
    ),
    env,
    { fetcher: mockFetch, overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(delRes.status, 200);
  assert.equal(publicBucket.store.has("users/userA/feed_posts/photo_1.jpg"), false);
  assert.equal(cloudinaryCalls.length, 3);
  assert.ok(cloudinaryCalls[2].url.endsWith("/image/destroy"));
});

test("Private chat attachments enforce dual-account isolation, never touch Cloudinary, and reject public endpoint access", async () => {
  const keys = await generateTestRsaKeys();
  const { env, publicBucket, privateBucket } = createBaseEnv();
  const nowSec = 1_760_000_000;
  const userAToken = await signJwt(keys.privateKey, "userA", { nowSec });
  const userBToken = await signJwt(keys.privateKey, "userB", { nowSec });
  const userCToken = await signJwt(keys.privateKey, "userC", { nowSec });
  const overrideKeyByKid = async (kid: string) => (kid === "test-kid-1" ? keys.publicKey : null);

  let cloudinaryCalled = false;
  const mockFetch: typeof fetch = async () => {
    cloudinaryCalled = true;
    throw new Error("Cloudinary must NEVER be called for private chat or verification media!");
  };

  const voiceBytes = makeMp4Bytes([0xaa, 0xbb, 0xcc, 0xdd]);
  const uploadRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "X-Object-Key": "users/userA/chat_media/match123/voice_1.m4a",
        "X-Match-Participants": "userA,userB",
        "Content-Type": "audio/m4a",
      },
      body: voiceBytes,
    }),
    env,
    { fetcher: mockFetch, overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(uploadRes.status, 200);
  assert.equal(cloudinaryCalled, false);
  assert.equal(publicBucket.store.size, 0);
  assert.ok(privateBucket.store.has("users/userA/chat_media/match123/voice_1.m4a"));

  const uploadJson = (await uploadRes.json()) as Record<string, unknown>;
  assert.equal(uploadJson.visibility, "private");
  assert.equal(uploadJson.bucketBinding, "KINDRED_PRIVATE");
  assert.equal(uploadJson.cloudinaryOptimized, false);
  const signedUrl = String(uploadJson.mediaUrl);
  assert.match(signedUrl, /^https:\/\/kindred-media-api\.example\.workers\.dev\/media\/private\//);
  assert.ok(signedUrl.includes("sig="));

  // Public endpoint MUST reject private paths
  const publicProbeRes = await handleRequest(
    new Request(
      "https://kindred-media-api.example.workers.dev/media/public/users/userA/chat_media/match123/voice_1.m4a"
    ),
    env
  );
  assert.equal(publicProbeRes.status, 403);

  // Valid signed URL works and returns Cache-Control: private, no-store
  const signedFetchRes = await handleRequest(new Request(signedUrl), env, { nowSec: () => nowSec });
  assert.equal(signedFetchRes.status, 200);
  assert.equal(signedFetchRes.headers.get("Cache-Control"), "private, no-store");
  assert.deepEqual(new Uint8Array(await signedFetchRes.arrayBuffer()), voiceBytes);

  // Expired signed URL without auth -> 401
  const expiredFetchRes = await handleRequest(new Request(signedUrl), env, {
    nowSec: () => nowSec + 10_000,
  });
  assert.equal(expiredFetchRes.status, 401);

  // Participant User B with Bearer token can access and mint fresh signed URL
  const userBGetRes = await handleRequest(
    new Request(
      "https://kindred-media-api.example.workers.dev/media/private/users/userA/chat_media/match123/voice_1.m4a",
      { headers: { Authorization: `Bearer ${userBToken}` } }
    ),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(userBGetRes.status, 200);

  const userBSignRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/sign-url", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userBToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ objectKey: "users/userA/chat_media/match123/voice_1.m4a" }),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(userBSignRes.status, 200);

  // Outsider User C -> 403 FORBIDDEN on both GET and sign-url
  const userCGetRes = await handleRequest(
    new Request(
      "https://kindred-media-api.example.workers.dev/media/private/users/userA/chat_media/match123/voice_1.m4a",
      { headers: { Authorization: `Bearer ${userCToken}` } }
    ),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(userCGetRes.status, 403);

  const userCSignRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/sign-url", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userCToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ objectKey: "users/userA/chat_media/match123/voice_1.m4a" }),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(userCSignRes.status, 403);

  // User B cannot delete User A's chat attachment
  const userBDeleteRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/object", {
      method: "DELETE",
      headers: {
        Authorization: `Bearer ${userBToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ objectKey: "users/userA/chat_media/match123/voice_1.m4a" }),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(userBDeleteRes.status, 403);
  assert.ok(privateBucket.store.has("users/userA/chat_media/match123/voice_1.m4a"));

  // Owner User A deletes chat attachment cleanly
  const userADeleteRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/object", {
      method: "DELETE",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ objectKey: "users/userA/chat_media/match123/voice_1.m4a" }),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(userADeleteRes.status, 200);
  assert.equal(privateBucket.store.has("users/userA/chat_media/match123/voice_1.m4a"), false);
});

test("Private fallback prefix in KINDRED_PUBLIC works when KINDRED_PRIVATE is unbound and blocks public /media/public access", async () => {
  const keys = await generateTestRsaKeys();
  const { env, publicBucket } = createBaseEnv({ KINDRED_PRIVATE: undefined });
  const nowSec = 1_760_000_000;
  const userAToken = await signJwt(keys.privateKey, "userA", { nowSec });
  const overrideKeyByKid = async (kid: string) => (kid === "test-kid-1" ? keys.publicKey : null);

  const selfieRes = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/media/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userAToken}`,
        "X-Object-Key": "users/userA/verification/selfie.jpg",
        "Content-Type": "image/jpeg",
      },
      body: makeJpegBytes(),
    }),
    env,
    { overrideKeyByKid, nowSec: () => nowSec }
  );
  assert.equal(selfieRes.status, 200);
  const json = (await selfieRes.json()) as Record<string, unknown>;
  assert.equal(json.bucketBinding, "KINDRED_PUBLIC");
  assert.ok(publicBucket.store.has("private/users/userA/verification/selfie.jpg"));

  // Attempting to read the internal private/ prefix via /media/public MUST return 403
  const leakProbeRes = await handleRequest(
    new Request(
      "https://kindred-media-api.example.workers.dev/media/public/private/users/userA/verification/selfie.jpg"
    ),
    env
  );
  assert.equal(leakProbeRes.status, 403);
});


test("D1 profile API fails closed when the database binding is missing", async () => {
  const { env } = createBaseEnv();
  const response = await handleRequest(
    new Request("https://kindred-media-api.example.workers.dev/v1/profile/me", { method: "PUT" }),
    env
  );
  assert.equal(response.status, 503);
  const body = await response.json() as Record<string, unknown>;
  assert.equal(body.error, "D1_NOT_CONFIGURED");
});

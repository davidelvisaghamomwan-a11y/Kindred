import {
  deletePublicMediaFromCloudinary,
  getCloudinaryConfig,
  uploadPublicMediaToCloudinary,
} from "./cloudinary.ts";
import { HttpFirebaseAdminBackend, verifyAdminRequest } from "./firebaseAdmin.ts";
import type { FirebaseAuthAdminBackend } from "./firebaseAdmin.ts";
import { D1TestCommunityStore } from "./testCommunityStore.ts";
import type { TestCommunityStore } from "./testCommunityStore.ts";
import { requireDb } from "./d1Utils.ts";
import { extractBearerToken, verifyFirebaseIdToken } from "./firebaseAuth.ts";
import { createPresignedPut, presignConfigured } from "./r2Presign.ts";
import { createSignedPrivateMediaUrl, verifySignedPrivateMediaParams } from "./signing.ts";
import { DEFAULT_TEST_COMMUNITY_ID } from "./testCommunityData.ts";
import {
  deleteSelectedTestAccounts,
  deleteTestCommunity,
} from "./testCommunityDeletion.ts";
import {
  generateTestCommunity,
  getTestCommunityOverview,
  runScheduledActivityTick,
  setTestCommunityStatus,
} from "./testCommunityService.ts";
import { handleFeedRequest, refreshFeedSnapshots } from "./feedWorker.ts";
import { handleHighlightRoutes } from "./d1Highlights.ts";
import { handleMessagingAndCallRoutes } from "./d1Messaging.ts";
import { handlePostsAndReelsRoutes } from "./d1Posts.ts";
import { handleProfileAndSocialGraphRoutes } from "./d1Profiles.ts";
import { handleSocialTrustAndCoinsRoutes } from "./d1Social.ts";
import { handleStoryRoutes } from "./d1Stories.ts";
import { HttpError } from "./types.ts";
import type {
  Env,
  ExecutionContextLike,
  MediaUploadResponse,
  R2BucketLike,
  R2ObjectBodyLike,
  R2RangeSpec,
  ScheduledControllerLike,
  VerifiedFirebaseUser,
} from "./types.ts";
import {
  classifyObjectKey,
  sanitizeObjectKey,
  validateMediaMagicBytes,
  validateParticipantListHeader,
  validateUploadTarget,
} from "./validation.ts";

export interface WorkerRuntimeDeps {
  fetcher?: typeof fetch;
  overrideKeyByKid?: (kid: string) => Promise<CryptoKey | null>;
  nowSec?: () => number;
  nowMs?: () => number;
  adminBackend?: FirebaseAuthAdminBackend;
  testCommunityStore?: TestCommunityStore;
}

const PRIVATE_FALLBACK_PREFIX = "private/";

function jsonResponse(body: unknown, status: number = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "X-Content-Type-Options": "nosniff",
      ...extraHeaders,
    },
  });
}

function encodeObjectPath(objectKey: string): string {
  return objectKey
    .split("/")
    .map((s) => encodeURIComponent(s))
    .join("/");
}

function decodeObjectPath(rawPath: string): string {
  const decoded = rawPath
    .split("/")
    .map((segment) => {
      try {
        return decodeURIComponent(segment);
      } catch {
        throw new HttpError(400, "INVALID_OBJECT_KEY", "Malformed URL-encoded object path.");
      }
    })
    .join("/");
  return sanitizeObjectKey(decoded);
}

function resolvePrivateStorageTarget(env: Env, objectKey: string): {
  bucket: R2BucketLike;
  bucketBinding: "KINDRED_PUBLIC" | "KINDRED_PRIVATE";
  r2Key: string;
} {
  if (env.KINDRED_PRIVATE) {
    return {
      bucket: env.KINDRED_PRIVATE,
      bucketBinding: "KINDRED_PRIVATE",
      r2Key: objectKey,
    };
  }
  return {
    bucket: env.KINDRED_PUBLIC,
    bucketBinding: "KINDRED_PUBLIC",
    r2Key: `${PRIVATE_FALLBACK_PREFIX}${objectKey}`,
  };
}

function parseHttpRange(rangeHeader: string | null, totalSize: number): {
  rangeSpec?: R2RangeSpec;
  start: number;
  end: number;
  isPartial: boolean;
} {
  if (!rangeHeader || totalSize <= 0) {
    return { start: 0, end: Math.max(0, totalSize - 1), isPartial: false };
  }
  const match = rangeHeader.trim().match(/^bytes=(\d*)-(\d*)$/i);
  if (!match) {
    return { start: 0, end: Math.max(0, totalSize - 1), isPartial: false };
  }
  const rawStart = match[1];
  const rawEnd = match[2];

  let start = 0;
  let end = totalSize - 1;

  if (rawStart && rawEnd) {
    start = Number.parseInt(rawStart, 10);
    end = Math.min(Number.parseInt(rawEnd, 10), totalSize - 1);
  } else if (rawStart) {
    start = Number.parseInt(rawStart, 10);
    end = totalSize - 1;
  } else if (rawEnd) {
    const suffixLen = Number.parseInt(rawEnd, 10);
    if (suffixLen <= 0) throw new HttpError(416, "RANGE_NOT_SATISFIABLE", "Requested range not satisfiable.");
    start = Math.max(0, totalSize - suffixLen);
    end = totalSize - 1;
  }

  if (!Number.isFinite(start) || !Number.isFinite(end) || start < 0 || start > end || start >= totalSize) {
    throw new HttpError(416, "RANGE_NOT_SATISFIABLE", "Requested byte range is out of bounds.");
  }

  return {
    rangeSpec: { offset: start, length: end - start + 1 },
    start,
    end,
    isPartial: true,
  };
}

async function readStreamWithSizeLimit(
  stream: ReadableStream<Uint8Array>,
  maxBytes: number
): Promise<Uint8Array> {
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    if (!value || value.byteLength === 0) continue;
    total += value.byteLength;
    if (total > maxBytes) {
      await reader.cancel().catch(() => undefined);
      throw new HttpError(413, "PAYLOAD_TOO_LARGE", `File exceeds maximum allowed size of ${maxBytes} bytes.`);
    }
    chunks.push(value);
  }
  if (total === 0) {
    throw new HttpError(400, "EMPTY_PAYLOAD", "Uploaded media body is empty.");
  }
  const merged = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return merged;
}

async function authenticateRequest(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps
): Promise<VerifiedFirebaseUser> {
  const token = extractBearerToken(request);
  return verifyFirebaseIdToken(token, {
    projectId: env.FIREBASE_PROJECT_ID,
    nowSec: deps.nowSec?.(),
    fetcher: deps.fetcher,
    overrideKeyByKid: deps.overrideKeyByKid,
  });
}

async function buildR2MediaResponse(
  bucket: R2BucketLike,
  r2Key: string,
  request: Request,
  cacheControl: string
): Promise<Response> {
  const headObj = await bucket.head(r2Key);
  if (!headObj) {
    throw new HttpError(404, "NOT_FOUND", "Media object not found.");
  }

  const rangeHeader = request.headers.get("Range");
  const parsedRange = parseHttpRange(rangeHeader, headObj.size);

  let obj: R2ObjectBodyLike | null;
  if (request.method === "HEAD") {
    obj = headObj;
  } else {
    obj = await bucket.get(r2Key, parsedRange.rangeSpec ? { range: parsedRange.rangeSpec } : undefined);
    if (!obj) {
      throw new HttpError(404, "NOT_FOUND", "Media object not found.");
    }
  }

  const headers = new Headers();
  headers.set("Content-Type", obj.httpMetadata?.contentType || "application/octet-stream");
  headers.set("Cache-Control", cacheControl);
  headers.set("Accept-Ranges", "bytes");
  headers.set("X-Content-Type-Options", "nosniff");
  if (obj.httpEtag || obj.etag) {
    headers.set("ETag", obj.httpEtag || obj.etag);
  }

  if (parsedRange.isPartial) {
    const contentLen = parsedRange.end - parsedRange.start + 1;
    headers.set("Content-Range", `bytes ${parsedRange.start}-${parsedRange.end}/${headObj.size}`);
    headers.set("Content-Length", String(contentLen));
    return new Response(request.method === "HEAD" ? null : obj.body ?? (await obj.arrayBuffer()), {
      status: 206,
      headers,
    });
  }

  headers.set("Content-Length", String(headObj.size));
  return new Response(request.method === "HEAD" ? null : obj.body ?? (await obj.arrayBuffer()), {
    status: 200,
    headers,
  });
}

async function handleVerifyUpload(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps
): Promise<Response> {
  const user = await authenticateRequest(request, env, deps);
  const body = (await request.json().catch(() => null)) as {
    objectKey?: string;
    contentType?: string;
  } | null;
  if (!body) {
    throw new HttpError(400, "INVALID_JSON", "Expected an objectKey and contentType body.");
  }
  const target = validateUploadTarget(
    typeof body.objectKey === "string" ? body.objectKey.trim() : "",
    user.uid,
    body.contentType
  );
  if (target.visibility !== "public") {
    throw new HttpError(403, "PRIVATE_MEDIA_REQUIRES_GATEWAY", "Direct upload verification is only available for public media.");
  }

  const object = await env.KINDRED_PUBLIC.head(target.objectKey);
  if (!object) {
    throw new HttpError(404, "NOT_FOUND", "Uploaded object was not found.");
  }
  const storedType = object.httpMetadata?.contentType?.split(";")[0].trim().toLowerCase();
  if (storedType && storedType !== target.contentType) {
    await env.KINDRED_PUBLIC.delete(target.objectKey);
    throw new HttpError(415, "CONTENT_TYPE_MISMATCH", "Uploaded object content type does not match the signed upload.");
  }

  // Read enough of the object to validate its container signature. This closes
  // the gap where a presigned PUT could otherwise bypass the gateway's magic
  // byte checks.
  const preview = await env.KINDRED_PUBLIC.get(target.objectKey, { range: { offset: 0, length: 64 } });
  if (!preview) {
    throw new HttpError(404, "NOT_FOUND", "Uploaded object was not found.");
  }
  validateMediaMagicBytes(new Uint8Array(await preview.arrayBuffer()), target.contentType);

  return jsonResponse({
    ok: true,
    objectKey: target.objectKey,
    contentType: target.contentType,
    byteSize: object.size,
    verified: true,
  });
}

async function handlePresignUpload(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps
): Promise<Response> {
  const user = await authenticateRequest(request, env, deps);
  const body = (await request.json().catch(() => null)) as {
    objectKey?: string;
    contentType?: string;
    byteSize?: number;
  } | null;
  if (!body) {
    throw new HttpError(400, "INVALID_JSON", "Expected an objectKey, contentType and byteSize body.");
  }

  const rawObjectKey = typeof body.objectKey === "string" ? body.objectKey.trim() : "";
  if (!rawObjectKey) {
    throw new HttpError(400, "INVALID_OBJECT_KEY", "objectKey is required.");
  }
  const target = validateUploadTarget(rawObjectKey, user.uid, body.contentType);
  if (target.visibility !== "public") {
    throw new HttpError(403, "PRIVATE_MEDIA_REQUIRES_GATEWAY", "Direct uploads are only available for public media.");
  }
  const byteSize = Number(body.byteSize ?? 0);
  if (!Number.isFinite(byteSize) || byteSize <= 0) {
    throw new HttpError(400, "INVALID_FILE_SIZE", "byteSize must be a positive number.");
  }
  if (byteSize > target.maxBytes) {
    throw new HttpError(413, "PAYLOAD_TOO_LARGE", `File exceeds maximum allowed size of ${target.maxBytes} bytes.`);
  }

  const presigned = await createPresignedPut(env, target.objectKey, target.contentType);
  const origin = env.PUBLIC_WORKER_URL?.trim().replace(/\/+$/, "") || new URL(request.url).origin;
  return jsonResponse({
    ok: true,
    uploadUrl: presigned.uploadUrl,
    method: "PUT",
    headers: { "Content-Type": presigned.contentType },
    expiresIn: presigned.expiresIn,
    objectKey: target.objectKey,
    storagePath: target.objectKey,
    bucketBinding: "KINDRED_PUBLIC",
    visibility: "public",
    mediaKind: target.mediaKind,
    contentType: presigned.contentType,
    byteSize,
    ownerUid: user.uid,
    mediaUrl: `${origin}/media/public/${encodeObjectPath(target.objectKey)}`,
    originalUrl: `${origin}/media/public/${encodeObjectPath(target.objectKey)}`,
    cloudinaryOptimized: false,
    uploadedAt: new Date().toISOString(),
  });
}

async function handleUpload(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps
): Promise<Response> {
  const user = await authenticateRequest(request, env, deps);
  const contentTypeHeader = request.headers.get("Content-Type") ?? "";

  let rawObjectKey = request.headers.get("X-Object-Key")?.trim() ?? "";
  let declaredContentType = contentTypeHeader;
  let participantHeader = request.headers.get("X-Match-Participants");
  let payloadBytes: Uint8Array;

  if (contentTypeHeader.toLowerCase().startsWith("multipart/form-data")) {
    const form = await request.formData();
    const rawFile = form.get("file");
    const isUploadBlob = (value: unknown): value is Blob =>
      Boolean(value) &&
      typeof value === "object" &&
      typeof (value as { arrayBuffer?: unknown }).arrayBuffer === "function";
    if (!isUploadBlob(rawFile)) {
      throw new HttpError(400, "MISSING_FILE", "Multipart form-data must include a 'file' field.");
    }
    const fileField: Blob = rawFile;
    const formKey = form.get("objectKey");
    if (typeof formKey === "string" && formKey.trim()) {
      rawObjectKey = formKey.trim();
    }
    const formParticipants = form.get("participants");
    if (typeof formParticipants === "string" && formParticipants.trim()) {
      participantHeader = formParticipants.trim();
    }
    const formContentType = form.get("contentType");
    declaredContentType =
      (typeof formContentType === "string" && formContentType.trim()) ||
      fileField.type ||
      "application/octet-stream";

    const target = validateUploadTarget(rawObjectKey, user.uid, declaredContentType);
    if (fileField.size <= 0) {
      throw new HttpError(400, "EMPTY_PAYLOAD", "Uploaded media file is empty.");
    }
    if (fileField.size > target.maxBytes) {
      throw new HttpError(413, "PAYLOAD_TOO_LARGE", `File exceeds maximum allowed size of ${target.maxBytes} bytes.`);
    }
    payloadBytes = new Uint8Array(await fileField.arrayBuffer());
    return finalizeUpload(request, env, deps, user, target, payloadBytes, participantHeader);
  }

  const target = validateUploadTarget(rawObjectKey, user.uid, declaredContentType);
  const declaredLenHeader = request.headers.get("Content-Length");
  if (declaredLenHeader) {
    const declaredLen = Number.parseInt(declaredLenHeader, 10);
    if (Number.isFinite(declaredLen) && declaredLen > target.maxBytes) {
      throw new HttpError(413, "PAYLOAD_TOO_LARGE", `File exceeds maximum allowed size of ${target.maxBytes} bytes.`);
    }
  }
  if (!request.body) {
    throw new HttpError(400, "EMPTY_PAYLOAD", "Request body is missing.");
  }

  payloadBytes = await readStreamWithSizeLimit(request.body, target.maxBytes);
  return finalizeUpload(request, env, deps, user, target, payloadBytes, participantHeader);
}

async function finalizeUpload(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps,
  user: VerifiedFirebaseUser,
  target: ReturnType<typeof validateUploadTarget>,
  payloadBytes: Uint8Array,
  participantHeader: string | null
): Promise<Response> {
  validateMediaMagicBytes(payloadBytes, target.contentType);

  const origin = env.PUBLIC_WORKER_URL?.trim().replace(/\/+$/, "") || new URL(request.url).origin;
  const uploadedAt = new Date().toISOString();
  const participants = validateParticipantListHeader(participantHeader, user.uid);

  if (target.visibility === "private") {
    const privateTarget = resolvePrivateStorageTarget(env, target.objectKey);
    await privateTarget.bucket.put(privateTarget.r2Key, payloadBytes, {
      httpMetadata: {
        contentType: target.contentType,
        cacheControl: "private, no-store",
      },
      customMetadata: {
        ownerUid: user.uid,
        category: target.category,
        visibility: "private",
        mediaKind: target.mediaKind,
        participantUids: participants.join(","),
        uploadedAt,
      },
    });

    const ttlSeconds = Number.parseInt(env.PRIVATE_URL_TTL_SECONDS ?? "86400", 10) || 86400;
    const nowSec = deps.nowSec?.() ?? Math.floor(Date.now() / 1000);
    const retrievalUrl = env.MEDIA_SIGNING_SECRET?.trim()
      ? await createSignedPrivateMediaUrl(
          origin,
          target.objectKey,
          env.MEDIA_SIGNING_SECRET.trim(),
          ttlSeconds,
          nowSec
        )
      : `${origin}/media/private/${encodeObjectPath(target.objectKey)}`;

    const responseBody: MediaUploadResponse = {
      ok: true,
      objectKey: target.objectKey,
      storagePath: target.objectKey,
      bucketBinding: privateTarget.bucketBinding,
      visibility: "private",
      mediaKind: target.mediaKind,
      contentType: target.contentType,
      byteSize: payloadBytes.byteLength,
      ownerUid: user.uid,
      mediaUrl: retrievalUrl,
      originalUrl: retrievalUrl,
      cloudinaryOptimized: false,
      uploadedAt,
    };
    return jsonResponse(responseBody, 200);
  }

  // Public media: store original in KINDRED_PUBLIC R2, then optimize/thumbnail via Cloudinary.
  await env.KINDRED_PUBLIC.put(target.objectKey, payloadBytes, {
    httpMetadata: {
      contentType: target.contentType,
      cacheControl: "public, max-age=31536000, immutable",
    },
    customMetadata: {
      ownerUid: user.uid,
      category: target.category,
      visibility: "public",
      mediaKind: target.mediaKind,
      uploadedAt,
    },
  });

  const originalUrl = `${origin}/media/public/${encodeObjectPath(target.objectKey)}`;
  const cloudinaryConfig = getCloudinaryConfig(env);

  if (cloudinaryConfig && (target.mediaKind === "image" || target.mediaKind === "video")) {
    const cloudRes = await uploadPublicMediaToCloudinary(
      cloudinaryConfig,
      payloadBytes,
      target.contentType,
      target.mediaKind,
      target.objectKey,
      deps.fetcher
    );
    const responseBody: MediaUploadResponse = {
      ok: true,
      objectKey: target.objectKey,
      storagePath: target.objectKey,
      bucketBinding: "KINDRED_PUBLIC",
      visibility: "public",
      mediaKind: target.mediaKind,
      contentType: target.contentType,
      byteSize: payloadBytes.byteLength,
      ownerUid: user.uid,
      mediaUrl: cloudRes.optimizedUrl,
      originalUrl,
      thumbnailUrl: cloudRes.thumbnailUrl,
      cloudinaryPublicId: cloudRes.publicId,
      cloudinaryOptimized: true,
      uploadedAt,
    };
    return jsonResponse(responseBody, 200);
  }

  const fallbackBody: MediaUploadResponse = {
    ok: true,
    objectKey: target.objectKey,
    storagePath: target.objectKey,
    bucketBinding: "KINDRED_PUBLIC",
    visibility: "public",
    mediaKind: target.mediaKind,
    contentType: target.contentType,
    byteSize: payloadBytes.byteLength,
    ownerUid: user.uid,
    mediaUrl: originalUrl,
    originalUrl,
    cloudinaryOptimized: false,
    uploadedAt,
  };
  return jsonResponse(fallbackBody, 200);
}

async function handleSignPrivateUrl(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps
): Promise<Response> {
  const user = await authenticateRequest(request, env, deps);
  const body = (await request.json().catch(() => null)) as { objectKey?: string } | null;
  const rawKey = body?.objectKey?.trim() ?? "";
  const objectKey = sanitizeObjectKey(rawKey);
  const classified = classifyObjectKey(objectKey);

  if (classified.visibility !== "private") {
    const origin = env.PUBLIC_WORKER_URL?.trim().replace(/\/+$/, "") || new URL(request.url).origin;
    return jsonResponse({
      ok: true,
      objectKey,
      url: `${origin}/media/public/${encodeObjectPath(objectKey)}`,
    });
  }

  const privateTarget = resolvePrivateStorageTarget(env, objectKey);
  const metaObj = await privateTarget.bucket.head(privateTarget.r2Key);
  if (!metaObj) {
    throw new HttpError(404, "NOT_FOUND", "Private media object not found.");
  }

  const ownerUid = metaObj.customMetadata?.ownerUid || classified.ownerUid;
  const participants = (metaObj.customMetadata?.participantUids || ownerUid)
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);

  if (user.uid !== ownerUid && !participants.includes(user.uid)) {
    throw new HttpError(403, "FORBIDDEN", "You do not have access to this private media object.");
  }

  const signingSecret = env.MEDIA_SIGNING_SECRET?.trim() ?? "";
  if (!signingSecret) {
    throw new HttpError(500, "SERVER_MISCONFIGURED", "MEDIA_SIGNING_SECRET is required to sign private URLs.");
  }
  const origin = env.PUBLIC_WORKER_URL?.trim().replace(/\/+$/, "") || new URL(request.url).origin;
  const ttlSeconds = Number.parseInt(env.PRIVATE_URL_TTL_SECONDS ?? "86400", 10) || 86400;
  const nowSec = deps.nowSec?.() ?? Math.floor(Date.now() / 1000);
  const url = await createSignedPrivateMediaUrl(origin, objectKey, signingSecret, ttlSeconds, nowSec);

  return jsonResponse({ ok: true, objectKey, url, expiresInSec: ttlSeconds });
}

async function handlePublicGet(
  request: Request,
  env: Env,
  rawKeyPath: string
): Promise<Response> {
  if (rawKeyPath.startsWith(PRIVATE_FALLBACK_PREFIX)) {
    throw new HttpError(403, "FORBIDDEN", "Private media cannot be fetched from the public endpoint.");
  }
  const objectKey = decodeObjectPath(rawKeyPath);
  const classified = classifyObjectKey(objectKey);
  if (classified.visibility !== "public") {
    throw new HttpError(403, "FORBIDDEN", "Private media cannot be fetched from the public endpoint.");
  }
  return buildR2MediaResponse(
    env.KINDRED_PUBLIC,
    objectKey,
    request,
    "public, max-age=31536000, immutable"
  );
}

async function handlePrivateGet(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps,
  rawKeyPath: string
): Promise<Response> {
  const objectKey = decodeObjectPath(rawKeyPath);
  const classified = classifyObjectKey(objectKey);
  const privateTarget = resolvePrivateStorageTarget(env, objectKey);

  const url = new URL(request.url);
  const expParam = url.searchParams.get("exp");
  const sigParam = url.searchParams.get("sig");
  const signingSecret = env.MEDIA_SIGNING_SECRET?.trim() ?? "";
  const nowSec = deps.nowSec?.() ?? Math.floor(Date.now() / 1000);

  let authorized = false;
  if (expParam && sigParam && signingSecret) {
    authorized = await verifySignedPrivateMediaParams(objectKey, expParam, sigParam, signingSecret, nowSec);
  }

  if (!authorized) {
    const user = await authenticateRequest(request, env, deps);
    const metaObj = await privateTarget.bucket.head(privateTarget.r2Key);
    if (!metaObj) {
      throw new HttpError(404, "NOT_FOUND", "Private media object not found.");
    }
    const ownerUid = metaObj.customMetadata?.ownerUid || classified.ownerUid;
    const participants = (metaObj.customMetadata?.participantUids || ownerUid)
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean);

    if (user.uid !== ownerUid && !participants.includes(user.uid)) {
      throw new HttpError(403, "FORBIDDEN", "You are not authorized to access this private media object.");
    }
    authorized = true;
  }

  if (!authorized) {
    throw new HttpError(403, "FORBIDDEN", "Invalid or expired private media signature.");
  }

  return buildR2MediaResponse(
    privateTarget.bucket,
    privateTarget.r2Key,
    request,
    "private, no-store"
  );
}

async function handleDelete(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps
): Promise<Response> {
  const user = await authenticateRequest(request, env, deps);
  const url = new URL(request.url);
  let rawKey = url.searchParams.get("key")?.trim() ?? "";

  if (!rawKey) {
    const body = (await request.json().catch(() => null)) as { objectKey?: string } | null;
    rawKey = body?.objectKey?.trim() ?? "";
  }

  const objectKey = sanitizeObjectKey(rawKey);
  const classified = classifyObjectKey(objectKey);
  if (classified.ownerUid !== user.uid) {
    throw new HttpError(403, "FORBIDDEN", "You can only delete media objects owned by your account.");
  }

  if (classified.visibility === "private") {
    const privateTarget = resolvePrivateStorageTarget(env, objectKey);
    await privateTarget.bucket.delete(privateTarget.r2Key);
    return jsonResponse({ ok: true, deleted: true, objectKey });
  }

  await env.KINDRED_PUBLIC.delete(objectKey);
  const cloudinaryConfig = getCloudinaryConfig(env);
  if (cloudinaryConfig) {
    await deletePublicMediaFromCloudinary(cloudinaryConfig, objectKey, undefined, deps.fetcher);
  }

  return jsonResponse({ ok: true, deleted: true, objectKey });
}

function resolveAdminBackend(env: Env, deps: WorkerRuntimeDeps): FirebaseAuthAdminBackend {
  return (
    deps.adminBackend ??
    new HttpFirebaseAdminBackend(env, {
      fetcher: deps.fetcher,
      nowSec: deps.nowSec,
    })
  );
}

function resolveTestCommunityStore(env: Env, deps: WorkerRuntimeDeps): TestCommunityStore {
  return deps.testCommunityStore ?? new D1TestCommunityStore(requireDb(env));
}

function resolveWorkerOrigin(request: Request, env: Env): string {
  return env.PUBLIC_WORKER_URL?.trim().replace(/\/+$/, "") || new URL(request.url).origin;
}

function isServiceAccountConfigured(env: Env): boolean {
  return Boolean(
    env.GOOGLE_SERVICE_ACCOUNT_JSON?.trim() ||
      (env.GOOGLE_SERVICE_ACCOUNT_EMAIL?.trim() && env.GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY?.trim())
  );
}

export async function handleRequest(
  request: Request,
  env: Env,
  deps: WorkerRuntimeDeps = {}
): Promise<Response> {
  try {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method.toUpperCase();

    if (method === "GET" && path === "/health") {
      return jsonResponse({
        ok: true,
        service: "kindred-media-api",
        d1Bound: Boolean(env.DB),
        publicBucketBound: Boolean(env.KINDRED_PUBLIC),
        privateBucketBound: Boolean(env.KINDRED_PRIVATE),
        cloudinaryConfigured: Boolean(getCloudinaryConfig(env)),
        signingConfigured: Boolean(env.MEDIA_SIGNING_SECRET?.trim()),
        presignConfigured: presignConfigured(env),
        testCommunityConfigured: isServiceAccountConfigured(env),
      });
    }

    if ((method === "POST" || method === "PUT") && path === "/media/upload") {
      return await handleUpload(request, env, deps);
    }

    if (method === "POST" && path === "/media/presign-upload") {
      return await handlePresignUpload(request, env, deps);
    }

    if (method === "POST" && path === "/media/verify-upload") {
      return await handleVerifyUpload(request, env, deps);
    }

    if (method === "POST" && path === "/media/sign-url") {
      return await handleSignPrivateUrl(request, env, deps);
    }

    if ((method === "GET" || method === "HEAD") && path.startsWith("/media/public/")) {
      const rawKeyPath = path.slice("/media/public/".length);
      return await handlePublicGet(request, env, rawKeyPath);
    }

    if ((method === "GET" || method === "HEAD") && path.startsWith("/media/private/")) {
      const rawKeyPath = path.slice("/media/private/".length);
      return await handlePrivateGet(request, env, deps, rawKeyPath);
    }

    if (method === "DELETE" && path === "/media/object") {
      return await handleDelete(request, env, deps);
    }

    if (method === "GET" && (path === "/feed" || path === "/reels" || path === "/discovery")) {
      return await handleFeedRequest(request, env);
    }

    if (path.startsWith("/api/v1/")) {
      const user = await authenticateRequest(request, env, deps);
      const nowMs = deps.nowMs?.() ?? Date.now();
      const handlers = [
        handleProfileAndSocialGraphRoutes,
        handlePostsAndReelsRoutes,
        handleStoryRoutes,
        handleHighlightRoutes,
        handleMessagingAndCallRoutes,
        handleSocialTrustAndCoinsRoutes,
      ];
      for (const handler of handlers) {
        const response = await handler(request, env, user, path, method, nowMs);
        if (response) return response;
      }
    }

    if (path.startsWith("/admin/feed/refresh")) {
      await verifyAdminRequest(request, env, deps);
      await refreshFeedSnapshots(env);
      return jsonResponse({ ok: true, message: "Feed snapshots refreshed in KV" });
    }

    if (path.startsWith("/admin/test-community/")) {
      const authAdmin = resolveAdminBackend(env, deps);
      const store = resolveTestCommunityStore(env, deps);
      await verifyAdminRequest(request, env, deps);
      const workerOrigin = resolveWorkerOrigin(request, env);
      const nowMs = deps.nowMs?.() ?? Date.now();

      if (method === "GET" && path === "/admin/test-community/overview") {
        const communityId = url.searchParams.get("communityId")?.trim() || DEFAULT_TEST_COMMUNITY_ID;
        const overview = await getTestCommunityOverview(store, communityId);
        return jsonResponse({ ok: true, ...overview });
      }

      if (method === "POST" && path === "/admin/test-community/generate") {
        const body = (await request.json().catch(() => ({}))) as {
          communityId?: string;
          seedInitialActivity?: boolean;
        };
        const result = await generateTestCommunity({
          env,
          store,
          authAdmin,
          workerOrigin,
          communityId: body?.communityId,
          seedInitialActivity: body?.seedInitialActivity,
          fetcher: deps.fetcher,
          nowMs,
        });
        return jsonResponse({ ok: true, ...result });
      }

      if (method === "POST" && path === "/admin/test-community/control") {
        const body = (await request.json().catch(() => null)) as {
          action?: string;
          communityId?: string;
          maxActions?: number;
        } | null;
        const action = body?.action?.trim().toUpperCase() ?? "";
        const communityId = body?.communityId?.trim() || DEFAULT_TEST_COMMUNITY_ID;

        if (action === "PAUSE") {
          const summary = await setTestCommunityStatus(store, communityId, "PAUSED", nowMs);
          return jsonResponse({ ok: true, action, summary });
        }
        if (action === "RESUME") {
          const summary = await setTestCommunityStatus(store, communityId, "ACTIVE", nowMs);
          return jsonResponse({ ok: true, action, summary });
        }
        if (action === "STOP") {
          const summary = await setTestCommunityStatus(store, communityId, "STOPPED", nowMs);
          return jsonResponse({ ok: true, action, summary });
        }
        if (action === "TICK") {
          const tick = await runScheduledActivityTick({
            env,
            store,
            workerOrigin,
            communityId,
            forceManual: true,
            maxActions: body?.maxActions,
            fetcher: deps.fetcher,
            nowMs,
          });
          return jsonResponse({ ok: true, action, tick });
        }
        throw new HttpError(400, "INVALID_ACTION", "Unsupported test-community control action.");
      }

      if (method === "POST" && path === "/admin/test-community/delete-accounts") {
        const body = (await request.json().catch(() => null)) as {
          uids?: unknown;
          communityId?: string;
        } | null;
        const uids = Array.isArray(body?.uids)
          ? body.uids.filter((u): u is string => typeof u === "string")
          : [];
        const report = await deleteSelectedTestAccounts({
          env,
          store,
          authAdmin,
          communityId: body?.communityId,
          targetUids: uids,
          fetcher: deps.fetcher,
          nowMs,
        });
        return jsonResponse({ ok: true, report });
      }

      if (method === "POST" && path === "/admin/test-community/delete-community") {
        const body = (await request.json().catch(() => null)) as {
          confirmation?: string;
          communityId?: string;
          resumeJobId?: string;
        } | null;
        const report = await deleteTestCommunity({
          env,
          store,
          authAdmin,
          communityId: body?.communityId,
          confirmationText: body?.confirmation ?? "",
          resumeJobId: body?.resumeJobId,
          fetcher: deps.fetcher,
          nowMs,
        });
        return jsonResponse({ ok: true, report });
      }
    }

    return jsonResponse(
      { ok: false, error: "NOT_FOUND", message: `Route ${method} ${path} not found.` },
      404
    );
  } catch (err) {
    if (err instanceof HttpError) {
      return jsonResponse({ ok: false, error: err.code, message: err.message }, err.status);
    }
    const message = err instanceof Error ? err.message : "Internal media service error.";
    return jsonResponse({ ok: false, error: "INTERNAL_ERROR", message }, 500);
  }
}

export async function handleScheduled(
  _controller: ScheduledControllerLike,
  env: Env,
  _ctx?: ExecutionContextLike,
  deps: WorkerRuntimeDeps = {}
): Promise<void> {
  if (!deps.adminBackend && !isServiceAccountConfigured(env)) {
    return;
  }
  if (!deps.testCommunityStore && !env.DB) {
    return;
  }
  const authAdmin = resolveAdminBackend(env, deps);
  const store = resolveTestCommunityStore(env, deps);
  const workerOrigin = env.PUBLIC_WORKER_URL?.trim().replace(/\/+$/, "") || "https://kindred-media-api.davidelvisaghamomwan.workers.dev";
  await runScheduledActivityTick({
    env,
    store,
    workerOrigin,
    communityId: DEFAULT_TEST_COMMUNITY_ID,
    forceManual: false,
    maxActions: 6,
    fetcher: deps.fetcher,
    nowMs: deps.nowMs?.() ?? Date.now(),
  });
  await refreshFeedSnapshots(env).catch(() => undefined);
}

export default {
  fetch(request: Request, env: Env): Promise<Response> {
    return handleRequest(request, env);
  },
  scheduled(controller: ScheduledControllerLike, env: Env, ctx: ExecutionContextLike): void {
    ctx.waitUntil(handleScheduled(controller, env, ctx));
  },
};

export interface R2RangeSpec {
  offset?: number;
  length?: number;
  suffix?: number;
}

export interface R2HttpMetadataSpec {
  contentType?: string;
  cacheControl?: string;
  contentDisposition?: string;
}

export interface R2ObjectBodyLike {
  key: string;
  size: number;
  etag: string;
  httpEtag?: string;
  httpMetadata?: R2HttpMetadataSpec;
  customMetadata?: Record<string, string>;
  body?: ReadableStream<Uint8Array> | null;
  arrayBuffer(): Promise<ArrayBuffer>;
}

export interface R2BucketLike {
  put(
    key: string,
    value: ArrayBuffer | Uint8Array | ReadableStream<Uint8Array> | string,
    options?: {
      httpMetadata?: R2HttpMetadataSpec;
      customMetadata?: Record<string, string>;
    }
  ): Promise<unknown>;
  get(
    key: string,
    options?: { range?: R2RangeSpec }
  ): Promise<R2ObjectBodyLike | null>;
  head(key: string): Promise<R2ObjectBodyLike | null>;
  delete(keys: string | string[]): Promise<void>;
  list?(options?: { limit?: number; cursor?: string }): Promise<{
    objects: Array<{ key: string; size: number }>;
    truncated: boolean;
    cursor?: string;
  }>;
}

export interface KVNamespaceLike {
  get(key: string): Promise<string | null>;
  put(key: string, value: string, options?: { expirationTtl?: number }): Promise<void>;
  delete(key: string): Promise<void>;
}

export interface Env {
  DB?: D1Database;
  KINDRED_PUBLIC: R2BucketLike;
  KINDRED_PRIVATE?: R2BucketLike;
  FEED_KV?: KVNamespaceLike;
  FIREBASE_PROJECT_ID: string;
  FIRESTORE_DATABASE_ID?: string;
  ADMIN_EMAILS?: string;
  CLOUDINARY_CLOUD_NAME?: string;
  CLOUDINARY_API_KEY?: string;
  CLOUDINARY_API_SECRET?: string;
  MEDIA_SIGNING_SECRET?: string;
  PRIVATE_URL_TTL_SECONDS?: string;
  PUBLIC_WORKER_URL?: string;
  GOOGLE_SERVICE_ACCOUNT_JSON?: string;
  GOOGLE_SERVICE_ACCOUNT_EMAIL?: string;
  GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY?: string;
  GOOGLE_PLAY_PACKAGE_NAME?: string;
  GOOGLE_PLAY_ALLOWED_BASE_PLANS_JSON?: string;
  GOOGLE_PLAY_ALLOW_TEST_PURCHASES?: string;
}

export interface ScheduledControllerLike {
  cron?: string;
  scheduledTime?: number;
  noRetry?(): void;
}

export interface ExecutionContextLike {
  waitUntil(promise: Promise<unknown>): void;
  passThroughOnException?(): void;
}

export type MediaVisibility = "public" | "private";
export type MediaKind = "image" | "video" | "audio";

export interface VerifiedFirebaseUser {
  uid: string;
  email?: string;
  emailVerified: boolean;
  claims: Record<string, unknown>;
}

export interface ValidatedUploadTarget {
  objectKey: string;
  ownerUid: string;
  category: string;
  visibility: MediaVisibility;
  mediaKind: MediaKind;
  contentType: string;
  maxBytes: number;
  matchId?: string;
}

export class HttpError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

export interface MediaUploadResponse {
  ok: true;
  objectKey: string;
  storagePath: string;
  bucketBinding: "KINDRED_PUBLIC" | "KINDRED_PRIVATE";
  visibility: MediaVisibility;
  mediaKind: MediaKind;
  contentType: string;
  byteSize: number;
  ownerUid: string;
  mediaUrl: string;
  originalUrl: string;
  thumbnailUrl?: string;
  cloudinaryPublicId?: string;
  cloudinaryOptimized: boolean;
  uploadedAt: string;
}

/**
 * Invokes either a custom test fetcher or native globalThis.fetch while preserving
 * globalThis as the receiver (`this`) so Cloudflare Workers never throws Illegal invocation.
 */
export function invokeFetch(
  customFetcher: typeof fetch | undefined,
  input: RequestInfo | URL,
  init?: RequestInit
): Promise<Response> {
  if (customFetcher && customFetcher !== globalThis.fetch) {
    const fn = customFetcher;
    return fn(input, init);
  }
  return globalThis.fetch(input, init);
}


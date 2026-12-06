import { AwsClient } from "aws4fetch";
import { HttpError } from "./types.ts";
import type { Env } from "./types.ts";

const DEFAULT_BUCKET = "kindred-media";
const DEFAULT_TTL_SECONDS = 900;

export interface PresignedPut {
  uploadUrl: string;
  objectKey: string;
  contentType: string;
  expiresIn: number;
}

export function presignConfigured(env: Env): boolean {
  return Boolean(
    env.R2_ACCOUNT_ID?.trim() &&
      env.R2_ACCESS_KEY_ID?.trim() &&
      env.R2_SECRET_ACCESS_KEY?.trim()
  );
}

/**
 * Creates a short-lived S3 SigV4 PUT URL for the public R2 bucket.
 *
 * The R2 Workers binding cannot sign URLs (only the S3 API can), so this uses
 * the R2 S3 credentials. When they are absent the caller must fall back to the
 * authenticated multipart gateway instead of accepting an unsigned upload.
 */
export async function createPresignedPut(
  env: Env,
  objectKey: string,
  contentType: string,
  ttlSeconds: number = DEFAULT_TTL_SECONDS
): Promise<PresignedPut> {
  const accountId = env.R2_ACCOUNT_ID?.trim();
  const accessKeyId = env.R2_ACCESS_KEY_ID?.trim();
  const secretAccessKey = env.R2_SECRET_ACCESS_KEY?.trim();
  if (!accountId || !accessKeyId || !secretAccessKey) {
    throw new HttpError(
      503,
      "PRESIGN_UNAVAILABLE",
      "Direct upload is not configured. Falling back to the media gateway is required."
    );
  }

  const bucket = env.R2_PUBLIC_BUCKET_NAME?.trim() || DEFAULT_BUCKET;
  const encodedKey = objectKey
    .split("/")
    .map((segment) => encodeURIComponent(segment))
    .join("/");
  const url = new URL(
    `https://${accountId}.r2.cloudflarestorage.com/${encodeURIComponent(bucket)}/${encodedKey}`
  );
  const ttl = Math.min(Math.max(Math.trunc(ttlSeconds), 60), 3600);
  url.searchParams.set("X-Amz-Expires", String(ttl));

  const client = new AwsClient({
    accessKeyId,
    secretAccessKey,
    service: "s3",
    region: "auto",
  });
  const signed = await client.sign(
    new Request(url.toString(), {
      method: "PUT",
      headers: { "Content-Type": contentType },
    }),
    { aws: { signQuery: true } }
  );

  return {
    uploadUrl: signed.url,
    objectKey,
    contentType,
    expiresIn: ttl,
  };
}

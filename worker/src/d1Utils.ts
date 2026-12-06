import { DEFAULT_ADMIN_EMAIL } from "./firebaseAdmin.ts";
import { HttpError } from "./types.ts";
import type { D1DatabaseLike, Env } from "./types.ts";
import { classifyObjectKey, sanitizeObjectKey } from "./validation.ts";

export function requireDb(env: Env): D1DatabaseLike {
  if (!env.DB) {
    throw new HttpError(
      503,
      "D1_UNAVAILABLE",
      "Cloudflare D1 database binding 'DB' is not configured on this Worker."
    );
  }
  return env.DB;
}

export function jsonOk(body: unknown, status: number = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "X-Content-Type-Options": "nosniff",
      ...extraHeaders,
    },
  });
}

export async function readJsonObject(request: Request): Promise<Record<string, unknown>> {
  const parsed = await request.json().catch(() => null);
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new HttpError(400, "INVALID_JSON", "Request body must be a JSON object.");
  }
  return parsed as Record<string, unknown>;
}

export function clampLimit(raw: string | null, fallback: number = 30, max: number = 100): number {
  const n = Number.parseInt((raw ?? "").trim(), 10);
  if (!Number.isFinite(n) || n <= 0) return fallback;
  return Math.min(n, max);
}

export function clampOffset(raw: string | null): number {
  const n = Number.parseInt((raw ?? "").trim(), 10);
  if (!Number.isFinite(n) || n < 0) return 0;
  return n;
}

export function parseJsonStringArray(raw: unknown): string[] {
  if (Array.isArray(raw)) {
    return raw.filter((v): v is string => typeof v === "string").map((s) => s.trim()).filter(Boolean);
  }
  if (typeof raw !== "string" || !raw.trim()) return [];
  try {
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed)
      ? parsed.filter((v): v is string => typeof v === "string").map((s) => s.trim()).filter(Boolean)
      : [];
  } catch {
    return [];
  }
}

export function parseJsonStringRecord(raw: unknown): Record<string, string> {
  if (raw && typeof raw === "object" && !Array.isArray(raw)) {
    const out: Record<string, string> = {};
    for (const [k, v] of Object.entries(raw)) {
      if (typeof v === "string") out[k] = v;
    }
    return out;
  }
  if (typeof raw !== "string" || !raw.trim()) return {};
  try {
    const parsed = JSON.parse(raw);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return {};
    const out: Record<string, string> = {};
    for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
      if (typeof v === "string") out[k] = v;
    }
    return out;
  } catch {
    return {};
  }
}

export function asCleanString(val: unknown, maxLen: number = 4000): string {
  if (typeof val !== "string") return "";
  return val.trim().slice(0, maxLen);
}

export function asOptionalInt(val: unknown, fallback: number = 0): number {
  if (typeof val === "number" && Number.isFinite(val)) return Math.trunc(val);
  if (typeof val === "string" && val.trim()) {
    const n = Number.parseInt(val.trim(), 10);
    if (Number.isFinite(n)) return n;
  }
  return fallback;
}

export function asBoolInt(val: unknown, fallback: boolean = false): number {
  if (typeof val === "boolean") return val ? 1 : 0;
  if (typeof val === "number") return val !== 0 ? 1 : 0;
  return fallback ? 1 : 0;
}

/**
 * Reject inline data:image / data:video / data:audio base64 payloads so D1 never stores media binaries.
 * Media binaries must live in Cloudflare R2 (via /media/upload).
 */
export function assertNotBase64Media(value: string, fieldName: string): void {
  const lower = value.trim().toLowerCase();
  if (lower.startsWith("data:") && lower.includes(";base64,")) {
    throw new HttpError(
      400,
      "BASE64_MEDIA_FORBIDDEN",
      `Field '${fieldName}' must store an R2 URL or path, never inline base64 data in D1.`
    );
  }
}

export function validateSafeMediaUrlOrEmpty(raw: unknown, fieldName: string): string {
  const clean = asCleanString(raw, 2048);
  if (!clean) return "";
  assertNotBase64Media(clean, fieldName);
  if (clean.startsWith("https://") || clean.startsWith("http://") || clean.startsWith("/media/")) {
    return clean;
  }
  throw new HttpError(400, "INVALID_MEDIA_URL", `Field '${fieldName}' must be a valid HTTP(S) or /media/ URL.`);
}

export function validateR2StoragePathOwnedOrEmpty(
  raw: unknown,
  expectedOwnerUid: string,
  fieldName: string
): string {
  const clean = asCleanString(raw, 512);
  if (!clean) return "";
  assertNotBase64Media(clean, fieldName);
  const sanitized = sanitizeObjectKey(clean);
  const classified = classifyObjectKey(sanitized);
  if (classified.ownerUid !== expectedOwnerUid) {
    throw new HttpError(
      403,
      "FORBIDDEN_MEDIA_PATH",
      `Media storagePath in '${fieldName}' must belong to the authenticated user.`
    );
  }
  return sanitized;
}

export function normalizeUsername(raw: unknown): string {
  const clean = asCleanString(raw, 64).replace(/^@+/, "").toLowerCase();
  if (!clean) return "";
  if (clean.length < 3 || clean.length > 30 || !/^[a-z0-9._]+$/.test(clean) || clean.includes("..")) {
    throw new HttpError(
      400,
      "INVALID_USERNAME",
      "Username must be 3-30 characters of lowercase letters, numbers, '.' or '_'."
    );
  }
  return clean;
}

export function isAdminEmail(email: string | undefined, env: Env): boolean {
  const clean = (email ?? "").trim().toLowerCase();
  if (!clean) return false;
  const configured = (env.ADMIN_EMAILS ?? "")
    .split(",")
    .map((s) => s.trim().toLowerCase())
    .filter(Boolean);
  const allowed = configured.length > 0 ? configured : [DEFAULT_ADMIN_EMAIL.toLowerCase()];
  return allowed.includes(clean);
}

export function requireValidId(raw: string, fieldName: string = "id"): string {
  const clean = raw.trim();
  if (!clean || clean.length > 160 || !/^[A-Za-z0-9._:-]+$/.test(clean)) {
    throw new HttpError(400, "INVALID_ID", `Invalid ${fieldName}.`);
  }
  return clean;
}

export function directConversationId(uidA: string, uidB: string): string {
  return uidA < uidB ? `${uidA}_${uidB}` : `${uidB}_${uidA}`;
}

export async function areUsersBlocked(db: D1DatabaseLike, uidA: string, uidB: string): Promise<boolean> {
  if (!uidA || !uidB || uidA === uidB) return false;
  const row = await db
    .prepare(
      `SELECT 1 AS found FROM blocks
       WHERE (blocker_uid = ? AND blocked_uid = ?) OR (blocker_uid = ? AND blocked_uid = ?)
       LIMIT 1`
    )
    .bind(uidA, uidB, uidB, uidA)
    .first<{ found: number }>();
  return Boolean(row);
}

export async function getBlockedUidSet(db: D1DatabaseLike, uid: string): Promise<Set<string>> {
  const rows = await db
    .prepare(`SELECT blocker_uid, blocked_uid FROM blocks WHERE blocker_uid = ? OR blocked_uid = ?`)
    .bind(uid, uid)
    .all<{ blocker_uid: string; blocked_uid: string }>();
  const blocked = new Set<string>();
  for (const row of rows.results) {
    if (row.blocker_uid === uid && row.blocked_uid) blocked.add(row.blocked_uid);
    if (row.blocked_uid === uid && row.blocker_uid) blocked.add(row.blocker_uid);
  }
  return blocked;
}

export interface MatchRow {
  match_id: string;
  conversation_type: string;
  title: string;
  avatar_url: string;
  creator_uid: string;
  user_ids_json: string;
  participant_names_json: string;
  participant_photos_json: string;
  last_message_id: string;
  last_message_text: string;
  last_message_sender_id: string;
  last_message_at_ms: number;
  last_message_read_by_json: string;
  disappearing_ttl_seconds: number;
  created_at_ms: number;
  updated_at_ms: number;
}

export async function requireConversationMember(
  db: D1DatabaseLike,
  matchId: string,
  uid: string
): Promise<MatchRow> {
  const match = await db
    .prepare(`SELECT * FROM matches WHERE match_id = ? LIMIT 1`)
    .bind(matchId)
    .first<MatchRow>();
  if (!match) {
    throw new HttpError(404, "CONVERSATION_NOT_FOUND", "Conversation does not exist.");
  }

  const memberRow = await db
    .prepare(`SELECT 1 AS ok FROM conversation_members WHERE match_id = ? AND user_id = ? LIMIT 1`)
    .bind(matchId, uid)
    .first<{ ok: number }>();

  const participantUids = parseJsonStringArray(match.user_ids_json);
  if (!memberRow && !participantUids.includes(uid)) {
    throw new HttpError(403, "FORBIDDEN", "You are not a member of this conversation.");
  }
  return match;
}

export function parseProfileRow(row: Record<string, unknown>): Record<string, unknown> {
  return {
    userId: String(row.user_id ?? ""),
    displayName: String(row.display_name ?? ""),
    username: String(row.username ?? ""),
    pronouns: String(row.pronouns ?? ""),
    bio: String(row.bio ?? ""),
    profileLink: String(row.profile_link ?? ""),
    dateOfBirth: String(row.date_of_birth ?? ""),
    age: Number(row.age ?? 18),
    gender: String(row.gender ?? ""),
    interestedIn: String(row.interested_in ?? "Everyone"),
    lookingFor: String(row.looking_for ?? "Long-term partner"),
    interests: parseJsonStringArray(row.interests_json),
    profilePhotos: parseJsonStringArray(row.profile_photos_json),
    photoStoragePaths: parseJsonStringArray(row.photo_storage_paths_json),
    geohash: String(row.geohash ?? ""),
    geohashCell: String(row.geohash_cell ?? ""),
    accountPrivacy: String(row.account_privacy ?? "PUBLIC"),
    photosVisibility: String(row.photos_visibility ?? "PUBLIC"),
    videosVisibility: String(row.videos_visibility ?? "PUBLIC"),
    infoVisibility: String(row.info_visibility ?? "PUBLIC"),
    hideOnlineStatus: Boolean(row.hide_online_status),
    discoverable: row.discoverable === undefined ? true : Boolean(row.discoverable),
    profileCompleted: Boolean(row.profile_completed),
    suspended: Boolean(row.suspended),
    isVerified: Boolean(row.is_verified),
    verifiedTier: String(row.verified_tier ?? ""),
    verifiedAtMs: row.verified_at_ms != null ? Number(row.verified_at_ms) : null,
    followersCount: Number(row.followers_count ?? 0),
    followingCount: Number(row.following_count ?? 0),
    accountType: String(row.account_type ?? "GENUINE"),
    testCommunityId: String(row.test_community_id ?? ""),
    updatedAtMs: Number(row.updated_at_ms ?? 0),
    createdAtMs: Number(row.created_at_ms ?? 0),
  };
}

import { HttpError } from "./types.ts";
import type { Env } from "./types.ts";

/**
 * Admin/moderator authorization.
 *
 * Two sources are honored, both requiring a verified Firebase email:
 *  1. ADMIN_EMAILS (configuration-level owner/admin allowlist, with the owner
 *     email as the fallback when unset).
 *  2. admin_users rows in Cloudflare D1, matched by uid (the retired Firestore
 *     admins/{uid} document id) or case-insensitive email.
 *
 * Firestore is never read or written.
 */

export const DEFAULT_ADMIN_EMAIL = "davidelvisaghamomwan@gmail.com";

export const ADMIN_ROLES = new Set(["ADMIN", "MODERATOR"]);

export interface AdminIdentity {
  uid: string;
  email?: string;
  emailVerified: boolean;
}

export function getAdminEmailAllowlist(env: Env): Set<string> {
  const raw = env.ADMIN_EMAILS?.trim();
  const emails = raw
    ? raw.split(",").map((e) => e.trim().toLowerCase()).filter(Boolean)
    : [DEFAULT_ADMIN_EMAIL.toLowerCase()];
  return new Set(emails);
}

/** Configuration-level allowance only. Use isAdminUser for the full check. */
export function isAdminEmail(email: string | undefined, env: Env): boolean {
  const clean = (email ?? "").trim().toLowerCase();
  if (!clean) return false;
  return getAdminEmailAllowlist(env).has(clean);
}

/**
 * Returns true when the identity holds an ADMIN or MODERATOR grant in D1.
 * Unverified emails are rejected before any row is consulted.
 */
export async function hasD1AdminGrant(env: Env, identity: AdminIdentity): Promise<boolean> {
  if (!identity.emailVerified) return false;
  if (!identity.uid) return false;
  const db = env.DB;
  if (!db) return false;
  const email = (identity.email ?? "").trim().toLowerCase();

  const row = await db
    .prepare(
      `SELECT role FROM admin_users
       WHERE uid = ? OR (email <> '' AND email = ?)
       LIMIT 1`
    )
    .bind(identity.uid, email)
    .first<{ role: string }>();

  if (!row) return false;
  return ADMIN_ROLES.has(String(row.role ?? "").trim().toUpperCase());
}

/**
 * Full admin check used by D1 moderation routes: verified email plus either the
 * ADMIN_EMAILS allowance or an admin_users grant.
 */
export async function isAdminUser(env: Env, identity: AdminIdentity): Promise<boolean> {
  if (!identity.emailVerified) return false;
  if (isAdminEmail(identity.email, env)) return true;
  return hasD1AdminGrant(env, identity);
}

export function requireAdminEmailVerified(identity: AdminIdentity): void {
  if (!identity.emailVerified) {
    throw new HttpError(403, "FORBIDDEN", "A verified email address is required for admin access.");
  }
}

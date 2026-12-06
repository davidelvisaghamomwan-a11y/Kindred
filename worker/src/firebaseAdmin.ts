import { verifyFirebaseIdToken, extractBearerToken } from "./firebaseAuth.ts";
import { getGoogleServiceAccountAccessToken } from "./googleAuth.ts";
import { getAdminEmailAllowlist, hasD1AdminGrant } from "./adminRoles.ts";
import { HttpError, invokeFetch } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

export { DEFAULT_ADMIN_EMAIL } from "./adminRoles.ts";

/**
 * Firebase is used for authentication only: this client verifies ID tokens and
 * manages Firebase Auth user records. It never reads or writes Firestore.
 */
export const FIREBASE_ADMIN_SCOPES = ["https://www.googleapis.com/auth/identitytoolkit"];

export interface CreateAuthUserInput {
  uid?: string;
  email: string;
  password: string;
  displayName: string;
  photoUrl?: string;
  emailVerified?: boolean;
}

export interface AuthUserRecord {
  uid: string;
  email: string;
  displayName?: string;
  photoUrl?: string;
}

export interface FirebaseAuthAdminBackend {
  createAuthUser(input: CreateAuthUserInput): Promise<AuthUserRecord>;
  lookupAuthUserByEmail(email: string): Promise<AuthUserRecord | null>;
  deleteAuthUser(uid: string): Promise<void>;
}

export class HttpFirebaseAdminBackend implements FirebaseAuthAdminBackend {
  private readonly projectId: string;
  private readonly env: Env;
  private readonly customFetcher?: typeof fetch;
  private readonly nowSec?: () => number;

  constructor(env: Env, options: { fetcher?: typeof fetch; nowSec?: () => number } = {}) {
    this.env = env;
    this.projectId = env.FIREBASE_PROJECT_ID?.trim() ?? "";
    if (!this.projectId) {
      throw new HttpError(500, "SERVER_MISCONFIGURED", "FIREBASE_PROJECT_ID is not configured.");
    }
    this.customFetcher =
      options.fetcher && options.fetcher !== globalThis.fetch ? options.fetcher : undefined;
    this.nowSec = options.nowSec;
  }

  private get identityToolkitBaseUrl(): string {
    return `https://identitytoolkit.googleapis.com/v1/projects/${encodeURIComponent(this.projectId)}`;
  }

  private async getAccessToken(): Promise<string> {
    return getGoogleServiceAccountAccessToken(this.env, {
      scopes: FIREBASE_ADMIN_SCOPES,
      fetcher: this.customFetcher,
      nowSec: this.nowSec,
    });
  }

  private async authorizedFetch(url: string, init: RequestInit): Promise<Response> {
    const token = await this.getAccessToken();
    const headers = new Headers(init.headers);
    headers.set("Authorization", `Bearer ${token}`);
    headers.set("Accept", "application/json");
    if (init.body && !headers.has("Content-Type")) {
      headers.set("Content-Type", "application/json; charset=utf-8");
    }
    return invokeFetch(this.customFetcher, url, { ...init, headers });
  }

  async createAuthUser(input: CreateAuthUserInput): Promise<AuthUserRecord> {
    const payload: Record<string, unknown> = {
      email: input.email,
      password: input.password,
      displayName: input.displayName,
      emailVerified: input.emailVerified ?? true,
    };
    if (input.uid) payload.localId = input.uid;
    if (input.photoUrl) payload.photoUrl = input.photoUrl;

    const res = await this.authorizedFetch(`${this.identityToolkitBaseUrl}/accounts`, {
      method: "POST",
      body: JSON.stringify(payload),
    });

    if (!res.ok) {
      const text = await res.text().catch(() => "");
      if (text.includes("EMAIL_EXISTS") || text.includes("DUPLICATE_LOCAL_ID")) {
        const existing = await this.lookupAuthUserByEmail(input.email);
        if (existing) return existing;
      }
      throw new HttpError(502, "FIREBASE_AUTH_ADMIN_FAILED", `Create Auth user failed (${res.status}): ${text.slice(0, 220)}`);
    }

    const json = (await res.json()) as {
      localId?: string;
      email?: string;
      displayName?: string;
      photoUrl?: string;
    };
    const uid = json.localId?.trim() || input.uid || "";
    if (!uid) {
      throw new HttpError(502, "FIREBASE_AUTH_ADMIN_FAILED", "Firebase Auth createUser returned empty localId.");
    }
    return {
      uid,
      email: json.email ?? input.email,
      displayName: json.displayName ?? input.displayName,
      photoUrl: json.photoUrl ?? input.photoUrl,
    };
  }

  async lookupAuthUserByEmail(email: string): Promise<AuthUserRecord | null> {
    const res = await this.authorizedFetch(`${this.identityToolkitBaseUrl}/accounts:lookup`, {
      method: "POST",
      body: JSON.stringify({ email: [email] }),
    });
    if (!res.ok) {
      const text = await res.text().catch(() => "");
      throw new HttpError(502, "FIREBASE_AUTH_ADMIN_FAILED", `Lookup Auth user failed (${res.status}): ${text.slice(0, 200)}`);
    }
    const json = (await res.json()) as {
      users?: Array<{
        localId?: string;
        email?: string;
        displayName?: string;
        photoUrl?: string;
      }>;
    };
    const user = json.users?.[0];
    if (!user?.localId) return null;
    return {
      uid: user.localId,
      email: user.email ?? email,
      displayName: user.displayName,
      photoUrl: user.photoUrl,
    };
  }

  async deleteAuthUser(uid: string): Promise<void> {
    const res = await this.authorizedFetch(`${this.identityToolkitBaseUrl}/accounts:delete`, {
      method: "POST",
      body: JSON.stringify({ localId: uid }),
    });
    if (res.status === 404) return;
    if (!res.ok) {
      const text = await res.text().catch(() => "");
      if (text.includes("USER_NOT_FOUND")) return;
      throw new HttpError(502, "FIREBASE_AUTH_ADMIN_FAILED", `Delete Auth user failed (${res.status}): ${text.slice(0, 200)}`);
    }
  }
}

/**
 * Admin authorization requires a verified Firebase email and either the
 * ADMIN_EMAILS allowance or an admin_users grant in Cloudflare D1 (matched by
 * uid or email). No Firestore admin/moderator document is consulted.
 */
export async function verifyAdminRequest(
  request: Request,
  env: Env,
  deps: {
    fetcher?: typeof fetch;
    overrideKeyByKid?: (kid: string) => Promise<CryptoKey | null>;
    nowSec?: () => number;
  } = {}
): Promise<VerifiedFirebaseUser> {
  const token = extractBearerToken(request);
  const user = await verifyFirebaseIdToken(token, {
    projectId: env.FIREBASE_PROJECT_ID,
    nowSec: deps.nowSec?.(),
    fetcher: deps.fetcher,
    overrideKeyByKid: deps.overrideKeyByKid,
  });

  if (user.email && user.email.toLowerCase().endsWith(".kindred.invalid")) {
    throw new HttpError(403, "FORBIDDEN", "Test accounts cannot access admin operations.");
  }

  if (!user.emailVerified) {
    throw new HttpError(403, "FORBIDDEN", "A verified email address is required for admin access.");
  }

  const allowedEmails = getAdminEmailAllowlist(env);
  if (user.email && allowedEmails.has(user.email.toLowerCase())) {
    return user;
  }

  if (await hasD1AdminGrant(env, user)) {
    return user;
  }

  throw new HttpError(403, "FORBIDDEN", "Moderator or administrator privileges are required.");
}

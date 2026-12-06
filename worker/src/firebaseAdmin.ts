import { verifyFirebaseIdToken, extractBearerToken } from "./firebaseAuth.ts";
import { getGoogleServiceAccountAccessToken } from "./googleAuth.ts";
import { HttpError, invokeFetch } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

export const DEFAULT_FIRESTORE_DATABASE_ID = "ai-studio-android-kindred-f944b011-98ad-46e8-85f2-0ec16fe0da2b";
export const DEFAULT_ADMIN_EMAIL = "davidelvisaghamomwan@gmail.com";

export const FIREBASE_ADMIN_SCOPES = [
  "https://www.googleapis.com/auth/datastore",
  "https://www.googleapis.com/auth/identitytoolkit",
  "https://www.googleapis.com/auth/firebase",
];

export interface FirestoreDoubleMarker {
  __fsDouble: number;
}

export function fsDouble(value: number): FirestoreDoubleMarker {
  return { __fsDouble: value };
}

export interface FirestoreTimestampMarker {
  __fsTimestamp: string;
}

export function fsTimestamp(dateOrIso: Date | string | number): FirestoreTimestampMarker {
  const iso =
    dateOrIso instanceof Date
      ? dateOrIso.toISOString()
      : typeof dateOrIso === "number"
        ? new Date(dateOrIso).toISOString()
        : new Date(dateOrIso).toISOString();
  return { __fsTimestamp: iso };
}

export type FirestoreValue =
  | { nullValue: null }
  | { booleanValue: boolean }
  | { integerValue: string }
  | { doubleValue: number }
  | { timestampValue: string }
  | { stringValue: string }
  | { arrayValue: { values?: FirestoreValue[] } }
  | { mapValue: { fields?: Record<string, FirestoreValue> } };

export interface FirestoreDocument {
  id: string;
  path: string;
  data: Record<string, unknown>;
  createTime?: string;
  updateTime?: string;
}

export interface FirestoreWriteOp {
  type: "set" | "delete";
  path: string;
  data?: Record<string, unknown>;
}

export interface StructuredQueryFilter {
  field: string;
  op: "EQUAL" | "NOT_EQUAL" | "ARRAY_CONTAINS" | "GREATER_THAN" | "LESS_THAN" | "IN";
  value: unknown;
}

export interface StructuredQuerySpec {
  collectionId: string;
  parentPath?: string;
  allDescendants?: boolean;
  filters?: StructuredQueryFilter[];
  orderByField?: string;
  orderDirection?: "ASCENDING" | "DESCENDING";
  limit?: number;
}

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

export interface FirebaseAdminBackend {
  getDocument(path: string): Promise<FirestoreDocument | null>;
  setDocument(path: string, data: Record<string, unknown>): Promise<void>;
  patchDocument(path: string, data: Record<string, unknown>, fieldMask?: string[]): Promise<void>;
  deleteDocument(path: string): Promise<void>;
  listCollection(collectionPath: string, pageSize?: number): Promise<FirestoreDocument[]>;
  runQuery(spec: StructuredQuerySpec): Promise<FirestoreDocument[]>;
  commitWrites(ops: FirestoreWriteOp[]): Promise<void>;
  createAuthUser(input: CreateAuthUserInput): Promise<AuthUserRecord>;
  lookupAuthUserByEmail(email: string): Promise<AuthUserRecord | null>;
  deleteAuthUser(uid: string): Promise<void>;
}

export function isDoubleMarker(v: unknown): v is FirestoreDoubleMarker {
  return Boolean(v) && typeof v === "object" && "__fsDouble" in (v as Record<string, unknown>);
}

export function isTimestampMarker(v: unknown): v is FirestoreTimestampMarker {
  return Boolean(v) && typeof v === "object" && "__fsTimestamp" in (v as Record<string, unknown>);
}

export function encodeFirestoreValue(value: unknown): FirestoreValue {
  if (value === null || value === undefined) {
    return { nullValue: null };
  }
  if (isDoubleMarker(value)) {
    return { doubleValue: value.__fsDouble };
  }
  if (isTimestampMarker(value)) {
    return { timestampValue: value.__fsTimestamp };
  }
  if (value instanceof Date) {
    return { timestampValue: value.toISOString() };
  }
  if (typeof value === "boolean") {
    return { booleanValue: value };
  }
  if (typeof value === "number") {
    if (!Number.isFinite(value)) {
      return { doubleValue: 0 };
    }
    if (Number.isInteger(value)) {
      return { integerValue: String(value) };
    }
    return { doubleValue: value };
  }
  if (typeof value === "string") {
    return { stringValue: value };
  }
  if (Array.isArray(value)) {
    return {
      arrayValue: {
        values: value.map((item) => encodeFirestoreValue(item)),
      },
    };
  }
  if (typeof value === "object") {
    const fields: Record<string, FirestoreValue> = {};
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      if (v !== undefined) {
        fields[k] = encodeFirestoreValue(v);
      }
    }
    return { mapValue: { fields } };
  }
  return { stringValue: String(value) };
}

export function encodeFirestoreFields(data: Record<string, unknown>): Record<string, FirestoreValue> {
  const fields: Record<string, FirestoreValue> = {};
  for (const [k, v] of Object.entries(data)) {
    if (v !== undefined) {
      fields[k] = encodeFirestoreValue(v);
    }
  }
  return fields;
}

export function decodeFirestoreValue(val: FirestoreValue | undefined): unknown {
  if (!val) return null;
  if ("nullValue" in val) return null;
  if ("booleanValue" in val) return val.booleanValue;
  if ("integerValue" in val) {
    const parsed = Number.parseInt(val.integerValue, 10);
    return Number.isNaN(parsed) ? 0 : parsed;
  }
  if ("doubleValue" in val) return val.doubleValue;
  if ("timestampValue" in val) return val.timestampValue;
  if ("stringValue" in val) return val.stringValue;
  if ("arrayValue" in val) {
    return (val.arrayValue.values ?? []).map((item) => decodeFirestoreValue(item));
  }
  if ("mapValue" in val) {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(val.mapValue.fields ?? {})) {
      out[k] = decodeFirestoreValue(v);
    }
    return out;
  }
  return null;
}

export function decodeFirestoreFields(fields: Record<string, FirestoreValue> | undefined): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  if (!fields) return out;
  for (const [k, v] of Object.entries(fields)) {
    out[k] = decodeFirestoreValue(v);
  }
  return out;
}

export function resolveFirestoreDatabaseId(env: Env): string {
  return env.FIRESTORE_DATABASE_ID?.trim() || DEFAULT_FIRESTORE_DATABASE_ID;
}

function normalizeRelativeDocPath(path: string): string {
  return path.trim().replace(/^\/+/, "").replace(/\/+$/, "");
}

function docNamePrefix(projectId: string, databaseId: string): string {
  return `projects/${projectId}/databases/${databaseId}/documents`;
}

function parseRawRestDoc(
  raw: {
    name?: string;
    fields?: Record<string, FirestoreValue>;
    createTime?: string;
    updateTime?: string;
  },
  prefix: string
): FirestoreDocument {
  const fullName = raw.name ?? "";
  const relPath = fullName.startsWith(`${prefix}/`)
    ? fullName.slice(prefix.length + 1)
    : fullName.split("/documents/")[1] ?? fullName;
  const parts = relPath.split("/").filter(Boolean);
  return {
    id: parts[parts.length - 1] ?? "",
    path: relPath,
    data: decodeFirestoreFields(raw.fields),
    createTime: raw.createTime,
    updateTime: raw.updateTime,
  };
}

export class HttpFirebaseAdminBackend implements FirebaseAdminBackend {
  private readonly projectId: string;
  private readonly databaseId: string;
  private readonly env: Env;
  private readonly customFetcher?: typeof fetch;
  private readonly nowSec?: () => number;

  constructor(
    env: Env,
    options: { fetcher?: typeof fetch; nowSec?: () => number } = {}
  ) {
    this.env = env;
    this.projectId = env.FIREBASE_PROJECT_ID?.trim() ?? "";
    if (!this.projectId) {
      throw new HttpError(500, "SERVER_MISCONFIGURED", "FIREBASE_PROJECT_ID is not configured.");
    }
    this.databaseId = resolveFirestoreDatabaseId(env);
    this.customFetcher =
      options.fetcher && options.fetcher !== globalThis.fetch ? options.fetcher : undefined;
    this.nowSec = options.nowSec;
  }

  private get docPrefix(): string {
    return docNamePrefix(this.projectId, this.databaseId);
  }

  private get firestoreBaseUrl(): string {
    return `https://firestore.googleapis.com/v1/${this.docPrefix}`;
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

  async getDocument(path: string): Promise<FirestoreDocument | null> {
    const rel = normalizeRelativeDocPath(path);
    const url = `${this.firestoreBaseUrl}/${rel}`;
    const res = await this.authorizedFetch(url, { method: "GET" });
    if (res.status === 404) return null;
    if (!res.ok) {
      const err = await res.text().catch(() => "");
      throw new HttpError(502, "FIRESTORE_ERROR", `Firestore GET failed (${res.status}): ${err.slice(0, 200)}`);
    }
    const json = (await res.json()) as {
      name?: string;
      fields?: Record<string, FirestoreValue>;
      createTime?: string;
      updateTime?: string;
    };
    return parseRawRestDoc(json, this.docPrefix);
  }

  async setDocument(path: string, data: Record<string, unknown>): Promise<void> {
    const rel = normalizeRelativeDocPath(path);
    const url = `${this.firestoreBaseUrl}/${rel}`;
    const res = await this.authorizedFetch(url, {
      method: "PATCH",
      body: JSON.stringify({ fields: encodeFirestoreFields(data) }),
    });
    if (!res.ok) {
      const err = await res.text().catch(() => "");
      throw new HttpError(502, "FIRESTORE_ERROR", `Firestore SET failed (${res.status}): ${err.slice(0, 220)}`);
    }
  }

  async patchDocument(path: string, data: Record<string, unknown>, fieldMask?: string[]): Promise<void> {
    const rel = normalizeRelativeDocPath(path);
    const keys = fieldMask && fieldMask.length > 0 ? fieldMask : Object.keys(data);
    const qs = keys.map((k) => `updateMask.fieldPaths=${encodeURIComponent(k)}`).join("&");
    const url = `${this.firestoreBaseUrl}/${rel}${qs ? `?${qs}` : ""}`;
    const res = await this.authorizedFetch(url, {
      method: "PATCH",
      body: JSON.stringify({ fields: encodeFirestoreFields(data) }),
    });
    if (!res.ok) {
      const err = await res.text().catch(() => "");
      throw new HttpError(502, "FIRESTORE_ERROR", `Firestore PATCH failed (${res.status}): ${err.slice(0, 220)}`);
    }
  }

  async deleteDocument(path: string): Promise<void> {
    const rel = normalizeRelativeDocPath(path);
    const url = `${this.firestoreBaseUrl}/${rel}`;
    const res = await this.authorizedFetch(url, { method: "DELETE" });
    if (res.status === 404) return;
    if (!res.ok) {
      const err = await res.text().catch(() => "");
      throw new HttpError(502, "FIRESTORE_ERROR", `Firestore DELETE failed (${res.status}): ${err.slice(0, 200)}`);
    }
  }

  async listCollection(collectionPath: string, pageSize: number = 200): Promise<FirestoreDocument[]> {
    const rel = normalizeRelativeDocPath(collectionPath);
    const docs: FirestoreDocument[] = [];
    let pageToken = "";
    do {
      const tokenPart = pageToken ? `&pageToken=${encodeURIComponent(pageToken)}` : "";
      const url = `${this.firestoreBaseUrl}/${rel}?pageSize=${Math.min(Math.max(pageSize, 1), 300)}${tokenPart}`;
      const res = await this.authorizedFetch(url, { method: "GET" });
      if (res.status === 404) return docs;
      if (!res.ok) {
        const err = await res.text().catch(() => "");
        throw new HttpError(502, "FIRESTORE_ERROR", `Firestore LIST failed (${res.status}): ${err.slice(0, 200)}`);
      }
      const json = (await res.json()) as {
        documents?: Array<{
          name?: string;
          fields?: Record<string, FirestoreValue>;
          createTime?: string;
          updateTime?: string;
        }>;
        nextPageToken?: string;
      };
      for (const item of json.documents ?? []) {
        docs.push(parseRawRestDoc(item, this.docPrefix));
      }
      pageToken = json.nextPageToken ?? "";
    } while (pageToken);
    return docs;
  }

  async listCollectionPage(
    collectionPath: string,
    pageSize: number = 100,
    pageToken?: string
  ): Promise<{ documents: FirestoreDocument[]; nextPageToken?: string }> {
    const rel = normalizeRelativeDocPath(collectionPath);
    const params = new URLSearchParams({ pageSize: String(Math.min(Math.max(Math.floor(pageSize), 1), 300)) });
    if (pageToken) params.set("pageToken", pageToken);
    const url = `${this.firestoreBaseUrl}/${rel}?${params.toString()}`;
    const res = await this.authorizedFetch(url, { method: "GET" });
    if (res.status === 404) return { documents: [] };
    if (!res.ok) {
      const err = await res.text().catch(() => "");
      throw new HttpError(502, "FIRESTORE_ERROR", `Firestore LIST page failed (${res.status}): ${err.slice(0, 200)}`);
    }
    const json = (await res.json()) as {
      documents?: Array<{ name?: string; fields?: Record<string, FirestoreValue>; createTime?: string; updateTime?: string }>;
      nextPageToken?: string;
    };
    return {
      documents: (json.documents ?? []).map((item) => parseRawRestDoc(item, this.docPrefix)),
      nextPageToken: json.nextPageToken || undefined,
    };
  }

  async listCollectionIds(parentDocumentPath?: string, pageToken?: string): Promise<{ collectionIds: string[]; nextPageToken?: string }> {
    const parent = parentDocumentPath ? `/${normalizeRelativeDocPath(parentDocumentPath)}` : "";
    const params = new URLSearchParams({ pageSize: "1000" });
    if (pageToken) params.set("pageToken", pageToken);
    const url = `https://firestore.googleapis.com/v1/${this.docPrefix}${parent}:listCollectionIds?${params.toString()}`;
    const res = await this.authorizedFetch(url, {
      method: "POST",
      body: JSON.stringify({}),
    });
    if (res.status === 404) return { collectionIds: [] };
    if (!res.ok) {
      const err = await res.text().catch(() => "");
      throw new HttpError(502, "FIRESTORE_ERROR", `Firestore listCollectionIds failed (${res.status}): ${err.slice(0, 200)}`);
    }
    const json = (await res.json()) as { collectionIds?: string[]; nextPageToken?: string };
    return { collectionIds: json.collectionIds ?? [], nextPageToken: json.nextPageToken || undefined };
  }

  async runQuery(spec: StructuredQuerySpec): Promise<FirestoreDocument[]> {
    const parentSuffix = spec.parentPath ? `/${normalizeRelativeDocPath(spec.parentPath)}` : "";
    const url = `${this.firestoreBaseUrl}${parentSuffix}:runQuery`;

    const whereFilters = (spec.filters ?? []).map((f) => ({
      fieldFilter: {
        field: { fieldPath: f.field },
        op: f.op,
        value: encodeFirestoreValue(f.value),
      },
    }));

    const structuredQuery: Record<string, unknown> = {
      from: [
        {
          collectionId: spec.collectionId,
          ...(spec.allDescendants ? { allDescendants: true } : {}),
        },
      ],
    };

    if (whereFilters.length === 1) {
      structuredQuery.where = whereFilters[0];
    } else if (whereFilters.length > 1) {
      structuredQuery.where = {
        compositeFilter: {
          op: "AND",
          filters: whereFilters,
        },
      };
    }

    if (spec.orderByField) {
      structuredQuery.orderBy = [
        {
          field: { fieldPath: spec.orderByField },
          direction: spec.orderDirection ?? "DESCENDING",
        },
      ];
    }

    if (spec.limit && spec.limit > 0) {
      structuredQuery.limit = Math.floor(spec.limit);
    }

    const res = await this.authorizedFetch(url, {
      method: "POST",
      body: JSON.stringify({ structuredQuery }),
    });
    if (!res.ok) {
      const err = await res.text().catch(() => "");
      throw new HttpError(502, "FIRESTORE_QUERY_FAILED", `Firestore runQuery failed (${res.status}): ${err.slice(0, 220)}`);
    }

    const rows = (await res.json()) as Array<{
      document?: {
        name?: string;
        fields?: Record<string, FirestoreValue>;
        createTime?: string;
        updateTime?: string;
      };
    }>;

    const docs: FirestoreDocument[] = [];
    for (const row of rows) {
      if (row.document?.name) {
        docs.push(parseRawRestDoc(row.document, this.docPrefix));
      }
    }
    return docs;
  }

  async commitWrites(ops: FirestoreWriteOp[]): Promise<void> {
    if (ops.length === 0) return;
    const url = `https://firestore.googleapis.com/v1/${this.docPrefix}:commit`;
    const CHUNK = 400;
    for (let i = 0; i < ops.length; i += CHUNK) {
      const slice = ops.slice(i, i + CHUNK);
      const writes = slice.map((op) => {
        const name = `${this.docPrefix}/${normalizeRelativeDocPath(op.path)}`;
        if (op.type === "delete") {
          return { delete: name };
        }
        return {
          update: {
            name,
            fields: encodeFirestoreFields(op.data ?? {}),
          },
        };
      });
      const res = await this.authorizedFetch(url, {
        method: "POST",
        body: JSON.stringify({ writes }),
      });
      if (!res.ok) {
        const err = await res.text().catch(() => "");
        throw new HttpError(502, "FIRESTORE_COMMIT_FAILED", `Firestore commit failed (${res.status}): ${err.slice(0, 240)}`);
      }
    }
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

export function getAllowedAdminEmails(env: Env): Set<string> {
  const raw = env.ADMIN_EMAILS?.trim();
  const emails = raw
    ? raw.split(",").map((e) => e.trim().toLowerCase()).filter(Boolean)
    : [DEFAULT_ADMIN_EMAIL.toLowerCase()];
  return new Set(emails);
}

export async function hasAdminOrModeratorRecord(backend: FirebaseAdminBackend, uid: string): Promise<boolean> {
  // Firestore security rules treat moderators and admins as privileged staff.
  // Keep the Worker gate consistent with that policy during the D1 migration.
  const adminDoc = await backend.getDocument(`admins/${uid}`);
  if (adminDoc) return true;
  const moderatorDoc = await backend.getDocument(`moderators/${uid}`);
  return Boolean(moderatorDoc);
}

export async function verifyAdminRequest(
  request: Request,
  env: Env,
  backend: FirebaseAdminBackend,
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

  const allowedEmails = getAllowedAdminEmails(env);
  if (user.emailVerified && user.email && allowedEmails.has(user.email.toLowerCase())) {
    return user;
  }

  if (await hasAdminOrModeratorRecord(backend, user.uid)) {
    return user;
  }

  throw new HttpError(403, "FORBIDDEN", "Moderator or administrator privileges are required.");
}

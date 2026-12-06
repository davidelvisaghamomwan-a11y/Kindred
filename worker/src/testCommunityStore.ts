import { HttpError } from "./types.ts";
import type { D1DatabaseLike } from "./types.ts";

/**
 * D1-backed document store for admin Test Community tooling.
 *
 * Test Community data (fictional seeded accounts, generated posts/stories,
 * activity logs, deletion jobs and media registry) is stored as JSON documents
 * in Cloudflare D1. Real member data continues to live in the resource tables
 * created by migrations/0001_social_schema.sql; this store only backs the
 * admin-only Test Community generator, automation ticks and deletion jobs.
 *
 * No Firebase Firestore reads or writes are performed anywhere in this module.
 */

export interface CommunityDocument {
  id: string;
  path: string;
  data: Record<string, unknown>;
}

export interface CommunityWriteOp {
  type: "set" | "delete";
  path: string;
  data?: Record<string, unknown>;
}

export interface CommunityQueryFilter {
  field: string;
  op: "EQUAL" | "NOT_EQUAL" | "ARRAY_CONTAINS" | "GREATER_THAN" | "LESS_THAN" | "IN";
  value: unknown;
}

export interface CommunityQuerySpec {
  collectionId: string;
  parentPath?: string;
  allDescendants?: boolean;
  filters?: CommunityQueryFilter[];
  orderByField?: string;
  orderDirection?: "ASCENDING" | "DESCENDING";
  limit?: number;
}

export interface TestCommunityStore {
  getDocument(path: string): Promise<CommunityDocument | null>;
  setDocument(path: string, data: Record<string, unknown>): Promise<void>;
  patchDocument(path: string, data: Record<string, unknown>, fieldMask?: string[]): Promise<void>;
  deleteDocument(path: string): Promise<void>;
  listCollection(collectionPath: string, pageSize?: number): Promise<CommunityDocument[]>;
  runQuery(spec: CommunityQuerySpec): Promise<CommunityDocument[]>;
  commitWrites(ops: CommunityWriteOp[]): Promise<void>;
}

export function communityTimestamp(value: Date | string | number): string {
  return value instanceof Date
    ? value.toISOString()
    : typeof value === "number"
      ? new Date(value).toISOString()
      : new Date(value).toISOString();
}

/** Numbers are stored natively in D1 JSON documents. */
export function communityNumber(value: number): number {
  return value;
}

function normalizePath(path: string): string {
  return path.trim().replace(/^\/+/, "").replace(/\/+$/, "");
}

function docIdFromPath(path: string): string {
  const parts = path.split("/");
  return parts[parts.length - 1] ?? path;
}

function collectionFromPath(path: string): string {
  const parts = path.split("/");
  parts.pop();
  return parts.join("/");
}

function matchesFilter(doc: CommunityDocument, filter: CommunityQueryFilter): boolean {
  const actual = doc.data[filter.field];
  switch (filter.op) {
    case "EQUAL":
      return actual === filter.value;
    case "NOT_EQUAL":
      return actual !== filter.value;
    case "ARRAY_CONTAINS":
      return Array.isArray(actual) && actual.includes(filter.value);
    case "IN":
      return Array.isArray(filter.value) && filter.value.includes(actual);
    case "GREATER_THAN":
      return typeof actual === "number" && typeof filter.value === "number" && actual > filter.value;
    case "LESS_THAN":
      return typeof actual === "number" && typeof filter.value === "number" && actual < filter.value;
    default:
      return false;
  }
}

interface StoredDocRow {
  path: string;
  doc_id: string;
  data_json: string;
}

export class D1TestCommunityStore implements TestCommunityStore {
  private readonly db: D1DatabaseLike;

  constructor(db: D1DatabaseLike) {
    if (!db) {
      throw new HttpError(
        503,
        "D1_UNAVAILABLE",
        "Cloudflare D1 database binding 'DB' is required for Test Community storage."
      );
    }
    this.db = db;
  }

  private async readDoc(path: string): Promise<CommunityDocument | null> {
    const clean = normalizePath(path);
    const row = await this.db
      .prepare(`SELECT path, doc_id, data_json FROM test_community_documents WHERE path = ? LIMIT 1`)
      .bind(clean)
      .first<StoredDocRow>();
    if (!row) return null;
    return { id: row.doc_id, path: row.path, data: JSON.parse(row.data_json) as Record<string, unknown> };
  }

  private async writeDoc(path: string, data: Record<string, unknown>): Promise<void> {
    const clean = normalizePath(path);
    await this.db
      .prepare(
        `INSERT INTO test_community_documents (path, doc_id, collection, data_json, updated_at_ms)
         VALUES (?, ?, ?, ?, ?)
         ON CONFLICT(path) DO UPDATE SET
           doc_id = excluded.doc_id,
           collection = excluded.collection,
           data_json = excluded.data_json,
           updated_at_ms = excluded.updated_at_ms`
      )
      .bind(clean, docIdFromPath(clean), collectionFromPath(clean), JSON.stringify(data), Date.now())
      .run();
  }

  async getDocument(path: string): Promise<CommunityDocument | null> {
    return this.readDoc(path);
  }

  async setDocument(path: string, data: Record<string, unknown>): Promise<void> {
    await this.writeDoc(path, data);
  }

  async patchDocument(path: string, data: Record<string, unknown>, _fieldMask?: string[]): Promise<void> {
    const existing = await this.readDoc(path);
    await this.writeDoc(path, { ...(existing?.data ?? {}), ...data });
  }

  async deleteDocument(path: string): Promise<void> {
    const clean = normalizePath(path);
    await this.db.prepare(`DELETE FROM test_community_documents WHERE path = ?`).bind(clean).run();
  }

  async listCollection(collectionPath: string, pageSize: number = 200): Promise<CommunityDocument[]> {
    const clean = normalizePath(collectionPath);
    const rows = await this.db
      .prepare(
        `SELECT path, doc_id, data_json FROM test_community_documents
         WHERE collection = ?
         ORDER BY path
         LIMIT ?`
      )
      .bind(clean, Math.min(Math.max(pageSize, 1), 1000))
      .all<StoredDocRow>();
    return rows.results.map((row) => ({
      id: row.doc_id,
      path: row.path,
      data: JSON.parse(row.data_json) as Record<string, unknown>,
    }));
  }

  async runQuery(spec: CommunityQuerySpec): Promise<CommunityDocument[]> {
    const collectionPath = spec.parentPath
      ? `${normalizePath(spec.parentPath)}/${spec.collectionId}`
      : spec.collectionId;

    let docs: CommunityDocument[];
    if (spec.allDescendants) {
      const prefix = `${collectionPath}/`;
      const rows = await this.db
        .prepare(
          `SELECT path, doc_id, data_json FROM test_community_documents
           WHERE substr(path, 1, ?) = ?
           ORDER BY path`
        )
        .bind(prefix.length, prefix)
        .all<StoredDocRow>();
      docs = rows.results
        .filter((row) => {
          const parts = row.path.split("/");
          return parts.length >= 2 && parts[parts.length - 2] === spec.collectionId;
        })
        .map((row) => ({
          id: row.doc_id,
          path: row.path,
          data: JSON.parse(row.data_json) as Record<string, unknown>,
        }));
    } else {
      docs = await this.listCollection(collectionPath, 1000);
    }

    const filters = spec.filters ?? [];
    let matched = docs.filter((doc) => filters.every((filter) => matchesFilter(doc, filter)));

    if (spec.orderByField) {
      const field = spec.orderByField;
      const direction = spec.orderDirection === "ASCENDING" ? 1 : -1;
      matched = matched.sort((a, b) => {
        const av = a.data[field];
        const bv = b.data[field];
        if (av === bv) return 0;
        return (av === undefined || av === null ? -1 : bv === undefined || bv === null ? 1 : av < bv ? -1 : 1) * direction;
      });
    }

    if (spec.limit && spec.limit > 0 && matched.length > spec.limit) {
      return matched.slice(0, spec.limit);
    }
    return matched;
  }

  async commitWrites(ops: CommunityWriteOp[]): Promise<void> {
    if (ops.length === 0) return;
    const statements = ops.map((op) => {
      const clean = normalizePath(op.path);
      if (op.type === "delete") {
        return this.db.prepare(`DELETE FROM test_community_documents WHERE path = ?`).bind(clean);
      }
      return this.db
        .prepare(
          `INSERT INTO test_community_documents (path, doc_id, collection, data_json, updated_at_ms)
           VALUES (?, ?, ?, ?, ?)
           ON CONFLICT(path) DO UPDATE SET
             doc_id = excluded.doc_id,
             collection = excluded.collection,
             data_json = excluded.data_json,
             updated_at_ms = excluded.updated_at_ms`
        )
        .bind(
          clean,
          docIdFromPath(clean),
          collectionFromPath(clean),
          JSON.stringify(op.data ?? {}),
          Date.now()
        );
    });
    await this.db.batch(statements);
  }
}

import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { DatabaseSync } from "node:sqlite";
import type { D1DatabaseLike, D1ExecResultLike, D1PreparedStatementLike, D1ResultLike } from "../src/types.ts";

const MIGRATIONS_DIR = resolve(dirname(fileURLToPath(import.meta.url)), "../migrations");
const SCHEMA_SQL_PATHS = ["0001_social_schema.sql", "0002_test_community_documents.sql", "0003_admin_users.sql", "0004_story_engine.sql", "0005_engagement_repair.sql"].map((file) =>
  resolve(MIGRATIONS_DIR, file)
);

function toSqliteValues(values: unknown[]): unknown[] {
  return values.map((v) => {
    if (v === undefined) return null;
    if (typeof v === "boolean") return v ? 1 : 0;
    return v;
  });
}

class SqlitePreparedStatement implements D1PreparedStatementLike {
  readonly db: DatabaseSync;
  readonly query: string;
  readonly params: unknown[];

  constructor(db: DatabaseSync, query: string, params: unknown[] = []) {
    this.db = db;
    this.query = query;
    this.params = params;
  }

  bind(...values: unknown[]): D1PreparedStatementLike {
    return new SqlitePreparedStatement(this.db, this.query, toSqliteValues(values));
  }

  async first<T = Record<string, unknown>>(colName?: string): Promise<T | null> {
    const stmt = this.db.prepare(this.query);
    const row = stmt.get(...(this.params as never[])) as Record<string, unknown> | undefined;
    if (!row) return null;
    if (colName) return (row[colName] as T) ?? null;
    return row as T;
  }

  async all<T = Record<string, unknown>>(): Promise<D1ResultLike<T>> {
    const stmt = this.db.prepare(this.query);
    const rows = stmt.all(...(this.params as never[])) as T[];
    return { results: rows, success: true, meta: { rows_read: rows.length } };
  }

  async raw<T = unknown[]>(): Promise<T[]> {
    const stmt = this.db.prepare(this.query);
    const rows = stmt.all(...(this.params as never[])) as Record<string, unknown>[];
    return rows.map((r) => Object.values(r)) as T[];
  }

  async run<T = Record<string, unknown>>(): Promise<D1ResultLike<T>> {
    const stmt = this.db.prepare(this.query);
    const info = stmt.run(...(this.params as never[]));
    return {
      results: [],
      success: true,
      meta: {
        changes: Number(info.changes ?? 0),
        last_row_id: Number(info.lastInsertRowid ?? 0),
      },
    };
  }
}

export class SqliteD1Database implements D1DatabaseLike {
  readonly sqlite: DatabaseSync;

  constructor() {
    this.sqlite = new DatabaseSync(":memory:");
    for (const schemaPath of SCHEMA_SQL_PATHS) {
      this.sqlite.exec(readFileSync(schemaPath, "utf8"));
    }
  }

  prepare(query: string): D1PreparedStatementLike {
    return new SqlitePreparedStatement(this.sqlite, query);
  }

  async batch<T = Record<string, unknown>>(statements: D1PreparedStatementLike[]): Promise<D1ResultLike<T>[]> {
    const results: D1ResultLike<T>[] = [];
    this.sqlite.exec("BEGIN");
    try {
      for (const stmt of statements) {
        results.push(await stmt.run<T>());
      }
      this.sqlite.exec("COMMIT");
      return results;
    } catch (err) {
      this.sqlite.exec("ROLLBACK");
      throw err;
    }
  }

  async exec(query: string): Promise<D1ExecResultLike> {
    this.sqlite.exec(query);
    return { count: 1, duration: 0 };
  }
}

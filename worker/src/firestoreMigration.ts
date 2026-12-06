import { HttpFirebaseAdminBackend, resolveFirestoreDatabaseId } from "./firebaseAdmin.ts";
import type { FirestoreDocument } from "./firebaseAdmin.ts";
import { HttpError } from "./types.ts";
import type { Env } from "./types.ts";

const MIGRATION_KEY = "firestore-full-export-v1";
const PAGE_SIZE = 25;

type MigrationState = {
  migration_key: string;
  source_project_id: string;
  source_database_id: string;
  status: string;
  documents_archived: number;
  collections_scanned: number;
  last_error: string | null;
  started_at: string | null;
  updated_at: string;
};
type QueueRow = { collection_path: string; status: string; next_page_token: string | null; documents_seen: number };

function response(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" },
  });
}
function parentDocumentPath(collectionPath: string): string | null {
  const parts = collectionPath.split("/").filter(Boolean);
  return parts.length > 1 ? parts.slice(0, -1).join("/") : null;
}
function collectionPathFor(doc: FirestoreDocument, collectionId: string): string {
  return `${doc.path}/${collectionId}`;
}

export async function handleFirestoreMigrationRequest(
  request: Request,
  env: Env,
  backend: HttpFirebaseAdminBackend
): Promise<Response> {
  if (!env.DB) throw new HttpError(503, "D1_NOT_CONFIGURED", "D1 database binding DB is not available.");
  const method = request.method.toUpperCase();
  const url = new URL(request.url);
  const now = new Date().toISOString();
  const dbId = resolveFirestoreDatabaseId(env);
  const projectId = env.FIREBASE_PROJECT_ID.trim();

  if (method === "GET" && url.pathname === "/admin/firestore-migration/status") {
    const state = await env.DB.prepare("SELECT * FROM firestore_migration_state WHERE migration_key=?")
      .bind(MIGRATION_KEY).first<MigrationState>();
    const queue = await env.DB.prepare("SELECT status, COUNT(*) AS count FROM firestore_migration_queue GROUP BY status")
      .all<{ status: string; count: number }>();
    const archive = await env.DB.prepare("SELECT COUNT(*) AS count FROM firestore_document_archive")
      .first<{ count: number }>();
    return response({
      ok: true,
      migration: state ?? null,
      queue: queue.results ?? [],
      archivedDocuments: archive?.count ?? 0,
      firebaseAuth: "UNCHANGED",
      firestoreSource: "READ_ONLY",
    });
  }

  if (method === "POST" && url.pathname === "/admin/firestore-migration/start") {
    const existing = await env.DB.prepare("SELECT * FROM firestore_migration_state WHERE migration_key=?")
      .bind(MIGRATION_KEY).first<MigrationState>();
    if (existing && existing.status !== "STARTING" && existing.status !== "ERROR") {
      return response({ ok: true, alreadyStarted: true, migration: existing });
    }
    if (existing) {
      await env.DB.prepare("UPDATE firestore_migration_state SET status='STARTING',last_error=NULL,updated_at=? WHERE migration_key=?")
        .bind(now, MIGRATION_KEY).run();
    } else {
      await env.DB.prepare("INSERT INTO firestore_migration_state (migration_key,source_project_id,source_database_id,status,documents_archived,collections_scanned,started_at,updated_at) VALUES (?,?,?,'STARTING',0,0,?,?)")
        .bind(MIGRATION_KEY, projectId, dbId, now, now).run();
    }
    let root: { collectionIds: string[]; nextPageToken?: string };
    try {
      root = await backend.listCollectionIds();
      if (root.nextPageToken) {
        throw new HttpError(503, "TOO_MANY_ROOT_COLLECTIONS", "Root collection discovery exceeded one page.");
      }
    } catch (error) {
      const message = error instanceof Error ? error.message : "Firestore root collection discovery failed.";
      await env.DB.prepare("UPDATE firestore_migration_state SET status='ERROR',last_error=?,updated_at=? WHERE migration_key=?")
        .bind(message.slice(0, 1000), now, MIGRATION_KEY).run();
      throw error;
    }
    const statements = [
      ...root.collectionIds.map((id) => env.DB!.prepare("INSERT OR IGNORE INTO firestore_migration_queue (collection_path,parent_document_path,status,discovered_at) VALUES (?,NULL,'PENDING',?)").bind(id, now)),
      env.DB.prepare("UPDATE firestore_migration_state SET status='RUNNING',last_error=NULL,updated_at=? WHERE migration_key=?")
        .bind(now, MIGRATION_KEY),
    ];
    await env.DB.batch(statements);
    return response({ ok: true, started: true, rootCollectionsQueued: root.collectionIds.length, firebaseAuth: "UNCHANGED" }, 202);
  }

  if (method === "POST" && url.pathname === "/admin/firestore-migration/continue") {
    const state = await env.DB.prepare("SELECT * FROM firestore_migration_state WHERE migration_key=?")
      .bind(MIGRATION_KEY).first<MigrationState>();
    if (!state) throw new HttpError(409, "MIGRATION_NOT_STARTED", "Start the Firestore archive before continuing.");
    if (state.source_project_id !== projectId || state.source_database_id !== dbId) {
      throw new HttpError(409, "MIGRATION_SOURCE_CHANGED", "Firebase source project/database differs from the migration checkpoint.");
    }
    if (state.status === "DONE") return response({ ok: true, complete: true, migration: state });
    const queue = await env.DB.prepare("SELECT * FROM firestore_migration_queue WHERE status IN ('PENDING','RUNNING') ORDER BY discovered_at, collection_path LIMIT 1")
      .first<QueueRow>();
    if (!queue) {
      await env.DB.prepare("UPDATE firestore_migration_state SET status='DONE',documents_archived=(SELECT COUNT(*) FROM firestore_document_archive),updated_at=?,last_error=NULL WHERE migration_key=?")
        .bind(now, MIGRATION_KEY).run();
      const finalState = await env.DB.prepare("SELECT * FROM firestore_migration_state WHERE migration_key=?")
        .bind(MIGRATION_KEY).first<MigrationState>();
      return response({ ok: true, complete: true, migration: finalState });
    }

    const page = await backend.listCollectionPage(queue.collection_path, PAGE_SIZE, queue.next_page_token ?? undefined);
    const childCollections: Array<{ path: string; parent: string }> = [];
    for (const doc of page.documents) {
      const discovered = await backend.listCollectionIds(doc.path);
      if (discovered.nextPageToken) {
        throw new HttpError(503, "SUBCOLLECTION_PAGE_LIMIT", `Subcollection discovery for ${doc.path} exceeded one page; no checkpoint was advanced.`);
      }
      for (const id of discovered.collectionIds) childCollections.push({ path: collectionPathFor(doc, id), parent: doc.path });
    }

    const statements = page.documents.map((doc) =>
      env.DB!.prepare("INSERT INTO firestore_document_archive (document_path,collection_path,document_id,parent_document_path,fields_json,firestore_create_time,firestore_update_time,archived_at) VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(document_path) DO UPDATE SET collection_path=excluded.collection_path,document_id=excluded.document_id,parent_document_path=excluded.parent_document_path,fields_json=excluded.fields_json,firestore_create_time=excluded.firestore_create_time,firestore_update_time=excluded.firestore_update_time,archived_at=excluded.archived_at")
        .bind(doc.path, queue.collection_path, doc.id, parentDocumentPath(queue.collection_path), JSON.stringify(doc.data), doc.createTime ?? null, doc.updateTime ?? null, now)
    );
    for (const child of childCollections) {
      statements.push(env.DB.prepare("INSERT OR IGNORE INTO firestore_migration_queue (collection_path,parent_document_path,status,discovered_at) VALUES (?,?, 'PENDING',?)")
        .bind(child.path, child.parent, now));
    }
    const pageDone = !page.nextPageToken;
    statements.push(
      env.DB.prepare("UPDATE firestore_migration_queue SET status=?,next_page_token=?,documents_seen=documents_seen+? WHERE collection_path=?")
        .bind(pageDone ? "DONE" : "RUNNING", page.nextPageToken ?? null, page.documents.length, queue.collection_path),
      env.DB.prepare("UPDATE firestore_migration_state SET documents_archived=(SELECT COUNT(*) FROM firestore_document_archive),collections_scanned=collections_scanned+?,updated_at=?,last_error=NULL WHERE migration_key=?")
        .bind(page.documents.length, pageDone ? 1 : 0, now, MIGRATION_KEY)
    );
    await env.DB.batch(statements);

    const counts = await env.DB.prepare("SELECT status,COUNT(*) AS count FROM firestore_migration_queue GROUP BY status")
      .all<{ status: string; count: number }>();
    const updated = await env.DB.prepare("SELECT * FROM firestore_migration_state WHERE migration_key=?")
      .bind(MIGRATION_KEY).first<MigrationState>();
    return response({
      ok: true,
      complete: false,
      collection: queue.collection_path,
      documentsThisBatch: page.documents.length,
      childCollectionsDiscovered: childCollections.length,
      collectionPageComplete: pageDone,
      queue: counts.results ?? [],
      migration: updated,
    }, 200);
  }

  throw new HttpError(404, "NOT_FOUND", "Firestore migration route not found.");
}

/**
 * Cloudflare Cron uses the same bounded, idempotent batch handler as the admin
 * endpoint. The cron starts the read-only archive on first run, then advances
 * one page per minute without requiring an interactive Firebase ID token.
 */
export async function runScheduledFirestoreMigrationBatch(
  env: Env,
  backend: HttpFirebaseAdminBackend
): Promise<unknown> {
  const internalUrl = "https://kindred-internal.invalid/admin/firestore-migration";
  try {
    const statusResponse = await handleFirestoreMigrationRequest(
      new Request(`${internalUrl}/status`, { method: "GET" }), env, backend
    );
    const status = await statusResponse.json() as { migration?: MigrationState | null };
    if (!status.migration || status.migration.status === "STARTING" || status.migration.status === "ERROR") {
      const startResponse = await handleFirestoreMigrationRequest(
        new Request(`${internalUrl}/start`, { method: "POST" }), env, backend
      );
      if (!startResponse.ok) throw new HttpError(502, "FIRESTORE_MIGRATION_START_FAILED", "Scheduled Firestore archive could not initialize.");
    }
    const continueResponse = await handleFirestoreMigrationRequest(
      new Request(`${internalUrl}/continue`, { method: "POST" }), env, backend
    );
    if (!continueResponse.ok) {
      const body = await continueResponse.text().catch(() => "");
      throw new HttpError(502, "FIRESTORE_MIGRATION_BATCH_FAILED", body.slice(0, 300));
    }
    return await continueResponse.json();
  } catch (error) {
    const message = error instanceof Error ? error.message : "Scheduled Firestore archive failed.";
    await env.DB?.prepare(
      "UPDATE firestore_migration_state SET status='ERROR',last_error=?,updated_at=? WHERE migration_key=?"
    ).bind(message.slice(0, 1000), new Date().toISOString(), MIGRATION_KEY).run().catch(() => undefined);
    throw error;
  }
}

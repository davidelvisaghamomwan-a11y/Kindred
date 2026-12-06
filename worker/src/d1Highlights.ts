import {
  asCleanString,
  jsonOk,
  readJsonObject,
  requireDb,
  requireValidId,
  validateR2StoragePathOwnedOrEmpty,
  validateSafeMediaUrlOrEmpty,
} from "./d1Utils.ts";
import { isAdminUser } from "./adminRoles.ts";
import { HttpError } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

export async function handleHighlightRoutes(
  request: Request,
  env: Env,
  user: VerifiedFirebaseUser,
  path: string,
  method: string,
  nowMs: number
): Promise<Response | null> {
  const db = requireDb(env);

  if (path === "/api/v1/highlights" && method === "POST") {
    const body = await readJsonObject(request);
    const id = requireValidId(asCleanString(body.id, 128) || `hl_${crypto.randomUUID()}`, "highlightId");
    const title = asCleanString(body.title, 80) || "Highlights";
    const coverUrl = validateSafeMediaUrlOrEmpty(body.coverUrl, "coverUrl");
    const coverStoragePath = validateR2StoragePathOwnedOrEmpty(body.coverStoragePath, user.uid, "coverStoragePath");
    const items = Array.isArray(body.items) ? body.items.slice(0, 50) : [];

    await db
      .prepare(
        `INSERT INTO story_highlights (id, user_id, title, cover_url, cover_storage_path, items_json, created_at_ms)
         VALUES (?, ?, ?, ?, ?, ?, ?)`
      )
      .bind(id, user.uid, title, coverUrl, coverStoragePath, JSON.stringify(items), nowMs)
      .run();

    return jsonOk({
      ok: true,
      highlight: {
        id,
        userId: user.uid,
        title,
        coverUrl,
        coverStoragePath,
        items,
        createdAtMs: nowMs,
      },
    }, 201);
  }

  if (path.startsWith("/api/v1/highlights/") && method === "GET") {
    const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/highlights/".length)), "userId");
    const rows = await db
      .prepare(`SELECT * FROM story_highlights WHERE user_id = ? ORDER BY created_at_ms DESC LIMIT 50`)
      .bind(targetUid)
      .all<Record<string, unknown>>();

    const highlights = rows.results.map((r) => {
      let items: unknown[] = [];
      if (typeof r.items_json === "string" && r.items_json.trim()) {
        try {
          const parsed = JSON.parse(r.items_json);
          if (Array.isArray(parsed)) items = parsed;
        } catch {
          items = [];
        }
      }
      return {
        id: String(r.id ?? ""),
        userId: String(r.user_id ?? ""),
        title: String(r.title ?? ""),
        coverUrl: String(r.cover_url ?? ""),
        coverStoragePath: String(r.cover_storage_path ?? ""),
        items,
        createdAtMs: Number(r.created_at_ms ?? 0),
      };
    });

    return jsonOk({ ok: true, highlights });
  }

  if (path.startsWith("/api/v1/highlights/") && method === "DELETE") {
    const highlightId = requireValidId(decodeURIComponent(path.slice("/api/v1/highlights/".length)), "highlightId");
    const existing = await db.prepare(`SELECT user_id FROM story_highlights WHERE id = ? LIMIT 1`).bind(highlightId).first<{ user_id: string }>();
    if (!existing) throw new HttpError(404, "NOT_FOUND", "Story highlight not found.");
    if (existing.user_id !== user.uid && !(await isAdminUser(env, user))) {
      throw new HttpError(403, "FORBIDDEN", "Only the owner or a moderator can delete this highlight.");
    }
    await db.prepare(`DELETE FROM story_highlights WHERE id = ?`).bind(highlightId).run();
    return jsonOk({ ok: true, deleted: true, highlightId });
  }

  return null;
}

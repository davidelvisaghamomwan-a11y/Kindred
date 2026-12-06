import {
  asCleanString,
  asOptionalInt,
  getBlockedUidSet,
  jsonOk,
  parseJsonStringArray,
  readJsonObject,
  requireDb,
  requireValidId,
  validateR2StoragePathOwnedOrEmpty,
  validateSafeMediaUrlOrEmpty,
} from "./d1Utils.ts";
import { isAdminUser } from "./adminRoles.ts";
import { HttpError } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

function parseOverlayArray(raw: unknown): unknown[] {
  if (typeof raw !== "string" || !raw.trim()) return [];
  try {
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

function mapStoryRow(
  row: Record<string, unknown>,
  viewerUids: string[],
  likeUids: string[],
  commentCount: number
): Record<string, unknown> {
  // overlays_json is the canonical field; stickers_json keeps stories created
  // before migration 0004 renderable on deployments where it is not applied.
  const overlays = parseOverlayArray(row.overlays_json);
  const stickers = overlays.length > 0 ? overlays : parseOverlayArray(row.stickers_json);
  return {
    id: String(row.id ?? ""),
    userId: String(row.user_id ?? ""),
    authorName: String(row.author_name ?? ""),
    authorPhotoUrl: String(row.author_photo_url ?? ""),
    authorVerified: Boolean(row.author_verified),
    mediaType: String(row.media_type ?? "PHOTO"),
    mediaUrl: String(row.media_url ?? ""),
    mediaStoragePath: String(row.media_storage_path ?? ""),
    thumbnailUrl: String(row.thumbnail_url ?? ""),
    caption: String(row.caption ?? ""),
    overlays,
    stickers: overlays.length > 0 ? overlays : stickers,
    durationMs: Number(row.duration_ms ?? 0),
    viewerUids,
    likedByUids: likeUids,
    likeCount: likeUids.length,
    commentCount,
    createdAtMs: Number(row.created_at_ms ?? 0),
    expiresAtMs: Number(row.expires_at_ms ?? 0),
  };
}

export async function handleStoryRoutes(
  request: Request,
  env: Env,
  user: VerifiedFirebaseUser,
  path: string,
  method: string,
  nowMs: number
): Promise<Response | null> {
  const db = requireDb(env);

  // Active stories list (not expired)
  if (path === "/api/v1/stories" && method === "GET") {
    const blocked = await getBlockedUidSet(db, user.uid);
    const storyRows = await db
      .prepare(`SELECT * FROM stories WHERE expires_at_ms > ? ORDER BY created_at_ms DESC LIMIT 150`)
      .bind(nowMs)
      .all<Record<string, unknown>>();

    const storyIds = storyRows.results.map((r) => String(r.id ?? "")).filter(Boolean);
    const viewersMap = new Map<string, string[]>();
    const likesMap = new Map<string, string[]>();
    const commentCountMap = new Map<string, number>();

    if (storyIds.length > 0) {
      const viewsRows = await db
        .prepare(`SELECT story_id, viewer_uid FROM story_views`)
        .all<{ story_id: string; viewer_uid: string }>();
      for (const v of viewsRows.results) {
        const list = viewersMap.get(v.story_id) ?? [];
        list.push(v.viewer_uid);
        viewersMap.set(v.story_id, list);
      }

      const likeRows = await db
        .prepare(`SELECT story_id, user_id FROM story_likes`)
        .all<{ story_id: string; user_id: string }>();
      for (const l of likeRows.results) {
        const list = likesMap.get(l.story_id) ?? [];
        list.push(l.user_id);
        likesMap.set(l.story_id, list);
      }

      const cRows = await db
        .prepare(`SELECT story_id, COUNT(*) AS cnt FROM story_comments GROUP BY story_id`)
        .all<{ story_id: string; cnt: number }>();
      for (const c of cRows.results) {
        commentCountMap.set(c.story_id, Number(c.cnt ?? 0));
      }
    }

    const stories = storyRows.results
      .filter((r) => !blocked.has(String(r.user_id ?? "")))
      .map((r) => {
        const sid = String(r.id ?? "");
        const allViewers = viewersMap.get(sid) ?? [];
        const isOwner = String(r.user_id ?? "") === user.uid;
        // Only the author may enumerate viewers. Everyone else receives their
        // own viewed bit, which is all the tray needs to render seen/unseen.
        const visibleViewers = isOwner
          ? allViewers
          : allViewers.includes(user.uid)
            ? [user.uid]
            : [];
        return mapStoryRow(
          r,
          visibleViewers,
          likesMap.get(sid) ?? [],
          commentCountMap.get(sid) ?? 0
        );
      });

    return jsonOk({ ok: true, stories });
  }

  // Private story archive. Expired stories stay here for their author and are
  // never deleted just because the 24-hour active window ended.
  if (path.startsWith("/api/v1/stories/archive/") && method === "GET") {
    const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/stories/archive/".length)), "userId");
    if (targetUid !== user.uid && !(await isAdminUser(env, user))) {
      throw new HttpError(403, "FORBIDDEN", "Only the story author can open this private archive.");
    }
    const rows = await db
      .prepare(`SELECT * FROM stories WHERE user_id = ? ORDER BY created_at_ms DESC LIMIT 100`)
      .bind(targetUid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      stories: rows.results.map((r) => mapStoryRow(r, [], [], 0)),
    });
  }

  // Expired stories are hidden from the active feed by the expires_at_ms
  // predicate above, but retained for the author's private archive. This
  // endpoint is intentionally non-destructive for backward compatibility with
  // older clients that called it after startup.
  if (path === "/api/v1/stories/purge-expired" && method === "POST") {
    const expired = await db
      .prepare(`SELECT COUNT(*) AS count FROM stories WHERE expires_at_ms <= ?`)
      .bind(nowMs)
      .first<{ count: number }>();
    return jsonOk({
      ok: true,
      purgedCount: 0,
      archivedCount: Number(expired?.count ?? 0),
      retained: true,
    });
  }

  // Create story
  if (path === "/api/v1/stories" && method === "POST") {
    const body = await readJsonObject(request);
    const storyId = requireValidId(asCleanString(body.id, 128) || `story_${crypto.randomUUID()}`, "storyId");
    const mediaType = (asCleanString(body.mediaType, 24) || "PHOTO").toUpperCase();
    if (mediaType !== "PHOTO" && mediaType !== "VIDEO") {
      throw new HttpError(400, "INVALID_MEDIA_TYPE", "Story mediaType must be PHOTO or VIDEO.");
    }
    const durationMs = Math.max(0, asOptionalInt(body.durationMs, 0));
    if (mediaType === "VIDEO" && durationMs > 15_000) {
      throw new HttpError(400, "VIDEO_TOO_LONG", "Story videos must be 15 seconds or shorter.");
    }
    const mediaUrl = validateSafeMediaUrlOrEmpty(body.mediaUrl, "mediaUrl");
    const mediaStoragePath = validateR2StoragePathOwnedOrEmpty(body.mediaStoragePath, user.uid, "mediaStoragePath");
    const thumbnailUrl = validateSafeMediaUrlOrEmpty(body.thumbnailUrl, "thumbnailUrl");
    if (!mediaUrl && !mediaStoragePath) {
      throw new HttpError(400, "MISSING_MEDIA", "Story requires an R2 mediaUrl or mediaStoragePath.");
    }
    const overlaysJson = Array.isArray(body.overlays)
      ? JSON.stringify(body.overlays.slice(0, 50))
      : Array.isArray(body.stickers)
        ? JSON.stringify(body.stickers.slice(0, 20))
        : "[]";
    // Expiration is server-owned: a client cannot extend a story beyond 24h
    // by supplying a different timestamp.
    const expiresAtMs = nowMs + 24 * 60 * 60 * 1000;

    const profileRow = await db
      .prepare(`SELECT display_name, profile_photos_json, is_verified FROM profiles WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();
    const photos = profileRow ? parseJsonStringArray(profileRow.profile_photos_json) : [];

    // Migration 0004 adds overlays_json. Deployments that have not applied it
    // yet still accept stories by storing the same JSON in stickers_json.
    const tableInfo = await db.prepare(`PRAGMA table_info(stories)`).all<{ name?: string }>();
    const hasOverlaysColumn = tableInfo.results.some((column) => column.name === "overlays_json");
    const storyValues: Array<string | number> = [
      storyId,
      user.uid,
      asCleanString(body.authorName, 80) || String(profileRow?.display_name ?? "") || "Kindred Member",
      validateSafeMediaUrlOrEmpty(body.authorPhotoUrl, "authorPhotoUrl") || photos[0] || "",
      Number(profileRow?.is_verified ?? 0),
      mediaType,
      mediaUrl,
      mediaStoragePath,
      thumbnailUrl,
      asCleanString(body.caption, 1000),
      overlaysJson,
      durationMs,
      nowMs,
      expiresAtMs,
    ];

    if (hasOverlaysColumn) {
      await db
        .prepare(
          `INSERT INTO stories (
            id, user_id, author_name, author_photo_url, author_verified, media_type,
            media_url, media_storage_path, thumbnail_url, caption, stickers_json, overlays_json,
            duration_ms, created_at_ms, expires_at_ms
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
        )
        .bind(...storyValues.slice(0, 11), overlaysJson, ...storyValues.slice(11))
        .run();
    } else {
      await db
        .prepare(
          `INSERT INTO stories (
            id, user_id, author_name, author_photo_url, author_verified, media_type,
            media_url, media_storage_path, thumbnail_url, caption, stickers_json,
            duration_ms, created_at_ms, expires_at_ms
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
        )
        .bind(...storyValues)
        .run();
    }

    const inserted = await db.prepare(`SELECT * FROM stories WHERE id = ? LIMIT 1`).bind(storyId).first<Record<string, unknown>>();
    return jsonOk({ ok: true, story: inserted ? mapStoryRow(inserted, [], [], 0) : null }, 201);
  }

  // Story actions: /api/v1/stories/:id[/view|/like|/comments]
  if (path.startsWith("/api/v1/stories/")) {
    const rest = path.slice("/api/v1/stories/".length);
    const parts = rest.split("/");
    const storyId = requireValidId(decodeURIComponent(parts[0] ?? ""), "storyId");
    const sub = parts[1] ?? "";

    if (!sub && method === "DELETE") {
      const existing = await db.prepare(`SELECT user_id FROM stories WHERE id = ? LIMIT 1`).bind(storyId).first<{ user_id: string }>();
      if (!existing) throw new HttpError(404, "NOT_FOUND", "Story not found.");
      if (existing.user_id !== user.uid && !(await isAdminUser(env, user))) {
        throw new HttpError(403, "FORBIDDEN", "Only the story author or a moderator can delete this story.");
      }
      await db.batch([
        db.prepare(`DELETE FROM stories WHERE id = ?`).bind(storyId),
        db.prepare(`DELETE FROM story_views WHERE story_id = ?`).bind(storyId),
        db.prepare(`DELETE FROM story_likes WHERE story_id = ?`).bind(storyId),
        db.prepare(`DELETE FROM story_comments WHERE story_id = ?`).bind(storyId),
      ]);
      return jsonOk({ ok: true, deleted: true, storyId });
    }

    if (sub === "view" && method === "POST") {
      await db
        .prepare(`INSERT OR IGNORE INTO story_views (id, story_id, viewer_uid, viewed_at_ms) VALUES (?, ?, ?, ?)`)
        .bind(`${storyId}_${user.uid}`, storyId, user.uid, nowMs)
        .run();
      const owner = await db
        .prepare(`SELECT user_id FROM stories WHERE id = ? LIMIT 1`)
        .bind(storyId)
        .first<{ user_id: string }>();
      if (!owner) throw new HttpError(404, "NOT_FOUND", "Story not found.");
      const views = await db
        .prepare(`SELECT viewer_uid, viewed_at_ms FROM story_views WHERE story_id = ? ORDER BY viewed_at_ms DESC`)
        .bind(storyId)
        .all<{ viewer_uid: string; viewed_at_ms: number }>();
      return jsonOk({
        ok: true,
        storyId,
        viewed: true,
        viewerUids: owner.user_id === user.uid
          ? views.results.map((v) => v.viewer_uid)
          : [],
      });
    }

    if (sub === "like" && method === "POST") {
      const likeId = `${storyId}_${user.uid}`;
      const existing = await db.prepare(`SELECT 1 AS ok FROM story_likes WHERE id = ? LIMIT 1`).bind(likeId).first();
      if (existing) {
        await db.prepare(`DELETE FROM story_likes WHERE id = ?`).bind(likeId).run();
        return jsonOk({ ok: true, liked: false, storyId });
      }
      await db
        .prepare(`INSERT INTO story_likes (id, story_id, user_id, created_at_ms) VALUES (?, ?, ?, ?)`)
        .bind(likeId, storyId, user.uid, nowMs)
        .run();
      return jsonOk({ ok: true, liked: true, storyId });
    }

    if (sub === "comments") {
      if (method === "GET") {
        const rows = await db
          .prepare(`SELECT * FROM story_comments WHERE story_id = ? ORDER BY created_at_ms ASC LIMIT 200`)
          .bind(storyId)
          .all<Record<string, unknown>>();
        return jsonOk({
          ok: true,
          comments: rows.results.map((r) => ({
            id: String(r.id ?? ""),
            storyId: String(r.story_id ?? storyId),
            userId: String(r.user_id ?? ""),
            authorName: String(r.author_name ?? ""),
            authorPhotoUrl: String(r.author_photo_url ?? ""),
            text: String(r.text ?? ""),
            createdAtMs: Number(r.created_at_ms ?? 0),
          })),
        });
      }

      if (method === "POST") {
        const body = await readJsonObject(request);
        const text = asCleanString(body.text, 500);
        if (!text) throw new HttpError(400, "EMPTY_COMMENT", "Story comment cannot be empty.");
        const commentId = requireValidId(asCleanString(body.id, 128) || `scmt_${crypto.randomUUID()}`, "commentId");
        const profileRow = await db
          .prepare(`SELECT display_name, profile_photos_json FROM profiles WHERE user_id = ? LIMIT 1`)
          .bind(user.uid)
          .first<Record<string, unknown>>();
        const photos = profileRow ? parseJsonStringArray(profileRow.profile_photos_json) : [];
        await db
          .prepare(
            `INSERT INTO story_comments (id, story_id, user_id, author_name, author_photo_url, text, created_at_ms)
             VALUES (?, ?, ?, ?, ?, ?, ?)`
          )
          .bind(
            commentId,
            storyId,
            user.uid,
            asCleanString(body.authorName, 80) || String(profileRow?.display_name ?? "") || "Kindred Member",
            photos[0] || "",
            text,
            nowMs
          )
          .run();
        return jsonOk({
          ok: true,
          comment: {
            id: commentId,
            storyId,
            userId: user.uid,
            authorName: asCleanString(body.authorName, 80) || String(profileRow?.display_name ?? "") || "Kindred Member",
            authorPhotoUrl: photos[0] || "",
            text,
            createdAtMs: nowMs,
          },
        }, 201);
      }

      if (method === "DELETE" && parts[2]) {
        const commentId = requireValidId(decodeURIComponent(parts[2]), "commentId");
        const cRow = await db
          .prepare(`SELECT user_id FROM story_comments WHERE id = ? AND story_id = ? LIMIT 1`)
          .bind(commentId, storyId)
          .first<{ user_id: string }>();
        if (!cRow) throw new HttpError(404, "NOT_FOUND", "Story comment not found.");
        if (cRow.user_id !== user.uid && !(await isAdminUser(env, user))) {
          throw new HttpError(403, "FORBIDDEN", "Only the author or a moderator can delete this story comment.");
        }
        await db.prepare(`DELETE FROM story_comments WHERE id = ?`).bind(commentId).run();
        return jsonOk({ ok: true, deleted: true, commentId });
      }
    }
  }

  return null;
}

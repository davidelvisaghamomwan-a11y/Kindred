import {
  asBoolInt,
  asCleanString,
  asOptionalInt,
  clampLimit,
  clampOffset,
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
import { ensureEngagementTables } from "./schemaRepair.ts";
import { HttpError } from "./types.ts";
import type { D1DatabaseLike, Env, VerifiedFirebaseUser } from "./types.ts";

function isMissingTable(error: unknown, table: string): boolean {
  return new RegExp(`no such table:\\s*${table}`, "i").test(String(error));
}

async function readEngagementTargetIds(
  db: D1DatabaseLike,
  table: "content_likes" | "content_saves",
  targetType: "POST" | "REEL",
  userId: string
): Promise<Set<string>> {
  try {
    const rows = await db
      .prepare(`SELECT target_id FROM ${table} WHERE target_type = ? AND user_id = ?`)
      .bind(targetType, userId)
      .all<{ target_id: string }>();
    return new Set(rows.results.map((row) => String(row.target_id)));
  } catch (error) {
    // Older databases can be missing the table until the repair migration or
    // runtime repair completes. The feed must still render.
    if (isMissingTable(error, table)) return new Set();
    throw error;
  }
}

function mapFeedPost(
  row: Record<string, unknown>,
  likedIds: Set<string>,
  savedIds: Set<string>
): Record<string, unknown> {
  const id = String(row.id ?? "");
  return {
    id,
    postId: String(row.post_id ?? id),
    userId: String(row.user_id ?? ""),
    authorName: String(row.author_name ?? ""),
    authorUsername: String(row.author_username ?? ""),
    authorPhotoUrl: String(row.author_photo_url ?? ""),
    authorVerified: Boolean(row.author_verified),
    caption: String(row.caption ?? ""),
    mediaType: String(row.media_type ?? "PHOTO"),
    mediaUrl: String(row.media_url ?? ""),
    thumbnailUrl: String(row.thumbnail_url ?? ""),
    mediaUrls: parseJsonStringArray(row.media_urls_json),
    mediaStoragePath: String(row.media_storage_path ?? ""),
    mediaStoragePaths: parseJsonStringArray(row.media_storage_paths_json),
    durationMs: Number(row.duration_ms ?? 0),
    likeCount: Number(row.like_count ?? 0),
    commentCount: Number(row.comment_count ?? 0),
    saveCount: Number(row.save_count ?? 0),
    likedByMe: likedIds.has(id),
    savedByMe: savedIds.has(id),
    createdAtMs: Number(row.created_at_ms ?? 0),
    updatedAtMs: Number(row.updated_at_ms ?? 0),
  };
}

function mapReel(
  row: Record<string, unknown>,
  likedIds: Set<string>,
  savedIds: Set<string>
): Record<string, unknown> {
  const id = String(row.id ?? "");
  return {
    id,
    userId: String(row.user_id ?? ""),
    authorName: String(row.author_name ?? ""),
    authorUsername: String(row.author_username ?? ""),
    authorPhotoUrl: String(row.author_photo_url ?? ""),
    authorVerified: Boolean(row.author_verified),
    caption: String(row.caption ?? ""),
    videoUrl: String(row.video_url ?? ""),
    videoStoragePath: String(row.video_storage_path ?? ""),
    thumbnailUrl: String(row.thumbnail_url ?? ""),
    durationMs: Number(row.duration_ms ?? 0),
    likeCount: Number(row.like_count ?? 0),
    commentCount: Number(row.comment_count ?? 0),
    saveCount: Number(row.save_count ?? 0),
    viewCount: Number(row.view_count ?? 0),
    likedByMe: likedIds.has(id),
    savedByMe: savedIds.has(id),
    isSponsored: Boolean(row.is_sponsored),
    sponsorName: String(row.sponsor_name ?? ""),
    sponsorCtaLabel: String(row.sponsor_cta_label ?? ""),
    sponsorCtaUrl: String(row.sponsor_cta_url ?? ""),
    createdAtMs: Number(row.created_at_ms ?? 0),
    updatedAtMs: Number(row.updated_at_ms ?? 0),
  };
}

function mapComment(row: Record<string, unknown>, likedCommentIds: Set<string>): Record<string, unknown> {
  const id = String(row.id ?? "");
  return {
    id,
    targetType: String(row.target_type ?? "POST"),
    targetId: String(row.target_id ?? ""),
    userId: String(row.user_id ?? ""),
    authorName: String(row.author_name ?? ""),
    authorUsername: String(row.author_username ?? ""),
    authorPhotoUrl: String(row.author_photo_url ?? ""),
    authorVerified: Boolean(row.author_verified),
    text: String(row.text ?? ""),
    replyToCommentId: String(row.reply_to_comment_id ?? ""),
    replyToAuthorName: String(row.reply_to_author_name ?? ""),
    likeCount: Number(row.like_count ?? 0),
    likedByMe: likedCommentIds.has(id),
    createdAtMs: Number(row.created_at_ms ?? 0),
  };
}

export async function handlePostsAndReelsRoutes(
  request: Request,
  env: Env,
  user: VerifiedFirebaseUser,
  path: string,
  method: string,
  nowMs: number
): Promise<Response | null> {
  const db = requireDb(env);
  const url = new URL(request.url);

  if (
    path.startsWith("/api/v1/posts") ||
    path.startsWith("/api/v1/reels") ||
    path.startsWith("/api/v1/comments/")
  ) {
    await ensureEngagementTables(db);
  }

  // 6. Feed Posts
  if (path === "/api/v1/posts" && method === "GET") {
    const limit = clampLimit(url.searchParams.get("limit"), 25, 100);
    const offset = clampOffset(url.searchParams.get("offset"));
    const authorUid = asCleanString(url.searchParams.get("userId"), 128);
    const savedOnly = url.searchParams.get("savedOnly") === "true";
    const blocked = await getBlockedUidSet(db, user.uid);

    const likedIds = await readEngagementTargetIds(db, "content_likes", "POST", user.uid);
    const savedIds = await readEngagementTargetIds(db, "content_saves", "POST", user.uid);

    let rows;
    if (savedOnly) {
      rows = await db
        .prepare(
          `SELECT fp.* FROM feed_posts fp
           INNER JOIN content_saves cs ON cs.target_type = 'POST' AND cs.target_id = fp.id AND cs.user_id = ?
           ORDER BY cs.created_at_ms DESC LIMIT ? OFFSET ?`
        )
        .bind(user.uid, limit, offset)
        .all<Record<string, unknown>>();
    } else if (authorUid) {
      rows = await db
        .prepare(`SELECT * FROM feed_posts WHERE user_id = ? ORDER BY created_at_ms DESC LIMIT ? OFFSET ?`)
        .bind(authorUid, limit, offset)
        .all<Record<string, unknown>>();
    } else {
      rows = await db
        .prepare(`SELECT * FROM feed_posts ORDER BY created_at_ms DESC LIMIT ? OFFSET ?`)
        .bind(limit, offset)
        .all<Record<string, unknown>>();
    }

    const posts = rows.results
      .filter((r) => !blocked.has(String(r.user_id ?? "")))
      .map((r) => mapFeedPost(r, likedIds, savedIds));

    return jsonOk({
      ok: true,
      posts,
      hasMore: rows.results.length >= limit,
    });
  }

  if (path === "/api/v1/posts" && method === "POST") {
    const body = await readJsonObject(request);
    const postId = requireValidId(asCleanString(body.id, 128) || crypto.randomUUID(), "postId");
    const mediaType = asCleanString(body.mediaType, 24) || "PHOTO";
    const mediaUrl = validateSafeMediaUrlOrEmpty(body.mediaUrl, "mediaUrl");
    const thumbnailUrl = validateSafeMediaUrlOrEmpty(body.thumbnailUrl, "thumbnailUrl");
    const mediaStoragePath = validateR2StoragePathOwnedOrEmpty(body.mediaStoragePath, user.uid, "mediaStoragePath");
    const mediaUrls = Array.isArray(body.mediaUrls)
      ? body.mediaUrls.map((u, i) => validateSafeMediaUrlOrEmpty(u, `mediaUrls[${i}]`)).filter(Boolean)
      : mediaUrl
        ? [mediaUrl]
        : [];
    const mediaStoragePaths = Array.isArray(body.mediaStoragePaths)
      ? body.mediaStoragePaths.map((p, i) => validateR2StoragePathOwnedOrEmpty(p, user.uid, `mediaStoragePaths[${i}]`)).filter(Boolean)
      : mediaStoragePath
        ? [mediaStoragePath]
        : [];
    const caption = asCleanString(body.caption, 2200);
    if (!caption && mediaUrls.length === 0 && !mediaUrl) {
      throw new HttpError(400, "EMPTY_POST", "Post must include media or a caption.");
    }

    const profileRow = await db
      .prepare(`SELECT display_name, username, profile_photos_json, is_verified FROM profiles WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();
    const authorPhotos = profileRow ? parseJsonStringArray(profileRow.profile_photos_json) : [];
    const authorName = asCleanString(body.authorName, 80) || String(profileRow?.display_name ?? "") || "Kindred Member";
    const authorUsername = asCleanString(body.authorUsername, 40) || String(profileRow?.username ?? "");
    const authorPhotoUrl = validateSafeMediaUrlOrEmpty(body.authorPhotoUrl, "authorPhotoUrl") || authorPhotos[0] || "";
    const authorVerified = profileRow ? Number(profileRow.is_verified ?? 0) : 0;

    await db
      .prepare(
        `INSERT INTO feed_posts (
          id, post_id, user_id, author_name, author_username, author_photo_url, author_verified,
          caption, media_type, media_url, thumbnail_url, media_urls_json,
          media_storage_path, media_storage_paths_json, duration_ms,
          like_count, comment_count, save_count, created_at_ms, updated_at_ms
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 0, ?, ?)`
      )
      .bind(
        postId,
        postId,
        user.uid,
        authorName,
        authorUsername,
        authorPhotoUrl,
        authorVerified,
        caption,
        mediaType,
        mediaUrl || mediaUrls[0] || "",
        thumbnailUrl,
        JSON.stringify(mediaUrls),
        mediaStoragePath || mediaStoragePaths[0] || "",
        JSON.stringify(mediaStoragePaths),
        Math.max(0, asOptionalInt(body.durationMs, 0)),
        nowMs,
        nowMs
      )
      .run();

    const inserted = await db.prepare(`SELECT * FROM feed_posts WHERE id = ? LIMIT 1`).bind(postId).first<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      post: inserted ? mapFeedPost(inserted, new Set(), new Set()) : null,
    }, 201);
  }

  // Feed post actions: /api/v1/posts/:id, /like, /save, /comments
  if (path.startsWith("/api/v1/posts/")) {
    const rest = path.slice("/api/v1/posts/".length);
    const parts = rest.split("/");
    const postId = requireValidId(decodeURIComponent(parts[0] ?? ""), "postId");
    const sub = parts[1] ?? "";

    if (!sub && method === "DELETE") {
      const existing = await db.prepare(`SELECT user_id FROM feed_posts WHERE id = ? LIMIT 1`).bind(postId).first<{ user_id: string }>();
      if (!existing) throw new HttpError(404, "NOT_FOUND", "Post not found.");
      if (existing.user_id !== user.uid && !(await isAdminUser(env, user))) {
        throw new HttpError(403, "FORBIDDEN", "Only the post author or a moderator can delete this post.");
      }
      await db.batch([
        db.prepare(`DELETE FROM feed_posts WHERE id = ?`).bind(postId),
        db.prepare(`DELETE FROM content_likes WHERE target_type = 'POST' AND target_id = ?`).bind(postId),
        db.prepare(`DELETE FROM content_saves WHERE target_type = 'POST' AND target_id = ?`).bind(postId),
        db.prepare(`DELETE FROM comments WHERE target_type = 'POST' AND target_id = ?`).bind(postId),
      ]);
      return jsonOk({ ok: true, deleted: true, postId });
    }

    if (sub === "like" && method === "POST") {
      const likeId = `POST_${postId}_${user.uid}`;
      const existing = await db.prepare(`SELECT 1 AS ok FROM content_likes WHERE id = ? LIMIT 1`).bind(likeId).first();
      if (existing) {
        await db.batch([
          db.prepare(`DELETE FROM content_likes WHERE id = ?`).bind(likeId),
          db.prepare(`UPDATE feed_posts SET like_count = MAX(0, like_count - 1) WHERE id = ?`).bind(postId),
        ]);
        return jsonOk({ ok: true, liked: false, postId });
      }
      await db.batch([
        db
          .prepare(`INSERT INTO content_likes (id, target_type, target_id, user_id, created_at_ms) VALUES (?, 'POST', ?, ?, ?)`)
          .bind(likeId, postId, user.uid, nowMs),
        db.prepare(`UPDATE feed_posts SET like_count = like_count + 1 WHERE id = ?`).bind(postId),
      ]);
      return jsonOk({ ok: true, liked: true, postId });
    }

    if (sub === "save" && method === "POST") {
      const saveId = `POST_${postId}_${user.uid}`;
      const existing = await db.prepare(`SELECT 1 AS ok FROM content_saves WHERE id = ? LIMIT 1`).bind(saveId).first();
      if (existing) {
        await db.batch([
          db.prepare(`DELETE FROM content_saves WHERE id = ?`).bind(saveId),
          db.prepare(`UPDATE feed_posts SET save_count = MAX(0, save_count - 1) WHERE id = ?`).bind(postId),
        ]);
        return jsonOk({ ok: true, saved: false, postId });
      }
      await db.batch([
        db
          .prepare(`INSERT INTO content_saves (id, target_type, target_id, user_id, created_at_ms) VALUES (?, 'POST', ?, ?, ?)`)
          .bind(saveId, postId, user.uid, nowMs),
        db.prepare(`UPDATE feed_posts SET save_count = save_count + 1 WHERE id = ?`).bind(postId),
      ]);
      return jsonOk({ ok: true, saved: true, postId });
    }

    if (sub === "comments") {
      if (method === "GET") {
        const rows = await db
          .prepare(`SELECT * FROM comments WHERE target_type = 'POST' AND target_id = ? ORDER BY created_at_ms ASC LIMIT 200`)
          .bind(postId)
          .all<Record<string, unknown>>();
        const likedRows = await db
          .prepare(`SELECT comment_id FROM comment_likes WHERE user_id = ?`)
          .bind(user.uid)
          .all<{ comment_id: string }>();
        const likedIds = new Set(likedRows.results.map((r) => r.comment_id));
        return jsonOk({ ok: true, comments: rows.results.map((r) => mapComment(r, likedIds)) });
      }

      if (method === "POST") {
        const body = await readJsonObject(request);
        const text = asCleanString(body.text, 1000);
        if (!text) throw new HttpError(400, "EMPTY_COMMENT", "Comment text cannot be empty.");
        const commentId = requireValidId(asCleanString(body.id, 128) || `cmt_${crypto.randomUUID()}`, "commentId");
        const profileRow = await db
          .prepare(`SELECT display_name, username, profile_photos_json, is_verified FROM profiles WHERE user_id = ? LIMIT 1`)
          .bind(user.uid)
          .first<Record<string, unknown>>();
        const photos = profileRow ? parseJsonStringArray(profileRow.profile_photos_json) : [];
        await db.batch([
          db
            .prepare(
              `INSERT INTO comments (
                id, target_type, target_id, user_id, author_name, author_username, author_photo_url,
                author_verified, text, reply_to_comment_id, reply_to_author_name, like_count, created_at_ms
              ) VALUES (?, 'POST', ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)`
            )
            .bind(
              commentId,
              postId,
              user.uid,
              asCleanString(body.authorName, 80) || String(profileRow?.display_name ?? "") || "Kindred Member",
              String(profileRow?.username ?? ""),
              photos[0] || "",
              Number(profileRow?.is_verified ?? 0),
              text,
              asCleanString(body.replyToCommentId, 128),
              asCleanString(body.replyToAuthorName, 80),
              nowMs
            ),
          db.prepare(`UPDATE feed_posts SET comment_count = comment_count + 1 WHERE id = ?`).bind(postId),
        ]);
        const inserted = await db.prepare(`SELECT * FROM comments WHERE id = ? LIMIT 1`).bind(commentId).first<Record<string, unknown>>();
        return jsonOk({ ok: true, comment: inserted ? mapComment(inserted, new Set()) : null }, 201);
      }

      if (method === "DELETE" && parts[2]) {
        const commentId = requireValidId(decodeURIComponent(parts[2]), "commentId");
        const cRow = await db
          .prepare(`SELECT user_id FROM comments WHERE id = ? AND target_type = 'POST' AND target_id = ? LIMIT 1`)
          .bind(commentId, postId)
          .first<{ user_id: string }>();
        if (!cRow) throw new HttpError(404, "NOT_FOUND", "Comment not found.");
        if (cRow.user_id !== user.uid && !(await isAdminUser(env, user))) {
          throw new HttpError(403, "FORBIDDEN", "Only the comment author or a moderator can delete this comment.");
        }
        await db.batch([
          db.prepare(`DELETE FROM comments WHERE id = ?`).bind(commentId),
          db.prepare(`DELETE FROM comment_likes WHERE comment_id = ?`).bind(commentId),
          db.prepare(`UPDATE feed_posts SET comment_count = MAX(0, comment_count - 1) WHERE id = ?`).bind(postId),
        ]);
        return jsonOk({ ok: true, deleted: true, commentId });
      }
    }
  }

  // 7. Video Reels
  if (path === "/api/v1/reels" && method === "GET") {
    const limit = clampLimit(url.searchParams.get("limit"), 25, 100);
    const offset = clampOffset(url.searchParams.get("offset"));
    const authorUid = asCleanString(url.searchParams.get("userId"), 128);
    const savedOnly = url.searchParams.get("savedOnly") === "true";
    const blocked = await getBlockedUidSet(db, user.uid);

    const likedIds = await readEngagementTargetIds(db, "content_likes", "REEL", user.uid);
    const savedIds = await readEngagementTargetIds(db, "content_saves", "REEL", user.uid);

    let rows;
    if (savedOnly) {
      rows = await db
        .prepare(
          `SELECT vr.* FROM video_reels vr
           INNER JOIN content_saves cs ON cs.target_type = 'REEL' AND cs.target_id = vr.id AND cs.user_id = ?
           ORDER BY cs.created_at_ms DESC LIMIT ? OFFSET ?`
        )
        .bind(user.uid, limit, offset)
        .all<Record<string, unknown>>();
    } else if (authorUid) {
      rows = await db
        .prepare(`SELECT * FROM video_reels WHERE user_id = ? ORDER BY created_at_ms DESC LIMIT ? OFFSET ?`)
        .bind(authorUid, limit, offset)
        .all<Record<string, unknown>>();
    } else {
      rows = await db
        .prepare(`SELECT * FROM video_reels ORDER BY created_at_ms DESC LIMIT ? OFFSET ?`)
        .bind(limit, offset)
        .all<Record<string, unknown>>();
    }

    const reels = rows.results
      .filter((r) => !blocked.has(String(r.user_id ?? "")))
      .map((r) => mapReel(r, likedIds, savedIds));

    return jsonOk({ ok: true, reels, hasMore: rows.results.length >= limit });
  }

  if (path === "/api/v1/reels" && method === "POST") {
    const body = await readJsonObject(request);
    const reelId = requireValidId(asCleanString(body.id, 128) || `reel_${crypto.randomUUID()}`, "reelId");
    const videoUrl = validateSafeMediaUrlOrEmpty(body.videoUrl, "videoUrl");
    const videoStoragePath = validateR2StoragePathOwnedOrEmpty(body.videoStoragePath, user.uid, "videoStoragePath");
    if (!videoUrl && !videoStoragePath) {
      throw new HttpError(400, "MISSING_VIDEO", "Reel requires an R2 videoUrl or videoStoragePath.");
    }
    const thumbnailUrl = validateSafeMediaUrlOrEmpty(body.thumbnailUrl, "thumbnailUrl");
    const profileRow = await db
      .prepare(`SELECT display_name, username, profile_photos_json, is_verified FROM profiles WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();
    const photos = profileRow ? parseJsonStringArray(profileRow.profile_photos_json) : [];
    await db
      .prepare(
        `INSERT INTO video_reels (
          id, user_id, author_name, author_username, author_photo_url, author_verified,
          caption, video_url, video_storage_path, thumbnail_url, duration_ms,
          like_count, comment_count, save_count, view_count,
          is_sponsored, sponsor_name, sponsor_cta_label, sponsor_cta_url,
          created_at_ms, updated_at_ms
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 0, 0, ?, ?, ?, ?, ?, ?)`
      )
      .bind(
        reelId,
        user.uid,
        asCleanString(body.authorName, 80) || String(profileRow?.display_name ?? "") || "Kindred Member",
        String(profileRow?.username ?? ""),
        photos[0] || "",
        Number(profileRow?.is_verified ?? 0),
        asCleanString(body.caption, 2200),
        videoUrl,
        videoStoragePath,
        thumbnailUrl,
        Math.max(0, asOptionalInt(body.durationMs, 0)),
        asBoolInt(body.isSponsored, false),
        asCleanString(body.sponsorName, 80),
        asCleanString(body.sponsorCtaLabel, 40),
        asCleanString(body.sponsorCtaUrl, 500),
        nowMs,
        nowMs
      )
      .run();
    const inserted = await db.prepare(`SELECT * FROM video_reels WHERE id = ? LIMIT 1`).bind(reelId).first<Record<string, unknown>>();
    return jsonOk({ ok: true, reel: inserted ? mapReel(inserted, new Set(), new Set()) : null }, 201);
  }

  if (path.startsWith("/api/v1/reels/")) {
    const rest = path.slice("/api/v1/reels/".length);
    const parts = rest.split("/");
    const reelId = requireValidId(decodeURIComponent(parts[0] ?? ""), "reelId");
    const sub = parts[1] ?? "";

    if (!sub && method === "DELETE") {
      const existing = await db.prepare(`SELECT user_id FROM video_reels WHERE id = ? LIMIT 1`).bind(reelId).first<{ user_id: string }>();
      if (!existing) throw new HttpError(404, "NOT_FOUND", "Reel not found.");
      if (existing.user_id !== user.uid && !(await isAdminUser(env, user))) {
        throw new HttpError(403, "FORBIDDEN", "Only the reel author or a moderator can delete this reel.");
      }
      await db.batch([
        db.prepare(`DELETE FROM video_reels WHERE id = ?`).bind(reelId),
        db.prepare(`DELETE FROM content_likes WHERE target_type = 'REEL' AND target_id = ?`).bind(reelId),
        db.prepare(`DELETE FROM content_saves WHERE target_type = 'REEL' AND target_id = ?`).bind(reelId),
        db.prepare(`DELETE FROM comments WHERE target_type = 'REEL' AND target_id = ?`).bind(reelId),
      ]);
      return jsonOk({ ok: true, deleted: true, reelId });
    }

    if (sub === "like" && method === "POST") {
      const likeId = `REEL_${reelId}_${user.uid}`;
      const existing = await db.prepare(`SELECT 1 AS ok FROM content_likes WHERE id = ? LIMIT 1`).bind(likeId).first();
      if (existing) {
        await db.batch([
          db.prepare(`DELETE FROM content_likes WHERE id = ?`).bind(likeId),
          db.prepare(`UPDATE video_reels SET like_count = MAX(0, like_count - 1) WHERE id = ?`).bind(reelId),
        ]);
        return jsonOk({ ok: true, liked: false, reelId });
      }
      await db.batch([
        db
          .prepare(`INSERT INTO content_likes (id, target_type, target_id, user_id, created_at_ms) VALUES (?, 'REEL', ?, ?, ?)`)
          .bind(likeId, reelId, user.uid, nowMs),
        db.prepare(`UPDATE video_reels SET like_count = like_count + 1 WHERE id = ?`).bind(reelId),
      ]);
      return jsonOk({ ok: true, liked: true, reelId });
    }

    if (sub === "save" && method === "POST") {
      const saveId = `REEL_${reelId}_${user.uid}`;
      const existing = await db.prepare(`SELECT 1 AS ok FROM content_saves WHERE id = ? LIMIT 1`).bind(saveId).first();
      if (existing) {
        await db.batch([
          db.prepare(`DELETE FROM content_saves WHERE id = ?`).bind(saveId),
          db.prepare(`UPDATE video_reels SET save_count = MAX(0, save_count - 1) WHERE id = ?`).bind(reelId),
        ]);
        return jsonOk({ ok: true, saved: false, reelId });
      }
      await db.batch([
        db
          .prepare(`INSERT INTO content_saves (id, target_type, target_id, user_id, created_at_ms) VALUES (?, 'REEL', ?, ?, ?)`)
          .bind(saveId, reelId, user.uid, nowMs),
        db.prepare(`UPDATE video_reels SET save_count = save_count + 1 WHERE id = ?`).bind(reelId),
      ]);
      return jsonOk({ ok: true, saved: true, reelId });
    }

    if (sub === "comments") {
      if (method === "GET") {
        const rows = await db
          .prepare(`SELECT * FROM comments WHERE target_type = 'REEL' AND target_id = ? ORDER BY created_at_ms ASC LIMIT 200`)
          .bind(reelId)
          .all<Record<string, unknown>>();
        const likedRows = await db
          .prepare(`SELECT comment_id FROM comment_likes WHERE user_id = ?`)
          .bind(user.uid)
          .all<{ comment_id: string }>();
        const likedIds = new Set(likedRows.results.map((r) => r.comment_id));
        return jsonOk({ ok: true, comments: rows.results.map((r) => mapComment(r, likedIds)) });
      }
      if (method === "POST") {
        const body = await readJsonObject(request);
        const text = asCleanString(body.text, 1000);
        if (!text) throw new HttpError(400, "EMPTY_COMMENT", "Comment text cannot be empty.");
        const commentId = requireValidId(asCleanString(body.id, 128) || `rcmt_${crypto.randomUUID()}`, "commentId");
        const profileRow = await db
          .prepare(`SELECT display_name, username, profile_photos_json, is_verified FROM profiles WHERE user_id = ? LIMIT 1`)
          .bind(user.uid)
          .first<Record<string, unknown>>();
        const photos = profileRow ? parseJsonStringArray(profileRow.profile_photos_json) : [];
        await db.batch([
          db
            .prepare(
              `INSERT INTO comments (
                id, target_type, target_id, user_id, author_name, author_username, author_photo_url,
                author_verified, text, reply_to_comment_id, reply_to_author_name, like_count, created_at_ms
              ) VALUES (?, 'REEL', ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)`
            )
            .bind(
              commentId,
              reelId,
              user.uid,
              asCleanString(body.authorName, 80) || String(profileRow?.display_name ?? "") || "Kindred Member",
              String(profileRow?.username ?? ""),
              photos[0] || "",
              Number(profileRow?.is_verified ?? 0),
              text,
              asCleanString(body.replyToCommentId, 128),
              asCleanString(body.replyToAuthorName, 80),
              nowMs
            ),
          db.prepare(`UPDATE video_reels SET comment_count = comment_count + 1 WHERE id = ?`).bind(reelId),
        ]);
        const inserted = await db.prepare(`SELECT * FROM comments WHERE id = ? LIMIT 1`).bind(commentId).first<Record<string, unknown>>();
        return jsonOk({ ok: true, comment: inserted ? mapComment(inserted, new Set()) : null }, 201);
      }
      if (method === "DELETE" && parts[2]) {
        const commentId = requireValidId(decodeURIComponent(parts[2]), "commentId");
        const cRow = await db
          .prepare(`SELECT user_id FROM comments WHERE id = ? AND target_type = 'REEL' AND target_id = ? LIMIT 1`)
          .bind(commentId, reelId)
          .first<{ user_id: string }>();
        if (!cRow) throw new HttpError(404, "NOT_FOUND", "Comment not found.");
        if (cRow.user_id !== user.uid && !(await isAdminUser(env, user))) {
          throw new HttpError(403, "FORBIDDEN", "Only the comment author or a moderator can delete this comment.");
        }
        await db.batch([
          db.prepare(`DELETE FROM comments WHERE id = ?`).bind(commentId),
          db.prepare(`DELETE FROM comment_likes WHERE comment_id = ?`).bind(commentId),
          db.prepare(`UPDATE video_reels SET comment_count = MAX(0, comment_count - 1) WHERE id = ?`).bind(reelId),
        ]);
        return jsonOk({ ok: true, deleted: true, commentId });
      }
    }
  }

  // Comment like toggle: POST /api/v1/comments/:commentId/like
  if (path.startsWith("/api/v1/comments/") && path.endsWith("/like") && method === "POST") {
    const commentId = requireValidId(decodeURIComponent(path.slice("/api/v1/comments/".length, -"/like".length)), "commentId");
    const likeId = `${commentId}_${user.uid}`;
    const existing = await db.prepare(`SELECT 1 AS ok FROM comment_likes WHERE id = ? LIMIT 1`).bind(likeId).first();
    if (existing) {
      await db.batch([
        db.prepare(`DELETE FROM comment_likes WHERE id = ?`).bind(likeId),
        db.prepare(`UPDATE comments SET like_count = MAX(0, like_count - 1) WHERE id = ?`).bind(commentId),
      ]);
      return jsonOk({ ok: true, liked: false, commentId });
    }
    await db.batch([
      db.prepare(`INSERT INTO comment_likes (id, comment_id, user_id, created_at_ms) VALUES (?, ?, ?, ?)`).bind(likeId, commentId, user.uid, nowMs),
      db.prepare(`UPDATE comments SET like_count = like_count + 1 WHERE id = ?`).bind(commentId),
    ]);
    return jsonOk({ ok: true, liked: true, commentId });
  }

  // Profile showcase videos: GET/POST/DELETE /api/v1/profile-videos
  if (path === "/api/v1/profile-videos" && method === "GET") {
    const targetUid = requireValidId(asCleanString(url.searchParams.get("userId"), 128) || user.uid, "userId");
    const rows = await db
      .prepare(`SELECT * FROM profile_videos WHERE user_id = ? ORDER BY created_at_ms DESC LIMIT 50`)
      .bind(targetUid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      videos: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        userId: String(r.user_id ?? ""),
        caption: String(r.caption ?? ""),
        mediaDataUrl: String(r.video_url ?? ""),
        mediaStoragePath: String(r.video_storage_path ?? ""),
        thumbnailDataUrl: String(r.thumbnail_url ?? ""),
        durationMs: Number(r.duration_ms ?? 0),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/profile-videos" && method === "POST") {
    const body = await readJsonObject(request);
    const id = requireValidId(asCleanString(body.id, 128) || `pvid_${crypto.randomUUID()}`, "videoId");
    const videoUrl = validateSafeMediaUrlOrEmpty(body.mediaDataUrl ?? body.videoUrl, "videoUrl");
    const videoStoragePath = validateR2StoragePathOwnedOrEmpty(body.mediaStoragePath ?? body.videoStoragePath, user.uid, "videoStoragePath");
    const thumbnailUrl = validateSafeMediaUrlOrEmpty(body.thumbnailDataUrl ?? body.thumbnailUrl, "thumbnailUrl");
    if (!videoUrl && !videoStoragePath) {
      throw new HttpError(400, "MISSING_VIDEO", "Profile video requires R2 media.");
    }
    await db
      .prepare(
        `INSERT INTO profile_videos (id, user_id, caption, video_url, video_storage_path, thumbnail_url, duration_ms, created_at_ms)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?)`
      )
      .bind(id, user.uid, asCleanString(body.caption, 400), videoUrl, videoStoragePath, thumbnailUrl, Math.max(0, asOptionalInt(body.durationMs, 0)), nowMs)
      .run();
    return jsonOk({ ok: true, id }, 201);
  }

  if (path.startsWith("/api/v1/profile-videos/") && method === "DELETE") {
    const videoId = requireValidId(decodeURIComponent(path.slice("/api/v1/profile-videos/".length)), "videoId");
    const existing = await db.prepare(`SELECT user_id FROM profile_videos WHERE id = ? LIMIT 1`).bind(videoId).first<{ user_id: string }>();
    if (!existing) throw new HttpError(404, "NOT_FOUND", "Profile video not found.");
    if (existing.user_id !== user.uid && !(await isAdminUser(env, user))) {
      throw new HttpError(403, "FORBIDDEN", "Only the owner or a moderator can delete this video.");
    }
    await db.prepare(`DELETE FROM profile_videos WHERE id = ?`).bind(videoId).run();
    return jsonOk({ ok: true, deleted: true, videoId });
  }

  return null;
}

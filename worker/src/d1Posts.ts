import { extractBearerToken, verifyFirebaseIdToken } from "./firebaseAuth.ts";
import { HttpError } from "./types.ts";
import { profileVisibilityAllowed } from "./d1Social.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

interface PostDeps {
  nowMs: number;
  nowSec?: () => number;
  fetcher?: typeof fetch;
  overrideKeyByKid?: (kid: string) => Promise<CryptoKey | null>;
  isStaff?: (uid: string, email?: string, emailVerified?: boolean) => Promise<boolean>;
}
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), {
  status,
  headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" },
});
const iso = (ms: number) => new Date(ms).toISOString();
const inlineData = (value: unknown): boolean => {
  if (typeof value === "string") return /^data:[^,]*;base64,/i.test(value.trim());
  if (Array.isArray(value)) return value.some(inlineData);
  if (value && typeof value === "object") return Object.values(value as Record<string, unknown>).some(inlineData);
  return false;
};
export function d1PostVisibilityAllowed(level: unknown, follower: boolean, isStaff = false): boolean {
  if (isStaff) return true;
  if (typeof level !== "string") return false;
  const normalized = level.toUpperCase();
  if (normalized === "EVERYONE") return true;
  if (normalized === "FOLLOWERS_ONLY" || normalized === "FRIENDS_ONLY" || normalized === "MATCHES_AND_FRIENDS") return follower;
  return false;
}
export function parseD1PostCursor(rawCursor: string | null): { createdAt: string | null; id: string | null } {
  if (!rawCursor) return { createdAt: null, id: null };
  if (rawCursor.length > 256) throw new HttpError(400, "INVALID_CURSOR", "Invalid feed cursor.");
  const separator = rawCursor.lastIndexOf("|");
  if (separator <= 0 || separator === rawCursor.length - 1) throw new HttpError(400, "INVALID_CURSOR", "Invalid feed cursor.");
  return { createdAt: rawCursor.slice(0, separator), id: rawCursor.slice(separator + 1) };
}
export function isValidD1PostStorageKey(value: unknown): value is string {
  return typeof value === "string" && value.length > 0 && value.length <= 1024 &&
    !value.startsWith("/") && !value.includes("..") && !/^https?:\/\//i.test(value) &&
    !/^data:/i.test(value) && !value.includes("\\");
}
export function isD1PostMediaOwnedBy(uid: string, key: string): boolean {
  return key.startsWith(`users/${uid}/feed_posts/`) || key.startsWith(`users/${uid}/reels/`);
}
function safePostPayload(input: Record<string, unknown>, author: Record<string, unknown>): Record<string, unknown> {
  if (inlineData(input)) throw new HttpError(413, "INLINE_MEDIA_NOT_ALLOWED", "Upload post media to Cloudflare R2 before creating a post.");
  const caption = typeof input.caption === "string" ? input.caption.trim() : "";
  if (caption.length > 2200) throw new HttpError(400, "CAPTION_TOO_LONG", "Post captions cannot exceed 2200 characters.");
  const mediaType = typeof input.mediaType === "string" ? input.mediaType.toUpperCase() : "NONE";
  if (!["NONE", "PHOTO", "VIDEO", "CAROUSEL"].includes(mediaType)) throw new HttpError(400, "INVALID_MEDIA_TYPE", "Unsupported post media type.");
  if (mediaType === "NONE" && !caption) throw new HttpError(400, "EMPTY_POST", "A post needs a caption or media.");
  const paths = Array.isArray(input.mediaStoragePaths) ? input.mediaStoragePaths : [];
  if (paths.length > 10 || paths.some(path => !isValidD1PostStorageKey(path))) throw new HttpError(400, "INVALID_MEDIA_REFERENCE", "Post media must use valid R2 object keys.");
  const single = input.mediaStoragePath;
  if (single !== undefined && single !== null && !isValidD1PostStorageKey(single)) throw new HttpError(400, "INVALID_MEDIA_REFERENCE", "Post media must use a valid R2 object key.");
  const thumb = input.thumbnailStoragePath;
  if (thumb !== undefined && thumb !== null && !isValidD1PostStorageKey(thumb)) throw new HttpError(400, "INVALID_MEDIA_REFERENCE", "Post thumbnail must use a valid R2 object key.");
  if (mediaType !== "NONE" && !single && paths.length === 0) throw new HttpError(400, "MEDIA_REQUIRED", "Upload media to R2 before creating this post.");
  return {
    userId: "", // filled with verified UID by caller
    authorId: "",
    authorName: String(author.displayName ?? "").slice(0, 80),
    authorPhoto: typeof author.photoStoragePath === "string" ? author.photoStoragePath : null,
    authorCountry: typeof author.country === "string" ? author.country : null,
    authorCity: typeof author.cityLabel === "string" ? author.cityLabel : null,
    caption,
    mediaType,
    mediaStoragePath: single ?? null,
    mediaStoragePaths: paths,
    thumbnailStoragePath: thumb ?? null,
    mediaMimeType: typeof input.mediaMimeType === "string" ? input.mediaMimeType.slice(0, 100) : null,
    mediaDurationSec: Math.max(0, Math.min(3600, Number(input.mediaDurationSec ?? 0) || 0)),
    mediaByteSize: Math.max(0, Math.min(100_000_000, Number(input.mediaByteSize ?? 0) || 0)),
    location: typeof input.location === "string" ? input.location.trim().slice(0, 160) : "",
    likedByUids: [],
    likesCount: 0,
    savedByUids: [],
    commentCount: 0,
  };
}
async function authenticate(request: Request, env: Env, deps: PostDeps): Promise<VerifiedFirebaseUser> {
  if (!env.FIREBASE_PROJECT_ID?.trim()) throw new HttpError(500, "SERVER_MISCONFIGURED", "Firebase project is not configured.");
  return verifyFirebaseIdToken(extractBearerToken(request), {
    projectId: env.FIREBASE_PROJECT_ID, nowSec: deps.nowSec?.(), fetcher: deps.fetcher, overrideKeyByKid: deps.overrideKeyByKid,
  });
}
async function blocked(db: D1Database, a: string, b: string): Promise<boolean> {
  return Boolean(await db.prepare("SELECT 1 FROM blocks WHERE (blocker_uid=? AND blocked_uid=?) OR (blocker_uid=? AND blocked_uid=?) LIMIT 1").bind(a, b, b, a).first());
}
async function staff(deps: PostDeps, user: VerifiedFirebaseUser): Promise<boolean> {
  return deps.isStaff ? deps.isStaff(user.uid, user.email, user.emailVerified) : false;
}
async function canReadAuthor(db: D1Database, viewerUid: string, authorUid: string, isStaff: boolean): Promise<boolean> {
  if (viewerUid === authorUid || isStaff) return true;
  const profile = await db.prepare("SELECT photos_visibility,videos_visibility,info_visibility,discoverable,suspended FROM public_profiles WHERE uid=?").bind(authorUid).first<{
    photos_visibility: string; videos_visibility: string; info_visibility: string; discoverable: number; suspended: number;
  }>();
  if (!profile || profile.suspended === 1) return false;
  const isPrivate = profile.photos_visibility !== "EVERYONE" && profile.videos_visibility !== "EVERYONE" && profile.info_visibility !== "EVERYONE";
  if (!isPrivate && profile.discoverable !== 0) return true;
  const follower = Boolean(await db.prepare("SELECT 1 FROM follows WHERE follower_uid=? AND following_uid=?").bind(viewerUid, authorUid).first());
  return d1PostVisibilityAllowed(isPrivate || profile.discoverable === 0 ? "FOLLOWERS_ONLY" : "EVERYONE", follower, isStaff);
}
async function canReadPost(db: D1Database, viewerUid: string, post: { author_uid: string; test_community_id?: string | null; visibility?: string }, isStaff: boolean): Promise<boolean> {
  if (isStaff) return true;
  if (await blocked(db, viewerUid, post.author_uid)) return false;
  if (post.visibility && post.visibility !== "PUBLIC" && post.visibility !== "FOLLOWERS_ONLY") return false;
  if (post.visibility === "FOLLOWERS_ONLY" && viewerUid !== post.author_uid) {
    const follower = await db.prepare("SELECT 1 FROM follows WHERE follower_uid=? AND following_uid=?").bind(viewerUid,post.author_uid).first();
    if (!follower) return false;
  }
  if (!await canReadAuthor(db, viewerUid, post.author_uid, isStaff)) return false;
  if (post.test_community_id) {
    const member = await db.prepare("SELECT 1 FROM test_community_members WHERE community_id=? AND user_uid=?").bind(post.test_community_id, viewerUid).first();
    if (!member && !isStaff) return false;
  }
  return true;
}
function parseObject(value: unknown): Record<string, unknown> {
  if (typeof value !== "string") return {};
  try { const parsed = JSON.parse(value); return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : {}; } catch { return {}; }
}
export async function sanitizeD1AuthorFields(
  db: D1Database,
  viewerUid: string,
  authorUid: string,
  payload: Record<string, unknown>,
  isStaff: boolean
): Promise<Record<string, unknown>> {
  if (viewerUid === authorUid || isStaff) return payload;
  const profile = await db.prepare("SELECT photos_visibility,info_visibility FROM public_profiles WHERE uid=?")
    .bind(authorUid).first<{photos_visibility:string;info_visibility:string}>();
  if (!profile) return { ...payload, authorPhoto: null, authorCountry: null, authorCity: null };
  const [follower,friend,match] = await Promise.all([
    db.prepare("SELECT 1 FROM follows WHERE follower_uid=? AND following_uid=?").bind(viewerUid,authorUid).first(),
    db.prepare("SELECT 1 FROM friendships WHERE (user_a=? AND user_b=?) OR (user_a=? AND user_b=?)").bind(viewerUid,authorUid,authorUid,viewerUid).first(),
    db.prepare("SELECT 1 FROM match_participants a JOIN match_participants b ON a.match_id=b.match_id JOIN matches m ON m.id=a.match_id WHERE a.user_uid=? AND b.user_uid=? AND m.conversation_type='MATCH' LIMIT 1").bind(viewerUid,authorUid).first(),
  ]);
  const canSeePhotos = profileVisibilityAllowed(profile.photos_visibility,Boolean(follower),Boolean(friend),Boolean(match),isStaff);
  const canSeeInfo = profileVisibilityAllowed(profile.info_visibility,Boolean(follower),Boolean(friend),Boolean(match),isStaff);
  return {
    ...payload,
    authorPhoto: canSeePhotos ? payload.authorPhoto ?? null : null,
    authorCountry: canSeeInfo ? payload.authorCountry ?? null : null,
    authorCity: canSeeInfo ? payload.authorCity ?? null : null,
  };
}
export async function handleD1PostRequest(request: Request, env: Env, deps: PostDeps): Promise<Response> {
  if (!env.DB) throw new HttpError(503, "D1_NOT_CONFIGURED", "D1 database binding DB is not available.");
  const user = await authenticate(request, env, deps);
  const db = env.DB;
  const url = new URL(request.url);
  const path = url.pathname;
  const method = request.method.toUpperCase();
  const isReelRoute = path === "/v1/reels" || path.startsWith("/v1/reels/");
  const collectionPath = isReelRoute ? "/v1/reels" : "/v1/posts";
  const isStaff = await staff(deps, user);

  if (path === collectionPath && method === "POST") {
    const body = await request.json().catch(() => null) as Record<string, unknown> | null;
    if (!body || typeof body !== "object" || Array.isArray(body)) throw new HttpError(400, "INVALID_BODY", "A post object is required.");
    const authorRow = await db.prepare("SELECT payload FROM public_profiles WHERE uid=?").bind(user.uid).first<{payload: string}>();
    if (!authorRow) throw new HttpError(409, "PROFILE_REQUIRED", "Complete your profile before posting.");
    const author = parseObject(authorRow.payload);
    if (author.suspended === true) throw new HttpError(403, "ACCOUNT_SUSPENDED", "This account cannot publish posts.");
    const payload = safePostPayload(body, author);
    if (isReelRoute && payload.mediaType !== "VIDEO") throw new HttpError(400, "INVALID_REEL_MEDIA", "A reel must contain video media.");
    const mediaKeys = [
      ...(typeof payload.mediaStoragePath === "string" ? [payload.mediaStoragePath] : []),
      ...(Array.isArray(payload.mediaStoragePaths) ? payload.mediaStoragePaths as string[] : []),
      ...(typeof payload.thumbnailStoragePath === "string" ? [payload.thumbnailStoragePath] : []),
    ];
    if (mediaKeys.some(key => !isD1PostMediaOwnedBy(user.uid, key) || (isReelRoute && !key.startsWith(`users/${user.uid}/reels/`)))) {
      throw new HttpError(403, "MEDIA_NOT_OWNED", "Post media must belong to your own feed or reel storage folder.");
    }
    for (const key of mediaKeys) {
      if (!await env.KINDRED_PUBLIC.head(key)) throw new HttpError(400, "MEDIA_NOT_FOUND", "A referenced post media file was not found in your public R2 bucket.");
    }
    payload.userId = user.uid;
    payload.authorId = user.uid;
    payload.isTestAccount = author.isTestAccount === true;
    payload.testCommunityId = typeof author.testCommunityId === "string" ? author.testCommunityId : "";
    const id = crypto.randomUUID();
    const now = iso(deps.nowMs);
    const visibility = author.photosVisibility !== "EVERYONE" && author.videosVisibility !== "EVERYONE" && author.infoVisibility !== "EVERYONE" ? "FOLLOWERS_ONLY" : "PUBLIC";
    const testCommunityId = typeof author.testCommunityId === "string" ? author.testCommunityId : null;
    await db.prepare("INSERT INTO posts(id,author_uid,media_type,visibility,test_community_id,created_at,updated_at,payload) VALUES(?,?,?,?,?,?,?,?)")
      .bind(id, user.uid, payload.mediaType, visibility, testCommunityId, now, now, JSON.stringify(payload)).run();
    return json({ ok: true, id, [isReelRoute ? "reel" : "post"]: { id, ...payload, createdAt: now } }, 201);
  }

  if (path === collectionPath && method === "GET") {
    const rawLimit = Number(url.searchParams.get("limit") ?? 20);
    const limit = Math.max(1, Math.min(50, Number.isFinite(rawLimit) ? Math.floor(rawLimit) : 20));
    const authorUid = url.searchParams.get("authorUid")?.trim() || null;
    if (authorUid && authorUid.length > 128) throw new HttpError(400, "INVALID_AUTHOR", "Invalid author identifier.");
    const cursor = parseD1PostCursor(url.searchParams.get("before"));
    const cursorAt = cursor.createdAt;
    const cursorId = cursor.id;
    const authorFilter = authorUid ? "author_uid=? AND " : "";
    const rows = await db.prepare(
      `SELECT id,author_uid,test_community_id,visibility,created_at,payload FROM posts WHERE ${isReelRoute ? "media_type='VIDEO' AND " : ""}${authorFilter}(? IS NULL OR created_at < ? OR (created_at = ? AND id < ?)) ORDER BY created_at DESC,id DESC LIMIT ?`
    ).bind(...(authorUid ? [authorUid] : []), cursorAt, cursorAt, cursorAt, cursorId, limit + 1).all<{id:string;author_uid:string;test_community_id:string|null;visibility:string;created_at:string;payload:string}>();
    const posts = [];
    for (const row of rows.results.slice(0, limit)) {
      if (!await canReadPost(db, user.uid, row, isStaff)) continue;
      const liked = await db.prepare("SELECT 1 FROM post_likes WHERE post_id=? AND user_uid=?").bind(row.id, user.uid).first();
      const saved = await db.prepare("SELECT 1 FROM post_saves WHERE post_id=? AND user_uid=?").bind(row.id, user.uid).first();
      const count = await db.prepare("SELECT COUNT(*) AS count FROM post_likes WHERE post_id=?").bind(row.id).first<{count:number}>();
      const payload = await sanitizeD1AuthorFields(db,user.uid,row.author_uid,parseObject(row.payload),isStaff);
      posts.push({ id: row.id, ...payload, likedByMe: Boolean(liked), savedByMe: Boolean(saved), likesCount: Number(count?.count ?? 0), createdAt: row.created_at });
    }
    return json({ ok: true, [isReelRoute ? "reels" : "posts"]: posts, nextCursor: rows.results.length > limit && rows.results[limit - 1] ? `${rows.results[limit - 1].created_at}|${rows.results[limit - 1].id}` : null });
  }

  const match = path.match(/^\/v1\/(posts|reels)\/([^/]+)(?:\/(like|save|comments)(?:\/([^/]+)(?:\/(like))?)?)?$/);
  if (!match) throw new HttpError(404, "NOT_FOUND", "Post route not found.");
  const postId = decodeURIComponent(match[2]);
  if (!postId || postId.length > 128) throw new HttpError(400, "INVALID_POST_ID", "Invalid post identifier.");
  const action = match[3] ?? "";
  const commentId = match[4] ? decodeURIComponent(match[4]) : "";
  const nestedAction = match[5] ?? "";
  const post = await db.prepare("SELECT id,author_uid,test_community_id,visibility,created_at,payload FROM posts WHERE id=?").bind(postId)
    .first<{id:string;author_uid:string;test_community_id:string|null;visibility:string;created_at:string;payload:string}>();
  if (!post) throw new HttpError(404, "NOT_FOUND", "Post not found.");
  if (!await canReadPost(db, user.uid, post, isStaff)) throw new HttpError(404, "NOT_FOUND", "Post not found.");

  if (!action && method === "GET") {
    const liked = await db.prepare("SELECT 1 FROM post_likes WHERE post_id=? AND user_uid=?").bind(postId,user.uid).first();
    const saved = await db.prepare("SELECT 1 FROM post_saves WHERE post_id=? AND user_uid=?").bind(postId,user.uid).first();
    const count = await db.prepare("SELECT COUNT(*) AS count FROM post_likes WHERE post_id=?").bind(postId).first<{count:number}>();
    const payload = await sanitizeD1AuthorFields(db,user.uid,post.author_uid,parseObject(post.payload),isStaff);
    return json({ ok: true, [isReelRoute ? "reel" : "post"]: { id: post.id, ...payload, likedByMe: Boolean(liked), savedByMe: Boolean(saved), likesCount: Number(count?.count ?? 0), createdAt: post.created_at } });
  }

  if (!action && method === "DELETE") {
    if (post.author_uid !== user.uid && !isStaff) throw new HttpError(403, "FORBIDDEN", "Only the post owner or authorised staff can remove this post.");
    await db.prepare("DELETE FROM posts WHERE id=?").bind(postId).run();
    if (post.author_uid !== user.uid && isStaff) {
      const now = iso(deps.nowMs);
      await db.prepare("INSERT INTO admin_activity_log(id,actor_uid,target_uid,created_at,payload) VALUES(?,?,?,?,?)")
        .bind(crypto.randomUUID(), user.uid, post.author_uid, now, JSON.stringify({ action: isReelRoute ? "DELETE_REEL" : "DELETE_POST", contentId: postId, contentType: isReelRoute ? "REEL" : "POST" })).run();
      await db.prepare("INSERT INTO moderation_notices(id,target_uid,moderator_uid,is_read,created_at,payload) VALUES(?,?,?,?,?,?)")
        .bind(crypto.randomUUID(), post.author_uid, user.uid, 0, now, JSON.stringify({ contentType: isReelRoute ? "REEL" : "POST", contentId: postId, reason: "Removed by moderation" })).run();
    }
    return json({ ok: true, deleted: true });
  }

  if (action === "save" && method === "PUT") {
    const body = await request.json().catch(() => null) as { saved?: unknown } | null;
    if (!body || typeof body.saved !== "boolean") throw new HttpError(400, "INVALID_BODY", "A boolean saved value is required.");
    if (body.saved) await db.prepare("INSERT OR IGNORE INTO post_saves(post_id,user_uid,created_at) VALUES(?,?,?)").bind(postId,user.uid,iso(deps.nowMs)).run();
    else await db.prepare("DELETE FROM post_saves WHERE post_id=? AND user_uid=?").bind(postId,user.uid).run();
    return json({ ok: true, saved: body.saved });
  }

  if (action === "like" && method === "PUT") {
    const body = await request.json().catch(() => null) as { liked?: unknown } | null;
    if (!body || typeof body.liked !== "boolean") throw new HttpError(400, "INVALID_BODY", "A boolean liked value is required.");
    if (body.liked) await db.prepare("INSERT OR IGNORE INTO post_likes(post_id,user_uid,created_at) VALUES(?,?,?)").bind(postId,user.uid,iso(deps.nowMs)).run();
    else await db.prepare("DELETE FROM post_likes WHERE post_id=? AND user_uid=?").bind(postId,user.uid).run();
    const count = await db.prepare("SELECT COUNT(*) AS count FROM post_likes WHERE post_id=?").bind(postId).first<{count:number}>();
    return json({ ok: true, liked: body.liked, likesCount: Number(count?.count ?? 0) });
  }

  if (action === "comments" && commentId && nestedAction === "like" && method === "PUT") {
    const body = await request.json().catch(() => null) as { liked?: unknown } | null;
    if (!body || typeof body.liked !== "boolean") throw new HttpError(400, "INVALID_BODY", "A boolean liked value is required.");
    const comment = await db.prepare("SELECT author_uid FROM comments WHERE id=? AND post_id=?").bind(commentId,postId).first<{author_uid:string}>();
    if (!comment) throw new HttpError(404, "COMMENT_NOT_FOUND", "Comment not found.");
    if (await blocked(db,user.uid,comment.author_uid)) throw new HttpError(404, "COMMENT_NOT_FOUND", "Comment not found.");
    if (body.liked) await db.prepare("INSERT OR IGNORE INTO comment_likes(comment_id,user_uid,created_at) VALUES(?,?,?)").bind(commentId,user.uid,iso(deps.nowMs)).run();
    else await db.prepare("DELETE FROM comment_likes WHERE comment_id=? AND user_uid=?").bind(commentId,user.uid).run();
    return json({ ok: true, liked: body.liked });
  }

  if (action === "comments" && commentId && !nestedAction && method === "DELETE") {
    const comment = await db.prepare("SELECT author_uid FROM comments WHERE id=? AND post_id=?").bind(commentId,postId).first<{author_uid:string}>();
    if (!comment) throw new HttpError(404, "COMMENT_NOT_FOUND", "Comment not found.");
    if (comment.author_uid !== user.uid && !isStaff) throw new HttpError(403, "FORBIDDEN", "Only the comment owner or authorised staff can remove this comment.");
    const now = iso(deps.nowMs);
    await db.batch([
      db.prepare("DELETE FROM comments WHERE id=? AND post_id=?").bind(commentId,postId),
      db.prepare("UPDATE posts SET updated_at=?,payload=json_set(payload,'$.commentCount',MAX(0,COALESCE(json_extract(payload,'$.commentCount'),0)-1)) WHERE id=?").bind(now,postId),
      ...(isStaff && comment.author_uid !== user.uid ? [
        db.prepare("INSERT INTO admin_activity_log(id,actor_uid,target_uid,created_at,payload) VALUES(?,?,?,?,?)")
          .bind(crypto.randomUUID(), user.uid, comment.author_uid, now, JSON.stringify({ action: "DELETE_COMMENT", contentId: commentId, parentContentId: postId, contentType: "COMMENT" })),
        db.prepare("INSERT INTO moderation_notices(id,target_uid,moderator_uid,is_read,created_at,payload) VALUES(?,?,?,?,?,?)")
          .bind(crypto.randomUUID(), comment.author_uid, user.uid, 0, now, JSON.stringify({ contentType: "COMMENT", contentId: commentId, parentContentId: postId, reason: "Removed by moderation" })),
      ] : []),
    ]);
    return json({ ok: true, deleted: true });
  }

  if (action === "comments" && method === "GET") {
    const rows = await db.prepare("SELECT id,author_uid,created_at,payload FROM comments WHERE post_id=? ORDER BY created_at ASC LIMIT 100").bind(postId)
      .all<{id:string;author_uid:string;created_at:string;payload:string}>();
    const comments = [];
    for (const row of rows.results) {
      if (await blocked(db, user.uid, row.author_uid)) continue;
      const liked = await db.prepare("SELECT 1 FROM comment_likes WHERE comment_id=? AND user_uid=?").bind(row.id,user.uid).first();
      const likeCount = await db.prepare("SELECT COUNT(*) AS count FROM comment_likes WHERE comment_id=?").bind(row.id).first<{count:number}>();
      const payload = await sanitizeD1AuthorFields(db,user.uid,row.author_uid,parseObject(row.payload),isStaff);
      comments.push({ id: row.id, ...payload, likedByMe: Boolean(liked), likesCount: Number(likeCount?.count ?? 0), createdAt: row.created_at });
    }
    return json({ ok: true, comments });
  }

  if (action === "comments" && method === "POST") {
    const body = await request.json().catch(() => null) as Record<string, unknown> | null;
    const text = typeof body?.text === "string" ? body.text.trim() : "";
    if (!text || text.length > 1000) throw new HttpError(400, "INVALID_COMMENT", "Comment text must contain 1–1000 characters.");
    const id = crypto.randomUUID();
    const now = iso(deps.nowMs);
    const profileRow = await db.prepare("SELECT payload FROM public_profiles WHERE uid=?").bind(user.uid).first<{payload:string}>();
    if (!profileRow) throw new HttpError(409, "PROFILE_REQUIRED", "Complete your profile before commenting.");
    const author = parseObject(profileRow.payload);
    let reply: Record<string, unknown> = {};
    if (typeof body?.replyToCommentId === "string" && body.replyToCommentId.trim()) {
      const parent = await db.prepare("SELECT author_uid,payload FROM comments WHERE id=? AND post_id=?").bind(body.replyToCommentId.trim(),postId).first<{author_uid:string;payload:string}>();
      if (!parent || await blocked(db,user.uid,parent.author_uid)) throw new HttpError(400, "INVALID_REPLY", "The comment you are replying to is unavailable.");
      const parentPayload = parseObject(parent.payload);
      reply = {
        replyToCommentId: body.replyToCommentId.trim(),
        replyToAuthorName: String(parentPayload.authorName ?? "").slice(0,80),
        replyToText: String(parentPayload.text ?? "").slice(0,240),
      };
    }
    const payload = { postId, userId: user.uid, authorId: user.uid, authorName: String(author.displayName ?? "").slice(0,80), authorPhoto: typeof author.photoStoragePath === "string" ? author.photoStoragePath : null, text, likedByUids: [], ...reply };
    await db.batch([
      db.prepare("INSERT INTO comments(id,post_id,author_uid,created_at,payload) VALUES(?,?,?,?,?)").bind(id,postId,user.uid,now,JSON.stringify(payload)),
      db.prepare("UPDATE posts SET updated_at=?,payload=json_set(payload,'$.commentCount',COALESCE(json_extract(payload,'$.commentCount'),0)+1) WHERE id=?").bind(now,postId),
    ]);
    return json({ ok: true, comment: { id, ...payload, createdAt: now } }, 201);
  }

  throw new HttpError(405, "METHOD_NOT_ALLOWED", "Method not allowed for this post route.");
}

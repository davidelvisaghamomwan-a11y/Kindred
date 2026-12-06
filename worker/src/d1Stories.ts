import { extractBearerToken, verifyFirebaseIdToken } from "./firebaseAuth.ts";
import { HttpError } from "./types.ts";
import { sanitizeD1AuthorFields } from "./d1Posts.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

interface StoryDeps {
  nowMs: number;
  nowSec?: () => number;
  fetcher?: typeof fetch;
  overrideKeyByKid?: (kid: string) => Promise<CryptoKey | null>;
  isStaff?: (uid: string, email?: string, emailVerified?: boolean) => Promise<boolean>;
}
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), {
  status, headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" },
});
const iso = (ms: number) => new Date(ms).toISOString();
const STORY_TTL_MS = 86_400_000;
function parse(value: unknown): Record<string, unknown> {
  if (typeof value !== "string") return {};
  try { const data = JSON.parse(value); return data && typeof data === "object" && !Array.isArray(data) ? data : {}; } catch { return {}; }
}
export function isD1StoryStorageKey(uid: string, value: unknown): value is string {
  return typeof value === "string" && value.length <= 1024 && value.startsWith(`users/${uid}/stories/`) &&
    !value.includes("..") && !value.includes("//") && !value.includes("\\") && !value.startsWith("/") &&
    !/^data:/i.test(value) && !/^https?:\/\//i.test(value) &&
    value.split("/").every(part => /^[A-Za-z0-9._-]+$/.test(part) && part !== "." && part !== "..");
}
export function d1StoryIsActive(expiresAtMs: unknown, nowMs: number): boolean {
  return typeof expiresAtMs === "number" && Number.isFinite(expiresAtMs) && expiresAtMs > nowMs;
}
export async function getD1HighlightedStoryMediaKeys(db: D1Database, ownerUid: string): Promise<Set<string>> {
  const rows = await db.prepare("SELECT payload FROM story_highlights WHERE owner_uid=?").bind(ownerUid).all<{payload:string}>();
  const keys = new Set<string>();
  for (const row of rows.results) {
    const highlight = parse(row.payload);
    if (isD1StoryStorageKey(ownerUid,highlight.coverStoragePath)) keys.add(highlight.coverStoragePath);
    if (!Array.isArray(highlight.storyItems)) continue;
    for (const item of highlight.storyItems) {
      if (!item || typeof item !== "object" || Array.isArray(item)) continue;
      const story = item as Record<string,unknown>;
      if (isD1StoryStorageKey(ownerUid,story.mediaStoragePath)) keys.add(story.mediaStoragePath);
      if (isD1StoryStorageKey(ownerUid,story.thumbnailStoragePath)) keys.add(story.thumbnailStoragePath);
    }
  }
  return keys;
}
async function authenticate(request: Request, env: Env, deps: StoryDeps): Promise<VerifiedFirebaseUser> {
  if (!env.FIREBASE_PROJECT_ID?.trim()) throw new HttpError(500, "SERVER_MISCONFIGURED", "Firebase project is not configured.");
  return verifyFirebaseIdToken(extractBearerToken(request), {
    projectId: env.FIREBASE_PROJECT_ID, nowSec: deps.nowSec?.(), fetcher: deps.fetcher, overrideKeyByKid: deps.overrideKeyByKid,
  });
}
async function isStaff(deps: StoryDeps, user: VerifiedFirebaseUser): Promise<boolean> {
  return deps.isStaff ? deps.isStaff(user.uid, user.email, user.emailVerified) : false;
}
async function isBlocked(db: D1Database, a: string, b: string): Promise<boolean> {
  return Boolean(await db.prepare("SELECT 1 FROM blocks WHERE (blocker_uid=? AND blocked_uid=?) OR (blocker_uid=? AND blocked_uid=?) LIMIT 1").bind(a,b,b,a).first());
}
async function canReadAuthor(db: D1Database, viewer: string, owner: string, staff: boolean): Promise<boolean> {
  if (viewer === owner || staff) return true;
  if (await isBlocked(db,viewer,owner)) return false;
  const p = await db.prepare("SELECT photos_visibility,videos_visibility,info_visibility,discoverable,suspended FROM public_profiles WHERE uid=?").bind(owner).first<{
    photos_visibility:string;videos_visibility:string;info_visibility:string;discoverable:number;suspended:number;
  }>();
  if (!p || p.suspended === 1) return false;
  const privateAccount = p.photos_visibility !== "EVERYONE" && p.videos_visibility !== "EVERYONE" && p.info_visibility !== "EVERYONE";
  if (!privateAccount && p.discoverable !== 0) return true;
  return Boolean(await db.prepare("SELECT 1 FROM follows WHERE follower_uid=? AND following_uid=?").bind(viewer,owner).first());
}
async function canReadStory(db: D1Database, viewer: string, story: {author_uid:string;test_community_id:string|null}, staff: boolean): Promise<boolean> {
  if (staff) return true;
  if (await isBlocked(db,viewer,story.author_uid)) return false;
  if (!await canReadAuthor(db,viewer,story.author_uid,false)) return false;
  if (story.test_community_id) {
    const member = await db.prepare("SELECT 1 FROM test_community_members WHERE community_id=? AND user_uid=?").bind(story.test_community_id,viewer).first();
    if (!member) return false;
  }
  return true;
}
export async function handleD1StoryRequest(request: Request, env: Env, deps: StoryDeps): Promise<Response> {
  if (!env.DB) throw new HttpError(503,"D1_NOT_CONFIGURED","D1 database binding DB is not available.");
  const user = await authenticate(request,env,deps);
  const db = env.DB, url = new URL(request.url), path = url.pathname, method = request.method.toUpperCase();
  const staff = await isStaff(deps,user);

  if (path === "/v1/stories" && method === "POST") {
    const body = await request.json().catch(()=>null) as Record<string,unknown>|null;
    if (!body || typeof body !== "object" || Array.isArray(body)) throw new HttpError(400,"INVALID_BODY","A story object is required.");
    const profileRow = await db.prepare("SELECT payload FROM public_profiles WHERE uid=?").bind(user.uid).first<{payload:string}>();
    if (!profileRow) throw new HttpError(409,"PROFILE_REQUIRED","Complete your profile before posting a story.");
    const profile = parse(profileRow.payload);
    if (profile.suspended === true) throw new HttpError(403,"ACCOUNT_SUSPENDED","This account cannot publish stories.");
    const mediaType = typeof body.mediaType === "string" ? body.mediaType.toUpperCase() : "";
    if (mediaType !== "PHOTO" && mediaType !== "VIDEO") throw new HttpError(400,"INVALID_MEDIA_TYPE","Stories must be a photo or video.");
    if (!isD1StoryStorageKey(user.uid,body.mediaStoragePath)) throw new HttpError(400,"INVALID_MEDIA_REFERENCE","Story media must use your own R2 stories folder.");
    if (body.thumbnailStoragePath != null && !isD1StoryStorageKey(user.uid,body.thumbnailStoragePath)) throw new HttpError(400,"INVALID_MEDIA_REFERENCE","Story thumbnail must use your own R2 stories folder.");
    if (typeof body.mediaDataUrl === "string" && /^data:/i.test(body.mediaDataUrl)) throw new HttpError(413,"INLINE_MEDIA_NOT_ALLOWED","Upload story media to Cloudflare R2 first.");
    if (typeof body.caption === "string" && body.caption.length > 300) throw new HttpError(400,"CAPTION_TOO_LONG","Story captions cannot exceed 300 characters.");
    const mediaKey = body.mediaStoragePath;
    if (!await env.KINDRED_PUBLIC.head(mediaKey)) throw new HttpError(400,"MEDIA_NOT_FOUND","Story media was not found in your public R2 bucket.");
    const thumbnailKey = typeof body.thumbnailStoragePath === "string" ? body.thumbnailStoragePath : null;
    if (thumbnailKey && !await env.KINDRED_PUBLIC.head(thumbnailKey)) throw new HttpError(400,"MEDIA_NOT_FOUND","Story thumbnail was not found in your public R2 bucket.");
    const id = crypto.randomUUID(), now = deps.nowMs, expiresAtMs = now + STORY_TTL_MS;
    const payload = {
      userId:user.uid, authorName:String(profile.displayName??"").slice(0,40),
      authorPhoto:typeof profile.photoStoragePath==="string"?profile.photoStoragePath:null,
      authorCountry:typeof profile.country==="string"?profile.country:null,
      mediaType, mediaStoragePath:mediaKey, thumbnailStoragePath:thumbnailKey,
      caption:typeof body.caption==="string"?body.caption:null,
      mediaDurationSec:Math.max(0,Math.min(3600,Number(body.mediaDurationSec??0)||0)),
      chunkCount:0, viewerUids:[], likedByUids:[], expiresAtMs,
      isTestAccount:profile.isTestAccount===true,
      testCommunityId:typeof profile.testCommunityId==="string"?profile.testCommunityId:"",
      createdAt:iso(now),
    };
    await db.batch([
      db.prepare("INSERT INTO stories(id,author_uid,media_type,expires_at,expires_at_ms,test_community_id,created_at,payload) VALUES(?,?,?,?,?,?,?,?)")
        .bind(id,user.uid,mediaType,iso(expiresAtMs),expiresAtMs,payload.testCommunityId||null,iso(now),JSON.stringify(payload)),
      db.prepare("INSERT INTO story_views(story_id,viewer_uid,viewed_at) VALUES(?,?,?)").bind(id,user.uid,iso(now)),
    ]);
    return json({ok:true,id,story:payload},201);
  }

  if (path === "/v1/stories" && method === "GET") {
    const authorUid = url.searchParams.get("authorUid")?.trim() || null;
    if (authorUid && authorUid.length > 128) throw new HttpError(400,"INVALID_AUTHOR","Invalid story author.");
    const rows = await db.prepare(
      `SELECT id,author_uid,test_community_id,expires_at_ms,created_at,payload FROM stories WHERE expires_at_ms>? ${authorUid ? "AND author_uid=?" : ""} ORDER BY created_at DESC LIMIT 100`
    ).bind(deps.nowMs,...(authorUid?[authorUid]:[])).all<{id:string;author_uid:string;test_community_id:string|null;expires_at_ms:number;created_at:string;payload:string}>();
    const stories = [];
    for (const row of rows.results) {
      if (!await canReadStory(db,user.uid,row,staff)) continue;
      const viewed = await db.prepare("SELECT 1 FROM story_views WHERE story_id=? AND viewer_uid=?").bind(row.id,user.uid).first();
      const liked = await db.prepare("SELECT 1 FROM story_likes WHERE story_id=? AND user_uid=?").bind(row.id,user.uid).first();
      const views = await db.prepare("SELECT COUNT(*) AS count FROM story_views WHERE story_id=?").bind(row.id).first<{count:number}>();
      const likes = await db.prepare("SELECT COUNT(*) AS count FROM story_likes WHERE story_id=?").bind(row.id).first<{count:number}>();
      const payload = await sanitizeD1AuthorFields(db,user.uid,row.author_uid,parse(row.payload),staff);
      stories.push({id:row.id,...payload,viewedByMe:Boolean(viewed),likedByMe:Boolean(liked),viewCount:Number(views?.count??0),likeCount:Number(likes?.count??0),createdAt:row.created_at});
    }
    return json({ok:true,stories});
  }

  const match = path.match(/^\/v1\/stories\/([^/]+)(?:\/(view|like))?$/);
  if (!match) throw new HttpError(404,"NOT_FOUND","Story route not found.");
  const id = decodeURIComponent(match[1]);
  if (!id || id.length>128) throw new HttpError(400,"INVALID_STORY_ID","Invalid story identifier.");
  const action = match[2]??"";
  const story = await db.prepare("SELECT id,author_uid,test_community_id,expires_at_ms,created_at,payload FROM stories WHERE id=?").bind(id)
    .first<{id:string;author_uid:string;test_community_id:string|null;expires_at_ms:number;created_at:string;payload:string}>();
  if (!story || !d1StoryIsActive(story.expires_at_ms,deps.nowMs)) throw new HttpError(404,"NOT_FOUND","Story not found.");
  if (!await canReadStory(db,user.uid,story,staff)) throw new HttpError(404,"NOT_FOUND","Story not found.");

  if (action === "view" && method === "POST") {
    await db.prepare("INSERT OR IGNORE INTO story_views(story_id,viewer_uid,viewed_at) VALUES(?,?,?)").bind(id,user.uid,iso(deps.nowMs)).run();
    const count = await db.prepare("SELECT COUNT(*) AS count FROM story_views WHERE story_id=?").bind(id).first<{count:number}>();
    return json({ok:true,viewed:true,viewCount:Number(count?.count??0)});
  }
  if (action === "like" && method === "PUT") {
    const body = await request.json().catch(()=>null) as {liked?:unknown}|null;
    if (!body || typeof body.liked!=="boolean") throw new HttpError(400,"INVALID_BODY","A boolean liked value is required.");
    if (body.liked) await db.prepare("INSERT OR IGNORE INTO story_likes(story_id,user_uid,created_at) VALUES(?,?,?)").bind(id,user.uid,iso(deps.nowMs)).run();
    else await db.prepare("DELETE FROM story_likes WHERE story_id=? AND user_uid=?").bind(id,user.uid).run();
    const count = await db.prepare("SELECT COUNT(*) AS count FROM story_likes WHERE story_id=?").bind(id).first<{count:number}>();
    return json({ok:true,liked:body.liked,likeCount:Number(count?.count??0)});
  }
  if (!action && method === "DELETE") {
    if (story.author_uid!==user.uid && !staff) throw new HttpError(403,"FORBIDDEN","Only the story owner or authorised staff can delete this story.");
    const payload = parse(story.payload);
    const keys = [payload.mediaStoragePath,payload.thumbnailStoragePath].filter((x):x is string=>typeof x==="string"&&isD1StoryStorageKey(story.author_uid,x));
    const highlightedKeys = await getD1HighlightedStoryMediaKeys(db,story.author_uid);
    const removableKeys = keys.filter(key=>!highlightedKeys.has(key));
    await db.prepare("DELETE FROM stories WHERE id=?").bind(id).run();
    if (removableKeys.length) await env.KINDRED_PUBLIC.delete(removableKeys);
    if (story.author_uid!==user.uid && staff) {
      const now=iso(deps.nowMs);
      await db.batch([
        db.prepare("INSERT INTO admin_activity_log(id,actor_uid,target_uid,created_at,payload) VALUES(?,?,?,?,?)").bind(crypto.randomUUID(),user.uid,story.author_uid,now,JSON.stringify({action:"DELETE_STORY",contentId:id,contentType:"STORY"})),
        db.prepare("INSERT INTO moderation_notices(id,target_uid,moderator_uid,is_read,created_at,payload) VALUES(?,?,?,?,?,?)").bind(crypto.randomUUID(),story.author_uid,user.uid,0,now,JSON.stringify({contentType:"STORY",contentId:id,reason:"Removed by moderation"})),
      ]);
    }
    return json({ok:true,deleted:true});
  }
  throw new HttpError(405,"METHOD_NOT_ALLOWED","Method not allowed for this story route.");
}

/** Purges expired story rows and their owner-scoped public R2 media in bounded batches. */
export async function purgeExpiredD1Stories(env: Env, nowMs: number, batchSize = 100): Promise<number> {
  if (!env.DB) return 0;
  const limit = Math.max(1, Math.min(250, Math.floor(batchSize)));
  const rows = await env.DB.prepare(
    "SELECT id,author_uid,payload FROM stories WHERE expires_at_ms<=? ORDER BY expires_at_ms ASC LIMIT ?"
  ).bind(nowMs,limit).all<{id:string;author_uid:string;payload:string}>();
  let purged = 0;
  for (const row of rows.results) {
    const payload = parse(row.payload);
    const keys = [payload.mediaStoragePath,payload.thumbnailStoragePath]
      .filter((key): key is string => isD1StoryStorageKey(row.author_uid,key));
    try {
      const highlightedKeys = await getD1HighlightedStoryMediaKeys(env.DB,row.author_uid);
      const removableKeys = keys.filter(key=>!highlightedKeys.has(key));
      if (removableKeys.length) await env.KINDRED_PUBLIC.delete(removableKeys);
      await env.DB.prepare("DELETE FROM stories WHERE id=? AND expires_at_ms<=?").bind(row.id,nowMs).run();
      purged++;
    } catch {
      // Keep the expired row for the next scheduled retry if R2 cleanup fails.
    }
  }
  return purged;
}

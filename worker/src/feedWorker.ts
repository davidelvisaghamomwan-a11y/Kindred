import type { Env } from "./types.ts";
import type { FirebaseAdminBackend, FirestoreDocument } from "./firebaseAdmin.ts";
import { parseJsonStringArray, parseProfileRow } from "./d1Utils.ts";

const STRIPPED_LOCATION_KEYS = new Set([
  "cityLabel",
  "country",
  "authorCity",
  "authorCountry",
  "location",
]);

function stripLocationTags<T extends Record<string, unknown>>(item: T): Record<string, unknown> {
  const cleaned: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(item)) {
    if (!STRIPPED_LOCATION_KEYS.has(k)) {
      cleaned[k] = v;
    }
  }
  return cleaned;
}

export async function handleFeedRequest(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname;

  const corsHeaders = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization",
    "Cache-Control": "public, max-age=30",
  };

  if (request.method === "OPTIONS") {
    return new Response(null, { headers: corsHeaders });
  }

  try {
    // Primary D1 backing when DB is bound
    if (env.DB) {
      if (path.includes("/reels")) {
        const rows = await env.DB
          .prepare(`SELECT * FROM video_reels ORDER BY created_at_ms DESC LIMIT 30`)
          .all<Record<string, unknown>>();
        const reels = rows.results.map((row) =>
          stripLocationTags({
            id: String(row.id ?? ""),
            userId: String(row.user_id ?? ""),
            authorName: String(row.author_name ?? ""),
            authorUsername: String(row.author_username ?? ""),
            authorPhotoUrl: String(row.author_photo_url ?? ""),
            authorVerified: Boolean(row.author_verified),
            caption: String(row.caption ?? ""),
            videoUrl: String(row.video_url ?? ""),
            videoStoragePath: String(row.video_storage_path ?? ""),
            thumbnailUrl: String(row.thumbnail_url ?? ""),
            likeCount: Number(row.like_count ?? 0),
            commentCount: Number(row.comment_count ?? 0),
            saveCount: Number(row.save_count ?? 0),
            createdAtMs: Number(row.created_at_ms ?? 0),
          })
        );
        return new Response(JSON.stringify(reels), {
          status: 200,
          headers: { "Content-Type": "application/json", ...corsHeaders },
        });
      }

      if (path.includes("/discovery")) {
        const rows = await env.DB
          .prepare(`SELECT * FROM profiles WHERE discoverable = 1 AND suspended = 0 ORDER BY updated_at_ms DESC LIMIT 30`)
          .all<Record<string, unknown>>();
        const profiles = rows.results.map((r) => stripLocationTags(parseProfileRow(r)));
        return new Response(JSON.stringify(profiles), {
          status: 200,
          headers: { "Content-Type": "application/json", ...corsHeaders },
        });
      }

      const rows = await env.DB
        .prepare(`SELECT * FROM feed_posts ORDER BY created_at_ms DESC LIMIT 30`)
        .all<Record<string, unknown>>();
      const posts = rows.results.map((row) =>
        stripLocationTags({
          id: String(row.id ?? ""),
          postId: String(row.post_id ?? ""),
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
          likeCount: Number(row.like_count ?? 0),
          commentCount: Number(row.comment_count ?? 0),
          saveCount: Number(row.save_count ?? 0),
          createdAtMs: Number(row.created_at_ms ?? 0),
        })
      );
      return new Response(JSON.stringify(posts), {
        status: 200,
        headers: { "Content-Type": "application/json", ...corsHeaders },
      });
    }

    if (!env.FEED_KV) {
      return new Response(JSON.stringify([]), {
        status: 200,
        headers: { "Content-Type": "application/json", ...corsHeaders },
      });
    }

    let kvKey = "feed_posts";
    if (path.includes("/reels")) {
      kvKey = "video_reels";
    } else if (path.includes("/discovery")) {
      kvKey = "discovery_profiles";
    }

    const cachedJson = await env.FEED_KV.get(kvKey);
    if (!cachedJson) {
      return new Response(JSON.stringify([]), {
        status: 200,
        headers: { "Content-Type": "application/json", ...corsHeaders },
      });
    }

    let sanitizedBody = cachedJson;
    try {
      const parsed: unknown = JSON.parse(cachedJson);
      if (Array.isArray(parsed)) {
        sanitizedBody = JSON.stringify(
          parsed.map((entry) =>
            entry && typeof entry === "object"
              ? stripLocationTags(entry as Record<string, unknown>)
              : entry
          )
        );
      }
    } catch {
      // Fall back to raw cached payload if it is not a JSON array.
    }

    return new Response(sanitizedBody, {
      status: 200,
      headers: { "Content-Type": "application/json", ...corsHeaders },
    });
  } catch (err: unknown) {
    const message = err instanceof Error ? err.message : "Internal Worker Error";
    return new Response(JSON.stringify({ error: message }), {
      status: 500,
      headers: { "Content-Type": "application/json", ...corsHeaders },
    });
  }
}

export async function refreshFeedSnapshots(env: Env, backend?: FirebaseAdminBackend): Promise<void> {
  if (!env.FEED_KV) return;

  try {
    if (env.DB) {
      const [feedRows, reelRows, profileRows] = await Promise.all([
        env.DB.prepare(`SELECT * FROM feed_posts ORDER BY created_at_ms DESC LIMIT 30`).all<Record<string, unknown>>(),
        env.DB.prepare(`SELECT * FROM video_reels ORDER BY created_at_ms DESC LIMIT 30`).all<Record<string, unknown>>(),
        env.DB.prepare(`SELECT * FROM profiles WHERE discoverable = 1 AND suspended = 0 ORDER BY updated_at_ms DESC LIMIT 30`).all<Record<string, unknown>>(),
      ]);
      await env.FEED_KV.put("feed_posts", JSON.stringify(feedRows.results), { expirationTtl: 86400 });
      await env.FEED_KV.put("video_reels", JSON.stringify(reelRows.results), { expirationTtl: 86400 });
      await env.FEED_KV.put("discovery_profiles", JSON.stringify(profileRows.results.map(parseProfileRow)), { expirationTtl: 86400 });
      return;
    }

    if (!backend) return;

    const feedDocs = await backend.runQuery({
      collectionId: "feedPosts",
      limit: 30,
      orderBy: [{ field: "createdAt", direction: "DESCENDING" }],
    }).catch(() => [] as FirestoreDocument[]);
    await env.FEED_KV.put(
      "feed_posts",
      JSON.stringify(feedDocs.map((doc) => stripLocationTags({ id: doc.id, ...doc.data }))),
      { expirationTtl: 86400 }
    );

    const reelDocs = await backend.runQuery({
      collectionId: "videoPosts",
      limit: 30,
      orderBy: [{ field: "createdAt", direction: "DESCENDING" }],
    }).catch(() => [] as FirestoreDocument[]);
    await env.FEED_KV.put(
      "video_reels",
      JSON.stringify(reelDocs.map((doc) => stripLocationTags({ id: doc.id, ...doc.data }))),
      { expirationTtl: 86400 }
    );

    const profileDocs = await backend.runQuery({
      collectionId: "publicProfiles",
      filters: [{ field: "discoverable", op: "EQUAL", value: true }],
      limit: 30,
    }).catch(() => [] as FirestoreDocument[]);
    await env.FEED_KV.put(
      "discovery_profiles",
      JSON.stringify(profileDocs.map((doc) => stripLocationTags({ userId: doc.id, ...doc.data }))),
      { expirationTtl: 86400 }
    );
  } catch (e) {
    console.warn("refreshFeedSnapshots warning: unable to snapshot to KV", e);
  }
}

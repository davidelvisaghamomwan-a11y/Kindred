import type { Env } from "./types.ts";
import type { FirebaseAdminBackend, FirestoreDocument } from "./firebaseAdmin.ts";

export async function handleFeedRequest(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname;

  const corsHeaders = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization",
    "Cache-Control": "public, max-age=60",
  };

  if (request.method === "OPTIONS") {
    return new Response(null, { headers: corsHeaders });
  }

  if (!env.FEED_KV) {
    return new Response(JSON.stringify([]), {
      status: 200,
      headers: { "Content-Type": "application/json", ...corsHeaders },
    });
  }

  try {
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

    return new Response(cachedJson, {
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

/**
 * Periodically called (e.g. by scheduled cron) using the Worker's Firebase Admin
 * service account to snapshot public feed items, video reels, and discovery profiles
 * into FEED_KV without the Android client needing direct Firestore reads.
 */
export async function refreshFeedSnapshots(env: Env, backend: FirebaseAdminBackend): Promise<void> {
  if (!env.FEED_KV) return;

  try {
    // 1. Snapshot Public Feed Posts
    const feedDocs = await backend.runQuery({
      collectionId: "feedPosts",
      limit: 30,
      orderByField: "createdAt",
      orderDirection: "DESCENDING",
    }).catch(() => [] as FirestoreDocument[]);

    const feedPosts = feedDocs.map((doc) => ({
      id: doc.id,
      ...doc.data,
    }));
    await env.FEED_KV.put("feed_posts", JSON.stringify(feedPosts), { expirationTtl: 86400 });

    // 2. Snapshot Public Video Reels
    const reelDocs = await backend.runQuery({
      collectionId: "videoPosts",
      limit: 30,
      orderByField: "createdAt",
      orderDirection: "DESCENDING",
    }).catch(() => [] as FirestoreDocument[]);

    const videoReels = reelDocs.map((doc) => ({
      id: doc.id,
      ...doc.data,
    }));
    await env.FEED_KV.put("video_reels", JSON.stringify(videoReels), { expirationTtl: 86400 });

    // 3. Snapshot Discoverable Profiles
    const profileDocs = await backend.runQuery({
      collectionId: "publicProfiles",
      filters: [{ field: "discoverable", op: "EQUAL", value: true }],
      limit: 30,
    }).catch(() => [] as FirestoreDocument[]);

    const discoveryProfiles = profileDocs.map((doc) => ({
      userId: doc.id,
      ...doc.data,
    }));
    await env.FEED_KV.put("discovery_profiles", JSON.stringify(discoveryProfiles), { expirationTtl: 86400 });
  } catch (e) {
    console.warn("refreshFeedSnapshots warning: unable to snapshot to KV", e);
  }
}

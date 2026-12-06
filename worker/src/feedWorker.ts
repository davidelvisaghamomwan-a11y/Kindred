import type { Env } from "./types.ts";
import type { FirebaseAdminBackend } from "./firebaseAdmin.ts";

/**
 * The previous KV feed snapshot contained unfiltered user posts and profiles and
 * was publicly readable. Keep the optional Android offload on its Firestore
 * fallback until an authenticated, per-viewer privacy-filtered D1 feed is ready.
 */
export async function handleFeedRequest(request: Request, _env: Env): Promise<Response> {
  const corsHeaders = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization",
    "Cache-Control": "no-store",
  };

  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: corsHeaders });
  }

  return new Response(JSON.stringify({
    ok: false,
    error: "FEED_OFFLOAD_NOT_READY",
    message: "The authenticated, privacy-filtered feed endpoint is not ready. Use the existing app fallback.",
  }), {
    status: 503,
    headers: { "Content-Type": "application/json; charset=utf-8", ...corsHeaders },
  });
}

/**
 * Remove legacy unfiltered KV snapshots. This is intentionally a no-op when the
 * KV binding is absent; the live feed continues through the existing Firestore
 * repository until the D1 feed implementation has passed privacy tests.
 */
export async function refreshFeedSnapshots(env: Env, _backend: FirebaseAdminBackend): Promise<void> {
  if (!env.FEED_KV) return;
  await Promise.all([
    env.FEED_KV.delete("feed_posts"),
    env.FEED_KV.delete("video_reels"),
    env.FEED_KV.delete("discovery_profiles"),
  ]);
}

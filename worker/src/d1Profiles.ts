import {
  areUsersBlocked,
  asBoolInt,
  asCleanString,
  asOptionalInt,
  clampLimit,
  clampOffset,
  directConversationId,
  getBlockedUidSet,
  jsonOk,
  normalizeUsername,
  parseJsonStringArray,
  parseProfileRow,
  readJsonObject,
  requireDb,
  requireValidId,
  validateR2StoragePathOwnedOrEmpty,
  validateSafeMediaUrlOrEmpty,
} from "./d1Utils.ts";
import { encodeGeoHash } from "./geohash.ts";
import { HttpError } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

export async function handleProfileAndSocialGraphRoutes(
  request: Request,
  env: Env,
  user: VerifiedFirebaseUser,
  path: string,
  method: string,
  nowMs: number
): Promise<Response | null> {
  const db = requireDb(env);
  const url = new URL(request.url);

  // 1. Current user profile & preferences: GET / PUT /api/v1/profile/me
  if (path === "/api/v1/profile/me" && method === "GET") {
    const profileRow = await db
      .prepare(`SELECT * FROM profiles WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();
    const prefRow = await db
      .prepare(`SELECT * FROM user_preferences WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();

    return jsonOk({
      ok: true,
      profile: profileRow ? parseProfileRow(profileRow) : null,
      preferences: prefRow
        ? {
            userId: String(prefRow.user_id ?? user.uid),
            email: String(prefRow.email ?? ""),
            minAge: Number(prefRow.min_age ?? 18),
            maxAge: Number(prefRow.max_age ?? 55),
            maxDistanceKm: Number(prefRow.max_distance_km ?? 50),
            latitude: Number(prefRow.latitude ?? 0),
            longitude: Number(prefRow.longitude ?? 0),
            updatedAtMs: Number(prefRow.updated_at_ms ?? 0),
          }
        : null,
    });
  }

  if (path === "/api/v1/profile/me" && (method === "PUT" || method === "POST")) {
    const body = await readJsonObject(request);
    const existing = await db
      .prepare(`SELECT * FROM profiles WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();

    const prevUsername = existing ? String(existing.username ?? "").trim().toLowerCase() : "";
    const requestedUsernameRaw = body.username !== undefined ? body.username : prevUsername;
    const username = requestedUsernameRaw ? normalizeUsername(requestedUsernameRaw) : "";

    if (username) {
      const claimRow = await db
        .prepare(`SELECT user_id FROM usernames WHERE username_lower = ? LIMIT 1`)
        .bind(username)
        .first<{ user_id: string }>();
      if (claimRow && claimRow.user_id !== user.uid) {
        throw new HttpError(409, "USERNAME_TAKEN", `Username '@${username}' is already taken.`);
      }
    }

    const rawPhotos = Array.isArray(body.profilePhotos)
      ? body.profilePhotos.map((u, idx) => validateSafeMediaUrlOrEmpty(u, `profilePhotos[${idx}]`)).filter(Boolean)
      : existing
        ? parseJsonStringArray(existing.profile_photos_json)
        : [];
    const rawPaths = Array.isArray(body.photoStoragePaths)
      ? body.photoStoragePaths
          .map((p, idx) => validateR2StoragePathOwnedOrEmpty(p, user.uid, `photoStoragePaths[${idx}]`))
          .filter(Boolean)
      : existing
        ? parseJsonStringArray(existing.photo_storage_paths_json)
        : [];
    const interests = Array.isArray(body.interests)
      ? body.interests.filter((x): x is string => typeof x === "string").map((s) => s.trim()).filter(Boolean).slice(0, 20)
      : existing
        ? parseJsonStringArray(existing.interests_json)
        : [];

    const lat = typeof body.latitude === "number" && Number.isFinite(body.latitude) ? body.latitude : null;
    const lng = typeof body.longitude === "number" && Number.isFinite(body.longitude) ? body.longitude : null;
    const computedGeo = lat !== null && lng !== null ? encodeGeoHash(lat, lng, 7) : asCleanString(body.geohash, 16) || String(existing?.geohash ?? "");
    const geoCell = computedGeo ? computedGeo.slice(0, 4) : String(existing?.geohash_cell ?? "");

    const displayName = body.displayName !== undefined ? asCleanString(body.displayName, 80) : String(existing?.display_name ?? "");
    const pronouns = body.pronouns !== undefined ? asCleanString(body.pronouns, 40) : String(existing?.pronouns ?? "");
    const bio = body.bio !== undefined ? asCleanString(body.bio, 500) : String(existing?.bio ?? "");
    const profileLink = body.profileLink !== undefined ? asCleanString(body.profileLink, 300) : String(existing?.profile_link ?? "");
    const dateOfBirth = body.dateOfBirth !== undefined ? asCleanString(body.dateOfBirth, 32) : String(existing?.date_of_birth ?? "");
    const age = body.age !== undefined ? Math.max(18, Math.min(120, asOptionalInt(body.age, 18))) : Number(existing?.age ?? 18);
    const gender = body.gender !== undefined ? asCleanString(body.gender, 40) : String(existing?.gender ?? "");
    const interestedIn = body.interestedIn !== undefined ? asCleanString(body.interestedIn, 40) : String(existing?.interested_in ?? "Everyone");
    const lookingFor = body.lookingFor !== undefined ? asCleanString(body.lookingFor, 80) : String(existing?.looking_for ?? "Long-term partner");
    const accountPrivacy = body.accountPrivacy !== undefined ? asCleanString(body.accountPrivacy, 24) : String(existing?.account_privacy ?? "PUBLIC");
    const photosVisibility = body.photosVisibility !== undefined ? asCleanString(body.photosVisibility, 24) : String(existing?.photos_visibility ?? "PUBLIC");
    const videosVisibility = body.videosVisibility !== undefined ? asCleanString(body.videosVisibility, 24) : String(existing?.videos_visibility ?? "PUBLIC");
    const infoVisibility = body.infoVisibility !== undefined ? asCleanString(body.infoVisibility, 24) : String(existing?.info_visibility ?? "PUBLIC");
    const hideOnlineStatus = body.hideOnlineStatus !== undefined ? asBoolInt(body.hideOnlineStatus) : Number(existing?.hide_online_status ?? 0);
    const discoverable = body.discoverable !== undefined ? asBoolInt(body.discoverable, true) : (existing ? Number(existing.discoverable ?? 1) : 1);
    const profileCompleted = body.profileCompleted !== undefined ? asBoolInt(body.profileCompleted, true) : (existing ? Number(existing.profile_completed ?? 1) : 1);
    const createdAtMs = existing ? Number(existing.created_at_ms ?? nowMs) : nowMs;

    const stmts = [
      db
        .prepare(
          `INSERT INTO profiles (
            user_id, display_name, username, pronouns, bio, profile_link, date_of_birth,
            age, gender, interested_in, looking_for, interests_json, profile_photos_json,
            photo_storage_paths_json, geohash, geohash_cell, account_privacy,
            photos_visibility, videos_visibility, info_visibility, hide_online_status,
            discoverable, profile_completed, suspended, is_verified, verified_tier,
            verified_at_ms, followers_count, following_count, account_type, test_community_id,
            updated_at_ms, created_at_ms
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          ON CONFLICT(user_id) DO UPDATE SET
            display_name = excluded.display_name,
            username = excluded.username,
            pronouns = excluded.pronouns,
            bio = excluded.bio,
            profile_link = excluded.profile_link,
            date_of_birth = excluded.date_of_birth,
            age = excluded.age,
            gender = excluded.gender,
            interested_in = excluded.interested_in,
            looking_for = excluded.looking_for,
            interests_json = excluded.interests_json,
            profile_photos_json = excluded.profile_photos_json,
            photo_storage_paths_json = excluded.photo_storage_paths_json,
            geohash = excluded.geohash,
            geohash_cell = excluded.geohash_cell,
            account_privacy = excluded.account_privacy,
            photos_visibility = excluded.photos_visibility,
            videos_visibility = excluded.videos_visibility,
            info_visibility = excluded.info_visibility,
            hide_online_status = excluded.hide_online_status,
            discoverable = excluded.discoverable,
            profile_completed = excluded.profile_completed,
            updated_at_ms = excluded.updated_at_ms`
        )
        .bind(
          user.uid,
          displayName,
          username,
          pronouns,
          bio,
          profileLink,
          dateOfBirth,
          age,
          gender,
          interestedIn,
          lookingFor,
          JSON.stringify(interests),
          JSON.stringify(rawPhotos),
          JSON.stringify(rawPaths),
          computedGeo,
          geoCell,
          accountPrivacy,
          photosVisibility,
          videosVisibility,
          infoVisibility,
          hideOnlineStatus,
          discoverable,
          profileCompleted,
          Number(existing?.suspended ?? 0),
          Number(existing?.is_verified ?? 0),
          String(existing?.verified_tier ?? ""),
          existing?.verified_at_ms ?? null,
          Number(existing?.followers_count ?? 0),
          Number(existing?.following_count ?? 0),
          String(existing?.account_type ?? "GENUINE"),
          String(existing?.test_community_id ?? ""),
          nowMs,
          createdAtMs
        ),
    ];

    if (prevUsername && prevUsername !== username) {
      stmts.push(
        db.prepare(`DELETE FROM usernames WHERE username_lower = ? AND user_id = ?`).bind(prevUsername, user.uid)
      );
    }
    if (username) {
      stmts.push(
        db
          .prepare(
            `INSERT INTO usernames (username_lower, user_id, updated_at_ms) VALUES (?, ?, ?)
             ON CONFLICT(username_lower) DO UPDATE SET user_id = excluded.user_id, updated_at_ms = excluded.updated_at_ms`
          )
          .bind(username, user.uid, nowMs)
      );
    }

    if (body.email !== undefined || body.minAge !== undefined || body.maxAge !== undefined || body.maxDistanceKm !== undefined || (lat !== null && lng !== null)) {
      const existingPref = await db
        .prepare(`SELECT * FROM user_preferences WHERE user_id = ? LIMIT 1`)
        .bind(user.uid)
        .first<Record<string, unknown>>();
      const emailVal = body.email !== undefined ? asCleanString(body.email, 200) : String(existingPref?.email ?? user.email ?? "");
      const minAgeVal = body.minAge !== undefined ? Math.max(18, asOptionalInt(body.minAge, 18)) : Number(existingPref?.min_age ?? 18);
      const maxAgeVal = body.maxAge !== undefined ? Math.min(120, asOptionalInt(body.maxAge, 55)) : Number(existingPref?.max_age ?? 55);
      const maxDistVal = body.maxDistanceKm !== undefined ? Math.max(1, Math.min(5000, asOptionalInt(body.maxDistanceKm, 50))) : Number(existingPref?.max_distance_km ?? 50);
      const finalLat = lat !== null ? lat : Number(existingPref?.latitude ?? 0);
      const finalLng = lng !== null ? lng : Number(existingPref?.longitude ?? 0);

      stmts.push(
        db
          .prepare(
            `INSERT INTO user_preferences (user_id, email, min_age, max_age, max_distance_km, latitude, longitude, updated_at_ms)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?)
             ON CONFLICT(user_id) DO UPDATE SET
               email = excluded.email,
               min_age = excluded.min_age,
               max_age = excluded.max_age,
               max_distance_km = excluded.max_distance_km,
               latitude = excluded.latitude,
               longitude = excluded.longitude,
               updated_at_ms = excluded.updated_at_ms`
          )
          .bind(user.uid, emailVal, minAgeVal, maxAgeVal, maxDistVal, finalLat, finalLng, nowMs)
      );
    }

    await db.batch(stmts);
    const updatedRow = await db.prepare(`SELECT * FROM profiles WHERE user_id = ? LIMIT 1`).bind(user.uid).first<Record<string, unknown>>();
    return jsonOk({ ok: true, profile: updatedRow ? parseProfileRow(updatedRow) : null });
  }

  // Username availability check: GET /api/v1/usernames/check?username=foo
  if (path === "/api/v1/usernames/check" && method === "GET") {
    const clean = normalizeUsername(url.searchParams.get("username") ?? "");
    if (!clean) {
      return jsonOk({ ok: true, available: false, reason: "Username is required." });
    }
    const row = await db
      .prepare(`SELECT user_id FROM usernames WHERE username_lower = ? LIMIT 1`)
      .bind(clean)
      .first<{ user_id: string }>();
    const available = !row || row.user_id === user.uid;
    return jsonOk({ ok: true, username: clean, available });
  }

  // Public profiles list / search: GET /api/v1/profiles?q=...&limit=...
  if (path === "/api/v1/profiles" && method === "GET") {
    const q = asCleanString(url.searchParams.get("q"), 80).toLowerCase();
    const limit = clampLimit(url.searchParams.get("limit"), 40, 100);
    const offset = clampOffset(url.searchParams.get("offset"));
    const blocked = await getBlockedUidSet(db, user.uid);

    const rows = q
      ? await db
          .prepare(
            `SELECT * FROM profiles
             WHERE suspended = 0 AND (LOWER(display_name) LIKE ? OR LOWER(username) LIKE ?)
             ORDER BY updated_at_ms DESC LIMIT ? OFFSET ?`
          )
          .bind(`%${q}%`, `%${q}%`, limit, offset)
          .all<Record<string, unknown>>()
      : await db
          .prepare(
            `SELECT * FROM profiles WHERE suspended = 0 ORDER BY updated_at_ms DESC LIMIT ? OFFSET ?`
          )
          .bind(limit, offset)
          .all<Record<string, unknown>>();

    const profiles = rows.results
      .map(parseProfileRow)
      .filter((p) => !blocked.has(String(p.userId)));
    return jsonOk({ ok: true, profiles });
  }

  // Discovery profiles + GeoHash: GET /api/v1/discovery
  if (path === "/api/v1/discovery" && method === "GET") {
    const limit = clampLimit(url.searchParams.get("limit"), 40, 100);
    const geohashCell = asCleanString(url.searchParams.get("geohashCell"), 8);
    const blocked = await getBlockedUidSet(db, user.uid);

    const rows = geohashCell
      ? await db
          .prepare(
            `SELECT * FROM profiles
             WHERE discoverable = 1 AND suspended = 0 AND user_id != ? AND geohash_cell = ?
             ORDER BY updated_at_ms DESC LIMIT ?`
          )
          .bind(user.uid, geohashCell, limit)
          .all<Record<string, unknown>>()
      : await db
          .prepare(
            `SELECT * FROM profiles
             WHERE discoverable = 1 AND suspended = 0 AND user_id != ?
             ORDER BY updated_at_ms DESC LIMIT ?`
          )
          .bind(user.uid, limit)
          .all<Record<string, unknown>>();

    const swipedRows = await db
      .prepare(`SELECT to_uid, liked, super_like, created_at_ms FROM swipes WHERE from_uid = ?`)
      .bind(user.uid)
      .all<Record<string, unknown>>();

    const candidates = rows.results
      .map(parseProfileRow)
      .filter((p) => !blocked.has(String(p.userId)));

    return jsonOk({
      ok: true,
      profiles: candidates,
      swipes: swipedRows.results.map((r) => ({
        toUid: String(r.to_uid ?? ""),
        liked: Boolean(r.liked),
        superLike: Boolean(r.super_like),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  // Single profile lookup: GET /api/v1/profiles/:uid
  if (path.startsWith("/api/v1/profiles/") && method === "GET") {
    const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/profiles/".length)), "uid");
    if (await areUsersBlocked(db, user.uid, targetUid)) {
      throw new HttpError(403, "USER_BLOCKED", "Profile is unavailable due to block settings.");
    }
    const row = await db
      .prepare(`SELECT * FROM profiles WHERE user_id = ? LIMIT 1`)
      .bind(targetUid)
      .first<Record<string, unknown>>();
    if (!row) {
      throw new HttpError(404, "PROFILE_NOT_FOUND", "Profile not found.");
    }
    return jsonOk({ ok: true, profile: parseProfileRow(row) });
  }

  // 2. Follow & Unfollow
  if (path === "/api/v1/follows" && method === "GET") {
    const scope = url.searchParams.get("scope") ?? "all";
    const limit = clampLimit(url.searchParams.get("limit"), 200, 500);
    const rows =
      scope === "me"
        ? await db
            .prepare(
              `SELECT f.*, p.display_name AS follower_name, p.profile_photos_json AS follower_photos_json
               FROM follows f
               LEFT JOIN profiles p ON p.user_id = f.follower_uid
               WHERE f.follower_uid = ? OR f.following_uid = ?
               ORDER BY f.created_at_ms DESC LIMIT ?`
            )
            .bind(user.uid, user.uid, limit)
            .all<Record<string, unknown>>()
        : await db
            .prepare(
              `SELECT f.*, p.display_name AS follower_name, p.profile_photos_json AS follower_photos_json
               FROM follows f
               LEFT JOIN profiles p ON p.user_id = f.follower_uid
               ORDER BY f.created_at_ms DESC LIMIT ?`
            )
            .bind(limit)
            .all<Record<string, unknown>>();

    return jsonOk({
      ok: true,
      follows: rows.results.map((r) => {
        const photos = parseJsonStringArray(r.follower_photos_json);
        return {
          id: String(r.id ?? ""),
          followerUid: String(r.follower_uid ?? ""),
          followingUid: String(r.following_uid ?? ""),
          followerName: String(r.follower_name ?? ""),
          followerPhoto: photos[0] ?? "",
          createdAtMs: Number(r.created_at_ms ?? 0),
        };
      }),
    });
  }

  if (path === "/api/v1/follows" && method === "POST") {
    const body = await readJsonObject(request);
    const targetUid = requireValidId(asCleanString(body.targetUid, 128), "targetUid");
    if (targetUid === user.uid) {
      throw new HttpError(400, "INVALID_TARGET", "Cannot follow yourself.");
    }
    if (await areUsersBlocked(db, user.uid, targetUid)) {
      throw new HttpError(403, "USER_BLOCKED", "Cannot follow a blocked user.");
    }
    const followId = `${user.uid}_${targetUid}`;
    const existing = await db.prepare(`SELECT 1 AS found FROM follows WHERE id = ? LIMIT 1`).bind(followId).first();
    if (!existing) {
      await db.batch([
        db
          .prepare(`INSERT INTO follows (id, follower_uid, following_uid, created_at_ms) VALUES (?, ?, ?, ?)`)
          .bind(followId, user.uid, targetUid, nowMs),
        db
          .prepare(`UPDATE profiles SET followers_count = followers_count + 1, updated_at_ms = ? WHERE user_id = ?`)
          .bind(nowMs, targetUid),
        db
          .prepare(`UPDATE profiles SET following_count = following_count + 1, updated_at_ms = ? WHERE user_id = ?`)
          .bind(nowMs, user.uid),
        db
          .prepare(
            `INSERT INTO notifications (id, user_id, actor_uid, notification_type, target_id, title, body, is_read, created_at_ms)
             VALUES (?, ?, ?, 'NEW_FOLLOWER', ?, 'New Follower', 'Started following you on Kindred.', 0, ?)`
          )
          .bind(`notif_follow_${followId}_${nowMs}`, targetUid, user.uid, user.uid, nowMs),
      ]);
    }
    return jsonOk({ ok: true, following: true, targetUid });
  }

  if (path.startsWith("/api/v1/follows/") && method === "DELETE") {
    const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/follows/".length)), "targetUid");
    const mode = url.searchParams.get("mode") ?? "unfollow";
    const followerUid = mode === "remove_follower" ? targetUid : user.uid;
    const followingUid = mode === "remove_follower" ? user.uid : targetUid;
    const followId = `${followerUid}_${followingUid}`;

    const existing = await db.prepare(`SELECT 1 AS found FROM follows WHERE id = ? LIMIT 1`).bind(followId).first();
    if (existing) {
      await db.batch([
        db.prepare(`DELETE FROM follows WHERE id = ?`).bind(followId),
        db
          .prepare(`UPDATE profiles SET followers_count = MAX(0, followers_count - 1), updated_at_ms = ? WHERE user_id = ?`)
          .bind(nowMs, followingUid),
        db
          .prepare(`UPDATE profiles SET following_count = MAX(0, following_count - 1), updated_at_ms = ? WHERE user_id = ?`)
          .bind(nowMs, followerUid),
      ]);
    }
    return jsonOk({ ok: true, following: false, followerUid, followingUid });
  }

  // 3. Friend Requests & Friendships
  if (path === "/api/v1/friend-requests" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM friend_requests WHERE from_uid = ? OR to_uid = ? ORDER BY updated_at_ms DESC LIMIT 100`)
      .bind(user.uid, user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      requests: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        fromUid: String(r.from_uid ?? ""),
        toUid: String(r.to_uid ?? ""),
        status: String(r.status ?? "PENDING"),
        message: String(r.message ?? ""),
        createdAtMs: Number(r.created_at_ms ?? 0),
        updatedAtMs: Number(r.updated_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/friend-requests" && method === "POST") {
    const body = await readJsonObject(request);
    const toUid = requireValidId(asCleanString(body.toUid, 128), "toUid");
    if (toUid === user.uid) {
      throw new HttpError(400, "INVALID_TARGET", "Cannot send friend request to yourself.");
    }
    if (await areUsersBlocked(db, user.uid, toUid)) {
      throw new HttpError(403, "USER_BLOCKED", "Cannot send friend request to blocked user.");
    }
    const id = `${user.uid}_${toUid}`;
    const msg = asCleanString(body.message, 300);
    await db
      .prepare(
        `INSERT INTO friend_requests (id, from_uid, to_uid, status, message, created_at_ms, updated_at_ms)
         VALUES (?, ?, ?, 'PENDING', ?, ?, ?)
         ON CONFLICT(from_uid, to_uid) DO UPDATE SET status = 'PENDING', message = excluded.message, updated_at_ms = excluded.updated_at_ms`
      )
      .bind(id, user.uid, toUid, msg, nowMs, nowMs)
      .run();
    return jsonOk({ ok: true, requestId: id, status: "PENDING" });
  }

  if (path.startsWith("/api/v1/friend-requests/") && method === "POST") {
    const rest = path.slice("/api/v1/friend-requests/".length);
    const [rawId, action] = rest.split("/");
    const reqId = requireValidId(decodeURIComponent(rawId ?? ""), "requestId");
    const row = await db
      .prepare(`SELECT * FROM friend_requests WHERE id = ? LIMIT 1`)
      .bind(reqId)
      .first<Record<string, unknown>>();
    if (!row) {
      throw new HttpError(404, "NOT_FOUND", "Friend request not found.");
    }
    const fromUid = String(row.from_uid ?? "");
    const toUid = String(row.to_uid ?? "");

    if (action === "accept") {
      if (toUid !== user.uid) {
        throw new HttpError(403, "FORBIDDEN", "Only the recipient can accept a friend request.");
      }
      const [userA, userB] = fromUid < toUid ? [fromUid, toUid] : [toUid, fromUid];
      const friendId = `${userA}_${userB}`;
      const mId = directConversationId(userA, userB);
      await db.batch([
        db.prepare(`UPDATE friend_requests SET status = 'ACCEPTED', updated_at_ms = ? WHERE id = ?`).bind(nowMs, reqId),
        db
          .prepare(`INSERT OR IGNORE INTO friendships (id, user_a, user_b, created_at_ms) VALUES (?, ?, ?, ?)`)
          .bind(friendId, userA, userB, nowMs),
        db
          .prepare(
            `INSERT OR IGNORE INTO matches (match_id, conversation_type, creator_uid, user_ids_json, created_at_ms, updated_at_ms)
             VALUES (?, 'DIRECT', ?, ?, ?, ?)`
          )
          .bind(mId, user.uid, JSON.stringify([userA, userB]), nowMs, nowMs),
        db
          .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, 'MEMBER', ?)`)
          .bind(mId, userA, nowMs),
        db
          .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, 'MEMBER', ?)`)
          .bind(mId, userB, nowMs),
      ]);
      return jsonOk({ ok: true, status: "ACCEPTED", friendshipId: friendId, matchId: mId });
    }

    if (action === "decline") {
      if (toUid !== user.uid && fromUid !== user.uid) {
        throw new HttpError(403, "FORBIDDEN", "You do not have permission to update this friend request.");
      }
      const nextStatus = toUid === user.uid ? "DECLINED" : "CANCELLED";
      await db
        .prepare(`UPDATE friend_requests SET status = ?, updated_at_ms = ? WHERE id = ?`)
        .bind(nextStatus, nowMs, reqId)
        .run();
      return jsonOk({ ok: true, status: nextStatus });
    }
  }

  if (path === "/api/v1/friends" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM friendships WHERE user_a = ? OR user_b = ? ORDER BY created_at_ms DESC LIMIT 200`)
      .bind(user.uid, user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      friendships: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        participantUids: [String(r.user_a ?? ""), String(r.user_b ?? "")],
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path.startsWith("/api/v1/friends/") && method === "DELETE") {
    const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/friends/".length)), "targetUid");
    const [userA, userB] = user.uid < targetUid ? [user.uid, targetUid] : [targetUid, user.uid];
    await db
      .prepare(`DELETE FROM friendships WHERE user_a = ? AND user_b = ?`)
      .bind(userA, userB)
      .run();
    return jsonOk({ ok: true, removed: true });
  }

  // 4. Blocks, Favorites, Profile Likes & Profile Views
  if (path === "/api/v1/blocks" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM blocks WHERE blocker_uid = ? ORDER BY created_at_ms DESC`)
      .bind(user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      blocks: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        blockerUid: String(r.blocker_uid ?? ""),
        blockedUid: String(r.blocked_uid ?? ""),
        blockedDisplayName: String(r.blocked_display_name ?? ""),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/blocks" && method === "POST") {
    const body = await readJsonObject(request);
    const blockedUid = requireValidId(asCleanString(body.blockedUid, 128), "blockedUid");
    if (blockedUid === user.uid) {
      throw new HttpError(400, "INVALID_TARGET", "Cannot block yourself.");
    }
    const displayName = asCleanString(body.blockedDisplayName, 80);
    const id = `${user.uid}_${blockedUid}`;
    const [userA, userB] = user.uid < blockedUid ? [user.uid, blockedUid] : [blockedUid, user.uid];
    await db.batch([
      db
        .prepare(
          `INSERT INTO blocks (id, blocker_uid, blocked_uid, blocked_display_name, created_at_ms)
           VALUES (?, ?, ?, ?, ?)
           ON CONFLICT(blocker_uid, blocked_uid) DO UPDATE SET blocked_display_name = excluded.blocked_display_name`
        )
        .bind(id, user.uid, blockedUid, displayName, nowMs),
      db.prepare(`DELETE FROM follows WHERE (follower_uid = ? AND following_uid = ?) OR (follower_uid = ? AND following_uid = ?)`).bind(user.uid, blockedUid, blockedUid, user.uid),
      db.prepare(`DELETE FROM friendships WHERE user_a = ? AND user_b = ?`).bind(userA, userB),
      db.prepare(`DELETE FROM favorites WHERE owner_uid = ? AND target_uid = ?`).bind(user.uid, blockedUid),
    ]);
    return jsonOk({ ok: true, blocked: true, blockedUid });
  }

  if (path.startsWith("/api/v1/blocks/") && method === "DELETE") {
    const blockedUid = requireValidId(decodeURIComponent(path.slice("/api/v1/blocks/".length)), "blockedUid");
    await db.prepare(`DELETE FROM blocks WHERE blocker_uid = ? AND blocked_uid = ?`).bind(user.uid, blockedUid).run();
    return jsonOk({ ok: true, blocked: false, blockedUid });
  }

  if (path === "/api/v1/favorites" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM favorites WHERE owner_uid = ? ORDER BY created_at_ms DESC`)
      .bind(user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      favorites: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        ownerUid: String(r.owner_uid ?? ""),
        targetUid: String(r.target_uid ?? ""),
        targetDisplayName: String(r.target_display_name ?? ""),
        targetPhotoUrl: String(r.target_photo_url ?? ""),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/favorites" && method === "POST") {
    const body = await readJsonObject(request);
    const targetUid = requireValidId(asCleanString(body.targetUid, 128), "targetUid");
    const id = `${user.uid}_${targetUid}`;
    const existing = await db.prepare(`SELECT 1 AS ok FROM favorites WHERE id = ? LIMIT 1`).bind(id).first();
    if (existing) {
      await db.prepare(`DELETE FROM favorites WHERE id = ?`).bind(id).run();
      return jsonOk({ ok: true, favorited: false, targetUid });
    }
    const targetName = asCleanString(body.targetDisplayName, 80);
    const targetPhoto = validateSafeMediaUrlOrEmpty(body.targetPhotoUrl, "targetPhotoUrl");
    await db
      .prepare(
        `INSERT INTO favorites (id, owner_uid, target_uid, target_display_name, target_photo_url, created_at_ms)
         VALUES (?, ?, ?, ?, ?, ?)`
      )
      .bind(id, user.uid, targetUid, targetName, targetPhoto, nowMs)
      .run();
    return jsonOk({ ok: true, favorited: true, targetUid });
  }

  if (path === "/api/v1/profile-likes" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM profile_likes WHERE to_uid = ? OR from_uid = ? ORDER BY created_at_ms DESC LIMIT 200`)
      .bind(user.uid, user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      likes: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        fromUid: String(r.from_uid ?? ""),
        toUid: String(r.to_uid ?? ""),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/profile-likes" && method === "POST") {
    const body = await readJsonObject(request);
    const targetUid = requireValidId(asCleanString(body.targetUid, 128), "targetUid");
    const id = `${user.uid}_${targetUid}`;
    const existing = await db.prepare(`SELECT 1 AS ok FROM profile_likes WHERE id = ? LIMIT 1`).bind(id).first();
    if (existing) {
      await db.prepare(`DELETE FROM profile_likes WHERE id = ?`).bind(id).run();
      return jsonOk({ ok: true, liked: false, targetUid });
    }
    await db
      .prepare(`INSERT INTO profile_likes (id, from_uid, to_uid, created_at_ms) VALUES (?, ?, ?, ?)`)
      .bind(id, user.uid, targetUid, nowMs)
      .run();
    return jsonOk({ ok: true, liked: true, targetUid });
  }

  if (path === "/api/v1/profile-views" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM profile_views WHERE viewed_uid = ? ORDER BY created_at_ms DESC LIMIT 100`)
      .bind(user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      views: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        viewerUid: String(r.viewer_uid ?? ""),
        viewedUid: String(r.viewed_uid ?? ""),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/profile-views" && method === "POST") {
    const body = await readJsonObject(request);
    const viewedUid = requireValidId(asCleanString(body.viewedUid, 128), "viewedUid");
    if (viewedUid !== user.uid) {
      const id = `pv_${user.uid}_${viewedUid}_${nowMs}`;
      await db
        .prepare(`INSERT INTO profile_views (id, viewer_uid, viewed_uid, created_at_ms) VALUES (?, ?, ?, ?)`)
        .bind(id, user.uid, viewedUid, nowMs)
        .run();
    }
    return jsonOk({ ok: true });
  }

  // 5. Swipes & Mutual Matching
  if (path === "/api/v1/discovery/swipe" && method === "POST") {
    const body = await readJsonObject(request);
    const targetUid = requireValidId(asCleanString(body.targetUid, 128), "targetUid");
    if (targetUid === user.uid) {
      throw new HttpError(400, "INVALID_TARGET", "Cannot swipe on yourself.");
    }
    if (await areUsersBlocked(db, user.uid, targetUid)) {
      throw new HttpError(403, "USER_BLOCKED", "Action blocked.");
    }
    const liked = Boolean(body.liked);
    const superLike = Boolean(body.superLike);
    const swipeId = `${user.uid}_${targetUid}`;
    await db
      .prepare(
        `INSERT INTO swipes (id, from_uid, to_uid, liked, super_like, created_at_ms)
         VALUES (?, ?, ?, ?, ?, ?)
         ON CONFLICT(from_uid, to_uid) DO UPDATE SET liked = excluded.liked, super_like = excluded.super_like, created_at_ms = excluded.created_at_ms`
      )
      .bind(swipeId, user.uid, targetUid, liked ? 1 : 0, superLike ? 1 : 0, nowMs)
      .run();

    let matched = false;
    let matchId: string | null = null;
    if (liked) {
      const reciprocal = await db
        .prepare(`SELECT liked FROM swipes WHERE from_uid = ? AND to_uid = ? AND liked = 1 LIMIT 1`)
        .bind(targetUid, user.uid)
        .first<{ liked: number }>();
      if (reciprocal) {
        matched = true;
        matchId = directConversationId(user.uid, targetUid);
        const [u1, u2] = user.uid < targetUid ? [user.uid, targetUid] : [targetUid, user.uid];
        await db.batch([
          db
            .prepare(
              `INSERT OR IGNORE INTO matches (match_id, conversation_type, creator_uid, user_ids_json, created_at_ms, updated_at_ms)
               VALUES (?, 'MATCH', ?, ?, ?, ?)`
            )
            .bind(matchId, user.uid, JSON.stringify([u1, u2]), nowMs, nowMs),
          db
            .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, 'MEMBER', ?)`)
            .bind(matchId, u1, nowMs),
          db
            .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, 'MEMBER', ?)`)
            .bind(matchId, u2, nowMs),
        ]);
      }
    }

    return jsonOk({ ok: true, swipeId, targetUid, liked, matched, matchId });
  }

  if (path === "/api/v1/swipes/incoming" && method === "GET") {
    const limit = clampLimit(url.searchParams.get("limit"), 100, 300);
    const rows = await db
      .prepare(`SELECT * FROM swipes WHERE to_uid = ? ORDER BY created_at_ms DESC LIMIT ?`)
      .bind(user.uid, limit)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      swipes: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        fromUid: String(r.from_uid ?? ""),
        toUid: String(r.to_uid ?? ""),
        liked: Boolean(r.liked),
        superLike: Boolean(r.super_like),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path.startsWith("/api/v1/discovery/swipe/") && method === "DELETE") {
    const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/discovery/swipe/".length)), "targetUid");
    await db
      .prepare(`DELETE FROM swipes WHERE from_uid = ? AND to_uid = ?`)
      .bind(user.uid, targetUid)
      .run();
    return jsonOk({ ok: true, deleted: true, targetUid });
  }

  // 17. Presence
  if (path === "/api/v1/presence" && (method === "PUT" || method === "POST")) {
    const body = await readJsonObject(request);
    const online = Boolean(body.online);
    const hideOnlineStatus = Boolean(body.hideOnlineStatus);
    await db
      .prepare(
        `INSERT INTO presence (user_id, online, hide_online_status, last_seen_ms)
         VALUES (?, ?, ?, ?)
         ON CONFLICT(user_id) DO UPDATE SET
           online = excluded.online,
           hide_online_status = excluded.hide_online_status,
           last_seen_ms = excluded.last_seen_ms`
      )
      .bind(user.uid, online ? 1 : 0, hideOnlineStatus ? 1 : 0, nowMs)
      .run();
    return jsonOk({ ok: true, online, hideOnlineStatus, lastSeenMs: nowMs });
  }

  if (path === "/api/v1/presence" && method === "GET") {
    const cutoff = nowMs - 10 * 60 * 1000;
    const rows = await db
      .prepare(`SELECT * FROM presence WHERE hide_online_status = 0 AND (online = 1 OR last_seen_ms >= ?) ORDER BY last_seen_ms DESC LIMIT 200`)
      .bind(cutoff)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      presence: rows.results.map((r) => ({
        userId: String(r.user_id ?? ""),
        online: Boolean(r.online) && Number(r.last_seen_ms ?? 0) >= cutoff,
        hideOnlineStatus: Boolean(r.hide_online_status),
        lastSeenMs: Number(r.last_seen_ms ?? 0),
      })),
    });
  }

  if (path.startsWith("/api/v1/presence/") && method === "GET") {
    const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/presence/".length)), "uid");
    const row = await db.prepare(`SELECT * FROM presence WHERE user_id = ? LIMIT 1`).bind(targetUid).first<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      presence: row
        ? {
            userId: String(row.user_id ?? targetUid),
            online: !Boolean(row.hide_online_status) && Boolean(row.online),
            hideOnlineStatus: Boolean(row.hide_online_status),
            lastSeenMs: Number(row.last_seen_ms ?? 0),
          }
        : { userId: targetUid, online: false, hideOnlineStatus: false, lastSeenMs: 0 },
    });
  }

  // 22. Device Tokens
  if (path === "/api/v1/device-tokens" && (method === "POST" || method === "PUT")) {
    const body = await readJsonObject(request);
    const token = asCleanString(body.token, 512);
    if (!token) throw new HttpError(400, "INVALID_TOKEN", "FCM token is required.");
    const platform = asCleanString(body.platform, 32) || "ANDROID";
    await db
      .prepare(
        `INSERT INTO device_tokens (token, user_id, platform, updated_at_ms) VALUES (?, ?, ?, ?)
         ON CONFLICT(token) DO UPDATE SET user_id = excluded.user_id, platform = excluded.platform, updated_at_ms = excluded.updated_at_ms`
      )
      .bind(token, user.uid, platform, nowMs)
      .run();
    return jsonOk({ ok: true, registered: true });
  }

  if (path === "/api/v1/device-tokens" && method === "DELETE") {
    const token = asCleanString(url.searchParams.get("token"), 512);
    if (token) {
      await db.prepare(`DELETE FROM device_tokens WHERE token = ? AND user_id = ?`).bind(token, user.uid).run();
    } else {
      await db.prepare(`DELETE FROM device_tokens WHERE user_id = ?`).bind(user.uid).run();
    }
    return jsonOk({ ok: true, unregistered: true });
  }

  // 24. App Settings & Account Deletion Cascade
  if (path === "/api/v1/settings" && method === "GET") {
    const row = await db.prepare(`SELECT settings_json, updated_at_ms FROM app_settings WHERE user_id = ? LIMIT 1`).bind(user.uid).first<Record<string, unknown>>();
    let parsed: Record<string, unknown> = {};
    if (row && typeof row.settings_json === "string") {
      try {
        const obj = JSON.parse(row.settings_json);
        if (obj && typeof obj === "object" && !Array.isArray(obj)) parsed = obj as Record<string, unknown>;
      } catch {
        parsed = {};
      }
    }
    return jsonOk({ ok: true, settings: parsed, updatedAtMs: Number(row?.updated_at_ms ?? 0) });
  }

  if (path === "/api/v1/settings" && method === "PUT") {
    const body = await readJsonObject(request);
    const payload = JSON.stringify(body);
    await db
      .prepare(
        `INSERT INTO app_settings (user_id, settings_json, updated_at_ms) VALUES (?, ?, ?)
         ON CONFLICT(user_id) DO UPDATE SET settings_json = excluded.settings_json, updated_at_ms = excluded.updated_at_ms`
      )
      .bind(user.uid, payload, nowMs)
      .run();
    return jsonOk({ ok: true, settings: body, updatedAtMs: nowMs });
  }

  if (path === "/api/v1/account" && method === "DELETE") {
    await db.batch([
      db.prepare(`DELETE FROM profiles WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM usernames WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM user_preferences WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM follows WHERE follower_uid = ? OR following_uid = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM friend_requests WHERE from_uid = ? OR to_uid = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM friendships WHERE user_a = ? OR user_b = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM blocks WHERE blocker_uid = ? OR blocked_uid = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM favorites WHERE owner_uid = ? OR target_uid = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM profile_likes WHERE from_uid = ? OR to_uid = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM profile_views WHERE viewer_uid = ? OR viewed_uid = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM swipes WHERE from_uid = ? OR to_uid = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM feed_posts WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM video_reels WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM profile_videos WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM content_likes WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM content_saves WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM comments WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM comment_likes WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM stories WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM story_views WHERE viewer_uid = ?`).bind(user.uid),
      db.prepare(`DELETE FROM story_likes WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM story_comments WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM story_highlights WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM conversation_members WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM typing_states WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM presence WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM notifications WHERE user_id = ? OR actor_uid = ?`).bind(user.uid, user.uid),
      db.prepare(`DELETE FROM dismissed_activities WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM moderation_notices WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM verification_records WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM device_tokens WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM coin_wallets WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM coin_transactions WHERE user_id = ?`).bind(user.uid),
      db.prepare(`DELETE FROM app_settings WHERE user_id = ?`).bind(user.uid),
    ]);
    return jsonOk({ ok: true, deletedUserId: user.uid });
  }

  return null;
}

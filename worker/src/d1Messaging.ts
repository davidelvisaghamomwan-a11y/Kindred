import {
  areUsersBlocked,
  asBoolInt,
  asCleanString,
  asOptionalInt,
  clampLimit,
  directConversationId,
  jsonOk,
  parseJsonStringArray,
  parseJsonStringRecord,
  readJsonObject,
  requireConversationMember,
  requireDb,
  requireValidId,
  validateR2StoragePathOwnedOrEmpty,
  validateSafeMediaUrlOrEmpty,
} from "./d1Utils.ts";
import type { MatchRow } from "./d1Utils.ts";
import { HttpError } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

function mapMatchRow(row: MatchRow): Record<string, unknown> {
  return {
    matchId: row.match_id,
    conversationType: row.conversation_type || "MATCH",
    title: row.title || "",
    avatarUrl: row.avatar_url || "",
    creatorUid: row.creator_uid || "",
    userIds: parseJsonStringArray(row.user_ids_json),
    participantNames: parseJsonStringRecord(row.participant_names_json),
    participantPhotos: parseJsonStringRecord(row.participant_photos_json),
    lastMessageId: row.last_message_id || "",
    lastMessageText: row.last_message_text || "",
    lastMessageSenderId: row.last_message_sender_id || "",
    lastMessageAtMs: Number(row.last_message_at_ms ?? 0),
    lastMessageReadByUids: parseJsonStringArray(row.last_message_read_by_json),
    disappearingTtlSeconds: Number(row.disappearing_ttl_seconds ?? 0),
    createdAtMs: Number(row.created_at_ms ?? 0),
    updatedAtMs: Number(row.updated_at_ms ?? 0),
  };
}

function mapMessageRow(row: Record<string, unknown>, participantUids: string[]): Record<string, unknown> {
  return {
    id: String(row.message_id ?? ""),
    matchId: String(row.match_id ?? ""),
    senderId: String(row.sender_id ?? ""),
    participantUids,
    text: String(row.text ?? ""),
    messageType: String(row.message_type ?? "TEXT"),
    mediaDataUrl: String(row.media_url ?? ""),
    mediaStoragePath: String(row.media_storage_path ?? ""),
    thumbnailDataUrl: String(row.thumbnail_url ?? ""),
    thumbnailStoragePath: String(row.thumbnail_storage_path ?? ""),
    mediaMimeType: String(row.media_mime_type ?? ""),
    mediaByteSize: Number(row.media_byte_size ?? 0),
    mediaGifId: String(row.media_gif_id ?? ""),
    mediaDurationSec: Number(row.media_duration_sec ?? 0),
    viewOnce: Boolean(row.view_once),
    openedByRecipient: Boolean(row.opened_by_recipient),
    deliveredToUids: parseJsonStringArray(row.delivered_to_json),
    readByUids: parseJsonStringArray(row.read_by_json),
    readAtMs: row.read_at_ms != null ? Number(row.read_at_ms) : null,
    replyToMessageId: String(row.reply_to_message_id ?? ""),
    replyToSenderId: String(row.reply_to_sender_id ?? ""),
    replyToText: String(row.reply_to_text ?? ""),
    replyToType: String(row.reply_to_type ?? ""),
    storyId: String(row.story_id ?? ""),
    storyAuthorUid: String(row.story_author_uid ?? ""),
    storyPreviewUrl: String(row.story_preview_url ?? ""),
    storyPreviewCaption: String(row.story_preview_caption ?? ""),
    disappearingSeconds: Number(row.disappearing_seconds ?? 0),
    expiresAtMs: row.expires_at_ms != null ? Number(row.expires_at_ms) : null,
    unsent: Boolean(row.unsent),
    unsentAtMs: row.unsent_at_ms != null ? Number(row.unsent_at_ms) : null,
    deletedForUids: parseJsonStringArray(row.deleted_for_json),
    createdAtMs: Number(row.created_at_ms ?? 0),
  };
}

function mapCallRow(row: Record<string, unknown>): Record<string, unknown> {
  return {
    id: String(row.call_id ?? ""),
    matchId: String(row.match_id ?? ""),
    callerUid: String(row.caller_id ?? ""),
    calleeUid: String(row.callee_id ?? ""),
    participantUids: parseJsonStringArray(row.participant_uids_json),
    callerName: String(row.caller_name ?? ""),
    calleeName: String(row.callee_name ?? ""),
    callType: String(row.call_type ?? "VIDEO"),
    status: String(row.status ?? "RINGING"),
    callerMuted: Boolean(row.caller_muted),
    calleeMuted: Boolean(row.callee_muted),
    callerCameraOn: row.caller_camera_on === undefined ? true : Boolean(row.caller_camera_on),
    calleeCameraOn: row.callee_camera_on === undefined ? true : Boolean(row.callee_camera_on),
    durationSec: Number(row.duration_sec ?? 0),
    createdAtMs: Number(row.created_at_ms ?? 0),
    answeredAtMs: row.answered_at_ms != null ? Number(row.answered_at_ms) : null,
    endedAtMs: row.ended_at_ms != null ? Number(row.ended_at_ms) : null,
    updatedAtMs: Number(row.updated_at_ms ?? 0),
  };
}

function buildConversationPreviewForType(messageType: string, text: string): string {
  const cleanText = text.trim();
  if (cleanText) return cleanText.slice(0, 120);
  switch (messageType.toUpperCase()) {
    case "PHOTO":
    case "IMAGE":
      return "Photo";
    case "VIDEO":
      return "Video";
    case "VOICE":
      return "Voice message";
    case "GIF":
      return "GIF";
    case "GIFT":
      return "Sent a gift";
    case "CALL":
      return "Call";
    default:
      return "Message";
  }
}

export async function handleMessagingAndCallRoutes(
  request: Request,
  env: Env,
  user: VerifiedFirebaseUser,
  path: string,
  method: string,
  nowMs: number
): Promise<Response | null> {
  const db = requireDb(env);
  const url = new URL(request.url);

  // List authenticated user's conversations
  if (path === "/api/v1/conversations" && method === "GET") {
    const rows = await db
      .prepare(
        `SELECT m.* FROM matches m
         INNER JOIN conversation_members cm ON cm.match_id = m.match_id AND cm.user_id = ?
         ORDER BY m.updated_at_ms DESC LIMIT 200`
      )
      .bind(user.uid)
      .all<MatchRow>();
    return jsonOk({
      ok: true,
      conversations: rows.results.map(mapMatchRow),
    });
  }

  // Ensure or create direct conversation
  if (path === "/api/v1/conversations/direct" && method === "POST") {
    const body = await readJsonObject(request);
    const partnerUid = requireValidId(asCleanString(body.partnerUid, 128), "partnerUid");
    if (partnerUid === user.uid) {
      throw new HttpError(400, "INVALID_TARGET", "Cannot create a direct conversation with yourself.");
    }
    if (await areUsersBlocked(db, user.uid, partnerUid)) {
      throw new HttpError(403, "USER_BLOCKED", "Conversation unavailable due to block settings.");
    }

    const matchId = directConversationId(user.uid, partnerUid);
    const existing = await db.prepare(`SELECT * FROM matches WHERE match_id = ? LIMIT 1`).bind(matchId).first<MatchRow>();
    if (existing) {
      // Ensure membership rows exist
      await db.batch([
        db
          .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, 'MEMBER', ?)`)
          .bind(matchId, user.uid, nowMs),
        db
          .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, 'MEMBER', ?)`)
          .bind(matchId, partnerUid, nowMs),
      ]);
      return jsonOk({ ok: true, conversation: mapMatchRow(existing) });
    }

    const [myProfile, partnerProfile] = await Promise.all([
      db.prepare(`SELECT display_name, profile_photos_json FROM profiles WHERE user_id = ? LIMIT 1`).bind(user.uid).first<Record<string, unknown>>(),
      db.prepare(`SELECT display_name, profile_photos_json FROM profiles WHERE user_id = ? LIMIT 1`).bind(partnerUid).first<Record<string, unknown>>(),
    ]);

    const myPhotos = myProfile ? parseJsonStringArray(myProfile.profile_photos_json) : [];
    const pPhotos = partnerProfile ? parseJsonStringArray(partnerProfile.profile_photos_json) : [];
    const participantNames: Record<string, string> = {
      [user.uid]: String(myProfile?.display_name ?? "") || "Kindred Member",
      [partnerUid]: asCleanString(body.partnerName, 80) || String(partnerProfile?.display_name ?? "") || "Kindred Member",
    };
    const participantPhotos: Record<string, string> = {
      [user.uid]: myPhotos[0] || "",
      [partnerUid]: pPhotos[0] || "",
    };
    const userIds = user.uid < partnerUid ? [user.uid, partnerUid] : [partnerUid, user.uid];

    await db.batch([
      db
        .prepare(
          `INSERT INTO matches (
            match_id, conversation_type, creator_uid, user_ids_json,
            participant_names_json, participant_photos_json,
            created_at_ms, updated_at_ms
          ) VALUES (?, 'DIRECT', ?, ?, ?, ?, ?, ?)`
        )
        .bind(
          matchId,
          user.uid,
          JSON.stringify(userIds),
          JSON.stringify(participantNames),
          JSON.stringify(participantPhotos),
          nowMs,
          nowMs
        ),
      db
        .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, 'MEMBER', ?)`)
        .bind(matchId, user.uid, nowMs),
      db
        .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, 'MEMBER', ?)`)
        .bind(matchId, partnerUid, nowMs),
    ]);

    const created = await db.prepare(`SELECT * FROM matches WHERE match_id = ? LIMIT 1`).bind(matchId).first<MatchRow>();
    return jsonOk({ ok: true, conversation: created ? mapMatchRow(created) : null }, 201);
  }

  // Create group conversation
  if (path === "/api/v1/conversations/group" && method === "POST") {
    const body = await readJsonObject(request);
    const title = asCleanString(body.title, 80);
    if (!title) throw new HttpError(400, "INVALID_TITLE", "Group title is required.");
    const rawMembers = Array.isArray(body.memberUids)
      ? body.memberUids.filter((u): u is string => typeof u === "string").map((s) => s.trim()).filter(Boolean)
      : [];
    const memberUids = Array.from(new Set([user.uid, ...rawMembers])).slice(0, 50);
    if (memberUids.length < 2) {
      throw new HttpError(400, "TOO_FEW_MEMBERS", "Group conversation requires at least 2 members.");
    }
    const matchId = requireValidId(asCleanString(body.matchId, 128) || `grp_${crypto.randomUUID()}`, "matchId");
    const avatarUrl = validateSafeMediaUrlOrEmpty(body.avatarUrl, "avatarUrl");

    const stmts = [
      db
        .prepare(
          `INSERT INTO matches (
            match_id, conversation_type, title, avatar_url, creator_uid, user_ids_json, created_at_ms, updated_at_ms
          ) VALUES (?, 'GROUP', ?, ?, ?, ?, ?, ?)`
        )
        .bind(matchId, title, avatarUrl, user.uid, JSON.stringify(memberUids), nowMs, nowMs),
      ...memberUids.map((uid) =>
        db
          .prepare(`INSERT OR IGNORE INTO conversation_members (match_id, user_id, role, joined_at_ms) VALUES (?, ?, ?, ?)`)
          .bind(matchId, uid, uid === user.uid ? "ADMIN" : "MEMBER", nowMs)
      ),
    ];
    await db.batch(stmts);
    const created = await db.prepare(`SELECT * FROM matches WHERE match_id = ? LIMIT 1`).bind(matchId).first<MatchRow>();
    return jsonOk({ ok: true, conversation: created ? mapMatchRow(created) : null }, 201);
  }

  // Search messages across user's conversations
  if (path === "/api/v1/messages/search" && method === "GET") {
    const query = asCleanString(url.searchParams.get("q"), 100);
    if (!query) return jsonOk({ ok: true, messages: [] });
    const limit = clampLimit(url.searchParams.get("limit"), 40, 100);

    const rows = await db
      .prepare(
        `SELECT msg.* FROM messages msg
         INNER JOIN conversation_members cm ON cm.match_id = msg.match_id AND cm.user_id = ?
         WHERE msg.unsent = 0 AND LOWER(msg.text) LIKE ?
         ORDER BY msg.created_at_ms DESC LIMIT ?`
      )
      .bind(user.uid, `%${query.toLowerCase()}%`, limit)
      .all<Record<string, unknown>>();

    const results = rows.results
      .filter((r) => !parseJsonStringArray(r.deleted_for_json).includes(user.uid))
      .map((r) => mapMessageRow(r, []));

    return jsonOk({ ok: true, messages: results });
  }

  // Global ringing incoming/active calls for current user
  if (path === "/api/v1/calls/active" && method === "GET") {
    const cutoff = nowMs - 2 * 60 * 1000;
    const rows = await db
      .prepare(
        `SELECT * FROM call_records
         WHERE (caller_id = ? OR callee_id = ?) AND status IN ('RINGING', 'CONNECTED') AND updated_at_ms >= ?
         ORDER BY updated_at_ms DESC LIMIT 10`
      )
      .bind(user.uid, user.uid, cutoff)
      .all<Record<string, unknown>>();
    return jsonOk({ ok: true, calls: rows.results.map(mapCallRow) });
  }

  // Conversation-scoped routes: /api/v1/conversations/:matchId/...
  if (path.startsWith("/api/v1/conversations/")) {
    const rest = path.slice("/api/v1/conversations/".length);
    const parts = rest.split("/");
    const matchId = requireValidId(decodeURIComponent(parts[0] ?? ""), "matchId");
    const sub = parts[1] ?? "";

    const match = await requireConversationMember(db, matchId, user.uid);
    const participantUids = parseJsonStringArray(match.user_ids_json);

    // Delete / leave conversation
    if (!sub && method === "DELETE") {
      if (match.conversation_type === "GROUP" && match.creator_uid !== user.uid) {
        await db.prepare(`DELETE FROM conversation_members WHERE match_id = ? AND user_id = ?`).bind(matchId, user.uid).run();
        const nextUids = participantUids.filter((u) => u !== user.uid);
        await db
          .prepare(`UPDATE matches SET user_ids_json = ?, updated_at_ms = ? WHERE match_id = ?`)
          .bind(JSON.stringify(nextUids), nowMs, matchId)
          .run();
        return jsonOk({ ok: true, leftGroup: true, matchId });
      }
      await db.batch([
        db.prepare(`DELETE FROM messages WHERE match_id = ?`).bind(matchId),
        db.prepare(`DELETE FROM typing_states WHERE match_id = ?`).bind(matchId),
        db.prepare(`DELETE FROM call_media_chunks WHERE match_id = ?`).bind(matchId),
        db.prepare(`DELETE FROM call_records WHERE match_id = ?`).bind(matchId),
        db.prepare(`DELETE FROM conversation_members WHERE match_id = ?`).bind(matchId),
        db.prepare(`DELETE FROM matches WHERE match_id = ?`).bind(matchId),
      ]);
      return jsonOk({ ok: true, deleted: true, matchId });
    }

    // Disappearing timer setting
    if (sub === "disappearing" && method === "PUT") {
      const body = await readJsonObject(request);
      const ttl = Math.max(0, asOptionalInt(body.disappearingTtlSeconds, 0));
      await db
        .prepare(`UPDATE matches SET disappearing_ttl_seconds = ?, updated_at_ms = ? WHERE match_id = ?`)
        .bind(ttl, nowMs, matchId)
        .run();
      return jsonOk({ ok: true, matchId, disappearingTtlSeconds: ttl });
    }

    // Read receipts
    if (sub === "read" && method === "POST") {
      const unreadRows = await db
        .prepare(`SELECT message_id, delivered_to_json, read_by_json, read_at_ms FROM messages WHERE match_id = ? AND sender_id != ? ORDER BY created_at_ms DESC LIMIT 100`)
        .bind(matchId, user.uid)
        .all<Record<string, unknown>>();

      const stmts = [
        db
          .prepare(`UPDATE conversation_members SET last_read_at_ms = ? WHERE match_id = ? AND user_id = ?`)
          .bind(nowMs, matchId, user.uid),
      ];

      for (const r of unreadRows.results) {
        const readBy = parseJsonStringArray(r.read_by_json);
        const deliveredTo = parseJsonStringArray(r.delivered_to_json);
        if (!readBy.includes(user.uid) || !deliveredTo.includes(user.uid)) {
          const nextRead = readBy.includes(user.uid) ? readBy : [...readBy, user.uid];
          const nextDelivered = deliveredTo.includes(user.uid) ? deliveredTo : [...deliveredTo, user.uid];
          const readAtVal = r.read_at_ms ?? nowMs;
          stmts.push(
            db
              .prepare(`UPDATE messages SET read_by_json = ?, delivered_to_json = ?, read_at_ms = ? WHERE message_id = ?`)
              .bind(JSON.stringify(nextRead), JSON.stringify(nextDelivered), readAtVal, String(r.message_id))
          );
        }
      }

      const lastReadBy = parseJsonStringArray(match.last_message_read_by_json);
      if (!lastReadBy.includes(user.uid)) {
        lastReadBy.push(user.uid);
        stmts.push(
          db
            .prepare(`UPDATE matches SET last_message_read_by_json = ? WHERE match_id = ?`)
            .bind(JSON.stringify(lastReadBy), matchId)
        );
      }

      await db.batch(stmts);
      return jsonOk({ ok: true, matchId, readAtMs: nowMs, lastMessageReadByUids: lastReadBy });
    }

    // Typing indicators
    if (sub === "typing") {
      if (method === "PUT" || method === "POST") {
        const body = await readJsonObject(request);
        const isTyping = Boolean(body.isTyping);
        await db
          .prepare(
            `INSERT INTO typing_states (match_id, user_id, is_typing, updated_at_ms) VALUES (?, ?, ?, ?)
             ON CONFLICT(match_id, user_id) DO UPDATE SET is_typing = excluded.is_typing, updated_at_ms = excluded.updated_at_ms`
          )
          .bind(matchId, user.uid, isTyping ? 1 : 0, nowMs)
          .run();
        return jsonOk({ ok: true, matchId, userId: user.uid, isTyping, updatedAtMs: nowMs });
      }
      if (method === "GET") {
        const partnerUid = asCleanString(parts[2] ?? url.searchParams.get("partnerUid"), 128);
        const cutoff = nowMs - 15_000;
        const rows = partnerUid
          ? await db
              .prepare(`SELECT * FROM typing_states WHERE match_id = ? AND user_id = ? LIMIT 1`)
              .bind(matchId, partnerUid)
              .all<Record<string, unknown>>()
          : await db
              .prepare(`SELECT * FROM typing_states WHERE match_id = ? AND user_id != ?`)
              .bind(matchId, user.uid)
              .all<Record<string, unknown>>();
        const typingUsers = rows.results
          .filter((r) => Boolean(r.is_typing) && Number(r.updated_at_ms ?? 0) >= cutoff)
          .map((r) => ({
            matchId,
            userId: String(r.user_id ?? ""),
            isTyping: true,
            updatedAtMs: Number(r.updated_at_ms ?? 0),
          }));
        return jsonOk({ ok: true, typing: typingUsers });
      }
    }

    // Calls inside conversation
    if (sub === "calls") {
      if (method === "GET" && !parts[2]) {
        const rows = await db
          .prepare(`SELECT * FROM call_records WHERE match_id = ? ORDER BY created_at_ms DESC LIMIT 20`)
          .bind(matchId)
          .all<Record<string, unknown>>();
        return jsonOk({ ok: true, calls: rows.results.map(mapCallRow) });
      }

      if (method === "POST" && !parts[2]) {
        const body = await readJsonObject(request);
        const callId = requireValidId(asCleanString(body.callId, 128) || `call_${crypto.randomUUID()}`, "callId");
        const calleeUid = requireValidId(asCleanString(body.calleeUid, 128), "calleeUid");
        if (!participantUids.includes(calleeUid)) {
          throw new HttpError(403, "FORBIDDEN", "Callee is not a member of this conversation.");
        }
        const callType = asCleanString(body.callType, 16) === "VOICE" ? "VOICE" : "VIDEO";
        await db
          .prepare(
            `INSERT INTO call_records (
              call_id, match_id, caller_id, callee_id, participant_uids_json,
              caller_name, callee_name, call_type, status,
              caller_muted, callee_muted, caller_camera_on, callee_camera_on,
              created_at_ms, updated_at_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'RINGING', 0, 0, ?, ?, ?, ?)`
          )
          .bind(
            callId,
            matchId,
            user.uid,
            calleeUid,
            JSON.stringify(participantUids),
            asCleanString(body.callerName, 80),
            asCleanString(body.calleeName, 80),
            callType,
            callType === "VIDEO" ? 1 : 0,
            callType === "VIDEO" ? 1 : 0,
            nowMs,
            nowMs
          )
          .run();
        const created = await db.prepare(`SELECT * FROM call_records WHERE call_id = ? LIMIT 1`).bind(callId).first<Record<string, unknown>>();
        return jsonOk({ ok: true, call: created ? mapCallRow(created) : null }, 201);
      }

      if (parts[2] && !parts[3]) {
        const callId = requireValidId(decodeURIComponent(parts[2]), "callId");
        const existingCall = await db
          .prepare(`SELECT * FROM call_records WHERE call_id = ? AND match_id = ? LIMIT 1`)
          .bind(callId, matchId)
          .first<Record<string, unknown>>();
        if (!existingCall) throw new HttpError(404, "CALL_NOT_FOUND", "Call session not found.");

        if (method === "GET") {
          return jsonOk({ ok: true, call: mapCallRow(existingCall) });
        }
        if (method === "PATCH" || method === "PUT") {
          const body = await readJsonObject(request);
          const nextStatus = asCleanString(body.status, 24) || String(existingCall.status ?? "RINGING");
          const answeredAtMs = nextStatus === "CONNECTED" && !existingCall.answered_at_ms ? nowMs : existingCall.answered_at_ms ?? null;
          const endedAtMs =
            nextStatus === "ENDED" || nextStatus === "MISSED" || nextStatus === "REJECTED"
              ? nowMs
              : existingCall.ended_at_ms ?? null;
          const durationSec = body.durationSec !== undefined ? Math.max(0, asOptionalInt(body.durationSec, 0)) : Number(existingCall.duration_sec ?? 0);

          await db
            .prepare(
              `UPDATE call_records SET
                status = ?,
                caller_muted = ?,
                callee_muted = ?,
                caller_camera_on = ?,
                callee_camera_on = ?,
                duration_sec = ?,
                answered_at_ms = ?,
                ended_at_ms = ?,
                updated_at_ms = ?
               WHERE call_id = ?`
            )
            .bind(
              nextStatus,
              body.callerMuted !== undefined ? asBoolInt(body.callerMuted) : Number(existingCall.caller_muted ?? 0),
              body.calleeMuted !== undefined ? asBoolInt(body.calleeMuted) : Number(existingCall.callee_muted ?? 0),
              body.callerCameraOn !== undefined ? asBoolInt(body.callerCameraOn, true) : Number(existingCall.caller_camera_on ?? 1),
              body.calleeCameraOn !== undefined ? asBoolInt(body.calleeCameraOn, true) : Number(existingCall.callee_camera_on ?? 1),
              durationSec,
              answeredAtMs,
              endedAtMs,
              nowMs,
              callId
            )
            .run();
          const updated = await db.prepare(`SELECT * FROM call_records WHERE call_id = ? LIMIT 1`).bind(callId).first<Record<string, unknown>>();
          return jsonOk({ ok: true, call: updated ? mapCallRow(updated) : null });
        }
      }

      // Ephemeral live call media chunks: /api/v1/conversations/:matchId/calls/:callId/chunks
      if (parts[2] && parts[3] === "chunks") {
        const callId = requireValidId(decodeURIComponent(parts[2]), "callId");
        const existingCall = await db
          .prepare(`SELECT 1 AS ok FROM call_records WHERE call_id = ? AND match_id = ? LIMIT 1`)
          .bind(callId, matchId)
          .first();
        if (!existingCall) throw new HttpError(404, "CALL_NOT_FOUND", "Call session not found.");

        if (method === "GET") {
          const kind = asCleanString(url.searchParams.get("kind"), 24).toUpperCase();
          const afterSeq = asOptionalInt(url.searchParams.get("afterSeq"), -1);
          const rows = kind
            ? await db
                .prepare(
                  `SELECT * FROM call_media_chunks
                   WHERE call_id = ? AND match_id = ? AND chunk_kind = ? AND sequence > ?
                   ORDER BY sequence DESC LIMIT 30`
                )
                .bind(callId, matchId, kind, afterSeq)
                .all<Record<string, unknown>>()
            : await db
                .prepare(
                  `SELECT * FROM call_media_chunks
                   WHERE call_id = ? AND match_id = ? AND sequence > ?
                   ORDER BY sequence DESC LIMIT 40`
                )
                .bind(callId, matchId, afterSeq)
                .all<Record<string, unknown>>();

          return jsonOk({
            ok: true,
            chunks: rows.results.reverse().map((r) => ({
              id: String(r.id ?? ""),
              matchId: String(r.match_id ?? ""),
              callId: String(r.call_id ?? ""),
              senderUid: String(r.sender_id ?? ""),
              chunkKind: String(r.chunk_kind ?? "AUDIO"),
              sequence: Number(r.sequence ?? 0),
              payloadData: String(r.payload_url ?? ""),
              storagePath: String(r.storage_path ?? ""),
              sampleRateHz: Number(r.sample_rate_hz ?? 8000),
              createdAtMs: Number(r.created_at_ms ?? 0),
            })),
          });
        }

        if (method === "POST") {
          const body = await readJsonObject(request);
          const chunkKind = asCleanString(body.chunkKind, 24).toUpperCase() === "VIDEO_FRAME" ? "VIDEO_FRAME" : "AUDIO";
          const seq = Math.max(0, asOptionalInt(body.sequence, 0));
          const sampleRateHz = Math.max(4000, Math.min(48000, asOptionalInt(body.sampleRateHz, 8000)));
          const payloadData = typeof body.payloadData === "string" ? body.payloadData.trim().slice(0, 120_000) : "";
          const storagePath = validateR2StoragePathOwnedOrEmpty(body.storagePath, user.uid, "storagePath");
          if (!payloadData && !storagePath) {
            throw new HttpError(400, "MISSING_CHUNK_PAYLOAD", "Chunk payloadData or storagePath is required.");
          }
          const chunkId = `${callId}_${chunkKind}_${user.uid}_${seq}_${nowMs}`;
          await db
            .prepare(
              `INSERT OR REPLACE INTO call_media_chunks
               (id, match_id, call_id, sender_id, chunk_kind, sequence, payload_url, storage_path, sample_rate_hz, created_at_ms)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
            )
            .bind(chunkId, matchId, callId, user.uid, chunkKind, seq, payloadData, storagePath, sampleRateHz, nowMs)
            .run();
          return jsonOk({ ok: true, id: chunkId, sequence: seq }, 201);
        }
      }
    }

    // Messages endpoints inside /api/v1/conversations/:matchId/messages...
    if (sub === "messages") {
      // GET history + cursor pagination (?limit=30&beforeMs=...)
      if (method === "GET" && !parts[2]) {
        const limit = clampLimit(url.searchParams.get("limit"), 40, 100);
        const beforeMsRaw = url.searchParams.get("beforeMs");
        const beforeMs = beforeMsRaw ? asOptionalInt(beforeMsRaw, 0) : null;

        const rows =
          beforeMs && beforeMs > 0
            ? await db
                .prepare(
                  `SELECT * FROM messages
                   WHERE match_id = ? AND created_at_ms < ?
                   ORDER BY created_at_ms DESC LIMIT ?`
                )
                .bind(matchId, beforeMs, limit)
                .all<Record<string, unknown>>()
            : await db
                .prepare(
                  `SELECT * FROM messages
                   WHERE match_id = ?
                   ORDER BY created_at_ms DESC LIMIT ?`
                )
                .bind(matchId, limit)
                .all<Record<string, unknown>>();

        const visible = rows.results
          .filter((r) => !parseJsonStringArray(r.deleted_for_json).includes(user.uid))
          .filter((r) => {
            const exp = r.expires_at_ms != null ? Number(r.expires_at_ms) : null;
            return !exp || exp > nowMs;
          })
          .map((r) => mapMessageRow(r, participantUids));

        // Return chronological ascending or newest-first with cursor
        const nextBeforeMs =
          rows.results.length >= limit
            ? Number(rows.results[rows.results.length - 1]?.created_at_ms ?? 0)
            : null;

        return jsonOk({
          ok: true,
          messages: visible.reverse(),
          hasMore: rows.results.length >= limit,
          nextBeforeMs,
        });
      }

      // POST send message (D1 only, R2 media URLs only, stable UUID required/generated before media upload)
      if (method === "POST" && !parts[2]) {
        for (const memberUid of participantUids) {
          if (memberUid !== user.uid && (await areUsersBlocked(db, user.uid, memberUid))) {
            throw new HttpError(403, "USER_BLOCKED", "Messaging unavailable because one participant blocked the other.");
          }
        }

        const body = await readJsonObject(request);
        const messageId = requireValidId(asCleanString(body.messageId, 128) || crypto.randomUUID(), "messageId");
        const messageType = (asCleanString(body.messageType, 24) || "TEXT").toUpperCase();
        const text = asCleanString(body.text, 4000);

        const mediaUrl = validateSafeMediaUrlOrEmpty(body.mediaUrl ?? body.mediaDataUrl, "mediaUrl");
        const mediaStoragePath = validateR2StoragePathOwnedOrEmpty(body.mediaStoragePath, user.uid, "mediaStoragePath");
        const thumbnailUrl = validateSafeMediaUrlOrEmpty(body.thumbnailUrl ?? body.thumbnailDataUrl, "thumbnailUrl");
        const thumbnailStoragePath = validateR2StoragePathOwnedOrEmpty(body.thumbnailStoragePath, user.uid, "thumbnailStoragePath");

        if (messageType === "IMAGE" || messageType === "PHOTO" || messageType === "VIDEO" || messageType === "VOICE") {
          if (!mediaUrl && !mediaStoragePath) {
            throw new HttpError(400, "MISSING_MEDIA", `Message type ${messageType} requires uploaded R2 mediaUrl or mediaStoragePath.`);
          }
        }
        if (messageType === "TEXT" && !text) {
          throw new HttpError(400, "EMPTY_MESSAGE", "Text message cannot be empty.");
        }

        const disappearingSeconds = Math.max(
          0,
          asOptionalInt(body.disappearingSeconds, Number(match.disappearing_ttl_seconds ?? 0))
        );
        const expiresAtMs =
          typeof body.expiresAtMs === "number" && body.expiresAtMs > nowMs
            ? body.expiresAtMs
            : disappearingSeconds > 0
              ? nowMs + disappearingSeconds * 1000
              : null;

        const readBy = [user.uid];
        const deliveredTo = [user.uid];
        const preview = buildConversationPreviewForType(messageType, text);

        await db.batch([
          db
            .prepare(
              `INSERT INTO messages (
                message_id, match_id, sender_id, text, message_type,
                media_url, media_storage_path, thumbnail_url, thumbnail_storage_path,
                media_mime_type, media_byte_size, media_gif_id, media_duration_sec,
                view_once, opened_by_recipient, delivered_to_json, read_by_json,
                reply_to_message_id, reply_to_sender_id, reply_to_text, reply_to_type,
                story_id, story_author_uid, story_preview_url, story_preview_caption,
                disappearing_seconds, expires_at_ms, unsent, deleted_for_json, created_at_ms
              ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, '[]', ?)`
            )
            .bind(
              messageId,
              matchId,
              user.uid,
              text,
              messageType,
              mediaUrl,
              mediaStoragePath,
              thumbnailUrl,
              thumbnailStoragePath,
              asCleanString(body.mediaMimeType, 80),
              Math.max(0, asOptionalInt(body.mediaByteSize, 0)),
              asCleanString(body.mediaGifId, 128),
              Math.max(0, asOptionalInt(body.mediaDurationSec, 0)),
              asBoolInt(body.viewOnce, false),
              JSON.stringify(deliveredTo),
              JSON.stringify(readBy),
              asCleanString(body.replyToMessageId, 128),
              asCleanString(body.replyToSenderId, 128),
              asCleanString(body.replyToText, 300),
              asCleanString(body.replyToType, 32),
              asCleanString(body.storyId, 128),
              asCleanString(body.storyAuthorUid, 128),
              validateSafeMediaUrlOrEmpty(body.storyPreviewUrl, "storyPreviewUrl"),
              asCleanString(body.storyPreviewCaption, 300),
              disappearingSeconds,
              expiresAtMs,
              nowMs
            ),
          db
            .prepare(
              `UPDATE matches SET
                last_message_id = ?,
                last_message_text = ?,
                last_message_sender_id = ?,
                last_message_at_ms = ?,
                last_message_read_by_json = ?,
                updated_at_ms = ?
               WHERE match_id = ?`
            )
            .bind(messageId, preview, user.uid, nowMs, JSON.stringify(readBy), nowMs, matchId),
        ]);

        const inserted = await db
          .prepare(`SELECT * FROM messages WHERE message_id = ? LIMIT 1`)
          .bind(messageId)
          .first<Record<string, unknown>>();
        return jsonOk(
          {
            ok: true,
            message: inserted ? mapMessageRow(inserted, participantUids) : null,
          },
          201
        );
      }

      // Single message operations: /api/v1/conversations/:matchId/messages/:msgId[/unsend|/view-once]
      if (parts[2]) {
        const msgId = requireValidId(decodeURIComponent(parts[2]), "messageId");
        const msgAction = parts[3] ?? "";
        const msgRow = await db
          .prepare(`SELECT * FROM messages WHERE message_id = ? AND match_id = ? LIMIT 1`)
          .bind(msgId, matchId)
          .first<Record<string, unknown>>();
        if (!msgRow) throw new HttpError(404, "MESSAGE_NOT_FOUND", "Message not found.");

        if (msgAction === "view-once" && method === "POST") {
          if (String(msgRow.sender_id ?? "") === user.uid) {
            return jsonOk({ ok: true, openedByRecipient: Boolean(msgRow.opened_by_recipient) });
          }
          const body = await readJsonObject(request).catch(() => ({} as Record<string, unknown>));
          const lingerSec = Math.max(0, Math.min(300, asOptionalInt(body.lingerSeconds, 0)));
          const existingExp = msgRow.expires_at_ms != null ? Number(msgRow.expires_at_ms) : null;
          const nextExpiresAtMs = existingExp && existingExp > 0
            ? existingExp
            : lingerSec > 0
              ? nowMs + lingerSec * 1000
              : null;
          const readBy = parseJsonStringArray(msgRow.read_by_json);
          if (!readBy.includes(user.uid)) readBy.push(user.uid);
          await db
            .prepare(
              `UPDATE messages SET
                 opened_by_recipient = 1,
                 read_by_json = ?,
                 read_at_ms = COALESCE(read_at_ms, ?),
                 expires_at_ms = ?
               WHERE message_id = ?`
            )
            .bind(JSON.stringify(readBy), nowMs, nextExpiresAtMs, msgId)
            .run();
          return jsonOk({ ok: true, openedByRecipient: true, messageId: msgId, expiresAtMs: nextExpiresAtMs });
        }

        if (msgAction === "unsend" && method === "POST") {
          if (String(msgRow.sender_id ?? "") !== user.uid) {
            throw new HttpError(403, "FORBIDDEN", "Only the message sender can unsend this message.");
          }
          const stmts = [
            db
              .prepare(
                `UPDATE messages SET
                  unsent = 1,
                  unsent_at_ms = ?,
                  text = '',
                  media_url = '',
                  media_storage_path = '',
                  thumbnail_url = '',
                  thumbnail_storage_path = ''
                 WHERE message_id = ?`
              )
              .bind(nowMs, msgId),
          ];
          if (match.last_message_id === msgId || match.last_message_at_ms === Number(msgRow.created_at_ms ?? -1)) {
            stmts.push(
              db
                .prepare(`UPDATE matches SET last_message_text = 'Message unsent', updated_at_ms = ? WHERE match_id = ?`)
                .bind(nowMs, matchId)
            );
          }
          await db.batch(stmts);
          return jsonOk({ ok: true, unsent: true, messageId: msgId });
        }

        if (!msgAction && method === "DELETE") {
          const mode = url.searchParams.get("mode") ?? "for_me";
          if (mode === "everyone") {
            if (String(msgRow.sender_id ?? "") !== user.uid) {
              throw new HttpError(403, "FORBIDDEN", "Only the message sender can delete a message for everyone.");
            }
            const stmts = [db.prepare(`DELETE FROM messages WHERE message_id = ?`).bind(msgId)];
            if (match.last_message_id === msgId) {
              stmts.push(
                db
                  .prepare(`UPDATE matches SET last_message_text = 'Message deleted', updated_at_ms = ? WHERE match_id = ?`)
                  .bind(nowMs, matchId)
              );
            }
            await db.batch(stmts);
            return jsonOk({ ok: true, deleted: true, mode: "everyone", messageId: msgId });
          }

          const deletedFor = parseJsonStringArray(msgRow.deleted_for_json);
          if (!deletedFor.includes(user.uid)) deletedFor.push(user.uid);
          await db
            .prepare(`UPDATE messages SET deleted_for_json = ? WHERE message_id = ?`)
            .bind(JSON.stringify(deletedFor), msgId)
            .run();
          return jsonOk({ ok: true, deleted: true, mode: "for_me", messageId: msgId });
        }
      }
    }
  }

  return null;
}

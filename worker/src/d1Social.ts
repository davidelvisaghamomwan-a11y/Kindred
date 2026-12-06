import {
  asCleanString,
  asOptionalInt,
  jsonOk,
  parseJsonStringArray,
  parseProfileRow,
  readJsonObject,
  requireDb,
  requireValidId,
  validateR2StoragePathOwnedOrEmpty,
  validateSafeMediaUrlOrEmpty,
} from "./d1Utils.ts";
import { ADMIN_ROLES, isAdminUser } from "./adminRoles.ts";
import { HttpError } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

const DEFAULT_COIN_BONUS = 500;

export async function handleSocialTrustAndCoinsRoutes(
  request: Request,
  env: Env,
  user: VerifiedFirebaseUser,
  path: string,
  method: string,
  nowMs: number
): Promise<Response | null> {
  const db = requireDb(env);
  const url = new URL(request.url);

  // 19. Notifications & Activity Dismissal
  if (path === "/api/v1/notifications" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM notifications WHERE user_id = ? ORDER BY created_at_ms DESC LIMIT 100`)
      .bind(user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      notifications: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        userId: String(r.user_id ?? ""),
        actorUid: String(r.actor_uid ?? ""),
        actorName: String(r.actor_name ?? ""),
        actorPhotoUrl: String(r.actor_photo_url ?? ""),
        notificationType: String(r.notification_type ?? ""),
        targetId: String(r.target_id ?? ""),
        title: String(r.title ?? ""),
        body: String(r.body ?? ""),
        read: Boolean(r.is_read),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/notifications/read" && method === "POST") {
    const body = await readJsonObject(request).catch(() => ({} as Record<string, unknown>));
    const notificationId = asCleanString(body.notificationId, 128);
    if (notificationId) {
      await db.prepare(`UPDATE notifications SET is_read = 1 WHERE id = ? AND user_id = ?`).bind(notificationId, user.uid).run();
    } else {
      await db.prepare(`UPDATE notifications SET is_read = 1 WHERE user_id = ?`).bind(user.uid).run();
    }
    return jsonOk({ ok: true });
  }

  if (path === "/api/v1/activity/dismissed" && method === "GET") {
    const rows = await db
      .prepare(`SELECT activity_id FROM dismissed_activities WHERE user_id = ?`)
      .bind(user.uid)
      .all<{ activity_id: string }>();
    return jsonOk({
      ok: true,
      dismissedIds: rows.results.map((r) => r.activity_id),
    });
  }

  if (path === "/api/v1/activity/dismiss" && method === "POST") {
    const body = await readJsonObject(request);
    const ids = Array.isArray(body.activityIds)
      ? body.activityIds.filter((x): x is string => typeof x === "string").map((s) => s.trim()).filter(Boolean)
      : [asCleanString(body.activityId, 160)].filter(Boolean);
    if (ids.length > 0) {
      await db.batch(
        ids.map((activityId) =>
          db
            .prepare(`INSERT OR IGNORE INTO dismissed_activities (id, user_id, activity_id, dismissed_at_ms) VALUES (?, ?, ?, ?)`)
            .bind(`${user.uid}_${activityId}`, user.uid, activityId, nowMs)
        )
      );
    }
    return jsonOk({ ok: true, count: ids.length });
  }

  // Moderation Notices
  if (path === "/api/v1/moderation-notices" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM moderation_notices WHERE user_id = ? ORDER BY created_at_ms DESC LIMIT 50`)
      .bind(user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      notices: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        userId: String(r.user_id ?? ""),
        contentType: String(r.content_type ?? "POST"),
        contentId: String(r.content_id ?? ""),
        contentPreview: String(r.content_preview ?? ""),
        reason: String(r.reason ?? ""),
        details: String(r.details ?? ""),
        moderatorUid: String(r.moderator_uid ?? ""),
        read: Boolean(r.is_read),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/moderation-notices/read" && method === "POST") {
    const body = await readJsonObject(request).catch(() => ({} as Record<string, unknown>));
    const noticeId = asCleanString(body.noticeId, 128);
    if (noticeId) {
      await db.prepare(`UPDATE moderation_notices SET is_read = 1 WHERE id = ? AND user_id = ?`).bind(noticeId, user.uid).run();
    } else {
      await db.prepare(`UPDATE moderation_notices SET is_read = 1 WHERE user_id = ?`).bind(user.uid).run();
    }
    return jsonOk({ ok: true });
  }

  // 20. Reports & Admin Moderation
  if (path === "/api/v1/reports" && method === "POST") {
    const body = await readJsonObject(request);
    const reportedUid = requireValidId(asCleanString(body.reportedUid, 128), "reportedUid");
    const reason = asCleanString(body.reason, 200);
    if (!reason) throw new HttpError(400, "INVALID_REASON", "Report reason is required.");
    const reportId = `rep_${crypto.randomUUID()}`;
    await db
      .prepare(
        `INSERT INTO reports (id, reporter_uid, reported_uid, reported_display_name, reason, details, source_surface, status, created_at_ms, updated_at_ms)
         VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?)`
      )
      .bind(
        reportId,
        user.uid,
        reportedUid,
        asCleanString(body.reportedDisplayName, 80),
        reason,
        asCleanString(body.details, 1000),
        asCleanString(body.sourceSurface, 40) || "CHAT",
        nowMs,
        nowMs
      )
      .run();
    return jsonOk({ ok: true, reportId }, 201);
  }

  // 21. Verification Records (Phone + Live Selfie + Admin Review)
  if (path === "/api/v1/verification/me" && method === "GET") {
    const row = await db
      .prepare(`SELECT * FROM verification_records WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      verification: row ? mapVerificationRow(row) : null,
    });
  }

  if (path === "/api/v1/verification/phone" && method === "POST") {
    const body = await readJsonObject(request);
    const masked = asCleanString(body.phoneNumberMasked, 40);
    if (!masked) throw new HttpError(400, "INVALID_PHONE", "Masked verified phone number is required.");
    await db
      .prepare(
        `INSERT INTO verification_records (user_id, phone_number_masked, phone_verified, verification_status, updated_at_ms)
         VALUES (?, ?, 1, 'IN_PROGRESS', ?)
         ON CONFLICT(user_id) DO UPDATE SET
           phone_number_masked = excluded.phone_number_masked,
           phone_verified = 1,
           verification_status = CASE WHEN verification_status = 'VERIFIED' THEN 'VERIFIED' ELSE 'IN_PROGRESS' END,
           updated_at_ms = excluded.updated_at_ms`
      )
      .bind(user.uid, masked, nowMs)
      .run();
    const row = await db.prepare(`SELECT * FROM verification_records WHERE user_id = ? LIMIT 1`).bind(user.uid).first<Record<string, unknown>>();
    return jsonOk({ ok: true, verification: row ? mapVerificationRow(row) : null });
  }

  if (path === "/api/v1/verification/selfie" && method === "POST") {
    const body = await readJsonObject(request);
    const selfieUrl = validateSafeMediaUrlOrEmpty(body.selfieUrl, "selfieUrl");
    const selfieStoragePath = validateR2StoragePathOwnedOrEmpty(body.selfieStoragePath, user.uid, "selfieStoragePath");
    if (!selfieUrl && !selfieStoragePath) {
      throw new HttpError(400, "MISSING_SELFIE", "Verification selfie requires an R2 selfieUrl or selfieStoragePath.");
    }
    await db
      .prepare(
        `INSERT INTO verification_records (user_id, selfie_captured, selfie_url, selfie_storage_path, verification_status, updated_at_ms)
         VALUES (?, 1, ?, ?, 'IN_PROGRESS', ?)
         ON CONFLICT(user_id) DO UPDATE SET
           selfie_captured = 1,
           selfie_url = excluded.selfie_url,
           selfie_storage_path = excluded.selfie_storage_path,
           verification_status = CASE WHEN verification_status = 'VERIFIED' THEN 'VERIFIED' ELSE 'IN_PROGRESS' END,
           updated_at_ms = excluded.updated_at_ms`
      )
      .bind(user.uid, selfieUrl, selfieStoragePath, nowMs)
      .run();
    const row = await db.prepare(`SELECT * FROM verification_records WHERE user_id = ? LIMIT 1`).bind(user.uid).first<Record<string, unknown>>();
    return jsonOk({ ok: true, verification: row ? mapVerificationRow(row) : null });
  }

  if (path === "/api/v1/verification/submit" && method === "POST") {
    const body = await readJsonObject(request);
    const existing = await db
      .prepare(`SELECT * FROM verification_records WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();
    if (!existing || !Boolean(existing.phone_verified) || !Boolean(existing.selfie_captured)) {
      throw new HttpError(400, "INCOMPLETE_STEPS", "Phone verification and live selfie capture must be completed before submitting.");
    }
    const planId = asCleanString(body.planId, 40) || "standard_blue";
    const planTitle = asCleanString(body.planTitle, 80) || "Verified Member";
    const tier = asCleanString(body.tier, 40) || "BLUE_VERIFIED";
    const autoApprove = await isAdminUser(env, user);
    const status = autoApprove ? "VERIFIED" : "IN_PROGRESS";

    const stmts = [
      db
        .prepare(
          `UPDATE verification_records SET
            plan_id = ?,
            plan_title = ?,
            verified_tier = ?,
            verification_status = ?,
            submitted_at_ms = ?,
            verified_at_ms = ?,
            updated_at_ms = ?
           WHERE user_id = ?`
        )
        .bind(planId, planTitle, tier, status, nowMs, autoApprove ? nowMs : null, nowMs, user.uid),
    ];
    if (autoApprove) {
      stmts.push(
        db
          .prepare(`UPDATE profiles SET is_verified = 1, verified_tier = ?, verified_at_ms = ?, updated_at_ms = ? WHERE user_id = ?`)
          .bind(tier, nowMs, nowMs, user.uid)
      );
    }
    await db.batch(stmts);
    const row = await db.prepare(`SELECT * FROM verification_records WHERE user_id = ? LIMIT 1`).bind(user.uid).first<Record<string, unknown>>();
    return jsonOk({ ok: true, verification: row ? mapVerificationRow(row) : null });
  }

  // 23. Coins & Gifting (Pure D1 ledger; no external payment gateway)
  if (path === "/api/v1/coins/wallet" && method === "GET") {
    let wallet = await db
      .prepare(`SELECT * FROM coin_wallets WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<Record<string, unknown>>();
    if (!wallet) {
      await db.batch([
        db
          .prepare(`INSERT OR IGNORE INTO coin_wallets (user_id, balance, total_earned, total_spent, updated_at_ms) VALUES (?, ?, ?, 0, ?)`)
          .bind(user.uid, DEFAULT_COIN_BONUS, DEFAULT_COIN_BONUS, nowMs),
        db
          .prepare(`INSERT OR IGNORE INTO coin_transactions (id, user_id, amount, transaction_type, reference_id, note, created_at_ms) VALUES (?, ?, ?, 'BONUS', 'welcome_bonus', 'Welcome starter coins', ?)`)
          .bind(`tx_welcome_${user.uid}`, user.uid, DEFAULT_COIN_BONUS, nowMs),
      ]);
      wallet = await db.prepare(`SELECT * FROM coin_wallets WHERE user_id = ? LIMIT 1`).bind(user.uid).first<Record<string, unknown>>();
    }
    return jsonOk({
      ok: true,
      wallet: {
        userId: user.uid,
        balance: Number(wallet?.balance ?? DEFAULT_COIN_BONUS),
        totalEarned: Number(wallet?.total_earned ?? DEFAULT_COIN_BONUS),
        totalSpent: Number(wallet?.total_spent ?? 0),
        updatedAtMs: Number(wallet?.updated_at_ms ?? nowMs),
      },
    });
  }

  if (path === "/api/v1/coins/transactions" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM coin_transactions WHERE user_id = ? ORDER BY created_at_ms DESC LIMIT 100`)
      .bind(user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      transactions: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        userId: String(r.user_id ?? ""),
        amount: Number(r.amount ?? 0),
        transactionType: String(r.transaction_type ?? ""),
        referenceId: String(r.reference_id ?? ""),
        note: String(r.note ?? ""),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/gifts" && method === "GET") {
    const rows = await db
      .prepare(`SELECT * FROM gifts WHERE sender_uid = ? OR recipient_uid = ? ORDER BY created_at_ms DESC LIMIT 100`)
      .bind(user.uid, user.uid)
      .all<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      gifts: rows.results.map((r) => ({
        id: String(r.id ?? ""),
        senderUid: String(r.sender_uid ?? ""),
        recipientUid: String(r.recipient_uid ?? ""),
        giftCode: String(r.gift_code ?? ""),
        giftName: String(r.gift_name ?? ""),
        coinCost: Number(r.coin_cost ?? 0),
        contextType: String(r.context_type ?? "PROFILE"),
        contextId: String(r.context_id ?? ""),
        message: String(r.message ?? ""),
        createdAtMs: Number(r.created_at_ms ?? 0),
      })),
    });
  }

  if (path === "/api/v1/gifts/send" && method === "POST") {
    const body = await readJsonObject(request);
    const recipientUid = requireValidId(asCleanString(body.recipientUid, 128), "recipientUid");
    if (recipientUid === user.uid) {
      throw new HttpError(400, "INVALID_RECIPIENT", "Cannot send a gift to yourself.");
    }
    const giftCode = asCleanString(body.giftCode, 40) || "ROSE";
    const giftName = asCleanString(body.giftName, 60) || "Rose";
    const coinCost = Math.max(1, Math.min(10000, asOptionalInt(body.coinCost, 10)));
    const contextType = asCleanString(body.contextType, 24) || "PROFILE";
    const contextId = asCleanString(body.contextId, 128);
    const message = asCleanString(body.message, 300);

    // Ensure sender wallet exists
    let senderWallet = await db
      .prepare(`SELECT balance FROM coin_wallets WHERE user_id = ? LIMIT 1`)
      .bind(user.uid)
      .first<{ balance: number }>();
    if (!senderWallet) {
      await db.batch([
        db
          .prepare(`INSERT OR IGNORE INTO coin_wallets (user_id, balance, total_earned, total_spent, updated_at_ms) VALUES (?, ?, ?, 0, ?)`)
          .bind(user.uid, DEFAULT_COIN_BONUS, DEFAULT_COIN_BONUS, nowMs),
        db
          .prepare(`INSERT OR IGNORE INTO coin_transactions (id, user_id, amount, transaction_type, reference_id, note, created_at_ms) VALUES (?, ?, ?, 'BONUS', 'welcome_bonus', 'Welcome starter coins', ?)`)
          .bind(`tx_welcome_${user.uid}`, user.uid, DEFAULT_COIN_BONUS, nowMs),
      ]);
      senderWallet = { balance: DEFAULT_COIN_BONUS };
    }

    if (Number(senderWallet.balance) < coinCost) {
      throw new HttpError(409, "INSUFFICIENT_COINS", "Insufficient Kindred coins to send this gift.");
    }

    const giftId = `gift_${crypto.randomUUID()}`;
    await db.batch([
      db
        .prepare(`UPDATE coin_wallets SET balance = balance - ?, total_spent = total_spent + ?, updated_at_ms = ? WHERE user_id = ? AND balance >= ?`)
        .bind(coinCost, coinCost, nowMs, user.uid, coinCost),
      db
        .prepare(
          `INSERT INTO coin_wallets (user_id, balance, total_earned, total_spent, updated_at_ms)
           VALUES (?, ?, ?, 0, ?)
           ON CONFLICT(user_id) DO UPDATE SET
             balance = balance + ?,
             total_earned = total_earned + ?,
             updated_at_ms = excluded.updated_at_ms`
        )
        .bind(recipientUid, coinCost, coinCost, nowMs, coinCost, coinCost),
      db
        .prepare(
          `INSERT INTO gifts (id, sender_uid, recipient_uid, gift_code, gift_name, coin_cost, context_type, context_id, message, created_at_ms)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
        )
        .bind(giftId, user.uid, recipientUid, giftCode, giftName, coinCost, contextType, contextId, message, nowMs),
      db
        .prepare(`INSERT INTO coin_transactions (id, user_id, amount, transaction_type, reference_id, note, created_at_ms) VALUES (?, ?, ?, 'GIFT_SENT', ?, ?, ?)`)
        .bind(`tx_sent_${giftId}`, user.uid, -coinCost, giftId, `Sent ${giftName}`, nowMs),
      db
        .prepare(`INSERT INTO coin_transactions (id, user_id, amount, transaction_type, reference_id, note, created_at_ms) VALUES (?, ?, ?, 'GIFT_RECEIVED', ?, ?, ?)`)
        .bind(`tx_recv_${giftId}`, recipientUid, coinCost, giftId, `Received ${giftName}`, nowMs),
      db
        .prepare(`INSERT INTO notifications (id, user_id, actor_uid, notification_type, target_id, title, body, is_read, created_at_ms) VALUES (?, ?, ?, 'GIFT', ?, 'Gift Received', ?, 0, ?)`)
        .bind(`notif_${giftId}`, recipientUid, user.uid, giftId, `Sent you a ${giftName} (+${coinCost} coins).`, nowMs),
    ]);

    const updatedWallet = await db.prepare(`SELECT * FROM coin_wallets WHERE user_id = ? LIMIT 1`).bind(user.uid).first<Record<string, unknown>>();
    return jsonOk({
      ok: true,
      giftId,
      wallet: updatedWallet
        ? {
            userId: user.uid,
            balance: Number(updatedWallet.balance ?? 0),
            totalEarned: Number(updatedWallet.total_earned ?? 0),
            totalSpent: Number(updatedWallet.total_spent ?? 0),
            updatedAtMs: Number(updatedWallet.updated_at_ms ?? nowMs),
          }
        : null,
    }, 201);
  }

  // Admin moderation D1 endpoints: /api/v1/admin/*
  if (path.startsWith("/api/v1/admin/")) {
    if (!(await isAdminUser(env, user))) {
      throw new HttpError(403, "FORBIDDEN", "Administrator access required.");
    }

    // Admin role management (D1 admin_users): port, change or revoke grants without SQL.
    if (path === "/api/v1/admin/roles" && (method === "POST" || method === "PUT")) {
      const body = await readJsonObject(request);
      const uidRaw = asCleanString(body.uid, 160).trim();
      const emailRaw = asCleanString(body.email, 320).trim().toLowerCase();
      const roleRaw = (asCleanString(body.role, 24).trim() || "MODERATOR").toUpperCase();

      if (!uidRaw && !emailRaw) {
        throw new HttpError(400, "INVALID_REQUEST", "Provide a target uid or email.");
      }
      if (uidRaw && !/^[A-Za-z0-9._:@-]{1,160}$/.test(uidRaw)) {
        throw new HttpError(400, "INVALID_UID", "Invalid target uid.");
      }
      if (emailRaw && !/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(emailRaw)) {
        throw new HttpError(400, "INVALID_EMAIL", "Invalid target email.");
      }
      if (!ADMIN_ROLES.has(roleRaw)) {
        throw new HttpError(400, "INVALID_ROLE", "Role must be ADMIN or MODERATOR.");
      }

      let targetUid = uidRaw;
      if (!targetUid) {
        const existing = await db
          .prepare(`SELECT uid FROM admin_users WHERE email = ? LIMIT 1`)
          .bind(emailRaw)
          .first<{ uid: string }>();
        targetUid = existing?.uid ?? `email:${emailRaw}`;
      }

      await db
        .prepare(
          `INSERT INTO admin_users (uid, email, role, created_at_ms, updated_at_ms)
           VALUES (?, ?, ?, ?, ?)
           ON CONFLICT(uid) DO UPDATE SET
             email = CASE WHEN excluded.email <> '' THEN excluded.email ELSE admin_users.email END,
             role = excluded.role,
             updated_at_ms = excluded.updated_at_ms`
        )
        .bind(targetUid, emailRaw, roleRaw, nowMs, nowMs)
        .run();

      await db
        .prepare(
          `INSERT INTO admin_activity_log (id, admin_uid, admin_email, action, target_uid, reason, created_at_ms)
           VALUES (?, ?, ?, 'GRANT_ADMIN_ROLE', ?, ?, ?)`
        )
        .bind(`log_${crypto.randomUUID()}`, user.uid, user.email ?? "", targetUid, roleRaw, nowMs)
        .run();

      return jsonOk({ ok: true, admin: { uid: targetUid, email: emailRaw, role: roleRaw } });
    }

    if (path === "/api/v1/admin/roles" && method === "DELETE") {
      const body = await readJsonObject(request).catch(() => ({} as Record<string, unknown>));
      const uidRaw =
        asCleanString(body.uid, 160).trim() || asCleanString(url.searchParams.get("uid"), 160).trim();
      const emailRaw = (
        asCleanString(body.email, 320).trim() || asCleanString(url.searchParams.get("email"), 320).trim()
      ).toLowerCase();
      if (!uidRaw && !emailRaw) {
        throw new HttpError(400, "INVALID_REQUEST", "Provide a target uid or email.");
      }

      const stmt =
        uidRaw && emailRaw
          ? db.prepare(`DELETE FROM admin_users WHERE uid = ? OR email = ?`).bind(uidRaw, emailRaw)
          : uidRaw
            ? db.prepare(`DELETE FROM admin_users WHERE uid = ?`).bind(uidRaw)
            : db.prepare(`DELETE FROM admin_users WHERE email = ?`).bind(emailRaw);
      const deleted = await stmt.run();
      const revoked = Number(deleted.meta?.changes ?? 0);

      await db
        .prepare(
          `INSERT INTO admin_activity_log (id, admin_uid, admin_email, action, target_uid, reason, created_at_ms)
           VALUES (?, ?, ?, 'REVOKE_ADMIN_ROLE', ?, ?, ?)`
        )
        .bind(`log_${crypto.randomUUID()}`, user.uid, user.email ?? "", uidRaw || emailRaw, `${revoked} row(s)`, nowMs)
        .run();

      return jsonOk({ ok: true, revoked });
    }

    if (path === "/api/v1/admin/overview" && method === "GET") {
      const [reportsRes, profilesRes, verificationsRes, logsRes] = await Promise.all([
        db.prepare(`SELECT * FROM reports ORDER BY created_at_ms DESC LIMIT 200`).all<Record<string, unknown>>(),
        db.prepare(`SELECT * FROM profiles ORDER BY updated_at_ms DESC LIMIT 300`).all<Record<string, unknown>>(),
        db.prepare(`SELECT * FROM verification_records ORDER BY updated_at_ms DESC LIMIT 200`).all<Record<string, unknown>>(),
        db.prepare(`SELECT * FROM admin_activity_log ORDER BY created_at_ms DESC LIMIT 200`).all<Record<string, unknown>>(),
      ]);

      return jsonOk({
        ok: true,
        reports: reportsRes.results.map((r) => ({
          id: String(r.id ?? ""),
          reporterUid: String(r.reporter_uid ?? ""),
          reportedUid: String(r.reported_uid ?? ""),
          reportedDisplayName: String(r.reported_display_name ?? ""),
          reason: String(r.reason ?? ""),
          details: String(r.details ?? ""),
          sourceSurface: String(r.source_surface ?? ""),
          status: String(r.status ?? "OPEN"),
          createdAtMs: Number(r.created_at_ms ?? 0),
        })),
        profiles: profilesRes.results.map(parseProfileRow),
        verifications: verificationsRes.results.map(mapVerificationRow),
        logs: logsRes.results.map((r) => ({
          id: String(r.id ?? ""),
          adminUid: String(r.admin_uid ?? ""),
          adminEmail: String(r.admin_email ?? ""),
          action: String(r.action ?? ""),
          targetUid: String(r.target_uid ?? ""),
          targetName: String(r.target_name ?? ""),
          contentType: String(r.content_type ?? ""),
          contentId: String(r.content_id ?? ""),
          reason: String(r.reason ?? ""),
          details: String(r.details ?? ""),
          createdAtMs: Number(r.created_at_ms ?? 0),
        })),
      });
    }

    if (path.startsWith("/api/v1/admin/reports/") && method === "PATCH") {
      const reportId = requireValidId(decodeURIComponent(path.slice("/api/v1/admin/reports/".length)), "reportId");
      const body = await readJsonObject(request);
      const status = asCleanString(body.status, 32) || "REVIEWED";
      await db.prepare(`UPDATE reports SET status = ?, updated_at_ms = ? WHERE id = ?`).bind(status, nowMs, reportId).run();
      return jsonOk({ ok: true, reportId, status });
    }

    if (path.startsWith("/api/v1/admin/users/") && path.endsWith("/suspend") && method === "POST") {
      const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/admin/users/".length, -"/suspend".length)), "uid");
      const body = await readJsonObject(request);
      const suspended = Boolean(body.suspended);
      await db.batch([
        db.prepare(`UPDATE profiles SET suspended = ?, updated_at_ms = ? WHERE user_id = ?`).bind(suspended ? 1 : 0, nowMs, targetUid),
        db
          .prepare(
            `INSERT INTO admin_activity_log (id, admin_uid, admin_email, action, target_uid, reason, created_at_ms)
             VALUES (?, ?, ?, ?, ?, ?, ?)`
          )
          .bind(`log_${crypto.randomUUID()}`, user.uid, user.email ?? "", suspended ? "SUSPEND_USER" : "REINSTATE_USER", targetUid, "Moderation action", nowMs),
      ]);
      return jsonOk({ ok: true, targetUid, suspended });
    }

    if (path.startsWith("/api/v1/admin/users/") && path.endsWith("/verification") && method === "POST") {
      const targetUid = requireValidId(decodeURIComponent(path.slice("/api/v1/admin/users/".length, -"/verification".length)), "uid");
      const body = await readJsonObject(request);
      const verified = Boolean(body.verified);
      const tier = asCleanString(body.tier, 40) || "BLUE_VERIFIED";
      const status = verified ? "VERIFIED" : "REJECTED";
      await db.batch([
        db
          .prepare(`UPDATE profiles SET is_verified = ?, verified_tier = ?, verified_at_ms = ?, updated_at_ms = ? WHERE user_id = ?`)
          .bind(verified ? 1 : 0, verified ? tier : "", verified ? nowMs : null, nowMs, targetUid),
        db
          .prepare(
            `INSERT INTO verification_records (user_id, verified_tier, verification_status, verified_at_ms, updated_at_ms)
             VALUES (?, ?, ?, ?, ?)
             ON CONFLICT(user_id) DO UPDATE SET
               verified_tier = excluded.verified_tier,
               verification_status = excluded.verification_status,
               verified_at_ms = excluded.verified_at_ms,
               updated_at_ms = excluded.updated_at_ms`
          )
          .bind(targetUid, verified ? tier : "", status, verified ? nowMs : null, nowMs),
        db
          .prepare(
            `INSERT INTO admin_activity_log (id, admin_uid, admin_email, action, target_uid, reason, created_at_ms)
             VALUES (?, ?, ?, ?, ?, ?, ?)`
          )
          .bind(`log_${crypto.randomUUID()}`, user.uid, user.email ?? "", verified ? "APPROVE_VERIFICATION" : "REVOKE_VERIFICATION", targetUid, tier, nowMs),
      ]);
      return jsonOk({ ok: true, targetUid, verified, tier });
    }

    if (path === "/api/v1/admin/moderate-delete" && method === "POST") {
      const body = await readJsonObject(request);
      const contentType = asCleanString(body.contentType, 24).toUpperCase();
      const contentId = requireValidId(asCleanString(body.contentId, 128), "contentId");
      const targetUid = requireValidId(asCleanString(body.targetUid, 128), "targetUid");
      const reason = asCleanString(body.reason, 200) || "Community guideline violation";
      const details = asCleanString(body.details, 600);
      const preview = asCleanString(body.contentPreview, 200);
      const relatedReportId = asCleanString(body.relatedReportId, 128);

      const stmts = [];
      if (contentType === "POST") {
        stmts.push(db.prepare(`DELETE FROM feed_posts WHERE id = ?`).bind(contentId));
      } else if (contentType === "REEL") {
        stmts.push(db.prepare(`DELETE FROM video_reels WHERE id = ?`).bind(contentId));
      } else if (contentType === "STORY") {
        stmts.push(db.prepare(`DELETE FROM stories WHERE id = ?`).bind(contentId));
      }
      stmts.push(
        db
          .prepare(
            `INSERT INTO moderation_notices (id, user_id, content_type, content_id, content_preview, reason, details, moderator_uid, is_read, created_at_ms)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)`
          )
          .bind(`mod_${crypto.randomUUID()}`, targetUid, contentType, contentId, preview, reason, details, user.uid, nowMs),
        db
          .prepare(
            `INSERT INTO admin_activity_log (id, admin_uid, admin_email, action, target_uid, content_type, content_id, reason, details, created_at_ms)
             VALUES (?, ?, ?, 'MODERATOR_DELETE', ?, ?, ?, ?, ?, ?)`
          )
          .bind(`log_${crypto.randomUUID()}`, user.uid, user.email ?? "", targetUid, contentType, contentId, reason, details, nowMs)
      );
      if (relatedReportId) {
        stmts.push(db.prepare(`UPDATE reports SET status = 'ACTION_TAKEN', updated_at_ms = ? WHERE id = ?`).bind(nowMs, relatedReportId));
      }
      await db.batch(stmts);
      return jsonOk({ ok: true, deleted: true, contentType, contentId });
    }
  }

  return null;
}

function mapVerificationRow(row: Record<string, unknown>): Record<string, unknown> {
  return {
    userId: String(row.user_id ?? ""),
    phoneNumberMasked: String(row.phone_number_masked ?? ""),
    phoneVerified: Boolean(row.phone_verified),
    selfieCaptured: Boolean(row.selfie_captured),
    selfieDataUrl: String(row.selfie_url ?? ""),
    selfieStoragePath: String(row.selfie_storage_path ?? ""),
    planId: String(row.plan_id ?? ""),
    planTitle: String(row.plan_title ?? ""),
    verifiedTier: String(row.verified_tier ?? ""),
    verificationStatus: String(row.verification_status ?? "NOT_STARTED"),
    reviewNotes: String(row.review_notes ?? ""),
    submittedAtMs: row.submitted_at_ms != null ? Number(row.submitted_at_ms) : null,
    verifiedAtMs: row.verified_at_ms != null ? Number(row.verified_at_ms) : null,
    updatedAtMs: Number(row.updated_at_ms ?? 0),
  };
}

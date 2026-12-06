import { extractBearerToken, verifyFirebaseIdToken } from "./firebaseAuth.ts";
import { HttpError } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

interface WalletDeps {
  nowMs: number;
  nowSec?: () => number;
  fetcher?: typeof fetch;
  overrideKeyByKid?: (kid: string) => Promise<CryptoKey | null>;
}
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), {
  status, headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" },
});
const iso = (ms: number) => new Date(ms).toISOString();
const parse = (value: unknown): Record<string, unknown> => {
  if (typeof value !== "string") return {};
  try { const v = JSON.parse(value); return v && typeof v === "object" && !Array.isArray(v) ? v : {}; } catch { return {}; }
};
async function authenticate(request: Request, env: Env, deps: WalletDeps): Promise<VerifiedFirebaseUser> {
  if (!env.FIREBASE_PROJECT_ID?.trim()) throw new HttpError(500, "SERVER_MISCONFIGURED", "Firebase project is not configured.");
  return verifyFirebaseIdToken(extractBearerToken(request), {
    projectId: env.FIREBASE_PROJECT_ID, nowSec: deps.nowSec?.(), fetcher: deps.fetcher, overrideKeyByKid: deps.overrideKeyByKid,
  });
}
async function ensureWallet(db: D1Database, user: VerifiedFirebaseUser, now: string): Promise<void> {
  await db.prepare("INSERT INTO users(uid,email,created_at,updated_at) VALUES(?,?,?,?) ON CONFLICT(uid) DO UPDATE SET email=COALESCE(excluded.email,users.email),updated_at=excluded.updated_at")
    .bind(user.uid, user.email ?? null, now, now).run();
  await db.prepare("INSERT INTO wallet_accounts(uid,created_at,updated_at) VALUES(?,?,?) ON CONFLICT(uid) DO NOTHING")
    .bind(user.uid, now, now).run();
}
async function profile(db: D1Database, uid: string): Promise<Record<string, unknown>> {
  const row = await db.prepare("SELECT payload,suspended FROM public_profiles WHERE uid=?").bind(uid).first<{payload:string;suspended:number}>();
  if (!row || row.suspended === 1) throw new HttpError(404, "PROFILE_UNAVAILABLE", "This Kindred profile is unavailable.");
  return parse(row.payload);
}
function validRequestId(value: unknown): value is string {
  return typeof value === "string" && /^[A-Za-z0-9_-]{12,80}$/.test(value);
}
export async function handleD1WalletRequest(request: Request, env: Env, deps: WalletDeps): Promise<Response> {
  if (!env.DB) throw new HttpError(503, "D1_NOT_CONFIGURED", "D1 database binding DB is not available.");
  const user = await authenticate(request, env, deps);
  const db = env.DB, url = new URL(request.url), path = url.pathname, method = request.method.toUpperCase();
  const now = iso(deps.nowMs);

  if (path === "/v1/wallet" && method === "GET") {
    await ensureWallet(db, user, now);
    const account = await db.prepare("SELECT coin_balance,gift_balance,pending_withdrawal_balance,updated_at FROM wallet_accounts WHERE uid=?")
      .bind(user.uid).first<{coin_balance:number;gift_balance:number;pending_withdrawal_balance:number;updated_at:string}>();
    const transactions = await db.prepare("SELECT id,entry_type,coin_delta,gift_delta,counterparty_uid,message,created_at FROM wallet_transactions WHERE owner_uid=? ORDER BY created_at DESC LIMIT 25")
      .bind(user.uid).all<{id:string;entry_type:string;coin_delta:number;gift_delta:number;counterparty_uid:string|null;message:string|null;created_at:string}>();
    const withdrawals = await db.prepare("SELECT id,amount_coins,status,created_at FROM gift_withdrawals WHERE user_uid=? ORDER BY created_at DESC LIMIT 10")
      .bind(user.uid).all<{id:string;amount_coins:number;status:string;created_at:string}>();
    return json({
      ok: true,
      wallet: {
        coinBalance: account?.coin_balance ?? 0,
        giftBalance: account?.gift_balance ?? 0,
        pendingWithdrawalBalance: account?.pending_withdrawal_balance ?? 0,
        updatedAt: account?.updated_at ?? now,
      },
      transactions: transactions.results ?? [],
      withdrawals: withdrawals.results ?? [],
      coinPurchasesEnabled: false,
      withdrawalsEnabled: false,
    });
  }

  if (path === "/v1/wallet/gifts" && method === "POST") {
    const body = await request.json().catch(() => null) as Record<string, unknown> | null;
    if (!body || typeof body !== "object" || Array.isArray(body)) throw new HttpError(400, "INVALID_BODY", "A gift request is required.");
    const recipientUid = typeof body.recipientUid === "string" ? body.recipientUid.trim() : "";
    const amount = Number(body.amountCoins);
    const message = typeof body.message === "string" ? body.message.trim() : "";
    const giftId = body.requestId;
    if (!recipientUid || recipientUid.length > 128 || recipientUid === user.uid) throw new HttpError(400, "INVALID_RECIPIENT", "Choose another valid Kindred member.");
    if (!Number.isSafeInteger(amount) || amount < 1 || amount > 100000) throw new HttpError(400, "INVALID_AMOUNT", "Gift amounts must be between 1 and 100,000 coins.");
    if (message.length > 140) throw new HttpError(400, "MESSAGE_TOO_LONG", "Gift messages cannot exceed 140 characters.");
    if (!validRequestId(giftId)) throw new HttpError(400, "INVALID_REQUEST_ID", "A valid unique gift request ID is required.");
    const [senderProfile, recipientProfile] = await Promise.all([profile(db, user.uid), profile(db, recipientUid)]);
    if (senderProfile.suspended === true || recipientProfile.suspended === true) throw new HttpError(403, "ACCOUNT_UNAVAILABLE", "A suspended account cannot send or receive gifts.");
    const blocked = await db.prepare("SELECT 1 FROM blocks WHERE (blocker_uid=? AND blocked_uid=?) OR (blocker_uid=? AND blocked_uid=?) LIMIT 1")
      .bind(user.uid, recipientUid, recipientUid, user.uid).first();
    if (blocked) throw new HttpError(403, "GIFT_BLOCKED", "Gifts are unavailable between these accounts.");
    const recent = await db.prepare("SELECT COUNT(*) AS total FROM gift_transfers WHERE sender_uid=? AND created_at>=?")
      .bind(user.uid, iso(deps.nowMs - 60_000)).first<{total:number}>();
    if ((recent?.total ?? 0) >= 10) throw new HttpError(429, "GIFT_RATE_LIMIT", "You have sent too many gifts. Please wait a moment.");
    await ensureWallet(db, user, now);
    await db.prepare("INSERT INTO wallet_accounts(uid,created_at,updated_at) VALUES(?,?,?) ON CONFLICT(uid) DO NOTHING")
      .bind(recipientUid, now, now).run();
    const existing = await db.prepare("SELECT sender_uid,recipient_uid,amount_coins FROM gift_transfers WHERE id=?")
      .bind(giftId).first<{sender_uid:string;recipient_uid:string;amount_coins:number}>();
    if (existing) {
      if (existing.sender_uid !== user.uid || existing.recipient_uid !== recipientUid || existing.amount_coins !== amount) {
        throw new HttpError(409, "DUPLICATE_GIFT", "This gift request ID has already been used.");
      }
      const account = await db.prepare("SELECT coin_balance FROM wallet_accounts WHERE uid=?").bind(user.uid).first<{coin_balance:number}>();
      return json({ ok: true, giftId, amountCoins: amount, coinBalance: account?.coin_balance ?? 0, alreadyProcessed: true });
    }
    const senderLedgerId = giftId + "_S";
    const recipientLedgerId = giftId + "_R";
    await db.batch([
      db.prepare("UPDATE wallet_accounts SET coin_balance=coin_balance-?,updated_at=? WHERE uid=? AND coin_balance>=?")
        .bind(amount, now, user.uid, amount),
      db.prepare("INSERT INTO gift_transfers(id,sender_uid,recipient_uid,amount_coins,message,created_at) SELECT ?,?,?,?,?,? WHERE changes()=1")
        .bind(giftId, user.uid, recipientUid, amount, message || null, now),
      db.prepare("UPDATE wallet_accounts SET gift_balance=gift_balance+?,updated_at=? WHERE uid=? AND EXISTS(SELECT 1 FROM gift_transfers WHERE id=?)")
        .bind(amount, now, recipientUid, giftId),
      db.prepare("INSERT INTO wallet_transactions(id,owner_uid,entry_type,coin_delta,gift_delta,counterparty_uid,message,created_at,reference_id) SELECT ?,?,'GIFT_SENT',?,?,?, ?,?,? WHERE EXISTS(SELECT 1 FROM gift_transfers WHERE id=?)")
        .bind(senderLedgerId, user.uid, -amount, 0, recipientUid, message || null, now, giftId, giftId),
      db.prepare("INSERT INTO wallet_transactions(id,owner_uid,entry_type,coin_delta,gift_delta,counterparty_uid,message,created_at,reference_id) SELECT ?,?,'GIFT_RECEIVED',?,?,?, ?,?,? WHERE EXISTS(SELECT 1 FROM gift_transfers WHERE id=?)")
        .bind(recipientLedgerId, recipientUid, 0, amount, user.uid, message || null, now, giftId, giftId),
    ]);
    const transfer = await db.prepare("SELECT id FROM gift_transfers WHERE id=?").bind(giftId).first();
    if (!transfer) throw new HttpError(409, "INSUFFICIENT_COINS", "You do not have enough coins to send this gift.");
    const updated = await db.prepare("SELECT coin_balance FROM wallet_accounts WHERE uid=?").bind(user.uid).first<{coin_balance:number}>();
    return json({ ok: true, giftId, amountCoins: amount, coinBalance: updated?.coin_balance ?? 0 });
  }

  if (path === "/v1/wallet/withdrawals" && method === "POST") {
    const body = await request.json().catch(() => null) as Record<string, unknown> | null;
    if (!body || typeof body !== "object" || Array.isArray(body)) throw new HttpError(400, "INVALID_BODY", "A withdrawal request is required.");
    const amount = Number(body.amountCoins), requestId = body.requestId;
    if (!Number.isSafeInteger(amount) || amount < 1 || amount > 1000000) throw new HttpError(400, "INVALID_AMOUNT", "Enter a valid gift balance amount.");
    if (!validRequestId(requestId)) throw new HttpError(400, "INVALID_REQUEST_ID", "A valid unique withdrawal request ID is required.");
    if (!user.emailVerified) throw new HttpError(403, "EMAIL_VERIFICATION_REQUIRED", "Verify your email before requesting a withdrawal.");
    const accountProfile = await profile(db, user.uid);
    if (accountProfile.isVerified !== true) throw new HttpError(403, "IDENTITY_VERIFICATION_REQUIRED", "Complete Kindred identity verification before requesting a withdrawal.");
    await ensureWallet(db, user, now);
    const existing = await db.prepare("SELECT user_uid,amount_coins,status FROM gift_withdrawals WHERE id=?")
      .bind(requestId).first<{user_uid:string;amount_coins:number;status:string}>();
    if (existing) {
      if (existing.user_uid !== user.uid || existing.amount_coins !== amount) {
        throw new HttpError(409, "DUPLICATE_WITHDRAWAL", "This withdrawal request ID has already been used.");
      }
      return json({ ok: true, withdrawalId: requestId, status: existing.status, amountCoins: amount, alreadyProcessed: true });
    }
    await db.batch([
      db.prepare("UPDATE wallet_accounts SET gift_balance=gift_balance-?,pending_withdrawal_balance=pending_withdrawal_balance+?,updated_at=? WHERE uid=? AND gift_balance>=?")
        .bind(amount, amount, now, user.uid, amount),
      db.prepare("INSERT INTO gift_withdrawals(id,user_uid,amount_coins,status,created_at,updated_at) SELECT ?,?,?,'PENDING_REVIEW',?,? WHERE changes()=1")
        .bind(requestId, user.uid, amount, now, now),
      db.prepare("INSERT INTO wallet_transactions(id,owner_uid,entry_type,coin_delta,gift_delta,counterparty_uid,message,created_at,reference_id) SELECT ?,?,'WITHDRAWAL_REQUESTED',0,?,NULL,NULL,?,? WHERE EXISTS(SELECT 1 FROM gift_withdrawals WHERE id=?)")
        .bind(requestId + "_W", user.uid, -amount, now, requestId, requestId),
    ]);
    const withdrawal = await db.prepare("SELECT id,status FROM gift_withdrawals WHERE id=?").bind(requestId).first<{id:string;status:string}>();
    if (!withdrawal) throw new HttpError(409, "INSUFFICIENT_GIFT_BALANCE", "Your available gift balance is not enough for this withdrawal.");
    return json({ ok: true, withdrawalId: requestId, status: withdrawal.status, amountCoins: amount });
  }

  if (path === "/v1/wallet/purchases" && method === "POST") {
    throw new HttpError(503, "COIN_PURCHASES_DISABLED", "Coin purchases will be enabled after Kindred connects and verifies its store payment provider.");
  }

  throw new HttpError(404, "NOT_FOUND", "Wallet route not found.");
}

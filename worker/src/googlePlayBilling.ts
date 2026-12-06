import { getGoogleServiceAccountAccessToken } from "./googleAuth.ts";
import { HttpError } from "./types.ts";
import type { Env } from "./types.ts";

export const ANDROID_PUBLISHER_SCOPE = "https://www.googleapis.com/auth/androidpublisher";
export const ANDROID_PUBLISHER_API_BASE = "https://androidpublisher.googleapis.com/androidpublisher/v3";
export const DEFAULT_KINDRED_PACKAGE_NAME = "com.aistudio.kindred.vkqmrx";

export interface BlueTickCatalogEntry {
  planId: string;
  productId: string;
  tier: string;
  title: string;
  defaultDurationMs: number;
}

export const BLUE_TICK_CATALOG: Readonly<Record<string, BlueTickCatalogEntry>> = {
  kindred_verified_monthly: {
    planId: "monthly_blue",
    productId: "kindred_verified_monthly",
    tier: "BLUE_MONTHLY",
    title: "Monthly Blue",
    defaultDurationMs: 31 * 24 * 60 * 60 * 1000,
  },
  kindred_verified_quarterly: {
    planId: "quarterly_blue",
    productId: "kindred_verified_quarterly",
    tier: "BLUE_QUARTERLY",
    title: "Quarterly Plus",
    defaultDurationMs: 93 * 24 * 60 * 60 * 1000,
  },
  kindred_verified_annual: {
    planId: "annual_blue",
    productId: "kindred_verified_annual",
    tier: "BLUE_ANNUAL",
    title: "Annual Creator",
    defaultDurationMs: 366 * 24 * 60 * 60 * 1000,
  },
  kindred_verified_eur199: {
    planId: "starter_eur199",
    productId: "kindred_verified_eur199",
    tier: "BLUE_STARTER",
    title: "Blue Tick Creator",
    defaultDurationMs: 31 * 24 * 60 * 60 * 1000,
  },
};

export type GoogleSubscriptionState =
  | "SUBSCRIPTION_STATE_UNSPECIFIED"
  | "SUBSCRIPTION_STATE_PENDING"
  | "SUBSCRIPTION_STATE_ACTIVE"
  | "SUBSCRIPTION_STATE_PAUSED"
  | "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"
  | "SUBSCRIPTION_STATE_ON_HOLD"
  | "SUBSCRIPTION_STATE_CANCELED"
  | "SUBSCRIPTION_STATE_EXPIRED"
  | "SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED"
  | string;

export type GoogleAcknowledgementState =
  | "ACKNOWLEDGEMENT_STATE_UNSPECIFIED"
  | "ACKNOWLEDGEMENT_STATE_PENDING"
  | "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"
  | string;

export interface GooglePlayLineItemV2 {
  productId?: string;
  expiryTime?: string;
  autoRenewingPlan?: {
    autoRenewEnabled?: boolean;
  };
  prepaidPlan?: {
    allowExtendAfterTime?: string;
  };
  offerDetails?: {
    basePlanId?: string;
    offerId?: string;
    offerTags?: string[];
  };
}

export interface GooglePlaySubscriptionPurchaseV2 {
  kind?: string;
  regionCode?: string;
  startTime?: string;
  subscriptionState?: GoogleSubscriptionState;
  latestOrderId?: string;
  linkedPurchaseToken?: string;
  acknowledgementState?: GoogleAcknowledgementState;
  testPurchase?: Record<string, unknown>;
  canceledStateContext?: Record<string, unknown>;
  externalAccountIdentifiers?: {
    obfuscatedExternalAccountId?: string;
    obfuscatedExternalProfileId?: string;
  };
  lineItems?: GooglePlayLineItemV2[];
}

export interface VerifyGooglePlayPurchaseInput {
  uid: string;
  packageName?: string;
  productId: string;
  purchaseToken: string;
  expectedBasePlanId?: string;
  allowSameUserIdempotency?: boolean;
}

export interface VerifiedGooglePlaySubscription {
  uid: string;
  packageName: string;
  productId: string;
  basePlanId: string;
  offerId?: string;
  planId: string;
  tier: string;
  title: string;
  latestOrderId: string;
  subscriptionState: "SUBSCRIPTION_STATE_ACTIVE";
  acknowledged: boolean;
  autoRenewEnabled: boolean;
  isTestPurchase: boolean;
  regionCode?: string;
  startTimeMs?: number;
  expiryTimeMs: number;
  expiryTimeIso: string;
  tokenHash: string;
  linkedTokenHash?: string;
  claimStatus: "CLAIMED" | "ALREADY_OWNED";
}

export type TokenClaimStatus = "ACTIVE" | "SUPERSEDED" | "REVOKED";

export interface PurchaseTokenClaimRecord {
  tokenHash: string;
  ownerUid: string;
  packageName: string;
  productId: string;
  basePlanId: string;
  latestOrderId: string;
  expiryTimeMs: number;
  status: TokenClaimStatus;
  claimedAtSec: number;
}

export interface ClaimTokenParams {
  tokenHash: string;
  linkedTokenHash?: string;
  ownerUid: string;
  packageName: string;
  productId: string;
  basePlanId: string;
  latestOrderId: string;
  expiryTimeMs: number;
  nowSec: number;
  allowSameUserIdempotency: boolean;
}

export interface PurchaseTokenStore {
  claimToken(params: ClaimTokenParams): Promise<{
    claimStatus: "CLAIMED" | "ALREADY_OWNED";
    record: PurchaseTokenClaimRecord;
  }>;
  markTokenStatus?(tokenHash: string, status: TokenClaimStatus): Promise<void>;
  getClaim?(tokenHash: string): Promise<PurchaseTokenClaimRecord | null>;
}

/**
 * In-memory atomic check-and-set store used in Phase 1 unit tests and single-isolate checks.
 * Phase 2 layers a durable D1-backed transactional PurchaseTokenStore behind the same interface.
 */
export class InMemoryPurchaseTokenStore implements PurchaseTokenStore {
  private readonly claims = new Map<string, PurchaseTokenClaimRecord>();

  async claimToken(params: ClaimTokenParams): Promise<{
    claimStatus: "CLAIMED" | "ALREADY_OWNED";
    record: PurchaseTokenClaimRecord;
  }> {
    if (params.linkedTokenHash) {
      const linked = this.claims.get(params.linkedTokenHash);
      if (linked) {
        if (linked.ownerUid !== params.ownerUid) {
          throw new HttpError(
            409,
            "TOKEN_ALREADY_CLAIMED",
            "Linked Google Play purchase token belongs to another account."
          );
        }
        this.claims.set(params.linkedTokenHash, {
          ...linked,
          status: "SUPERSEDED",
        });
      }
    }

    const existing = this.claims.get(params.tokenHash);
    if (existing) {
      if (existing.status === "SUPERSEDED") {
        throw new HttpError(
          409,
          "TOKEN_SUPERSEDED",
          "This purchase token has been superseded by a newer subscription purchase."
        );
      }
      if (existing.status === "REVOKED") {
        throw new HttpError(
          409,
          "TOKEN_REVOKED",
          "This purchase token has been revoked and cannot be reused."
        );
      }
      if (existing.ownerUid !== params.ownerUid) {
        throw new HttpError(
          409,
          "TOKEN_ALREADY_CLAIMED",
          "This Google Play purchase token has already been claimed by another account."
        );
      }
      if (!params.allowSameUserIdempotency) {
        throw new HttpError(
          409,
          "TOKEN_REUSED",
          "This Google Play purchase token has already been redeemed."
        );
      }
      if (existing.productId !== params.productId || existing.basePlanId !== params.basePlanId) {
        throw new HttpError(
          409,
          "TOKEN_MISMATCH",
          "Purchase token was previously claimed for a different product or base plan."
        );
      }

      const updated: PurchaseTokenClaimRecord = {
        ...existing,
        latestOrderId: params.latestOrderId,
        expiryTimeMs: params.expiryTimeMs,
      };
      this.claims.set(params.tokenHash, updated);
      return { claimStatus: "ALREADY_OWNED", record: updated };
    }

    const created: PurchaseTokenClaimRecord = {
      tokenHash: params.tokenHash,
      ownerUid: params.ownerUid,
      packageName: params.packageName,
      productId: params.productId,
      basePlanId: params.basePlanId,
      latestOrderId: params.latestOrderId,
      expiryTimeMs: params.expiryTimeMs,
      status: "ACTIVE",
      claimedAtSec: params.nowSec,
    };
    this.claims.set(params.tokenHash, created);
    return { claimStatus: "CLAIMED", record: created };
  }

  async markTokenStatus(tokenHash: string, status: TokenClaimStatus): Promise<void> {
    const existing = this.claims.get(tokenHash);
    if (existing) {
      this.claims.set(tokenHash, { ...existing, status });
    }
  }

  async getClaim(tokenHash: string): Promise<PurchaseTokenClaimRecord | null> {
    return this.claims.get(tokenHash) ?? null;
  }
}

export interface GooglePlayVerifyDeps {
  fetcher?: typeof fetch;
  nowSec?: () => number;
  tokenStore?: PurchaseTokenStore;
}

export async function sha256Hex(input: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(input));
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

export function resolveExpectedPackageName(env: Env): string {
  const pkg = env.GOOGLE_PLAY_PACKAGE_NAME?.trim() || DEFAULT_KINDRED_PACKAGE_NAME;
  if (!/^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$/.test(pkg) || pkg.length > 160) {
    throw new HttpError(
      500,
      "SERVER_MISCONFIGURED",
      "GOOGLE_PLAY_PACKAGE_NAME is not a valid Android application ID."
    );
  }
  return pkg;
}

export function parseAllowedBasePlansMap(env: Env): Record<string, string[]> {
  const raw = env.GOOGLE_PLAY_ALLOWED_BASE_PLANS_JSON?.trim() ?? "";
  if (!raw) return {};

  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    throw new HttpError(
      500,
      "SERVER_MISCONFIGURED",
      "GOOGLE_PLAY_ALLOWED_BASE_PLANS_JSON is not valid JSON."
    );
  }

  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new HttpError(
      500,
      "SERVER_MISCONFIGURED",
      "GOOGLE_PLAY_ALLOWED_BASE_PLANS_JSON must map productId to basePlanId list."
    );
  }

  const out: Record<string, string[]> = {};
  for (const [productId, value] of Object.entries(parsed as Record<string, unknown>)) {
    if (typeof value === "string" && value.trim()) {
      out[productId] = [value.trim()];
    } else if (Array.isArray(value)) {
      const cleanList = value
        .filter((item): item is string => typeof item === "string" && item.trim().length > 0)
        .map((item) => item.trim());
      if (cleanList.length > 0) {
        out[productId] = cleanList;
      }
    }
  }
  return out;
}

export function validateVerifyPurchaseInput(
  input: VerifyGooglePlayPurchaseInput,
  env: Env
): {
  uid: string;
  packageName: string;
  catalogEntry: BlueTickCatalogEntry;
  purchaseToken: string;
  expectedBasePlanId?: string;
  allowSameUserIdempotency: boolean;
} {
  const uid = input.uid.trim();
  if (!uid || uid.length > 128) {
    throw new HttpError(401, "AUTH_REQUIRED", "Authenticated user ID is required.");
  }

  const expectedPackageName = resolveExpectedPackageName(env);
  const suppliedPackage = input.packageName?.trim();
  if (suppliedPackage && suppliedPackage !== expectedPackageName) {
    throw new HttpError(
      403,
      "PACKAGE_NAME_MISMATCH",
      `Package name '${suppliedPackage}' is not authorized for this Kindred backend.`
    );
  }

  const productId = input.productId.trim();
  const catalogEntry = BLUE_TICK_CATALOG[productId];
  if (!catalogEntry) {
    throw new HttpError(
      400,
      "INVALID_PRODUCT_ID",
      `Unknown Blue Tick subscription productId '${productId}'.`
    );
  }

  const purchaseToken = input.purchaseToken.trim();
  if (
    purchaseToken.length < 16 ||
    purchaseToken.length > 1024 ||
    !/^[A-Za-z0-9._:-]+$/.test(purchaseToken)
  ) {
    throw new HttpError(
      400,
      "INVALID_PURCHASE_TOKEN",
      "Google Play purchaseToken is missing or malformed."
    );
  }

  const expectedBasePlanId = input.expectedBasePlanId?.trim() || undefined;
  if (
    expectedBasePlanId &&
    (expectedBasePlanId.length > 128 || !/^[A-Za-z0-9._-]+$/.test(expectedBasePlanId))
  ) {
    throw new HttpError(400, "INVALID_BASE_PLAN", "basePlanId format is invalid.");
  }

  return {
    uid,
    packageName: expectedPackageName,
    catalogEntry,
    purchaseToken,
    expectedBasePlanId,
    allowSameUserIdempotency: input.allowSameUserIdempotency ?? true,
  };
}

export async function fetchGooglePlaySubscriptionV2(
  env: Env,
  packageName: string,
  purchaseToken: string,
  deps: GooglePlayVerifyDeps = {}
): Promise<GooglePlaySubscriptionPurchaseV2> {
  const fetcher = deps.fetcher ?? fetch;
  const accessToken = await getGoogleServiceAccountAccessToken(env, {
    scopes: [ANDROID_PUBLISHER_SCOPE],
    nowSec: deps.nowSec,
    fetcher,
  });

  const url =
    `${ANDROID_PUBLISHER_API_BASE}/applications/${encodeURIComponent(packageName)}` +
    `/purchases/subscriptionsv2/tokens/${encodeURIComponent(purchaseToken)}`;

  const res = await fetcher(url, {
    method: "GET",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      Accept: "application/json",
    },
  });

  if (res.status === 404) {
    throw new HttpError(404, "PURCHASE_NOT_FOUND", "Google Play purchase token was not found.");
  }
  if (res.status === 400) {
    throw new HttpError(400, "INVALID_PURCHASE_TOKEN", "Google Play rejected the purchase token.");
  }
  if (res.status === 410) {
    throw new HttpError(410, "PURCHASE_EXPIRED", "Google Play subscription token is expired or no longer valid.");
  }
  if (res.status === 401 || res.status === 403) {
    throw new HttpError(
      502,
      "GOOGLE_PLAY_AUTH_ERROR",
      `Google Play Developer API authorization failed (${res.status}).`
    );
  }
  if (!res.ok) {
    throw new HttpError(
      503,
      "GOOGLE_PLAY_UNAVAILABLE",
      `Google Play verification API returned status ${res.status}.`
    );
  }

  const json = (await res.json().catch(() => null)) as GooglePlaySubscriptionPurchaseV2 | null;
  if (!json || typeof json !== "object") {
    throw new HttpError(502, "INVALID_PLAY_RESPONSE", "Google Play returned an empty or invalid JSON payload.");
  }
  return json;
}

export function assertActiveSubscriptionState(purchase: GooglePlaySubscriptionPurchaseV2): void {
  const state = purchase.subscriptionState;
  switch (state) {
    case "SUBSCRIPTION_STATE_ACTIVE":
      break;
    case "SUBSCRIPTION_STATE_PENDING":
      throw new HttpError(
        402,
        "PURCHASE_PENDING",
        "Subscription payment is still pending confirmation from Google Play."
      );
    case "SUBSCRIPTION_STATE_CANCELED":
    case "SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED":
      throw new HttpError(
        409,
        "PURCHASE_CANCELED",
        "Subscription has been cancelled and cannot activate Blue Tick."
      );
    case "SUBSCRIPTION_STATE_EXPIRED":
      throw new HttpError(
        410,
        "PURCHASE_EXPIRED",
        "Subscription has expired on Google Play."
      );
    case "SUBSCRIPTION_STATE_ON_HOLD":
      throw new HttpError(
        402,
        "PURCHASE_ON_HOLD",
        "Subscription is on hold due to a payment issue."
      );
    case "SUBSCRIPTION_STATE_PAUSED":
      throw new HttpError(
        409,
        "PURCHASE_PAUSED",
        "Subscription is currently paused."
      );
    case "SUBSCRIPTION_STATE_IN_GRACE_PERIOD":
      throw new HttpError(
        402,
        "PURCHASE_IN_GRACE_PERIOD",
        "Subscription is in billing grace period and requires payment resolution."
      );
    default:
      throw new HttpError(
        400,
        "INVALID_PURCHASE_STATE",
        `Unsupported or unspecified Google Play subscription state '${String(state ?? "")}'.`
      );
  }

  if (purchase.canceledStateContext && Object.keys(purchase.canceledStateContext).length > 0) {
    throw new HttpError(
      409,
      "PURCHASE_CANCELED",
      "Subscription includes a cancellation context and cannot activate Blue Tick."
    );
  }
}

export async function validateSubscriptionPurchaseV2Response(
  raw: GooglePlaySubscriptionPurchaseV2,
  params: {
    uid: string;
    packageName: string;
    catalogEntry: BlueTickCatalogEntry;
    expectedBasePlanId?: string;
    tokenHash: string;
    linkedTokenHash?: string;
    env: Env;
    nowSec: number;
  }
): Promise<Omit<VerifiedGooglePlaySubscription, "claimStatus">> {
  const { uid, packageName, catalogEntry, expectedBasePlanId, tokenHash, linkedTokenHash, env, nowSec } = params;

  const isTestPurchase = Boolean(raw.testPurchase);
  const allowTestPurchases =
    (env.GOOGLE_PLAY_ALLOW_TEST_PURCHASES ?? "true").trim().toLowerCase() !== "false";
  if (isTestPurchase && !allowTestPurchases) {
    throw new HttpError(
      403,
      "TEST_PURCHASE_NOT_ALLOWED",
      "Test purchases are disabled for this environment."
    );
  }

  assertActiveSubscriptionState(raw);

  const obfuscatedAccountId = raw.externalAccountIdentifiers?.obfuscatedExternalAccountId?.trim();
  if (obfuscatedAccountId) {
    const uidSha256 = await sha256Hex(uid);
    if (obfuscatedAccountId !== uid && obfuscatedAccountId.toLowerCase() !== uidSha256) {
      throw new HttpError(
        403,
        "ACCOUNT_MISMATCH",
        "Google Play purchase belongs to a different account identifier."
      );
    }
  }

  const latestOrderId = raw.latestOrderId?.trim() ?? "";
  if (!latestOrderId) {
    throw new HttpError(
      502,
      "INVALID_PLAY_RESPONSE",
      "Google Play subscription response is missing latestOrderId."
    );
  }

  const lineItems = Array.isArray(raw.lineItems) ? raw.lineItems : [];
  if (lineItems.length === 0) {
    throw new HttpError(
      502,
      "INVALID_PLAY_RESPONSE",
      "Google Play subscription response contains no lineItems."
    );
  }

  const matchedLine = lineItems.find((item) => item.productId?.trim() === catalogEntry.productId);
  if (!matchedLine) {
    throw new HttpError(
      409,
      "PRODUCT_ID_MISMATCH",
      `Google Play purchase token is not for subscription product '${catalogEntry.productId}'.`
    );
  }

  const basePlanId = matchedLine.offerDetails?.basePlanId?.trim() ?? "";
  if (!basePlanId) {
    throw new HttpError(
      400,
      "MISSING_BASE_PLAN",
      "Google Play subscription line item is missing offerDetails.basePlanId."
    );
  }

  if (expectedBasePlanId && basePlanId !== expectedBasePlanId) {
    throw new HttpError(
      409,
      "BASE_PLAN_MISMATCH",
      `Expected base plan '${expectedBasePlanId}', but Google Play reported '${basePlanId}'.`
    );
  }

  const allowedBasePlansMap = parseAllowedBasePlansMap(env);
  const allowedBasePlans = allowedBasePlansMap[catalogEntry.productId];
  if (allowedBasePlans && !allowedBasePlans.includes(basePlanId)) {
    throw new HttpError(
      403,
      "DISALLOWED_BASE_PLAN",
      `Base plan '${basePlanId}' is not permitted for '${catalogEntry.productId}'.`
    );
  }

  const expiryTimeRaw = matchedLine.expiryTime?.trim() ?? "";
  const expiryTimeMs = Date.parse(expiryTimeRaw);
  if (!expiryTimeRaw || !Number.isFinite(expiryTimeMs)) {
    throw new HttpError(
      502,
      "INVALID_PLAY_RESPONSE",
      "Google Play subscription line item is missing a valid expiryTime."
    );
  }

  const nowMs = nowSec * 1000;
  if (expiryTimeMs <= nowMs) {
    throw new HttpError(
      410,
      "PURCHASE_EXPIRED",
      "Google Play subscription has already expired."
    );
  }

  const parsedStartMs = raw.startTime ? Date.parse(raw.startTime) : Number.NaN;
  const acknowledgementState = raw.acknowledgementState?.trim();

  return {
    uid,
    packageName,
    productId: catalogEntry.productId,
    basePlanId,
    offerId: matchedLine.offerDetails?.offerId?.trim() || undefined,
    planId: catalogEntry.planId,
    tier: catalogEntry.tier,
    title: catalogEntry.title,
    latestOrderId,
    subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
    acknowledged: acknowledgementState === "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
    autoRenewEnabled: matchedLine.autoRenewingPlan?.autoRenewEnabled ?? false,
    isTestPurchase,
    regionCode: raw.regionCode?.trim() || undefined,
    startTimeMs: Number.isFinite(parsedStartMs) ? parsedStartMs : undefined,
    expiryTimeMs,
    expiryTimeIso: new Date(expiryTimeMs).toISOString(),
    tokenHash,
    linkedTokenHash,
  };
}

export async function verifyAndClaimGooglePlaySubscription(
  env: Env,
  input: VerifyGooglePlayPurchaseInput,
  deps: GooglePlayVerifyDeps = {}
): Promise<VerifiedGooglePlaySubscription> {
  const nowSec = deps.nowSec?.() ?? Math.floor(Date.now() / 1000);
  const validated = validateVerifyPurchaseInput(input, env);
  const tokenHash = await sha256Hex(validated.purchaseToken);

  const rawPurchase = await fetchGooglePlaySubscriptionV2(
    env,
    validated.packageName,
    validated.purchaseToken,
    deps
  );

  const linkedRaw = rawPurchase.linkedPurchaseToken?.trim();
  const linkedTokenHash = linkedRaw ? await sha256Hex(linkedRaw) : undefined;

  const verified = await validateSubscriptionPurchaseV2Response(rawPurchase, {
    uid: validated.uid,
    packageName: validated.packageName,
    catalogEntry: validated.catalogEntry,
    expectedBasePlanId: validated.expectedBasePlanId,
    tokenHash,
    linkedTokenHash,
    env,
    nowSec,
  });

  if (deps.tokenStore) {
    const claimResult = await deps.tokenStore.claimToken({
      tokenHash: verified.tokenHash,
      linkedTokenHash: verified.linkedTokenHash,
      ownerUid: verified.uid,
      packageName: verified.packageName,
      productId: verified.productId,
      basePlanId: verified.basePlanId,
      latestOrderId: verified.latestOrderId,
      expiryTimeMs: verified.expiryTimeMs,
      nowSec,
      allowSameUserIdempotency: validated.allowSameUserIdempotency,
    });
    return {
      ...verified,
      claimStatus: claimResult.claimStatus,
    };
  }

  return {
    ...verified,
    claimStatus: "CLAIMED",
  };
}

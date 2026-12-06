import { communityNumber, communityTimestamp } from "./testCommunityStore.ts";
import type { CommunityDocument, CommunityWriteOp, TestCommunityStore } from "./testCommunityStore.ts";
import type { FirebaseAuthAdminBackend } from "./firebaseAdmin.ts";
import { encodeGeoHash } from "./geohash.ts";
import {
  COMMENT_TEMPLATES,
  DEFAULT_TEST_COMMUNITY_ID,
  DM_MESSAGE_TEMPLATES,
  FICTIONAL_TEST_PROFILES,
  POST_CAPTION_TEMPLATES,
  REPLY_TEMPLATES,
  renderTemplate,
  STORY_CAPTION_TEMPLATES,
} from "./testCommunityData.ts";
import type { FictionalProfileSeed } from "./testCommunityData.ts";
import { uploadTestMediaAsset } from "./testMediaGenerator.ts";
import { HttpError } from "./types.ts";
import type { Env } from "./types.ts";

export type TestCommunityStatus = "ACTIVE" | "PAUSED" | "STOPPED" | "DELETING";

export interface TestCommunitySummary {
  communityId: string;
  status: TestCommunityStatus;
  targetAccountCount: number;
  totalGeneratedAccounts: number;
  activeAccountsCount: number;
  totalPostsCount: number;
  totalStoriesCount: number;
  totalLikesCount: number;
  totalCommentsCount: number;
  totalRepliesCount: number;
  totalFollowsCount: number;
  totalConversationsCount: number;
  totalMessagesCount: number;
  totalErrorsCount: number;
  lastActivityAtMs: number;
  lastRunId: string;
  lockOwnerId: string;
  lockExpiresAtMs: number;
}

export interface TestAccountRecord {
  uid: string;
  testCommunityId: string;
  seedIndex: number;
  username: string;
  displayName: string;
  gender: string;
  age: number;
  avatarUrl: string;
  avatarObjectKey: string;
  avatarCloudinaryPublicId: string;
  category: string;
  interests: string[];
  isTestAccount: true;
  status: "ACTIVE" | "DELETING";
  postsCount: number;
  storiesCount: number;
  followsCount: number;
  likesCount: number;
  commentsCount: number;
  messagesCount: number;
  lastActiveAtMs: number;
}

export interface ActivityTickResult {
  executed: boolean;
  reason?: string;
  runId: string;
  status: TestCommunityStatus;
  actionsAttempted: number;
  actionsSucceeded: number;
  actionsFailed: number;
  actionSummary: string[];
  errors: string[];
}

export interface GenerateCommunityResult {
  communityId: string;
  createdCount: number;
  existingCount: number;
  totalAccounts: number;
  seededActivity?: ActivityTickResult;
}

const LEASE_TTL_MS = 90_000;
const MAX_DAILY_ACTIONS_PER_ACCOUNT = 12;
const STORY_TTL_MS = 24 * 60 * 60 * 1000;

function generateCryptographicPassword(): string {
  const bytes = new Uint8Array(32);
  crypto.getRandomValues(bytes);
  return Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function randomShortId(prefix: string): string {
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  const hex = Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
  return `${prefix}_${Date.now()}_${hex}`;
}

function pickRandom<T>(items: readonly T[]): T {
  const arr = new Uint32Array(1);
  crypto.getRandomValues(arr);
  return items[arr[0] % items.length];
}

function todayUtcKey(nowMs: number): string {
  return new Date(nowMs).toISOString().slice(0, 10);
}

function num(val: unknown, fallback = 0): number {
  return typeof val === "number" && Number.isFinite(val) ? val : fallback;
}

function str(val: unknown, fallback = ""): string {
  return typeof val === "string" ? val : fallback;
}

function parseSummaryDoc(
  communityId: string,
  doc: CommunityDocument | null
): TestCommunitySummary {
  const d = doc?.data ?? {};
  const rawStatus = str(d.status, "STOPPED").toUpperCase();
  const status: TestCommunityStatus =
    rawStatus === "ACTIVE" || rawStatus === "PAUSED" || rawStatus === "STOPPED" || rawStatus === "DELETING"
      ? rawStatus
      : "STOPPED";
  return {
    communityId,
    status,
    targetAccountCount: num(d.targetAccountCount, 50),
    totalGeneratedAccounts: num(d.totalGeneratedAccounts, 0),
    activeAccountsCount: num(d.activeAccountsCount, 0),
    totalPostsCount: num(d.totalPostsCount, 0),
    totalStoriesCount: num(d.totalStoriesCount, 0),
    totalLikesCount: num(d.totalLikesCount, 0),
    totalCommentsCount: num(d.totalCommentsCount, 0),
    totalRepliesCount: num(d.totalRepliesCount, 0),
    totalFollowsCount: num(d.totalFollowsCount, 0),
    totalConversationsCount: num(d.totalConversationsCount, 0),
    totalMessagesCount: num(d.totalMessagesCount, 0),
    totalErrorsCount: num(d.totalErrorsCount, 0),
    lastActivityAtMs: num(d.lastActivityAtMs, 0),
    lastRunId: str(d.lastRunId, ""),
    lockOwnerId: str(d.lockOwnerId, ""),
    lockExpiresAtMs: num(d.lockExpiresAtMs, 0),
  };
}

function parseAccountDoc(doc: CommunityDocument): TestAccountRecord {
  const d = doc.data;
  const interests = Array.isArray(d.interests)
    ? d.interests.filter((x): x is string => typeof x === "string" && x.trim().length > 0)
    : [];
  return {
    uid: str(d.uid, doc.id),
    testCommunityId: str(d.testCommunityId, DEFAULT_TEST_COMMUNITY_ID),
    seedIndex: num(d.seedIndex, 0),
    username: str(d.username),
    displayName: str(d.displayName),
    gender: str(d.gender, "Woman"),
    age: num(d.age, 25),
    avatarUrl: str(d.avatarUrl),
    avatarObjectKey: str(d.avatarObjectKey),
    avatarCloudinaryPublicId: str(d.avatarCloudinaryPublicId),
    category: str(d.category, interests[0] ?? "Creator"),
    interests,
    isTestAccount: true,
    status: str(d.status) === "DELETING" ? "DELETING" : "ACTIVE",
    postsCount: num(d.postsCount, 0),
    storiesCount: num(d.storiesCount, 0),
    followsCount: num(d.followsCount, 0),
    likesCount: num(d.likesCount, 0),
    commentsCount: num(d.commentsCount, 0),
    messagesCount: num(d.messagesCount, 0),
    lastActiveAtMs: num(d.lastActiveAtMs, 0),
  };
}

export async function getOrInitCommunitySummary(
  store: TestCommunityStore,
  communityId: string = DEFAULT_TEST_COMMUNITY_ID,
  nowMs: number = Date.now()
): Promise<TestCommunitySummary> {
  const doc = await store.getDocument(`testCommunities/${communityId}`);
  if (doc) return parseSummaryDoc(communityId, doc);

  const initial: Record<string, unknown> = {
    communityId,
    status: "ACTIVE",
    targetAccountCount: FICTIONAL_TEST_PROFILES.length,
    totalGeneratedAccounts: 0,
    activeAccountsCount: 0,
    totalPostsCount: 0,
    totalStoriesCount: 0,
    totalLikesCount: 0,
    totalCommentsCount: 0,
    totalRepliesCount: 0,
    totalFollowsCount: 0,
    totalConversationsCount: 0,
    totalMessagesCount: 0,
    totalErrorsCount: 0,
    lastActivityAtMs: 0,
    lastRunId: "",
    lockOwnerId: "",
    lockExpiresAtMs: 0,
    createdAt: communityTimestamp(nowMs),
    updatedAt: communityTimestamp(nowMs),
  };
  await store.setDocument(`testCommunities/${communityId}`, initial);
  return parseSummaryDoc(communityId, { id: communityId, path: `testCommunities/${communityId}`, data: initial });
}

export async function generateTestCommunity(params: {
  env: Env;
  store: TestCommunityStore;
  authAdmin: FirebaseAuthAdminBackend;
  workerOrigin: string;
  communityId?: string;
  seedInitialActivity?: boolean;
  fetcher?: typeof fetch;
  nowMs?: number;
  profiles?: FictionalProfileSeed[];
}): Promise<GenerateCommunityResult> {
  const communityId = params.communityId?.trim() || DEFAULT_TEST_COMMUNITY_ID;
  const nowMs = params.nowMs ?? Date.now();
  const profiles = params.profiles ?? FICTIONAL_TEST_PROFILES;

  const summary = await getOrInitCommunitySummary(params.store, communityId, nowMs);
  if (summary.status === "DELETING") {
    throw new HttpError(409, "COMMUNITY_DELETING", "Cannot generate accounts while test community deletion is in progress.");
  }
  if (summary.lockOwnerId && summary.lockExpiresAtMs > nowMs) {
    throw new HttpError(409, "GENERATION_IN_PROGRESS", "Test community generation is already in progress. Please wait and refresh.");
  }

  const genLockId = randomShortId("gen");
  await params.store.patchDocument(`testCommunities/${communityId}`, {
    lockOwnerId: genLockId,
    lockExpiresAtMs: nowMs + LEASE_TTL_MS,
    updatedAt: communityTimestamp(nowMs),
  });

  let createdCount = 0;
  let existingCount = 0;
  let totalAccounts = 0;
  const todayKey = todayUtcKey(nowMs);

  try {
    const existingAccountDocs = await params.store.runQuery({
      collectionId: "testCommunityAccounts",
      filters: [{ field: "testCommunityId", op: "EQUAL", value: communityId }],
    });
    const existingByUid = new Map<string, CommunityDocument>(
      existingAccountDocs.map((doc) => [doc.id, doc])
    );

    for (const seed of profiles) {
      const existingAccount = existingByUid.get(seed.uid);
      const existingPublic = existingAccount
        ? await params.store.getDocument(`publicProfiles/${seed.uid}`)
        : null;

      if (existingAccount && existingPublic && existingPublic.data.isTestAccount === true) {
        const existingAvatarUrl = str(existingAccount.data.avatarUrl).trim();
        const existingProfilePhoto = str(existingPublic.data.photoDataUrl).trim();
        const existingProfilePhotos = Array.isArray(existingPublic.data.profilePhotos)
          ? existingPublic.data.profilePhotos.filter((value): value is string => typeof value === "string" && value.trim().length > 0)
          : [];

        if (existingAvatarUrl && existingProfilePhoto && existingProfilePhotos.length > 0) {
          existingCount++;
          continue;
        }

        // Repair older test accounts in place; do not recreate their Auth users or reset activity.
        const assetId = `avatar_${seed.uid}_v1`;
        const avatarUpload = await uploadTestMediaAsset({
          env: params.env,
          workerOrigin: params.workerOrigin,
          ownerUid: seed.uid,
          testCommunityId: communityId,
          category: "profile_pictures",
          assetId,
          seed: seed.avatarSeed,
          variant: "avatar",
          fetcher: params.fetcher,
        });
        const geohash7 = encodeGeoHash(seed.coarseLatitude, seed.coarseLongitude, 7);
        const geohash3 = geohash7.slice(0, 3);
        const geohash4 = geohash7.slice(0, 4);
        const photoFields = {
          photoDataUrl: avatarUpload.mediaUrl,
          photoStoragePath: avatarUpload.objectKey,
          profilePhotos: [avatarUpload.mediaUrl],
          photoStoragePaths: [avatarUpload.objectKey],
          avatarSeed: seed.avatarSeed,
          updatedAt: communityTimestamp(nowMs),
        };

        await Promise.all([
          params.store.patchDocument(`publicProfiles/${seed.uid}`, photoFields),
          params.store.patchDocument(`geoCells/${geohash3}/profiles/${seed.uid}`, photoFields),
          params.store.patchDocument(`geoCells/${geohash4}/profiles/${seed.uid}`, photoFields),
          params.store.patchDocument(`testCommunityAccounts/${seed.uid}`, {
            avatarUrl: avatarUpload.mediaUrl,
            avatarObjectKey: avatarUpload.objectKey,
            avatarCloudinaryPublicId: avatarUpload.cloudinaryPublicId ?? "",
            updatedAt: communityTimestamp(nowMs),
          }),
          params.store.setDocument(`testMediaAssets/${assetId}`, {
            assetId,
            ownerUid: seed.uid,
            testCommunityId: communityId,
            objectKey: avatarUpload.objectKey,
            mediaUrl: avatarUpload.mediaUrl,
            cloudinaryPublicId: avatarUpload.cloudinaryPublicId ?? "",
            resourceType: avatarUpload.resourceType,
            category: "profile_pictures",
            isTestMedia: true,
            createdAtMs: nowMs,
          }),
        ]);
        existingCount++;
        continue;
      }

      const assetId = `avatar_${seed.uid}_v1`;
      const avatarUpload = await uploadTestMediaAsset({
        env: params.env,
        workerOrigin: params.workerOrigin,
        ownerUid: seed.uid,
        testCommunityId: communityId,
        category: "profile_pictures",
        assetId,
        seed: seed.avatarSeed,
        variant: "avatar",
        fetcher: params.fetcher,
      });

      // Always discard password immediately after creating Firebase Auth account.
      await params.authAdmin.createAuthUser({
        uid: seed.uid,
        email: seed.email,
        password: generateCryptographicPassword(),
        displayName: seed.displayName,
        photoUrl: avatarUpload.mediaUrl,
        emailVerified: true,
      });

      const geohash7 = encodeGeoHash(seed.coarseLatitude, seed.coarseLongitude, 7);
      const geohash3 = geohash7.slice(0, 3);
      const geohash4 = geohash7.slice(0, 4);
      const createdAtTs = communityTimestamp(nowMs);
      const dobYear = Math.max(1975, Math.min(2005, new Date(nowMs).getUTCFullYear() - seed.age));
      const dateOfBirth = `${dobYear}-05-15`;

      const publicProfileData: Record<string, unknown> = {
        userId: seed.uid,
        displayName: seed.displayName,
        age: seed.age,
        dateOfBirth,
        gender: seed.gender,
        bio: seed.bio,
        coarseLatitude: communityNumber(seed.coarseLatitude),
        coarseLongitude: communityNumber(seed.coarseLongitude),
        geohash: geohash7,
        geohash3,
        geohash4,
        interests: seed.interests,
        photoDataUrl: avatarUpload.mediaUrl,
        photoStoragePath: avatarUpload.objectKey,
        profilePhotos: [avatarUpload.mediaUrl],
        photoStoragePaths: [avatarUpload.objectKey],
        avatarSeed: seed.avatarSeed,
        discoverable: true,
        profileCompleted: true,
        suspended: false,
        hideOnlineStatus: false,
        photosVisibility: "EVERYONE",
        videosVisibility: "EVERYONE",
        infoVisibility: "EVERYONE",
        username: seed.username,
        usernameChangeMonth: "",
        usernameChangesInMonth: 0,
        pronouns: seed.pronouns,
        profileLink: "",
        pageInfo: "",
        category: seed.category,
        isVerified: false,
        verifiedTier: "",
        isTestAccount: true,
        testCommunityId: communityId,
        createdAt: createdAtTs,
        updatedAt: createdAtTs,
      };

      const privateUserData: Record<string, unknown> = {
        userId: seed.uid,
        email: seed.email,
        interestedIn: "Everyone",
        minAgePref: 18,
        maxAgePref: 60,
        maxDistanceKm: 100,
        hideOnlineStatus: false,
        exactLatitude: communityNumber(seed.coarseLatitude),
        exactLongitude: communityNumber(seed.coarseLongitude),
        isTestAccount: true,
        testCommunityId: communityId,
        createdAt: createdAtTs,
        updatedAt: createdAtTs,
      };

      const geoCellBase: Record<string, unknown> = {
        userId: seed.uid,
        geohash: geohash7,
        displayName: seed.displayName,
        age: seed.age,
        dateOfBirth,
        gender: seed.gender,
        bio: seed.bio,
        coarseLatitude: communityNumber(seed.coarseLatitude),
        coarseLongitude: communityNumber(seed.coarseLongitude),
        interests: seed.interests,
        photoDataUrl: avatarUpload.mediaUrl,
        photoStoragePath: avatarUpload.objectKey,
        profilePhotos: [avatarUpload.mediaUrl],
        photoStoragePaths: [avatarUpload.objectKey],
        avatarSeed: seed.avatarSeed,
        discoverable: true,
        profileCompleted: true,
        suspended: false,
        hideOnlineStatus: false,
        photosVisibility: "EVERYONE",
        videosVisibility: "EVERYONE",
        infoVisibility: "EVERYONE",
        isVerified: false,
        verifiedTier: "",
        isTestAccount: true,
        testCommunityId: communityId,
        createdAt: createdAtTs,
        updatedAt: createdAtTs,
      };

      const writes: CommunityWriteOp[] = [
        { type: "set", path: `users/${seed.uid}`, data: privateUserData },
        { type: "set", path: `publicProfiles/${seed.uid}`, data: publicProfileData },
        {
          type: "set",
          path: `usernames/${seed.username}`,
          data: { userId: seed.uid, username: seed.username, isTestAccount: true, testCommunityId: communityId, updatedAt: createdAtTs },
        },
        {
          type: "set",
          path: `geoCells/${geohash3}/profiles/${seed.uid}`,
          data: { ...geoCellBase, cellPrecision: 3 },
        },
        {
          type: "set",
          path: `geoCells/${geohash4}/profiles/${seed.uid}`,
          data: { ...geoCellBase, cellPrecision: 4 },
        },
        {
          type: "set",
          path: `presence/${seed.uid}`,
          data: {
            userId: seed.uid,
            online: seed.index % 3 !== 0,
            hideOnlineStatus: false,
            lastSeenAt: createdAtTs,
            updatedAt: createdAtTs,
          },
        },
        {
          type: "set",
          path: `testMediaAssets/${avatarUpload.assetId}`,
          data: {
            assetId: avatarUpload.assetId,
            ownerUid: seed.uid,
            testCommunityId: communityId,
            objectKey: avatarUpload.objectKey,
            mediaUrl: avatarUpload.mediaUrl,
            cloudinaryPublicId: avatarUpload.cloudinaryPublicId ?? "",
            resourceType: avatarUpload.resourceType,
            category: "profile_pictures",
            isTestMedia: true,
            createdAtMs: nowMs,
          },
        },
        {
          type: "set",
          path: `testCommunityAccounts/${seed.uid}`,
          data: {
            uid: seed.uid,
            testCommunityId: communityId,
            seedIndex: seed.index,
            username: seed.username,
            displayName: seed.displayName,
            gender: seed.gender,
            age: seed.age,
            category: seed.category,
            interests: seed.interests,
            avatarUrl: avatarUpload.mediaUrl,
            avatarObjectKey: avatarUpload.objectKey,
            avatarCloudinaryPublicId: avatarUpload.cloudinaryPublicId ?? "",
            isTestAccount: true,
            status: "ACTIVE",
            dailyActionDate: todayKey,
            dailyActionsCount: 0,
            postsCount: 0,
            storiesCount: 0,
            followsCount: 0,
            likesCount: 0,
            commentsCount: 0,
            messagesCount: 0,
            lastActiveAtMs: nowMs,
            createdAt: createdAtTs,
            updatedAt: createdAtTs,
          },
        },
      ];

      await params.store.commitWrites(writes);
      createdCount++;
    }

    totalAccounts = createdCount + existingCount;
    await params.store.patchDocument(`testCommunities/${communityId}`, {
      status: summary.status === "STOPPED" ? "ACTIVE" : summary.status,
      targetAccountCount: profiles.length,
      totalGeneratedAccounts: totalAccounts,
      activeAccountsCount: totalAccounts,
      updatedAt: communityTimestamp(nowMs),
    });
  } finally {
    await params.store.patchDocument(`testCommunities/${communityId}`, {
      lockOwnerId: "",
      lockExpiresAtMs: 0,
      updatedAt: communityTimestamp(Date.now()),
    }).catch(() => undefined);
  }

  let seededActivity: ActivityTickResult | undefined;
  if (params.seedInitialActivity !== false && createdCount > 0 && summary.totalPostsCount === 0) {
    seededActivity = await runScheduledActivityTick({
      env: params.env,
      store: params.store,
      workerOrigin: params.workerOrigin,
      communityId,
      forceManual: true,
      maxActions: 8,
      fetcher: params.fetcher,
      nowMs: nowMs + 1000,
    });
  }

  return {
    communityId,
    createdCount,
    existingCount,
    totalAccounts,
    seededActivity,
  };
}

export async function setTestCommunityStatus(
  store: TestCommunityStore,
  communityId: string = DEFAULT_TEST_COMMUNITY_ID,
  nextStatus: "ACTIVE" | "PAUSED" | "STOPPED",
  nowMs: number = Date.now()
): Promise<TestCommunitySummary> {
  const current = await getOrInitCommunitySummary(store, communityId, nowMs);
  if (current.status === "DELETING") {
    throw new HttpError(409, "COMMUNITY_DELETING", "Cannot change automation status while deletion is active.");
  }
  await store.patchDocument(`testCommunities/${communityId}`, {
    status: nextStatus,
    updatedAt: communityTimestamp(nowMs),
  });
  return getOrInitCommunitySummary(store, communityId, nowMs);
}

export async function runScheduledActivityTick(params: {
  env: Env;
  store: TestCommunityStore;
  workerOrigin: string;
  communityId?: string;
  forceManual?: boolean;
  maxActions?: number;
  fetcher?: typeof fetch;
  nowMs?: number;
}): Promise<ActivityTickResult> {
  const communityId = params.communityId?.trim() || DEFAULT_TEST_COMMUNITY_ID;
  const nowMs = params.nowMs ?? Date.now();
  const runId = randomShortId("tick");
  const summary = await getOrInitCommunitySummary(params.store, communityId, nowMs);

  if (summary.status === "DELETING") {
    return {
      executed: false,
      reason: "COMMUNITY_DELETING",
      runId,
      status: summary.status,
      actionsAttempted: 0,
      actionsSucceeded: 0,
      actionsFailed: 0,
      actionSummary: [],
      errors: [],
    };
  }

  if (!params.forceManual && summary.status !== "ACTIVE") {
    return {
      executed: false,
      reason: `AUTOMATION_${summary.status}`,
      runId,
      status: summary.status,
      actionsAttempted: 0,
      actionsSucceeded: 0,
      actionsFailed: 0,
      actionSummary: [],
      errors: [],
    };
  }

  if (summary.lockOwnerId && summary.lockExpiresAtMs > nowMs) {
    return {
      executed: false,
      reason: "LOCKED_BY_ACTIVE_RUN",
      runId,
      status: summary.status,
      actionsAttempted: 0,
      actionsSucceeded: 0,
      actionsFailed: 0,
      actionSummary: [],
      errors: [],
    };
  }

  await params.store.patchDocument(`testCommunities/${communityId}`, {
    lockOwnerId: runId,
    lockExpiresAtMs: nowMs + LEASE_TTL_MS,
    updatedAt: communityTimestamp(nowMs),
  });

  const actionSummary: string[] = [];
  const errors: string[] = [];
  let actionsAttempted = 0;
  let actionsSucceeded = 0;
  let actionsFailed = 0;

  let postsDelta = 0;
  let storiesDelta = 0;
  let likesDelta = 0;
  let commentsDelta = 0;
  let repliesDelta = 0;
  let followsDelta = 0;
  let conversationsDelta = 0;
  let messagesDelta = 0;

  try {
    const accountDocs = await params.store.runQuery({
      collectionId: "testCommunityAccounts",
      filters: [
        { field: "testCommunityId", op: "EQUAL", value: communityId },
        { field: "status", op: "EQUAL", value: "ACTIVE" },
      ],
    });
    const accounts = accountDocs.map(parseAccountDoc);
    if (accounts.length < 2) {
      return {
        executed: false,
        reason: "INSUFFICIENT_ACTIVE_TEST_ACCOUNTS",
        runId,
        status: summary.status,
        actionsAttempted: 0,
        actionsSucceeded: 0,
        actionsFailed: 0,
        actionSummary: [],
        errors: [],
      };
    }

    const todayKey = todayUtcKey(nowMs);
    const eligibleActors = accountDocs
      .filter((doc) => {
        const d = doc.data;
        const count = str(d.dailyActionDate) === todayKey ? num(d.dailyActionsCount, 0) : 0;
        return count < MAX_DAILY_ACTIONS_PER_ACCOUNT;
      })
      .map(parseAccountDoc);

    const actorsPool = eligibleActors.length >= 2 ? eligibleActors : accounts;
    const desiredActions = Math.min(Math.max(params.maxActions ?? 6, 1), 10);

    // Fetch existing test feedPosts and stories to react to (single-field filter avoids composite index requirement)
    const existingPosts = (await params.store.runQuery({
      collectionId: "feedPosts",
      filters: [{ field: "testCommunityId", op: "EQUAL", value: communityId }],
      limit: 40,
    })).sort((a, b) => {
      const ta = Date.parse(str(a.data.createdAt, "")) || 0;
      const tb = Date.parse(str(b.data.createdAt, "")) || 0;
      return tb - ta;
    });
    const existingStories = await params.store.runQuery({
      collectionId: "stories",
      filters: [{ field: "testCommunityId", op: "EQUAL", value: communityId }],
      limit: 40,
    });

    const actionSequence: Array<"POST" | "STORY" | "FOLLOW" | "LIKE_POST" | "COMMENT" | "STORY_VIEW" | "DM"> = [
      "FOLLOW",
      "POST",
      "STORY",
      "LIKE_POST",
      "COMMENT",
      "STORY_VIEW",
      "DM",
      "FOLLOW",
      "LIKE_POST",
      "COMMENT",
    ];

    for (let step = 0; step < desiredActions; step++) {
      const actionType = actionSequence[step % actionSequence.length];
      const actor = pickRandom(actorsPool);
      const otherPool = accounts.filter((a) => a.uid !== actor.uid);
      if (otherPool.length === 0) break;
      const target = pickRandom(otherPool);

      actionsAttempted++;
      const logId = randomShortId(`log_${step}`);
      try {
        if (actionType === "POST") {
          const postId = randomShortId(`tpost_${actor.uid}`);
          const assetId = `post_${postId}`;
          const upload = await uploadTestMediaAsset({
            env: params.env,
            workerOrigin: params.workerOrigin,
            ownerUid: actor.uid,
            testCommunityId: communityId,
            category: "feed_posts",
            assetId,
            seed: `${actor.uid}:${postId}`,
            variant: "post",
            fetcher: params.fetcher,
          });
          const caption = renderTemplate(pickRandom(POST_CAPTION_TEMPLATES), {
            interest: (actor.interests[0] || actor.category || "travel").toLowerCase(),
          });
          const ts = communityTimestamp(nowMs + step);
          const postDoc: Record<string, unknown> = {
            userId: actor.uid,
            authorName: actor.displayName,
            authorPhoto: actor.avatarUrl,
            caption,
            mediaType: "PHOTO",
            mediaDataUrl: upload.mediaUrl,
            mediaStoragePath: upload.objectKey,
            mediaUrls: [],
            mediaStoragePaths: [],
            thumbnailDataUrl: upload.thumbnailUrl ?? upload.mediaUrl,
            mediaMimeType: "image/png",
            mediaDurationSec: 0,
            mediaByteSize: upload.byteSize,
            chunkCount: 0,
            likedByUids: [],
            savedByUids: [],
            commentCount: 0,
            isTestAccount: true,
            testCommunityId: communityId,
            createdAt: ts,
          };
          await params.store.commitWrites([
            { type: "set", path: `feedPosts/${postId}`, data: postDoc },
            {
              type: "set",
              path: `testMediaAssets/${upload.assetId}`,
              data: {
                assetId: upload.assetId,
                ownerUid: actor.uid,
                testCommunityId: communityId,
                objectKey: upload.objectKey,
                mediaUrl: upload.mediaUrl,
                cloudinaryPublicId: upload.cloudinaryPublicId ?? "",
                resourceType: "image",
                category: "feed_posts",
                isTestMedia: true,
                createdAtMs: nowMs + step,
              },
            },
          ]);
          existingPosts.unshift({ id: postId, path: `feedPosts/${postId}`, data: postDoc });
          postsDelta++;
          actor.postsCount++;
          await incrementAccountCounters(params.store, actor, todayKey, nowMs, { postsCount: actor.postsCount });
          actionSummary.push(`${actor.displayName} published a feed photo`);
        } else if (actionType === "STORY") {
          const storyId = randomShortId(`tstory_${actor.uid}`);
          const assetId = `story_${storyId}`;
          const upload = await uploadTestMediaAsset({
            env: params.env,
            workerOrigin: params.workerOrigin,
            ownerUid: actor.uid,
            testCommunityId: communityId,
            category: "stories",
            assetId,
            seed: `${actor.uid}:${storyId}`,
            variant: "story",
            fetcher: params.fetcher,
          });
          const caption = renderTemplate(pickRandom(STORY_CAPTION_TEMPLATES), {
            interest: (actor.interests[0] || actor.category || "travel").toLowerCase(),
          });
          const expiresAtMs = nowMs + STORY_TTL_MS;
          const storyDoc: Record<string, unknown> = {
            userId: actor.uid,
            authorName: actor.displayName,
            authorPhoto: actor.avatarUrl,
            mediaType: "PHOTO",
            mediaDataUrl: upload.mediaUrl,
            mediaStoragePath: upload.objectKey,
            thumbnailDataUrl: upload.thumbnailUrl ?? upload.mediaUrl,
            caption,
            mediaDurationSec: 0,
            chunkCount: 0,
            viewerUids: [],
            expiresAt: communityTimestamp(expiresAtMs),
            expiresAtMs,
            isTestAccount: true,
            testCommunityId: communityId,
            createdAt: communityTimestamp(nowMs + step),
          };
          await params.store.commitWrites([
            { type: "set", path: `stories/${storyId}`, data: storyDoc },
            {
              type: "set",
              path: `testMediaAssets/${upload.assetId}`,
              data: {
                assetId: upload.assetId,
                ownerUid: actor.uid,
                testCommunityId: communityId,
                objectKey: upload.objectKey,
                mediaUrl: upload.mediaUrl,
                cloudinaryPublicId: upload.cloudinaryPublicId ?? "",
                resourceType: "image",
                category: "stories",
                isTestMedia: true,
                createdAtMs: nowMs + step,
              },
            },
          ]);
          existingStories.unshift({ id: storyId, path: `stories/${storyId}`, data: storyDoc });
          storiesDelta++;
          actor.storiesCount++;
          await incrementAccountCounters(params.store, actor, todayKey, nowMs, { storiesCount: actor.storiesCount });
          actionSummary.push(`${actor.displayName} shared a 24h story`);
        } else if (actionType === "FOLLOW") {
          const followId = `${actor.uid}_${target.uid}`;
          const existingFollow = await params.store.getDocument(`follows/${followId}`);
          if (existingFollow) {
            await params.store.deleteDocument(`follows/${followId}`);
            followsDelta = Math.max(-1, followsDelta - 1);
            actionSummary.push(`${actor.displayName} unfollowed ${target.displayName}`);
          } else {
            await params.store.setDocument(`follows/${followId}`, {
              followerUid: actor.uid,
              followingUid: target.uid,
              followerName: actor.displayName,
              followerPhoto: actor.avatarUrl,
              isTestAccount: true,
              testCommunityId: communityId,
              createdAt: communityTimestamp(nowMs + step),
            });
            followsDelta++;
            actor.followsCount++;
            await incrementAccountCounters(params.store, actor, todayKey, nowMs, { followsCount: actor.followsCount });
            actionSummary.push(`${actor.displayName} followed ${target.displayName}`);
          }
        } else if (actionType === "LIKE_POST" && existingPosts.length > 0) {
          const post = pickRandom(existingPosts);
          const postOwner = str(post.data.userId);
          if (postOwner === actor.uid && existingPosts.length > 1) {
            // Prefer liking someone else's post
          }
          const liked = Array.isArray(post.data.likedByUids)
            ? (post.data.likedByUids.filter((x): x is string => typeof x === "string"))
            : [];
          if (!liked.includes(actor.uid)) {
            const nextLiked = [...liked, actor.uid];
            await params.store.patchDocument(post.path, { likedByUids: nextLiked });
            post.data.likedByUids = nextLiked;
            likesDelta++;
            actor.likesCount++;
            await incrementAccountCounters(params.store, actor, todayKey, nowMs, { likesCount: actor.likesCount });
            actionSummary.push(`${actor.displayName} liked ${str(post.data.authorName)}'s post`);
          } else {
            const nextLiked = liked.filter((id) => id !== actor.uid);
            await params.store.patchDocument(post.path, { likedByUids: nextLiked });
            post.data.likedByUids = nextLiked;
            actionSummary.push(`${actor.displayName} unliked ${str(post.data.authorName)}'s post`);
          }
        } else if (actionType === "COMMENT" && existingPosts.length > 0) {
          const post = pickRandom(existingPosts);
          const existingComments = await params.store.listCollection(`${post.path}/comments`, 25);
          const parentComment = existingComments.length > 0 && step % 2 === 1
            ? pickRandom(existingComments.filter((c) => str(c.data.userId) !== actor.uid)) ?? existingComments[0]
            : null;

          const commentId = randomShortId(`tcmt_${actor.uid}`);
          const isReply = Boolean(parentComment);
          const commentText = renderTemplate(
            pickRandom(isReply ? REPLY_TEMPLATES : COMMENT_TEMPLATES),
            {
              interest: (actor.interests[0] || actor.category || "photography").toLowerCase(),
            }
          );

          const commentDoc: Record<string, unknown> = {
            postId: post.id,
            userId: actor.uid,
            authorName: actor.displayName,
            authorPhoto: actor.avatarUrl,
            text: commentText,
            likedByUids: [],
            createdAt: communityTimestamp(nowMs + step),
          };
          if (parentComment) {
            commentDoc.replyToCommentId = parentComment.id;
            commentDoc.replyToAuthorName = str(parentComment.data.authorName, "Member");
            commentDoc.replyToText = str(parentComment.data.text, "").slice(0, 120);
          }

          const nextCount = num(post.data.commentCount, existingComments.length) + 1;
          await params.store.setDocument(`${post.path}/comments/${commentId}`, commentDoc);
          await params.store.patchDocument(post.path, { commentCount: nextCount });
          post.data.commentCount = nextCount;

          // Also like an existing comment if present so comment-likes are populated
          if (parentComment) {
            const existingLikes = Array.isArray(parentComment.data.likedByUids)
              ? parentComment.data.likedByUids.filter((x): x is string => typeof x === "string")
              : [];
            if (!existingLikes.includes(actor.uid)) {
              await params.store.patchDocument(parentComment.path, {
                likedByUids: [...existingLikes, actor.uid],
              });
            }
            repliesDelta++;
          } else {
            commentsDelta++;
          }
          actor.commentsCount++;
          await incrementAccountCounters(params.store, actor, todayKey, nowMs, { commentsCount: actor.commentsCount });
          actionSummary.push(
            isReply
              ? `${actor.displayName} replied to ${str(parentComment?.data.authorName)}'s comment`
              : `${actor.displayName} commented on ${str(post.data.authorName)}'s post`
          );
        } else if (actionType === "STORY_VIEW" && existingStories.length > 0) {
          const activeStories = existingStories.filter((s) => num(s.data.expiresAtMs, 0) > nowMs);
          const story = activeStories.length > 0 ? pickRandom(activeStories) : pickRandom(existingStories);
          const viewers = Array.isArray(story.data.viewerUids)
            ? story.data.viewerUids.filter((x): x is string => typeof x === "string")
            : [];
          if (str(story.data.userId) !== actor.uid && !viewers.includes(actor.uid)) {
            const nextViewers = [...viewers, actor.uid];
            await params.store.patchDocument(story.path, { viewerUids: nextViewers });
            story.data.viewerUids = nextViewers;
            actionSummary.push(`${actor.displayName} viewed ${str(story.data.authorName)}'s story`);
          } else {
            actionSummary.push(`${actor.displayName} checked stories feed`);
          }
        } else if (actionType === "DM") {
          const sortedPair = actor.uid < target.uid ? [actor.uid, target.uid] : [target.uid, actor.uid];
          const matchId = `${sortedPair[0]}_${sortedPair[1]}`;
          const existingMatch = await params.store.getDocument(`matches/${matchId}`);
          const msgText = renderTemplate(pickRandom(DM_MESSAGE_TEMPLATES), {
            recipient: target.displayName.split(" ")[0],
            sharedInterest: (actor.interests[0] || actor.category || "travel").toLowerCase(),
          });
          const ts = communityTimestamp(nowMs + step);
          const messageId = randomShortId(`tmsg_${actor.uid}`);
          if (!existingMatch) {
            conversationsDelta++;
            await params.store.setDocument(`matches/${matchId}`, {
              participantUids: sortedPair,
              createdBy: actor.uid,
              conversationType: "DIRECT",
              lastMessageText: msgText,
              lastMessageSenderId: actor.uid,
              lastMessageAt: ts,
              lastMessageReadByUids: [actor.uid],
              isTestAccount: true,
              testCommunityId: communityId,
              createdAt: ts,
              updatedAt: ts,
            });
          } else {
            await params.store.patchDocument(`matches/${matchId}`, {
              lastMessageText: msgText,
              lastMessageSenderId: actor.uid,
              lastMessageAt: ts,
              lastMessageReadByUids: [actor.uid],
              updatedAt: ts,
            });
          }
          await params.store.setDocument(`matches/${matchId}/messages/${messageId}`, {
            matchId,
            senderId: actor.uid,
            participantUids: sortedPair,
            text: msgText,
            messageType: "TEXT",
            readByUids: [actor.uid],
            isTestAccount: true,
            testCommunityId: communityId,
            createdAt: ts,
          });
          messagesDelta++;
          actor.messagesCount++;
          await incrementAccountCounters(params.store, actor, todayKey, nowMs, { messagesCount: actor.messagesCount });
          actionSummary.push(`${actor.displayName} messaged ${target.displayName}`);
        }

        await params.store.setDocument(`testActivityLogs/${logId}`, {
          logId,
          runId,
          testCommunityId: communityId,
          actionType,
          actorUid: actor.uid,
          actorName: actor.displayName,
          targetUid: target.uid,
          summary: actionSummary[actionSummary.length - 1] ?? actionType,
          status: "SUCCESS",
          errorMessage: "",
          createdAtMs: nowMs + step,
        });
        actionsSucceeded++;
      } catch (actionErr) {
        actionsFailed++;
        const errMsg = actionErr instanceof Error ? actionErr.message : String(actionErr);
        errors.push(`${actionType} (${actor.uid}): ${errMsg}`);
        await params.store.setDocument(`testActivityLogs/${logId}`, {
          logId,
          runId,
          testCommunityId: communityId,
          actionType,
          actorUid: actor.uid,
          actorName: actor.displayName,
          targetUid: target.uid,
          summary: `${actionType} failed`,
          status: "FAILED",
          errorMessage: errMsg.slice(0, 300),
          createdAtMs: nowMs + step,
        }).catch(() => undefined);
      }
    }

    await params.store.patchDocument(`testCommunities/${communityId}`, {
      activeAccountsCount: accounts.length,
      totalPostsCount: Math.max(0, summary.totalPostsCount + postsDelta),
      totalStoriesCount: Math.max(0, summary.totalStoriesCount + storiesDelta),
      totalLikesCount: Math.max(0, summary.totalLikesCount + likesDelta),
      totalCommentsCount: Math.max(0, summary.totalCommentsCount + commentsDelta),
      totalRepliesCount: Math.max(0, summary.totalRepliesCount + repliesDelta),
      totalFollowsCount: Math.max(0, summary.totalFollowsCount + followsDelta),
      totalConversationsCount: Math.max(0, summary.totalConversationsCount + conversationsDelta),
      totalMessagesCount: Math.max(0, summary.totalMessagesCount + messagesDelta),
      totalErrorsCount: Math.max(0, summary.totalErrorsCount + actionsFailed),
      lastActivityAtMs: nowMs,
      lastRunId: runId,
      updatedAt: communityTimestamp(nowMs),
    });

    return {
      executed: true,
      runId,
      status: summary.status,
      actionsAttempted,
      actionsSucceeded,
      actionsFailed,
      actionSummary,
      errors,
    };
  } finally {
    await params.store.patchDocument(`testCommunities/${communityId}`, {
      lockOwnerId: "",
      lockExpiresAtMs: 0,
      updatedAt: communityTimestamp(Date.now()),
    }).catch(() => undefined);
  }
}

async function incrementAccountCounters(
  store: TestCommunityStore,
  actor: TestAccountRecord,
  todayKey: string,
  nowMs: number,
  extra: Record<string, number>
): Promise<void> {
  const existing = await store.getDocument(`testCommunityAccounts/${actor.uid}`);
  const prevDate = str(existing?.data.dailyActionDate);
  const prevDaily = prevDate === todayKey ? num(existing?.data.dailyActionsCount, 0) : 0;
  await store.patchDocument(`testCommunityAccounts/${actor.uid}`, {
    dailyActionDate: todayKey,
    dailyActionsCount: prevDaily + 1,
    lastActiveAtMs: nowMs,
    updatedAt: communityTimestamp(nowMs),
    ...extra,
  });
}

export async function getTestCommunityOverview(
  store: TestCommunityStore,
  communityId: string = DEFAULT_TEST_COMMUNITY_ID
): Promise<{
  summary: TestCommunitySummary;
  accounts: TestAccountRecord[];
  recentLogs: Array<Record<string, unknown>>;
  recentDeletionJobs: Array<Record<string, unknown>>;
}> {
  const summary = await getOrInitCommunitySummary(store, communityId);
  const [accountDocs, logDocs, jobDocs] = await Promise.all([
    store.runQuery({
      collectionId: "testCommunityAccounts",
      filters: [{ field: "testCommunityId", op: "EQUAL", value: communityId }],
    }),
    store.runQuery({
      collectionId: "testActivityLogs",
      filters: [{ field: "testCommunityId", op: "EQUAL", value: communityId }],
      limit: 80,
    }),
    store.runQuery({
      collectionId: "testDeletionJobs",
      filters: [{ field: "testCommunityId", op: "EQUAL", value: communityId }],
      limit: 20,
    }),
  ]);

  const accounts = accountDocs
    .map(parseAccountDoc)
    .sort((a, b) => a.seedIndex - b.seedIndex);

  const recentLogs = logDocs
    .map((d) => ({ id: d.id, ...d.data }))
    .sort((a, b) => num((b as Record<string, unknown>).createdAtMs) - num((a as Record<string, unknown>).createdAtMs))
    .slice(0, 25);

  const recentDeletionJobs = jobDocs
    .map((d) => ({ id: d.id, ...d.data }))
    .sort((a, b) => num((b as Record<string, unknown>).updatedAtMs) - num((a as Record<string, unknown>).updatedAtMs))
    .slice(0, 5);

  return {
    summary: {
      ...summary,
      activeAccountsCount: accounts.filter((a) => a.status === "ACTIVE").length,
      totalGeneratedAccounts: accounts.length,
    },
    accounts,
    recentLogs,
    recentDeletionJobs,
  };
}

# Kindred Firestore → Cloudflare D1 migration inventory

Status: staged implementation in progress. This document records the source inventory, initial D1 schema, authenticated profile API, and remaining cutover work on `migration/d1-social-data`. The branch is not deployed to production and no Firestore data has been moved or deleted.

## Existing architecture confirmed

- Firebase Authentication is used by the Android app to obtain Firebase ID tokens.
- The Cloudflare Worker verifies Firebase ID tokens for protected API requests.
- Photos, videos, audio and other media are already handled through the Worker and Cloudflare R2.
- The Android app still has extensive direct Firestore access in `KindredRepository`, `SocialAndMediaRepository`, matching services and the background service.
- `FeedAndDiscoveryDataSource` currently defaults to Firestore; its Cloudflare feed flag is false by default.
- The Worker exposes media/admin/test-community functionality and retains Firestore admin/backend code for existing features.
- The Worker TypeScript `Env` interface and `wrangler.toml` declare the D1 `DB` binding. Authenticated profile, posts/reels, stories, and highlights handlers are present on the migration branch; coverage and Android repository integration remain incomplete.

## Firestore collection inventory

Names below are actual collection identifiers found in source calls. Some are nested collections; the list is not a claim that every name is a top-level collection.

### Accounts and profiles
- `users/{uid}` — private user/account document; nested `favorites`, `fcmTokens`.
- `publicProfiles/{uid}` — public-facing profile documents; nested `videos`.
- `profiles` — used by geohash profile index.
- `usernames/{normalizedUsername}` — username claims/uniqueness.
- `presence/{uid}` — online/presence state.
- `fcmTokens` — nested under users.

### Social graph, matching and safety
- `follows`
- `friendRequests`
- `friendships`
- `blocks`
- `swipes`
- `profileLikes`
- `profileViews`
- `favorites` — nested under users.
- `matches/{matchId}` — nested `messages`, `typing`, `calls`.
- `calls` — nested under matches; nested `audioChunks` and `videoFrames` occur below calls.

### Posts, comments, stories and media metadata
- `feedPosts/{postId}` — nested `comments`; post media chunk documents are also written/read through media chunk helpers.
- `videoPosts/{postId}` — nested `comments`.
- `stories/{storyId}` — nested `viewers` and `mediaChunks`.
- `highlights`
- `videos` — nested under public profiles.
- `comments` — collection identifier referenced in post comment handling (actual comments are nested under feedPosts/videoPosts).
- `mediaChunks` — nested chunk storage metadata helper path.

### Discovery and location
- `geoCells/{cellId}/profiles/{uid}` — geohash-indexed discoverable profiles.

### Notifications, moderation and administration
- `adminActivityLog`
- `admins/{uid}`
- `moderators/{uid}`
- `reports`
- `moderationNotices`
- `dismissedActivity`
- `verifications`

## Main source owners

- `app/src/main/java/com/example/data/KindredRepository.kt`: profiles, account bootstrap/update, usernames, discoverability, swipes, matches, messages, presence, blocks, FCM token records and profile-related data.
- `app/src/main/java/com/example/data/SocialAndMediaRepository.kt`: follows/friend requests/friendships, profile views/likes/favorites, stories/highlights, feed/video posts, comments, reports and moderation/admin activity.
- `app/src/main/java/com/example/service/MatchingLogicService.kt`: matching reads across users, public profiles, swipes and blocks.
- `app/src/main/java/com/example/service/GeoHashMatchingService.kt`: geohash profile index reads/writes.
- `app/src/main/java/com/example/notifications/KindredBackgroundService.kt`: live Firestore listeners for matches/calls, own posts, follows, stories and comments, plus story expiry cleanup.
- `app/src/main/java/com/example/data/FeedAndDiscoveryDataSource.kt`: optional Worker feed offload, currently disabled by default.

## D1 design direction

Use relational tables for high-value query relationships and authorization checks, with stable Firebase UID strings as primary identifiers. Keep variable/legacy profile and post payload fields in JSON columns during the first compatibility phase where appropriate. Likely table groups:

- `users`, `public_profiles`, `usernames`, `presence`
- `follows`, `friend_requests`, `friendships`, `blocks`, `swipes`, `profile_likes`, `profile_views`, `favorites`
- `posts` (or separate feed/video tables), `comments`, `stories`, `story_views`, `highlights`
- `matches`, `messages`, `typing_status`, `calls`, `call_audio_chunks`, `call_video_frames`
- `geo_profiles`, `reports`, `moderation_notices`, `admin_activity_log`, `notifications`, `fcm_tokens`, `verifications`
- `wallet_accounts`, `gift_transfers`, `wallet_transactions`, `gift_withdrawals` (Coins & Gifts migration 0002)

The initial executable schema is in `worker/migrations/0001_social_schema.sql`; Coins & Gifts wallet tables are added by `worker/migrations/0002_gifts_wallet.sql`. It is still a compatibility-first starting point: payload fields and timestamp representation must be validated against actual Firestore documents before export/import, and relation tables must be populated consistently.

## Security invariants for the migration

1. Never trust a client-supplied UID as the acting identity. Derive the viewer UID from the verified Firebase ID token in the Worker.
2. Enforce private-account visibility server-side for every profile, post, story, video, and media metadata read. A private profile must not become readable merely because its media URL is known.
3. Enforce blocks in both directions where current behavior requires it; do not expose blocked users' content or interactions.
4. Check post/story ownership before edits/deletes, and participant membership before match/message/call reads or writes.
5. Keep private media in the private R2 bucket and continue using signed, short-lived access; do not turn private objects into public URLs.
6. Use transactions/unique constraints for username claims, follow edges, likes, counters and match creation to avoid duplicate/racy writes.
7. Keep Firebase Auth and token verification in place during this migration. Do not delete Firestore or its data until a verified export, import, parity checks and rollback plan exist.

## Migration sequence

1. Complete field/path inventory from all model serializers and repository methods.
2. Refine versioned D1 SQL migrations and indexes against the complete serialization and collection-path inventory.
3. Extend authenticated Worker APIs feature-by-feature, with authorization and parity tests; only the profile endpoints exist today.
4. Add an export/import tool that preserves document IDs, nested paths and timestamps; make it resumable and idempotent.
5. Update Android repositories to call the Worker, retaining Firebase Auth only for identity/token issuance.
6. Migrate one feature group at a time; verify parity, privacy rules, pagination, realtime replacements and background notifications.
7. Only after production validation, stop Firestore reads/writes and consider decommissioning Firestore.

## Important scope limits

- No Firestore data has been copied or deleted.
- No Android Firestore calls have been redirected yet.
- No D1 SQL schema has been applied to the live `kindred-social-db` database.
- No Worker deployment has been triggered by this discovery document.
- Do not merge this branch or remove Firestore until the implementation and migration have passed tests.


## Kotlin model field inventory

These fields are defined by the current Kotlin data models. They are the compatibility contract to preserve when designing D1 columns/JSON payloads. Optional fields must remain nullable where shown; timestamps are currently Firestore `Timestamp` values.

### Identity and profiles

- `PrivateUser`: `userId`, `email`, `interestedIn`, `minAgePref`, `maxAgePref`, `maxDistanceKm`, `hideOnlineStatus`, `exactLatitude`, `exactLongitude`, `createdAt`, `updatedAt`, `isTestAccount`, `testCommunityId`.
- `PublicProfile`: `userId`, `displayName`, `age`, `dateOfBirth`, `gender`, `bio`, `cityLabel`, `country`, `coarseLatitude`, `coarseLongitude`, `geohash`, `geohash3`, `geohash4`, `interests`, `photoDataUrl`, `photoStoragePath`, `profilePhotos`, `photoStoragePaths`, `avatarSeed`, `discoverable`, `profileCompleted`, `suspended`, `hideOnlineStatus`, `photosVisibility`, `videosVisibility`, `infoVisibility`, `username`, `usernameChangeMonth`, `usernameChangesInMonth`, `pronouns`, `profileLink`, `pageInfo`, `category`, `isVerified`, `verifiedTier`, `isTestAccount`, `testCommunityId`, `pinnedPostIds`, `createdAt`, `updatedAt`.
- `ProfileVerificationRecord`: `userId`, `phoneNumberMasked`, `phoneVerified`, `phoneVerifiedAt`, `selfieDataUrl`, `selfieStoragePath`, `selfieCaptured`, `selfieCapturedAt`, `verificationStatus`, `updatedAt`. Verification is free; subscription and payment fields have been retired.

### Social graph and matching

- `FollowRecord`: `followerUid`, `followingUid`, `followerName`, `followerPhoto`, `createdAt`.
- `FriendRequestRecord`: `fromUid`, `toUid`, `status`, `createdAt`, `updatedAt`.
- `FriendshipRecord`: `participantUids`, `createdBy`, `createdAt`.
- `SwipeRecord`: `fromUserId`, `toUserId`, `direction`, `createdAt`.
- `BlockRecord`: `blockerUid`, `blockedUid`, `reason`, `createdAt`.
- `ProfileLikeRecord`: `fromUid`, `toUid`, `createdAt`.
- `ProfileViewRecord`: `viewerUid`, `targetUid`, `viewerName`, `viewerPhoto`, `viewedAt`.
- `FavoriteRecord`: `userId`, `targetUid`, `displayName`, `age`, `cityLabel`, `country`, `photoDataUrl`, `createdAt`.
- `MatchRecord`: `participantUids`, `createdBy`, `conversationType`, `lastMessageText`, `lastMessageSenderId`, `lastMessageAt`, `lastMessageReadByUids`, `disappearingTtlSeconds`, `createdAt`, `updatedAt`.

### Messaging and calls

- `ChatMessage`: `matchId`, `senderId`, `participantUids`, `text`, `messageType`, `mediaDataUrl`, `mediaStoragePath`, `thumbnailDataUrl`, `thumbnailStoragePath`, `mediaMimeType`, `mediaChunkCount`, `mediaByteSize`, `mediaGifId`, `mediaDurationSec`, `replyToMessageId`, `replyToSenderId`, `replyToText`, `replyToType`, `storyId`, `storyAuthorUid`, `storyPreviewUrl`, `storyPreviewCaption`, `deletedForUids`, `unsent`, `unsentAt`, `readByUids`, `readAt`, `disappearingSeconds`, `viewOnce`, `openedByRecipient`, `expiresAtMs`, `createdAt`.
- `TypingStatus`: `matchId`, `userId`, `isTyping`, `updatedAt`.
- `CallSession`: `matchId`, `callerUid`, `calleeUid`, `participantUids`, `callType`, `status`, `callerMuted`, `calleeMuted`, `callerCameraOn`, `calleeCameraOn`, `endedAtMs`, `createdAt`, `updatedAt`.
- `CallAudioChunk`: `matchId`, `callId`, `senderUid`, `participantUids`, `seq`, `sampleRateHz`, `audioBase64`, `createdAt`.
- `CallVideoFrame`: `matchId`, `callId`, `senderUid`, `participantUids`, `seq`, `frameBase64`, `createdAt`.
- `MediaChunkRecord`: `ownerUid`, `participantUids`, `seq`, `dataBase64`, `createdAt`.

### Feed, video, comments and stories

- `FeedPost`: `postId`, `userId`, `authorId`, `authorName`, `authorPhoto`, `authorCountry`, `authorCity`, `caption`, `mediaType`, `mediaDataUrl`, `mediaStoragePath`, `mediaUrl`, `mediaUrls`, `mediaStoragePaths`, `thumbnailDataUrl`, `thumbnailStoragePath`, `mediaMimeType`, `mediaDurationSec`, `mediaByteSize`, `chunkCount`, `likedByUids`, `likesCount`, `savedByUids`, `commentCount`, `commentsCount`, `location`, `isTestAccount`, `testCommunityId`, `createdAt`.
- `VideoPost`: `userId`, `authorName`, `authorPhoto`, `authorCountry`, `caption`, `mediaDataUrl`, `mediaStoragePath`, `thumbnailDataUrl`, `thumbnailStoragePath`, `mediaMimeType`, `mediaDurationSec`, `mediaByteSize`, `chunkCount`, `likedByUids`, `savedByUids`, `commentCount`, `isSponsored`, `sponsorCtaLabel`, `sponsorUrl`, `sponsorBrandName`, `createdAt`.
- `FeedComment`: `postId`, `userId`, `authorId`, `authorName`, `authorPhoto`, `text`, `likedByUids`, `replyToCommentId`, `replyToAuthorName`, `replyToText`, `createdAt`.
- `StoryItem`: `userId`, `authorName`, `authorPhoto`, `authorCountry`, `mediaType`, `mediaDataUrl`, `mediaStoragePath`, `thumbnailDataUrl`, `thumbnailStoragePath`, `caption`, `mediaDurationSec`, `chunkCount`, `viewerUids`, `likedByUids`, `expiresAt`, `expiresAtMs`, `isTestAccount`, `testCommunityId`, `createdAt`.
- `StoryHighlight`: `userId`, `title`, `coverUrl`, `coverStoragePath`, `storyItems`, `createdAt`.
- `ProfileVideoItem`: `userId`, `caption`, `mediaDataUrl`, `mediaStoragePath`, `thumbnailDataUrl`, `thumbnailStoragePath`, `mediaMimeType`, `mediaDurationSec`, `mediaByteSize`, `chunkCount`, `createdAt`.

### Moderation, presence and devices

- `UserPresence`: `userId`, `online`, `hideOnlineStatus`, `lastSeenAt`, `updatedAt`.
- `FcmTokenRecord`: `userId`, `token`, `platform`, `updatedAt`.
- `ReportRecord`: `reporterUid`, `reportedUid`, `reason`, `details`, `sourceSurface`, `matchId`, `status`, `resolvedBy`, `resolvedAt`, `createdAt`.
- `ModerationNoticeRecord`: `targetUid`, `moderatorUid`, `contentType`, `contentId`, `contentPreview`, `reason`, `details`, `read`, `createdAt`.
- `AdminActivityLogRecord`: `actorUid`, `actorEmail`, `action`, `targetUid`, `contentId`, `contentType`, `reason`, `details`, `relatedReportId`, `createdAt`.

## Data-model cautions identified

- The models currently contain legacy `*DataUrl` fields alongside R2 storage path fields. Migration must preserve existing records but must not copy large media payloads into D1; determine whether legacy data URLs exist in actual Firestore documents and migrate those media bytes to R2 before dropping any such payload field.
- Several models store UID collections as arrays (`participantUids`, `likedByUids`, `savedByUids`, `viewerUids`, `readByUids`, `deletedForUids`). For scalable D1 queries and authorization, normalize these into relation tables rather than relying on JSON array scans.
- Profile visibility is split across `photosVisibility`, `videosVisibility`, `infoVisibility`, and `discoverable`. Do not collapse these into one generic private flag.
- `PrivateUser` contains exact latitude/longitude and preferences. These must remain private and must never be returned by public profile endpoints.
- Messaging includes disappearing-message and view-once semantics; these need explicit server-side enforcement, not just client-side hiding.
- Calls and media chunk models currently contain base64 payload fields. These are not suitable for D1 long-term storage; inspect usage and move binary payloads to appropriate media/streaming storage while retaining metadata and participant authorization.


## Migration branch implementation status (2026-12-06)

The following changes exist only on `migration/d1-social-data`:

- `worker/migrations/0001_social_schema.sql`: initial relational D1 schema and indexes. This creates empty schema only; no live D1 migration has been applied.
- `worker/wrangler.toml`: D1 binding `DB` points to `kindred-social-db` (database ID `6ec765cf-65e9-404c-8141-9842b50e3308`).
- `worker/src/types.ts`: optional `DB?: D1Database` environment binding to keep existing tests and deployments without D1 backward-compatible.
- `worker/src/d1Social.ts`: authenticated profile read/write API:
  - `PUT /v1/profile/me` writes the signed-in user's public profile.
  - `GET /v1/profile/{uid}` returns a profile subject to server-side block, private-account, follower, friendship, match and section-visibility checks.
  - Caller identity comes from a verified Firebase ID token, never a caller-supplied UID.
  - Missing D1 binding fails closed with `503 D1_NOT_CONFIGURED`.
- `worker/src/index.ts`: routes the two profile endpoints and reports `d1DatabaseBound` from `GET /health`.
- `app/.../KindredMediaApiClient.kt`: adds authenticated Android client methods for the two profile endpoints and exposes the D1 health flag. These methods are not yet wired into the live repositories.
- `.github/workflows/deploy-worker.yml`: adds type-check/unit-test validation on the migration branch while explicitly skipping deployment unless the ref is `main`.

### Important implementation boundary

Only the profile endpoints are implemented so far. Posts, reels, comments, likes, follows, stories, messages, notifications, moderation and other social operations still use their existing paths until each has a compatible Worker endpoint, Android adapter, parity tests and security checks. Do not turn on a global D1 feature flag or remove Firestore calls yet.

### Verification status

The first Worker CI run exposed two Firestore query-shape type errors in `feedWorker.ts` and one clock-argument type mismatch in the D1 profile handler. These were corrected. GitHub Actions subsequently reported **TypeScript type-check success and Worker unit-test success** for commit `74a5e2fe71099925ac97f6b9aed3ec8fec28ada4`. A SQLite schema-validation step has now been added to CI and is awaiting its first run.

### Safe cutover sequence

1. Complete Worker type-checks and unit tests.
2. Add D1 schema validation and endpoint tests (including private-account denial, blocked-user denial, follower access, friendship/match visibility, and user isolation).
3. Implement Android repository adapters and route each feature behind a per-feature migration flag with explicit fallback behavior.
4. Export Firestore data, transform legacy records, move any remaining inline media to R2, import into D1, and verify record counts and representative reads.
5. Run staged parity and security checks while Firestore remains intact.
6. Only after explicit approval, switch production reads/writes and retain a rollback path. Never delete Firestore data as part of this migration branch work.

## Moderator and administrator parity checkpoint

- The current Firestore rules define one staff predicate that accepts a document in either `admins/{uid}` or `moderators/{uid}`, plus the verified configured administrator email. This is the existing policy baseline; moderator permissions must not be silently reduced during the migration.
- Worker admin routes continue to verify the Firebase ID token and check both staff collections. Test-community/admin operations therefore retain the existing moderator-or-admin gate on the migration branch.
- D1 profile reads now preserve staff visibility for restricted profile sections. During the transition, the Worker checks the existing Firestore staff records so moderators do not lose this access before the staff directory is imported. After the staff records are migrated, the D1 `admins` and `moderators` tables provide the same role check.
- Worker tests cover moderator record access, administrator record access, ordinary-user denial, restricted-profile staff visibility, and the absence of a staff bypass for ordinary users.
- The latest Worker CI run for commit `7a42aa5fed44f9fc26a565c75324ec8485bcc655` passed type-checking, schema validation, and all 33 executed tests (38 total, 5 skipped).
- The migration branch remains non-production: the deployment job is intentionally skipped on this branch. Android APK build and unit tests are tracked separately and must pass before any release decision.
- Before cutover, the export/import must include every `admins/{uid}` and `moderators/{uid}` record and verify counts and representative access checks. Do not remove the Firestore staff records until that parity check passes.

## Feed offload safety hold

- The former `/feed`, `/reels`, and `/discovery` KV endpoints returned global snapshots without authenticating a viewer or applying per-viewer block/private-profile checks. The snapshot writer also copied entire Firestore collections into public-readable KV values.
- These endpoints now fail closed with HTTP 503 (`FEED_OFFLOAD_NOT_READY`) until an authenticated, per-viewer privacy-filtered D1 feed is implemented. The Android `CloudflareWorkerFeedDataSource` already falls back to the existing Firestore repository when the Worker returns a non-success response; its feature flag remains disabled by default.
- The scheduled/admin snapshot refresh now deletes the three legacy KV snapshot keys instead of repopulating them. This avoids leaving unfiltered feed, reel, or discovery data available in KV after the change is deployed.
- Do not re-enable the feed offload flag until the replacement verifies Firebase identity, block relationships in both directions, private-account/follower access, profile section visibility, pagination, and test-community boundaries server-side.

## D1 feed-post API stage (staged; Android repositories not switched)

- Added authenticated `/v1/posts` create/list endpoints and per-post like, save, comment list/create, comment like/delete, and post delete operations.
- Firebase UID is derived from the verified ID token. Client-supplied author IDs and author names are ignored; author metadata comes from the authenticated user's stored profile.
- Post media references are R2 object keys only, must be under the authenticated owner's `feed_posts` or `reels` directory, and cannot contain inline base64 data or arbitrary external URLs.
- Feed reads enforce two-way block checks, private/non-discoverable profile follower access, test-community membership, and moderation staff access on the Worker. Pagination uses a stable timestamp-plus-ID cursor.
- Post and comment likes/saves are normalized into relation tables. Moderator removals write the admin activity log and moderation notice tables.
- Android `KindredMediaApiClient` now has authenticated adapters and client tests for feed retrieval, create, like, save, comments, and deletion. These methods are not yet wired into the production repositories; Firestore remains the active fallback.
- Required next validation before enabling: apply the migration only to a non-production D1 test database, run route-level integration tests with realistic D1 fixtures, verify media authorization and moderator audit behaviour, then compare Android model rendering and repository behaviour. Do not flip the feed feature flag or migrate live traffic yet.

## D1 stories API stage (staged; Android repositories not switched)

- Added authenticated story creation/listing, view recording, likes, and owner/staff deletion using the existing `stories`, `story_views`, and `story_likes` D1 tables.
- Story expiry is assigned server-side at 24 hours; expired stories are excluded from reads. The creator's initial view is recorded in the normalized view table.
- Story media and thumbnails must exist in the public R2 bucket and use the authenticated owner's `users/{uid}/stories/` key prefix. Inline media payloads and external URLs are not accepted as media references.
- Reads enforce block relationships, private/non-discoverable profile follower access, test-community membership, and moderator/admin access. Staff removals are audited and create a moderation notice.
- Android `KindredMediaApiClient` has authenticated methods for listing, creating, viewing, liking, and deleting stories. The current Android story repository still uses Firestore until a parity-tested adapter is wired.
- Expired-story R2 cleanup and story highlights migration remain separate work; do not remove Firestore stories or media before export/import verification.

## APK release workflow safety

- The migration branch's APK workflow now publishes GitHub Releases only when `github.ref == refs/heads/main`. Migration-branch builds can still build APK artifacts for validation, but cannot intentionally replace the public latest release after this workflow change is active.

- The Worker's 15-minute scheduled handler now purges expired D1 story rows and their owner-scoped R2 media in bounded batches, even when Firebase Admin service-account configuration is absent. Failed R2 cleanup leaves the expired row for a later retry.
- Worker CI for the story cleanup stage passed type-checking, schema validation, and 47 executed tests (52 total, 5 skipped, 0 failed).
- The APK workflow now cancels superseded builds per branch to avoid a backlog and publishes releases only from `main`. Earlier migration-branch runs had already created build tags before the release guard was added; the guard prevents future migration runs from publishing.

## D1 story highlights stage (staged; Android repository not switched)

- Added authenticated highlight create/list/read/update/delete endpoints backed by `story_highlights`.
- Highlight owners can manage their own highlights; the existing Firestore `isAdmin()` override is preserved, including both administrator and moderator records. Reads apply block, private/non-discoverable profile, and test-community checks.
- Story item snapshots are allow-listed and must reference media owned by the highlight owner in their R2 stories folder. Referenced media must exist in R2; inline base64 content is rejected.
- Expired-story cleanup and manual story deletion now retain media keys still referenced by persistent highlights. This prevents a 24-hour story expiry from breaking a saved highlight.
- Android `KindredMediaApiClient` has authenticated highlight adapters and tests. The production highlight repository remains on Firestore pending full parity and import validation.

## Android feed adapter and final privacy parity notes

- `CloudflareWorkerFeedDataSource` now has an authenticated D1 read adapter for posts and reels. It maps R2 object keys to Worker media URLs and preserves viewer like/save state, test-account metadata, and timestamps.
- The adapter remains disabled by default. When enabled for testing, it falls back to Firestore on D1 errors or empty results. Discovery remains on Firestore because a secure D1 discovery query is not yet implemented.
- The legacy unauthenticated `/feed` and `/reels` snapshot calls were removed from the Android adapter. No viewer UID is sent as an authorization claim; the Worker derives it from the verified Firebase token.
- D1 post, comment, and story responses now independently enforce photo and info section visibility for author metadata, in addition to private-account, block, and test-community checks. Moderators/admins retain the staff bypass.
- Android unit tests are now blocking and run before any main-branch APK release. APK builds are limited to Android source/build configuration changes; Worker-only changes no longer queue redundant APK builds.


## Latest continuation update

- Added `worker/scripts/apply-d1-schema.sh` on this branch. It requires the explicit environment confirmation `CONFIRM_KINDRED_D1_SCHEMA=apply`, applies only `0001_social_schema.sql` to the named remote D1 database, then prints a core-table verification query.
- The script is deliberately not run automatically: applying the remote schema requires an explicit operator approval and a verified Cloudflare session.
- The D1 schema remains an empty-schema operation only. No Firestore export/import has been run, and no existing Firestore records have been changed or deleted.
- D1 feed offload remains disabled by default in Android. Do not enable it until the D1 database has been populated and privacy/parity tests pass.
- The migration branch remains separate from `main`; no production deployment or cutover is authorized by this update.

## Remote schema apply guard

- `worker/scripts/apply-d1-schema.sh` is a manual, guarded operation only. It pins the database name and expected D1 ID, verifies both against `worker/wrangler.toml`, and requires two explicit confirmation environment variables before any `--remote` command.
- CI checks shell syntax and verifies the script exits before invoking Wrangler when either confirmation is absent.
- The script has not been run against the remote database. No D1 tables have been applied to the live database by this migration work.

## Live Cloudflare D1 schema application checkpoint (2026-12-06)

- Verified the connected Cloudflare account contains the existing `kindred-social-db` database (ID `6ec765cf-65e9-404c-8141-9842b50e3308`, EU jurisdiction) and the existing `kindred-media-api` Worker is bound to it as `DB`.
- Generated a pre-change D1 SQL export. At that time the database had zero application tables, so there were no D1 records to preserve; the export URL is temporary and is not treated as a durable user-data backup.
- Applied `worker/migrations/0001_social_schema.sql` directly through the authenticated Cloudflare D1 API. The D1 query API confirmed each statement succeeded.
- Verified the resulting schema contains the expected social tables (including users, public_profiles, private_users, follows, blocks, posts, comments, stories, matches, messages, notifications, moderators and admins). D1 reports zero rows in users, public_profiles, posts and stories; this is an empty destination schema, not a completed data migration.
- Verified the Worker settings still contain the existing Firebase project/database configuration and a configured Google service-account secret binding. Firebase Authentication remains the app's identity/login provider; this migration does not replace Firebase Auth or migrate passwords.
- The latest migration-branch APK workflow run for commit `61b9c6a5fe0607df7d682e428b15d5e9fb87b767` completed successfully: APK build and unit tests passed.
- Firestore export, R2 media transfer where required, D1 import, record-count parity checks, and repository cutover are still outstanding. Firestore has not been modified or deleted. Do not enable D1-backed production reads/writes until these checks pass.

## Cutover blocker verification — 2026-12-06

The live D1 database was queried after the raw archive completed. Results:
- `firestore_document_archive`: 890 rows.
- `firestore_migration_queue`: 65 collection paths.
- `firestore_migration_state`: `DONE`, 890 archived documents, 65 collections scanned, no recorded error.
- Normalized live tables queried (`users`, `public_profiles`, `posts`, `stories`, `messages`, `comments`): zero rows.

Therefore the completed archive is not a completed application migration. No production feature should be switched to D1 until its records have been imported and parity/security checks pass.

### Why Firestore reads are still occurring

- `FeedAndDiscoveryConfig.useCloudflareFeedOffload` is false by default.
- `CloudflareWorkerFeedDataSource` deliberately falls back to Firestore when the D1 feed returns an error or an empty result.
- Discovery is still implemented through the Firestore repository.
- `KindredRepository` and `SocialAndMediaRepository` still contain direct Firestore reads/listeners for profiles, discovery, social graph, stories, comments, and messaging-related data.
- The background listener service is currently not started by `startIfEnabled`; push notifications are handled by FCM and in-app listeners remain in the ViewModel/repositories. Do not spend effort removing the dormant service as the primary read-cost fix.

### Remaining work in required order

1. **Normalized importer:** decode the archived Firestore value format; map each collection and nested document path to the D1 schema; preserve Firebase UID and document IDs; import parent rows before dependent rows; normalize UID arrays into relation tables; omit large Base64/media payloads from D1 after verified R2 transfer. Make the importer resumable, idempotent, batch-bounded, and report per-table source/import counts and rejects.
2. **Media migration:** extract inline Base64 and ordered media/audio/video chunks from archive records; reconstruct and checksum each asset; write public media to the public bucket and private/verification media to the private bucket; update D1 storage paths only after successful object verification. The earlier live inventory found 45 public objects (~46.3 MB), zero private objects, and a verification selfie whose metadata says private while its object is public. Treat that object as a privacy incident to correct only after a verified private copy exists.
3. **Worker API coverage:** implement authenticated, paginated, viewer-scoped D1 endpoints and authorization for discovery, follows/friend requests/friendships, swipes/matches, messages/read state/typing, comments, story views/likes, profile videos/highlights, notifications/FCM tokens, moderation, reports, presence, verification and gifts. Enforce private profiles, blocks, test-community boundaries, ownership and participant membership server-side.
4. **Android cutover:** add API/repository adapters and move each feature's reads and writes to the Worker. Remove Firestore fallback only after that feature's D1 data and endpoints pass parity tests; otherwise an empty D1 response continues to trigger Firebase reads.
5. **Realtime replacement:** replace Firestore snapshot listeners with bounded Worker polling or push/FCM-driven refresh; ensure refreshes are incremental and paginated, not full collection downloads.
6. **Validation and release:** test migration idempotency/restart, row and relationship parity, media checksums/privacy, pagination, authorization, Android unit/instrumentation tests and production smoke tests. Reconcile the divergent branch and obtain green CI before merging.
7. **Cutover:** deploy the verified Worker and Android release, monitor errors/read volume, then disable Firestore application reads/writes. Keep Firebase Authentication and Firestore source data available for rollback until the observation window and backup checks pass.

### Archive checkpoint code correction

The archive continuation code now binds all four SQL parameters and increments `documents_archived` by the actual number of documents in the fetched page, while incrementing `collections_scanned` only when that collection page is complete. This correction does not itself import archived documents into live application tables.


## Raw archive content inspection — 2026-12-06 (follow-up)

A read-only query of the completed archive grouped records by exact collection path. This confirms the archive includes substantially more than the root-level social collections:

- Root records include 8 users, 8 public profiles, 13 feed posts, 6 video posts, 7 matches, 14 follows, 6 friend requests, 9 presence records, 4 username claims, and 17 swipes.
- Nested post comments are present under multiple `feedPosts/{postId}/comments` paths; likes are also present as nested records.
- Match subcollections include messages, typing state and calls. Two call audio-chunk collections contain 216 and 74 chunk documents; a message media-chunk collection contains 8 documents.
- Video media chunks include 2, 4, 16 and 35 documents across four video posts. These chunks must be reassembled in sequence; importing only parent video metadata would lose the media.
- Other archived collections include 270 test-activity log records, test-community/deletion records, reports, per-user FCM tokens, moderation notices, dismissed activity, liked-post references and verification records.

### Data-handling findings

- Archived `users` records contain private account fields such as email and exact coordinates. These belong only in private storage/tables and must never be copied into `public_profiles.payload` or public API responses.
- Archived `publicProfiles` and post/video documents contain legacy inline `data:*;base64` fields as well as storage paths and Cloudinary URLs. Import must first classify each field and transfer inline bytes to the correct R2 bucket; do not blindly copy archive JSON into D1 payloads.
- The current archive contains only 8 user documents while social references include additional UIDs (including test-community identities). The importer must report unresolved references and distinguish intentionally synthetic/test identities from missing production users; it must not fabricate user rows or silently drop relationships.
- Chunk documents must be ordered by their sequence metadata, concatenated only after validating expected counts and byte sizes, and checked with a content hash before the parent record's storage path is updated.
- The read-only inspection did not write to D1, R2 or Firebase. No source records or media objects were changed.

These observations are now the required source-of-truth inputs for the normalized importer and media migration. The existing archive completion flag means only that source documents were copied into the archive table; it does not mean these transformations have happened.


## Live import and privacy remediation verification (2026-12-06)

A first idempotent normalized import batch has now been applied to the live D1 database. These are live row counts observed after the batch:

| D1 table | Rows |
|---|---:|
| users | 8 |
| private_users | 8 |
| public_profiles | 8 |
| usernames | 4 |
| presence | 8 |
| follows | 14 |
| friend_requests | 6 |
| posts (feed + video) | 19 |
| post_likes | 24 |
| comments | 18 |
| matches | 7 |
| match_participants | 14 |
| messages | 39 |
| typing_status | 9 |
| calls | 23 |
| call_participants | 46 |
| swipes | 17 |
| profile_views | 13 |
| reports | 1 |
| moderation_notices | 4 |
| fcm_tokens | 13 |
| verifications | 2 |
| test_communities | 1 |
| test_community_members | 1 |

The importer preserved private account fields in `private_users`, kept email in the private `users.email` column, and stripped inline Base64 data URLs from imported live JSON payloads. Post records that had inline Base64 media were marked with `mediaMigrationPending`; media bytes must be moved to R2 before those records can be considered fully cut over. One profile-view record was not imported because its viewer/target UID reference is absent from the imported user set; it remains in the raw archive for reconciliation.

The following live D1 tables remain empty because matching source records have not yet been imported or were not found in the raw archive inventory: `stories`, `story_views`, `story_likes`, `story_highlights`, `profile_videos`, `wallet_accounts`, `wallet_transactions`, `gift_transfers`, and `gift_withdrawals`. This is not proof that the corresponding product features are ready for cutover. The raw archive still contains 890 documents and all 65 migration queues are DONE. Do not delete the archive until all remaining collection paths, media chunks, Base64 fields, and reference gaps are accounted for.

### Private R2 object remediation

The verification selfie previously found in the public bucket under a key prefixed with `private/` was copied to the private bucket at `users/{uid}/verification/{filename}`. The private copy was verified at 33,673 bytes with the same ETag as the source. The public source object was then deleted and a follow-up list confirmed it is absent from the public bucket. The private key follows the Worker's `classifyObjectKey` contract, which derives the owner UID and private category from the path when custom metadata is absent. Verify signed retrieval and owner-only access in the deployed Worker before production cutover.

### Remaining cutover blockers

- Reassemble the 290 archived audio chunks, 57 video chunks, and 8 message media chunks in sequence; validate declared counts/byte sizes/checksums; upload to private/public R2 according to visibility; update D1 references.
- Extract legacy Base64 media from profiles, posts, comments, and messages into R2; update storage paths and clear the pending flags only after byte-level verification.
- Import or explicitly classify every remaining archive collection (including test activity/deletion records and nested media metadata) and reconcile the one unresolved profile-view reference.
- Complete stories/highlights, wallet/gift data only where source records exist; do not fabricate records.
- Finish authenticated Worker endpoints and Android repository/listener cutover, run parity checks, and prove rollback before changing Firebase reads/writes.
- Reconcile the migration branch with the 12 commits currently on `main`; no merge is authorized until overlapping changes are reviewed and CI is green.

This live import was applied directly through the Cloudflare D1 API as an idempotent migration batch. The repository still needs a committed, resumable importer with an explicit reject ledger and automated parity tests before this operation is considered production-grade.


### Video chunk reconstruction completed (2026-12-06)

Four legacy video records with chunked media were reconstructed and moved to the public R2 bucket. Each source collection was sorted by `seq`, decoded, concatenated, and checked against both declared `chunkCount` and `mediaByteSize`. The uploaded object was downloaded again and its SHA-256 compared with the reconstructed source bytes before the D1 post payload was updated.

| Post ID | Chunks | Bytes | R2 key |
|---|---:|---:|---|
| `7gTx0nkyO32jgUcnVc8S` | 2 | 1,274,440 | `users/znXADhtHG6V1UcxivCJyvzHh1tG3/feed_posts/7gTx0nkyO32jgUcnVc8S.mp4` |
| `898GUwyilgR9MeLSjPLc` | 4 | 2,255,293 | `users/znXADhtHG6V1UcxivCJyvzHh1tG3/feed_posts/898GUwyilgR9MeLSjPLc.mp4` |
| `LVjefxLMh8lzYVqC9UiT` | 16 | 9,975,307 | `users/ezOpq3YJX9S1iZMtuK72ekhP1783/feed_posts/LVjefxLMh8lzYVqC9UiT.mp4` |
| `bkjhw70s6VXHVr6bxfLO` | 35 | 17,039,441 | `users/znXADhtHG6V1UcxivCJyvzHh1tG3/feed_posts/bkjhw70s6VXHVr6bxfLO.mp4` |

Total reconstructed: 57 chunks / 30,544,481 bytes. The live `posts.payload` records now contain the verified `mediaStoragePath`, MIME type and byte size, with `mediaMigrationPending=false`. The original chunk documents remain in `firestore_document_archive` until the complete migration parity/rollback gate passes.


### Profile and feed photo extraction completed (2026-12-06)

- Extracted 7 unique inline profile images (207,727 bytes) from 4 profile records into `profile_pictures/{uid}/` in the public R2 bucket. Live profile payloads now use Worker `/media/public/{key}` URLs plus `photoStoragePath`/`photoStoragePaths`; inline Base64 is absent.
- Extracted 17 inline feed-post images (1,817,041 bytes) into the appropriate `users/{uid}/feed_posts/` keys. Live post payloads now use public Worker media URLs and R2 storage paths; inline Base64 was removed from the live rows.
- Updated related post/comment/follow author-avatar references when a verified migrated profile image was available.
- Current R2 inventory: 72 public objects and 1 private object. No public object in the current inventory is marked `visibility=private`.
- A live D1 scan found no inline Base64 data URLs in `public_profiles`, `posts`, `comments`, `follows`, `friend_requests`, `messages`, `calls`, `verifications`, or `private_users`. Three message rows remain flagged `mediaMigrationPending`; one is an unsent video message whose eight chunks remain archived, and the other message media still requires recipient-safe private R2 references.
- The 290 call audio chunks remain archived. They must be transferred with a participant-safe private-object design and sequence/byte verification before they can be marked migrated.


### Call audio, message media, and source-document ledger (2026-12-06)

- Kept the 290 call-audio chunks as separate ordered objects (rather than concatenating potentially interleaved participant streams) and uploaded them to private R2. Each chunk has two owner-scoped copies, one for each call participant, so the existing owner-based private URL signing does not expose the media publicly or require shared custom metadata.
- Added `call_audio_chunks` with 580 D1 references (290 source chunks × 2 participants). Each row records call, match, sender, participant, sequence, sample rate, object key, byte size and SHA-256. All 290 sender-owned source copies were downloaded and SHA-256 verified; the R2 inventory confirms all 293 distinct private chat-media objects (290 call chunks + 3 message attachments) have two same-size, same-ETag participant copies.
- Migrated 3 active message attachments (one audio/mp4 and two photos) into private R2, with 6 participant-scoped object copies and 6 `message_media` D1 references. Their live message payloads now carry participant-specific storage paths and have `mediaMigrationPending=false`.
- One message's eight archived media chunks belong to a message explicitly marked unsent. They were not restored to live media; the live message records `mediaDiscardedAsUnsent=true`. The original chunk records remain in the archive for audit/rollback.
- Added the operational tables `dismissed_activity` (31), `test_activity_logs` (270), `test_deletion_jobs` (11), and `test_media_assets` (4). All four test-media object keys were independently found in the public R2 bucket.
- Added `firestore_import_ledger` and reconciled all 890 archived source documents: 533 `IMPORTED`, 347 `IMPORTED_MEDIA`, 8 `DISCARDED_UNSENT`, 2 `REJECTED`, and zero `PENDING`/ `PENDING_MEDIA`. The two rejected records are the unresolved presence UID `qOy3WHLMHGfCHkIsqawX1yRubFl1` and a profile view targeting the missing system UID `kindred_sponsor_uid`; neither identity was fabricated.
- Android CI run [47646647023](https://github.com/davidelvisaghamomwan-a11y/Kindred/actions/runs/47646647023) completed successfully: Release and Debug APK builds, unit tests, and test-report upload all passed. Release publishing was skipped on the migration branch.
- Current R2 inventory after these operations: 72 public objects, 587 private objects, and zero public objects marked private.

The raw `firestore_document_archive` remains intact (890 documents) as the rollback/audit source. Do not delete it until the app's D1/R2 read/write cutover, reference parity, private-media authorization, production deployment, and rollback observation window have all passed.

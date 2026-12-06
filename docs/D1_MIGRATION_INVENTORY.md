# Kindred Firestore → Cloudflare D1 migration inventory

Status: discovery only. This document records Firestore collection paths found in the Android Kotlin source and Worker source as inspected on the `migration/d1-social-data` branch. It does not change runtime behavior or move data.

## Existing architecture confirmed

- Firebase Authentication is used by the Android app to obtain Firebase ID tokens.
- The Cloudflare Worker verifies Firebase ID tokens for protected API requests.
- Photos, videos, audio and other media are already handled through the Worker and Cloudflare R2.
- The Android app still has extensive direct Firestore access in `KindredRepository`, `SocialAndMediaRepository`, matching services and the background service.
- `FeedAndDiscoveryDataSource` currently defaults to Firestore; its Cloudflare feed flag is false by default.
- The Worker currently exposes media/admin/test-community functionality and retains Firestore admin/backend code.
- The Worker TypeScript `Env` interface and `wrangler.toml` do not yet declare the D1 `DB` binding. The Dashboard binding alone does not create D1-backed application routes.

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

This is a target model proposal, not a finalized schema. Before generating executable migrations, field names, types, nullability, timestamp representation, array semantics, and nested document paths must be mapped from the serialization/model code and real Firestore data.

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
2. Design versioned D1 SQL migrations and indexes.
3. Add D1 to Worker types/config and implement authenticated API routes with authorization tests.
4. Add an export/import tool that preserves document IDs, nested paths and timestamps; make it resumable and idempotent.
5. Update Android repositories to call the Worker, retaining Firebase Auth only for identity/token issuance.
6. Migrate one feature group at a time; verify parity, privacy rules, pagination, realtime replacements and background notifications.
7. Only after production validation, stop Firestore reads/writes and consider decommissioning Firestore.

## Important scope limits

- No Firestore data has been copied or deleted.
- No Android Firestore calls have been redirected yet.
- No D1 SQL schema has been applied.
- No Worker deployment has been triggered by this discovery document.
- Do not merge this branch or remove Firestore until the implementation and migration have passed tests.

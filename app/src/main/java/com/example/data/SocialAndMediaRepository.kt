package com.example.data

import android.content.Context
import android.util.Log
import com.example.model.AdminActivityLogRecord
import com.example.model.BlueTickPlan
import com.example.model.CoinTransactionRecord
import com.example.model.CoinWalletRecord
import com.example.model.FavoriteRecord
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.FollowRecord
import com.example.model.FriendRequestRecord
import com.example.model.FriendshipRecord
import com.example.model.GiftRecord
import com.example.model.KindredConstants
import com.example.model.ModerationNoticeRecord
import com.example.model.ProfileLikeRecord
import com.example.model.ProfileVerificationRecord
import com.example.model.ProfileVideoItem
import com.example.model.ProfileViewRecord
import com.example.model.PublicProfile
import com.example.model.ReportRecord
import com.example.model.StoryCommentRecord
import com.example.model.StoryHighlight
import com.example.model.StoryItem
import com.example.model.SwipeRecord
import com.example.model.UserPresence
import com.example.model.VideoPost
import com.example.util.PreparedVideoUpload
import com.example.util.VideoClipHelper
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Modular repository backed exclusively by Cloudflare D1 (via [KindredD1ApiClient]) and
 * Cloudflare R2 (via [CloudMediaStorageService]) for follows, friendships, profile views/likes,
 * favorites, showcase videos, 24h stories, highlights, reels, feed posts, comments,
 * admin moderation, blue-tick verification, coins/gifting, and account deletion.
 *
 * Zero Firestore fallback is used.
 */
class SocialAndMediaRepository(
    private val d1Api: KindredD1ApiClient = KindredD1ApiClient(),
    private val auth: FirebaseAuth = Firebase.auth,
    private val cloudStorage: CloudMediaStorageService = CloudMediaStorageService(
        authProvider = { auth },
        allowFirebaseStorageFallback = false
    ),
    private val currentUidProvider: () -> String? = { auth.currentUser?.uid }
) {
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    private val refreshedFeedPostsFlow = MutableSharedFlow<Pair<Long, List<FeedPost>>>(replay = 1, extraBufferCapacity = 16)
    private val refreshedStoriesFlow = MutableSharedFlow<List<StoryItem>>(replay = 1, extraBufferCapacity = 16)
    private val refreshedVideoFeedFlow = MutableSharedFlow<Pair<Long, List<VideoPost>>>(replay = 1, extraBufferCapacity = 16)

    private val feedPostsLimitFlow = MutableStateFlow(FEED_PAGE_SIZE)
    private val storiesLimitFlow = MutableStateFlow(STORY_PAGE_SIZE)
    private val videoFeedLimitFlow = MutableStateFlow(VIDEO_PAGE_SIZE)

    private val _hasMoreFeedPosts = MutableStateFlow(false)
    val hasMoreFeedPosts: StateFlow<Boolean> = _hasMoreFeedPosts.asStateFlow()
    private val _isLoadingMoreFeedPosts = MutableStateFlow(false)
    val isLoadingMoreFeedPosts: StateFlow<Boolean> = _isLoadingMoreFeedPosts.asStateFlow()

    private val _hasMoreStories = MutableStateFlow(false)
    val hasMoreStories: StateFlow<Boolean> = _hasMoreStories.asStateFlow()
    private val _isLoadingMoreStories = MutableStateFlow(false)
    val isLoadingMoreStories: StateFlow<Boolean> = _isLoadingMoreStories.asStateFlow()

    private val _hasMoreVideoFeed = MutableStateFlow(false)
    val hasMoreVideoFeed: StateFlow<Boolean> = _hasMoreVideoFeed.asStateFlow()
    private val _isLoadingMoreVideoFeed = MutableStateFlow(false)
    val isLoadingMoreVideoFeed: StateFlow<Boolean> = _isLoadingMoreVideoFeed.asStateFlow()

    private val deletedFeedPostIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val deletedVideoPostIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val deletedProfileVideoIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val deletedStoryIdsFlow = MutableStateFlow<Set<String>>(emptySet())

    // Trigger counters for immediate reactive updates after local mutations
    private val followsTrigger = MutableStateFlow(0L)
    private val friendsTrigger = MutableStateFlow(0L)
    private val profileViewsTrigger = MutableStateFlow(0L)
    private val profileLikesTrigger = MutableStateFlow(0L)
    private val favoritesTrigger = MutableStateFlow(0L)
    private val profileVideosTrigger = MutableStateFlow(0L)
    private val storiesTrigger = MutableStateFlow(0L)
    private val highlightsTrigger = MutableStateFlow(0L)
    private val videoFeedTrigger = MutableStateFlow(0L)
    private val feedPostsTrigger = MutableStateFlow(0L)
    private val commentsTrigger = MutableStateFlow(0L)
    private val moderationTrigger = MutableStateFlow(0L)
    private val dismissedActivityTrigger = MutableStateFlow(0L)
    private val verificationTrigger = MutableStateFlow(0L)
    private val adminTrigger = MutableStateFlow(0L)

    private fun currentUidOrNull(): String? =
        currentUidProvider()?.trim()?.takeIf { it.isNotBlank() }

    private fun requireUserId(): String {
        return currentUidOrNull()
            ?: throw IllegalStateException("User must be signed in before accessing Cloudflare D1.")
    }

    private fun handleMutationError(error: Throwable, op: OperationType, path: String) {
        if (error is Exception) {
            handleD1Error(error, op, path)
        }
    }

    private suspend fun deleteStoragePathsBestEffort(
        paths: List<String>,
        timeoutMs: Long = 4_000L
    ) {
        val cleanPaths = paths.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleanPaths.isEmpty()) return
        runCatching {
            withTimeoutOrNull(timeoutMs) {
                coroutineScope {
                    cleanPaths.map { path ->
                        async(Dispatchers.IO) { cloudStorage.deleteFileIfOwned(path) }
                    }.awaitAll()
                }
            }
        }
    }

    /**
     * Polls [fetcher] immediately upon collection, whenever [triggerFlow] increments,
     * and on a fixed [intervalMs] interval while downstream collectors remain active.
     * Preserves last known good snapshot on transient errors so UI does not flicker.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> pollD1Flow(
        opPath: String,
        expectedUid: String,
        intervalMs: Long = POLL_INTERVAL_MS,
        triggerFlow: StateFlow<Long>? = null,
        fetcher: suspend () -> Result<T>
    ): Flow<T> {
        val ticker = flow {
            emit(0L)
            var tick = 1L
            while (currentCoroutineContext().isActive) {
                delay(intervalMs)
                emit(tick++)
            }
        }
        val signal: Flow<Long> = if (triggerFlow != null) {
            merge(ticker, triggerFlow)
        } else {
            ticker
        }
        return flow {
            var hasEmitted = false
            signal.collect {
                val res = fetcher()
                res.onSuccess { value ->
                    hasEmitted = true
                    emit(value)
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    if (currentUidOrNull() == expectedUid) {
                        handleD1Error(err, OperationType.LIST, opPath)
                    }
                    if (!hasEmitted) {
                        throw err
                    }
                }
            }
        }
    }

    private data class ResolvedImageUpload(
        val url: String,
        val storagePath: String? = null
    )

    private data class ResolvedVideoUpload(
        val mediaUrl: String,
        val storagePath: String? = null,
        val thumbnailUrl: String? = null
    )

    private suspend fun resolveImageToR2(
        rawImage: String,
        remotePath: String,
        onProgress: (Float) -> Unit = {}
    ): ResolvedImageUpload {
        val clean = rawImage.trim()
        if (CloudMediaStorageService.isRemoteHttpUrl(clean)) {
            onProgress(1f)
            return ResolvedImageUpload(url = clean.take(2048), storagePath = null)
        }
        val meta = cloudStorage.ensureRemoteMediaUrlWithMeta(
            rawDataUrlOrRemoteUrl = clean,
            remotePath = remotePath,
            defaultContentType = "image/jpeg",
            onProgress = onProgress
        ).getOrThrow()
        if (!CloudMediaStorageService.isRemoteHttpUrl(meta.downloadUrl)) {
            throw IllegalStateException("Cloudflare R2 upload did not return a valid download URL.")
        }
        return ResolvedImageUpload(
            url = meta.downloadUrl.take(2048),
            storagePath = meta.storagePath.takeIf { KindredMediaConfig.isValidStoragePath(it) }
        )
    }

    private suspend fun resolveVideoToR2(
        prepared: PreparedVideoUpload,
        remotePath: String,
        onProgress: (Float) -> Unit = {}
    ): ResolvedVideoUpload {
        val meta = cloudStorage.uploadFileWithMeta(
            file = prepared.localCachedFile,
            remotePath = remotePath,
            contentType = prepared.mimeType,
            onProgress = onProgress
        ).getOrThrow()
        if (!CloudMediaStorageService.isRemoteHttpUrl(meta.downloadUrl)) {
            throw IllegalStateException("Cloudflare R2 upload did not return a valid video URL.")
        }
        return ResolvedVideoUpload(
            mediaUrl = meta.downloadUrl.take(2048),
            storagePath = meta.storagePath.takeIf { KindredMediaConfig.isValidStoragePath(it) },
            thumbnailUrl = meta.thumbnailUrl?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }?.take(2048)
        )
    }

    private suspend fun resolveThumbnailToR2(
        rawThumbnail: String?,
        remotePath: String
    ): ResolvedImageUpload? {
        val clean = rawThumbnail?.trim().orEmpty()
        if (clean.isBlank()) return null
        if (CloudMediaStorageService.isRemoteHttpUrl(clean)) {
            return ResolvedImageUpload(url = clean.take(2048), storagePath = null)
        }
        val meta = cloudStorage.ensureRemoteMediaUrlWithMeta(
            rawDataUrlOrRemoteUrl = clean,
            remotePath = remotePath,
            defaultContentType = "image/jpeg"
        ).getOrElse { err ->
            Log.w(CloudMediaStorageService.TAG, "Optional thumbnail upload failed for $remotePath", err)
            return null
        }
        return ResolvedImageUpload(
            url = meta.downloadUrl.take(2048),
            storagePath = meta.storagePath.takeIf { KindredMediaConfig.isValidStoragePath(it) }
        )
    }

    // --- Video Resolution for Playback ---

    @Suppress("UNUSED_PARAMETER")
    suspend fun resolveVideoToFile(
        context: Context,
        cacheKey: String,
        inlineDataUrl: String?,
        chunkCount: Long = 0L,
        storagePath: String? = null
    ): Result<File> = runCatching {
        val existingCache = VideoClipHelper.cacheTargetFile(context, cacheKey)
        if (existingCache.exists() && existingCache.length() > 0L) {
            return@runCatching existingCache
        }
        val rawUrl = inlineDataUrl?.trim().orEmpty()
        if (CloudMediaStorageService.isRemoteHttpUrl(rawUrl)) {
            return@runCatching CloudMediaStorageService.downloadUrlToFile(
                url = rawUrl,
                targetFile = existingCache,
                storagePath = storagePath
            ).getOrThrow()
        }
        val cleanPath = storagePath?.trim().orEmpty()
        if (cleanPath.isNotBlank()) {
            val signed = cloudStorage.refreshSignedPrivateUrl(cleanPath).getOrNull()
            if (!signed.isNullOrBlank() && CloudMediaStorageService.isRemoteHttpUrl(signed)) {
                return@runCatching CloudMediaStorageService.downloadUrlToFile(
                    url = signed,
                    targetFile = existingCache,
                    storagePath = cleanPath
                ).getOrThrow()
            }
        }
        if (rawUrl.isNotBlank()) {
            return@runCatching VideoClipHelper.materializeVideoFile(context, cacheKey, rawUrl)
                ?: throw IllegalStateException("Could not decode inline video data.")
        }
        throw IllegalStateException("Video source URL is unavailable.")
    }

    // --- Live Presence Listing for Active Users Screen ---

    fun observeAllPresence(viewerUid: String): Flow<List<UserPresence>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/presence",
            expectedUid = viewerUid,
            intervalMs = PRESENCE_POLL_INTERVAL_MS
        ) {
            d1Api.getAllPresence().map { list ->
                list.filterNot { it.hideOnlineStatus }
            }
        }
    }

    // --- Social Graph: Follows / Followers ---

    fun observeAllFollows(viewerUid: String): Flow<List<FollowRecord>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/follows",
            expectedUid = viewerUid,
            triggerFlow = followsTrigger
        ) {
            d1Api.getFollows(scope = "me").map { list ->
                list.distinctBy { it.id }
                    .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    fun observeFollowsForProfile(profileUid: String, viewerUid: String): Flow<List<FollowRecord>> {
        if (profileUid.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/follows",
            expectedUid = viewerUid,
            triggerFlow = followsTrigger
        ) {
            d1Api.getFollows(scope = "all").map { list ->
                list.filter { it.followingUid == profileUid || it.followerUid == profileUid }
                    .distinctBy { it.id }
                    .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun followUser(
        targetUid: String,
        myProfile: PublicProfile?,
        fallbackName: String?
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            require(targetUid.isNotBlank() && targetUid != uid) { "Invalid profile to follow." }
            d1Api.followUser(targetUid).getOrThrow()
            followsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.CREATE, "/api/v1/follows")
            Result.failure(e)
        }
    }

    suspend fun unfollowUser(targetUid: String): Result<Unit> {
        return try {
            requireUserId()
            d1Api.unfollowOrRemoveFollower(targetUid, mode = "unfollow").getOrThrow()
            followsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, "/api/v1/follows/$targetUid")
            Result.failure(e)
        }
    }

    suspend fun removeFollower(followerUid: String): Result<Unit> {
        return try {
            requireUserId()
            d1Api.unfollowOrRemoveFollower(followerUid, mode = "remove_follower").getOrThrow()
            followsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, "/api/v1/follows/$followerUid")
            Result.failure(e)
        }
    }

    // --- Friend Requests & Friendships ---

    fun observeFriendRequestsForUser(userId: String): Flow<List<FriendRequestRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/friend-requests",
            expectedUid = userId,
            triggerFlow = friendsTrigger
        ) {
            d1Api.getFriendRequests()
        }
    }

    fun observeAllFriendships(viewerUid: String): Flow<List<FriendshipRecord>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/friends",
            expectedUid = viewerUid,
            triggerFlow = friendsTrigger
        ) {
            d1Api.getFriendships()
        }
    }

    suspend fun sendFriendRequest(targetUid: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            require(targetUid.isNotBlank() && targetUid != uid) { "Invalid friend target." }
            val existingReqs = d1Api.getFriendRequests().getOrElse { emptyList() }
            val reversePending = existingReqs.firstOrNull {
                it.fromUid == targetUid && it.toUid == uid && it.status == "PENDING"
            }
            if (reversePending != null) {
                d1Api.respondFriendRequest(reversePending.id.ifBlank { "${targetUid}_$uid" }, accept = true).getOrThrow()
            } else {
                d1Api.sendFriendRequest(targetUid).getOrThrow()
            }
            friendsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/friend-requests")
            Result.failure(e)
        }
    }

    suspend fun cancelFriendRequest(targetUid: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            d1Api.respondFriendRequest("${uid}_$targetUid", accept = false).getOrThrow()
            friendsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, "/api/v1/friend-requests")
            Result.failure(e)
        }
    }

    suspend fun acceptFriendRequest(fromUid: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            d1Api.respondFriendRequest("${fromUid}_$uid", accept = true).getOrThrow()
            friendsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/friend-requests")
            Result.failure(e)
        }
    }

    suspend fun rejectFriendRequest(fromUid: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            d1Api.respondFriendRequest("${fromUid}_$uid", accept = false).getOrThrow()
            friendsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/friend-requests")
            Result.failure(e)
        }
    }

    suspend fun removeFriend(targetUid: String): Result<Unit> {
        return try {
            requireUserId()
            d1Api.removeFriend(targetUid).getOrThrow()
            friendsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, "/api/v1/friends/$targetUid")
            Result.failure(e)
        }
    }

    // --- Profile Views, Profile Likes, Who Likes Me & Favorites ---

    fun observeIncomingProfileViews(userId: String): Flow<List<ProfileViewRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/profile-views",
            expectedUid = userId,
            triggerFlow = profileViewsTrigger
        ) {
            d1Api.getProfileViews().map { list ->
                list.sortedByDescending { it.viewedAt ?: Timestamp(0, 0) }
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun recordProfileView(
        targetUid: String,
        viewerName: String,
        viewerPhoto: String?
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (targetUid.isBlank() || targetUid == uid) return Result.success(Unit)
            d1Api.recordProfileView(targetUid)
            profileViewsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.success(Unit)
        }
    }

    fun observeIncomingSwipes(userId: String): Flow<List<SwipeRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/swipes/incoming",
            expectedUid = userId
        ) {
            d1Api.getIncomingSwipes()
        }
    }

    fun observeProfileLikes(userId: String): Flow<List<ProfileLikeRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/profile-likes",
            expectedUid = userId,
            triggerFlow = profileLikesTrigger
        ) {
            d1Api.getProfileLikes()
        }
    }

    suspend fun toggleProfileLike(targetUid: String): Result<Boolean> {
        return try {
            val uid = requireUserId()
            require(targetUid.isNotBlank() && targetUid != uid) { "Invalid profile target." }
            val liked = d1Api.toggleProfileLike(targetUid).getOrThrow()
            profileLikesTrigger.update { it + 1 }
            Result.success(liked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/profile-likes")
            Result.failure(e)
        }
    }

    fun observeFavorites(userId: String): Flow<List<FavoriteRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/favorites",
            expectedUid = userId,
            triggerFlow = favoritesTrigger
        ) {
            d1Api.getFavorites().map { list ->
                list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    suspend fun toggleFavorite(profile: PublicProfile): Result<Boolean> {
        return try {
            requireUserId()
            val photo = profile.allProfilePhotos().firstOrNull()?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }
            val favorited = d1Api.toggleFavorite(
                targetUid = profile.userId,
                displayName = profile.displayName.take(40),
                photoUrl = photo
            ).getOrThrow()
            favoritesTrigger.update { it + 1 }
            Result.success(favorited)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/favorites")
            Result.failure(e)
        }
    }

    // --- Profile Showcase Videos ---

    fun observeUserVideos(targetUserId: String, viewerUid: String): Flow<List<ProfileVideoItem>> {
        if (targetUserId.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        val liveFlow = pollD1Flow(
            opPath = "/api/v1/profile-videos",
            expectedUid = viewerUid,
            triggerFlow = profileVideosTrigger
        ) {
            d1Api.getProfileVideos(targetUserId).map { list ->
                list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
        return combine(liveFlow, deletedProfileVideoIdsFlow) { videos, deletedIds ->
            if (deletedIds.isEmpty()) videos else videos.filter { it.id !in deletedIds }
        }
    }

    suspend fun uploadProfileVideo(
        caption: String,
        prepared: PreparedVideoUpload,
        onProgress: (Float) -> Unit = {}
    ): Result<String> {
        val docPath = "/api/v1/profile-videos"
        return try {
            val uid = requireUserId()
            val videoId = "pvid_${UUID.randomUUID()}"
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val resolvedVideo = resolveVideoToR2(
                    prepared = prepared,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "profile_videos", "$videoId.mp4"),
                    onProgress = { onProgress(it * 0.88f) }
                )
                val thumbRes = if (!resolvedVideo.thumbnailUrl.isNullOrBlank()) {
                    ResolvedImageUpload(url = resolvedVideo.thumbnailUrl, storagePath = null)
                } else {
                    resolveThumbnailToR2(
                        rawThumbnail = prepared.thumbnailDataUrl,
                        remotePath = CloudMediaStorageService.buildUserPath(uid, "profile_videos", "${videoId}_thumb.jpg")
                    )
                }
                onProgress(0.96f)

                val payload = JSONObject()
                    .put("id", videoId)
                    .put("caption", caption.trim().take(300))
                    .put("mediaDataUrl", resolvedVideo.mediaUrl)
                    .put("durationMs", prepared.durationSec.coerceAtLeast(1L) * 1000L)
                resolvedVideo.storagePath?.let { payload.put("mediaStoragePath", it) }
                thumbRes?.url?.takeIf { it.isNotBlank() }?.let { payload.put("thumbnailDataUrl", it) }

                val createdId = d1Api.createProfileVideo(payload).getOrThrow().ifBlank { videoId }
                onProgress(1f)
                profileVideosTrigger.update { it + 1 }
                Result.success(createdId)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "uploadProfileVideo timed out for $docPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "uploadProfileVideo failed for $docPath: $msg", e)
            handleMutationError(e, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            VideoClipHelper.cleanupPreparedUpload(prepared)
        }
    }

    suspend fun deleteProfileVideo(ownerUid: String, videoId: String): Result<Unit> {
        val cleanOwnerUid = ownerUid.trim()
        val cleanVideoId = videoId.trim()
        if (cleanOwnerUid.isBlank() || cleanVideoId.isBlank()) {
            return Result.failure(IllegalArgumentException("Video ID is missing."))
        }
        val docPath = "/api/v1/profile-videos/$cleanVideoId"
        deletedProfileVideoIdsFlow.update { it + cleanVideoId }
        return try {
            val uid = requireUserId()
            val videos = d1Api.getProfileVideos(cleanOwnerUid).getOrElse { emptyList() }
            val target = videos.firstOrNull { it.id == cleanVideoId }
            val storagePaths = listOfNotNull(
                target?.mediaStoragePath?.trim()?.takeIf { it.isNotBlank() && KindredMediaConfig.isOwnedStoragePath(uid, it) },
                target?.thumbnailStoragePath?.trim()?.takeIf { it.isNotBlank() && KindredMediaConfig.isOwnedStoragePath(uid, it) }
            ).distinct()
            d1Api.deleteProfileVideo(cleanVideoId).getOrThrow()
            deleteStoragePathsBestEffort(storagePaths)
            profileVideosTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedProfileVideoIdsFlow.update { it - cleanVideoId }
            throw e
        } catch (e: Exception) {
            deletedProfileVideoIdsFlow.update { it - cleanVideoId }
            handleMutationError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- 24-Hour Stories ---

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeActiveStories(viewerUid: String): Flow<List<StoryItem>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        val liveFlow = storiesLimitFlow.flatMapLatest { limit ->
            pollD1Flow(
                opPath = "/api/v1/stories",
                expectedUid = viewerUid,
                triggerFlow = storiesTrigger
            ) {
                d1Api.getStories().map { list ->
                    val now = System.currentTimeMillis()
                    val filtered = list
                        .filter { !it.isExpiredAt(now) }
                        .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    _hasMoreStories.value = filtered.size.toLong() >= limit && limit < MAX_STORY_PAGE_SIZE
                    filtered.take(limit.toInt())
                }
            }
        }
        return combine(
            liveFlow,
            refreshedStoriesFlow.onStart { emit(emptyList()) },
            deletedStoryIdsFlow
        ) { live, refreshed, deletedIds ->
            val now = System.currentTimeMillis()
            val base = if (refreshed.isNotEmpty()) {
                val merged = linkedMapOf<String, StoryItem>()
                live.forEach { if (it.id.isNotBlank()) merged[it.id] = it }
                refreshed.forEach { if (it.id.isNotBlank() && !merged.containsKey(it.id)) merged[it.id] = it }
                merged.values.filter { !it.isExpiredAt(now) }
                    .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            } else {
                live
            }
            if (deletedIds.isEmpty()) base else base.filter { it.id !in deletedIds }
        }
    }

    suspend fun fetchLatestActiveStories(viewerUid: String): Result<List<StoryItem>> {
        if (viewerUid.isBlank()) return Result.success(emptyList())
        return try {
            val allStories = d1Api.getStories().getOrThrow()
            val now = System.currentTimeMillis()
            val deleted = deletedStoryIdsFlow.value
            val limit = storiesLimitFlow.value
            val list = allStories
                .filter { !it.isExpiredAt(now) && it.id !in deleted }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            _hasMoreStories.value = list.size.toLong() >= limit && limit < MAX_STORY_PAGE_SIZE
            val page = list.take(limit.toInt())
            refreshedStoriesFlow.tryEmit(page)
            Result.success(page)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.LIST, "/api/v1/stories")
            Result.failure(e)
        }
    }

    suspend fun loadMoreActiveStories(viewerUid: String): Result<Unit> {
        if (viewerUid.isBlank() || !_hasMoreStories.value || _isLoadingMoreStories.value) return Result.success(Unit)
        _isLoadingMoreStories.value = true
        return try {
            storiesLimitFlow.update { (it + STORY_PAGE_SIZE).coerceAtMost(MAX_STORY_PAGE_SIZE) }
            fetchLatestActiveStories(viewerUid).map { }
        } finally {
            _isLoadingMoreStories.value = false
        }
    }

    suspend fun postPhotoStory(
        authorProfile: PublicProfile?,
        fallbackName: String?,
        photoDataUrl: String,
        caption: String,
        onProgress: (Float) -> Unit = {}
    ): Result<String> {
        val docPath = "/api/v1/stories"
        return try {
            val uid = requireUserId()
            val storyId = "story_${UUID.randomUUID()}"
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val ext = if (photoDataUrl.startsWith("data:image/webp", ignoreCase = true)) "webp" else "jpg"
                val resolvedPhoto = resolveImageToR2(
                    rawImage = photoDataUrl,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "stories", "$storyId.$ext"),
                    onProgress = { onProgress(it * 0.92f) }
                )
                val expiresMs = System.currentTimeMillis() + StoryItem.STORY_TTL_MS
                val payload = JSONObject()
                    .put("id", storyId)
                    .put("mediaType", "PHOTO")
                    .put("mediaUrl", resolvedPhoto.url)
                    .put("caption", caption.trim().take(300))
                    .put("durationMs", 0L)
                    .put("expiresAtMs", expiresMs)
                    .put("authorName", (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40))
                resolvedPhoto.storagePath?.let { payload.put("mediaStoragePath", it) }
                authorProfile?.activeProfilePhotoUrl()
                    ?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }
                    ?.let { payload.put("authorPhotoUrl", it.take(2048)) }

                val created = d1Api.createStory(payload).getOrThrow()
                onProgress(1f)
                storiesTrigger.update { it + 1 }
                Result.success(created?.id?.takeIf { it.isNotBlank() } ?: storyId)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "postPhotoStory timed out for $docPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "postPhotoStory failed for $docPath: $msg", e)
            handleMutationError(e, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        }
    }

    suspend fun postVideoStory(
        authorProfile: PublicProfile?,
        fallbackName: String?,
        prepared: PreparedVideoUpload,
        caption: String,
        onProgress: (Float) -> Unit = {}
    ): Result<String> {
        val docPath = "/api/v1/stories"
        return try {
            val uid = requireUserId()
            val storyId = "story_${UUID.randomUUID()}"
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val resolvedVideo = resolveVideoToR2(
                    prepared = prepared,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "stories", "$storyId.mp4"),
                    onProgress = { onProgress(it * 0.85f) }
                )
                val thumbRes = if (!resolvedVideo.thumbnailUrl.isNullOrBlank()) {
                    ResolvedImageUpload(url = resolvedVideo.thumbnailUrl, storagePath = null)
                } else {
                    resolveThumbnailToR2(
                        rawThumbnail = prepared.thumbnailDataUrl,
                        remotePath = CloudMediaStorageService.buildUserPath(uid, "stories", "${storyId}_thumb.jpg")
                    )
                }
                onProgress(0.94f)

                val expiresMs = System.currentTimeMillis() + StoryItem.STORY_TTL_MS
                val payload = JSONObject()
                    .put("id", storyId)
                    .put("mediaType", "VIDEO")
                    .put("mediaUrl", resolvedVideo.mediaUrl)
                    .put("caption", caption.trim().take(300))
                    .put("durationMs", prepared.durationSec.coerceAtLeast(1L) * 1000L)
                    .put("expiresAtMs", expiresMs)
                    .put("authorName", (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40))
                resolvedVideo.storagePath?.let { payload.put("mediaStoragePath", it) }
                thumbRes?.url?.takeIf { it.isNotBlank() }?.let { payload.put("thumbnailUrl", it) }
                authorProfile?.allProfilePhotos()?.firstOrNull()
                    ?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }
                    ?.let { payload.put("authorPhotoUrl", it.take(2048)) }

                val created = d1Api.createStory(payload).getOrThrow()
                onProgress(1f)
                storiesTrigger.update { it + 1 }
                Result.success(created?.id?.takeIf { it.isNotBlank() } ?: storyId)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "postVideoStory timed out for $docPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "postVideoStory failed for $docPath: $msg", e)
            handleMutationError(e, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            VideoClipHelper.cleanupPreparedUpload(prepared)
        }
    }

    suspend fun markStoryViewed(storyId: String): Result<Unit> {
        val cleanStoryId = storyId.trim()
        if (cleanStoryId.isBlank()) return Result.failure(IllegalArgumentException("Story ID is missing."))
        return try {
            requireUserId()
            d1Api.markStoryViewed(cleanStoryId).getOrThrow()
            storiesTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/stories/$cleanStoryId/view")
            Result.failure(e)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun toggleStoryLike(storyId: String, currentlyLiked: Boolean = false): Result<Unit> {
        val cleanStoryId = storyId.trim()
        if (cleanStoryId.isBlank()) return Result.failure(IllegalArgumentException("Story ID is missing."))
        return try {
            requireUserId()
            d1Api.toggleStoryLike(cleanStoryId).getOrThrow()
            storiesTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/stories/$cleanStoryId/like")
            Result.failure(e)
        }
    }

    fun observeStoryComments(storyId: String, viewerUid: String): Flow<List<StoryCommentRecord>> {
        if (storyId.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/stories/$storyId/comments",
            expectedUid = viewerUid,
            triggerFlow = commentsTrigger
        ) {
            d1Api.getStoryComments(storyId)
        }
    }

    suspend fun addStoryComment(storyId: String, text: String): Result<StoryCommentRecord?> {
        val cleanStoryId = storyId.trim()
        val cleanText = text.trim()
        if (cleanStoryId.isBlank() || cleanText.isBlank()) {
            return Result.failure(IllegalArgumentException("Story ID or comment text missing."))
        }
        return try {
            requireUserId()
            val created = d1Api.addStoryComment(cleanStoryId, cleanText).getOrThrow()
            commentsTrigger.update { it + 1 }
            storiesTrigger.update { it + 1 }
            Result.success(created)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.CREATE, "/api/v1/stories/$cleanStoryId/comments")
            Result.failure(e)
        }
    }

    suspend fun deleteStory(storyId: String): Result<Unit> {
        val cleanStoryId = storyId.trim()
        if (cleanStoryId.isBlank()) {
            return Result.failure(IllegalArgumentException("Story ID is missing."))
        }
        val docPath = "/api/v1/stories/$cleanStoryId"
        deletedStoryIdsFlow.update { it + cleanStoryId }
        return try {
            val uid = requireUserId()
            val target = d1Api.getStoriesArchive(uid).getOrNull()?.firstOrNull { it.id == cleanStoryId }
            val storagePaths = listOfNotNull(
                target?.mediaStoragePath?.trim()?.takeIf { it.isNotBlank() },
                target?.thumbnailStoragePath?.trim()?.takeIf { it.isNotBlank() }
            ).filter { KindredMediaConfig.isOwnedStoragePath(uid, it) }
            d1Api.deleteStory(cleanStoryId).getOrThrow()
            deleteStoragePathsBestEffort(storagePaths)
            storiesTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedStoryIdsFlow.update { it - cleanStoryId }
            throw e
        } catch (e: Exception) {
            deletedStoryIdsFlow.update { it - cleanStoryId }
            handleMutationError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun purgeExpiredStories(
        viewerUid: String,
        includeAllUsers: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Result<Int> {
        if (viewerUid.isBlank()) return Result.success(0)
        return try {
            val count = d1Api.purgeExpiredStories().getOrThrow()
            if (count > 0) {
                storiesTrigger.update { it + 1 }
            }
            Result.success(count)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, "/api/v1/stories/purge-expired")
            Result.failure(e)
        }
    }

    // --- Story Highlights & Story Archive ---

    fun observeUserStoriesArchive(userId: String): Flow<List<StoryItem>> {
        if (userId.isBlank()) return flowOf(emptyList())
        val viewerUid = currentUidOrNull() ?: return flowOf(emptyList())
        val liveFlow = pollD1Flow(
            opPath = "/api/v1/stories/archive/$userId",
            expectedUid = viewerUid,
            triggerFlow = storiesTrigger
        ) {
            d1Api.getStoriesArchive(userId).map { list ->
                list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
        return combine(liveFlow, deletedStoryIdsFlow) { stories, deletedIds ->
            if (deletedIds.isEmpty()) stories else stories.filter { it.id !in deletedIds }
        }
    }

    fun observeUserHighlights(userId: String): Flow<List<StoryHighlight>> {
        if (userId.isBlank()) return flowOf(emptyList())
        val viewerUid = currentUidOrNull() ?: return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/highlights/$userId",
            expectedUid = viewerUid,
            triggerFlow = highlightsTrigger
        ) {
            d1Api.getHighlights(userId).map { list ->
                list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    suspend fun createHighlight(
        title: String,
        coverUrl: String,
        storyItems: List<StoryItem>,
        onProgress: (Float) -> Unit = {}
    ): Result<String> {
        val docPath = "/api/v1/highlights"
        if (storyItems.isEmpty()) {
            return Result.failure(IllegalArgumentException("Select at least 1 story for this highlight"))
        }
        return try {
            val uid = requireUserId()
            val highlightId = "hl_${UUID.randomUUID()}"
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val safeTitle = title.trim().ifBlank { "Highlight" }.take(40)
                val resolvedCoverMeta = resolveThumbnailToR2(
                    rawThumbnail = coverUrl,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "highlights", "${highlightId}_cover.jpg")
                )
                var resolvedCover = resolvedCoverMeta?.url.orEmpty()
                var resolvedCoverPath = resolvedCoverMeta?.storagePath
                onProgress(0.25f)

                val limitedItems = storyItems.take(25)
                val itemsArray = JSONArray()
                for ((idx, s) in limitedItems.withIndex()) {
                    var safeMediaUrl = ""
                    var safeMediaPath = s.mediaStoragePath?.trim().orEmpty()
                    var safeThumbUrl = ""
                    var safeThumbPath = s.thumbnailStoragePath?.trim().orEmpty()

                    if (s.mediaType == "VIDEO") {
                        val thumbMeta = resolveThumbnailToR2(
                            rawThumbnail = s.thumbnailDataUrl,
                            remotePath = CloudMediaStorageService.buildUserPath(uid, "highlights", "${highlightId}_item_${idx}_thumb.jpg")
                        )
                        safeThumbUrl = thumbMeta?.url.orEmpty()
                        if (thumbMeta?.storagePath != null) safeThumbPath = thumbMeta.storagePath
                        val rawVideo = s.mediaDataUrl?.trim().orEmpty()
                        if (CloudMediaStorageService.isRemoteHttpUrl(rawVideo)) {
                            safeMediaUrl = rawVideo.take(2048)
                        }
                    } else {
                        val rawPhoto = (s.mediaDataUrl ?: s.thumbnailDataUrl)?.trim().orEmpty()
                        if (rawPhoto.isNotBlank()) {
                            val uploaded = resolveImageToR2(
                                rawImage = rawPhoto,
                                remotePath = CloudMediaStorageService.buildUserPath(uid, "highlights", "${highlightId}_item_$idx.jpg")
                            )
                            safeMediaUrl = uploaded.url
                            if (uploaded.storagePath != null) safeMediaPath = uploaded.storagePath
                        }
                    }

                    if (resolvedCover.isBlank()) {
                        resolvedCover = safeThumbUrl.ifBlank { safeMediaUrl }
                        if (resolvedCoverPath == null && safeThumbPath.isNotBlank()) {
                            resolvedCoverPath = safeThumbPath
                        } else if (resolvedCoverPath == null && safeMediaPath.isNotBlank() && s.mediaType != "VIDEO") {
                            resolvedCoverPath = safeMediaPath
                        }
                    }

                    val safeItemId = s.id.trim().ifBlank { "story_${idx}_${System.currentTimeMillis()}" }
                    val itemObj = JSONObject()
                        .put("id", safeItemId)
                        .put("userId", s.userId.ifBlank { uid })
                        .put("authorName", s.authorName.trim().ifBlank { "Kindred Member" }.take(40))
                        .put("mediaType", if (s.mediaType == "VIDEO") "VIDEO" else "PHOTO")
                        .put("mediaUrl", safeMediaUrl)
                        .put("thumbnailUrl", safeThumbUrl)
                        .put("caption", (s.caption ?: "").trim().take(300))
                        .put("durationMs", s.mediaDurationSec.coerceAtLeast(0L) * 1000L)
                        .put("expiresAtMs", s.expiresAtMs.coerceAtLeast(0L))
                    if (safeMediaPath.isNotBlank()) itemObj.put("mediaStoragePath", safeMediaPath)
                    if (safeThumbPath.isNotBlank()) itemObj.put("thumbnailStoragePath", safeThumbPath)
                    itemsArray.put(itemObj)

                    onProgress(0.25f + (0.65f * ((idx + 1f) / limitedItems.size.coerceAtLeast(1))))
                }

                val payload = JSONObject()
                    .put("id", highlightId)
                    .put("title", safeTitle)
                    .put("items", itemsArray)
                if (CloudMediaStorageService.isRemoteHttpUrl(resolvedCover)) {
                    payload.put("coverUrl", resolvedCover.take(2048))
                }
                resolvedCoverPath?.takeIf { KindredMediaConfig.isOwnedStoragePath(uid, it) }?.let {
                    payload.put("coverStoragePath", it)
                }

                val created = d1Api.createHighlight(payload).getOrThrow()
                onProgress(1f)
                highlightsTrigger.update { it + 1 }
                Result.success(created?.id?.takeIf { it.isNotBlank() } ?: highlightId)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e("KindredHighlights", "createHighlight timed out for $docPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e("KindredHighlights", "createHighlight failed for $docPath", t)
            handleMutationError(t, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(t.localizedMessage ?: "Failed to create highlight.", t))
        }
    }

    suspend fun deleteHighlight(highlightId: String): Result<Unit> {
        val docPath = "/api/v1/highlights/$highlightId"
        return try {
            val uid = requireUserId()
            val highlights = d1Api.getHighlights(uid).getOrElse { emptyList() }
            val target = highlights.firstOrNull { it.id == highlightId }
            val storagePaths = buildList {
                target?.coverStoragePath?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
                target?.storyItems?.forEach { item ->
                    item.mediaStoragePath?.trim()?.takeIf { it.contains("/highlights/") }?.let { add(it) }
                    item.thumbnailStoragePath?.trim()?.takeIf { it.contains("/highlights/") }?.let { add(it) }
                }
            }.filter { KindredMediaConfig.isOwnedStoragePath(uid, it) }.distinct()
            d1Api.deleteHighlight(highlightId).getOrThrow()
            deleteStoragePathsBestEffort(storagePaths)
            highlightsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Video Feed Posts (Reels) ---

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeVideoFeed(viewerUid: String): Flow<List<VideoPost>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        val liveFlow = videoFeedLimitFlow.flatMapLatest { limit ->
            pollD1Flow(
                opPath = "/api/v1/reels",
                expectedUid = viewerUid,
                triggerFlow = videoFeedTrigger
            ) {
                d1Api.getReels(limit = limit.toInt(), offset = 0).map { (list, hasMore) ->
                    _hasMoreVideoFeed.value = hasMore && limit < MAX_VIDEO_PAGE_SIZE
                    System.nanoTime() to list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
            }
        }
        return combine(
            liveFlow,
            refreshedVideoFeedFlow.onStart { emit(0L to emptyList()) },
            deletedVideoPostIdsFlow
        ) { (liveTs, live), (refreshedTs, refreshed), deletedIds ->
            val base = if (refreshed.isNotEmpty()) {
                val merged = linkedMapOf<String, VideoPost>()
                if (liveTs >= refreshedTs) {
                    refreshed.forEach { if (it.id.isNotBlank()) merged[it.id] = it }
                    live.forEach { if (it.id.isNotBlank()) merged[it.id] = it }
                } else {
                    live.forEach { if (it.id.isNotBlank()) merged[it.id] = it }
                    refreshed.forEach { if (it.id.isNotBlank()) merged[it.id] = it }
                }
                merged.values.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            } else {
                live
            }
            if (deletedIds.isEmpty()) base else base.filter { it.id !in deletedIds }
        }
    }

    suspend fun fetchLatestVideoFeed(viewerUid: String): Result<List<VideoPost>> {
        if (viewerUid.isBlank()) return Result.success(emptyList())
        val limit = videoFeedLimitFlow.value.toInt()
        return try {
            val (rawList, hasMore) = d1Api.getReels(limit = limit, offset = 0).getOrThrow()
            _hasMoreVideoFeed.value = hasMore && limit.toLong() < MAX_VIDEO_PAGE_SIZE
            val deleted = deletedVideoPostIdsFlow.value
            val list = rawList.filter { it.id !in deleted }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            refreshedVideoFeedFlow.tryEmit(System.nanoTime() to list)
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.LIST, "/api/v1/reels")
            Result.failure(e)
        }
    }

    suspend fun loadMoreVideoFeed(viewerUid: String): Result<Unit> {
        if (viewerUid.isBlank() || !_hasMoreVideoFeed.value || _isLoadingMoreVideoFeed.value) return Result.success(Unit)
        _isLoadingMoreVideoFeed.value = true
        return try {
            videoFeedLimitFlow.update { (it + VIDEO_PAGE_SIZE).coerceAtMost(MAX_VIDEO_PAGE_SIZE) }
            fetchLatestVideoFeed(viewerUid).map { }
        } finally {
            _isLoadingMoreVideoFeed.value = false
        }
    }

    suspend fun publishVideoPost(
        authorProfile: PublicProfile?,
        fallbackName: String?,
        caption: String,
        prepared: PreparedVideoUpload,
        onProgress: (Float) -> Unit = {}
    ): Result<String> {
        val docPath = "/api/v1/reels"
        return try {
            val uid = requireUserId()
            val reelId = "reel_${UUID.randomUUID()}"
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val resolvedVideo = resolveVideoToR2(
                    prepared = prepared,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "reels", "$reelId.mp4"),
                    onProgress = { onProgress(it * 0.88f) }
                )
                val thumbRes = if (!resolvedVideo.thumbnailUrl.isNullOrBlank()) {
                    ResolvedImageUpload(url = resolvedVideo.thumbnailUrl, storagePath = null)
                } else {
                    resolveThumbnailToR2(
                        rawThumbnail = prepared.thumbnailDataUrl,
                        remotePath = CloudMediaStorageService.buildUserPath(uid, "reels", "${reelId}_thumb.jpg")
                    )
                }
                onProgress(0.95f)

                val payload = JSONObject()
                    .put("id", reelId)
                    .put("videoUrl", resolvedVideo.mediaUrl)
                    .put("caption", caption.trim().take(300))
                    .put("durationMs", prepared.durationSec.coerceAtLeast(1L) * 1000L)
                    .put("authorName", (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40))
                resolvedVideo.storagePath?.let { payload.put("videoStoragePath", it) }
                thumbRes?.url?.takeIf { it.isNotBlank() }?.let { payload.put("thumbnailUrl", it) }

                val created = d1Api.createReel(payload).getOrThrow()
                onProgress(1f)
                videoFeedTrigger.update { it + 1 }
                Result.success(created?.id?.takeIf { it.isNotBlank() } ?: reelId)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "publishVideoPost timed out for $docPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "publishVideoPost failed for $docPath: $msg", e)
            handleMutationError(e, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            VideoClipHelper.cleanupPreparedUpload(prepared)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun toggleVideoPostLike(postId: String, currentlyLiked: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Reel ID is missing."))
        }
        return try {
            requireUserId()
            d1Api.toggleReelLike(cleanPostId).getOrThrow()
            videoFeedTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/reels/$cleanPostId/like")
            Result.failure(e)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun toggleVideoPostSave(postId: String, currentlySaved: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Reel ID is missing."))
        }
        return try {
            requireUserId()
            d1Api.toggleReelSave(cleanPostId).getOrThrow()
            videoFeedTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/reels/$cleanPostId/save")
            Result.failure(e)
        }
    }

    suspend fun deleteVideoPost(postId: String): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Reel ID is missing."))
        }
        val docPath = "/api/v1/reels/$cleanPostId"
        deletedVideoPostIdsFlow.update { it + cleanPostId }
        return try {
            val uid = requireUserId()
            val target = d1Api.getReels(limit = 50, userId = uid).getOrNull()?.first?.firstOrNull { it.id == cleanPostId }
            val storagePaths = listOfNotNull(
                target?.mediaStoragePath?.trim()?.takeIf { it.isNotBlank() },
                target?.thumbnailStoragePath?.trim()?.takeIf { it.isNotBlank() }
            ).filter { KindredMediaConfig.isOwnedStoragePath(uid, it) }
            d1Api.deleteReel(cleanPostId).getOrThrow()
            deleteStoragePathsBestEffort(storagePaths)
            videoFeedTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedVideoPostIdsFlow.update { it - cleanPostId }
            throw e
        } catch (e: Exception) {
            deletedVideoPostIdsFlow.update { it - cleanPostId }
            handleMutationError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Social Timeline Feed Posts & Comments ---

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeFeedPosts(viewerUid: String): Flow<List<FeedPost>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        val liveFlow = feedPostsLimitFlow.flatMapLatest { limit ->
            pollD1Flow(
                opPath = "/api/v1/posts",
                expectedUid = viewerUid,
                triggerFlow = feedPostsTrigger
            ) {
                d1Api.getFeedPosts(limit = limit.toInt(), offset = 0).map { (list, hasMore) ->
                    _hasMoreFeedPosts.value = hasMore && limit < MAX_FEED_PAGE_SIZE
                    System.nanoTime() to list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
            }
        }
        return combine(
            liveFlow,
            refreshedFeedPostsFlow.onStart { emit(0L to emptyList()) },
            deletedFeedPostIdsFlow
        ) { (liveTs, live), (refreshedTs, refreshed), deletedIds ->
            val base = if (refreshed.isNotEmpty()) {
                val merged = linkedMapOf<String, FeedPost>()
                if (liveTs >= refreshedTs) {
                    refreshed.forEach { item ->
                        val resolvedId = item.id.ifBlank { item.postId }
                        if (resolvedId.isNotBlank()) merged[resolvedId] = item
                    }
                    live.forEach { item ->
                        val resolvedId = item.id.ifBlank { item.postId }
                        if (resolvedId.isNotBlank()) merged[resolvedId] = item
                    }
                } else {
                    live.forEach { item ->
                        val resolvedId = item.id.ifBlank { item.postId }
                        if (resolvedId.isNotBlank()) merged[resolvedId] = item
                    }
                    refreshed.forEach { item ->
                        val resolvedId = item.id.ifBlank { item.postId }
                        if (resolvedId.isNotBlank()) merged[resolvedId] = item
                    }
                }
                merged.values.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            } else {
                live
            }
            if (deletedIds.isEmpty()) base else base.filter {
                val resolvedId = it.id.ifBlank { it.postId }
                resolvedId !in deletedIds
            }
        }
    }

    fun observeUserProfileFeedPosts(userId: String): Flow<List<FeedPost>> {
        val viewerUid = currentUidOrNull() ?: return flowOf(emptyList())
        if (userId.isBlank()) return flowOf(emptyList())
        val liveFlow = pollD1Flow(
            opPath = "/api/v1/posts?userId=$userId",
            expectedUid = viewerUid,
            triggerFlow = feedPostsTrigger
        ) {
            d1Api.getFeedPosts(limit = 100, offset = 0, userId = userId).map { (list, _) ->
                list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
        return combine(liveFlow, deletedFeedPostIdsFlow) { posts, deletedIds ->
            if (deletedIds.isEmpty()) posts
            else posts.filter { post ->
                val resolvedId = post.id.ifBlank { post.postId }
                resolvedId !in deletedIds
            }
        }
    }

    fun observeUserProfileVideoPosts(userId: String): Flow<List<VideoPost>> {
        val viewerUid = currentUidOrNull() ?: return flowOf(emptyList())
        if (userId.isBlank()) return flowOf(emptyList())
        val liveFlow = pollD1Flow(
            opPath = "/api/v1/reels?userId=$userId",
            expectedUid = viewerUid,
            triggerFlow = videoFeedTrigger
        ) {
            d1Api.getReels(limit = 100, offset = 0, userId = userId).map { (list, _) ->
                list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
        return combine(liveFlow, deletedVideoPostIdsFlow) { reels, deletedIds ->
            if (deletedIds.isEmpty()) reels else reels.filter { it.id !in deletedIds }
        }
    }

    suspend fun fetchLatestFeedPosts(viewerUid: String): Result<List<FeedPost>> {
        if (viewerUid.isBlank()) return Result.success(emptyList())
        val limit = feedPostsLimitFlow.value.toInt()
        return try {
            val (rawList, hasMore) = d1Api.getFeedPosts(limit = limit, offset = 0).getOrThrow()
            _hasMoreFeedPosts.value = hasMore && limit.toLong() < MAX_FEED_PAGE_SIZE
            val deleted = deletedFeedPostIdsFlow.value
            val list = rawList
                .filter {
                    val resolvedId = it.id.ifBlank { it.postId }
                    resolvedId !in deleted
                }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            refreshedFeedPostsFlow.tryEmit(System.nanoTime() to list)
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.LIST, "/api/v1/posts")
            Result.failure(e)
        }
    }

    fun submitExternalRefreshedFeedPosts(posts: List<FeedPost>) {
        if (posts.isNotEmpty()) {
            refreshedFeedPostsFlow.tryEmit(System.nanoTime() to posts)
        }
    }

    fun submitExternalRefreshedVideoFeed(posts: List<VideoPost>) {
        if (posts.isNotEmpty()) {
            refreshedVideoFeedFlow.tryEmit(System.nanoTime() to posts)
        }
    }

    suspend fun loadMoreFeedPosts(viewerUid: String): Result<Unit> {
        if (viewerUid.isBlank() || !_hasMoreFeedPosts.value || _isLoadingMoreFeedPosts.value) {
            return Result.success(Unit)
        }
        _isLoadingMoreFeedPosts.value = true
        return try {
            feedPostsLimitFlow.update { current ->
                (current + FEED_PAGE_SIZE).coerceAtMost(MAX_FEED_PAGE_SIZE)
            }
            fetchLatestFeedPosts(viewerUid).map { }
        } finally {
            _isLoadingMoreFeedPosts.value = false
        }
    }

    fun observePostComments(postId: String, viewerUid: String): Flow<List<FeedComment>> {
        if (postId.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/posts/$postId/comments",
            expectedUid = viewerUid,
            triggerFlow = commentsTrigger
        ) {
            d1Api.getFeedPostComments(postId).map { list ->
                list.sortedBy { it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    fun observeVideoPostComments(postId: String, viewerUid: String): Flow<List<FeedComment>> {
        if (postId.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/reels/$postId/comments",
            expectedUid = viewerUid,
            triggerFlow = commentsTrigger
        ) {
            d1Api.getReelComments(postId).map { list ->
                list.sortedBy { it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    suspend fun addVideoPostComment(
        postId: String,
        authorProfile: PublicProfile?,
        fallbackName: String?,
        text: String,
        replyToComment: FeedComment? = null
    ): Result<String> {
        val cleanText = text.trim().take(500)
        if (cleanText.isBlank()) {
            return Result.failure(IllegalArgumentException("Comment cannot be empty."))
        }
        val docPath = "/api/v1/reels/$postId/comments"
        return try {
            requireUserId()
            val commentId = "rcmt_${UUID.randomUUID()}"
            val payload = JSONObject()
                .put("id", commentId)
                .put("text", cleanText)
                .put("authorName", (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40))
            val parentId = replyToComment?.id?.trim().orEmpty()
            if (parentId.isNotBlank()) {
                payload.put("replyToCommentId", parentId)
                payload.put("replyToAuthorName", replyToComment?.authorName?.trim()?.ifBlank { "Member" }?.take(40) ?: "Member")
            }
            val created = d1Api.addReelComment(postId, payload).getOrThrow()
            commentsTrigger.update { it + 1 }
            videoFeedTrigger.update { it + 1 }
            Result.success(created?.id?.takeIf { it.isNotBlank() } ?: commentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteVideoPostComment(postId: String, commentId: String): Result<Unit> {
        val docPath = "/api/v1/reels/$postId/comments/$commentId"
        return try {
            requireUserId()
            d1Api.deleteReelComment(postId, commentId).getOrThrow()
            commentsTrigger.update { it + 1 }
            videoFeedTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun publishFeedPost(
        authorProfile: PublicProfile?,
        fallbackName: String?,
        caption: String,
        photoDataUrl: String? = null,
        photoUrls: List<String> = emptyList(),
        preparedVideo: PreparedVideoUpload? = null,
        onProgress: (Float) -> Unit = {}
    ): Result<String> {
        val cleanCaption = caption.trim().take(1000)
        val rawPhotos = buildList {
            val single = photoDataUrl?.trim().orEmpty()
            if (single.isNotBlank()) add(single)
            photoUrls.forEach { url ->
                val clean = url.trim()
                if (clean.isNotBlank()) add(clean)
            }
        }.distinct().take(6)

        if (cleanCaption.isBlank() && rawPhotos.isEmpty() && preparedVideo == null) {
            return Result.failure(IllegalArgumentException("Add text, photos, or a video to share a post."))
        }
        val docPath = "/api/v1/posts"
        return try {
            val uid = requireUserId()
            val postId = "post_${UUID.randomUUID()}"
            val mediaType = when {
                preparedVideo != null -> "VIDEO"
                rawPhotos.isNotEmpty() -> "PHOTO"
                else -> "TEXT"
            }

            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val payload = JSONObject()
                    .put("id", postId)
                    .put("mediaType", mediaType)
                    .put("caption", cleanCaption)
                    .put("authorName", (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40))

                authorProfile?.username?.takeIf { it.isNotBlank() }?.let { payload.put("authorUsername", it) }
                authorProfile?.allProfilePhotos()?.firstOrNull()
                    ?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }
                    ?.let { payload.put("authorPhotoUrl", it.take(2048)) }

                if (preparedVideo != null) {
                    val resolvedVideo = resolveVideoToR2(
                        prepared = preparedVideo,
                        remotePath = CloudMediaStorageService.buildUserPath(uid, "feed_posts", "$postId.mp4"),
                        onProgress = { onProgress(it * 0.88f) }
                    )
                    val thumbRes = if (!resolvedVideo.thumbnailUrl.isNullOrBlank()) {
                        ResolvedImageUpload(url = resolvedVideo.thumbnailUrl, storagePath = null)
                    } else {
                        resolveThumbnailToR2(
                            rawThumbnail = preparedVideo.thumbnailDataUrl,
                            remotePath = CloudMediaStorageService.buildUserPath(uid, "feed_posts", "${postId}_thumb.jpg")
                        )
                    }
                    onProgress(0.95f)
                    payload.put("mediaUrl", resolvedVideo.mediaUrl)
                    resolvedVideo.storagePath?.let { payload.put("mediaStoragePath", it) }
                    payload.put("durationMs", preparedVideo.durationSec.coerceAtLeast(1L) * 1000L)
                    thumbRes?.url?.takeIf { it.isNotBlank() }?.let { payload.put("thumbnailUrl", it) }
                } else if (rawPhotos.isNotEmpty()) {
                    val totalPhotos = rawPhotos.size.coerceAtLeast(1).toFloat()
                    val perPhotoProgress = FloatArray(rawPhotos.size)
                    val uploadedItems = coroutineScope {
                        rawPhotos.mapIndexed { idx, rawPhoto ->
                            async(Dispatchers.IO) {
                                resolveImageToR2(
                                    rawImage = rawPhoto,
                                    remotePath = CloudMediaStorageService.buildUserPath(uid, "feed_posts", "${postId}_$idx.jpg"),
                                    onProgress = { fraction ->
                                        perPhotoProgress[idx] = fraction
                                        onProgress((perPhotoProgress.sum() / totalPhotos * 0.94f).coerceIn(0f, 0.94f))
                                    }
                                )
                            }
                        }.awaitAll()
                    }
                    val uploadedUrls = uploadedItems.map { it.url }
                    val uploadedPaths = uploadedItems.mapNotNull { it.storagePath?.takeIf { p -> p.isNotBlank() } }
                    payload.put("mediaUrl", uploadedUrls.first())
                    payload.put("mediaUrls", JSONArray(uploadedUrls))
                    if (uploadedPaths.isNotEmpty()) {
                        payload.put("mediaStoragePath", uploadedPaths.first())
                        payload.put("mediaStoragePaths", JSONArray(uploadedPaths))
                    }
                }

                val created = d1Api.createFeedPost(payload).getOrThrow()
                onProgress(1f)
                feedPostsTrigger.update { it + 1 }
                Result.success(created?.id?.takeIf { it.isNotBlank() } ?: postId)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "publishFeedPost timed out for $docPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "publishFeedPost failed for $docPath: $msg", e)
            handleMutationError(e, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            VideoClipHelper.cleanupPreparedUpload(preparedVideo)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun toggleFeedPostLike(postId: String, currentlyLiked: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Post ID is missing."))
        }
        return try {
            requireUserId()
            d1Api.toggleFeedPostLike(cleanPostId).getOrThrow()
            feedPostsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/posts/$cleanPostId/like")
            Result.failure(e)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun toggleFeedPostSave(postId: String, currentlySaved: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Post ID is missing."))
        }
        return try {
            requireUserId()
            d1Api.toggleFeedPostSave(cleanPostId).getOrThrow()
            feedPostsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/posts/$cleanPostId/save")
            Result.failure(e)
        }
    }

    suspend fun addFeedPostComment(
        postId: String,
        authorProfile: PublicProfile?,
        fallbackName: String?,
        text: String,
        replyToComment: FeedComment? = null
    ): Result<String> {
        val cleanText = text.trim().take(500)
        if (cleanText.isBlank()) {
            return Result.failure(IllegalArgumentException("Comment cannot be empty."))
        }
        val docPath = "/api/v1/posts/$postId/comments"
        return try {
            requireUserId()
            val commentId = "cmt_${UUID.randomUUID()}"
            val payload = JSONObject()
                .put("id", commentId)
                .put("text", cleanText)
                .put("authorName", (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40))
            val parentId = replyToComment?.id?.trim().orEmpty()
            if (parentId.isNotBlank()) {
                payload.put("replyToCommentId", parentId)
                payload.put("replyToAuthorName", replyToComment?.authorName?.trim()?.ifBlank { "Member" }?.take(40) ?: "Member")
            }
            val created = d1Api.addFeedPostComment(postId, payload).getOrThrow()
            commentsTrigger.update { it + 1 }
            feedPostsTrigger.update { it + 1 }
            Result.success(created?.id?.takeIf { it.isNotBlank() } ?: commentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteFeedPostComment(postId: String, commentId: String): Result<Unit> {
        val docPath = "/api/v1/posts/$postId/comments/$commentId"
        return try {
            requireUserId()
            d1Api.deleteFeedPostComment(postId, commentId).getOrThrow()
            commentsTrigger.update { it + 1 }
            feedPostsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun toggleCommentLike(postId: String, commentId: String, currentlyLiked: Boolean): Result<Unit> {
        val cleanCommentId = commentId.trim()
        if (cleanCommentId.isBlank()) {
            return Result.failure(IllegalArgumentException("Comment ID is missing."))
        }
        return try {
            requireUserId()
            d1Api.toggleCommentLike(cleanCommentId).getOrThrow()
            commentsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/comments/$cleanCommentId/like")
            Result.failure(e)
        }
    }

    suspend fun toggleVideoCommentLike(postId: String, commentId: String, currentlyLiked: Boolean): Result<Unit> =
        toggleCommentLike(postId, commentId, currentlyLiked)

    suspend fun deleteFeedPost(postId: String): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Post ID is missing."))
        }
        val docPath = "/api/v1/posts/$cleanPostId"
        deletedFeedPostIdsFlow.update { it + cleanPostId }
        return try {
            val uid = requireUserId()
            val target = d1Api.getFeedPosts(limit = 50, userId = uid).getOrNull()?.first?.firstOrNull {
                it.id == cleanPostId || it.postId == cleanPostId
            }
            val storagePaths = buildList {
                target?.mediaStoragePath?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
                target?.thumbnailStoragePath?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
                target?.mediaStoragePaths?.forEach { p -> p.trim().takeIf { it.isNotBlank() }?.let { add(it) } }
            }.filter { KindredMediaConfig.isOwnedStoragePath(uid, it) }.distinct()
            d1Api.deleteFeedPost(cleanPostId).getOrThrow()
            deleteStoragePathsBestEffort(storagePaths)
            feedPostsTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedFeedPostIdsFlow.update { it - cleanPostId }
            throw e
        } catch (e: Exception) {
            deletedFeedPostIdsFlow.update { it - cleanPostId }
            handleMutationError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Admin Moderation ---

    fun observeAdminActivityLog(viewerUid: String, isAdmin: Boolean): Flow<List<AdminActivityLogRecord>> {
        if (!isAdmin || viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/admin/overview",
            expectedUid = viewerUid,
            triggerFlow = adminTrigger
        ) {
            d1Api.getAdminOverview().map { it.logs }
        }
    }

    suspend fun checkIsAdmin(email: String?): Boolean {
        val currentUser = auth.currentUser ?: return false
        if (
            email != null &&
            email.equals(KindredConstants.ADMIN_EMAIL, ignoreCase = true) &&
            currentUser.isEmailVerified
        ) {
            return true
        }
        return d1Api.getAdminOverview().isSuccess
    }

    fun observeAdminReports(viewerUid: String, isAdmin: Boolean): Flow<List<ReportRecord>> {
        if (!isAdmin || viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/admin/overview",
            expectedUid = viewerUid,
            triggerFlow = adminTrigger
        ) {
            d1Api.getAdminOverview().map { overview ->
                overview.reports.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    fun observeAllProfilesForAdmin(viewerUid: String, isAdmin: Boolean): Flow<List<PublicProfile>> {
        if (!isAdmin || viewerUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/admin/overview",
            expectedUid = viewerUid,
            triggerFlow = adminTrigger
        ) {
            d1Api.getAdminOverview().map { it.profiles }
        }
    }

    suspend fun updateReportStatus(reportId: String, status: String): Result<Unit> {
        val docPath = "/api/v1/admin/reports/$reportId"
        return try {
            requireUserId()
            d1Api.adminUpdateReportStatus(reportId, status).getOrThrow()
            adminTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun setUserSuspendedByAdmin(targetUserId: String, suspended: Boolean): Result<Unit> {
        val docPath = "/api/v1/admin/users/$targetUserId/suspend"
        return try {
            requireUserId()
            d1Api.adminSetUserSuspended(targetUserId, suspended).getOrThrow()
            adminTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    fun observeModerationNotices(userId: String): Flow<List<ModerationNoticeRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/moderation-notices",
            expectedUid = userId,
            triggerFlow = moderationTrigger
        ) {
            d1Api.getModerationNotices().map { list ->
                list.sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    fun observeDismissedActivityIds(userId: String): Flow<Set<String>> {
        if (userId.isBlank()) return flowOf(emptySet())
        return pollD1Flow(
            opPath = "/api/v1/activity/dismissed",
            expectedUid = userId,
            triggerFlow = dismissedActivityTrigger
        ) {
            d1Api.getDismissedActivities().map { it.toSet() }
        }
    }

    suspend fun dismissActivity(userId: String, activityId: String): Result<Unit> {
        val cleanUid = userId.trim()
        val cleanActivityId = activityId.trim()
        if (cleanUid.isBlank() || cleanActivityId.isBlank()) {
            return Result.success(Unit)
        }
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot dismiss another user's activity."))
            }
            d1Api.dismissActivities(listOf(cleanActivityId)).getOrThrow()
            dismissedActivityTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.CREATE, "/api/v1/activity/dismiss")
            Result.failure(e)
        }
    }

    suspend fun dismissAllActivities(userId: String, activityIds: List<String>): Result<Unit> {
        val cleanUid = userId.trim()
        val ids = activityIds.map { it.trim() }
            .filter { it.isNotBlank() && !it.contains('/') && it.length <= 200 }
            .distinct()
        if (cleanUid.isBlank() || ids.isEmpty()) return Result.success(Unit)
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot dismiss another user's activity."))
            }
            d1Api.dismissActivities(ids).getOrThrow()
            dismissedActivityTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.CREATE, "/api/v1/activity/dismiss")
            Result.failure(e)
        }
    }

    suspend fun markModerationNoticeRead(userId: String, noticeId: String): Result<Unit> {
        val cleanUid = userId.trim()
        val cleanNoticeId = noticeId.trim()
        if (cleanUid.isBlank() || cleanNoticeId.isBlank()) {
            return Result.success(Unit)
        }
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot mark another user's notice read."))
            }
            d1Api.markModerationNoticesRead(cleanNoticeId).getOrThrow()
            moderationTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/moderation-notices/read")
            Result.failure(e)
        }
    }

    suspend fun markAllModerationNoticesRead(userId: String, noticeIds: List<String>): Result<Unit> {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank() || noticeIds.isEmpty()) return Result.success(Unit)
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot update another user's notices."))
            }
            d1Api.markModerationNoticesRead(notificationIdOrNull = null).getOrThrow()
            moderationTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/moderation-notices/read")
            Result.failure(e)
        }
    }

    private suspend fun KindredD1ApiClient.markModerationNoticesRead(notificationIdOrNull: String?): Result<Unit> =
        markModerationNoticesRead(noticeId = notificationIdOrNull)

    suspend fun moderatorDeleteFeedPost(
        post: FeedPost,
        reason: String,
        details: String = "",
        relatedReportId: String? = null
    ): Result<Unit> {
        val cleanPostId = post.id.ifBlank { post.postId }.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Post ID is missing."))
        }
        val cleanReason = reason.trim()
        if (cleanReason.length < 2) {
            return Result.failure(IllegalArgumentException("Please provide a guideline violation reason."))
        }
        deletedFeedPostIdsFlow.update { it + cleanPostId }
        return try {
            requireUserId()
            d1Api.adminModerateDelete(
                contentType = "POST",
                contentId = cleanPostId,
                targetUid = post.userId.ifBlank { post.authorId },
                reason = cleanReason,
                details = details.trim(),
                contentPreview = post.caption.trim(),
                relatedReportId = relatedReportId
            ).getOrThrow()
            feedPostsTrigger.update { it + 1 }
            adminTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedFeedPostIdsFlow.update { it - cleanPostId }
            throw e
        } catch (e: Exception) {
            deletedFeedPostIdsFlow.update { it - cleanPostId }
            handleMutationError(e, OperationType.DELETE, "/api/v1/admin/moderate-delete")
            Result.failure(e)
        }
    }

    suspend fun moderatorDeleteVideoPost(
        reel: VideoPost,
        reason: String,
        details: String = "",
        relatedReportId: String? = null
    ): Result<Unit> {
        val cleanPostId = reel.id.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Reel ID is missing."))
        }
        val cleanReason = reason.trim()
        if (cleanReason.length < 2) {
            return Result.failure(IllegalArgumentException("Please provide a guideline violation reason."))
        }
        deletedVideoPostIdsFlow.update { it + cleanPostId }
        return try {
            requireUserId()
            d1Api.adminModerateDelete(
                contentType = "REEL",
                contentId = cleanPostId,
                targetUid = reel.userId,
                reason = cleanReason,
                details = details.trim(),
                contentPreview = reel.caption.trim(),
                relatedReportId = relatedReportId
            ).getOrThrow()
            videoFeedTrigger.update { it + 1 }
            adminTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedVideoPostIdsFlow.update { it - cleanPostId }
            throw e
        } catch (e: Exception) {
            deletedVideoPostIdsFlow.update { it - cleanPostId }
            handleMutationError(e, OperationType.DELETE, "/api/v1/admin/moderate-delete")
            Result.failure(e)
        }
    }

    suspend fun moderatorDeleteStory(
        story: StoryItem,
        reason: String,
        details: String = ""
    ): Result<Unit> {
        val cleanStoryId = story.id.trim()
        if (cleanStoryId.isBlank()) {
            return Result.failure(IllegalArgumentException("Story ID is missing."))
        }
        val cleanReason = reason.trim()
        if (cleanReason.length < 2) {
            return Result.failure(IllegalArgumentException("Please provide a guideline violation reason."))
        }
        deletedStoryIdsFlow.update { it + cleanStoryId }
        return try {
            requireUserId()
            d1Api.adminModerateDelete(
                contentType = "STORY",
                contentId = cleanStoryId,
                targetUid = story.userId,
                reason = cleanReason,
                details = details.trim(),
                contentPreview = story.caption.orEmpty().trim()
            ).getOrThrow()
            storiesTrigger.update { it + 1 }
            adminTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedStoryIdsFlow.update { it - cleanStoryId }
            throw e
        } catch (e: Exception) {
            deletedStoryIdsFlow.update { it - cleanStoryId }
            handleMutationError(e, OperationType.DELETE, "/api/v1/admin/moderate-delete")
            Result.failure(e)
        }
    }

    // --- Profile Verification (Phone + Selfie + Admin Review; Play Billing removed) ---

    fun observeMyVerification(userId: String): Flow<ProfileVerificationRecord?> {
        if (userId.isBlank()) return flowOf(null)
        return pollD1Flow(
            opPath = "/api/v1/verification/me",
            expectedUid = userId,
            triggerFlow = verificationTrigger
        ) {
            d1Api.getMyVerification()
        }
    }

    fun observeAllVerificationsForAdmin(expectedUid: String, isAdmin: Boolean): Flow<List<ProfileVerificationRecord>> {
        if (!isAdmin || expectedUid.isBlank()) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/admin/overview",
            expectedUid = expectedUid,
            triggerFlow = adminTrigger
        ) {
            d1Api.getAdminOverview().map { overview ->
                overview.verifications
                    .filter { it.userId.isNotBlank() }
                    .sortedByDescending { it.updatedAt ?: Timestamp(0, 0) }
            }
        }
    }

    suspend fun savePhoneVerification(userId: String, phoneMasked: String): Result<Unit> {
        val cleanUid = userId.trim()
        val cleanMasked = phoneMasked.trim().take(32)
        if (cleanUid.isBlank()) return Result.failure(IllegalArgumentException("User ID missing."))
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot modify another user's verification."))
            }
            d1Api.savePhoneVerification(cleanMasked).getOrThrow()
            verificationTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/verification/phone")
            Result.failure(e)
        }
    }

    suspend fun uploadAndSaveSelfieVerification(
        userId: String,
        rawSelfieDataUrl: String,
        onProgress: (Float) -> Unit = {}
    ): Result<String> {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank()) return Result.failure(IllegalArgumentException("User ID missing."))
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot modify another user's verification."))
            }
            val ts = System.currentTimeMillis()
            val resolved = resolveImageToR2(
                rawImage = rawSelfieDataUrl,
                remotePath = "users/$uid/verification/selfie_$ts.jpg",
                onProgress = onProgress
            )
            val storagePath = resolved.storagePath.orEmpty()
            d1Api.saveSelfieVerification(resolved.url, storagePath).getOrThrow()
            verificationTrigger.update { it + 1 }
            Result.success(resolved.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/verification/selfie")
            Result.failure(e)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun activateBlueTickSubscription(
        userId: String,
        plan: BlueTickPlan,
        priceDisplay: String = "",
        purchaseToken: String = "",
        orderId: String = ""
    ): Result<Unit> {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank()) return Result.failure(IllegalArgumentException("User ID missing."))
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot submit verification for another user."))
            }
            d1Api.submitVerification(
                planId = plan.planId,
                planTitle = plan.title.take(60),
                tier = plan.tier
            ).getOrThrow()
            verificationTrigger.update { it + 1 }
            adminTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.WRITE, "/api/v1/verification/submit")
            Result.failure(e)
        }
    }

    suspend fun adminSetUserVerification(
        targetUserId: String,
        verified: Boolean,
        tier: String = BlueTickPlan.MONTHLY_BLUE.tier
    ): Result<Unit> {
        val cleanTargetUid = targetUserId.trim()
        if (cleanTargetUid.isBlank()) return Result.failure(IllegalArgumentException("Target user ID missing."))
        return try {
            val adminUid = requireUserId()
            if (cleanTargetUid == adminUid) {
                return Result.failure(
                    IllegalStateException("Admins cannot self-approve their own Blue Tick via admin override; complete verification steps normally.")
                )
            }
            val resolvedTier = if (verified) BlueTickPlan.fromTier(tier).tier else ""
            d1Api.adminSetUserVerification(cleanTargetUid, verified, resolvedTier).getOrThrow()
            adminTrigger.update { it + 1 }
            verificationTrigger.update { it + 1 }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.UPDATE, "/api/v1/admin/users/$cleanTargetUid/verification")
            Result.failure(e)
        }
    }

    // --- Coins & Gifting ---

    suspend fun getCoinWallet(): Result<CoinWalletRecord> = d1Api.getCoinWallet()

    suspend fun getCoinTransactions(): Result<List<CoinTransactionRecord>> = d1Api.getCoinTransactions()

    suspend fun getGifts(): Result<List<GiftRecord>> = d1Api.getGifts()

    suspend fun sendGift(
        recipientUid: String,
        giftCode: String,
        giftName: String,
        coinCost: Long,
        contextType: String = "PROFILE",
        contextId: String = "",
        message: String = ""
    ): Result<CoinWalletRecord> =
        d1Api.sendGift(recipientUid, giftCode, giftName, coinCost, contextType, contextId, message)

    // --- Delete Account & Personal Data ---

    suspend fun deleteAccountAndData(): Result<Unit> {
        return try {
            val currentUser = auth.currentUser
                ?: return Result.failure(IllegalStateException("No signed-in account found."))
            val uid = currentUser.uid

            val ownedStoragePaths = linkedSetOf<String>()
            runCatching {
                d1Api.getMyProfileAndPreferences().getOrNull()?.first?.photoStoragePaths?.forEach {
                    if (it.isNotBlank()) ownedStoragePaths += it
                }
                d1Api.getFeedPosts(limit = 100, userId = uid).getOrNull()?.first?.forEach { post ->
                    post.mediaStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                    post.thumbnailStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                    post.mediaStoragePaths.forEach { if (it.isNotBlank()) ownedStoragePaths += it }
                }
                d1Api.getReels(limit = 100, userId = uid).getOrNull()?.first?.forEach { reel ->
                    reel.mediaStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                    reel.thumbnailStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                }
                d1Api.getProfileVideos(uid).getOrNull()?.forEach { vid ->
                    vid.mediaStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                    vid.thumbnailStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                }
                d1Api.getStoriesArchive(uid).getOrNull()?.forEach { st ->
                    st.mediaStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                    st.thumbnailStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                }
                d1Api.getHighlights(uid).getOrNull()?.forEach { hl ->
                    hl.coverStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                    hl.storyItems.forEach { item ->
                        item.mediaStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                        item.thumbnailStoragePath?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                    }
                }
                d1Api.getMyVerification().getOrNull()?.selfieStoragePath?.takeIf { it.isNotBlank() }?.let {
                    ownedStoragePaths += it
                }
            }

            d1Api.deleteAccountD1Data().getOrThrow()

            val ownedPathsToDelete = ownedStoragePaths.filter {
                KindredMediaConfig.isOwnedStoragePath(uid, it)
            }
            deleteStoragePathsBestEffort(ownedPathsToDelete, timeoutMs = 10_000L)

            currentUser.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleMutationError(e, OperationType.DELETE, "/api/v1/account")
            Result.failure(e)
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 10_000L
        private const val PRESENCE_POLL_INTERVAL_MS = 12_000L
        private const val FEED_PAGE_SIZE = 15L
        private const val MAX_FEED_PAGE_SIZE = 150L
        private const val STORY_PAGE_SIZE = 20L
        private const val MAX_STORY_PAGE_SIZE = 150L
        private const val VIDEO_PAGE_SIZE = 15L
        private const val MAX_VIDEO_PAGE_SIZE = 150L
    }
}

package com.example.data

import android.content.Context
import android.util.Log
import com.example.model.AdminActivityLogRecord
import com.example.model.BlueTickPlan
import com.example.model.FavoriteRecord
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.FollowRecord
import com.example.model.FriendRequestRecord
import com.example.model.FriendshipRecord
import com.example.model.KindredConstants
import com.example.model.MediaChunkRecord
import com.example.model.ModerationNoticeRecord
import com.example.model.ProfileLikeRecord
import com.example.model.ProfileVerificationRecord
import com.example.model.ProfileVideoItem
import com.example.model.ProfileViewRecord
import com.example.model.PublicProfile
import com.example.model.ReportRecord
import com.example.model.StoryHighlight
import com.example.model.StoryItem
import com.example.model.SwipeRecord
import com.example.model.UserPresence
import com.example.model.VideoPost
import com.example.util.MediaImageHelper
import com.example.util.PreparedVideoUpload
import com.example.util.VideoClipHelper
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/**
 * Modular repository handling Friendships, Profile Views, Likes, Favorites,
 * Profile Videos, 24h Stories, Video Feed, Cloud Storage Media Sync,
 * All Presence Listing, Admin Moderation, and Full Account Deletion.
 */
class SocialAndMediaRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
    private val cloudStorage: CloudMediaStorageService = CloudMediaStorageService(authProvider = { auth })
) {
    private val refreshedFeedPostsFlow = MutableSharedFlow<Pair<Long, List<FeedPost>>>(replay = 1, extraBufferCapacity = 16)
    private val refreshedStoriesFlow = MutableSharedFlow<List<StoryItem>>(replay = 1, extraBufferCapacity = 16)
    private val refreshedVideoFeedFlow = MutableSharedFlow<Pair<Long, List<VideoPost>>>(replay = 1, extraBufferCapacity = 16)

    private val feedPostsLimitFlow = MutableStateFlow(FEED_PAGE_SIZE)
    private val _hasMoreFeedPosts = MutableStateFlow(false)
    val hasMoreFeedPosts: StateFlow<Boolean> = _hasMoreFeedPosts.asStateFlow()
    private val _isLoadingMoreFeedPosts = MutableStateFlow(false)
    val isLoadingMoreFeedPosts: StateFlow<Boolean> = _isLoadingMoreFeedPosts.asStateFlow()

    private var storiesCursor: DocumentSnapshot? = null
    private var videoFeedCursor: DocumentSnapshot? = null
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

    private fun DocumentSnapshot.extractOwnedStoragePaths(): List<String> = buildList {
        getString("mediaStoragePath")?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
        getString("thumbnailStoragePath")?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
        (get("mediaStoragePaths") as? List<*>)?.forEach { item ->
            (item as? String)?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }.distinct()

    private suspend fun deleteSubcollectionDocsBestEffort(
        collection: CollectionReference,
        timeoutMs: Long = 2_500L
    ) {
        runCatching {
            withTimeoutOrNull(timeoutMs) {
                val snap = runCatching { collection.get(Source.SERVER).await() }
                    .getOrElse { collection.get(Source.DEFAULT).await() }
                if (!snap.isEmpty) {
                    snap.documents.chunked(400).forEach { chunk ->
                        val batch = db.batch()
                        chunk.forEach { batch.delete(it.reference) }
                        batch.commit().await()
                    }
                }
            }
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

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before accessing Firestore.")
    }

    private fun handleStreamError(error: Throwable, op: OperationType, path: String, expectedUid: String): Nothing {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == expectedUid) {
            handleFirestoreError(exceptionToLog, op, path)
        }
        throw error
    }

    // --- Chunked Video Upload & Reassembly ---

    suspend fun uploadChunksToSubcollection(
        parentCollection: CollectionReference,
        ownerUid: String,
        participantUids: List<String>? = null,
        chunks: List<String>
    ) = coroutineScope {
        if (chunks.isEmpty()) return@coroutineScope
        // Parallelize writes across concurrent batches for rapid multi-chunk video upload
        val batchSize = 6
        val batches = chunks.chunked(batchSize)
        batches.mapIndexed { batchIdx, chunkSubList ->
            async(Dispatchers.IO) {
                val batch = db.batch()
                val startSeq = batchIdx * batchSize
                chunkSubList.forEachIndexed { offset, chunkData ->
                    val seq = startSeq + offset
                    val chunkRef = parentCollection.document(seq.toString())
                    val map = mutableMapOf<String, Any>(
                        "ownerUid" to ownerUid,
                        "seq" to seq.toLong(),
                        "dataBase64" to chunkData,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                    if (participantUids != null && participantUids.size == 2) {
                        map["participantUids"] = participantUids.sorted()
                    }
                    batch.set(chunkRef, map)
                }
                batch.commit().await()
            }
        }.awaitAll()
    }

    suspend fun resolveVideoToFile(
        context: Context,
        cacheKey: String,
        inlineDataUrl: String?,
        chunkCount: Long,
        chunksCollection: CollectionReference,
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
        if (rawUrl.isNotBlank()) {
            return@runCatching VideoClipHelper.materializeVideoFile(context, cacheKey, rawUrl)
                ?: throw IllegalStateException("Could not decode inline video data.")
        }
        if (chunkCount <= 0L) {
            throw IllegalStateException("Video source is unavailable.")
        }
        val snap = chunksCollection.get().await()
        val ordered = snap.toObjectsSafe<MediaChunkRecord>()
            .sortedBy { it.seq }
            .map { it.dataBase64 }
            .filter { it.isNotBlank() }
        VideoClipHelper.reassembleChunksToFile(context, cacheKey, ordered)
            ?: throw IllegalStateException("Failed to assemble video chunks from Firestore.")
    }

    private fun DocumentSnapshot.toStoryItemSafe(): StoryItem? {
        return runCatching {
            toObject(StoryItem::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.copy(id = id)
        }.onFailure { err ->
            Log.e("KindredStories", "Skipping malformed story document $id", err)
        }.getOrNull()
    }

    private fun DocumentSnapshot.toStoryHighlightSafe(): StoryHighlight? {
        return runCatching {
            toObject(StoryHighlight::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.copy(id = id)
        }.onFailure { err ->
            Log.e("KindredHighlights", "Skipping malformed highlight document $id", err)
        }.getOrNull()
    }

    private fun DocumentSnapshot.toFeedPostSafe(): FeedPost? {
        return runCatching {
            val direct = toObject(FeedPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            if (direct != null) {
                val resolvedUserId = if (direct.userId.isNotBlank()) direct.userId else (data?.get("authorId") as? String).orEmpty()
                direct.copy(id = id, postId = id, userId = resolvedUserId)
            } else null
        }.recoverCatching {
            val d = data ?: return null
                val resolvedId = id
            val userId = (d["userId"] as? String) ?: (d["authorId"] as? String) ?: ""
            val authorName = (d["authorName"] as? String) ?: "Kindred Member"
            val authorPhoto = d["authorPhoto"] as? String
            val authorCountry = d["authorCountry"] as? String
            val authorCity = d["authorCity"] as? String
            val caption = (d["caption"] as? String) ?: ""
            val mediaType = (d["mediaType"] as? String) ?: "NONE"
            val mediaDataUrl = d["mediaDataUrl"] as? String
            val mediaStoragePath = d["mediaStoragePath"] as? String
            val mediaUrl = d["mediaUrl"] as? String
            val rawMediaUrls = d["mediaUrls"] as? List<*>
            val mediaUrls = rawMediaUrls?.mapNotNull { it as? String } ?: emptyList()
            val rawMediaStoragePaths = d["mediaStoragePaths"] as? List<*>
            val mediaStoragePaths = rawMediaStoragePaths?.mapNotNull { it as? String } ?: emptyList()
            val thumbnailDataUrl = d["thumbnailDataUrl"] as? String
            val thumbnailStoragePath = d["thumbnailStoragePath"] as? String
            val mediaMimeType = d["mediaMimeType"] as? String
            val mediaDurationSec = (d["mediaDurationSec"] as? Number)?.toLong() ?: 0L
            val mediaByteSize = (d["mediaByteSize"] as? Number)?.toLong() ?: 0L
            val chunkCount = (d["chunkCount"] as? Number)?.toLong() ?: 0L
            val rawLiked = d["likedByUids"] as? List<*>
            val likedByUids = rawLiked?.mapNotNull { it as? String } ?: emptyList()
            val rawSaved = d["savedByUids"] as? List<*>
            val savedByUids = rawSaved?.mapNotNull { it as? String } ?: emptyList()
            val commentCount = (d["commentCount"] as? Number)?.toLong()
                ?: (d["commentsCount"] as? Number)?.toLong() ?: 0L
            val createdAt = d["createdAt"] as? Timestamp
            FeedPost(
                id = resolvedId,
                postId = resolvedId,
                userId = userId,
                authorId = userId,
                authorName = authorName,
                authorPhoto = authorPhoto,
                authorCountry = authorCountry,
                authorCity = authorCity,
                caption = caption,
                mediaType = mediaType,
                mediaDataUrl = mediaDataUrl,
                mediaStoragePath = mediaStoragePath,
                mediaUrl = mediaUrl,
                mediaUrls = mediaUrls,
                mediaStoragePaths = mediaStoragePaths,
                thumbnailDataUrl = thumbnailDataUrl,
                thumbnailStoragePath = thumbnailStoragePath,
                mediaMimeType = mediaMimeType,
                mediaDurationSec = mediaDurationSec,
                mediaByteSize = mediaByteSize,
                chunkCount = chunkCount,
                likedByUids = likedByUids,
                savedByUids = savedByUids,
                commentCount = commentCount,
                createdAt = createdAt
            )
        }.onFailure { err ->
            Log.e("KindredFeedPosts", "Skipping malformed feed post document $id", err)
        }.getOrNull()
    }

    private fun DocumentSnapshot.toVideoPostSafe(): VideoPost? {
        return runCatching {
            val direct = toObject(VideoPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            if (direct != null) {
                val resolvedUserId = if (direct.userId.isNotBlank()) direct.userId else (data?.get("authorId") as? String).orEmpty()
                direct.copy(id = id, userId = resolvedUserId)
            } else null
        }.recoverCatching {
            val d = data ?: return null
            val resolvedId = id
            val userId = (d["userId"] as? String) ?: (d["authorId"] as? String) ?: ""
            val authorName = (d["authorName"] as? String) ?: "Kindred Member"
            val authorPhoto = d["authorPhoto"] as? String
            val authorCountry = d["authorCountry"] as? String
            val caption = (d["caption"] as? String) ?: ""
            val mediaDataUrl = d["mediaDataUrl"] as? String
            val mediaStoragePath = d["mediaStoragePath"] as? String
            val thumbnailDataUrl = d["thumbnailDataUrl"] as? String
            val thumbnailStoragePath = d["thumbnailStoragePath"] as? String
            val mediaMimeType = d["mediaMimeType"] as? String
            val mediaDurationSec = (d["mediaDurationSec"] as? Number)?.toLong() ?: 0L
            val mediaByteSize = (d["mediaByteSize"] as? Number)?.toLong() ?: 0L
            val chunkCount = (d["chunkCount"] as? Number)?.toLong() ?: 0L
            val rawLiked = d["likedByUids"] as? List<*>
            val likedByUids = rawLiked?.mapNotNull { it as? String } ?: emptyList()
            val rawSaved = d["savedByUids"] as? List<*>
            val savedByUids = rawSaved?.mapNotNull { it as? String } ?: emptyList()
            val commentCount = (d["commentCount"] as? Number)?.toLong() ?: 0L
            val createdAt = d["createdAt"] as? Timestamp
            VideoPost(
                id = resolvedId,
                userId = userId,
                authorName = authorName,
                authorPhoto = authorPhoto,
                authorCountry = authorCountry,
                caption = caption,
                mediaDataUrl = mediaDataUrl,
                mediaStoragePath = mediaStoragePath,
                thumbnailDataUrl = thumbnailDataUrl,
                thumbnailStoragePath = thumbnailStoragePath,
                mediaMimeType = mediaMimeType,
                mediaDurationSec = mediaDurationSec,
                mediaByteSize = mediaByteSize,
                chunkCount = chunkCount,
                likedByUids = likedByUids,
                savedByUids = savedByUids,
                commentCount = commentCount,
                createdAt = createdAt
            )
        }.onFailure { err ->
            Log.e("KindredVideoPosts", "Skipping malformed video post document $id", err)
        }.getOrNull()
    }

    private data class ResolvedImageUpload(
        val url: String,
        val storagePath: String? = null
    )

    private data class ResolvedVideoUpload(
        val inlineMediaUrl: String? = null,
        val storagePath: String? = null,
        val thumbnailUrl: String? = null,
        val chunks: List<String> = emptyList()
    )

    private suspend fun resolveImageForFirestoreOrCloud(
        rawImage: String,
        remotePath: String,
        maxDim: Int = 1080,
        maxRawBytes: Int = 580_000,
        maxDataUrlChars: Int = CloudMediaStorageService.MAX_INLINE_FIRESTORE_MEDIA_CHARS,
        onProgress: (Float) -> Unit = {}
    ): ResolvedImageUpload {
        val clean = rawImage.trim()
        if (CloudMediaStorageService.isRemoteHttpUrl(clean)) {
            onProgress(1f)
            return ResolvedImageUpload(url = clean.take(2048), storagePath = null)
        }
        val uploaded = cloudStorage.ensureRemoteMediaUrlWithMeta(
            rawDataUrlOrRemoteUrl = clean,
            remotePath = remotePath,
            defaultContentType = "image/jpeg",
            onProgress = onProgress
        )
        return uploaded.fold(
            onSuccess = { meta ->
                if (!CloudMediaStorageService.isRemoteHttpUrl(meta.downloadUrl)) {
                    throw IllegalStateException("Cloud Storage returned an invalid download URL.")
                }
                ResolvedImageUpload(
                    url = meta.downloadUrl.take(2048),
                    storagePath = meta.storagePath.takeIf { KindredMediaConfig.isValidStoragePath(it) }
                )
            },
            onFailure = { err ->
                if (CloudMediaStorageService.isStorageUnavailableError(err)) {
                    Log.w(
                        CloudMediaStorageService.TAG,
                        "Storage unavailable for $remotePath; falling back to inline Firestore image",
                        err
                    )
                    val compacted = MediaImageHelper.compactImageDataUrl(
                        rawUrl = clean,
                        maxDim = maxDim,
                        maxRawBytes = maxRawBytes,
                        maxDataUrlChars = maxDataUrlChars
                    ) ?: throw IllegalStateException("Photo exceeds Firestore fallback limit or could not be encoded.", err)
                    ResolvedImageUpload(url = compacted, storagePath = null)
                } else {
                    throw err
                }
            }
        )
    }

    private suspend fun resolveVideoForFirestoreOrCloud(
        prepared: PreparedVideoUpload,
        remotePath: String,
        onProgress: (Float) -> Unit = {}
    ): ResolvedVideoUpload {
        val uploaded = cloudStorage.uploadFileWithMeta(
            file = prepared.localCachedFile,
            remotePath = remotePath,
            contentType = prepared.mimeType,
            onProgress = onProgress
        )
        return uploaded.fold(
            onSuccess = { meta ->
                ResolvedVideoUpload(
                    inlineMediaUrl = meta.downloadUrl,
                    storagePath = meta.storagePath.takeIf { KindredMediaConfig.isValidStoragePath(it) },
                    thumbnailUrl = meta.thumbnailUrl?.takeIf { it.isNotBlank() }
                )
            },
            onFailure = { err ->
                // Never store video as base64 chunks in Firestore: it burns read/write quota.
                throw err
            }
        )
    }

    private suspend fun resolveThumbnailForFirestoreOrCloud(
        rawThumbnail: String?,
        remotePath: String
    ): ResolvedImageUpload? {
        val clean = rawThumbnail?.trim().orEmpty()
        if (clean.isBlank()) return null
        if (CloudMediaStorageService.isRemoteHttpUrl(clean)) {
            return ResolvedImageUpload(url = clean.take(2048), storagePath = null)
        }
        val uploaded = cloudStorage.ensureRemoteMediaUrlWithMeta(
            rawDataUrlOrRemoteUrl = clean,
            remotePath = remotePath,
            defaultContentType = "image/jpeg"
        )
        return uploaded.fold(
            onSuccess = { meta ->
                ResolvedImageUpload(
                    url = meta.downloadUrl.take(2048),
                    storagePath = meta.storagePath.takeIf { KindredMediaConfig.isValidStoragePath(it) }
                )
            },
            onFailure = { err ->
                if (!CloudMediaStorageService.isStorageUnavailableError(err)) {
                    throw err
                }
                Log.w(
                    CloudMediaStorageService.TAG,
                    "Storage unavailable for thumbnail $remotePath; falling back to compact inline thumbnail",
                    err
                )
                MediaImageHelper.compactImageDataUrl(clean, maxDim = 480, maxRawBytes = 40_000)
                    ?.takeIf { it.isNotBlank() && it.length <= 180_000 }
                    ?.let { ResolvedImageUpload(url = it, storagePath = null) }
            }
        )
    }

    // --- Live Presence Listing for Active Users Screen ---

    fun observeAllPresence(viewerUid: String): Flow<List<UserPresence>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                // The active-users surface only needs currently online accounts. The previous
                // unfiltered collection listener downloaded every presence document for every
                // screen opening, even for users who had been offline for months.
                db.collection("presence")
                    .whereEqualTo("online", true)
                    .limit(ACTIVE_PRESENCE_PAGE_SIZE)
                    .snapshots()
                    .map { snap ->
                        FirestoreReadMonitor.recordSnapshot("presence_online", snap)
                        // Filter on-device so legacy presence documents without this field
                        // retain the model's default false instead of disappearing from results.
                        snap.toObjectsSafe<UserPresence>()
                            .filterNot { it.hideOnlineStatus }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "presence", viewerUid) }
            )
        }
    }

    // --- Social Graph: Follows / Followers ---

    fun observeAllFollows(viewerUid: String): Flow<List<FollowRecord>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        // The app only needs the signed-in user's incoming and outgoing edges. Listening to the
        // entire social graph made every client download unrelated users' follow records.
        val outgoing = db.collection("follows")
            .whereEqualTo("followerUid", viewerUid)
            .snapshots()
            .map { snap ->
                FirestoreReadMonitor.recordSnapshot("follows_outgoing", snap)
                snap.toObjectsSafe<FollowRecord>()
            }
        val incoming = db.collection("follows")
            .whereEqualTo("followingUid", viewerUid)
            .snapshots()
            .map { snap ->
                FirestoreReadMonitor.recordSnapshot("follows_incoming", snap)
                snap.toObjectsSafe<FollowRecord>()
            }
        return combine(outgoing, incoming) { sent, received ->
            (sent + received).distinctBy { it.id }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
        }.catch { handleStreamError(it, OperationType.LIST, "follows", viewerUid) }
    }

    fun observeFollowsForProfile(profileUid: String, viewerUid: String): Flow<List<FollowRecord>> {
        if (profileUid.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        val followers = db.collection("follows")
            .whereEqualTo("followingUid", profileUid)
            .snapshots()
            .map { snap ->
                FirestoreReadMonitor.recordSnapshot("profile_followers", snap)
                snap.toObjectsSafe<FollowRecord>()
            }
        val following = db.collection("follows")
            .whereEqualTo("followerUid", profileUid)
            .snapshots()
            .map { snap ->
                FirestoreReadMonitor.recordSnapshot("profile_following", snap)
                snap.toObjectsSafe<FollowRecord>()
            }
        return combine(followers, following) { incoming, outgoing ->
            (incoming + outgoing).distinctBy { it.id }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
        }.catch { handleStreamError(it, OperationType.LIST, "follows", viewerUid) }
    }

    suspend fun followUser(
        targetUid: String,
        myProfile: PublicProfile?,
        fallbackName: String?
    ): Result<Unit> {
        var docPath = "follows"
        return try {
            val uid = requireUserId()
            require(targetUid.isNotBlank() && targetUid != uid) { "Invalid profile to follow." }
            val followRef = db.collection("follows").document("${uid}_$targetUid")
            docPath = followRef.path
            if (followRef.get().await().exists()) {
                return Result.success(Unit)
            }
            val payload = mutableMapOf<String, Any>(
                "followerUid" to uid,
                "followingUid" to targetUid,
                "followerName" to (myProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40),
                "createdAt" to FieldValue.serverTimestamp()
            )
            val photo = myProfile?.activeProfilePhotoUrl()
            if (!photo.isNullOrBlank() && photo.length <= 180_000) {
                payload["followerPhoto"] = photo
            }
            followRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun unfollowUser(targetUid: String): Result<Unit> {
        var docPath = "follows"
        return try {
            val uid = requireUserId()
            val followRef = db.collection("follows").document("${uid}_$targetUid")
            docPath = followRef.path
            if (followRef.get().await().exists()) {
                followRef.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun removeFollower(followerUid: String): Result<Unit> {
        var docPath = "follows"
        return try {
            val uid = requireUserId()
            val followRef = db.collection("follows").document("${followerUid}_$uid")
            docPath = followRef.path
            if (followRef.get().await().exists()) {
                followRef.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Friend Requests & Friendships ---

    fun observeFriendRequestsForUser(userId: String): Flow<List<FriendRequestRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return flow {
            val incomingFlow = db.collection("friendRequests")
                .whereEqualTo("toUid", userId)
                .snapshots()
                .map { snap ->
                    FirestoreReadMonitor.recordSnapshot("friend_requests_incoming", snap)
                    snap.toObjectsSafe<FriendRequestRecord>()
                }
            val outgoingFlow = db.collection("friendRequests")
                .whereEqualTo("fromUid", userId)
                .snapshots()
                .map { snap ->
                    FirestoreReadMonitor.recordSnapshot("friend_requests_outgoing", snap)
                    snap.toObjectsSafe<FriendRequestRecord>()
                }
            emitAll(
                kotlinx.coroutines.flow.combine(incomingFlow, outgoingFlow) { inc, out ->
                    (inc + out).distinctBy { it.id }
                }.catch { handleStreamError(it, OperationType.LIST, "friendRequests", userId) }
            )
        }
    }

    fun observeAllFriendships(viewerUid: String): Flow<List<FriendshipRecord>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                db.collection("friendships")
                    .snapshots()
                    .map { snap -> snap.toObjectsSafe<FriendshipRecord>() }
                    .catch { handleStreamError(it, OperationType.LIST, "friendships", viewerUid) }
            )
        }
    }

    suspend fun sendFriendRequest(targetUid: String): Result<Unit> {
        var docPath = "friendRequests"
        return try {
            val uid = requireUserId()
            require(targetUid.isNotBlank() && targetUid != uid) { "Invalid friend target." }
            val sorted = listOf(uid, targetUid).sorted()
            val friendId = "${sorted[0]}_${sorted[1]}"
            val friendRef = db.collection("friendships").document(friendId)
            if (friendRef.get().await().exists()) {
                return Result.success(Unit)
            }

            // If target user already sent us a pending friend request, accept it cleanly.
            val reverseRef = db.collection("friendRequests").document("${targetUid}_$uid")
            val reverseSnap = reverseRef.get().await()
            if (reverseSnap.exists() && reverseSnap.getString("status") == "PENDING") {
                val batch = db.batch()
                batch.update(
                    reverseRef,
                    mapOf(
                        "status" to "ACCEPTED",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                batch.set(
                    friendRef,
                    mapOf(
                        "participantUids" to sorted,
                        "createdBy" to uid,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
                batch.commit().await()
                return Result.success(Unit)
            }

            val reqId = "${uid}_$targetUid"
            val reqRef = db.collection("friendRequests").document(reqId)
            docPath = reqRef.path
            val snap = reqRef.get().await()
            if (snap.exists()) {
                reqRef.update(
                    mapOf(
                        "status" to "PENDING",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                reqRef.set(
                    mapOf(
                        "fromUid" to uid,
                        "toUid" to targetUid,
                        "status" to "PENDING",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun cancelFriendRequest(targetUid: String): Result<Unit> {
        var docPath = "friendRequests"
        return try {
            val uid = requireUserId()
            val reqRef = db.collection("friendRequests").document("${uid}_$targetUid")
            docPath = reqRef.path
            if (reqRef.get().await().exists()) {
                reqRef.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun acceptFriendRequest(fromUid: String): Result<Unit> {
        var docPath = "friendRequests"
        return try {
            val uid = requireUserId()
            val sorted = listOf(uid, fromUid).sorted()
            val friendId = "${sorted[0]}_${sorted[1]}"
            val reqRef = db.collection("friendRequests").document("${fromUid}_$uid")
            val friendRef = db.collection("friendships").document(friendId)
            docPath = friendRef.path
            val reqExists = reqRef.get().await().exists()
            val friendExists = friendRef.get().await().exists()
            val batch = db.batch()
            if (reqExists) {
                batch.update(
                    reqRef,
                    mapOf(
                        "status" to "ACCEPTED",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            if (!friendExists) {
                batch.set(
                    friendRef,
                    mapOf(
                        "participantUids" to sorted,
                        "createdBy" to uid,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            if (reqExists || !friendExists) {
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun rejectFriendRequest(fromUid: String): Result<Unit> {
        var docPath = "friendRequests"
        return try {
            val uid = requireUserId()
            val reqRef = db.collection("friendRequests").document("${fromUid}_$uid")
            docPath = reqRef.path
            if (reqRef.get().await().exists()) {
                reqRef.update(
                    mapOf(
                        "status" to "REJECTED",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun removeFriend(targetUid: String): Result<Unit> {
        var docPath = "friendships"
        return try {
            val uid = requireUserId()
            val sorted = listOf(uid, targetUid).sorted()
            val friendRef = db.collection("friendships").document("${sorted[0]}_${sorted[1]}")
            docPath = friendRef.path
            val reqOut = db.collection("friendRequests").document("${uid}_$targetUid")
            val reqIn = db.collection("friendRequests").document("${targetUid}_$uid")
            val friendExists = friendRef.get().await().exists()
            val outExists = reqOut.get().await().exists()
            val inExists = reqIn.get().await().exists()
            val batch = db.batch()
            if (friendExists) batch.delete(friendRef)
            if (outExists) batch.delete(reqOut)
            if (inExists) batch.delete(reqIn)
            if (friendExists || outExists || inExists) {
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Profile Views, Profile Likes, Who Likes Me & Favorites ---

    fun observeIncomingProfileViews(userId: String): Flow<List<ProfileViewRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                db.collection("profileViews")
                    .whereEqualTo("targetUid", userId)
                    .snapshots()
                    .map { snap ->
                        FirestoreReadMonitor.recordSnapshot("profile_views", snap)
                        snap.toObjectsSafe<ProfileViewRecord>()
                            .sortedByDescending { it.viewedAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "profileViews", userId) }
            )
        }
    }

    suspend fun recordProfileView(
        targetUid: String,
        viewerName: String,
        viewerPhoto: String?
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (targetUid.isBlank() || targetUid == uid) return Result.success(Unit)
            val ref = db.collection("profileViews").document("${uid}_$targetUid")
            val payload = mutableMapOf<String, Any>(
                "viewerUid" to uid,
                "targetUid" to targetUid,
                "viewerName" to viewerName.trim().ifBlank { "Kindred Member" }.take(40),
                "viewedAt" to FieldValue.serverTimestamp()
            )
            if (!viewerPhoto.isNullOrBlank() && viewerPhoto.length <= 180_000) {
                payload["viewerPhoto"] = viewerPhoto
            }
            ref.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.success(Unit)
        }
    }

    fun observeIncomingSwipes(userId: String): Flow<List<SwipeRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                db.collection("swipes")
                    .whereEqualTo("toUserId", userId)
                    .snapshots()
                    .map { snap ->
                        FirestoreReadMonitor.recordSnapshot("incoming_swipes", snap)
                        snap.toObjectsSafe<SwipeRecord>()
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "swipes", userId) }
            )
        }
    }

    fun observeProfileLikes(userId: String): Flow<List<ProfileLikeRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return flow {
            val outgoing = db.collection("profileLikes")
                .whereEqualTo("fromUid", userId)
                .snapshots()
                .map { snap ->
                    FirestoreReadMonitor.recordSnapshot("profile_likes_outgoing", snap)
                    snap.toObjectsSafe<ProfileLikeRecord>()
                }
            val incoming = db.collection("profileLikes")
                .whereEqualTo("toUid", userId)
                .snapshots()
                .map { snap ->
                    FirestoreReadMonitor.recordSnapshot("profile_likes_incoming", snap)
                    snap.toObjectsSafe<ProfileLikeRecord>()
                }
            emitAll(
                kotlinx.coroutines.flow.combine(outgoing, incoming) { out, inc ->
                    (out + inc).distinctBy { it.id }
                }.catch { handleStreamError(it, OperationType.LIST, "profileLikes", userId) }
            )
        }
    }

    suspend fun toggleProfileLike(targetUid: String): Result<Boolean> {
        var docPath = "profileLikes"
        return try {
            val uid = requireUserId()
            require(targetUid.isNotBlank() && targetUid != uid) { "Invalid profile target." }
            val ref = db.collection("profileLikes").document("${uid}_$targetUid")
            docPath = ref.path
            val snap = ref.get().await()
            if (snap.exists()) {
                ref.delete().await()
                Result.success(false)
            } else {
                ref.set(
                    mapOf(
                        "fromUid" to uid,
                        "toUid" to targetUid,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                Result.success(true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    fun observeFavorites(userId: String): Flow<List<FavoriteRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                db.collection("users").document(userId).collection("favorites")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<FavoriteRecord>()
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "users/$userId/favorites", userId) }
            )
        }
    }

    suspend fun toggleFavorite(profile: PublicProfile): Result<Boolean> {
        var docPath = "users"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("favorites").document(profile.userId)
            docPath = ref.path
            if (ref.get().await().exists()) {
                ref.delete().await()
                Result.success(false)
            } else {
                val payload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "targetUid" to profile.userId,
                    "displayName" to profile.displayName.take(40),
                    "age" to profile.age,
                    "cityLabel" to profile.cityLabel.take(80),
                    "country" to profile.country.take(80),
                    "createdAt" to FieldValue.serverTimestamp()
                )
                val photo = profile.allProfilePhotos().firstOrNull()
                if (!photo.isNullOrBlank() && photo.length <= 180_000) {
                    payload["photoDataUrl"] = photo
                }
                ref.set(payload).await()
                Result.success(true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    // --- Profile Showcase Videos ---

    fun observeUserVideos(targetUserId: String, viewerUid: String): Flow<List<ProfileVideoItem>> {
        if (targetUserId.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        val path = "publicProfiles/$targetUserId/videos"
        val liveFlow = flow {
            emitAll(
                db.collection("publicProfiles").document(targetUserId).collection("videos")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<ProfileVideoItem>()
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, viewerUid) }
            )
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
        var docPath = "publicProfiles"
        return try {
            val uid = requireUserId()
            val videoRef = db.collection("publicProfiles").document(uid).collection("videos").document()
            docPath = videoRef.path
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val resolvedVideo = resolveVideoForFirestoreOrCloud(
                    prepared = prepared,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "profile_videos", "${videoRef.id}.mp4"),
                    onProgress = { onProgress(it * 0.88f) }
                )
                if (resolvedVideo.chunks.isNotEmpty()) {
                    uploadChunksToSubcollection(
                        parentCollection = profileVideoChunksRef(uid, videoRef.id),
                        ownerUid = uid,
                        chunks = resolvedVideo.chunks
                    )
                }

                val thumbRes = if (!resolvedVideo.thumbnailUrl.isNullOrBlank()) {
                    ResolvedImageUpload(url = resolvedVideo.thumbnailUrl.take(2048), storagePath = null)
                } else {
                    resolveThumbnailForFirestoreOrCloud(
                        rawThumbnail = prepared.thumbnailDataUrl,
                        remotePath = CloudMediaStorageService.buildUserPath(uid, "profile_videos", "${videoRef.id}_thumb.jpg")
                    )
                }
                onProgress(0.96f)

                val payload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "caption" to caption.trim().take(300),
                    "mediaMimeType" to prepared.mimeType.take(80),
                    "mediaDurationSec" to prepared.durationSec.coerceAtLeast(1L),
                    "mediaByteSize" to prepared.sizeBytes.coerceAtLeast(0L),
                    "chunkCount" to resolvedVideo.chunks.size.toLong(),
                    "createdAt" to FieldValue.serverTimestamp()
                )
                if (!resolvedVideo.inlineMediaUrl.isNullOrBlank()) {
                    payload["mediaDataUrl"] = resolvedVideo.inlineMediaUrl
                }
                resolvedVideo.storagePath?.let { payload["mediaStoragePath"] = it }
                if (thumbRes != null && thumbRes.url.isNotBlank() && thumbRes.url.length <= 180_000) {
                    payload["thumbnailDataUrl"] = thumbRes.url
                    thumbRes.storagePath?.let { payload["thumbnailStoragePath"] = it }
                }
                videoRef.set(payload).await()
                onProgress(1f)
                Result.success(videoRef.id)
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
            handleFirestoreError(e, OperationType.CREATE, docPath)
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
        var docPath = "publicProfiles/$cleanOwnerUid/videos/$cleanVideoId"
        deletedProfileVideoIdsFlow.update { it + cleanVideoId }
        return try {
            requireUserId()
            val ref = db.collection("publicProfiles").document(cleanOwnerUid).collection("videos").document(cleanVideoId)
            docPath = ref.path
            val storagePaths = runCatching {
                withTimeoutOrNull(1_500L) { ref.get(Source.DEFAULT).await().extractOwnedStoragePaths() }
            }.getOrNull().orEmpty()
            ref.delete().await()
            deleteSubcollectionDocsBestEffort(profileVideoChunksRef(cleanOwnerUid, cleanVideoId))
            deleteStoragePathsBestEffort(storagePaths)
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedProfileVideoIdsFlow.update { it - cleanVideoId }
            throw e
        } catch (e: Exception) {
            deletedProfileVideoIdsFlow.update { it - cleanVideoId }
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- 24-Hour Stories ---

    fun observeActiveStories(viewerUid: String): Flow<List<StoryItem>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        val liveFlow = flow {
            emitAll(
                db.collection("stories")
                    .orderBy("createdAt", Query.Direction.DESCENDING)
                    .limit(STORY_PAGE_SIZE)
                    .snapshots()
                    .map { snap ->
                        storiesCursor = snap.documents.lastOrNull()
                        _hasMoreStories.value = snap.documents.size.toLong() >= STORY_PAGE_SIZE
                        FirestoreReadMonitor.recordSnapshot("stories", snap)
                        val now = System.currentTimeMillis()
                        snap.documents.mapNotNull { it.toStoryItemSafe() }
                            .filter { !it.isExpiredAt(now) }
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "stories", viewerUid) }
            )
        }
        return combine(
            liveFlow,
            refreshedStoriesFlow.onStart { emit(emptyList()) },
            deletedStoryIdsFlow
        ) { live, refreshed, deletedIds ->
            val now = System.currentTimeMillis()
            val base = if (refreshed.isNotEmpty()) {
                val newestRefreshedSeconds = refreshed.maxOfOrNull { it.createdAt?.seconds ?: 0L } ?: 0L
                val refreshedMap = refreshed.associateBy { it.id }.toMutableMap()
                for (item in live) {
                    if (item.id.isNotBlank() && !refreshedMap.containsKey(item.id)) {
                        val itemSeconds = item.createdAt?.seconds ?: 0L
                        if (itemSeconds >= newestRefreshedSeconds) {
                            refreshedMap[item.id] = item
                        }
                    }
                }
                refreshedMap.values.filter { !it.isExpiredAt(now) }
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
            val storiesQuery = db.collection("stories")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(STORY_PAGE_SIZE)
            val snap = try {
                storiesQuery.get(Source.SERVER).await()
            } catch (_: Exception) {
                storiesQuery.get(Source.DEFAULT).await()
            }
            storiesCursor = snap.documents.lastOrNull()
            _hasMoreStories.value = snap.documents.size.toLong() >= STORY_PAGE_SIZE
            FirestoreReadMonitor.recordSnapshot("stories_refresh", snap)
            val now = System.currentTimeMillis()
            val deleted = deletedStoryIdsFlow.value
            val allStories = snap.documents.mapNotNull { it.toStoryItemSafe() }
            val expiredOwnedIds = allStories
                .filter { it.isExpiredAt(now) && it.userId == viewerUid && it.id.isNotBlank() && it.id !in deleted }
                .map { it.id }
            if (expiredOwnedIds.isNotEmpty()) {
                deletedStoryIdsFlow.update { it + expiredOwnedIds }
                allStories
                    .filter { it.id in expiredOwnedIds }
                    .forEach { expiredStory ->
                        runCatching {
                            deleteExpiredStoryDocInternal(expiredStory)
                        }
                    }
            }
            val list = allStories
                .filter { !it.isExpiredAt(now) && it.id !in deleted && it.id !in expiredOwnedIds }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            refreshedStoriesFlow.tryEmit(list)
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "stories")
            Result.failure(e)
        }
    }

    suspend fun loadMoreActiveStories(viewerUid: String): Result<Unit> {
        if (viewerUid.isBlank() || !_hasMoreStories.value || _isLoadingMoreStories.value) return Result.success(Unit)
        val cursor = storiesCursor ?: return Result.success(Unit)
        _isLoadingMoreStories.value = true
        return try {
            val query = db.collection("stories")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .startAfter(cursor)
                .limit(STORY_PAGE_SIZE)
            val snap = try { query.get(Source.SERVER).await() } catch (_: Exception) { query.get(Source.DEFAULT).await() }
            storiesCursor = snap.documents.lastOrNull() ?: cursor
            _hasMoreStories.value = snap.documents.size.toLong() >= STORY_PAGE_SIZE
            FirestoreReadMonitor.recordSnapshot("stories_page", snap)
            val now = System.currentTimeMillis()
            val older = snap.documents.mapNotNull { it.toStoryItemSafe() }.filter { !it.isExpiredAt(now) }
            val combined = (refreshedStoriesFlow.replayCache.firstOrNull().orEmpty() + older)
                .distinctBy { it.id }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            refreshedStoriesFlow.tryEmit(combined)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "stories")
            Result.failure(e)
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
        var docPath = "stories"
        return try {
            val uid = requireUserId()
            val storyRef = db.collection("stories").document()
            docPath = storyRef.path
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val ext = if (photoDataUrl.startsWith("data:image/webp", ignoreCase = true)) "webp" else "jpg"
                val resolvedPhoto = resolveImageForFirestoreOrCloud(
                    rawImage = photoDataUrl,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "stories", "${storyRef.id}.$ext"),
                    maxDataUrlChars = CloudMediaStorageService.MAX_INLINE_FIRESTORE_MEDIA_CHARS,
                    onProgress = { onProgress(it * 0.92f) }
                )

                val expiresMs = System.currentTimeMillis() + 86_400_000L
                val expiresTimestamp = Timestamp(java.util.Date(expiresMs))
                val payload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "authorName" to (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40),
                    "mediaType" to "PHOTO",
                    "mediaDataUrl" to resolvedPhoto.url,
                    "caption" to caption.trim().take(300),
                    "mediaDurationSec" to 0L,
                    "chunkCount" to 0L,
                    "viewerUids" to listOf(uid),
                    "expiresAt" to expiresTimestamp,
                    "expiresAtMs" to expiresMs,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                resolvedPhoto.storagePath?.let { payload["mediaStoragePath"] = it }
                val authorPhoto = authorProfile?.activeProfilePhotoUrl()
                if (!authorPhoto.isNullOrBlank() && authorPhoto.length <= 180_000) {
                    payload["authorPhoto"] = authorPhoto
                }
                authorProfile?.country?.trim()?.takeIf { it.isNotBlank() }?.let {
                    payload["authorCountry"] = it.take(80)
                }
                storyRef.set(payload).await()
                onProgress(1f)
                Result.success(storyRef.id)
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
            handleFirestoreError(e, OperationType.CREATE, docPath)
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
        var docPath = "stories"
        return try {
            val uid = requireUserId()
            val storyRef = db.collection("stories").document()
            docPath = storyRef.path
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val resolvedVideo = resolveVideoForFirestoreOrCloud(
                    prepared = prepared,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "stories", "${storyRef.id}.mp4"),
                    onProgress = { onProgress(it * 0.85f) }
                )

                val thumbRes = if (!resolvedVideo.thumbnailUrl.isNullOrBlank()) {
                    ResolvedImageUpload(url = resolvedVideo.thumbnailUrl.take(2048), storagePath = null)
                } else {
                    resolveThumbnailForFirestoreOrCloud(
                        rawThumbnail = prepared.thumbnailDataUrl,
                        remotePath = CloudMediaStorageService.buildUserPath(uid, "stories", "${storyRef.id}_thumb.jpg")
                    )
                }
                onProgress(0.94f)

                if (resolvedVideo.chunks.isNotEmpty()) {
                    uploadChunksToSubcollection(
                        parentCollection = storyChunksRef(storyRef.id),
                        ownerUid = uid,
                        chunks = resolvedVideo.chunks
                    )
                }

                val expiresMs = System.currentTimeMillis() + 86_400_000L
                val expiresTimestamp = Timestamp(java.util.Date(expiresMs))
                val payload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "authorName" to (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40),
                    "mediaType" to "VIDEO",
                    "caption" to caption.trim().take(300),
                    "mediaDurationSec" to prepared.durationSec.coerceAtLeast(1L),
                    "chunkCount" to resolvedVideo.chunks.size.toLong(),
                    "viewerUids" to listOf(uid),
                    "expiresAt" to expiresTimestamp,
                    "expiresAtMs" to expiresMs,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                resolvedVideo.inlineMediaUrl?.let { payload["mediaDataUrl"] = it }
                resolvedVideo.storagePath?.let { payload["mediaStoragePath"] = it }
                val authorPhoto = authorProfile?.allProfilePhotos()?.firstOrNull()
                if (!authorPhoto.isNullOrBlank() && authorPhoto.length <= 180_000) {
                    payload["authorPhoto"] = authorPhoto
                }
                authorProfile?.country?.trim()?.takeIf { it.isNotBlank() }?.let {
                    payload["authorCountry"] = it.take(80)
                }
                if (thumbRes != null && thumbRes.url.isNotBlank() && thumbRes.url.length <= 180_000) {
                    payload["thumbnailDataUrl"] = thumbRes.url
                    thumbRes.storagePath?.let { payload["thumbnailStoragePath"] = it }
                }
                storyRef.set(payload).await()
                onProgress(1f)
                Result.success(storyRef.id)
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
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            VideoClipHelper.cleanupPreparedUpload(prepared)
        }
    }

    suspend fun markStoryViewed(storyId: String): Result<Unit> {
        val cleanStoryId = storyId.trim()
        if (cleanStoryId.isBlank()) return Result.failure(IllegalArgumentException("Story ID is missing."))
        return try {
            val uid = requireUserId()
            val storyRef = db.collection("stories").document(cleanStoryId)
            val viewerRef = storyRef.collection("viewers").document(uid)
            db.runTransaction { transaction ->
                val viewerSnapshot = transaction.get(viewerRef)
                val existingLiked = viewerSnapshot.getBoolean("liked") ?: false
                transaction.update(storyRef, "viewerUids", FieldValue.arrayUnion(uid))
                transaction.set(
                    viewerRef,
                    mapOf(
                        "viewerId" to uid,
                        "viewedAt" to FieldValue.serverTimestamp(),
                        "liked" to existingLiked
                    ),
                    com.google.firebase.firestore.SetOptions.merge()
                )
                null
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "stories/$cleanStoryId/viewers")
            Result.failure(e)
        }
    }

    suspend fun toggleStoryLike(storyId: String, currentlyLiked: Boolean): Result<Unit> {
        val cleanStoryId = storyId.trim()
        if (cleanStoryId.isBlank()) return Result.failure(IllegalArgumentException("Story ID is missing."))
        return try {
            val uid = requireUserId()
            val storyRef = db.collection("stories").document(cleanStoryId)
            val viewerRef = storyRef.collection("viewers").document(uid)
            val batch = db.batch()
            batch.update(
                storyRef,
                "likedByUids",
                if (currentlyLiked) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
            )
            batch.set(
                viewerRef,
                mapOf(
                    "viewerId" to uid,
                    "viewedAt" to FieldValue.serverTimestamp(),
                    "liked" to !currentlyLiked
                ),
                com.google.firebase.firestore.SetOptions.merge()
            )
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "stories/$cleanStoryId/viewers")
            Result.failure(e)
        }
    }

    suspend fun deleteStory(storyId: String): Result<Unit> {
        val cleanStoryId = storyId.trim()
        if (cleanStoryId.isBlank()) {
            return Result.failure(IllegalArgumentException("Story ID is missing."))
        }
        var docPath = "stories/$cleanStoryId"
        deletedStoryIdsFlow.update { it + cleanStoryId }
        return try {
            requireUserId()
            val ref = db.collection("stories").document(cleanStoryId)
            docPath = ref.path
            val storagePaths = runCatching {
                withTimeoutOrNull(1_500L) { ref.get(Source.DEFAULT).await().extractOwnedStoragePaths() }
            }.getOrNull().orEmpty()
            ref.delete().await()
            deleteSubcollectionDocsBestEffort(ref.collection("comments"))
            deleteSubcollectionDocsBestEffort(storyChunksRef(cleanStoryId))
            deleteStoragePathsBestEffort(storagePaths)
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedStoryIdsFlow.update { it - cleanStoryId }
            throw e
        } catch (e: Exception) {
            deletedStoryIdsFlow.update { it - cleanStoryId }
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    private suspend fun deleteExpiredStoryDocInternal(story: StoryItem) {
        val cleanStoryId = story.id.trim()
        if (cleanStoryId.isBlank()) return
        val ref = db.collection("stories").document(cleanStoryId)
        val storagePaths = buildList {
            story.mediaStoragePath?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
            story.thumbnailStoragePath?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.distinct()
        ref.delete().await()
        deleteSubcollectionDocsBestEffort(ref.collection("comments"))
        deleteSubcollectionDocsBestEffort(storyChunksRef(cleanStoryId))
        deleteStoragePathsBestEffort(storagePaths)
    }

    /**
     * Automatically deletes stories from Firestore (and their mediaChunks + Cloud Storage assets)
     * once they have exceeded the 24-hour TTL (StoryItem.STORY_TTL_MS).
     * Non-admin users clean up their own expired stories; admins sweep all users' expired stories.
     */
    suspend fun purgeExpiredStories(
        viewerUid: String,
        includeAllUsers: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Result<Int> {
        if (viewerUid.isBlank()) return Result.success(0)
        return try {
            val query = if (includeAllUsers) {
                db.collection("stories")
            } else {
                db.collection("stories").whereEqualTo("userId", viewerUid)
            }
            val snap = try {
                query.get(Source.SERVER).await()
            } catch (_: Exception) {
                query.get(Source.DEFAULT).await()
            }
            val expiredStories = snap.documents
                .mapNotNull { it.toStoryItemSafe() }
                .filter { story ->
                    story.id.isNotBlank() &&
                        story.isExpiredAt(nowMs) &&
                        (includeAllUsers || story.userId == viewerUid)
                }
            if (expiredStories.isEmpty()) {
                return Result.success(0)
            }
            deletedStoryIdsFlow.update { it + expiredStories.map { s -> s.id } }
            var removedCount = 0
            for (story in expiredStories) {
                try {
                    deleteExpiredStoryDocInternal(story)
                    removedCount += 1
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SocialMediaRepo", "Failed to auto-purge expired story ${story.id}", e)
                }
            }
            Result.success(removedCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, "stories")
            Result.failure(e)
        }
    }

    // --- Story Highlights & Story Archive ---

    fun observeUserStoriesArchive(userId: String): Flow<List<StoryItem>> {
        if (userId.isBlank()) return flowOf(emptyList())
        val liveFlow = flow {
            emitAll(
                db.collection("stories")
                    .whereEqualTo("userId", userId)
                    .snapshots()
                    .map { snap ->
                        snap.documents.mapNotNull { it.toStoryItemSafe() }
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "stories", userId) }
            )
        }
        return combine(liveFlow, deletedStoryIdsFlow) { stories, deletedIds ->
            if (deletedIds.isEmpty()) stories else stories.filter { it.id !in deletedIds }
        }
    }

    fun observeUserHighlights(userId: String): Flow<List<StoryHighlight>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                db.collection("highlights")
                    .whereEqualTo("userId", userId)
                    .snapshots()
                    .map { snap ->
                        snap.documents.mapNotNull { it.toStoryHighlightSafe() }
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "highlights", userId) }
            )
        }
    }

    suspend fun createHighlight(
        title: String,
        coverUrl: String,
        storyItems: List<StoryItem>,
        onProgress: (Float) -> Unit = {}
    ): Result<String> {
        var docPath = "highlights"
        if (storyItems.isEmpty()) {
            return Result.failure(IllegalArgumentException("Select at least 1 story for this highlight"))
        }
        return try {
            val uid = requireUserId()
            val ref = db.collection("highlights").document()
            docPath = ref.path

            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val safeTitle = title.trim().ifBlank { "Highlight" }.take(40)
                val compactedItems = mutableListOf<Map<String, Any>>()
                var remainingPayloadBudget = 580_000

                val resolvedCoverMeta = resolveThumbnailForFirestoreOrCloud(
                    rawThumbnail = coverUrl,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "highlights", "${ref.id}_cover.jpg")
                )
                var resolvedCover = resolvedCoverMeta?.url.orEmpty()
                var resolvedCoverPath = resolvedCoverMeta?.storagePath
                onProgress(0.25f)

                val limitedItems = storyItems.take(25)
                for ((idx, s) in limitedItems.withIndex()) {
                    val perItemMaxBytes = when {
                        remainingPayloadBudget > 220_000 -> 65_000
                        remainingPayloadBudget > 90_000 -> 35_000
                        else -> 20_000
                    }
                    val perItemMaxDim = if (perItemMaxBytes >= 60_000) 720 else 480

                    var safeMediaUrl = ""
                    var safeMediaPath = s.mediaStoragePath?.trim().orEmpty()
                    var safeThumbUrl = ""
                    var safeThumbPath = s.thumbnailStoragePath?.trim().orEmpty()
                    if (s.mediaType == "VIDEO") {
                        val thumbMeta = resolveThumbnailForFirestoreOrCloud(
                            rawThumbnail = s.thumbnailDataUrl,
                            remotePath = CloudMediaStorageService.buildUserPath(uid, "highlights", "${ref.id}_item_${idx}_thumb.jpg")
                        )
                        safeThumbUrl = thumbMeta?.url.orEmpty()
                        if (thumbMeta?.storagePath != null) safeThumbPath = thumbMeta.storagePath
                        val rawVideo = s.mediaDataUrl?.trim().orEmpty()
                        if (CloudMediaStorageService.isRemoteHttpUrl(rawVideo)) {
                            safeMediaUrl = rawVideo.take(2048)
                        } else if (rawVideo.isNotBlank() && rawVideo.length <= 120_000 && rawVideo.length <= remainingPayloadBudget) {
                            safeMediaUrl = rawVideo
                        }
                    } else {
                        val rawPhoto = (s.mediaDataUrl ?: s.thumbnailDataUrl)?.trim().orEmpty()
                        safeMediaUrl = if (CloudMediaStorageService.isRemoteHttpUrl(rawPhoto)) {
                            rawPhoto.take(2048)
                        } else {
                            withContext(Dispatchers.Default) {
                                MediaImageHelper.compactImageDataUrl(
                                    rawUrl = rawPhoto,
                                    maxDim = perItemMaxDim,
                                    maxRawBytes = perItemMaxBytes
                                ).orEmpty()
                            }
                        }
                    }

                    if (resolvedCover.isBlank()) {
                        resolvedCover = safeThumbUrl.ifBlank {
                            if (CloudMediaStorageService.isRemoteHttpUrl(safeMediaUrl)) {
                                safeMediaUrl.take(2048)
                            } else if (safeMediaUrl.startsWith("data:image")) {
                                withContext(Dispatchers.Default) {
                                    MediaImageHelper.compactImageDataUrl(safeMediaUrl, maxDim = 420, maxRawBytes = 35_000).orEmpty()
                                }
                            } else ""
                        }
                        if (resolvedCoverPath == null && safeThumbPath.startsWith("users/")) {
                            resolvedCoverPath = safeThumbPath
                        }
                    }

                    val approxSize = safeMediaUrl.length + safeThumbUrl.length + 256
                    if (remainingPayloadBudget - approxSize >= 0 || compactedItems.isEmpty()) {
                        remainingPayloadBudget = (remainingPayloadBudget - approxSize).coerceAtLeast(0)
                        val safeItemId = s.id.trim().ifBlank { "story_${idx}_${System.currentTimeMillis()}" }
                        val itemMap = mutableMapOf<String, Any>(
                            "id" to safeItemId,
                            "userId" to s.userId.ifBlank { uid },
                            "authorName" to s.authorName.trim().ifBlank { "Kindred Member" }.take(40),
                            "mediaType" to (if (s.mediaType == "VIDEO") "VIDEO" else "PHOTO"),
                            "mediaDataUrl" to safeMediaUrl,
                            "thumbnailDataUrl" to safeThumbUrl,
                            "caption" to (s.caption ?: "").trim().take(300),
                            "mediaDurationSec" to s.mediaDurationSec.coerceAtLeast(0L),
                            "expiresAtMs" to s.expiresAtMs.coerceAtLeast(0L)
                        )
                        if (s.chunkCount > 0L) itemMap["chunkCount"] = s.chunkCount
                        if (safeMediaPath.startsWith("users/")) itemMap["mediaStoragePath"] = safeMediaPath
                        if (safeThumbPath.startsWith("users/")) itemMap["thumbnailStoragePath"] = safeThumbPath
                        compactedItems += itemMap
                    }
                    onProgress(0.25f + (0.65f * ((idx + 1f) / limitedItems.size.coerceAtLeast(1))))
                }

                val payload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "title" to safeTitle,
                    "storyItems" to compactedItems,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                val safeCover = resolvedCover.take(180_000)
                if (safeCover.isNotBlank()) {
                    payload["coverUrl"] = safeCover
                }
                resolvedCoverPath?.takeIf { it.startsWith("users/") }?.let {
                    payload["coverStoragePath"] = it
                }
                ref.set(payload).await()
                onProgress(1f)
                Result.success(ref.id)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e("KindredHighlights", "createHighlight timed out for $docPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e("KindredHighlights", "createHighlight failed for $docPath", t)
            if (t is Exception) handleFirestoreError(t, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(t.localizedMessage ?: "Failed to create highlight.", t))
        }
    }

    suspend fun deleteHighlight(highlightId: String): Result<Unit> {
        var docPath = "highlights/$highlightId"
        return try {
            requireUserId()
            val ref = db.collection("highlights").document(highlightId)
            docPath = ref.path
            val snap = runCatching {
                withTimeoutOrNull(1_500L) { ref.get(Source.DEFAULT).await() }
            }.getOrNull()
            val storagePaths = buildList {
                snap?.getString("coverStoragePath")?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
                val rawItems = snap?.get("storyItems") as? List<*>
                rawItems?.forEach { raw ->
                    val map = raw as? Map<*, *> ?: return@forEach
                    (map["mediaStoragePath"] as? String)?.trim()
                        ?.takeIf { it.contains("/highlights/") }
                        ?.let { add(it) }
                    (map["thumbnailStoragePath"] as? String)?.trim()
                        ?.takeIf { it.contains("/highlights/") }
                        ?.let { add(it) }
                }
            }.distinct()
            ref.delete().await()
            deleteStoragePathsBestEffort(storagePaths)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Video Feed Posts ---

    fun observeVideoFeed(viewerUid: String): Flow<List<VideoPost>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        val liveFlow = flow {
            emitAll(
                db.collection("videoPosts")
                    .orderBy("createdAt", Query.Direction.DESCENDING)
                    .limit(VIDEO_PAGE_SIZE)
                    .snapshots()
                    .map { snap ->
                        videoFeedCursor = snap.documents.lastOrNull()
                        _hasMoreVideoFeed.value = snap.documents.size.toLong() >= VIDEO_PAGE_SIZE
                        FirestoreReadMonitor.recordSnapshot("videoPosts", snap)
                        System.nanoTime() to snap.documents.mapNotNull { it.toVideoPostSafe() }
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "videoPosts", viewerUid) }
            )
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
        return try {
            val videoQuery = db.collection("videoPosts")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(VIDEO_PAGE_SIZE)
            val snap = try {
                videoQuery.get(Source.SERVER).await()
            } catch (_: Exception) {
                videoQuery.get(Source.DEFAULT).await()
            }
            videoFeedCursor = snap.documents.lastOrNull()
            _hasMoreVideoFeed.value = snap.documents.size.toLong() >= VIDEO_PAGE_SIZE
            FirestoreReadMonitor.recordSnapshot("videoPosts_refresh", snap)
            val deleted = deletedVideoPostIdsFlow.value
            val list = snap.documents.mapNotNull { it.toVideoPostSafe() }
                .filter { it.id !in deleted }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            refreshedVideoFeedFlow.tryEmit(System.nanoTime() to list)
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "videoPosts")
            Result.failure(e)
        }
    }

    suspend fun loadMoreVideoFeed(viewerUid: String): Result<Unit> {
        if (viewerUid.isBlank() || !_hasMoreVideoFeed.value || _isLoadingMoreVideoFeed.value) return Result.success(Unit)
        val cursor = videoFeedCursor ?: return Result.success(Unit)
        _isLoadingMoreVideoFeed.value = true
        return try {
            val query = db.collection("videoPosts")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .startAfter(cursor)
                .limit(VIDEO_PAGE_SIZE)
            val snap = try { query.get(Source.SERVER).await() } catch (_: Exception) { query.get(Source.DEFAULT).await() }
            videoFeedCursor = snap.documents.lastOrNull() ?: cursor
            _hasMoreVideoFeed.value = snap.documents.size.toLong() >= VIDEO_PAGE_SIZE
            FirestoreReadMonitor.recordSnapshot("videoPosts_page", snap)
            val deleted = deletedVideoPostIdsFlow.value
            val older = snap.documents.mapNotNull { it.toVideoPostSafe() }.filter { it.id !in deleted }
            val previous = refreshedVideoFeedFlow.replayCache.firstOrNull()?.second.orEmpty()
            val combined = (previous + older).distinctBy { it.id }
                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            refreshedVideoFeedFlow.tryEmit(System.nanoTime() to combined)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "videoPosts")
            Result.failure(e)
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
        var docPath = "videoPosts"
        return try {
            val uid = requireUserId()
            val postRef = db.collection("videoPosts").document()
            docPath = postRef.path
            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val resolvedVideo = resolveVideoForFirestoreOrCloud(
                    prepared = prepared,
                    remotePath = CloudMediaStorageService.buildUserPath(uid, "reels", "${postRef.id}.mp4"),
                    onProgress = { onProgress(it * 0.88f) }
                )
                if (resolvedVideo.chunks.isNotEmpty()) {
                    uploadChunksToSubcollection(
                        parentCollection = videoPostChunksRef(postRef.id),
                        ownerUid = uid,
                        chunks = resolvedVideo.chunks
                    )
                }

                val thumbRes = if (!resolvedVideo.thumbnailUrl.isNullOrBlank()) {
                    ResolvedImageUpload(url = resolvedVideo.thumbnailUrl.take(2048), storagePath = null)
                } else {
                    resolveThumbnailForFirestoreOrCloud(
                        rawThumbnail = prepared.thumbnailDataUrl,
                        remotePath = CloudMediaStorageService.buildUserPath(uid, "reels", "${postRef.id}_thumb.jpg")
                    )
                }
                onProgress(0.95f)

                val payload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "authorName" to (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40),
                    "caption" to caption.trim().take(300),
                    "mediaMimeType" to prepared.mimeType.take(80),
                    "mediaDurationSec" to prepared.durationSec.coerceAtLeast(1L),
                    "mediaByteSize" to prepared.sizeBytes.coerceAtLeast(0L),
                    "chunkCount" to resolvedVideo.chunks.size.toLong(),
                    "likedByUids" to emptyList<String>(),
                    "savedByUids" to emptyList<String>(),
                    "commentCount" to 0L,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                if (!resolvedVideo.inlineMediaUrl.isNullOrBlank()) {
                    payload["mediaDataUrl"] = resolvedVideo.inlineMediaUrl
                }
                resolvedVideo.storagePath?.let { payload["mediaStoragePath"] = it }
                val authorPhoto = authorProfile?.allProfilePhotos()?.firstOrNull()
                if (!authorPhoto.isNullOrBlank() && authorPhoto.length <= 180_000) {
                    payload["authorPhoto"] = authorPhoto
                }
                authorProfile?.country?.trim()?.takeIf { it.isNotBlank() }?.let {
                    payload["authorCountry"] = it.take(80)
                }
                if (thumbRes != null && thumbRes.url.isNotBlank() && thumbRes.url.length <= 180_000) {
                    payload["thumbnailDataUrl"] = thumbRes.url
                    thumbRes.storagePath?.let { payload["thumbnailStoragePath"] = it }
                }
                postRef.set(payload).await()
                onProgress(1f)
                Result.success(postRef.id)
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
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            VideoClipHelper.cleanupPreparedUpload(prepared)
        }
    }

    suspend fun toggleVideoPostLike(postId: String, currentlyLiked: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Reel ID is missing."))
        }
        var docPath = "videoPosts/$cleanPostId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("videoPosts").document(cleanPostId)
            docPath = ref.path
            val op = if (currentlyLiked) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
            ref.update("likedByUids", op).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleVideoPostSave(postId: String, currentlySaved: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Reel ID is missing."))
        }
        var docPath = "videoPosts/$cleanPostId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("videoPosts").document(cleanPostId)
            docPath = ref.path
            val op = if (currentlySaved) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
            ref.update("savedByUids", op).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteVideoPost(postId: String): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Reel ID is missing."))
        }
        var docPath = "videoPosts/$cleanPostId"
        deletedVideoPostIdsFlow.update { it + cleanPostId }
        return try {
            requireUserId()
            val ref = db.collection("videoPosts").document(cleanPostId)
            docPath = ref.path
            val storagePaths = runCatching {
                withTimeoutOrNull(1_500L) { ref.get(Source.DEFAULT).await().extractOwnedStoragePaths() }
            }.getOrNull().orEmpty()
            // Remove comments before deleting parent doc so Firestore rules verifying parent owner succeed.
            deleteSubcollectionDocsBestEffort(ref.collection("comments"))
            ref.delete().await()
            deleteSubcollectionDocsBestEffort(videoPostChunksRef(cleanPostId))
            deleteStoragePathsBestEffort(storagePaths)
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedVideoPostIdsFlow.update { it - cleanPostId }
            throw e
        } catch (e: Exception) {
            deletedVideoPostIdsFlow.update { it - cleanPostId }
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Social Timeline Feed Posts & Comments ---

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeFeedPosts(viewerUid: String): Flow<List<FeedPost>> {
        if (viewerUid.isBlank()) return flowOf(emptyList())
        val liveFlow = feedPostsLimitFlow.flatMapLatest { limit ->
            flow {
                emitAll(
                    db.collection("feedPosts")
                        .orderBy("createdAt", Query.Direction.DESCENDING)
                        .limit(limit)
                        .snapshots()
                        .map { snap ->
                            FirestoreReadMonitor.recordSnapshot("feedPosts", snap)
                            _hasMoreFeedPosts.value = snap.documents.size >= limit && limit < MAX_FEED_PAGE_SIZE
                            System.nanoTime() to snap.documents.mapNotNull { it.toFeedPostSafe() }
                                .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                        }
                        .catch { handleStreamError(it, OperationType.LIST, "feedPosts", viewerUid) }
                )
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

    /**
     * Profile grids are independent of the globally paginated timeline. This listener reads
     * only the selected author's posts and sorts locally to avoid a composite Firestore index.
     */
    fun observeUserProfileFeedPosts(userId: String): Flow<List<FeedPost>> {
        val viewerUid = auth.currentUser?.uid?.takeIf { it.isNotBlank() } ?: return flowOf(emptyList())
        if (userId.isBlank()) return flowOf(emptyList())
        val liveFlow = flow {
            emitAll(
                db.collection("feedPosts")
                    .whereEqualTo("userId", userId)
                    .snapshots()
                    .map { snap ->
                        FirestoreReadMonitor.recordSnapshot("feedPosts_profile", snap)
                        snap.documents.mapNotNull { it.toFeedPostSafe() }
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "feedPosts_profile", viewerUid) }
            )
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
        val viewerUid = auth.currentUser?.uid?.takeIf { it.isNotBlank() } ?: return flowOf(emptyList())
        if (userId.isBlank()) return flowOf(emptyList())
        val liveFlow = flow {
            emitAll(
                db.collection("videoPosts")
                    .whereEqualTo("userId", userId)
                    .snapshots()
                    .map { snap ->
                        FirestoreReadMonitor.recordSnapshot("videoPosts_profile", snap)
                        snap.documents.mapNotNull { it.toVideoPostSafe() }
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "videoPosts_profile", viewerUid) }
            )
        }
        return combine(liveFlow, deletedVideoPostIdsFlow) { reels, deletedIds ->
            if (deletedIds.isEmpty()) reels else reels.filter { it.id !in deletedIds }
        }
    }

    suspend fun fetchLatestFeedPosts(viewerUid: String): Result<List<FeedPost>> {
        if (viewerUid.isBlank()) return Result.success(emptyList())
        val limit = feedPostsLimitFlow.value
        return try {
            val query = db.collection("feedPosts")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(limit)
            val snap = try {
                query.get(Source.SERVER).await()
            } catch (_: Exception) {
                query.get(Source.DEFAULT).await()
            }
            _hasMoreFeedPosts.value = snap.documents.size >= limit && limit < MAX_FEED_PAGE_SIZE
            FirestoreReadMonitor.recordSnapshot("feedPosts_refresh", snap)
            val deleted = deletedFeedPostIdsFlow.value
            val list = snap.documents.mapNotNull { it.toFeedPostSafe() }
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
            handleFirestoreError(e, OperationType.LIST, "feedPosts")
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

    fun observeStoryComments(storyId: String, viewerUid: String): Flow<List<FeedComment>> {
        val cleanStoryId = storyId.trim()
        if (cleanStoryId.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        val path = "stories/$cleanStoryId/comments"
        return flow {
            emitAll(
                db.collection("stories")
                    .document(cleanStoryId)
                    .collection("comments")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<FeedComment>()
                            .sortedBy { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, viewerUid) }
            )
        }
    }

    fun observePostComments(postId: String, viewerUid: String): Flow<List<FeedComment>> {
        if (postId.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        val path = "feedPosts/$postId/comments"
        return flow {
            emitAll(
                db.collection("feedPosts")
                    .document(postId)
                    .collection("comments")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<FeedComment>()
                            .sortedBy { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, viewerUid) }
            )
        }
    }

    fun observeVideoPostComments(postId: String, viewerUid: String): Flow<List<FeedComment>> {
        if (postId.isBlank() || viewerUid.isBlank()) return flowOf(emptyList())
        val path = "videoPosts/$postId/comments"
        return flow {
            emitAll(
                db.collection("videoPosts")
                    .document(postId)
                    .collection("comments")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<FeedComment>()
                            .sortedBy { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, viewerUid) }
            )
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
        var docPath = "videoPosts/$postId/comments"
        return try {
            val uid = requireUserId()
            val postRef = db.collection("videoPosts").document(postId)
            val commentRef = postRef.collection("comments").document()
            val commentId = commentRef.id
            docPath = commentRef.path

            val payload = mutableMapOf<String, Any>(
                "postId" to postId,
                "userId" to uid,
                "authorName" to (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40),
                "text" to cleanText,
                "likedByUids" to emptyList<String>(),
                "createdAt" to FieldValue.serverTimestamp()
            )
            val authorPhoto = authorProfile?.allProfilePhotos()?.firstOrNull()
            if (!authorPhoto.isNullOrBlank() && authorPhoto.length <= 180_000) {
                payload["authorPhoto"] = authorPhoto
            }
            val parentCommentId = replyToComment?.id?.trim().orEmpty()
            if (parentCommentId.isNotBlank()) {
                payload["replyToCommentId"] = parentCommentId
                payload["replyToAuthorName"] = replyToComment?.authorName?.trim()?.ifBlank { "Member" }?.take(40) ?: "Member"
                val snippet = replyToComment?.text?.trim()?.take(120).orEmpty()
                if (snippet.isNotBlank()) {
                    payload["replyToText"] = snippet
                }
            }
            val batch = db.batch()
            batch.set(commentRef, payload)
            batch.update(postRef, "commentCount", FieldValue.increment(1L))
            batch.commit().await()
            Result.success(commentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteVideoPostComment(postId: String, commentId: String): Result<Unit> {
        var docPath = "videoPosts/$postId/comments/$commentId"
        return try {
            requireUserId()
            val postRef = db.collection("videoPosts").document(postId)
            val commentRef = postRef.collection("comments").document(commentId)
            docPath = commentRef.path
            val postSnap = runCatching { postRef.get().await() }.getOrNull()
            val currentCount = postSnap?.getLong("commentCount") ?: 0L
            val batch = db.batch()
            batch.delete(commentRef)
            if (currentCount > 0L) {
                batch.update(postRef, "commentCount", FieldValue.increment(-1L))
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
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
        var docPath = "feedPosts"
        return try {
            val uid = requireUserId()
            val postRef = db.collection("feedPosts").document()
            val postId = postRef.id
            docPath = postRef.path

            val mediaType = when {
                preparedVideo != null -> "VIDEO"
                rawPhotos.isNotEmpty() -> "PHOTO"
                else -> "TEXT"
            }

            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val payload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "authorName" to (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40),
                    "mediaType" to mediaType,
                    "caption" to cleanCaption,
                    "likedByUids" to emptyList<String>(),
                    "savedByUids" to emptyList<String>(),
                    "commentCount" to 0L,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                val authorPhoto = authorProfile?.allProfilePhotos()?.firstOrNull()
                if (!authorPhoto.isNullOrBlank() && authorPhoto.length <= 180_000) {
                    payload["authorPhoto"] = authorPhoto
                }
                authorProfile?.country?.trim()?.takeIf { it.isNotBlank() }?.let {
                    payload["authorCountry"] = it.take(80)
                }
                authorProfile?.cityLabel?.trim()?.takeIf { it.isNotBlank() }?.let {
                    payload["authorCity"] = it.take(80)
                }
                if (preparedVideo != null) {
                    val resolvedVideo = resolveVideoForFirestoreOrCloud(
                        prepared = preparedVideo,
                        remotePath = CloudMediaStorageService.buildUserPath(uid, "feed_posts", "$postId.mp4"),
                        onProgress = { onProgress(it * 0.88f) }
                    )
                    if (resolvedVideo.chunks.isNotEmpty()) {
                        uploadChunksToSubcollection(
                            parentCollection = feedPostChunksRef(postId),
                            ownerUid = uid,
                            chunks = resolvedVideo.chunks
                        )
                    }

                    val thumbRes = if (!resolvedVideo.thumbnailUrl.isNullOrBlank()) {
                        ResolvedImageUpload(url = resolvedVideo.thumbnailUrl.take(2048), storagePath = null)
                    } else {
                        resolveThumbnailForFirestoreOrCloud(
                            rawThumbnail = preparedVideo.thumbnailDataUrl,
                            remotePath = CloudMediaStorageService.buildUserPath(uid, "feed_posts", "${postId}_thumb.jpg")
                        )
                    }
                    onProgress(0.95f)

                    if (!resolvedVideo.inlineMediaUrl.isNullOrBlank()) {
                        payload["mediaDataUrl"] = resolvedVideo.inlineMediaUrl
                    }
                    resolvedVideo.storagePath?.let { payload["mediaStoragePath"] = it }
                    payload["mediaMimeType"] = preparedVideo.mimeType.take(80)
                    payload["mediaDurationSec"] = preparedVideo.durationSec.coerceAtLeast(1L)
                    payload["mediaByteSize"] = preparedVideo.sizeBytes.coerceAtLeast(0L)
                    payload["chunkCount"] = resolvedVideo.chunks.size.toLong()
                    if (thumbRes != null && thumbRes.url.isNotBlank() && thumbRes.url.length <= 180_000) {
                        payload["thumbnailDataUrl"] = thumbRes.url
                        thumbRes.storagePath?.let { payload["thumbnailStoragePath"] = it }
                    }
                } else if (rawPhotos.isNotEmpty()) {
                    val perPhotoMaxRawBytes = if (rawPhotos.size == 1) {
                        580_000
                    } else {
                        (480_000 / rawPhotos.size).coerceIn(55_000, 118_000)
                    }
                    val perPhotoMaxChars = if (rawPhotos.size == 1) {
                        CloudMediaStorageService.MAX_INLINE_FIRESTORE_MEDIA_CHARS
                    } else {
                        CloudMediaStorageService.MAX_INLINE_FIRESTORE_PHOTO_LIST_CHARS
                    }
                    val totalPhotos = rawPhotos.size.coerceAtLeast(1).toFloat()
                    val perPhotoProgress = FloatArray(rawPhotos.size)
                    val uploadedItems = coroutineScope {
                        rawPhotos.mapIndexed { idx, rawPhoto ->
                            async(Dispatchers.IO) {
                                resolveImageForFirestoreOrCloud(
                                    rawImage = rawPhoto,
                                    remotePath = CloudMediaStorageService.buildUserPath(uid, "feed_posts", "${postId}_$idx.jpg"),
                                    maxDim = if (rawPhotos.size == 1) 1280 else 860,
                                    maxRawBytes = perPhotoMaxRawBytes,
                                    maxDataUrlChars = perPhotoMaxChars,
                                    onProgress = { fraction ->
                                        perPhotoProgress[idx] = fraction
                                        onProgress((perPhotoProgress.sum() / totalPhotos * 0.94f).coerceIn(0f, 0.94f))
                                    }
                                )
                            }
                        }.awaitAll()
                    }
                    val uploadedUrls = uploadedItems.map { it.url }
                    val uploadedPaths = uploadedItems.map { it.storagePath.orEmpty() }
                    if (uploadedUrls.size == 1) {
                        payload["mediaDataUrl"] = uploadedUrls.first()
                        payload["mediaUrls"] = emptyList<String>()
                        uploadedItems.first().storagePath?.let { payload["mediaStoragePath"] = it }
                    } else {
                        payload["mediaUrls"] = uploadedUrls
                        if (uploadedPaths.any { it.startsWith("users/") }) {
                            payload["mediaStoragePaths"] = uploadedPaths
                        }
                        uploadedItems.firstOrNull()?.storagePath?.let { payload["mediaStoragePath"] = it }
                    }
                    payload["chunkCount"] = 0L
                }
                postRef.set(payload).await()
                onProgress(1f)
                Result.success(postId)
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
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            VideoClipHelper.cleanupPreparedUpload(preparedVideo)
        }
    }

    /**
     * Pins/unpins one of the signed-in user's own feed posts on their public profile.
     * The profile document transaction makes the three-pin limit race-safe across devices.
     */
    suspend fun toggleProfilePostPin(postId: String): Result<Boolean> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) return Result.failure(IllegalArgumentException("Post ID is missing."))
        var docPath = "publicProfiles"
        return try {
            val uid = requireUserId()
            val postRef = db.collection("feedPosts").document(cleanPostId)
            val profileRef = db.collection("publicProfiles").document(uid)
            docPath = profileRef.path
            val isPinned = db.runTransaction { transaction ->
                val postSnapshot = transaction.get(postRef)
                val profileSnapshot = transaction.get(profileRef)
                if (!postSnapshot.exists()) throw IllegalArgumentException("This post no longer exists.")
                if (!profileSnapshot.exists()) throw IllegalStateException("Your profile could not be found. Please reload and try again.")
                val postOwner = postSnapshot.getString("userId").orEmpty()
                    .ifBlank { postSnapshot.getString("authorId").orEmpty() }
                if (postOwner != uid) throw SecurityException("You can only pin your own posts.")
                val currentPins = (profileSnapshot.get("pinnedPostIds") as? List<*>)
                    .orEmpty().filterIsInstance<String>().distinct().take(3)
                val nextPins = if (cleanPostId in currentPins) {
                    currentPins - cleanPostId
                } else {
                    if (currentPins.size >= 3) throw IllegalStateException("You can pin up to 3 posts. Unpin one first.")
                    currentPins + cleanPostId
                }
                transaction.update(
                    profileRef,
                    mapOf(
                        "pinnedPostIds" to nextPins,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                cleanPostId in nextPins
            }.await()
            Result.success(isPinned)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleFeedPostLike(postId: String, currentlyLiked: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Post ID is missing."))
        }
        var docPath = "feedPosts/$cleanPostId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("feedPosts").document(cleanPostId)
            docPath = ref.path
            val op = if (currentlyLiked) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
            ref.update("likedByUids", op).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleFeedPostSave(postId: String, currentlySaved: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Post ID is missing."))
        }
        var docPath = "feedPosts/$cleanPostId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("feedPosts").document(cleanPostId)
            docPath = ref.path
            val op = if (currentlySaved) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
            ref.update("savedByUids", op).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun addStoryComment(
        storyId: String,
        authorProfile: PublicProfile?,
        fallbackName: String?,
        text: String
    ): Result<String> {
        val cleanStoryId = storyId.trim()
        val cleanText = text.trim().take(500)
        if (cleanStoryId.isBlank()) return Result.failure(IllegalArgumentException("Story ID is missing."))
        if (cleanText.isBlank()) return Result.failure(IllegalArgumentException("Comment cannot be empty."))
        var docPath = "stories/$cleanStoryId/comments"
        return try {
            val uid = requireUserId()
            val storyRef = db.collection("stories").document(cleanStoryId)
            val storySnapshot = storyRef.get(Source.SERVER).await()
            if (!storySnapshot.exists()) throw IllegalStateException("This story is no longer available.")
            val expiresAtMs = storySnapshot.getLong("expiresAtMs") ?: 0L
            if (expiresAtMs > 0L && expiresAtMs <= System.currentTimeMillis()) {
                throw IllegalStateException("This story has expired.")
            }
            val commentRef = storyRef.collection("comments").document()
            docPath = commentRef.path
            val payload = mutableMapOf<String, Any>(
                "postId" to cleanStoryId,
                "userId" to uid,
                "authorName" to (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40),
                "text" to cleanText,
                "likedByUids" to emptyList<String>(),
                "createdAt" to FieldValue.serverTimestamp()
            )
            val authorPhoto = authorProfile?.allProfilePhotos()?.firstOrNull()
            if (!authorPhoto.isNullOrBlank() && authorPhoto.length <= 180_000) payload["authorPhoto"] = authorPhoto
            commentRef.set(payload).await()
            Result.success(commentRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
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
        var docPath = "feedPosts/$postId/comments"
        return try {
            val uid = requireUserId()
            val postRef = db.collection("feedPosts").document(postId)
            val commentRef = postRef.collection("comments").document()
            val commentId = commentRef.id

            docPath = commentRef.path
            val payload = mutableMapOf<String, Any>(
                "postId" to postId,
                "userId" to uid,
                "authorName" to (authorProfile?.displayName ?: fallbackName ?: "Kindred Member").take(40),
                "text" to cleanText,
                "likedByUids" to emptyList<String>(),
                "createdAt" to FieldValue.serverTimestamp()
            )
            val authorPhoto = authorProfile?.allProfilePhotos()?.firstOrNull()
            if (!authorPhoto.isNullOrBlank() && authorPhoto.length <= 180_000) {
                payload["authorPhoto"] = authorPhoto
            }
            val parentCommentId = replyToComment?.id?.trim().orEmpty()
            if (parentCommentId.isNotBlank()) {
                payload["replyToCommentId"] = parentCommentId
                payload["replyToAuthorName"] = replyToComment?.authorName?.trim()?.ifBlank { "Member" }?.take(40) ?: "Member"
                val snippet = replyToComment?.text?.trim()?.take(120).orEmpty()
                if (snippet.isNotBlank()) {
                    payload["replyToText"] = snippet
                }
            }
            val batch = db.batch()
            batch.set(commentRef, payload)
            batch.update(postRef, "commentCount", FieldValue.increment(1L))
            batch.commit().await()
            Result.success(commentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteFeedPostComment(postId: String, commentId: String): Result<Unit> {
        var docPath = "feedPosts/$postId/comments/$commentId"
        return try {
            requireUserId()
            val postRef = db.collection("feedPosts").document(postId)
            val commentRef = postRef.collection("comments").document(commentId)
            docPath = commentRef.path
            val postSnap = runCatching { postRef.get().await() }.getOrNull()
            val currentCount = postSnap?.getLong("commentCount") ?: 0L
            val batch = db.batch()
            batch.delete(commentRef)
            if (currentCount > 0L) {
                batch.update(postRef, "commentCount", FieldValue.increment(-1L))
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleCommentLike(postId: String, commentId: String, currentlyLiked: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        val cleanCommentId = commentId.trim()
        if (cleanPostId.isBlank() || cleanCommentId.isBlank()) {
            return Result.failure(IllegalArgumentException("Comment ID is missing."))
        }
        var docPath = "feedPosts/$cleanPostId/comments/$cleanCommentId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("feedPosts").document(cleanPostId).collection("comments").document(cleanCommentId)
            docPath = ref.path
            val op = if (currentlyLiked) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
            ref.update("likedByUids", op).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleVideoCommentLike(postId: String, commentId: String, currentlyLiked: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        val cleanCommentId = commentId.trim()
        if (cleanPostId.isBlank() || cleanCommentId.isBlank()) {
            return Result.failure(IllegalArgumentException("Comment ID is missing."))
        }
        var docPath = "videoPosts/$cleanPostId/comments/$cleanCommentId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("videoPosts").document(cleanPostId).collection("comments").document(cleanCommentId)
            docPath = ref.path
            val op = if (currentlyLiked) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
            ref.update("likedByUids", op).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteFeedPost(postId: String): Result<Unit> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) {
            return Result.failure(IllegalArgumentException("Post ID is missing."))
        }
        var docPath = "feedPosts/$cleanPostId"
        deletedFeedPostIdsFlow.update { it + cleanPostId }
        return try {
            requireUserId()
            val ref = db.collection("feedPosts").document(cleanPostId)
            docPath = ref.path
            val storagePaths = runCatching {
                withTimeoutOrNull(1_500L) { ref.get(Source.DEFAULT).await().extractOwnedStoragePaths() }
            }.getOrNull().orEmpty()
            // Remove comments before deleting parent doc so Firestore rules verifying parent owner succeed.
            deleteSubcollectionDocsBestEffort(ref.collection("comments"))
            ref.delete().await()
            deleteSubcollectionDocsBestEffort(feedPostChunksRef(cleanPostId))
            deleteStoragePathsBestEffort(storagePaths)
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedFeedPostIdsFlow.update { it - cleanPostId }
            throw e
        } catch (e: Exception) {
            deletedFeedPostIdsFlow.update { it - cleanPostId }
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Admin Moderation ---

    /**
     * Append-only audit trail for privileged moderator/admin actions. Written best-effort so a
     * logging failure never blocks the moderation action itself; the collection is admin-read
     * only per firestore.rules and documents are never updated or deleted by clients.
     */
    private suspend fun writeAdminActivityLog(
        action: String,
        targetUid: String = "",
        contentId: String = "",
        contentType: String = "",
        reason: String = "",
        details: String = "",
        relatedReportId: String? = null
    ) {
        runCatching {
            db.collection("adminActivityLog").add(
                mapOf(
                    "actorUid" to (auth.currentUser?.uid ?: ""),
                    "actorEmail" to (auth.currentUser?.email?.take(200) ?: ""),
                    "action" to action,
                    "targetUid" to targetUid.take(128),
                    "contentId" to contentId.take(128),
                    "contentType" to contentType.take(24),
                    "reason" to reason.trim().take(200),
                    "details" to details.trim().take(500),
                    "relatedReportId" to relatedReportId?.take(128),
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }.onFailure { err ->
            Log.w("KindredAdminAudit", "Failed to write admin activity log entry", err)
        }
    }

    fun observeAdminActivityLog(viewerUid: String, isAdmin: Boolean): Flow<List<AdminActivityLogRecord>> {
        if (!isAdmin || viewerUid.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                db.collection("adminActivityLog")
                    .orderBy("createdAt", Query.Direction.DESCENDING)
                    .limit(200L)
                    .snapshots()
                    .map { snap -> snap.toObjectsSafe<AdminActivityLogRecord>() }
                    .catch { error ->
                        handleStreamError(error, OperationType.LIST, "adminActivityLog", viewerUid)
                        emit(emptyList())
                    }
            )
        }
    }

    suspend fun checkIsAdmin(email: String?): Boolean {
        val currentUser = auth.currentUser ?: return false
        val uid = currentUser.uid
        if (
            email != null &&
            email.equals(KindredConstants.ADMIN_EMAIL, ignoreCase = true) &&
            currentUser.isEmailVerified
        ) {
            return true
        }
        return runCatching {
            db.collection("admins").document(uid).get().await().exists() ||
                db.collection("moderators").document(uid).get().await().exists()
        }.getOrDefault(false)
    }

    fun observeAdminReports(viewerUid: String, isAdmin: Boolean): Flow<List<ReportRecord>> {
        if (!isAdmin || viewerUid.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                db.collection("reports")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<ReportRecord>()
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "reports", viewerUid) }
            )
        }
    }

    fun observeAllProfilesForAdmin(viewerUid: String, isAdmin: Boolean): Flow<List<PublicProfile>> {
        if (!isAdmin || viewerUid.isBlank()) return flowOf(emptyList())
        return flow {
            emitAll(
                db.collection("publicProfiles")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<PublicProfile>()
                    }
                    .catch { handleStreamError(it, OperationType.LIST, "publicProfiles", viewerUid) }
            )
        }
    }

    suspend fun updateReportStatus(reportId: String, status: String): Result<Unit> {
        var docPath = "reports/$reportId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("reports").document(reportId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "status" to status,
                    "resolvedBy" to uid,
                    "resolvedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            if (status == "RESOLVED" || status == "DISMISSED") {
                writeAdminActivityLog(
                    action = if (status == "RESOLVED") "RESOLVE_REPORT" else "DISMISS_REPORT",
                    contentId = reportId,
                    contentType = "REPORT"
                )
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun setUserSuspendedByAdmin(targetUserId: String, suspended: Boolean): Result<Unit> {
        var docPath = "publicProfiles/$targetUserId"
        return try {
            requireUserId()
            val ref = db.collection("publicProfiles").document(targetUserId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "suspended" to suspended,
                    "discoverable" to !suspended,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            writeAdminActivityLog(
                action = if (suspended) "SUSPEND_USER" else "REINSTATE_USER",
                targetUid = targetUserId,
                contentType = "MEMBER"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    fun observeModerationNotices(userId: String): Flow<List<ModerationNoticeRecord>> {
        if (userId.isBlank()) return flowOf(emptyList())
        val path = "users/$userId/moderationNotices"
        return flow {
            emitAll(
                db.collection("users")
                    .document(userId)
                    .collection("moderationNotices")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<ModerationNoticeRecord>()
                            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, userId) }
            )
        }
    }

    fun observeDismissedActivityIds(userId: String): Flow<Set<String>> {
        if (userId.isBlank()) return flowOf(emptySet())
        val path = "users/$userId/dismissedActivity"
        return flow {
            emitAll(
                db.collection("users")
                    .document(userId)
                    .collection("dismissedActivity")
                    .snapshots()
                    .map { snap -> snap.documents.map { it.id }.toSet() }
                    .catch { handleStreamError(it, OperationType.LIST, path, userId) }
            )
        }
    }

    suspend fun dismissActivity(userId: String, activityId: String): Result<Unit> {
        val cleanUid = userId.trim()
        val cleanActivityId = activityId.trim()
        if (cleanUid.isBlank() || cleanActivityId.isBlank()) {
            return Result.success(Unit)
        }
        var docPath = "users/$cleanUid/dismissedActivity/$cleanActivityId"
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot dismiss another user's activity."))
            }
            val ref = db.collection("users")
                .document(cleanUid)
                .collection("dismissedActivity")
                .document(cleanActivityId)
            docPath = ref.path
            ref.set(
                mapOf(
                    "userId" to cleanUid,
                    "activityId" to cleanActivityId,
                    "dismissedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun dismissAllActivities(userId: String, activityIds: List<String>): Result<Unit> {
        val cleanUid = userId.trim()
        val ids = activityIds.map { it.trim() }
            .filter { it.isNotBlank() && !it.contains('/') && it.length <= 200 }
            .distinct()
        if (cleanUid.isBlank() || ids.isEmpty()) return Result.success(Unit)
        val docPath = "users/$cleanUid/dismissedActivity"
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot dismiss another user's activity."))
            }
            ids.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { cleanActivityId ->
                    val ref = db.collection("users")
                        .document(cleanUid)
                        .collection("dismissedActivity")
                        .document(cleanActivityId)
                    batch.set(
                        ref,
                        mapOf(
                            "userId" to cleanUid,
                            "activityId" to cleanActivityId,
                            "dismissedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun markModerationNoticeRead(userId: String, noticeId: String): Result<Unit> {
        val cleanUid = userId.trim()
        val cleanNoticeId = noticeId.trim()
        if (cleanUid.isBlank() || cleanNoticeId.isBlank()) {
            return Result.success(Unit)
        }
        var docPath = "users/$cleanUid/moderationNotices/$cleanNoticeId"
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot mark another user's notice read."))
            }
            val ref = db.collection("users").document(cleanUid).collection("moderationNotices").document(cleanNoticeId)
            docPath = ref.path
            ref.update("read", true).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun markAllModerationNoticesRead(userId: String, noticeIds: List<String>): Result<Unit> {
        val cleanUid = userId.trim()
        val ids = noticeIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleanUid.isBlank() || ids.isEmpty()) return Result.success(Unit)
        var docPath = "users/$cleanUid/moderationNotices"
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot update another user's notices."))
            }
            ids.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { noticeId ->
                    val ref = db.collection("users").document(cleanUid).collection("moderationNotices").document(noticeId)
                    batch.update(ref, "read", true)
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    private suspend fun sendModerationNotice(
        targetUid: String,
        moderatorUid: String,
        contentType: String,
        contentId: String,
        contentPreview: String,
        reason: String,
        details: String
    ) {
        if (targetUid.isBlank() || contentId.isBlank()) return
        val cleanReason = reason.trim().ifBlank { "Community guideline violation" }.let {
            if (it.length < 2) "Guideline violation" else it.take(120)
        }
        val cleanDetails = details.trim().take(500)
        val cleanPreview = contentPreview.trim().take(200)

        val noticeRef = db.collection("users")
            .document(targetUid)
            .collection("moderationNotices")
            .document()

        val payload = mutableMapOf<String, Any>(
            "targetUid" to targetUid,
            "moderatorUid" to moderatorUid,
            "contentType" to contentType,
            "contentId" to contentId,
            "reason" to cleanReason,
            "read" to false,
            "createdAt" to FieldValue.serverTimestamp()
        )
        if (cleanPreview.isNotBlank()) {
            payload["contentPreview"] = cleanPreview
        }
        if (cleanDetails.isNotBlank()) {
            payload["details"] = cleanDetails
        }
        noticeRef.set(payload).await()
    }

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
        var docPath = "feedPosts/$cleanPostId"
        deletedFeedPostIdsFlow.update { it + cleanPostId }
        return try {
            val modUid = requireUserId()
            if (!checkIsAdmin(auth.currentUser?.email)) {
                deletedFeedPostIdsFlow.update { it - cleanPostId }
                return Result.failure(SecurityException("Moderator privileges are required."))
            }
            val ref = db.collection("feedPosts").document(cleanPostId)
            docPath = ref.path
            val snap = runCatching { withTimeoutOrNull(2_000L) { ref.get(Source.DEFAULT).await() } }.getOrNull()
            val targetUid = post.userId.ifBlank { post.authorId }.ifBlank { snap?.getString("userId").orEmpty() }.trim()
            val preview = post.caption.ifBlank { snap?.getString("caption").orEmpty() }.trim()

            deleteSubcollectionDocsBestEffort(ref.collection("comments"))
            ref.delete().await()
            deleteSubcollectionDocsBestEffort(feedPostChunksRef(cleanPostId))

            if (targetUid.isNotBlank()) {
                docPath = "users/$targetUid/moderationNotices"
                sendModerationNotice(
                    targetUid = targetUid,
                    moderatorUid = modUid,
                    contentType = "POST",
                    contentId = cleanPostId,
                    contentPreview = preview,
                    reason = cleanReason,
                    details = details
                )
            }
            writeAdminActivityLog(
                action = "DELETE_POST",
                targetUid = targetUid,
                contentId = cleanPostId,
                contentType = "POST",
                reason = cleanReason,
                details = details,
                relatedReportId = relatedReportId
            )
            if (!relatedReportId.isNullOrBlank()) {
                runCatching { updateReportStatus(relatedReportId, "RESOLVED") }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedFeedPostIdsFlow.update { it - cleanPostId }
            throw e
        } catch (e: Exception) {
            deletedFeedPostIdsFlow.update { it - cleanPostId }
            handleFirestoreError(e, OperationType.DELETE, docPath)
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
        var docPath = "videoPosts/$cleanPostId"
        deletedVideoPostIdsFlow.update { it + cleanPostId }
        return try {
            val modUid = requireUserId()
            if (!checkIsAdmin(auth.currentUser?.email)) {
                deletedVideoPostIdsFlow.update { it - cleanPostId }
                return Result.failure(SecurityException("Moderator privileges are required."))
            }
            val ref = db.collection("videoPosts").document(cleanPostId)
            docPath = ref.path
            val snap = runCatching { withTimeoutOrNull(2_000L) { ref.get(Source.DEFAULT).await() } }.getOrNull()
            val targetUid = reel.userId.ifBlank { snap?.getString("userId").orEmpty() }.trim()
            val preview = reel.caption.ifBlank { snap?.getString("caption").orEmpty() }.trim()

            deleteSubcollectionDocsBestEffort(ref.collection("comments"))
            ref.delete().await()
            deleteSubcollectionDocsBestEffort(videoPostChunksRef(cleanPostId))

            if (targetUid.isNotBlank()) {
                docPath = "users/$targetUid/moderationNotices"
                sendModerationNotice(
                    targetUid = targetUid,
                    moderatorUid = modUid,
                    contentType = "REEL",
                    contentId = cleanPostId,
                    contentPreview = preview,
                    reason = cleanReason,
                    details = details
                )
            }
            writeAdminActivityLog(
                action = "DELETE_REEL",
                targetUid = targetUid,
                contentId = cleanPostId,
                contentType = "REEL",
                reason = cleanReason,
                details = details,
                relatedReportId = relatedReportId
            )
            if (!relatedReportId.isNullOrBlank()) {
                runCatching { updateReportStatus(relatedReportId, "RESOLVED") }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedVideoPostIdsFlow.update { it - cleanPostId }
            throw e
        } catch (e: Exception) {
            deletedVideoPostIdsFlow.update { it - cleanPostId }
            handleFirestoreError(e, OperationType.DELETE, docPath)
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
        var docPath = "stories/$cleanStoryId"
        deletedStoryIdsFlow.update { it + cleanStoryId }
        return try {
            val modUid = requireUserId()
            if (!checkIsAdmin(auth.currentUser?.email)) {
                deletedStoryIdsFlow.update { it - cleanStoryId }
                return Result.failure(SecurityException("Moderator privileges are required."))
            }
            val ref = db.collection("stories").document(cleanStoryId)
            docPath = ref.path
            val snap = runCatching { withTimeoutOrNull(2_000L) { ref.get(Source.DEFAULT).await() } }.getOrNull()
            val targetUid = story.userId.ifBlank { snap?.getString("userId").orEmpty() }.trim()
            val preview = story.caption.orEmpty().ifBlank { snap?.getString("caption").orEmpty() }.trim()

            ref.delete().await()
            deleteSubcollectionDocsBestEffort(storyChunksRef(cleanStoryId))

            if (targetUid.isNotBlank()) {
                docPath = "users/$targetUid/moderationNotices"
                sendModerationNotice(
                    targetUid = targetUid,
                    moderatorUid = modUid,
                    contentType = "STORY",
                    contentId = cleanStoryId,
                    contentPreview = preview,
                    reason = cleanReason,
                    details = details
                )
            }
            writeAdminActivityLog(
                action = "DELETE_STORY",
                targetUid = targetUid,
                contentId = cleanStoryId,
                contentType = "STORY",
                reason = cleanReason,
                details = details
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            deletedStoryIdsFlow.update { it - cleanStoryId }
            throw e
        } catch (e: Exception) {
            deletedStoryIdsFlow.update { it - cleanStoryId }
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Delete Account & Personal Data ---

    /** Deletes child collections that Firestore does not cascade when a parent document is removed. */
    private suspend fun deleteChildCollectionsBestEffort(parent: DocumentSnapshot, names: List<String>) {
        names.forEach { name ->
            runCatching {
                val docs = parent.reference.collection(name).limit(400).get().await().documents
                if (docs.isNotEmpty()) {
                    val batch = db.batch()
                    docs.forEach { batch.delete(it.reference) }
                    batch.commit().await()
                }
            }
        }
    }

    suspend fun deleteAccountAndData(): Result<Unit> {
        var docPath = "users"
        return try {
            val currentUser = auth.currentUser
                ?: return Result.failure(IllegalStateException("No signed-in account found."))
            val uid = currentUser.uid
            val ownedStoragePaths = linkedSetOf<String>()

            // Delete subcollections & public docs owned by user
            runCatching {
                val favs = db.collection("users").document(uid).collection("favorites").get().await()
                val tokens = db.collection("users").document(uid).collection("fcmTokens").get().await()
                val vids = db.collection("publicProfiles").document(uid).collection("videos").get().await()
                val verificationRef = db.collection("users").document(uid).collection("verifications").document("current")
                val verificationSnap = runCatching { verificationRef.get().await() }.getOrNull()
                verificationSnap?.getString("selfieStoragePath")?.trim()?.takeIf { it.isNotBlank() }?.let {
                    ownedStoragePaths += it
                }
                vids.documents.forEach { ownedStoragePaths += it.extractOwnedStoragePaths() }
                vids.documents.forEach { deleteChildCollectionsBestEffort(it, listOf("mediaChunks")) }
                val batch = db.batch()
                favs.documents.forEach { batch.delete(it.reference) }
                tokens.documents.forEach { batch.delete(it.reference) }
                vids.documents.forEach { batch.delete(it.reference) }
                batch.delete(verificationRef)
                batch.commit().await()
            }

            runCatching {
                val stories = db.collection("stories").whereEqualTo("userId", uid).get().await()
                val videoPosts = db.collection("videoPosts").whereEqualTo("userId", uid).get().await()
                val feedPosts = db.collection("feedPosts").whereEqualTo("userId", uid).get().await()
                val highlights = db.collection("highlights").whereEqualTo("userId", uid).get().await()
                val followingDocs = db.collection("follows").whereEqualTo("followerUid", uid).get().await()
                val followerDocs = db.collection("follows").whereEqualTo("followingUid", uid).get().await()
                stories.documents.forEach { ownedStoragePaths += it.extractOwnedStoragePaths() }
                videoPosts.documents.forEach { ownedStoragePaths += it.extractOwnedStoragePaths() }
                feedPosts.documents.forEach { ownedStoragePaths += it.extractOwnedStoragePaths() }
                highlights.documents.forEach { doc ->
                    doc.getString("coverStoragePath")?.trim()?.takeIf { it.isNotBlank() }?.let {
                        ownedStoragePaths += it
                    }
                    (doc.get("storyItems") as? List<*>)?.forEach { raw ->
                        val map = raw as? Map<*, *> ?: return@forEach
                        (map["mediaStoragePath"] as? String)?.trim()?.takeIf { it.isNotBlank() }?.let {
                            ownedStoragePaths += it
                        }
                        (map["thumbnailStoragePath"] as? String)?.trim()?.takeIf { it.isNotBlank() }?.let {
                            ownedStoragePaths += it
                        }
                    }
                }
                stories.documents.forEach { deleteChildCollectionsBestEffort(it, listOf("mediaChunks")) }
                videoPosts.documents.forEach { deleteChildCollectionsBestEffort(it, listOf("mediaChunks", "comments")) }
                feedPosts.documents.forEach { deleteChildCollectionsBestEffort(it, listOf("mediaChunks", "comments")) }
                val batch = db.batch()
                stories.documents.forEach { batch.delete(it.reference) }
                videoPosts.documents.forEach { batch.delete(it.reference) }
                feedPosts.documents.forEach { batch.delete(it.reference) }
                highlights.documents.forEach { batch.delete(it.reference) }
                followingDocs.documents.forEach { batch.delete(it.reference) }
                followerDocs.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }

            // Clean up GeoCells & collect profile photo storage paths before removing publicProfile
            runCatching {
                val pubSnap = db.collection("publicProfiles").document(uid).get().await()
                if (pubSnap.exists()) {
                    pubSnap.getString("photoStoragePath")?.trim()?.takeIf { it.isNotBlank() }?.let {
                        ownedStoragePaths += it
                    }
                    (pubSnap.get("photoStoragePaths") as? List<*>)?.forEach { item ->
                        (item as? String)?.trim()?.takeIf { it.isNotBlank() }?.let { ownedStoragePaths += it }
                    }
                    val g3 = pubSnap.getString("geohash3").orEmpty()
                    val g4 = pubSnap.getString("geohash4").orEmpty()
                    if (g3.length == 3) {
                        db.collection("geoCells").document(g3).collection("profiles").document(uid).delete().await()
                    }
                    if (g4.length == 4) {
                        db.collection("geoCells").document(g4).collection("profiles").document(uid).delete().await()
                    }
                    val username = pubSnap.getString("username").orEmpty().trim()
                    if (username.isNotBlank()) {
                        runCatching {
                            db.collection("usernames").document(username).delete().await()
                        }
                    }
                }
            }

            // Remove the account's social-graph rows. These are best-effort: a failure here must
            // never block deletion of the account and its media.
            runCatching {
                val socialQueries = listOf(
                    db.collection("swipes").whereEqualTo("fromUserId", uid),
                    db.collection("blocks").whereEqualTo("blockerUid", uid),
                    db.collection("profileViews").whereEqualTo("viewerUid", uid),
                    db.collection("profileViews").whereEqualTo("targetUid", uid),
                    db.collection("profileLikes").whereEqualTo("fromUid", uid),
                    db.collection("friendRequests").whereEqualTo("fromUid", uid),
                    db.collection("friendRequests").whereEqualTo("toUid", uid),
                    db.collection("friendships").whereArrayContains("participantUids", uid)
                )
                socialQueries.forEach { query ->
                    runCatching {
                        val docs = query.limit(400).get().await().documents
                        if (docs.isNotEmpty()) {
                            val batch = db.batch()
                            docs.forEach { batch.delete(it.reference) }
                            batch.commit().await()
                        }
                    }
                }
            }

            // Delete the messages this account sent. The conversation itself is retained for the
            // other participant; rules allow a sender to delete their own messages.
            runCatching {
                val matches = db.collection("matches")
                    .whereArrayContains("participantUids", uid)
                    .limit(100)
                    .get()
                    .await()
                matches.documents.forEach { match ->
                    runCatching {
                        val sent = db.collection("matches").document(match.id)
                            .collection("messages")
                            .whereEqualTo("senderId", uid)
                            .limit(300)
                            .get()
                            .await()
                        if (sent.documents.isNotEmpty()) {
                            sent.documents.forEach { deleteChildCollectionsBestEffort(it, listOf("mediaChunks")) }
                            val batch = db.batch()
                            sent.documents.forEach { batch.delete(it.reference) }
                            batch.commit().await()
                        }
                    }
                }
            }

            // Delete cloud media while Firebase ID token is still valid before deleting the auth user
            val ownedPathsToDelete = ownedStoragePaths.filter {
                KindredMediaConfig.isOwnedStoragePath(uid, it)
            }
            deleteStoragePathsBestEffort(ownedPathsToDelete, timeoutMs = 10_000L)

            val rootBatch = db.batch()
            docPath = "users/$uid"
            rootBatch.delete(db.collection("users").document(uid))
            rootBatch.delete(db.collection("publicProfiles").document(uid))
            rootBatch.delete(db.collection("presence").document(uid))
            rootBatch.commit().await()

            currentUser.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Profile Verification & Blue Tick Billing ---

    private fun verificationDocRef(userId: String) =
        db.collection("users").document(userId).collection("verifications").document("current")

    fun observeMyVerification(userId: String): Flow<ProfileVerificationRecord?> {
        if (userId.isBlank()) return flowOf(null)
        val path = "users/$userId/verifications/current"
        return flow {
            emitAll(
                verificationDocRef(userId)
                    .snapshots()
                    .map { snap ->
                        if (snap.exists()) snap.toObjectSafe<ProfileVerificationRecord>() else null
                    }
                    .catch { error ->
                        handleStreamError(error, OperationType.GET, path, userId)
                        emit(null)
                    }
            )
        }
    }

    fun observeAllVerificationsForAdmin(expectedUid: String, isAdmin: Boolean): Flow<List<ProfileVerificationRecord>> {
        if (!isAdmin || expectedUid.isBlank()) return flowOf(emptyList())
        val path = "collectionGroup/verifications"
        return flow {
            emitAll(
                db.collectionGroup("verifications")
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<ProfileVerificationRecord>()
                            .filter { it.userId.isNotBlank() }
                            .sortedByDescending { it.updatedAt ?: Timestamp(0, 0) }
                    }
                    .catch { error ->
                        handleStreamError(error, OperationType.LIST, path, expectedUid)
                        emit(emptyList())
                    }
            )
        }
    }

    private fun buildBaseVerificationPayload(
        uid: String,
        existing: ProfileVerificationRecord?
    ): MutableMap<String, Any> {
        val map = mutableMapOf<String, Any>(
            "userId" to uid,
            "phoneVerified" to (existing?.phoneVerified ?: false),
            "selfieCaptured" to (existing?.selfieCaptured ?: false),
            "paymentStatus" to (existing?.paymentStatus?.takeIf { it in listOf("NONE", "ACTIVE", "EXPIRED") } ?: "NONE"),
            "verificationStatus" to (existing?.verificationStatus?.takeIf { it in listOf("UNVERIFIED", "IN_PROGRESS", "VERIFIED") } ?: "UNVERIFIED"),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        existing?.phoneNumberMasked?.takeIf { it.isNotBlank() }?.let { map["phoneNumberMasked"] = it.take(32) }
        existing?.phoneVerifiedAt?.let { map["phoneVerifiedAt"] = it }
        existing?.selfieDataUrl?.takeIf { it.isNotBlank() }?.let { map["selfieDataUrl"] = it }
        existing?.selfieStoragePath?.takeIf { it.isNotBlank() }?.let { map["selfieStoragePath"] = it }
        existing?.selfieCapturedAt?.let { map["selfieCapturedAt"] = it }
        existing?.planId?.takeIf { it.isNotBlank() }?.let { map["planId"] = it }
        existing?.planTitle?.takeIf { it.isNotBlank() }?.let { map["planTitle"] = it.take(60) }
        existing?.planPriceDisplay?.takeIf { it.isNotBlank() }?.let { map["planPriceDisplay"] = it.take(40) }
        existing?.billingProductId?.takeIf { it.isNotBlank() }?.let { map["billingProductId"] = it.take(80) }
        existing?.billingPurchaseToken?.takeIf { it.isNotBlank() }?.let { map["billingPurchaseToken"] = it.take(512) }
        existing?.billingOrderId?.takeIf { it.isNotBlank() }?.let { map["billingOrderId"] = it.take(128) }
        if ((existing?.paidUntilMs ?: 0L) > 0L) {
            map["paidUntilMs"] = existing!!.paidUntilMs
        }
        return map
    }

    suspend fun savePhoneVerification(userId: String, phoneMasked: String): Result<Unit> {
        val cleanUid = userId.trim()
        val cleanMasked = phoneMasked.trim().take(32)
        if (cleanUid.isBlank()) return Result.failure(IllegalArgumentException("User ID missing."))
        var docPath = "users/$cleanUid/verifications/current"
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot modify another user's verification."))
            }
            val ref = verificationDocRef(uid)
            docPath = ref.path
            val existing = runCatching { ref.get(Source.DEFAULT).await().toObjectSafe<ProfileVerificationRecord>() }.getOrNull()
            val payload = buildBaseVerificationPayload(uid, existing)
            payload["phoneVerified"] = true
            payload["phoneNumberMasked"] = cleanMasked
            payload["phoneVerifiedAt"] = FieldValue.serverTimestamp()
            if (payload["verificationStatus"] == "UNVERIFIED") {
                payload["verificationStatus"] = "IN_PROGRESS"
            }
            payload["updatedAt"] = FieldValue.serverTimestamp()
            ref.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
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
        var docPath = "users/$cleanUid/verifications/current"
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot modify another user's verification."))
            }
            val ts = System.currentTimeMillis()
            val resolved = resolveImageForFirestoreOrCloud(
                rawImage = rawSelfieDataUrl,
                remotePath = "users/$uid/verification/selfie_$ts.jpg",
                maxDim = 768,
                maxRawBytes = 320_000,
                maxDataUrlChars = 480_000,
                onProgress = onProgress
            )
            val ref = verificationDocRef(uid)
            docPath = ref.path
            val existing = runCatching { ref.get(Source.DEFAULT).await().toObjectSafe<ProfileVerificationRecord>() }.getOrNull()
            val payload = buildBaseVerificationPayload(uid, existing)
            payload["selfieCaptured"] = true
            payload["selfieDataUrl"] = resolved.url
            resolved.storagePath?.takeIf { it.isNotBlank() }?.let { payload["selfieStoragePath"] = it }
            payload["selfieCapturedAt"] = FieldValue.serverTimestamp()
            if (payload["verificationStatus"] == "UNVERIFIED") {
                payload["verificationStatus"] = "IN_PROGRESS"
            }
            payload["updatedAt"] = FieldValue.serverTimestamp()
            ref.set(payload).await()
            Result.success(resolved.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun activateBlueTickSubscription(
        userId: String,
        plan: BlueTickPlan,
        priceDisplay: String,
        purchaseToken: String,
        orderId: String
    ): Result<Unit> {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank()) return Result.failure(IllegalArgumentException("User ID missing."))
        var docPath = "users/$cleanUid/verifications/current"
        return try {
            val uid = requireUserId()
            if (uid != cleanUid) {
                return Result.failure(SecurityException("Cannot activate verification for another user."))
            }
            val isAdmin = checkIsAdmin(auth.currentUser?.email)
            if (!isAdmin && (purchaseToken.isBlank() || orderId.isBlank())) {
                return Result.failure(IllegalArgumentException("Google Play purchase token is required for subscription activation."))
            }
            val verifRef = verificationDocRef(uid)
            val existingSnap = runCatching { verifRef.get(Source.SERVER).await() }
                .getOrElse { verifRef.get(Source.DEFAULT).await() }
            val existing = if (existingSnap.exists()) existingSnap.toObjectSafe<ProfileVerificationRecord>() else null
            if (existing == null || !existing.phoneVerified || !existing.selfieCaptured) {
                return Result.failure(
                    IllegalStateException("Complete phone verification and live selfie capture before activating your Blue Tick.")
                )
            }

            val pubRef = db.collection("publicProfiles").document(uid)
            docPath = pubRef.path
            val pubSnap = runCatching { pubRef.get(Source.SERVER).await() }
                .getOrElse { pubRef.get(Source.DEFAULT).await() }
            val existingPublic = pubSnap.toObjectSafe<PublicProfile>()
                ?: return Result.failure(IllegalStateException("Complete your profile setup before activating verification."))

            val batch = db.batch()
            val payload = buildBaseVerificationPayload(uid, existing)
            val nowMs = System.currentTimeMillis()
            val paidUntil = nowMs + plan.durationMs
            payload["planId"] = plan.planId
            payload["planTitle"] = if (isAdmin) "Moderator Verified (Free)" else plan.title.take(60)
            payload["planPriceDisplay"] = if (isAdmin) "Free" else priceDisplay.ifBlank { plan.defaultPriceDisplay }.take(40)
            payload["billingProductId"] = if (isAdmin) "moderator_free" else plan.productId.take(80)
            payload["billingPurchaseToken"] = if (isAdmin) "MODERATOR_AUTO_VERIFIED" else purchaseToken.take(512)
            payload["billingOrderId"] = if (isAdmin) "MODERATOR_FREE" else orderId.take(128)
            payload["paymentStatus"] = if (isAdmin) "MODERATOR_VERIFIED" else "ACTIVE"
            // Paid plans are reviewed by an admin; only the moderator path auto-approves.
            payload["verificationStatus"] = if (isAdmin) "VERIFIED" else "IN_PROGRESS"
            payload["paidUntilMs"] = paidUntil
            payload["updatedAt"] = FieldValue.serverTimestamp()

            batch.set(verifRef, payload)
            if (isAdmin) {
                batch.update(
                    pubRef,
                    mapOf(
                        "isVerified" to true,
                        "verifiedTier" to plan.tier,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                // Sync existing GeoCells so the verified badge shows up in Explore & Nearby too.
                listOf(existingPublic.geohash3, existingPublic.geohash4)
                    .filter { it.length in 3..6 }
                    .distinct()
                    .forEach { cellId ->
                        val cellRef = db.collection("geoCells").document(cellId).collection("profiles").document(uid)
                        val cellSnap = runCatching { cellRef.get(Source.DEFAULT).await() }.getOrNull()
                        if (cellSnap != null && cellSnap.exists()) {
                            batch.update(
                                cellRef,
                                mapOf(
                                    "isVerified" to true,
                                    "verifiedTier" to plan.tier,
                                    "updatedAt" to FieldValue.serverTimestamp()
                                )
                            )
                        }
                    }
            }

            batch.commit().await()
            if (isAdmin) {
                writeAdminActivityLog(
                    action = "GRANT_VERIFICATION",
                    targetUid = uid,
                    contentType = "MEMBER",
                    reason = "Moderator Verified (Free)"
                )
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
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
        var docPath = "publicProfiles/$cleanTargetUid"
        return try {
            val adminUid = requireUserId()
            if (!checkIsAdmin(auth.currentUser?.email)) {
                return Result.failure(SecurityException("Admin privileges are required."))
            }
            if (cleanTargetUid == adminUid) {
                return Result.failure(
                    IllegalStateException("Admins cannot self-approve their own Blue Tick via admin override; complete verification steps normally.")
                )
            }
            val pubRef = db.collection("publicProfiles").document(cleanTargetUid)
            val pubSnap = runCatching { pubRef.get(Source.DEFAULT).await() }.getOrNull()
            if (pubSnap?.getBoolean("isTestAccount") == true || !pubSnap?.getString("testCommunityId").isNullOrBlank()) {
                return Result.failure(
                    IllegalStateException("Test community accounts cannot hold verification badges.")
                )
            }
            val verifRef = verificationDocRef(cleanTargetUid)
            val resolvedTier = if (verified) {
                BlueTickPlan.fromTier(tier).tier
            } else {
                ""
            }
            val verifSnap = runCatching { verifRef.get(Source.DEFAULT).await() }.getOrNull()
            val batch = db.batch()
            batch.update(
                pubRef,
                mapOf(
                    "isVerified" to verified,
                    "verifiedTier" to resolvedTier,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            if (verifSnap != null && verifSnap.exists()) {
                batch.update(
                    verifRef,
                    mapOf(
                        "verificationStatus" to if (verified) "VERIFIED" else "REVOKED",
                        "paymentStatus" to if (verified) "ACTIVE" else "EXPIRED",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }

            // Keep the Explore/Nearby GeoCell mirror in step with the admin decision.
            listOf(pubSnap?.getString("geohash3"), pubSnap?.getString("geohash4"))
                .mapNotNull { it?.takeIf { value -> value.length in 3..6 } }
                .distinct()
                .forEach { cellId ->
                    val cellRef = db.collection("geoCells").document(cellId).collection("profiles").document(cleanTargetUid)
                    val cellSnap = runCatching { cellRef.get(Source.DEFAULT).await() }.getOrNull()
                    if (cellSnap != null && cellSnap.exists()) {
                        batch.update(
                            cellRef,
                            mapOf(
                                "isVerified" to verified,
                                "verifiedTier" to resolvedTier,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    }
                }
            batch.commit().await()
            writeAdminActivityLog(
                action = if (verified) "GRANT_VERIFICATION" else "REVOKE_VERIFICATION",
                targetUid = cleanTargetUid,
                contentType = "MEMBER",
                reason = if (verified) "tier:$resolvedTier" else ""
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    // Convenience reference accessors for chunk resolution in UI
    fun messageMediaChunksRef(matchId: String, messageId: String): CollectionReference =
        db.collection("matches").document(matchId).collection("messages").document(messageId).collection("mediaChunks")

    fun profileVideoChunksRef(userId: String, videoId: String): CollectionReference =
        db.collection("publicProfiles").document(userId).collection("videos").document(videoId).collection("mediaChunks")

    fun storyChunksRef(storyId: String): CollectionReference =
        db.collection("stories").document(storyId).collection("mediaChunks")

    fun videoPostChunksRef(postId: String): CollectionReference =
        db.collection("videoPosts").document(postId).collection("mediaChunks")

    fun feedPostChunksRef(postId: String): CollectionReference =
        db.collection("feedPosts").document(postId).collection("mediaChunks")

    companion object {
        private const val FEED_PAGE_SIZE = 15L
        private const val MAX_FEED_PAGE_SIZE = 150L
        private const val ACTIVE_PRESENCE_PAGE_SIZE = 30L
        private const val STORY_PAGE_SIZE = 20L
        private const val VIDEO_PAGE_SIZE = 15L
    }
}

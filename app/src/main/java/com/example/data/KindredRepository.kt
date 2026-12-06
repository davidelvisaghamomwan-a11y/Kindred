package com.example.data

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.model.BlockRecord
import com.example.model.CallAudioChunk
import com.example.model.CallSession
import com.example.model.CallVideoFrame
import com.example.model.ChatMessage
import com.example.model.KindredConstants
import com.example.model.MatchRecord
import com.example.model.PrivateUser
import com.example.model.PublicProfile
import com.example.model.SwipeRecord
import com.example.model.TypingStatus
import com.example.model.UserPresence
import com.example.model.VisibilityLevel
import com.example.notifications.KindredNotificationHelper
import com.example.service.GeoHashMatchingService
import com.example.util.GeoHashUtils
import com.example.util.ImageCompressor
import com.example.util.LocationAndGeoHelper
import com.example.util.MediaImageHelper
import com.example.util.PreparedVideoUpload
import com.example.util.ProfilePhotoAudit
import com.example.util.ProfilePhotoAuditReport
import com.example.util.ProfilePhotoPersistence
import com.example.util.UsernameUtils
import com.example.util.UsernameValidationResult
import com.example.util.VideoClipHelper
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

private const val PROFILE_PHOTO_MAX_DIM = 1080
private const val PROFILE_PHOTO_JPEG_QUALITY = 75
private const val PROFILE_PHOTO_CLEANUP_TIMEOUT_MS = 20_000L

data class ProfilePhotoCleanupReport(
    val uid: String,
    val cleaned: Boolean,
    val activePhotoUrl: String?,
    val activeStoragePath: String?,
    val removedRefsCount: Int,
    val removedOrphanedPathsCount: Int,
    val backupFilePath: String?,
    val audit: ProfilePhotoAuditReport
)

/**
 * Primary social, profile, discovery, calling, and messaging repository backed exclusively
 * by Cloudflare D1 ([KindredD1ApiClient]) and Cloudflare R2 ([CloudMediaStorageService]).
 * Firebase Authentication remains the identity source; zero Firestore fallback is used.
 */
class KindredRepository(
    val d1Api: KindredD1ApiClient = KindredD1ApiClient(),
    private val auth: FirebaseAuth = Firebase.auth,
    private val geoService: GeoHashMatchingService = GeoHashMatchingService(d1Api, auth),
    private val socialRepo: SocialAndMediaRepository = SocialAndMediaRepository(d1Api, auth),
    private val cloudStorage: CloudMediaStorageService = CloudMediaStorageService(
        authProvider = { auth },
        allowFirebaseStorageFallback = false
    ),
    private val currentUidProvider: () -> String? = { auth.currentUser?.uid }
) {
    val socialRepository: SocialAndMediaRepository
        get() = socialRepo

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    private val extraDiscoverableProfiles = MutableStateFlow<List<PublicProfile>>(emptyList())
    private var discoverableProfilesOffset = 0
    private val _hasMoreDiscoverableProfiles = MutableStateFlow(false)
    val hasMoreDiscoverableProfiles: StateFlow<Boolean> = _hasMoreDiscoverableProfiles.asStateFlow()
    private val isLoadingMoreDiscoverableProfiles = AtomicBoolean(false)

    // Trigger counters for immediate reactive UI updates after local writes
    private val profileTrigger = MutableStateFlow(0L)
    private val discoveryTrigger = MutableStateFlow(0L)
    private val swipesTrigger = MutableStateFlow(0L)
    private val matchesTrigger = MutableStateFlow(0L)
    private val blocksTrigger = MutableStateFlow(0L)
    private val presenceTrigger = MutableStateFlow(0L)

    // Per-conversation messaging caches & triggers (D1 pagination + instant local feedback)
    private val messageTriggers = ConcurrentHashMap<String, MutableStateFlow<Long>>()
    private val olderMessagesByMatch = ConcurrentHashMap<String, MutableStateFlow<List<ChatMessage>>>()
    private val recentSentMessagesByMatch = ConcurrentHashMap<String, MutableStateFlow<List<ChatMessage>>>()
    private val hiddenMessageIdsByMatch = ConcurrentHashMap<String, MutableStateFlow<Set<String>>>()
    private val nextBeforeMsByMatch = ConcurrentHashMap<String, Long>()
    private val hasMoreMessagesByMatch = ConcurrentHashMap<String, MutableStateFlow<Boolean>>()
    private val isLoadingOlderMessagesByMatch = ConcurrentHashMap<String, AtomicBoolean>()

    // Per-conversation call & typing triggers
    private val typingTriggers = ConcurrentHashMap<String, MutableStateFlow<Long>>()
    private val callTriggers = ConcurrentHashMap<String, MutableStateFlow<Long>>()

    // Thread-safe 2-minute TTL profile cache
    private val profileMemoryCache = ConcurrentHashMap<String, Pair<Long, PublicProfile>>()
    private val privateUserMemoryCache = ConcurrentHashMap<String, Pair<Long, PrivateUser>>()

    private fun messageTriggerFor(matchId: String): MutableStateFlow<Long> =
        messageTriggers.computeIfAbsent(matchId) { MutableStateFlow(0L) }

    private fun olderMessagesFlowFor(matchId: String): MutableStateFlow<List<ChatMessage>> =
        olderMessagesByMatch.computeIfAbsent(matchId) { MutableStateFlow(emptyList()) }

    private fun recentSentMessagesFlowFor(matchId: String): MutableStateFlow<List<ChatMessage>> =
        recentSentMessagesByMatch.computeIfAbsent(matchId) { MutableStateFlow(emptyList()) }

    private fun hiddenMessageIdsFlowFor(matchId: String): MutableStateFlow<Set<String>> =
        hiddenMessageIdsByMatch.computeIfAbsent(matchId) { MutableStateFlow(emptySet()) }

    fun hasMoreMessagesFlow(matchId: String): StateFlow<Boolean> =
        hasMoreMessagesByMatch.computeIfAbsent(matchId) { MutableStateFlow(false) }.asStateFlow()

    fun hasMoreMessages(matchId: String): Boolean =
        hasMoreMessagesByMatch[matchId]?.value == true

    private fun typingTriggerFor(matchId: String): MutableStateFlow<Long> =
        typingTriggers.computeIfAbsent(matchId) { MutableStateFlow(0L) }

    private fun callTriggerFor(matchId: String): MutableStateFlow<Long> =
        callTriggers.computeIfAbsent(matchId) { MutableStateFlow(0L) }

    private fun currentUidOrNull(): String? =
        currentUidProvider()?.trim()?.takeIf { it.isNotBlank() }

    private fun requireUserId(): String {
        return currentUidOrNull()
            ?: throw IllegalStateException("User must be signed in before accessing Cloudflare D1.")
    }

    private fun <T> pollD1Flow(
        opPath: String,
        expectedUid: String,
        intervalMs: Long = POLL_INTERVAL_MS,
        triggerFlow: StateFlow<Long>? = null,
        opType: OperationType = OperationType.LIST,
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
                        handleD1Error(err, opType, opPath)
                    }
                    if (!hasEmitted) {
                        throw err
                    }
                }
            }
        }
    }

    private fun cacheMyProfileSnapshot(uid: String, profile: PublicProfile?, privateUser: PrivateUser?) {
        val now = System.currentTimeMillis()
        if (profile != null) {
            profileMemoryCache[uid] = now to profile
        }
        if (privateUser != null) {
            privateUserMemoryCache[uid] = now to privateUser
        }
    }

    private data class UploadedProfilePhotos(
        val urls: List<String>,
        val storagePaths: List<String>
    )

    private suspend fun compressProfilePhotoBytes(photo: String): ByteArray? =
        withContext(Dispatchers.IO) {
            runCatching {
                val clean = photo.trim()
                val localFile = File(clean.removePrefix("file://"))
                val rawBytes = when {
                    clean.startsWith("file://") || (localFile.exists() && localFile.isFile) ->
                        localFile.readBytes()
                    clean.startsWith("data:") ->
                        Base64.decode(clean.substringAfter("base64,", clean), Base64.DEFAULT)
                    else -> null
                }
                if (rawBytes == null || rawBytes.isEmpty()) {
                    null
                } else {
                    ImageCompressor.compressJpeg(
                        bytes = rawBytes,
                        maxSize = PROFILE_PHOTO_MAX_DIM,
                        quality = PROFILE_PHOTO_JPEG_QUALITY
                    )
                }
            }.getOrNull()
        }

    private suspend fun deleteSupersededProfilePhotos(
        uid: String,
        previous: PublicProfile?,
        newUrls: List<String>,
        newStoragePaths: List<String>
    ) {
        if (previous == null) return
        if (previous.profilePhotos.size > 1 || previous.photoStoragePaths.size > 1) {
            Log.i(
                CloudMediaStorageService.TAG,
                "Preserving ${previous.photoStoragePaths.size} legacy R2 photo path(s) for $uid (no bulk R2 deletion)."
            )
            return
        }
        val previousActivePath = ProfilePhotoAudit.supersededProfilePhotoPath(
            uid = uid,
            previous = previous,
            newStoragePaths = newStoragePaths,
            newUrls = newUrls
        ) ?: return

        val latest = runCatching {
            d1Api.getMyProfileAndPreferences().getOrNull()?.first
        }.getOrNull()
        if (latest != null && !ProfilePhotoPersistence.isSafeToDeletePath(uid, previousActivePath, latest)) {
            Log.i(
                CloudMediaStorageService.TAG,
                "Skipping profile photo cleanup for $previousActivePath: still referenced by the active profile."
            )
            return
        }

        withTimeoutOrNull(PROFILE_PHOTO_CLEANUP_TIMEOUT_MS) {
            try {
                val deleted = cloudStorage.deleteFileIfOwned(previousActivePath)
                Log.i(
                    CloudMediaStorageService.TAG,
                    "Superseded active profile photo cleanup for $previousActivePath: deleted=$deleted"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(CloudMediaStorageService.TAG, "Profile photo cleanup failed for $previousActivePath", e)
            }
        }
    }

    private suspend fun uploadProfilePhotosToCloud(
        uid: String,
        photos: List<String>,
        existingPublic: PublicProfile? = null,
        onProgress: (Float) -> Unit = {}
    ): UploadedProfilePhotos {
        val cleanedInput = photos
            .map { it.trim() }
            .filter { it.isNotBlank() && (CloudMediaStorageService.isRemoteHttpUrl(it) || it.length <= 920_000) }
            .distinct()
            .take(KindredConstants.MAX_PROFILE_PHOTOS)

        if (cleanedInput.isEmpty()) {
            return UploadedProfilePhotos(emptyList(), emptyList())
        }

        val existingUrlToPath = buildMap<String, String> {
            val primaryUrl = existingPublic?.photoDataUrl?.trim().orEmpty()
            val primaryPath = existingPublic?.photoStoragePath?.trim().orEmpty()
            if (primaryUrl.isNotBlank() && (primaryPath.startsWith("users/") || primaryPath.startsWith("profile_pictures/"))) {
                put(primaryUrl, primaryPath)
            }
            existingPublic?.profilePhotos?.forEachIndexed { idx, existingUrl ->
                val cleanUrl = existingUrl.trim()
                val existingPath = existingPublic.photoStoragePaths.getOrNull(idx)?.trim().orEmpty()
                if (cleanUrl.isNotBlank() && (existingPath.startsWith("users/") || existingPath.startsWith("profile_pictures/"))) {
                    put(cleanUrl, existingPath)
                }
            }
        }

        val total = cleanedInput.size.toFloat()
        val resolvedUrls = mutableListOf<String>()
        val resolvedPaths = mutableListOf<String>()

        cleanedInput.forEachIndexed { index, photo ->
            if (CloudMediaStorageService.isRemoteHttpUrl(photo)) {
                resolvedUrls += photo.take(2048)
                resolvedPaths += existingUrlToPath[photo].orEmpty()
                onProgress(((index + 1f) / total).coerceIn(0f, 1f))
            } else {
                val remotePath = CloudMediaStorageService.buildProfilePicturePath(
                    uid = uid,
                    fileName = "photo_${index}_${abs(photo.hashCode())}.jpg"
                )
                val compressedBytes = compressProfilePhotoBytes(photo)
                val uploaded = if (compressedBytes != null) {
                    cloudStorage.uploadBytesWithMeta(
                        bytes = compressedBytes,
                        remotePath = remotePath,
                        contentType = "image/jpeg",
                        onProgress = { fraction ->
                            onProgress(((index + fraction) / total).coerceIn(0f, 1f))
                        }
                    )
                } else {
                    cloudStorage.ensureRemoteMediaUrlWithMeta(
                        rawDataUrlOrRemoteUrl = photo,
                        remotePath = remotePath,
                        defaultContentType = "image/jpeg",
                        onProgress = { fraction ->
                            onProgress(((index + fraction) / total).coerceIn(0f, 1f))
                        }
                    )
                }
                uploaded.fold(
                    onSuccess = { meta ->
                        if (!CloudMediaStorageService.isRemoteHttpUrl(meta.downloadUrl)) {
                            throw IllegalStateException("Profile photo ${index + 1} upload returned an invalid URL.")
                        }
                        MediaImageHelper.registerRemoteUrlAlias(meta.downloadUrl, photo)
                        resolvedUrls += meta.downloadUrl.take(2048)
                        resolvedPaths += meta.storagePath.takeIf { it.startsWith("users/") || it.startsWith("profile_pictures/") }.orEmpty()
                    },
                    onFailure = { err ->
                        Log.e(
                            CloudMediaStorageService.TAG,
                            "Cloudflare R2 upload failed for profile photo $index ($remotePath): ${err.message}",
                            err
                        )
                        throw IllegalStateException(
                            CloudMediaStorageService.formatUploadError(err, operation = "profile photo upload"),
                            err
                        )
                    }
                )
            }
        }

        return UploadedProfilePhotos(
            urls = resolvedUrls,
            storagePaths = if (resolvedPaths.any { it.isNotBlank() }) resolvedPaths else emptyList()
        )
    }

    suspend fun uploadSingleProfilePicture(
        uid: String,
        photoDataUrl: String,
        onProgress: (Float) -> Unit = {}
    ): Result<CloudUploadResult> {
        return try {
            val currentUid = requireUserId()
            if (currentUid != uid) {
                return Result.failure(IllegalStateException("User is not authenticated as $uid"))
            }

            val remotePath = CloudMediaStorageService.buildProfilePicturePath(
                uid = uid,
                fileName = "profile_${System.currentTimeMillis()}.jpg"
            )

            val compressedBytes = compressProfilePhotoBytes(photoDataUrl)
            val uploadRes = if (compressedBytes != null) {
                cloudStorage.uploadBytesWithMeta(
                    bytes = compressedBytes,
                    remotePath = remotePath,
                    contentType = "image/jpeg",
                    onProgress = onProgress
                )
            } else {
                cloudStorage.ensureRemoteMediaUrlWithMeta(
                    rawDataUrlOrRemoteUrl = photoDataUrl,
                    remotePath = remotePath,
                    defaultContentType = "image/jpeg",
                    onProgress = onProgress
                )
            }

            val meta = uploadRes.getOrElse { err ->
                Log.e(CloudMediaStorageService.TAG, "Cloudflare R2 upload failed for $remotePath: ${err.message}", err)
                throw err
            }

            val downloadUrl = meta.downloadUrl.trim()
            val storagePath = meta.storagePath.trim()
            if (!CloudMediaStorageService.isRemoteHttpUrl(downloadUrl)) {
                throw IllegalStateException("Profile photo upload returned an invalid URL.")
            }
            if (!KindredMediaConfig.isOwnedStoragePath(uid, storagePath)) {
                throw IllegalStateException("Profile photo upload returned an invalid storagePath.")
            }
            MediaImageHelper.registerRemoteUrlAlias(downloadUrl, photoDataUrl)

            val currentRes = d1Api.getMyProfileAndPreferences()
            val existingPublic = currentRes.getOrNull()?.first
            val existingPrivate = currentRes.getOrNull()?.second

            val payload = JSONObject().apply {
                put("profilePhotos", JSONArray(listOf(downloadUrl)))
                put("photoStoragePaths", JSONArray(listOf(storagePath)))
                if (existingPublic == null) {
                    val fallbackName = existingPrivate?.email?.substringBefore("@")
                        ?.trim()?.take(40)?.takeIf { it.length >= 2 }
                        ?: "Kindred Member"
                    val lat = existingPrivate?.exactLatitude ?: 37.7749
                    val lng = existingPrivate?.exactLongitude ?: -122.4194
                    put("displayName", fallbackName)
                    put("age", 25)
                    put("gender", "Woman")
                    put("bio", "")
                    put("latitude", lat)
                    put("longitude", lng)
                    put("interests", JSONArray())
                    put("discoverable", true)
                    put("profileCompleted", false)
                }
            }

            val savedProfile = d1Api.upsertMyProfile(payload).getOrThrow()
            if (savedProfile?.photoDataUrl?.trim() != downloadUrl) {
                // One corrective retry before failing
                val retryProfile = d1Api.upsertMyProfile(
                    JSONObject()
                        .put("profilePhotos", JSONArray(listOf(downloadUrl)))
                        .put("photoStoragePaths", JSONArray(listOf(storagePath)))
                ).getOrNull()
                if (retryProfile?.photoDataUrl?.trim() != downloadUrl) {
                    throw IllegalStateException(
                        "Profile picture uploaded but could not be saved to Cloudflare D1. Please try again."
                    )
                }
                cacheMyProfileSnapshot(uid, retryProfile, existingPrivate)
            } else {
                cacheMyProfileSnapshot(uid, savedProfile, existingPrivate)
            }

            profileTrigger.update { it + 1L }
            deleteSupersededProfilePhotos(
                uid = uid,
                previous = existingPublic,
                newUrls = listOf(downloadUrl),
                newStoragePaths = listOf(storagePath)
            )
            Result.success(meta)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(
                error = e,
                operation = "profile picture update",
                documentPath = "/api/v1/profile/me"
            )
            Log.e(CloudMediaStorageService.TAG, "uploadSingleProfilePicture failed: $msg", e)
            Result.failure(if (e is WorkerMediaException || e is D1ApiException) e else IllegalStateException(msg, e))
        }
    }

    suspend fun publicProfileExistsOnServer(): Boolean {
        return runCatching {
            requireUserId()
            val res = d1Api.getMyProfileAndPreferences()
            if (res.isFailure) return@runCatching true
            res.getOrNull()?.first != null
        }.getOrDefault(true)
    }

    suspend fun cleanupLegacyProfilePhotosForCurrentUser(
        backupDir: File? = null
    ): Result<ProfilePhotoCleanupReport> {
        val opPath = "/api/v1/profile/me"
        return try {
            val uid = requireUserId()
            val existingPublic = d1Api.getMyProfileAndPreferences().getOrThrow().first
                ?: return Result.success(
                    ProfilePhotoCleanupReport(
                        uid = uid,
                        cleaned = false,
                        activePhotoUrl = null,
                        activeStoragePath = null,
                        removedRefsCount = 0,
                        removedOrphanedPathsCount = 0,
                        backupFilePath = null,
                        audit = ProfilePhotoAudit.audit(PublicProfile(userId = uid))
                    )
                )

            val report = existingPublic.auditProfilePhotos()
            if (!report.needsFirestoreCleanup) {
                return Result.success(
                    ProfilePhotoCleanupReport(
                        uid = uid,
                        cleaned = false,
                        activePhotoUrl = report.activePhotoUrl,
                        activeStoragePath = report.activeStoragePath,
                        removedRefsCount = 0,
                        removedOrphanedPathsCount = 0,
                        backupFilePath = null,
                        audit = report
                    )
                )
            }

            val backupPath = backupDir?.let { dir ->
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (!dir.exists()) dir.mkdirs()
                        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                            timeZone = TimeZone.getTimeZone("UTC")
                        }
                        val json = report.toBackupJson(fmt.format(Date()))
                        val file = File(dir, "profile_photo_backup_${uid}_${System.currentTimeMillis()}.json")
                        file.writeText(json)
                        file.absolutePath
                    }.getOrNull()
                }
            }

            val keepPhotos = listOfNotNull(report.activePhotoUrl)
            val keepPaths = listOfNotNull(
                report.activeStoragePath?.takeIf { KindredMediaConfig.isValidStoragePath(it) }
            )
            val updated = d1Api.upsertMyProfile(
                JSONObject()
                    .put("profilePhotos", JSONArray(keepPhotos))
                    .put("photoStoragePaths", JSONArray(keepPaths))
            ).getOrThrow()

            cacheMyProfileSnapshot(uid, updated, null)
            profileTrigger.update { it + 1L }

            Result.success(
                ProfilePhotoCleanupReport(
                    uid = uid,
                    cleaned = true,
                    activePhotoUrl = report.activePhotoUrl,
                    activeStoragePath = keepPaths.firstOrNull() ?: report.activeStoragePath,
                    removedRefsCount = report.safeToRemoveFromFirestoreArrays.size,
                    removedOrphanedPathsCount = report.orphanedStoragePaths.size,
                    backupFilePath = backupPath,
                    audit = report
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, opPath)
            Result.failure(e)
        }
    }

    fun observePrivateUser(userId: String): Flow<PrivateUser?> {
        if (userId.isBlank() || currentUidOrNull() == null) return flowOf(null)
        return flow {
            privateUserMemoryCache[userId]
                ?.takeIf { System.currentTimeMillis() - it.first <= PROFILE_CACHE_TTL_MS }
                ?.second
                ?.let { emit(it) }

            pollD1Flow(
                opPath = "/api/v1/profile/me",
                expectedUid = userId,
                intervalMs = POLL_INTERVAL_MS,
                triggerFlow = profileTrigger,
                opType = OperationType.GET
            ) {
                d1Api.getMyProfileAndPreferences().map { (profile, priv) ->
                    cacheMyProfileSnapshot(userId, profile, priv)
                    priv
                }
            }.collect { emit(it) }
        }
    }

    fun observeMyPublicProfile(userId: String): Flow<PublicProfile?> {
        val currentUid = currentUidOrNull() ?: return flowOf(null)
        if (userId.isBlank()) return flowOf(null)
        val isMe = currentUid == userId
        return flow {
            profileMemoryCache[userId]
                ?.takeIf { System.currentTimeMillis() - it.first <= PROFILE_CACHE_TTL_MS }
                ?.second
                ?.let { emit(it) }

            pollD1Flow(
                opPath = if (isMe) "/api/v1/profile/me" else "/api/v1/profiles/$userId",
                expectedUid = currentUid,
                intervalMs = POLL_INTERVAL_MS,
                triggerFlow = profileTrigger,
                opType = OperationType.GET
            ) {
                if (isMe) {
                    d1Api.getMyProfileAndPreferences().map { (profile, priv) ->
                        cacheMyProfileSnapshot(userId, profile, priv)
                        profile
                    }
                } else {
                    d1Api.getPublicProfile(userId).map { profile ->
                        if (profile.userId.isNotBlank()) {
                            profileMemoryCache[userId] = System.currentTimeMillis() to profile
                            profile
                        } else {
                            null
                        }
                    }
                }
            }.collect { emit(it) }
        }
    }

    fun observeDiscoverableProfiles(userId: String): Flow<List<PublicProfile>> {
        if (userId.isBlank() || currentUidOrNull() == null) return flowOf(emptyList())
        val firstPage = pollD1Flow(
            opPath = "/api/v1/discovery",
            expectedUid = userId,
            intervalMs = POLL_INTERVAL_MS,
            triggerFlow = discoveryTrigger
        ) {
            d1Api.getDiscovery(limit = DISCOVERY_PAGE_SIZE).map { (profiles, _) ->
                if (extraDiscoverableProfiles.value.isEmpty()) {
                    discoverableProfilesOffset = profiles.size
                }
                _hasMoreDiscoverableProfiles.value = profiles.size >= DISCOVERY_PAGE_SIZE
                profiles.forEach { p ->
                    if (p.userId.isNotBlank()) {
                        profileMemoryCache[p.userId] = System.currentTimeMillis() to p
                    }
                }
                profiles
            }
        }
        return combine(firstPage, extraDiscoverableProfiles) { first, extra ->
            (first + extra).distinctBy { it.userId }
        }
    }

    fun submitExternalDiscoverableProfiles(profiles: List<PublicProfile>) {
        if (profiles.isNotEmpty()) {
            extraDiscoverableProfiles.value = (extraDiscoverableProfiles.value + profiles).distinctBy { it.userId }
        }
    }

    suspend fun loadMoreDiscoverableProfiles(userId: String): Result<Unit> {
        if (userId.isBlank() || currentUidOrNull() == null || !_hasMoreDiscoverableProfiles.value ||
            !isLoadingMoreDiscoverableProfiles.compareAndSet(false, true)
        ) return Result.success(Unit)
        return try {
            val offset = discoverableProfilesOffset.coerceAtLeast(DISCOVERY_PAGE_SIZE)
            val nextBatch = d1Api.listProfiles(limit = DISCOVERY_PAGE_SIZE, offset = offset).getOrThrow()
            discoverableProfilesOffset = offset + nextBatch.size
            _hasMoreDiscoverableProfiles.value = nextBatch.size >= DISCOVERY_PAGE_SIZE
            extraDiscoverableProfiles.value = (extraDiscoverableProfiles.value + nextBatch)
                .distinctBy { it.userId }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.LIST, "/api/v1/profiles")
            Result.failure(e)
        } finally {
            isLoadingMoreDiscoverableProfiles.set(false)
        }
    }

    fun observeMyOutgoingSwipes(userId: String): Flow<List<SwipeRecord>> {
        if (userId.isBlank() || currentUidOrNull() == null) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/discovery",
            expectedUid = userId,
            intervalMs = POLL_INTERVAL_MS,
            triggerFlow = swipesTrigger
        ) {
            d1Api.getDiscovery(limit = 100).map { it.second }
        }
    }

    fun observeMyMatches(userId: String): Flow<List<MatchRecord>> {
        if (userId.isBlank() || currentUidOrNull() == null) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/conversations",
            expectedUid = userId,
            intervalMs = POLL_INTERVAL_MS,
            triggerFlow = matchesTrigger
        ) {
            d1Api.getConversations().map { list ->
                list.sortedByDescending { it.lastMessageAt ?: it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    fun observeMessages(matchId: String, userId: String): Flow<List<ChatMessage>> {
        if (matchId.isBlank() || userId.isBlank() || currentUidOrNull() == null) {
            return flowOf(emptyList())
        }
        val latestPageFlow = pollD1Flow(
            opPath = "/api/v1/conversations/$matchId/messages",
            expectedUid = userId,
            intervalMs = MESSAGE_POLL_INTERVAL_MS,
            triggerFlow = messageTriggerFor(matchId)
        ) {
            d1Api.getMessages(matchId = matchId, limit = MESSAGE_PAGE_SIZE).map { page ->
                if (olderMessagesFlowFor(matchId).value.isEmpty()) {
                    val nextCursor = page.nextBeforeMs
                    if (nextCursor != null) {
                        nextBeforeMsByMatch[matchId] = nextCursor
                    } else {
                        nextBeforeMsByMatch.remove(matchId)
                    }
                    hasMoreMessagesByMatch.computeIfAbsent(matchId) { MutableStateFlow(false) }.value = page.hasMore
                }
                page.messages
            }
        }

        return combine(
            olderMessagesFlowFor(matchId),
            latestPageFlow,
            recentSentMessagesFlowFor(matchId),
            hiddenMessageIdsFlowFor(matchId)
        ) { older, latest, recent, hiddenIds ->
            val merged = LinkedHashMap<String, ChatMessage>()
            (older + latest + recent).forEach { msg ->
                if (msg.id.isNotBlank()) {
                    merged[msg.id] = msg
                }
            }
            merged.values
                .filter { msg ->
                    msg.id !in hiddenIds &&
                        !msg.isDeletedFor(userId) &&
                        !msg.isExpiredAt()
                }
                .sortedBy { it.createdAt ?: Timestamp(Long.MAX_VALUE, 0) }
        }
    }

    suspend fun loadOlderMessages(matchId: String): Result<Int> {
        if (matchId.isBlank() || currentUidOrNull() == null) return Result.success(0)
        val hasMore = hasMoreMessagesByMatch[matchId]?.value ?: false
        val cursor = nextBeforeMsByMatch[matchId] ?: return Result.success(0)
        if (!hasMore) return Result.success(0)
        val gate = isLoadingOlderMessagesByMatch.computeIfAbsent(matchId) { AtomicBoolean(false) }
        if (!gate.compareAndSet(false, true)) return Result.success(0)

        return try {
            val page = d1Api.getMessages(matchId = matchId, limit = MESSAGE_PAGE_SIZE, beforeMs = cursor).getOrThrow()
            val nextCursor = page.nextBeforeMs
            if (nextCursor != null) {
                nextBeforeMsByMatch[matchId] = nextCursor
            } else {
                nextBeforeMsByMatch.remove(matchId)
            }
            hasMoreMessagesByMatch.computeIfAbsent(matchId) { MutableStateFlow(false) }.value = page.hasMore
            if (page.messages.isNotEmpty()) {
                val olderFlow = olderMessagesFlowFor(matchId)
                olderFlow.update { existing ->
                    (page.messages + existing).distinctBy { it.id }
                }
                messageTriggerFor(matchId).update { it + 1L }
            }
            Result.success(page.messages.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.LIST, "/api/v1/conversations/$matchId/messages")
            Result.failure(e)
        } finally {
            gate.set(false)
        }
    }

    fun observePartnerTyping(matchId: String, partnerUserId: String, viewerUserId: String): Flow<TypingStatus?> {
        if (matchId.isBlank() || partnerUserId.isBlank() || viewerUserId.isBlank() || currentUidOrNull() == null) {
            return flowOf(null)
        }
        return pollD1Flow(
            opPath = "/api/v1/conversations/$matchId/typing/$partnerUserId",
            expectedUid = viewerUserId,
            intervalMs = MESSAGE_POLL_INTERVAL_MS,
            triggerFlow = typingTriggerFor(matchId),
            opType = OperationType.GET
        ) {
            d1Api.getTypingStatus(matchId, partnerUserId)
        }
    }

    fun observeMatchCalls(matchId: String, viewerUserId: String): Flow<List<CallSession>> {
        if (matchId.isBlank() || viewerUserId.isBlank() || currentUidOrNull() == null) {
            return flowOf(emptyList())
        }
        return pollD1Flow(
            opPath = "/api/v1/conversations/$matchId/calls",
            expectedUid = viewerUserId,
            intervalMs = CALL_POLL_INTERVAL_MS,
            triggerFlow = callTriggerFor(matchId)
        ) {
            d1Api.getCallsForConversation(matchId).map { list ->
                list.sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
            }
        }
    }

    fun observeCallAudioChunks(
        matchId: String,
        callId: String,
        viewerUserId: String
    ): Flow<List<CallAudioChunk>> {
        if (matchId.isBlank() || callId.isBlank() || viewerUserId.isBlank() || currentUidOrNull() == null) {
            return flowOf(emptyList())
        }
        return flow {
            val collected = LinkedHashMap<String, CallAudioChunk>()
            var lastSeq = -1L
            while (currentCoroutineContext().isActive) {
                val res = d1Api.getCallAudioChunks(matchId, callId, afterSeq = lastSeq)
                res.onSuccess { newChunks ->
                    newChunks.forEach { chunk ->
                        val key = chunk.id.ifBlank { "${chunk.senderUid}_${chunk.seq}" }
                        collected[key] = chunk
                        if (chunk.seq > lastSeq) lastSeq = chunk.seq
                    }
                    emit(collected.values.sortedBy { it.seq }.takeLast(40))
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    if (collected.isEmpty()) throw err
                }
                delay(CALL_MEDIA_POLL_INTERVAL_MS)
            }
        }
    }

    fun observeCallVideoFrames(
        matchId: String,
        callId: String,
        viewerUserId: String
    ): Flow<List<CallVideoFrame>> {
        if (matchId.isBlank() || callId.isBlank() || viewerUserId.isBlank() || currentUidOrNull() == null) {
            return flowOf(emptyList())
        }
        return flow {
            val latestBySender = LinkedHashMap<String, CallVideoFrame>()
            var lastSeq = -1L
            while (currentCoroutineContext().isActive) {
                val res = d1Api.getCallVideoFrames(matchId, callId, afterSeq = lastSeq)
                res.onSuccess { frames ->
                    frames.forEach { frame ->
                        val prev = latestBySender[frame.senderUid]
                        if (prev == null || frame.seq >= prev.seq) {
                            latestBySender[frame.senderUid] = frame
                        }
                        if (frame.seq > lastSeq) lastSeq = frame.seq
                    }
                    emit(latestBySender.values.sortedByDescending { it.seq })
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    if (latestBySender.isEmpty()) throw err
                }
                delay(CALL_MEDIA_POLL_INTERVAL_MS)
            }
        }
    }

    fun observeUserPresence(targetUserId: String, viewerUserId: String): Flow<UserPresence?> {
        if (targetUserId.isBlank() || viewerUserId.isBlank() || currentUidOrNull() == null) {
            return flowOf(null)
        }
        return pollD1Flow(
            opPath = "/api/v1/presence",
            expectedUid = viewerUserId,
            intervalMs = POLL_INTERVAL_MS,
            triggerFlow = presenceTrigger,
            opType = OperationType.GET
        ) {
            d1Api.getAllPresence().map { list ->
                list.firstOrNull { it.userId == targetUserId || it.id == targetUserId }
            }
        }
    }

    suspend fun updatePresence(online: Boolean, hideOnlineStatus: Boolean? = null): Result<Unit> {
        if (currentUidOrNull() == null) return Result.success(Unit)
        return try {
            val hidden = hideOnlineStatus ?: false
            d1Api.updatePresence(online = online && !hidden, hideOnlineStatus = hidden).getOrThrow()
            presenceTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.WRITE, "/api/v1/presence")
            Result.failure(e)
        }
    }

    suspend fun updatePrivacyAndHideOnline(
        hideOnlineStatus: Boolean,
        photosVisibility: String,
        videosVisibility: String,
        infoVisibility: String
    ): Result<Unit> {
        val allowedVisibility = setOf(
            VisibilityLevel.EVERYONE,
            VisibilityLevel.FOLLOWERS_ONLY,
            VisibilityLevel.MATCHES_AND_FRIENDS,
            VisibilityLevel.FRIENDS_ONLY
        )
        val safePhotosVis = if (photosVisibility in allowedVisibility) photosVisibility else VisibilityLevel.EVERYONE
        val safeVideosVis = if (videosVisibility in allowedVisibility) videosVisibility else VisibilityLevel.EVERYONE
        val safeInfoVis = if (infoVisibility in allowedVisibility) infoVisibility else VisibilityLevel.EVERYONE

        return try {
            val uid = requireUserId()
            val privSetting = if (safePhotosVis == VisibilityLevel.FOLLOWERS_ONLY &&
                safeVideosVis == VisibilityLevel.FOLLOWERS_ONLY
            ) "PRIVATE" else "PUBLIC"

            val payload = JSONObject()
                .put("hideOnlineStatus", hideOnlineStatus)
                .put("photosVisibility", safePhotosVis)
                .put("videosVisibility", safeVideosVis)
                .put("infoVisibility", safeInfoVis)
                .put("accountPrivacy", privSetting)

            val saved = d1Api.upsertMyProfile(payload).getOrThrow()
            cacheMyProfileSnapshot(uid, saved, null)
            profileTrigger.update { it + 1L }
            updatePresence(online = !hideOnlineStatus, hideOnlineStatus = hideOnlineStatus)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/profile/me")
            Result.failure(e)
        }
    }

    suspend fun saveFcmToken(token: String): Result<Unit> {
        val cleanToken = token.trim()
        if (cleanToken.length !in 10..512) {
            return Result.failure(IllegalArgumentException("Invalid FCM registration token."))
        }
        if (currentUidOrNull() == null) return Result.success(Unit)
        return try {
            d1Api.registerDeviceToken(cleanToken, platform = "ANDROID").getOrThrow()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.WRITE, "/api/v1/device-tokens")
            Result.failure(e)
        }
    }

    suspend fun deleteFcmToken(token: String): Result<Unit> {
        val cleanToken = token.trim()
        if (cleanToken.length !in 10..512 || currentUidOrNull() == null) {
            return Result.success(Unit)
        }
        return try {
            d1Api.unregisterDeviceToken(cleanToken).getOrThrow()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.DELETE, "/api/v1/device-tokens")
            Result.failure(e)
        }
    }

    fun observeUsersIBlocked(userId: String): Flow<List<BlockRecord>> {
        if (userId.isBlank() || currentUidOrNull() == null) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/blocks",
            expectedUid = userId,
            intervalMs = POLL_INTERVAL_MS,
            triggerFlow = blocksTrigger
        ) {
            d1Api.getBlocks().map { blocks -> blocks.filter { it.blockerUid == userId } }
        }
    }

    fun observeUsersWhoBlockedMe(userId: String): Flow<List<BlockRecord>> {
        if (userId.isBlank() || currentUidOrNull() == null) return flowOf(emptyList())
        return pollD1Flow(
            opPath = "/api/v1/blocks",
            expectedUid = userId,
            intervalMs = POLL_INTERVAL_MS,
            triggerFlow = blocksTrigger
        ) {
            d1Api.getBlocks().map { blocks -> blocks.filter { it.blockedUid == userId } }
        }
    }

    suspend fun isUsernameAvailable(rawUsername: String): Result<Boolean> {
        return try {
            requireUserId()
            when (val validation = UsernameUtils.validateFormat(rawUsername)) {
                UsernameValidationResult.Empty ->
                    Result.failure(IllegalArgumentException("Enter a username."))
                is UsernameValidationResult.Invalid ->
                    Result.failure(IllegalArgumentException(validation.message))
                is UsernameValidationResult.Valid ->
                    d1Api.checkUsernameAvailable(validation.normalized)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.GET, "/api/v1/usernames/check")
            Result.failure(e)
        }
    }

    suspend fun saveProfileAndPreferences(
        email: String?,
        displayName: String,
        age: Int,
        gender: String,
        bio: String,
        latitude: Double,
        longitude: Double,
        interests: List<String>,
        photoDataUrl: String?,
        profilePhotos: List<String> = emptyList(),
        discoverable: Boolean,
        interestedIn: String,
        minAgePref: Int,
        maxAgePref: Int,
        maxDistanceKm: Int,
        dateOfBirth: String = "",
        profileCompleted: Boolean = true,
        onProgress: (Float) -> Unit = {},
        username: String? = null,
        pronouns: String? = null,
        profileLink: String? = null
    ): Result<Unit> {
        val cleanName = displayName.trim().take(40)
        if (cleanName.length < 2) {
            return Result.failure(IllegalArgumentException("Display name must be at least 2 characters."))
        }
        val normalizedGender = UsernameUtils.normalizeGender(gender)
        val safeAge = age.coerceIn(18, 99)
        val safeMinAge = minAgePref.coerceIn(18, 99)
        val safeMaxAge = maxAgePref.coerceIn(safeMinAge, 99)
        val safeDistance = maxDistanceKm.coerceIn(5, 500)
        val cleanBio = bio.trim().take(400)
        val cleanInterests = interests.map { it.trim().take(40) }.filter { it.isNotBlank() }.distinct().take(8)
        val candidatePhotos = (profilePhotos + listOfNotNull(photoDataUrl))
            .map { it.trim() }
            .filter { ProfilePhotoAudit.isRenderablePublicProfilePhoto(it) && (CloudMediaStorageService.isRemoteHttpUrl(it) || it.length <= 920_000) }
            .distinct()
            .take(1)
        val coarseLat = LocationAndGeoHelper.roundToCoarse(latitude.coerceIn(-90.0, 90.0))
        val coarseLng = LocationAndGeoHelper.roundToCoarse(longitude.coerceIn(-180.0, 180.0))
        val geohash = GeoHashUtils.encode(coarseLat, coarseLng, precision = 7)

        var previousProfile: PublicProfile? = null
        var savedPhotoUrls: List<String> = emptyList()
        var savedPhotoPaths: List<String> = emptyList()

        return try {
            val uid = requireUserId()
            val outcome = withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val existingPublic = d1Api.getMyProfileAndPreferences().getOrNull()?.first
                previousProfile = existingPublic

                val eval = UsernameUtils.evaluateChange(
                    rawUsername = username ?: existingPublic?.username.orEmpty(),
                    existingUsername = existingPublic?.username.orEmpty(),
                    existingMonth = existingPublic?.usernameChangeMonth.orEmpty(),
                    existingCount = existingPublic?.usernameChangesInMonth ?: 0L
                ).getOrElse { return@withTimeout Result.failure(it) }

                val photosForSave = ProfilePhotoAudit.photosToPersist(candidatePhotos, existingPublic)
                val uploadedPhotos = uploadProfilePhotosToCloud(
                    uid = uid,
                    photos = photosForSave,
                    existingPublic = existingPublic,
                    onProgress = onProgress
                )
                val cleanPhotos = uploadedPhotos.urls
                val cleanPhotoPaths = uploadedPhotos.storagePaths
                savedPhotoUrls = cleanPhotos
                savedPhotoPaths = cleanPhotoPaths

                val cleanDob = dateOfBirth.trim().take(16)
                val resolvedDob = if (cleanDob.isNotBlank()) cleanDob else existingPublic?.dateOfBirth.orEmpty()

                val payload = JSONObject().apply {
                    put("displayName", cleanName)
                    put("age", safeAge)
                    put("gender", normalizedGender)
                    put("bio", cleanBio)
                    put("latitude", coarseLat)
                    put("longitude", coarseLng)
                    put("geohash", geohash)
                    put("interests", JSONArray(cleanInterests))
                    put("discoverable", discoverable)
                    put("profileCompleted", profileCompleted)
                    put("interestedIn", interestedIn)
                    put("minAge", safeMinAge)
                    put("maxAge", safeMaxAge)
                    put("maxDistanceKm", safeDistance)
                    put("username", eval.normalizedUsername)
                    if (!email.isNullOrBlank()) put("email", email.take(200))
                    if (pronouns != null) put("pronouns", pronouns.trim().take(30))
                    if (profileLink != null) put("profileLink", profileLink.trim().take(200))
                    if (resolvedDob.isNotBlank()) put("dateOfBirth", resolvedDob)
                    if (cleanPhotos.isNotEmpty()) {
                        put("profilePhotos", JSONArray(cleanPhotos))
                        put("photoStoragePaths", JSONArray(cleanPhotoPaths))
                    }
                }

                val savedProfile = d1Api.upsertMyProfile(payload).getOrThrow()
                cacheMyProfileSnapshot(uid, savedProfile, null)
                profileTrigger.update { it + 1L }
                discoveryTrigger.update { it + 1L }
                Result.success(Unit)
            }
            if (outcome.isSuccess && savedPhotoUrls.isNotEmpty()) {
                deleteSupersededProfilePhotos(
                    uid = uid,
                    previous = previousProfile,
                    newUrls = savedPhotoUrls,
                    newStoragePaths = savedPhotoPaths
                )
            }
            outcome
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "saveProfileAndPreferences timed out", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (e: IllegalStateException) {
            Result.failure(e)
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "saveProfileAndPreferences failed: $msg", e)
            handleD1Error(e, OperationType.WRITE, "/api/v1/profile/me")
            Result.failure(IllegalStateException(msg, e))
        }
    }

    suspend fun updateProfileContent(
        email: String?,
        fallbackDisplayName: String?,
        bio: String,
        interests: List<String>,
        profilePhotos: List<String>,
        displayName: String? = null,
        gender: String? = null,
        dateOfBirth: String? = null,
        computedAge: Int? = null,
        username: String? = null,
        pronouns: String? = null,
        profileLink: String? = null,
        pageInfo: String? = null,
        category: String? = null,
        clearProfilePhoto: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): Result<Unit> {
        val cleanBio = bio.trim().take(400)
        val cleanInterests = interests
            .map { it.trim().take(40) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(8)
        val candidatePhotos = profilePhotos
            .map { it.trim() }
            .filter { ProfilePhotoAudit.isRenderablePublicProfilePhoto(it) && (CloudMediaStorageService.isRemoteHttpUrl(it) || it.length <= 920_000) }
            .distinct()
            .take(1)

        return try {
            val uid = requireUserId()
            val mePair = d1Api.getMyProfileAndPreferences().getOrThrow()
            val existingPublic = mePair.first

            if (existingPublic == null) {
                val safeFallbackName = displayName?.trim()?.take(40)?.takeIf { it.length >= 2 }
                    ?: fallbackDisplayName?.trim()?.take(40)?.takeIf { it.length >= 2 }
                    ?: "Kindred Member"
                val hasExplicitAge = computedAge != null && computedAge in 18..99
                return saveProfileAndPreferences(
                    email = email,
                    displayName = safeFallbackName,
                    age = computedAge?.coerceIn(18, 99) ?: 18,
                    gender = UsernameUtils.normalizeGender(gender, "Woman"),
                    bio = cleanBio,
                    latitude = 37.7749,
                    longitude = -122.4194,
                    interests = cleanInterests,
                    photoDataUrl = candidatePhotos.firstOrNull(),
                    profilePhotos = candidatePhotos,
                    discoverable = true,
                    interestedIn = "Everyone",
                    minAgePref = 18,
                    maxAgePref = 45,
                    maxDistanceKm = 100,
                    dateOfBirth = dateOfBirth.orEmpty(),
                    profileCompleted = hasExplicitAge && !dateOfBirth.isNullOrBlank(),
                    onProgress = onProgress,
                    username = username,
                    pronouns = pronouns,
                    profileLink = profileLink
                )
            }

            val eval = UsernameUtils.evaluateChange(
                rawUsername = username ?: existingPublic.username,
                existingUsername = existingPublic.username,
                existingMonth = existingPublic.usernameChangeMonth,
                existingCount = existingPublic.usernameChangesInMonth
            ).getOrElse { return Result.failure(it) }

            var savedPhotoUrls: List<String> = emptyList()
            var savedPhotoPaths: List<String> = emptyList()
            val outcome = withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val photosForSave = if (clearProfilePhoto) {
                    candidatePhotos
                } else {
                    ProfilePhotoAudit.photosToPersist(candidatePhotos, existingPublic)
                }
                val uploadedPhotos = uploadProfilePhotosToCloud(
                    uid = uid,
                    photos = photosForSave,
                    existingPublic = existingPublic,
                    onProgress = onProgress
                )
                val cleanPhotos = uploadedPhotos.urls
                val cleanPhotoPaths = uploadedPhotos.storagePaths
                savedPhotoUrls = cleanPhotos
                savedPhotoPaths = cleanPhotoPaths

                val merge = ProfileContentMerge.resolve(
                    latest = existingPublic,
                    displayName = displayName,
                    gender = gender,
                    computedAge = computedAge,
                    dateOfBirth = dateOfBirth,
                    bio = cleanBio,
                    interests = cleanInterests,
                    pronouns = pronouns,
                    profileLink = profileLink,
                    incomingPhotos = cleanPhotos,
                    incomingPhotoPaths = cleanPhotoPaths,
                    clearProfilePhoto = clearProfilePhoto,
                    username = eval.normalizedUsername,
                    usernameChangeMonth = eval.nextMonthKey,
                    usernameChangesInMonth = eval.nextChangesInMonth
                )

                profileFieldError(merge.firestoreFields)?.let { throw IllegalArgumentException(it) }

                val payload = JSONObject().apply {
                    put("displayName", merge.displayName)
                    put("age", merge.age)
                    put("gender", merge.gender)
                    put("bio", merge.bio)
                    put("dateOfBirth", merge.dateOfBirth)
                    put("interests", JSONArray(merge.interests))
                    put("pronouns", merge.pronouns)
                    put("profileLink", merge.profileLink)
                    put("username", eval.normalizedUsername)
                    put("profilePhotos", JSONArray(merge.effectivePhotos))
                    put("photoStoragePaths", JSONArray(merge.effectivePhotoStoragePaths))
                    put("profileCompleted", true)
                    if (pageInfo != null) put("pageInfo", pageInfo.trim().take(100))
                    if (category != null) put("category", category.trim().take(60))
                }

                val updatedProfile = d1Api.upsertMyProfile(payload).getOrThrow()
                if (updatedProfile == null) {
                    throw IllegalStateException("Your profile changes could not be confirmed by Cloudflare D1.")
                }
                val confirmed = ProfileWriteVerification.isConfirmed(
                    merge = merge,
                    saved = ProfileWriteVerification.SavedProfile(
                        displayName = updatedProfile.displayName,
                        gender = updatedProfile.gender,
                        bio = updatedProfile.bio,
                        photoDataUrl = updatedProfile.photoDataUrl
                    ),
                    keepPhotoMustRemain = !clearProfilePhoto && !existingPublic.photoDataUrl.isNullOrBlank()
                )
                if (!confirmed) {
                    throw IllegalStateException("Your profile changes could not be saved. Please try again.")
                }

                cacheMyProfileSnapshot(uid, updatedProfile, mePair.second)
                profileTrigger.update { it + 1L }
                discoveryTrigger.update { it + 1L }
                Result.success(Unit)
            }
            if (outcome.isSuccess && savedPhotoUrls.isNotEmpty()) {
                deleteSupersededProfilePhotos(
                    uid = uid,
                    previous = existingPublic,
                    newUrls = savedPhotoUrls,
                    newStoragePaths = savedPhotoPaths
                )
            } else if (outcome.isSuccess && clearProfilePhoto) {
                ProfilePhotoAudit.activeStoragePath(existingPublic)?.let { removedPath ->
                    runCatching { cloudStorage.deleteFileIfOwned(removedPath) }
                }
            }
            outcome
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "updateProfileContent timed out", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (e: IllegalStateException) {
            Result.failure(e)
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(
                e,
                operation = "profile update",
                documentPath = "/api/v1/profile/me"
            )
            Log.e(CloudMediaStorageService.TAG, "updateProfileContent failed: $msg", e)
            handleD1Error(e, OperationType.UPDATE, "/api/v1/profile/me")
            Result.failure(IllegalStateException(msg, e))
        }
    }

    suspend fun updateDiscoveryFilters(
        interestedIn: String,
        minAgePref: Int,
        maxAgePref: Int,
        maxDistanceKm: Int
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            val safeMin = minAgePref.coerceIn(18, 99)
            val safeMax = maxAgePref.coerceIn(safeMin, 99)
            val safeDist = maxDistanceKm.coerceIn(5, 500)
            val updated = d1Api.upsertMyProfile(
                JSONObject()
                    .put("interestedIn", interestedIn)
                    .put("minAge", safeMin)
                    .put("maxAge", safeMax)
                    .put("maxDistanceKm", safeDist)
            ).getOrThrow()
            cacheMyProfileSnapshot(uid, updated, null)
            profileTrigger.update { it + 1L }
            discoveryTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/profile/me")
            Result.failure(e)
        }
    }

    suspend fun saveSettingsPreferences(
        email: String?,
        interestedIn: String,
        minAgePref: Int,
        maxAgePref: Int,
        maxDistanceKm: Int,
        myGender: String? = null,
        discoverable: Boolean? = null
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            val safeMin = minAgePref.coerceIn(18, 99)
            val safeMax = maxAgePref.coerceIn(safeMin, 99)
            val safeDist = maxDistanceKm.coerceIn(5, 500)
            val payload = JSONObject().apply {
                put("interestedIn", interestedIn)
                put("minAge", safeMin)
                put("maxAge", safeMax)
                put("maxDistanceKm", safeDist)
                if (!email.isNullOrBlank()) put("email", email.take(200))
                if (myGender != null) put("gender", myGender)
                if (discoverable != null) put("discoverable", discoverable)
            }
            val updated = d1Api.upsertMyProfile(payload).getOrThrow()
            cacheMyProfileSnapshot(uid, updated, null)
            profileTrigger.update { it + 1L }
            discoveryTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.WRITE, "/api/v1/profile/me")
            Result.failure(e)
        }
    }

    suspend fun updateDiscoverable(discoverable: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            val updated = d1Api.upsertMyProfile(
                JSONObject().put("discoverable", discoverable)
            ).getOrThrow()
            cacheMyProfileSnapshot(uid, updated, null)
            profileTrigger.update { it + 1L }
            discoveryTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/profile/me")
            Result.failure(e)
        }
    }

    suspend fun updateLocationCoordinates(
        latitude: Double,
        longitude: Double,
        email: String? = null
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            val safeLat = latitude.coerceIn(-90.0, 90.0)
            val safeLng = longitude.coerceIn(-180.0, 180.0)
            val coarseLat = LocationAndGeoHelper.roundToCoarse(safeLat)
            val coarseLng = LocationAndGeoHelper.roundToCoarse(safeLng)
            val geohash = GeoHashUtils.encode(coarseLat, coarseLng, precision = 7)
            val payload = JSONObject().apply {
                put("latitude", safeLat)
                put("longitude", safeLng)
                put("geohash", geohash)
                if (!email.isNullOrBlank()) put("email", email.take(200))
            }
            val updated = d1Api.upsertMyProfile(payload).getOrThrow()
            cacheMyProfileSnapshot(uid, updated, null)
            profileTrigger.update { it + 1L }
            discoveryTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/profile/me")
            Result.failure(e)
        }
    }

    suspend fun recordSwipe(targetUserId: String, direction: String): Result<String?> {
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid target user for swipe."
            }
            require(direction == "LIKE" || direction == "PASS" || direction == "SUPER") {
                "Invalid swipe direction."
            }
            val liked = direction == "LIKE" || direction == "SUPER"
            val superLike = direction == "SUPER"
            val (matched, matchId) = d1Api.recordSwipe(targetUserId, liked = liked, superLike = superLike).getOrThrow()
            swipesTrigger.update { it + 1L }
            if (matched && !matchId.isNullOrBlank()) {
                matchesTrigger.update { it + 1L }
                Result.success(matchId)
            } else {
                Result.success(null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.CREATE, "/api/v1/discovery/swipe")
            Result.failure(e)
        }
    }

    suspend fun createOrOpenDirectMatch(targetUserId: String, partnerName: String = ""): Result<String> {
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid target profile."
            }
            val conversation = d1Api.ensureDirectConversation(targetUserId, partnerName).getOrThrow()
            matchesTrigger.update { it + 1L }
            Result.success(conversation.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.CREATE, "/api/v1/conversations/direct")
            Result.failure(e)
        }
    }

    suspend fun createGroupConversation(
        title: String,
        memberUids: List<String>,
        avatarUrl: String? = null
    ): Result<MatchRecord> {
        return try {
            requireUserId()
            val conversation = d1Api.createGroupConversation(title, memberUids, avatarUrl).getOrThrow()
            matchesTrigger.update { it + 1L }
            Result.success(conversation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.CREATE, "/api/v1/conversations/group")
            Result.failure(e)
        }
    }

    suspend fun deleteSwipe(targetUserId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid target user to undo swipe."
            }
            d1Api.deleteSwipe(targetUserId).getOrThrow()
            swipesTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.DELETE, "/api/v1/discovery/swipe/$targetUserId")
            Result.failure(e)
        }
    }

    suspend fun sendMessage(
        matchId: String,
        participantUids: List<String>,
        text: String,
        messageType: String = "TEXT",
        mediaDataUrl: String? = null,
        mediaGifId: String? = null,
        mediaDurationSec: Long = 0L,
        disappearingSeconds: Long = 0L,
        viewOnce: Boolean = false,
        preparedVideo: PreparedVideoUpload? = null,
        replyToMessageId: String? = null,
        replyToSenderId: String? = null,
        replyToText: String? = null,
        replyToType: String? = null,
        storyId: String? = null,
        storyAuthorUid: String? = null,
        storyPreviewUrl: String? = null,
        storyPreviewCaption: String? = null,
        onProgress: (Float) -> Unit = {}
    ): Result<Unit> {
        val allowedType = when (messageType.uppercase()) {
            "PHOTO", "IMAGE", "VIDEO", "VOICE", "GIF", "CALL", "GIFT" -> messageType.uppercase()
            else -> "TEXT"
        }
        val cleanText = text.trim().take(1000)
        val cleanMedia = (preparedVideo?.inlineDataUrl ?: mediaDataUrl)?.trim()?.takeIf { it.isNotBlank() }
        val cleanGif = mediaGifId?.trim()?.take(300)?.takeIf { it.isNotBlank() }
        if (cleanText.isEmpty() && allowedType !in setOf("PHOTO", "IMAGE", "VIDEO", "VOICE", "GIF")) {
            return Result.failure(IllegalArgumentException("Message must be between 1 and 1000 characters."))
        }
        if (preparedVideo == null && cleanMedia != null && !cleanMedia.startsWith("file://") &&
            !CloudMediaStorageService.isRemoteHttpUrl(cleanMedia) && cleanMedia.length > 920_000
        ) {
            return Result.failure(IllegalArgumentException("Photo or voice attachment exceeds upload limit."))
        }
        val effectiveDurationSec = preparedVideo?.durationSec ?: mediaDurationSec.coerceAtLeast(0L)
        val safeDisappearSec = disappearingSeconds.coerceIn(0L, 604_800L)
        val expiresAtMs = if (!viewOnce && safeDisappearSec > 0L) {
            System.currentTimeMillis() + safeDisappearSec * 1000L
        } else {
            null
        }

        val opPath = "/api/v1/conversations/$matchId/messages"
        return try {
            val uid = requireUserId()
            val sortedParticipants = participantUids.distinct().sorted()
            require(sortedParticipants.size >= 2 && uid in sortedParticipants) {
                "You are not a participant in this conversation."
            }

            // Generate stable message UUID BEFORE uploading any media to Cloudflare R2
            val messageId = UUID.randomUUID().toString()

            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val payload = JSONObject().apply {
                    put("messageId", messageId)
                    put("messageType", allowedType)
                    put("text", cleanText)
                    put("disappearingSeconds", safeDisappearSec)
                    put("viewOnce", viewOnce)
                    if (expiresAtMs != null) put("expiresAtMs", expiresAtMs)
                    if (cleanGif != null) put("mediaGifId", cleanGif)
                    if (effectiveDurationSec > 0L) put("mediaDurationSec", effectiveDurationSec)
                }

                if (preparedVideo != null) {
                    val videoRemotePath = CloudMediaStorageService.buildUserPath(
                        uid = uid,
                        category = "chat_media/$matchId",
                        fileName = "$messageId.mp4"
                    )
                    val videoMeta = cloudStorage.uploadFileWithMeta(
                        file = preparedVideo.localCachedFile,
                        remotePath = videoRemotePath,
                        contentType = preparedVideo.mimeType,
                        participantUids = sortedParticipants,
                        onProgress = { p -> onProgress((p * 0.85f).coerceIn(0f, 0.85f)) }
                    ).getOrThrow()

                    if (!CloudMediaStorageService.isRemoteHttpUrl(videoMeta.downloadUrl)) {
                        throw IllegalStateException("Cloudflare R2 video upload did not return a valid URL.")
                    }
                    payload.put("mediaUrl", videoMeta.downloadUrl.take(2048))
                    if (KindredMediaConfig.isValidStoragePath(videoMeta.storagePath)) {
                        payload.put("mediaStoragePath", videoMeta.storagePath)
                    }

                    val rawThumb = preparedVideo.thumbnailDataUrl?.trim().orEmpty()
                    if (rawThumb.isNotBlank()) {
                        if (CloudMediaStorageService.isRemoteHttpUrl(rawThumb)) {
                            payload.put("thumbnailUrl", rawThumb.take(2048))
                        } else {
                            val thumbPath = CloudMediaStorageService.buildUserPath(
                                uid = uid,
                                category = "chat_media/$matchId",
                                fileName = "${messageId}_thumb.jpg"
                            )
                            val thumbMeta = cloudStorage.ensureRemoteMediaUrlWithMeta(
                                rawDataUrlOrRemoteUrl = rawThumb,
                                remotePath = thumbPath,
                                defaultContentType = "image/jpeg",
                                participantUids = sortedParticipants,
                                onProgress = { p -> onProgress((0.85f + p * 0.15f).coerceIn(0.85f, 1f)) }
                            ).getOrNull()
                            if (thumbMeta != null && CloudMediaStorageService.isRemoteHttpUrl(thumbMeta.downloadUrl)) {
                                payload.put("thumbnailUrl", thumbMeta.downloadUrl.take(2048))
                                if (KindredMediaConfig.isValidStoragePath(thumbMeta.storagePath)) {
                                    payload.put("thumbnailStoragePath", thumbMeta.storagePath)
                                }
                            }
                        }
                    }
                    payload.put("mediaMimeType", preparedVideo.mimeType.take(80))
                    payload.put("mediaByteSize", preparedVideo.sizeBytes.coerceAtLeast(0L))
                } else if (cleanMedia != null) {
                    when (allowedType) {
                        "VOICE" -> {
                            val voicePath = CloudMediaStorageService.buildUserPath(
                                uid = uid,
                                category = "chat_media/$matchId",
                                fileName = "$messageId.m4a"
                            )
                            val meta = cloudStorage.ensureRemoteMediaUrlWithMeta(
                                rawDataUrlOrRemoteUrl = cleanMedia,
                                remotePath = voicePath,
                                defaultContentType = "audio/mp4",
                                participantUids = sortedParticipants,
                                onProgress = onProgress
                            ).getOrThrow()
                            if (!CloudMediaStorageService.isRemoteHttpUrl(meta.downloadUrl)) {
                                throw IllegalStateException("Cloudflare R2 voice upload did not return a valid URL.")
                            }
                            payload.put("mediaUrl", meta.downloadUrl.take(2048))
                            if (KindredMediaConfig.isValidStoragePath(meta.storagePath)) {
                                payload.put("mediaStoragePath", meta.storagePath)
                            }
                            payload.put("mediaMimeType", "audio/mp4")
                        }
                        "PHOTO", "IMAGE" -> {
                            val photoPath = CloudMediaStorageService.buildUserPath(
                                uid = uid,
                                category = "chat_media/$matchId",
                                fileName = "$messageId.jpg"
                            )
                            val meta = cloudStorage.ensureRemoteMediaUrlWithMeta(
                                rawDataUrlOrRemoteUrl = cleanMedia,
                                remotePath = photoPath,
                                defaultContentType = "image/jpeg",
                                participantUids = sortedParticipants,
                                onProgress = onProgress
                            ).getOrThrow()
                            if (!CloudMediaStorageService.isRemoteHttpUrl(meta.downloadUrl)) {
                                throw IllegalStateException("Cloudflare R2 image upload did not return a valid URL.")
                            }
                            payload.put("mediaUrl", meta.downloadUrl.take(2048))
                            if (KindredMediaConfig.isValidStoragePath(meta.storagePath)) {
                                payload.put("mediaStoragePath", meta.storagePath)
                            }
                            payload.put("mediaMimeType", "image/jpeg")
                        }
                        else -> {
                            if (!CloudMediaStorageService.isRemoteHttpUrl(cleanMedia)) {
                                throw IllegalArgumentException("Media attachments must be uploaded to Cloudflare R2 first.")
                            }
                            payload.put("mediaUrl", cleanMedia.take(2048))
                        }
                    }
                }

                if (!storyId.isNullOrBlank()) {
                    payload.put("storyId", storyId.take(128))
                    payload.put("storyAuthorUid", storyAuthorUid.orEmpty().take(128))
                    storyPreviewUrl?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }
                        ?.let { payload.put("storyPreviewUrl", it.take(2048)) }
                    storyPreviewCaption?.takeIf { it.isNotBlank() }
                        ?.let { payload.put("storyPreviewCaption", it.take(300)) }
                }
                if (!replyToMessageId.isNullOrBlank()) {
                    payload.put("replyToMessageId", replyToMessageId.take(128))
                    replyToSenderId?.takeIf { it.isNotBlank() }?.let { payload.put("replyToSenderId", it.take(128)) }
                    replyToText?.takeIf { it.isNotBlank() }?.let { payload.put("replyToText", it.take(300)) }
                    replyToType?.takeIf { it.isNotBlank() }?.let { payload.put("replyToType", it.take(24)) }
                }

                val sentMsg = d1Api.sendMessage(matchId, payload).getOrThrow()
                recentSentMessagesFlowFor(matchId).update { current ->
                    (current.filter { it.id != sentMsg.id } + sentMsg).takeLast(30)
                }
                messageTriggerFor(matchId).update { it + 1L }
                matchesTrigger.update { it + 1L }
                Result.success(Unit)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "sendMessage timed out for $opPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "sendMessage failed for $opPath: $msg", e)
            handleD1Error(e, OperationType.WRITE, opPath)
            Result.failure(if (e is D1ApiException || e is IllegalArgumentException) e else IllegalStateException(msg, e))
        } finally {
            VideoClipHelper.cleanupPreparedUpload(preparedVideo)
            if (cleanMedia != null && cleanMedia.startsWith("file://")) {
                runCatching {
                    val f = File(cleanMedia.removePrefix("file://"))
                    if (f.name.startsWith("kindred_voice_") && f.exists()) {
                        f.delete()
                    }
                }
            }
        }
    }

    suspend fun markMessagesAsRead(matchId: String, messageIds: List<String>): Result<Unit> {
        if (matchId.isBlank() || messageIds.isEmpty()) return Result.success(Unit)
        return try {
            requireUserId()
            d1Api.markConversationRead(matchId).getOrThrow()
            messageTriggerFor(matchId).update { it + 1L }
            matchesTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/conversations/$matchId/read")
            Result.failure(e)
        }
    }

    suspend fun markViewOnceOpened(
        matchId: String,
        messageId: String,
        lingerSeconds: Long = 10L
    ): Result<Unit> {
        return try {
            requireUserId()
            d1Api.markViewOnceOpened(
                matchId = matchId,
                messageId = messageId,
                lingerSeconds = lingerSeconds.coerceIn(5L, 60L).toInt()
            ).getOrThrow()
            messageTriggerFor(matchId).update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/conversations/$matchId/messages/$messageId/view-once")
            Result.failure(e)
        }
    }

    suspend fun deleteMessage(matchId: String, messageId: String): Result<Unit> {
        return try {
            requireUserId()
            val primaryRes = d1Api.deleteMessage(matchId, messageId, forEveryone = true)
            if (primaryRes.isFailure) {
                val err = primaryRes.exceptionOrNull()
                if (err is D1ApiException && err.httpStatus == 403) {
                    // Disappeared/expired messages deleted by the recipient must delete for viewer
                    d1Api.deleteMessage(matchId, messageId, forEveryone = false).getOrThrow()
                } else {
                    throw err ?: IOException("Failed to delete message.")
                }
            }
            hiddenMessageIdsFlowFor(matchId).update { it + messageId }
            messageTriggerFor(matchId).update { it + 1L }
            matchesTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.DELETE, "/api/v1/conversations/$matchId/messages/$messageId")
            Result.failure(e)
        }
    }

    suspend fun deleteMessageForMe(matchId: String, messageId: String): Result<Unit> {
        return try {
            requireUserId()
            d1Api.deleteMessage(matchId, messageId, forEveryone = false).getOrThrow()
            hiddenMessageIdsFlowFor(matchId).update { it + messageId }
            messageTriggerFor(matchId).update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/conversations/$matchId/messages/$messageId")
            Result.failure(e)
        }
    }

    suspend fun unsendMessage(
        matchId: String,
        messageId: String,
        @Suppress("UNUSED_PARAMETER") isLastMessage: Boolean = false
    ): Result<Unit> {
        return try {
            requireUserId()
            d1Api.unsendMessage(matchId, messageId).getOrThrow()
            recentSentMessagesFlowFor(matchId).update { list ->
                list.map { if (it.id == messageId) it.copy(unsent = true, text = "", mediaDataUrl = null, thumbnailDataUrl = null) else it }
            }
            olderMessagesFlowFor(matchId).update { list ->
                list.map { if (it.id == messageId) it.copy(unsent = true, text = "", mediaDataUrl = null, thumbnailDataUrl = null) else it }
            }
            messageTriggerFor(matchId).update { it + 1L }
            matchesTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/conversations/$matchId/messages/$messageId/unsend")
            Result.failure(e)
        }
    }

    suspend fun searchMessagesAcrossMatches(
        userId: String,
        matchIds: List<String>,
        query: String
    ): List<Pair<String, ChatMessage>> {
        val q = query.trim()
        if (q.isBlank() || userId.isBlank()) return emptyList()
        val allowedIds = matchIds.toSet()
        return d1Api.searchMessages(query = q, limit = 50).getOrElse { emptyList() }
            .filter { msg ->
                !msg.unsent &&
                    !msg.isDeletedFor(userId) &&
                    !msg.isExpiredAt() &&
                    (allowedIds.isEmpty() || msg.matchId in allowedIds)
            }
            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
            .map { it.matchId to it }
    }

    suspend fun updateMatchDisappearingTimer(matchId: String, ttlSeconds: Long): Result<Unit> {
        val allowedTtl = when (ttlSeconds) {
            30L, 300L, 86400L -> ttlSeconds
            else -> 0L
        }
        return try {
            requireUserId()
            d1Api.setDisappearingTimer(matchId, allowedTtl).getOrThrow()
            matchesTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/conversations/$matchId/disappearing")
            Result.failure(e)
        }
    }

    suspend fun setTypingStatus(matchId: String, isTyping: Boolean): Result<Unit> {
        if (matchId.isBlank() || currentUidOrNull() == null) return Result.success(Unit)
        return try {
            d1Api.setTypingStatus(matchId, isTyping).getOrThrow()
            typingTriggerFor(matchId).update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.WRITE, "/api/v1/conversations/$matchId/typing")
            Result.failure(e)
        }
    }

    suspend fun startCall(
        matchId: String,
        calleeUid: String,
        participantUids: List<String>,
        callType: String
    ): Result<String> {
        val safeCallType = if (callType == "VOICE") "VOICE" else "VIDEO"
        return try {
            val uid = requireUserId()
            val sortedParticipants = participantUids.distinct().sorted()
            require(sortedParticipants.size >= 2 && uid in sortedParticipants && calleeUid in sortedParticipants && uid != calleeUid) {
                "Invalid call participants."
            }
            val callId = "call_${UUID.randomUUID()}"
            val callerName = profileMemoryCache[uid]?.second?.displayName.orEmpty()
            val calleeName = profileMemoryCache[calleeUid]?.second?.displayName.orEmpty()
            val created = d1Api.startCall(
                matchId = matchId,
                payload = JSONObject()
                    .put("callId", callId)
                    .put("calleeUid", calleeUid)
                    .put("callType", safeCallType)
                    .put("callerName", callerName)
                    .put("calleeName", calleeName)
            ).getOrThrow()
            callTriggerFor(matchId).update { it + 1L }
            Result.success(created.id.ifBlank { callId })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.CREATE, "/api/v1/conversations/$matchId/calls")
            Result.failure(e)
        }
    }

    suspend fun updateCallSession(
        matchId: String,
        callId: String,
        status: String? = null,
        callerMuted: Boolean? = null,
        calleeMuted: Boolean? = null,
        callerCameraOn: Boolean? = null,
        calleeCameraOn: Boolean? = null
    ): Result<Unit> {
        return try {
            requireUserId()
            val payload = JSONObject()
            if (status in setOf("RINGING", "ACTIVE", "CONNECTED", "DECLINED", "REJECTED", "MISSED", "ENDED") && status != null) {
                payload.put("status", status)
            }
            if (callerMuted != null) payload.put("callerMuted", callerMuted)
            if (calleeMuted != null) payload.put("calleeMuted", calleeMuted)
            if (callerCameraOn != null) payload.put("callerCameraOn", callerCameraOn)
            if (calleeCameraOn != null) payload.put("calleeCameraOn", calleeCameraOn)
            d1Api.updateCall(matchId, callId, payload).getOrThrow()
            callTriggerFor(matchId).update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.UPDATE, "/api/v1/conversations/$matchId/calls/$callId")
            Result.failure(e)
        }
    }

    suspend fun sendCallAudioChunk(
        matchId: String,
        callId: String,
        participantUids: List<String>,
        seq: Long,
        sampleRateHz: Int,
        audioBase64: String
    ): Result<Unit> {
        if (matchId.isBlank() || callId.isBlank() || audioBase64.isBlank() || participantUids.size < 2) {
            return Result.success(Unit)
        }
        return try {
            requireUserId()
            d1Api.sendCallAudioChunk(
                matchId = matchId,
                callId = callId,
                seq = seq,
                sampleRateHz = sampleRateHz,
                audioBase64 = audioBase64.take(40_000)
            ).getOrThrow()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.CREATE, "/api/v1/conversations/$matchId/calls/$callId/chunks")
            Result.failure(e)
        }
    }

    suspend fun sendCallVideoFrame(
        matchId: String,
        callId: String,
        participantUids: List<String>,
        seq: Long,
        frameBase64: String
    ): Result<Unit> {
        if (matchId.isBlank() || callId.isBlank() || frameBase64.isBlank() || participantUids.size < 2) {
            return Result.success(Unit)
        }
        return try {
            requireUserId()
            d1Api.sendCallVideoFrame(
                matchId = matchId,
                callId = callId,
                seq = seq,
                frameBase64 = frameBase64.take(120_000)
            ).getOrThrow()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.WRITE, "/api/v1/conversations/$matchId/calls/$callId/chunks")
            Result.failure(e)
        }
    }

    suspend fun endCallAndLogMessage(
        matchId: String,
        callId: String,
        participantUids: List<String>,
        callType: String,
        durationSeconds: Long,
        declined: Boolean
    ): Result<Unit> {
        val status = if (declined) "REJECTED" else "ENDED"
        val updateResult = try {
            requireUserId()
            d1Api.updateCall(
                matchId = matchId,
                callId = callId,
                payload = JSONObject()
                    .put("status", status)
                    .put("durationSec", durationSeconds.coerceAtLeast(0L))
            ).map { }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        callTriggerFor(matchId).update { it + 1L }
        if (updateResult.isFailure) return updateResult
        val label = when {
            declined -> if (callType == "VIDEO") "Missed video call" else "Missed voice call"
            durationSeconds > 0 -> {
                val mins = durationSeconds / 60L
                val secs = durationSeconds % 60L
                val fmt = if (mins > 0) "${mins}m ${secs}s" else "${secs}s"
                if (callType == "VIDEO") "Video call • $fmt" else "Voice call • $fmt"
            }
            else -> if (callType == "VIDEO") "Video call ended" else "Voice call ended"
        }
        return sendMessage(
            matchId = matchId,
            participantUids = participantUids,
            text = label,
            messageType = "CALL",
            mediaDurationSec = durationSeconds.coerceAtLeast(0L)
        )
    }

    suspend fun unmatch(matchId: String): Result<Unit> {
        return try {
            requireUserId()
            d1Api.deleteConversation(matchId).getOrThrow()
            matchesTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.DELETE, "/api/v1/conversations/$matchId")
            Result.failure(e)
        }
    }

    suspend fun blockUser(targetUserId: String, reason: String? = null): Result<Unit> {
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid target user to block."
            }
            val cleanName = reason?.trim()?.take(80)
                ?: profileMemoryCache[targetUserId]?.second?.displayName.orEmpty()
            d1Api.blockUser(targetUserId, displayName = cleanName).getOrThrow()
            blocksTrigger.update { it + 1L }
            matchesTrigger.update { it + 1L }
            discoveryTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.WRITE, "/api/v1/blocks")
            Result.failure(e)
        }
    }

    suspend fun unblockUser(targetUserId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid user to unblock."
            }
            d1Api.unblockUser(targetUserId).getOrThrow()
            blocksTrigger.update { it + 1L }
            discoveryTrigger.update { it + 1L }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.DELETE, "/api/v1/blocks/$targetUserId")
            Result.failure(e)
        }
    }

    suspend fun submitReport(
        reportedUid: String,
        reason: String,
        details: String = "",
        sourceSurface: String = "PROFILE",
        matchId: String? = null
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            require(reportedUid.isNotBlank() && reportedUid != uid) {
                "Invalid profile to report."
            }
            val cleanReason = reason.trim().take(100)
            require(cleanReason.length >= 2) { "Please choose a reason for reporting." }
            val safeSurface = when (sourceSurface.uppercase()) {
                "DISCOVER", "HOME_FEED", "SEARCH", "CHAT", "PROFILE", "VIDEO_FEED", "STORY", "FEED_POST" -> sourceSurface.uppercase()
                else -> "PROFILE"
            }
            val payload = JSONObject().apply {
                put("reportedUid", reportedUid)
                put("reason", cleanReason)
                put("sourceSurface", safeSurface)
                val cleanDetails = details.trim().take(500)
                if (cleanDetails.isNotBlank()) put("details", cleanDetails)
                if (!matchId.isNullOrBlank()) put("matchId", matchId)
            }
            d1Api.submitReport(payload).getOrThrow()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.CREATE, "/api/v1/reports")
            Result.failure(e)
        }
    }

    private fun profileFieldError(payload: Map<String, Any>): String? {
        payload["displayName"]?.let { v ->
            if (v !is String || v.length !in 1..40) {
                return "Display name must be between 1 and 40 characters."
            }
        }
        payload["age"]?.let { v ->
            val age = v as? Long
            if (age == null || age !in 18L..99L) return "Age must be between 18 and 99."
        }
        payload["gender"]?.let { v ->
            if (v !is String || v !in KindredConstants.GENDER_OPTIONS) {
                return "Gender must be one of ${KindredConstants.GENDER_OPTIONS.joinToString(", ")}."
            }
        }
        payload["bio"]?.let { v ->
            if (v !is String || v.length > 500) return "Bio must be 500 characters or fewer."
        }
        payload["dateOfBirth"]?.let { v ->
            if (v !is String || v.length > 16) return "Date of birth must be 16 characters or fewer."
        }
        payload["pronouns"]?.let { v ->
            if (v !is String || v.length > 30) return "Pronouns must be 30 characters or fewer."
        }
        payload["profileLink"]?.let { v ->
            if (v !is String || v.length > 200) return "Profile link must be 200 characters or fewer."
        }
        payload["pageInfo"]?.let { v ->
            if (v !is String || v.length > 100) return "Page info must be 100 characters or fewer."
        }
        payload["category"]?.let { v ->
            if (v !is String || v.length > 60) return "Category must be 60 characters or fewer."
        }
        (payload["interests"] as? List<*>)?.let { list ->
            if (list.size > 12) return "Choose up to 12 interests."
            val first = list.firstOrNull()
            if (first != null && (first !is String || first.length > 40)) {
                return "Each interest must be 40 characters or fewer."
            }
        }
        (payload["profilePhotos"] as? List<*>)?.let { list ->
            if (list.size > KindredConstants.MAX_PROFILE_PHOTOS) {
                return "You can have at most ${KindredConstants.MAX_PROFILE_PHOTOS} profile photos."
            }
            val first = list.firstOrNull()
            if (first != null && (first !is String || first.length > 500_000)) {
                return "The first profile photo is too large. Choose a smaller image."
            }
        }
        (payload["photoDataUrl"] as? String)?.let { url ->
            if (url.length > 500_000) return "The profile photo is too large. Choose a smaller image."
        }
        (payload["photoStoragePaths"] as? List<*>)?.let { list ->
            if (list.size > 12) return "Too many stored photo paths were sent."
            val first = list.firstOrNull()
            if (first != null && first !is String) return "A stored photo path is invalid."
        }
        return null
    }

    companion object {
        private const val DISCOVERY_PAGE_SIZE = 30
        private const val MESSAGE_PAGE_SIZE = 40
        private const val PROFILE_CACHE_TTL_MS = 120_000L
        private const val POLL_INTERVAL_MS = 10_000L
        private const val MESSAGE_POLL_INTERVAL_MS = 3_500L
        private const val CALL_POLL_INTERVAL_MS = 2_000L
        private const val CALL_MEDIA_POLL_INTERVAL_MS = 500L
    }
}

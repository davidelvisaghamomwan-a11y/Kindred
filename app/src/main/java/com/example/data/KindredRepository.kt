package com.example.data

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.R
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
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

private const val PROFILE_PHOTO_MAX_DIM = 1080
private const val PROFILE_PHOTO_JPEG_QUALITY = 75
private const val PROFILE_PHOTO_CLEANUP_MAX_DELETES = 1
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

class KindredRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
    private val geoService: GeoHashMatchingService = GeoHashMatchingService(db, auth),
    private val socialRepo: SocialAndMediaRepository = SocialAndMediaRepository(db, auth),
    private val cloudStorage: CloudMediaStorageService = CloudMediaStorageService(authProvider = { auth })
) {
    val socialRepository: SocialAndMediaRepository
        get() = socialRepo

    private val extraDiscoverableProfiles = kotlinx.coroutines.flow.MutableStateFlow<List<PublicProfile>>(emptyList())
    private var discoverableProfilesCursor: DocumentSnapshot? = null
    private val _hasMoreDiscoverableProfiles = kotlinx.coroutines.flow.MutableStateFlow(false)
    val hasMoreDiscoverableProfiles: kotlinx.coroutines.flow.StateFlow<Boolean> = _hasMoreDiscoverableProfiles.asStateFlow()
    private val isLoadingMoreDiscoverableProfiles = java.util.concurrent.atomic.AtomicBoolean(false)

    constructor(context: Context) : this(
        runCatching {
            val dbId = context.applicationContext.getString(R.string.firestore_database_id).trim()
            if (dbId.isNotBlank() && dbId != "(default)") {
                FirebaseFirestore.getInstance(dbId)
            } else {
                FirebaseFirestore.getInstance()
            }
        }.getOrElse { FirebaseFirestore.getInstance() }
    )

    private data class UploadedProfilePhotos(
        val urls: List<String>,
        val storagePaths: List<String>
    )

    /**
     * Decodes the bytes behind a locally-held profile photo (a data URL or a local file path) and
     * compresses them to a max-1080px JPEG. Returns null for anything that is not local image bytes,
     * so the caller keeps the existing upload path unchanged.
     */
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

    /**
     * Deletes the Storage objects behind this user's previous profile photos once the replacement
     * set has been uploaded and written to Firestore.
     *
     * Only paths under the user's own prefix are touched, paths still referenced by the new set are
     * kept, and a failed delete is logged instead of failing the save.
     */
    private suspend fun deleteSupersededProfilePhotos(
        uid: String,
        previous: PublicProfile?,
        newUrls: List<String>,
        newStoragePaths: List<String>
    ) {
        if (previous == null) return
        // Do NOT bulk-delete legacy dating-app multi-photo objects in R2 without an explicit
        // backed-up migration pass. Only replace a single superseded active avatar object.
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

        // Last gate: re-read the saved profile and refuse to delete anything it still references.
        // This is what stops a slow cleanup from removing the picture that is now active.
        val latest = runCatching {
            db.collection("publicProfiles").document(uid)
                .get(Source.SERVER).await()
                .toObjectSafe<PublicProfile>()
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

        val perPhotoMaxBytes = (420_000 / cleanedInput.size.coerceAtLeast(1)).coerceIn(32_000, 115_000)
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
                            "Cloudflare Worker upload failed for profile photo $index ($remotePath): ${err.message}",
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
                Log.e(
                    CloudMediaStorageService.TAG,
                    "Cloudflare Worker upload failed for $remotePath: ${err.message}",
                    err
                )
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

            val publicRef = db.collection("publicProfiles").document(uid)
            val publicSnap = publicRef.get().await()
            val existingPublic = publicSnap.toObjectSafe<PublicProfile>()

            // A document that exists but could not be parsed must never be replaced wholesale by
            // the creation payload: that would erase bio, gender, verification and the picture.
            if (publicSnap.exists() && existingPublic == null) {
                return Result.failure(
                    IllegalStateException(
                        "Could not load your saved profile. Please try again in a moment."
                    )
                )
            }

            // Replace legacy multi-photo arrays with the single currently active uploaded photo.
            val updatedPhotos = listOf(downloadUrl)
            val updatedPaths = listOf(storagePath)

            val batch = db.batch()
            if (publicSnap.exists() && existingPublic != null) {
                // Single source of truth for the persisted picture fields: permanent URL only.
                val updates = mutableMapOf<String, Any>().apply {
                    putAll(ProfilePhotoPersistence.firestorePhotoFields(downloadUrl, storagePath))
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                batch.update(publicRef, updates)

                val geohash = existingPublic.geohash.ifBlank {
                    GeoHashUtils.encode(
                        existingPublic.coarseLatitude,
                        existingPublic.coarseLongitude,
                        precision = 7
                    )
                }
                val geoProfilePayload = buildGeoCellPayload(
                    uid = uid,
                    displayName = existingPublic.displayName,
                    age = existingPublic.age,
                    gender = existingPublic.gender,
                    bio = existingPublic.bio,
                    cityLabel = existingPublic.cityLabel,
                    country = existingPublic.country,
                    coarseLat = existingPublic.coarseLatitude,
                    coarseLng = existingPublic.coarseLongitude,
                    interests = existingPublic.interests,
                    photoDataUrl = downloadUrl,
                    photoStoragePath = storagePath.takeIf { it.isNotBlank() },
                    profilePhotos = updatedPhotos,
                    photoStoragePaths = updatedPaths,
                    discoverable = existingPublic.discoverable,
                    dateOfBirth = existingPublic.dateOfBirth,
                    profileCompleted = existingPublic.profileCompleted,
                    existingPublic = existingPublic
                )
                geoService.stageGeoCellIndexMutations(
                    batch = batch,
                    userId = uid,
                    geohash = geohash,
                    discoverable = existingPublic.discoverable,
                    previousGeoHash3 = existingPublic.geohash3,
                    previousGeoHash4 = existingPublic.geohash4,
                    baseProfileFields = geoProfilePayload,
                    createMissingCells = true
                )
            } else {
                val privateSnap = runCatching { db.collection("users").document(uid).get().await() }.getOrNull()
                val existingPrivate = privateSnap?.toObjectSafe<PrivateUser>()
                val fallbackName = existingPrivate?.email?.substringBefore("@")
                    ?.trim()?.take(40)?.takeIf { it.length >= 2 }
                    ?: "Kindred Member"
                val lat = existingPrivate?.exactLatitude ?: 37.7749
                val lng = existingPrivate?.exactLongitude ?: -122.4194
                val geohash = GeoHashUtils.encode(lat, lng, precision = 7)
                val geohash3 = geohash.take(3)
                val geohash4 = geohash.take(4)

                val createPayload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "displayName" to fallbackName,
                    "age" to 25L,
                    "gender" to "Woman",
                    "bio" to "",
                    "cityLabel" to "San Francisco",
                    "country" to "United States",
                    "coarseLatitude" to lat,
                    "coarseLongitude" to lng,
                    "geohash" to geohash,
                    "geohash3" to geohash3,
                    "geohash4" to geohash4,
                    "interests" to emptyList<String>(),
                    "avatarSeed" to uid.take(40),
                    "discoverable" to true,
                    "profileCompleted" to false,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                createPayload.putAll(
                    ProfilePhotoPersistence.firestorePhotoFields(downloadUrl, storagePath)
                )
                batch.set(publicRef, createPayload)

                val geoProfilePayload = buildGeoCellPayload(
                    uid = uid,
                    displayName = fallbackName,
                    age = 25L,
                    gender = "Woman",
                    bio = "",
                    cityLabel = "San Francisco",
                    country = "United States",
                    coarseLat = lat,
                    coarseLng = lng,
                    interests = emptyList(),
                    photoDataUrl = downloadUrl,
                    photoStoragePath = storagePath.takeIf { it.isNotBlank() },
                    profilePhotos = updatedPhotos,
                    photoStoragePaths = updatedPaths,
                    discoverable = true,
                    dateOfBirth = "",
                    profileCompleted = false,
                    existingPublic = null
                )
                geoService.stageGeoCellIndexMutations(
                    batch = batch,
                    userId = uid,
                    geohash = geohash,
                    discoverable = true,
                    previousGeoHash3 = null,
                    previousGeoHash4 = null,
                    baseProfileFields = geoProfilePayload,
                    createMissingCells = true
                )
            }

            batch.commit().await()
            verifyPersistedProfilePhoto(
                documentRef = publicRef,
                downloadUrl = downloadUrl,
                storagePath = storagePath
            )
            deleteSupersededProfilePhotos(
                uid = uid,
                previous = existingPublic,
                newUrls = updatedPhotos,
                newStoragePaths = updatedPaths
            )
            Result.success(meta)
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(
                error = e,
                operation = "profile picture update",
                documentPath = "publicProfiles/$uid"
            )
            Log.e(CloudMediaStorageService.TAG, "uploadSingleProfilePicture failed: $msg", e)
            Result.failure(if (e is WorkerMediaException) e else IllegalStateException(msg, e))
        }
    }

    /**
     * Confirms the permanent Cloudinary URL actually landed on the profile document.
     *
     * Success is only reported after this check: a commit that did not leave the new picture in
     * Firestore must surface as a failure instead of an avatar that reverts moments later.
     */
    private suspend fun verifyPersistedProfilePhoto(
        documentRef: DocumentReference,
        downloadUrl: String,
        storagePath: String
    ) {
        suspend fun readPersisted(): PublicProfile? {
            return runCatching {
                documentRef.get(Source.SERVER).await().toObjectSafe<PublicProfile>()
            }.getOrNull() ?: runCatching {
                documentRef.get(Source.DEFAULT).await().toObjectSafe<PublicProfile>()
            }.getOrNull()
        }

        val firstRead = readPersisted() ?: return
        if (firstRead.photoDataUrl?.trim() == downloadUrl) return

        // One corrective write, exactly like the batch, before failing.
        val repaired = runCatching {
            documentRef.update(
                ProfilePhotoPersistence.firestorePhotoFields(downloadUrl, storagePath) +
                    mapOf("updatedAt" to FieldValue.serverTimestamp())
            ).await()
        }
        if (repaired.isFailure) {
            Log.e(
                CloudMediaStorageService.TAG,
                "Profile photo repair write failed for ${documentRef.path}",
                repaired.exceptionOrNull()
            )
        }
        if (readPersisted()?.photoDataUrl?.trim() != downloadUrl) {
            throw IllegalStateException(
                "Profile picture uploaded but could not be saved to your profile. Please try again."
            )
        }
    }

    /**
     * Re-reads the saved profile and fails when the just-written content is not actually there.
     *
     * Only an ordinary profile save calls this: a reported success means Firestore confirmed the
     * bio, gender and active picture, so the UI can never show "saved" for a write that vanished.
     */
    private suspend fun verifyProfileContentPersisted(
        uid: String,
        merge: ProfileContentMerge.Resolved,
        keepPhotoMustRemain: Boolean
    ) {
        val snap = runCatching {
            db.collection("publicProfiles").document(uid).get(Source.SERVER).await()
        }.getOrElse {
            throw IllegalStateException(
                "Your profile changes could not be confirmed. Please check your connection and try again."
            )
        }
        val confirmed = ProfileWriteVerification.isConfirmed(
            merge = merge,
            saved = ProfileWriteVerification.SavedProfile(
                displayName = snap.getString("displayName"),
                gender = snap.getString("gender"),
                bio = snap.getString("bio"),
                photoDataUrl = snap.getString("photoDataUrl")
            ),
            keepPhotoMustRemain = keepPhotoMustRemain
        )
        if (!confirmed) {
            throw IllegalStateException(
                "Your profile changes could not be saved. Please try again."
            )
        }
    }

    /**
     * True when the signed-in account really has a `publicProfiles` document on the server.
     *
     * Used before profile bootstrap so a transient null snapshot can never be mistaken for a
     * missing profile and rewrite saved bio, gender, verification or picture with defaults.
     * On a read error it reports `true` so nothing destructive happens.
     */
    suspend fun publicProfileExistsOnServer(): Boolean {
        return runCatching {
            val uid = requireUserId()
            db.collection("publicProfiles").document(uid).get(Source.SERVER).await().exists()
        }.getOrDefault(true)
    }

    /**
     * Audits the signed-in user's own `publicProfiles/{uid}` + synced `geoCells` and removes
     * stale/duplicate/malformed/legacy dating-app gallery photo references while preserving the
     * user's current active profile photo. Writes a local JSON backup before mutating Firestore
     * and never deletes any R2 objects or other users' data.
     */
    suspend fun cleanupLegacyProfilePhotosForCurrentUser(
        backupDir: File? = null
    ): Result<ProfilePhotoCleanupReport> {
        var docPath = "publicProfiles"
        return try {
            val uid = requireUserId()
            val publicRef = db.collection("publicProfiles").document(uid)
            docPath = publicRef.path
            val publicSnap = publicRef.get().await()
            val existingPublic = publicSnap.toObjectSafe<PublicProfile>()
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

            var appliedActivePath: String? = null

            // Re-audit the freshest document inside a transaction. Writing a cleanup decision
            // computed from an older snapshot could erase a picture uploaded in the meantime.
            val appliedReport: ProfilePhotoAuditReport? = db.runTransaction { tx ->
                val latestPublic = tx.get(publicRef).toObjectSafe<PublicProfile>()
                    ?: return@runTransaction null
                val fresh = latestPublic.auditProfilePhotos()
                if (!fresh.needsFirestoreCleanup) return@runTransaction null

                val keepPhotos = listOfNotNull(fresh.activePhotoUrl)
                val keepPaths = listOfNotNull(
                    fresh.activeStoragePath?.takeIf { KindredMediaConfig.isValidStoragePath(it) }
                )
                val updates = mutableMapOf<String, Any>(
                    "profilePhotos" to keepPhotos,
                    "photoStoragePaths" to keepPaths,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (fresh.activePhotoUrl != null) {
                    updates["photoDataUrl"] = fresh.activePhotoUrl
                } else if (latestPublic.photoDataUrl != null) {
                    updates["photoDataUrl"] = FieldValue.delete()
                }
                val activePath = keepPaths.firstOrNull()
                if (activePath != null) {
                    updates["photoStoragePath"] = activePath
                } else if (latestPublic.photoStoragePath != null) {
                    updates["photoStoragePath"] = FieldValue.delete()
                }

                val geohash = latestPublic.geohash.ifBlank {
                    GeoHashUtils.encode(
                        latestPublic.coarseLatitude,
                        latestPublic.coarseLongitude,
                        precision = 7
                    )
                }
                val geoPayload = buildGeoCellPayload(
                    uid = uid,
                    displayName = latestPublic.displayName,
                    age = latestPublic.age,
                    gender = latestPublic.gender,
                    bio = latestPublic.bio,
                    cityLabel = latestPublic.cityLabel,
                    country = latestPublic.country,
                    coarseLat = latestPublic.coarseLatitude,
                    coarseLng = latestPublic.coarseLongitude,
                    interests = latestPublic.interests,
                    photoDataUrl = fresh.activePhotoUrl,
                    photoStoragePath = activePath,
                    profilePhotos = keepPhotos,
                    photoStoragePaths = keepPaths,
                    discoverable = latestPublic.discoverable,
                    dateOfBirth = latestPublic.dateOfBirth,
                    profileCompleted = latestPublic.profileCompleted,
                    existingPublic = latestPublic
                )
                geoService.stageGeoCellIndexMutations(
                    transaction = tx,
                    userId = uid,
                    geohash = geohash,
                    discoverable = latestPublic.discoverable,
                    previousGeoHash3 = latestPublic.geohash3,
                    previousGeoHash4 = latestPublic.geohash4,
                    baseProfileFields = geoPayload,
                    createMissingCells = false
                )
                tx.update(publicRef, updates)
                appliedActivePath = activePath
                fresh
            }.await()

            val finalReport = appliedReport ?: report
            Log.i(
                CloudMediaStorageService.TAG,
                "Cleaned legacy profile photos for $uid: removedRefs=${if (appliedReport != null) finalReport.safeToRemoveFromFirestoreArrays.size else 0}, backup=$backupPath"
            )
            Result.success(
                ProfilePhotoCleanupReport(
                    uid = uid,
                    cleaned = appliedReport != null,
                    activePhotoUrl = finalReport.activePhotoUrl,
                    activeStoragePath = appliedActivePath ?: finalReport.activeStoragePath,
                    removedRefsCount = if (appliedReport != null) finalReport.safeToRemoveFromFirestoreArrays.size else 0,
                    removedOrphanedPathsCount = if (appliedReport != null) finalReport.orphanedStoragePaths.size else 0,
                    backupFilePath = backupPath,
                    audit = finalReport
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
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

    fun observePrivateUser(userId: String): Flow<PrivateUser?> = flow {
        if (userId.isBlank() || auth.currentUser == null) {
            emit(null)
            return@flow
        }
        val path = "users/$userId"
        emitAll(
            db.collection("users").document(userId)
                .snapshots()
                .map { snap -> snap.toObjectSafe<PrivateUser>() }
                .catch { handleStreamError(it, OperationType.GET, path, userId) }
        )
    }

    private val profileMemoryCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, PublicProfile>>()
    private val PROFILE_CACHE_TTL_MS = 120_000L

    fun observeMyPublicProfile(userId: String): Flow<PublicProfile?> = flow {
        if (userId.isBlank() || auth.currentUser == null) {
            emit(null)
            return@flow
        }
        val cached = profileMemoryCache[userId]?.takeIf { System.currentTimeMillis() - it.first <= PROFILE_CACHE_TTL_MS }?.second
        if (cached != null) {
            emit(cached)
        }
        val path = "publicProfiles/$userId"
        emitAll(
            db.collection("publicProfiles").document(userId)
                .snapshots()
                .map { snap ->
                    val profile = snap.toObjectSafe<PublicProfile>()
                    if (profile != null) {
                        profileMemoryCache[userId] = System.currentTimeMillis() to profile
                    }
                    profile
                }
                .catch { handleStreamError(it, OperationType.GET, path, userId) }
        )
    }

    fun observeDiscoverableProfiles(userId: String): Flow<List<PublicProfile>> {
        if (userId.isBlank() || auth.currentUser == null) return flowOf(emptyList())
        val firstPage = flow {
            val path = "publicProfiles"
            emitAll(
                db.collection("publicProfiles")
                    .whereEqualTo("discoverable", true)
                    .limit(DISCOVERY_PAGE_SIZE)
                    .snapshots()
                    .map { snap ->
                        if (extraDiscoverableProfiles.value.isEmpty()) {
                            discoverableProfilesCursor = snap.documents.lastOrNull()
                        }
                        _hasMoreDiscoverableProfiles.value = snap.documents.size.toLong() >= DISCOVERY_PAGE_SIZE
                        FirestoreReadMonitor.recordSnapshot("publicProfiles", snap)
                        snap.toObjectsSafe<PublicProfile>()
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, userId) }
            )
        }
        return kotlinx.coroutines.flow.combine(firstPage, extraDiscoverableProfiles) { first, extra ->
            (first + extra).distinctBy { it.userId }
        }
    }

    fun submitExternalDiscoverableProfiles(profiles: List<PublicProfile>) {
        if (profiles.isNotEmpty()) {
            extraDiscoverableProfiles.value = (extraDiscoverableProfiles.value + profiles).distinctBy { it.userId }
        }
    }

    suspend fun loadMoreDiscoverableProfiles(userId: String): Result<Unit> {
        if (userId.isBlank() || auth.currentUser == null || !_hasMoreDiscoverableProfiles.value ||
            !isLoadingMoreDiscoverableProfiles.compareAndSet(false, true)
        ) return Result.success(Unit)
        val cursor = discoverableProfilesCursor ?: run {
            isLoadingMoreDiscoverableProfiles.set(false)
            return Result.success(Unit)
        }
        return try {
            val query = db.collection("publicProfiles")
                .whereEqualTo("discoverable", true)
                .startAfter(cursor)
                .limit(DISCOVERY_PAGE_SIZE)
            val snap = try { query.get(com.google.firebase.firestore.Source.SERVER).await() }
            catch (_: Exception) { query.get(com.google.firebase.firestore.Source.DEFAULT).await() }
            discoverableProfilesCursor = snap.documents.lastOrNull() ?: cursor
            _hasMoreDiscoverableProfiles.value = snap.documents.size.toLong() >= DISCOVERY_PAGE_SIZE
            FirestoreReadMonitor.recordSnapshot("publicProfiles_page", snap)
            extraDiscoverableProfiles.value = (extraDiscoverableProfiles.value + snap.toObjectsSafe<PublicProfile>())
                .distinctBy { it.userId }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "publicProfiles")
            Result.failure(e)
        } finally {
            isLoadingMoreDiscoverableProfiles.set(false)
        }
    }

    companion object {
        private const val DISCOVERY_PAGE_SIZE = 30L
    }

    fun observeMyOutgoingSwipes(userId: String): Flow<List<SwipeRecord>> = flow {
        if (userId.isBlank() || auth.currentUser == null) {
            emit(emptyList())
            return@flow
        }
        val path = "swipes"
        emitAll(
            db.collection("swipes")
                .whereEqualTo("fromUserId", userId)
                .snapshots()
                .map { snap -> snap.toObjectsSafe<SwipeRecord>() }
                .catch { handleStreamError(it, OperationType.LIST, path, userId) }
        )
    }

    fun observeMyMatches(userId: String): Flow<List<MatchRecord>> = flow {
        if (userId.isBlank() || auth.currentUser == null) {
            emit(emptyList())
            return@flow
        }
        val path = "matches"
        emitAll(
            db.collection("matches")
                .whereArrayContains("participantUids", userId)
                .snapshots()
                .map { snap ->
                    snap.toObjectsSafe<MatchRecord>()
                        .sortedByDescending { it.lastMessageAt ?: it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { handleStreamError(it, OperationType.LIST, path, userId) }
        )
    }

    fun observeMessages(matchId: String, userId: String): Flow<List<ChatMessage>> = flow {
        val path = "matches/$matchId/messages"
        emitAll(
            db.collection("matches").document(matchId).collection("messages")
                .whereArrayContains("participantUids", userId)
                .snapshots()
                .map { snap ->
                    snap.toObjectsSafe<ChatMessage>()
                        .sortedBy { it.createdAt ?: Timestamp(Long.MAX_VALUE, 0) }
                }
                .catch { handleStreamError(it, OperationType.LIST, path, userId) }
        )
    }

    fun observePartnerTyping(matchId: String, partnerUserId: String, viewerUserId: String): Flow<TypingStatus?> {
        if (matchId.isBlank() || partnerUserId.isBlank() || viewerUserId.isBlank()) {
            return flowOf(null)
        }
        val path = "matches/$matchId/typing/$partnerUserId"
        return flow {
            emitAll(
                db.collection("matches").document(matchId).collection("typing").document(partnerUserId)
                    .snapshots()
                    .map { snap -> snap.toObjectSafe<TypingStatus>() }
                    .catch { handleStreamError(it, OperationType.GET, path, viewerUserId) }
            )
        }
    }

    fun observeMatchCalls(matchId: String, viewerUserId: String): Flow<List<CallSession>> {
        if (matchId.isBlank() || viewerUserId.isBlank()) {
            return flowOf(emptyList())
        }
        val path = "matches/$matchId/calls"
        return flow {
            emitAll(
                db.collection("matches").document(matchId).collection("calls")
                    .whereArrayContains("participantUids", viewerUserId)
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<CallSession>()
                            .sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, viewerUserId) }
            )
        }
    }

    fun observeCallAudioChunks(
        matchId: String,
        callId: String,
        viewerUserId: String
    ): Flow<List<CallAudioChunk>> {
        if (matchId.isBlank() || callId.isBlank() || viewerUserId.isBlank()) {
            return flowOf(emptyList())
        }
        val path = "matches/$matchId/calls/$callId/audioChunks"
        return flow {
            emitAll(
                db.collection("matches")
                    .document(matchId)
                    .collection("calls")
                    .document(callId)
                    .collection("audioChunks")
                    .whereArrayContains("participantUids", viewerUserId)
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<CallAudioChunk>()
                            .sortedBy { it.seq }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, viewerUserId) }
            )
        }
    }

    fun observeCallVideoFrames(
        matchId: String,
        callId: String,
        viewerUserId: String
    ): Flow<List<CallVideoFrame>> {
        if (matchId.isBlank() || callId.isBlank() || viewerUserId.isBlank()) {
            return flowOf(emptyList())
        }
        val path = "matches/$matchId/calls/$callId/videoFrames"
        return flow {
            emitAll(
                db.collection("matches")
                    .document(matchId)
                    .collection("calls")
                    .document(callId)
                    .collection("videoFrames")
                    .whereArrayContains("participantUids", viewerUserId)
                    .snapshots()
                    .map { snap ->
                        snap.toObjectsSafe<CallVideoFrame>()
                            .sortedByDescending { it.seq }
                    }
                    .catch { handleStreamError(it, OperationType.LIST, path, viewerUserId) }
            )
        }
    }

    fun observeUserPresence(targetUserId: String, viewerUserId: String): Flow<UserPresence?> {
        if (targetUserId.isBlank() || viewerUserId.isBlank()) {
            return flowOf(null)
        }
        val path = "presence/$targetUserId"
        return flow {
            emitAll(
                db.collection("presence").document(targetUserId)
                    .snapshots()
                    .map { snap -> snap.toObjectSafe<UserPresence>() }
                    .catch { handleStreamError(it, OperationType.GET, path, viewerUserId) }
            )
        }
    }

    suspend fun updatePresence(online: Boolean, hideOnlineStatus: Boolean? = null): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.success(Unit)
        val docRef = db.collection("presence").document(uid)
        return try {
            // One merge write instead of get()+update(). The foreground heartbeat calls this
            // every 45s, so the preceding read doubled the quota cost of keeping presence fresh
            // (the read itself plus the rule lookups it triggers). A merge set still creates the
            // document on first use, and the rules validate the merged result either way.
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "online" to online,
                "lastSeenAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (hideOnlineStatus != null) {
                payload["hideOnlineStatus"] = hideOnlineStatus
            }
            docRef.set(payload, SetOptions.merge()).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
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

        var docPath = "publicProfiles"
        return try {
            val uid = requireUserId()
            val publicRef = db.collection("publicProfiles").document(uid)
            docPath = publicRef.path

            // The public profile is the authoritative source for account privacy.
            // Do not include the owner-only /users document or optional GeoCell mirrors
            // in the same write: either legacy document can fail its stricter full-record
            // validation and reject the privacy change for the actual public profile.
            val pubSnap = publicRef.get().await()
            require(pubSnap.exists()) { "Your public profile could not be found. Please reload your profile and try again." }

            publicRef.update(
                mapOf(
                    "hideOnlineStatus" to hideOnlineStatus,
                    "photosVisibility" to safePhotosVis,
                    "videosVisibility" to safeVideosVis,
                    "infoVisibility" to safeInfoVis,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            updatePresence(online = !hideOnlineStatus, hideOnlineStatus = hideOnlineStatus)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveFcmToken(token: String): Result<Unit> {
        val cleanToken = token.trim()
        if (cleanToken.length !in 10..512) {
            return Result.failure(IllegalArgumentException("Invalid FCM registration token."))
        }
        val uid = auth.currentUser?.uid ?: return Result.success(Unit)
        val tokenId = KindredNotificationHelper.tokenDocumentId(cleanToken)
        val docRef = db.collection("users").document(uid).collection("fcmTokens").document(tokenId)
        return try {
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "token" to cleanToken,
                    "platform" to "android",
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteFcmToken(token: String): Result<Unit> {
        val cleanToken = token.trim()
        if (cleanToken.length !in 10..512) {
            return Result.success(Unit)
        }
        val uid = auth.currentUser?.uid ?: return Result.success(Unit)
        val tokenId = KindredNotificationHelper.tokenDocumentId(cleanToken)
        val docRef = db.collection("users").document(uid).collection("fcmTokens").document(tokenId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    fun observeUsersIBlocked(userId: String): Flow<List<BlockRecord>> = flow {
        val path = "blocks"
        emitAll(
            db.collection("blocks")
                .whereEqualTo("blockerUid", userId)
                .snapshots()
                .map { snap -> snap.toObjectsSafe<BlockRecord>() }
                .catch { handleStreamError(it, OperationType.LIST, path, userId) }
        )
    }

    fun observeUsersWhoBlockedMe(userId: String): Flow<List<BlockRecord>> = flow {
        val path = "blocks"
        emitAll(
            db.collection("blocks")
                .whereEqualTo("blockedUid", userId)
                .snapshots()
                .map { snap -> snap.toObjectsSafe<BlockRecord>() }
                .catch { handleStreamError(it, OperationType.LIST, path, userId) }
        )
    }

    suspend fun isUsernameAvailable(rawUsername: String): Result<Boolean> {
        return try {
            val uid = requireUserId()
            when (val validation = UsernameUtils.validateFormat(rawUsername)) {
                UsernameValidationResult.Empty ->
                    return Result.failure(IllegalArgumentException("Enter a username."))
                is UsernameValidationResult.Invalid ->
                    return Result.failure(IllegalArgumentException(validation.message))
                is UsernameValidationResult.Valid -> {
                    val key = validation.normalized
                    val claimSnap = db.collection("usernames").document(key).get().await()
                    if (claimSnap.exists()) {
                        val ownerUid = claimSnap.getString("userId")
                        if (!ownerUid.isNullOrBlank() && ownerUid != uid) {
                            return Result.success(false)
                        }
                        if (ownerUid == uid) {
                            return Result.success(true)
                        }
                    }
                    val legacyMatches = db.collection("publicProfiles")
                        .whereEqualTo("discoverable", true)
                        .whereEqualTo("username", key)
                        .limit(2)
                        .get()
                        .await()
                    val takenByAnother = legacyMatches.documents.any { doc ->
                        val docUid = doc.getString("userId") ?: doc.id
                        docUid != uid
                    }
                    Result.success(!takenByAnother)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "usernames")
            Result.failure(e)
        }
    }

    private suspend fun isUsernameTakenInPublicProfiles(usernameKey: String, currentUid: String): Boolean {
        if (usernameKey.isBlank()) return false
        val legacyMatches = db.collection("publicProfiles")
            .whereEqualTo("discoverable", true)
            .whereEqualTo("username", usernameKey)
            .limit(2)
            .get()
            .await()
        return legacyMatches.documents.any { doc ->
            val docUid = doc.getString("userId") ?: doc.id
            docUid != currentUid
        }
    }

    suspend fun saveProfileAndPreferences(
        email: String?,
        displayName: String,
        age: Int,
        gender: String,
        bio: String,
        cityLabel: String,
        country: String = "United States",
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
        val cleanCity = cityLabel.trim().ifBlank { "Nearby" }.take(80)
        val cleanCountry = country.trim().take(80)
        val cleanInterests = interests.map { it.trim().take(40) }.filter { it.isNotBlank() }.distinct().take(8)
        val candidatePhotos = (profilePhotos + listOfNotNull(photoDataUrl))
            .map { it.trim() }
            .filter { ProfilePhotoAudit.isRenderablePublicProfilePhoto(it) && (CloudMediaStorageService.isRemoteHttpUrl(it) || it.length <= 920_000) }
            .distinct()
            .take(1)
        val coarseLat = LocationAndGeoHelper.roundToCoarse(latitude.coerceIn(-90.0, 90.0))
        val coarseLng = LocationAndGeoHelper.roundToCoarse(longitude.coerceIn(-180.0, 180.0))
        val geohash = GeoHashUtils.encode(coarseLat, coarseLng, precision = 7)
        val geohash3 = geohash.take(3)
        val geohash4 = geohash.take(4)

        var currentPath = "users"
        var previousProfile: PublicProfile? = null
        var savedPhotoUrls: List<String> = emptyList()
        var savedPhotoPaths: List<String> = emptyList()
        return try {
            val uid = requireUserId()
            val outcome = withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val privateRef = db.collection("users").document(uid)
                val publicRef = db.collection("publicProfiles").document(uid)

                val publicSnap = publicRef.get().await()
                val existingPublic = publicSnap.toObjectSafe<PublicProfile>()
                previousProfile = existingPublic

                val preEval = UsernameUtils.evaluateChange(
                    rawUsername = username ?: existingPublic?.username.orEmpty(),
                    existingUsername = existingPublic?.username.orEmpty(),
                    existingMonth = existingPublic?.usernameChangeMonth.orEmpty(),
                    existingCount = existingPublic?.usernameChangesInMonth ?: 0L
                ).getOrElse { return@withTimeout Result.failure(it) }

                if (preEval.normalizedUsername.isNotBlank() &&
                    preEval.normalizedUsername != UsernameUtils.normalize(existingPublic?.username.orEmpty()) &&
                    isUsernameTakenInPublicProfiles(preEval.normalizedUsername, uid)
                ) {
                    return@withTimeout Result.failure(
                        IllegalStateException("That username is already taken. Please choose another.")
                    )
                }

                // Bootstrap/onboarding may legitimately arrive without a photo (first snapshot or a
                // transient read failure). Keep the photo already saved on the account instead of
                // treating the empty input as a removal.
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
                val primaryPhoto = cleanPhotos.firstOrNull()
                val primaryPhotoPath = cleanPhotoPaths.firstOrNull()?.takeIf {
                    it.startsWith("users/") || it.startsWith("profile_pictures/")
                }

                currentPath = publicRef.path
                db.runTransaction { tx ->
                    val txPrivateSnap = tx.get(privateRef)
                    val txPublicSnap = tx.get(publicRef)
                    val txExistingPublic = txPublicSnap.toObjectSafe<PublicProfile>()
                    val txOldKey = UsernameUtils.normalize(txExistingPublic?.username.orEmpty())

                    val eval = UsernameUtils.evaluateChange(
                        rawUsername = username ?: txExistingPublic?.username.orEmpty(),
                        existingUsername = txExistingPublic?.username.orEmpty(),
                        existingMonth = txExistingPublic?.usernameChangeMonth.orEmpty(),
                        existingCount = txExistingPublic?.usernameChangesInMonth ?: 0L
                    ).getOrThrow()

                    val nextKey = eval.normalizedUsername
                    val newClaimRef = if (nextKey.isNotBlank()) {
                        db.collection("usernames").document(nextKey)
                    } else null
                    val newClaimSnap = newClaimRef?.let { tx.get(it) }
                    if (newClaimSnap != null && newClaimSnap.exists()) {
                        val ownerUid = newClaimSnap.getString("userId")
                        if (!ownerUid.isNullOrBlank() && ownerUid != uid) {
                            throw IllegalStateException("That username is already taken. Please choose another.")
                        }
                    }

                    val oldClaimRef = if (txOldKey.isNotBlank() && txOldKey != nextKey) {
                        db.collection("usernames").document(txOldKey)
                    } else null
                    val oldClaimSnap = oldClaimRef?.let { tx.get(it) }

                    // All reads completed above; perform writes below
                    if (txPrivateSnap.exists()) {
                        val updatePrivate = mutableMapOf<String, Any>(
                            "interestedIn" to interestedIn,
                            "minAgePref" to safeMinAge.toLong(),
                            "maxAgePref" to safeMaxAge.toLong(),
                            "maxDistanceKm" to safeDistance.toLong(),
                            "exactLatitude" to latitude.coerceIn(-90.0, 90.0),
                            "exactLongitude" to longitude.coerceIn(-180.0, 180.0),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        if (!email.isNullOrBlank()) {
                            updatePrivate["email"] = email.take(200)
                        }
                        tx.update(privateRef, updatePrivate)
                    } else {
                        val createPrivate = mutableMapOf<String, Any>(
                            "userId" to uid,
                            "interestedIn" to interestedIn,
                            "minAgePref" to safeMinAge.toLong(),
                            "maxAgePref" to safeMaxAge.toLong(),
                            "maxDistanceKm" to safeDistance.toLong(),
                            "exactLatitude" to latitude.coerceIn(-90.0, 90.0),
                            "exactLongitude" to longitude.coerceIn(-180.0, 180.0),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        if (!email.isNullOrBlank()) {
                            createPrivate["email"] = email.take(200)
                        }
                        tx.set(privateRef, createPrivate)
                    }

                    val cleanDob = dateOfBirth.trim().take(16)
                    val resolvedDob = if (cleanDob.isNotBlank()) cleanDob else txExistingPublic?.dateOfBirth.orEmpty()

                    val nextPronouns = pronouns?.trim()?.take(30)
                    val nextProfileLink = profileLink?.trim()?.take(200)

                    if (txPublicSnap.exists()) {
                        val updatePublic = mutableMapOf<String, Any>(
                            "displayName" to cleanName,
                            "age" to safeAge.toLong(),
                            "gender" to normalizedGender,
                            "bio" to cleanBio,
                            "cityLabel" to cleanCity,
                            "country" to cleanCountry,
                            "coarseLatitude" to coarseLat,
                            "coarseLongitude" to coarseLng,
                            "geohash" to geohash,
                            "geohash3" to geohash3,
                            "geohash4" to geohash4,
                            "interests" to cleanInterests,
                            "profilePhotos" to cleanPhotos,
                            "photoStoragePaths" to cleanPhotoPaths,
                            "avatarSeed" to uid.take(40),
                            "discoverable" to discoverable,
                            "profileCompleted" to profileCompleted,
                            "username" to nextKey,
                            "usernameChangeMonth" to eval.nextMonthKey,
                            "usernameChangesInMonth" to eval.nextChangesInMonth,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        if (nextPronouns != null) {
                            updatePublic["pronouns"] = nextPronouns
                        }
                        if (nextProfileLink != null) {
                            updatePublic["profileLink"] = nextProfileLink
                        }
                        if (resolvedDob.isNotBlank()) {
                            updatePublic["dateOfBirth"] = resolvedDob
                        }
                        // A save that supplied no picture is not a request to remove one: an
                        // unrelated profile update must never erase the saved Cloudinary URL.
                        if (primaryPhoto != null) {
                            updatePublic["photoDataUrl"] = primaryPhoto
                        } else {
                            updatePublic.remove("photoDataUrl")
                            updatePublic.remove("profilePhotos")
                            updatePublic.remove("photoStoragePaths")
                        }
                        if (primaryPhotoPath != null) {
                            updatePublic["photoStoragePath"] = primaryPhotoPath
                        } else {
                            updatePublic.remove("photoStoragePath")
                        }
                        tx.update(publicRef, updatePublic)
                    } else {
                        val createPublic = mutableMapOf<String, Any>(
                            "userId" to uid,
                            "displayName" to cleanName,
                            "age" to safeAge.toLong(),
                            "gender" to normalizedGender,
                            "bio" to cleanBio,
                            "cityLabel" to cleanCity,
                            "country" to cleanCountry,
                            "coarseLatitude" to coarseLat,
                            "coarseLongitude" to coarseLng,
                            "geohash" to geohash,
                            "geohash3" to geohash3,
                            "geohash4" to geohash4,
                            "interests" to cleanInterests,
                            "profilePhotos" to cleanPhotos,
                            "photoStoragePaths" to cleanPhotoPaths,
                            "avatarSeed" to uid.take(40),
                            "discoverable" to discoverable,
                            "profileCompleted" to profileCompleted,
                            "username" to nextKey,
                            "usernameChangeMonth" to eval.nextMonthKey,
                            "usernameChangesInMonth" to eval.nextChangesInMonth,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        if (nextPronouns != null) {
                            createPublic["pronouns"] = nextPronouns
                        }
                        if (nextProfileLink != null) {
                            createPublic["profileLink"] = nextProfileLink
                        }
                        if (resolvedDob.isNotBlank()) {
                            createPublic["dateOfBirth"] = resolvedDob
                        }
                        if (primaryPhoto != null) {
                            createPublic["photoDataUrl"] = primaryPhoto
                        }
                        if (primaryPhotoPath != null) {
                            createPublic["photoStoragePath"] = primaryPhotoPath
                        }
                        tx.set(publicRef, createPublic)
                    }

                    if (newClaimRef != null) {
                        val claimPayload = mapOf(
                            "userId" to uid,
                            "username" to nextKey,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        if (newClaimSnap != null && newClaimSnap.exists()) {
                            tx.update(newClaimRef, claimPayload)
                        } else {
                            tx.set(newClaimRef, claimPayload)
                        }
                    }

                    if (oldClaimRef != null && oldClaimSnap != null && oldClaimSnap.exists() &&
                        oldClaimSnap.getString("userId") == uid
                    ) {
                        tx.delete(oldClaimRef)
                    }

                    val geoProfilePayload = buildGeoCellPayload(
                        uid = uid,
                        displayName = cleanName,
                        age = safeAge.toLong(),
                        gender = normalizedGender,
                        bio = cleanBio,
                        cityLabel = cleanCity,
                        country = cleanCountry,
                        coarseLat = coarseLat,
                        coarseLng = coarseLng,
                        interests = cleanInterests,
                        photoDataUrl = primaryPhoto,
                        photoStoragePath = primaryPhotoPath,
                        profilePhotos = cleanPhotos,
                        photoStoragePaths = cleanPhotoPaths,
                        discoverable = discoverable,
                        dateOfBirth = resolvedDob,
                        profileCompleted = profileCompleted,
                        existingPublic = txExistingPublic
                    )
                    geoService.stageGeoCellIndexMutations(
                        transaction = tx,
                        userId = uid,
                        geohash = geohash,
                        discoverable = discoverable,
                        previousGeoHash3 = txExistingPublic?.geohash3,
                        previousGeoHash4 = txExistingPublic?.geohash4,
                        baseProfileFields = geoProfilePayload,
                        createMissingCells = true
                    )
                }.await()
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
            Log.e(CloudMediaStorageService.TAG, "saveProfileAndPreferences timed out for $currentPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (e: IllegalStateException) {
            Result.failure(e)
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "saveProfileAndPreferences failed for $currentPath: $msg", e)
            handleFirestoreError(e, OperationType.WRITE, currentPath)
            Result.failure(IllegalStateException(msg, e))
        }
    }

    /**
     * Focused update for the Edit Profile flow (name, username, pronouns, bio, link, gender, interests, and photos).
     * Atomically enforces unique usernames, max 3 username changes/month, /publicProfiles/{uid}, and /geoCells/{cellId}/profiles/{uid}.
     * Falls back to creating a baseline profile if the user has not saved a profile yet.
     */
    suspend fun updateProfileContent(
        email: String?,
        fallbackDisplayName: String?,
        bio: String,
        interests: List<String>,
        profilePhotos: List<String>,
        cityLabel: String? = null,
        country: String? = null,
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

        var docPath = "publicProfiles"
        return try {
            val uid = requireUserId()
            val publicRef = db.collection("publicProfiles").document(uid)
            docPath = publicRef.path
            val publicSnap = publicRef.get().await()
            val existingPublic = publicSnap.toObjectSafe<PublicProfile>()

            if (existingPublic == null) {
                // Distinguish "the document is genuinely missing" from "this snapshot could not be
                // read". Rewriting an existing profile from defaults would erase bio, gender,
                // verification and the saved picture.
                val serverSnap = runCatching {
                    publicRef.get(Source.SERVER).await()
                }.getOrNull()
                if (serverSnap?.exists() == true) {
                    return Result.failure(
                        IllegalStateException(
                            "Could not load your saved profile. Please reopen Kindred and try again."
                        )
                    )
                }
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
                    cityLabel = cityLabel?.trim()?.take(80).orEmpty().ifBlank { "San Francisco" },
                    country = country?.trim()?.take(80).orEmpty().ifBlank { "United States" },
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

            val preEval = UsernameUtils.evaluateChange(
                rawUsername = username ?: existingPublic.username,
                existingUsername = existingPublic.username,
                existingMonth = existingPublic.usernameChangeMonth,
                existingCount = existingPublic.usernameChangesInMonth
            ).getOrElse { return Result.failure(it) }

            if (preEval.normalizedUsername.isNotBlank() &&
                preEval.normalizedUsername != UsernameUtils.normalize(existingPublic.username) &&
                isUsernameTakenInPublicProfiles(preEval.normalizedUsername, uid)
            ) {
                return Result.failure(
                    IllegalStateException("That username is already taken. Please choose another.")
                )
            }

            var savedPhotoUrls: List<String> = emptyList()
            var savedPhotoPaths: List<String> = emptyList()
            val outcome = withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                // An empty photo list only clears the picture when the user explicitly removed it.
                // Any other empty input (unresolved profile, transient failure) keeps the saved URL.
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
                var mergeForVerification: ProfileContentMerge.Resolved? = null

                db.runTransaction { tx ->
                    val txSnap = tx.get(publicRef)
                    val latestPublic = txSnap.toObjectSafe<PublicProfile>() ?: existingPublic

                    val eval = UsernameUtils.evaluateChange(
                        rawUsername = username ?: latestPublic.username,
                        existingUsername = latestPublic.username,
                        existingMonth = latestPublic.usernameChangeMonth,
                        existingCount = latestPublic.usernameChangesInMonth
                    ).getOrThrow()

                    val nextUsername = eval.normalizedUsername
                    val oldUsernameKey = UsernameUtils.normalize(latestPublic.username)

                    val newClaimRef = if (nextUsername.isNotBlank()) {
                        db.collection("usernames").document(nextUsername)
                    } else null
                    val newClaimSnap = newClaimRef?.let { tx.get(it) }
                    if (newClaimSnap != null && newClaimSnap.exists()) {
                        val ownerUid = newClaimSnap.getString("userId")
                        if (!ownerUid.isNullOrBlank() && ownerUid != uid) {
                            throw IllegalStateException("That username is already taken. Please choose another.")
                        }
                    }

                    val oldClaimRef = if (oldUsernameKey.isNotBlank() && oldUsernameKey != nextUsername) {
                        db.collection("usernames").document(oldUsernameKey)
                    } else null
                    val oldClaimSnap = oldClaimRef?.let { tx.get(it) }

                    // Resolve every field from the freshest snapshot plus only the edits supplied.
                    // Unedited fields keep their stored value, the active picture is only replaced
                    // or explicitly removed, and verification fields are never touched.
                    val merge = ProfileContentMerge.resolve(
                        latest = latestPublic,
                        displayName = displayName,
                        gender = gender,
                        computedAge = computedAge,
                        dateOfBirth = dateOfBirth,
                        bio = cleanBio,
                        cityLabel = cityLabel,
                        country = country,
                        interests = cleanInterests,
                        pronouns = pronouns,
                        profileLink = profileLink,
                        incomingPhotos = cleanPhotos,
                        incomingPhotoPaths = cleanPhotoPaths,
                        clearProfilePhoto = clearProfilePhoto,
                        username = nextUsername,
                        usernameChangeMonth = eval.nextMonthKey,
                        usernameChangesInMonth = eval.nextChangesInMonth
                    )
                    val updatePublic = merge.firestoreFields.toMutableMap()
                    if (pageInfo != null) {
                        updatePublic["pageInfo"] = pageInfo.trim().take(100)
                    }
                    if (category != null) {
                        updatePublic["category"] = category.trim().take(60)
                    }

                    profileFieldError(updatePublic)?.let { throw IllegalArgumentException(it) }

                    val geohash = latestPublic.geohash.ifBlank {
                        GeoHashUtils.encode(
                            latestPublic.coarseLatitude,
                            latestPublic.coarseLongitude,
                            precision = 7
                        )
                    }

                    tx.update(publicRef, updatePublic)

                    if (newClaimRef != null) {
                        val claimPayload = mapOf(
                            "userId" to uid,
                            "username" to nextUsername,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        if (newClaimSnap != null && newClaimSnap.exists()) {
                            tx.update(newClaimRef, claimPayload)
                        } else {
                            tx.set(newClaimRef, claimPayload)
                        }
                    }

                    if (oldClaimRef != null && oldClaimSnap != null && oldClaimSnap.exists() &&
                        oldClaimSnap.getString("userId") == uid
                    ) {
                        tx.delete(oldClaimRef)
                    }

                    val geoProfilePayload = buildGeoCellPayload(
                        uid = uid,
                        displayName = merge.displayName,
                        age = merge.age,
                        gender = merge.gender,
                        bio = merge.bio,
                        cityLabel = merge.cityLabel,
                        country = merge.country,
                        coarseLat = latestPublic.coarseLatitude,
                        coarseLng = latestPublic.coarseLongitude,
                        interests = merge.interests,
                        photoDataUrl = merge.effectivePhotoUrl,
                        photoStoragePath = merge.effectivePhotoStoragePath,
                        profilePhotos = merge.effectivePhotos,
                        photoStoragePaths = merge.effectivePhotoStoragePaths,
                        discoverable = latestPublic.discoverable,
                        dateOfBirth = merge.dateOfBirth,
                        profileCompleted = true,
                        existingPublic = latestPublic
                    )
                    geoService.stageGeoCellIndexMutations(
                        transaction = tx,
                        userId = uid,
                        geohash = geohash,
                        discoverable = latestPublic.discoverable,
                        previousGeoHash3 = latestPublic.geohash3,
                        previousGeoHash4 = latestPublic.geohash4,
                        baseProfileFields = geoProfilePayload,
                        createMissingCells = true
                    )
                    mergeForVerification = merge
                }.await()

                // A commit alone is not proof: re-read the saved document and only report success
                // once Firestore actually holds the new bio/gender/picture. A save that did not
                // stick must surface as an error so the editor can retry.
                mergeForVerification?.let { merge ->
                    verifyProfileContentPersisted(
                        uid = uid,
                        merge = merge,
                        keepPhotoMustRemain = !existingPublic.photoDataUrl.isNullOrBlank()
                    )
                }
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
                // The user explicitly removed the picture: clean up the object it referenced.
                ProfilePhotoAudit.activeStoragePath(existingPublic)?.let { removedPath ->
                    runCatching { cloudStorage.deleteFileIfOwned(removedPath) }
                }
            }
            outcome
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "updateProfileContent timed out for $docPath", e)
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
                documentPath = docPath
            )
            Log.e(CloudMediaStorageService.TAG, "updateProfileContent failed for $docPath: $msg", e)
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(IllegalStateException(msg, e))
        }
    }

    suspend fun updateDiscoveryFilters(
        interestedIn: String,
        minAgePref: Int,
        maxAgePref: Int,
        maxDistanceKm: Int
    ): Result<Unit> {
        var docPath = "users"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid)
            docPath = ref.path
            val safeMin = minAgePref.coerceIn(18, 99)
            val safeMax = maxAgePref.coerceIn(safeMin, 99)
            val safeDist = maxDistanceKm.coerceIn(5, 500)
            ref.update(
                mapOf(
                    "interestedIn" to interestedIn,
                    "minAgePref" to safeMin.toLong(),
                    "maxAgePref" to safeMax.toLong(),
                    "maxDistanceKm" to safeDist.toLong(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Persists dating preferences (interestedIn, age range, radius) in /users/{uid}
     * (creating the private user document if needed) and optionally updates gender & discoverable
     * visibility atomically across /publicProfiles/{uid} and /geoCells/{cellId}/profiles/{uid}.
     */
    suspend fun saveSettingsPreferences(
        email: String?,
        interestedIn: String,
        minAgePref: Int,
        maxAgePref: Int,
        maxDistanceKm: Int,
        myGender: String? = null,
        discoverable: Boolean? = null
    ): Result<Unit> {
        var docPath = "users"
        return try {
            val uid = requireUserId()
            val privateRef = db.collection("users").document(uid)
            val publicRef = db.collection("publicProfiles").document(uid)
            docPath = privateRef.path

            val safeMin = minAgePref.coerceIn(18, 99)
            val safeMax = maxAgePref.coerceIn(safeMin, 99)
            val safeDist = maxDistanceKm.coerceIn(5, 500)

            val privateExists = privateRef.get().await().exists()
            val publicSnap = publicRef.get().await()
            val existingPublic = publicSnap.toObjectSafe<PublicProfile>()

            val batch = db.batch()
            if (privateExists) {
                val updatePrivate = mutableMapOf<String, Any>(
                    "interestedIn" to interestedIn,
                    "minAgePref" to safeMin.toLong(),
                    "maxAgePref" to safeMax.toLong(),
                    "maxDistanceKm" to safeDist.toLong(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!email.isNullOrBlank()) {
                    updatePrivate["email"] = email.take(200)
                }
                batch.update(privateRef, updatePrivate)
            } else {
                val createPrivate = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "interestedIn" to interestedIn,
                    "minAgePref" to safeMin.toLong(),
                    "maxAgePref" to safeMax.toLong(),
                    "maxDistanceKm" to safeDist.toLong(),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!email.isNullOrBlank()) {
                    createPrivate["email"] = email.take(200)
                }
                batch.set(privateRef, createPrivate)
            }

            if (existingPublic != null && (myGender != null || discoverable != null)) {
                val nextGender = myGender ?: existingPublic.gender
                val nextDiscoverable = discoverable ?: existingPublic.discoverable
                if (nextGender != existingPublic.gender || nextDiscoverable != existingPublic.discoverable) {
                    docPath = publicRef.path
                    batch.update(
                        publicRef,
                        mapOf(
                            "gender" to nextGender,
                            "discoverable" to nextDiscoverable,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    val geohash = existingPublic.geohash.ifBlank {
                        GeoHashUtils.encode(
                            existingPublic.coarseLatitude,
                            existingPublic.coarseLongitude,
                            precision = 7
                        )
                    }
                    val geoProfilePayload = buildGeoCellPayload(
                        uid = uid,
                        displayName = existingPublic.displayName,
                        age = existingPublic.age,
                        gender = nextGender,
                        bio = existingPublic.bio,
                        cityLabel = existingPublic.cityLabel,
                        country = existingPublic.country,
                        coarseLat = existingPublic.coarseLatitude,
                        coarseLng = existingPublic.coarseLongitude,
                        interests = existingPublic.interests,
                        photoDataUrl = existingPublic.photoDataUrl,
                        profilePhotos = existingPublic.profilePhotos,
                        discoverable = nextDiscoverable,
                        existingPublic = existingPublic
                    )
                    geoService.stageGeoCellIndexMutations(
                        batch = batch,
                        userId = uid,
                        geohash = geohash,
                        discoverable = nextDiscoverable,
                        previousGeoHash3 = existingPublic.geohash3,
                        previousGeoHash4 = existingPublic.geohash4,
                        baseProfileFields = geoProfilePayload,
                        createMissingCells = true
                    )
                }
            }

            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateDiscoverable(discoverable: Boolean): Result<Unit> {
        var docPath = "publicProfiles"
        return try {
            val uid = requireUserId()
            val publicRef = db.collection("publicProfiles").document(uid)
            docPath = publicRef.path
            val publicSnap = publicRef.get().await()
            val existingPublic = publicSnap.toObjectSafe<PublicProfile>() ?: return Result.success(Unit)

            if (existingPublic.discoverable == discoverable) return Result.success(Unit)
            val batch = db.batch()
            batch.update(
                publicRef,
                mapOf(
                    "discoverable" to discoverable,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            val geohash = existingPublic.geohash.ifBlank {
                GeoHashUtils.encode(existingPublic.coarseLatitude, existingPublic.coarseLongitude, precision = 7)
            }
            val geoProfilePayload = buildGeoCellPayload(
                uid = uid,
                displayName = existingPublic.displayName,
                age = existingPublic.age,
                gender = existingPublic.gender,
                bio = existingPublic.bio,
                cityLabel = existingPublic.cityLabel,
                country = existingPublic.country,
                coarseLat = existingPublic.coarseLatitude,
                coarseLng = existingPublic.coarseLongitude,
                interests = existingPublic.interests,
                photoDataUrl = existingPublic.photoDataUrl,
                profilePhotos = existingPublic.profilePhotos,
                discoverable = discoverable,
                existingPublic = existingPublic
            )
            geoService.stageGeoCellIndexMutations(
                batch = batch,
                userId = uid,
                geohash = geohash,
                discoverable = discoverable,
                previousGeoHash3 = existingPublic.geohash3,
                previousGeoHash4 = existingPublic.geohash4,
                baseProfileFields = geoProfilePayload,
                createMissingCells = true
            )
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateLocationCoordinates(
        latitude: Double,
        longitude: Double,
        cityLabel: String,
        countryName: String = "",
        email: String? = null
    ): Result<Unit> {
        var docPath = "users"
        return try {
            val uid = requireUserId()
            val privateRef = db.collection("users").document(uid)
            val publicRef = db.collection("publicProfiles").document(uid)
            val privateExists = privateRef.get().await().exists()
            val publicSnap = publicRef.get().await()
            val publicExists = publicSnap.exists()
            val existingPublic = publicSnap.toObjectSafe<PublicProfile>()

            val cleanCity = cityLabel.trim().ifBlank { "Nearby" }.take(80)
            val cleanCountry = countryName.trim().take(80).ifBlank { existingPublic?.country.orEmpty() }
            val safeLat = latitude.coerceIn(-90.0, 90.0)
            val safeLng = longitude.coerceIn(-180.0, 180.0)
            val coarseLat = LocationAndGeoHelper.roundToCoarse(safeLat)
            val coarseLng = LocationAndGeoHelper.roundToCoarse(safeLng)
            val geohash = GeoHashUtils.encode(coarseLat, coarseLng, precision = 7)
            val geohash3 = geohash.take(3)
            val geohash4 = geohash.take(4)

            val batch = db.batch()
            docPath = privateRef.path
            if (privateExists) {
                batch.update(
                    privateRef,
                    mapOf(
                        "exactLatitude" to safeLat,
                        "exactLongitude" to safeLng,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            } else {
                val createPrivate = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "interestedIn" to "Everyone",
                    "minAgePref" to 20L,
                    "maxAgePref" to 45L,
                    "maxDistanceKm" to 100L,
                    "exactLatitude" to safeLat,
                    "exactLongitude" to safeLng,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!email.isNullOrBlank()) {
                    createPrivate["email"] = email.take(200)
                }
                batch.set(privateRef, createPrivate)
            }
            if (publicExists && existingPublic != null) {
                docPath = publicRef.path
                batch.update(
                    publicRef,
                    mapOf(
                        "cityLabel" to cleanCity,
                        "country" to cleanCountry,
                        "coarseLatitude" to coarseLat,
                        "coarseLongitude" to coarseLng,
                        "geohash" to geohash,
                        "geohash3" to geohash3,
                        "geohash4" to geohash4,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                val geoProfilePayload = buildGeoCellPayload(
                    uid = uid,
                    displayName = existingPublic.displayName,
                    age = existingPublic.age,
                    gender = existingPublic.gender,
                    bio = existingPublic.bio,
                    cityLabel = cleanCity,
                    country = cleanCountry,
                    coarseLat = coarseLat,
                    coarseLng = coarseLng,
                    interests = existingPublic.interests,
                    photoDataUrl = existingPublic.photoDataUrl,
                    profilePhotos = existingPublic.profilePhotos,
                    discoverable = existingPublic.discoverable,
                    existingPublic = existingPublic
                )
                geoService.stageGeoCellIndexMutations(
                    batch = batch,
                    userId = uid,
                    geohash = geohash,
                    discoverable = existingPublic.discoverable,
                    previousGeoHash3 = existingPublic.geohash3,
                    previousGeoHash4 = existingPublic.geohash4,
                    baseProfileFields = geoProfilePayload,
                    createMissingCells = true
                )
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun recordSwipe(targetUserId: String, direction: String): Result<String?> {
        var docPath = "swipes"
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid target user for swipe."
            }
            require(direction == "LIKE" || direction == "PASS") {
                "Invalid swipe direction."
            }

            val swipeId = "${uid}_${targetUserId}"
            val swipeRef = db.collection("swipes").document(swipeId)
            docPath = swipeRef.path

            val blockedByMe = db.collection("blocks")
                .whereEqualTo("blockerUid", uid)
                .get()
                .await()
                .documents
                .any { it.getString("blockedUid") == targetUserId }
            val blockedMe = db.collection("blocks")
                .whereEqualTo("blockedUid", uid)
                .get()
                .await()
                .documents
                .any { it.getString("blockerUid") == targetUserId }
            if (blockedByMe || blockedMe) {
                return Result.failure(IllegalStateException("This profile cannot be matched because a block is active."))
            }

            // /swipes/{swipeId} has `allow update: if false;` in firestore.rules, so check if already recorded
            val alreadySwipedDoc = db.collection("swipes")
                .whereEqualTo("fromUserId", uid)
                .get()
                .await()
                .documents
                .firstOrNull { it.getString("toUserId") == targetUserId }

            if (alreadySwipedDoc != null) {
                val recordedDirection = alreadySwipedDoc.getString("direction")
                if (direction == "LIKE" && recordedDirection == "LIKE") {
                    val incomingLikes = db.collection("swipes")
                        .whereEqualTo("toUserId", uid)
                        .get()
                        .await()
                    val mutualLikeExists = incomingLikes.documents.any { doc ->
                        doc.getString("fromUserId") == targetUserId &&
                            doc.getString("direction") == "LIKE"
                    }
                    if (mutualLikeExists) {
                        val sortedParticipants = listOf(uid, targetUserId).sorted()
                        val matchId = "${sortedParticipants[0]}_${sortedParticipants[1]}"
                        val matchRef = db.collection("matches").document(matchId)
                        val existingMatch = db.collection("matches")
                            .whereArrayContains("participantUids", uid)
                            .get()
                            .await()
                            .documents
                            .any { it.id == matchId }
                        if (!existingMatch) {
                            docPath = matchRef.path
                            matchRef.set(
                                mapOf(
                                    "participantUids" to sortedParticipants,
                                    "createdBy" to uid,
                                    "createdAt" to FieldValue.serverTimestamp(),
                                    "updatedAt" to FieldValue.serverTimestamp()
                                )
                            ).await()
                        }
                        return Result.success(matchId)
                    }
                }
                return Result.success(null)
            }

            val swipePayload = mapOf(
                "fromUserId" to uid,
                "toUserId" to targetUserId,
                "direction" to direction,
                "createdAt" to FieldValue.serverTimestamp()
            )

            if (direction == "LIKE") {
                val incomingLikes = db.collection("swipes")
                    .whereEqualTo("toUserId", uid)
                    .get()
                    .await()
                val mutualLikeExists = incomingLikes.documents.any { doc ->
                    doc.getString("fromUserId") == targetUserId &&
                        doc.getString("direction") == "LIKE"
                }

                if (mutualLikeExists) {
                    val sortedParticipants = listOf(uid, targetUserId).sorted()
                    val matchId = "${sortedParticipants[0]}_${sortedParticipants[1]}"
                    val matchRef = db.collection("matches").document(matchId)
                    val existingMatch = db.collection("matches")
                        .whereArrayContains("participantUids", uid)
                        .get()
                        .await()
                        .documents
                        .any { it.id == matchId }

                    if (existingMatch) {
                        swipeRef.set(swipePayload).await()
                        return Result.success(matchId)
                    }

                    docPath = matchRef.path
                    val batch = db.batch()
                    batch.set(swipeRef, swipePayload)
                    batch.set(
                        matchRef,
                        mapOf(
                            "participantUids" to sortedParticipants,
                            "createdBy" to uid,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    batch.commit().await()
                    return Result.success(matchId)
                }
            }

            swipeRef.set(swipePayload).await()
            Result.success(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Opens an existing match/direct conversation with [targetUserId] or creates a new DIRECT
     * conversation document in /matches/{minUid_maxUid}.
     */
    suspend fun createOrOpenDirectMatch(targetUserId: String): Result<String> {
        var docPath = "matches"
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid target profile."
            }

            val sortedParticipants = listOf(uid, targetUserId).sorted()
            val matchId = "${sortedParticipants[0]}_${sortedParticipants[1]}"

            val existingMatch = db.collection("matches")
                .whereArrayContains("participantUids", uid)
                .get()
                .await()
                .documents
                .any { it.id == matchId }
            if (existingMatch) {
                return Result.success(matchId)
            }

            val blockedByMe = db.collection("blocks")
                .whereEqualTo("blockerUid", uid)
                .get()
                .await()
                .documents
                .any { it.getString("blockedUid") == targetUserId }
            val blockedMe = db.collection("blocks")
                .whereEqualTo("blockedUid", uid)
                .get()
                .await()
                .documents
                .any { it.getString("blockerUid") == targetUserId }
            if (blockedByMe || blockedMe) {
                return Result.failure(IllegalStateException("Messaging is unavailable because a block is active."))
            }

            val myPublicSnap = db.collection("publicProfiles").document(uid).get().await()
            if (!myPublicSnap.exists()) {
                return Result.failure(
                    IllegalStateException("Save your profile in the Profile tab before messaging members directly.")
                )
            }
            val targetPublicSnap = db.collection("publicProfiles").document(targetUserId).get().await()
            if (!targetPublicSnap.exists()) {
                return Result.failure(
                    IllegalStateException("Recipient profile is not available yet.")
                )
            }

            val matchRef = db.collection("matches").document(matchId)
            if (matchRef.get().await().exists()) {
                return Result.success(matchId)
            }
            docPath = matchRef.path
            matchRef.set(
                mapOf(
                    "participantUids" to sortedParticipants,
                    "createdBy" to uid,
                    "conversationType" to "DIRECT",
                    "lastMessageReadByUids" to listOf(uid),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(matchId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteSwipe(targetUserId: String): Result<Unit> {
        var docPath = "swipes"
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid target user to undo swipe."
            }
            val swipeId = "${uid}_${targetUserId}"
            val swipeRef = db.collection("swipes").document(swipeId)
            docPath = swipeRef.path
            swipeRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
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
        val allowedType = when (messageType) {
            "PHOTO", "VIDEO", "VOICE", "GIF", "CALL" -> messageType
            else -> "TEXT"
        }
        val cleanText = text.trim().take(1000)
        val cleanMedia = (preparedVideo?.inlineDataUrl ?: mediaDataUrl)?.trim()?.takeIf { it.isNotBlank() }
        val cleanGif = mediaGifId?.trim()?.take(300)?.takeIf { it.isNotBlank() }
        if (cleanText.isEmpty() && allowedType !in setOf("PHOTO", "VIDEO", "VOICE", "GIF")) {
            return Result.failure(IllegalArgumentException("Message must be between 1 and 1000 characters."))
        }
        if (preparedVideo == null && cleanMedia != null && !cleanMedia.startsWith("file://") && cleanMedia.length > 920_000) {
            return Result.failure(IllegalArgumentException("Photo or voice attachment exceeds upload limit."))
        }
        val effectiveDurationSec = preparedVideo?.durationSec ?: mediaDurationSec.coerceAtLeast(0L)
        val safeDisappearSec = disappearingSeconds.coerceIn(0L, 604_800L)
        val expiresAtMs = if (!viewOnce && safeDisappearSec > 0L) {
            System.currentTimeMillis() + safeDisappearSec * 1000L
        } else {
            null
        }
        val previewText = when {
            viewOnce && allowedType == "PHOTO" -> "⏱️ View-once photo"
            viewOnce && allowedType == "VOICE" -> "⏱️ View-once voice note"
            allowedType == "PHOTO" -> cleanText.ifBlank { "📷 Photo" }
            allowedType == "VIDEO" -> cleanText.ifBlank {
                if (effectiveDurationSec > 0L) "🎥 Video (${VideoClipHelper.formatDurationLabel(effectiveDurationSec)})" else "🎥 Video"
            }
            allowedType == "VOICE" -> "🎙️ Voice note (${effectiveDurationSec.coerceAtLeast(1L)}s)"
            allowedType == "GIF" -> cleanText.ifBlank { "🎞️ Sent a GIF" }
            else -> cleanText
        }.take(300)

        var docPath = "matches/$matchId/messages"
        return try {
            val uid = requireUserId()
            val sortedParticipants = participantUids.distinct().sorted()
            require(sortedParticipants.size == 2 && uid in sortedParticipants) {
                "You are not a participant in this conversation."
            }
            val matchRef = db.collection("matches").document(matchId)
            val msgRef = matchRef.collection("messages").document()
            docPath = msgRef.path

            withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS) {
                val payload = mutableMapOf<String, Any>(
                    "matchId" to matchId,
                    "senderId" to uid,
                    "participantUids" to sortedParticipants,
                    "text" to cleanText,
                    "messageType" to allowedType,
                    "readByUids" to listOf(uid),
                    "disappearingSeconds" to safeDisappearSec,
                    "viewOnce" to viewOnce,
                    "openedByRecipient" to false,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                if (preparedVideo != null) {
                    val videoRemotePath = CloudMediaStorageService.buildUserPath(
                        uid = uid,
                        category = "chat_media/$matchId",
                        fileName = "${msgRef.id}.mp4"
                    )
                    val uploadResult = cloudStorage.uploadFileWithMeta(
                        file = preparedVideo.localCachedFile,
                        remotePath = videoRemotePath,
                        contentType = preparedVideo.mimeType,
                        participantUids = sortedParticipants,
                        onProgress = { p -> onProgress((p * 0.85f).coerceIn(0f, 0.85f)) }
                    )
                    var videoChunkCount = 0L
                    uploadResult.fold(
                        onSuccess = { meta ->
                            payload["mediaDataUrl"] = meta.downloadUrl
                            if (meta.storagePath.startsWith("users/")) {
                                payload["mediaStoragePath"] = meta.storagePath
                            }
                        },
                        onFailure = { err ->
                            if (!CloudMediaStorageService.isStorageUnavailableError(err)) {
                                throw err
                            }
                            Log.w(
                                CloudMediaStorageService.TAG,
                                "Storage unavailable for chat video $videoRemotePath; using Firestore fallback",
                                err
                            )
                            val inline = CloudMediaStorageService.readLocalFileAsDataUrl(
                                file = preparedVideo.localCachedFile,
                                mimeType = preparedVideo.mimeType
                            )?.takeIf { it.length <= CloudMediaStorageService.MAX_INLINE_FIRESTORE_MEDIA_CHARS }
                            if (inline != null) {
                                payload["mediaDataUrl"] = inline
                            } else {
                                val chunks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    VideoClipHelper.streamFileIntoBase64Chunks(preparedVideo.localCachedFile)
                                }
                                if (chunks.isEmpty() || chunks.size > VideoClipHelper.MAX_CHUNKS) {
                                    throw IllegalStateException(
                                        "Video is too large for chat fallback (${chunks.size} chunks).",
                                        err
                                    )
                                }
                                socialRepo.uploadChunksToSubcollection(
                                    parentCollection = socialRepo.messageMediaChunksRef(matchId, msgRef.id),
                                    ownerUid = uid,
                                    participantUids = sortedParticipants,
                                    chunks = chunks
                                )
                                videoChunkCount = chunks.size.toLong()
                            }
                        }
                    )

                    val rawThumb = preparedVideo.thumbnailDataUrl?.trim().orEmpty()
                    if (rawThumb.isNotBlank()) {
                        if (CloudMediaStorageService.isRemoteHttpUrl(rawThumb)) {
                            payload["thumbnailDataUrl"] = rawThumb.take(2048)
                        } else {
                            val thumbPath = CloudMediaStorageService.buildUserPath(
                                uid = uid,
                                category = "chat_media/$matchId",
                                fileName = "${msgRef.id}_thumb.jpg"
                            )
                            val thumbRes = cloudStorage.ensureRemoteMediaUrlWithMeta(
                                rawDataUrlOrRemoteUrl = rawThumb,
                                remotePath = thumbPath,
                                defaultContentType = "image/jpeg",
                                participantUids = sortedParticipants,
                                onProgress = { p -> onProgress((0.85f + p * 0.15f).coerceIn(0.85f, 1f)) }
                            )
                            thumbRes.fold(
                                onSuccess = { thumbMeta ->
                                    payload["thumbnailDataUrl"] = thumbMeta.downloadUrl.take(2048)
                                    if (thumbMeta.storagePath.startsWith("users/")) {
                                        payload["thumbnailStoragePath"] = thumbMeta.storagePath
                                    }
                                },
                                onFailure = { err ->
                                    if (!CloudMediaStorageService.isStorageUnavailableError(err)) {
                                        throw err
                                    }
                                    val compactedThumb = MediaImageHelper.compactImageDataUrl(
                                        rawThumb,
                                        maxDim = 480,
                                        maxRawBytes = 40_000
                                    ).orEmpty()
                                    if (compactedThumb.isNotBlank() && compactedThumb.length <= 180_000) {
                                        payload["thumbnailDataUrl"] = compactedThumb
                                    }
                                }
                            )
                        }
                    }
                    payload["mediaMimeType"] = preparedVideo.mimeType.take(80)
                    payload["mediaChunkCount"] = videoChunkCount
                    payload["mediaByteSize"] = preparedVideo.sizeBytes.coerceAtLeast(0L)
                } else if (cleanMedia != null) {
                    var mediaStoragePath: String? = null
                    val resolvedMedia = when (allowedType) {
                        "VOICE" -> {
                            val voicePath = CloudMediaStorageService.buildUserPath(
                                uid = uid,
                                category = "chat_media/$matchId",
                                fileName = "${msgRef.id}.m4a"
                            )
                            val uploaded = cloudStorage.ensureRemoteMediaUrlWithMeta(
                                rawDataUrlOrRemoteUrl = cleanMedia,
                                remotePath = voicePath,
                                defaultContentType = "audio/mp4",
                                participantUids = sortedParticipants,
                                onProgress = onProgress
                            )
                            uploaded.fold(
                                onSuccess = { meta ->
                                    mediaStoragePath = meta.storagePath.takeIf { it.startsWith("users/") }
                                    meta.downloadUrl
                                },
                                onFailure = { err ->
                                    if (!CloudMediaStorageService.isStorageUnavailableError(err)) throw err
                                    Log.w(
                                        CloudMediaStorageService.TAG,
                                        "Storage unavailable for voice note ($voicePath); falling back to inline audio",
                                        err
                                    )
                                    if (cleanMedia.startsWith("file://")) {
                                        CloudMediaStorageService.readLocalFileAsDataUrl(
                                            file = File(cleanMedia.removePrefix("file://")),
                                            mimeType = "audio/mp4"
                                        )?.takeIf { it.length <= CloudMediaStorageService.MAX_INLINE_FIRESTORE_MEDIA_CHARS }
                                            ?: throw IllegalStateException("Voice recording exceeds Firestore fallback size limit.", err)
                                    } else {
                                        cleanMedia.takeIf { it.length <= CloudMediaStorageService.MAX_INLINE_FIRESTORE_MEDIA_CHARS }
                                            ?: throw IllegalStateException("Voice recording exceeds Firestore fallback size limit.", err)
                                    }
                                }
                            )
                        }
                        "PHOTO" -> {
                            val photoPath = CloudMediaStorageService.buildUserPath(
                                uid = uid,
                                category = "chat_media/$matchId",
                                fileName = "${msgRef.id}.jpg"
                            )
                            val uploaded = cloudStorage.ensureRemoteMediaUrlWithMeta(
                                rawDataUrlOrRemoteUrl = cleanMedia,
                                remotePath = photoPath,
                                defaultContentType = "image/jpeg",
                                participantUids = sortedParticipants,
                                onProgress = onProgress
                            )
                            uploaded.fold(
                                onSuccess = { meta ->
                                    mediaStoragePath = meta.storagePath.takeIf { it.startsWith("users/") }
                                    meta.downloadUrl
                                },
                                onFailure = { err ->
                                    if (!CloudMediaStorageService.isStorageUnavailableError(err)) throw err
                                    Log.w(
                                        CloudMediaStorageService.TAG,
                                        "Storage unavailable for chat photo ($photoPath); falling back to inline image",
                                        err
                                    )
                                    MediaImageHelper.compactImageDataUrl(
                                        rawUrl = cleanMedia,
                                        maxDim = 1080,
                                        maxRawBytes = 580_000,
                                        maxDataUrlChars = CloudMediaStorageService.MAX_INLINE_FIRESTORE_MEDIA_CHARS
                                    ) ?: throw IllegalStateException("Photo exceeds Firestore fallback limit.", err)
                                }
                            )
                        }
                        else -> cleanMedia
                    }
                    payload["mediaDataUrl"] = resolvedMedia
                    mediaStoragePath?.let { payload["mediaStoragePath"] = it }
                }
                if (cleanGif != null) payload["mediaGifId"] = cleanGif
                if (effectiveDurationSec > 0L) payload["mediaDurationSec"] = effectiveDurationSec
                if (expiresAtMs != null) payload["expiresAtMs"] = expiresAtMs
                if (!storyId.isNullOrBlank()) {
                    payload["storyId"] = storyId.take(128)
                    payload["storyAuthorUid"] = storyAuthorUid.orEmpty().take(128)
                    storyPreviewUrl?.takeIf { it.isNotBlank() }?.let { payload["storyPreviewUrl"] = it.take(2048) }
                    storyPreviewCaption?.takeIf { it.isNotBlank() }?.let { payload["storyPreviewCaption"] = it.take(300) }
                }
                if (!replyToMessageId.isNullOrBlank()) {
                    payload["replyToMessageId"] = replyToMessageId.take(128)
                    if (!replyToSenderId.isNullOrBlank()) {
                        payload["replyToSenderId"] = replyToSenderId.take(128)
                    }
                    if (!replyToText.isNullOrBlank()) {
                        payload["replyToText"] = replyToText.take(300)
                    }
                    if (!replyToType.isNullOrBlank()) {
                        payload["replyToType"] = replyToType.take(24)
                    }
                }

                val batch = db.batch()
                batch.set(msgRef, payload)
                batch.update(
                    matchRef,
                    mapOf(
                        "lastMessageText" to previewText,
                        "lastMessageSenderId" to uid,
                        "lastMessageAt" to FieldValue.serverTimestamp(),
                        "lastMessageReadByUids" to listOf(uid),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                batch.commit().await()
                Result.success(Unit)
            }
        } catch (e: TimeoutCancellationException) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "sendMessage timed out for $docPath", e)
            Result.failure(IOException(msg, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = CloudMediaStorageService.formatUploadError(e)
            Log.e(CloudMediaStorageService.TAG, "sendMessage failed for $docPath: $msg", e)
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(IllegalStateException(msg, e))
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
        var docPath = "matches/$matchId/messages"
        return try {
            val uid = requireUserId()
            val batch = db.batch()
            messageIds.distinct().take(40).forEach { msgId ->
                val ref = db.collection("matches").document(matchId).collection("messages").document(msgId)
                docPath = ref.path
                batch.update(
                    ref,
                    mapOf(
                        "readByUids" to FieldValue.arrayUnion(uid),
                        "readAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            val matchRef = db.collection("matches").document(matchId)
            batch.update(
                matchRef,
                mapOf(
                    "lastMessageReadByUids" to FieldValue.arrayUnion(uid),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun markViewOnceOpened(
        matchId: String,
        messageId: String,
        lingerSeconds: Long = 10L
    ): Result<Unit> {
        var docPath = "matches/$matchId/messages/$messageId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("matches").document(matchId).collection("messages").document(messageId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "readByUids" to FieldValue.arrayUnion(uid),
                    "readAt" to FieldValue.serverTimestamp(),
                    "openedByRecipient" to true,
                    "expiresAtMs" to (System.currentTimeMillis() + lingerSeconds.coerceIn(5L, 60L) * 1000L)
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteMessage(matchId: String, messageId: String): Result<Unit> {
        var docPath = "matches/$matchId/messages/$messageId"
        return try {
            requireUserId()
            val ref = db.collection("matches").document(matchId).collection("messages").document(messageId)
            docPath = ref.path
            val existingSnap = runCatching {
                withTimeoutOrNull(1_500L) { ref.get(Source.DEFAULT).await() }
            }.getOrNull()
            val mediaPathsToDelete = listOfNotNull(
                existingSnap?.getString("mediaStoragePath")?.trim()?.takeIf { it.isNotBlank() },
                existingSnap?.getString("thumbnailStoragePath")?.trim()?.takeIf { it.isNotBlank() }
            ).distinct()
            ref.delete().await()
            if (mediaPathsToDelete.isNotEmpty()) {
                withTimeoutOrNull(4_000L) {
                    mediaPathsToDelete.forEach { path ->
                        runCatching { cloudStorage.deleteFileIfOwned(path) }
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteMessageForMe(matchId: String, messageId: String): Result<Unit> {
        var docPath = "matches/$matchId/messages/$messageId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("matches").document(matchId).collection("messages").document(messageId)
            docPath = ref.path
            ref.update("deletedForUids", FieldValue.arrayUnion(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun unsendMessage(
        matchId: String,
        messageId: String,
        isLastMessage: Boolean = false
    ): Result<Unit> {
        var docPath = "matches/$matchId/messages/$messageId"
        return try {
            requireUserId()
            val matchRef = db.collection("matches").document(matchId)
            val msgRef = matchRef.collection("messages").document(messageId)
            docPath = msgRef.path
            val existingSnap = runCatching {
                withTimeoutOrNull(1_500L) { msgRef.get(Source.DEFAULT).await() }
            }.getOrNull()
            val mediaPathsToDelete = listOfNotNull(
                existingSnap?.getString("mediaStoragePath")?.trim()?.takeIf { it.isNotBlank() },
                existingSnap?.getString("thumbnailStoragePath")?.trim()?.takeIf { it.isNotBlank() }
            ).distinct()
            val batch = db.batch()
            batch.update(
                msgRef,
                mapOf(
                    "unsent" to true,
                    "unsentAt" to FieldValue.serverTimestamp(),
                    "text" to "Message unsent",
                    "mediaDataUrl" to FieldValue.delete(),
                    "mediaStoragePath" to FieldValue.delete(),
                    "thumbnailDataUrl" to FieldValue.delete(),
                    "thumbnailStoragePath" to FieldValue.delete(),
                    "mediaGifId" to FieldValue.delete()
                )
            )
            if (isLastMessage) {
                batch.update(
                    matchRef,
                    mapOf(
                        "lastMessageText" to "Message unsent",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            if (mediaPathsToDelete.isNotEmpty()) {
                withTimeoutOrNull(4_000L) {
                    mediaPathsToDelete.forEach { path ->
                        runCatching { cloudStorage.deleteFileIfOwned(path) }
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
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
        val results = mutableListOf<Pair<String, ChatMessage>>()
        for (matchId in matchIds.take(25)) {
            runCatching {
                val snap = db.collection("matches").document(matchId).collection("messages")
                    .whereArrayContains("participantUids", userId)
                    .get()
                    .await()
                val msgs = snap.toObjectsSafe<ChatMessage>()
                msgs.filter { msg ->
                    !msg.unsent &&
                        !msg.isDeletedFor(userId) &&
                        !msg.isExpiredAt() &&
                        msg.text.contains(q, ignoreCase = true)
                }.forEach { msg ->
                    results += matchId to msg
                }
            }
        }
        return results.sortedByDescending { it.second.createdAt ?: Timestamp(0, 0) }
    }

    suspend fun updateMatchDisappearingTimer(matchId: String, ttlSeconds: Long): Result<Unit> {
        val allowedTtl = when (ttlSeconds) {
            30L, 300L, 86400L -> ttlSeconds
            else -> 0L
        }
        var docPath = "matches/$matchId"
        return try {
            requireUserId()
            val ref = db.collection("matches").document(matchId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "disappearingTtlSeconds" to allowedTtl,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun setTypingStatus(matchId: String, isTyping: Boolean): Result<Unit> {
        if (matchId.isBlank()) return Result.success(Unit)
        val uid = auth.currentUser?.uid ?: return Result.success(Unit)
        val docRef = db.collection("matches").document(matchId).collection("typing").document(uid)
        return try {
            docRef.set(
                mapOf(
                    "matchId" to matchId,
                    "userId" to uid,
                    "isTyping" to isTyping,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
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
        var docPath = "matches/$matchId/calls"
        return try {
            val uid = requireUserId()
            val sortedParticipants = participantUids.distinct().sorted()
            require(sortedParticipants.size == 2 && uid in sortedParticipants && calleeUid in sortedParticipants && uid != calleeUid) {
                "Invalid call participants."
            }
            val callRef = db.collection("matches").document(matchId).collection("calls").document()
            docPath = callRef.path
            callRef.set(
                mapOf(
                    "matchId" to matchId,
                    "callerUid" to uid,
                    "calleeUid" to calleeUid,
                    "participantUids" to sortedParticipants,
                    "callType" to safeCallType,
                    "status" to "RINGING",
                    "callerMuted" to false,
                    "calleeMuted" to false,
                    "callerCameraOn" to (safeCallType == "VIDEO"),
                    "calleeCameraOn" to (safeCallType == "VIDEO"),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(callRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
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
        var docPath = "matches/$matchId/calls/$callId"
        return try {
            requireUserId()
            val callRef = db.collection("matches").document(matchId).collection("calls").document(callId)
            docPath = callRef.path
            val updates = mutableMapOf<String, Any>(
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (status in setOf("RINGING", "ACTIVE", "DECLINED", "ENDED") && status != null) {
                updates["status"] = status
                if (status == "ENDED" || status == "DECLINED") {
                    updates["endedAtMs"] = System.currentTimeMillis()
                }
            }
            if (callerMuted != null) updates["callerMuted"] = callerMuted
            if (calleeMuted != null) updates["calleeMuted"] = calleeMuted
            if (callerCameraOn != null) updates["callerCameraOn"] = callerCameraOn
            if (calleeCameraOn != null) updates["calleeCameraOn"] = calleeCameraOn
            callRef.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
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
        if (matchId.isBlank() || callId.isBlank() || audioBase64.isBlank() || participantUids.size != 2) {
            return Result.success(Unit)
        }
        var docPath = "matches/$matchId/calls/$callId/audioChunks"
        return try {
            val uid = requireUserId()
            val sortedParticipants = participantUids.distinct().sorted()
            if (sortedParticipants.size != 2 || uid !in sortedParticipants) return Result.success(Unit)
            val chunkId = "${uid}_$seq"
            val chunkRef = db.collection("matches")
                .document(matchId)
                .collection("calls")
                .document(callId)
                .collection("audioChunks")
                .document(chunkId)
            docPath = chunkRef.path
            chunkRef.set(
                mapOf(
                    "matchId" to matchId,
                    "callId" to callId,
                    "senderUid" to uid,
                    "participantUids" to sortedParticipants,
                    "seq" to seq,
                    "sampleRateHz" to sampleRateHz.toLong(),
                    "audioBase64" to audioBase64.take(40_000),
                    "createdAt" to FieldValue.serverTimestamp()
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

    suspend fun sendCallVideoFrame(
        matchId: String,
        callId: String,
        participantUids: List<String>,
        seq: Long,
        frameBase64: String
    ): Result<Unit> {
        if (matchId.isBlank() || callId.isBlank() || frameBase64.isBlank() || participantUids.size != 2) {
            return Result.success(Unit)
        }
        var docPath = "matches/$matchId/calls/$callId/videoFrames"
        return try {
            val uid = requireUserId()
            val sortedParticipants = participantUids.distinct().sorted()
            if (sortedParticipants.size != 2 || uid !in sortedParticipants) return Result.success(Unit)
            val frameRef = db.collection("matches")
                .document(matchId)
                .collection("calls")
                .document(callId)
                .collection("videoFrames")
                .document("${uid}_latest")
            docPath = frameRef.path
            frameRef.set(
                mapOf(
                    "matchId" to matchId,
                    "callId" to callId,
                    "senderUid" to uid,
                    "participantUids" to sortedParticipants,
                    "seq" to seq,
                    "frameBase64" to frameBase64.take(160_000),
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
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
        val status = if (declined) "DECLINED" else "ENDED"
        val updateResult = updateCallSession(matchId = matchId, callId = callId, status = status)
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
        var docPath = "matches/$matchId"
        return try {
            requireUserId()
            val ref = db.collection("matches").document(matchId)
            docPath = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun blockUser(targetUserId: String, reason: String? = null): Result<Unit> {
        var docPath = "blocks"
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid target user to block."
            }

            val blockId = "${uid}_${targetUserId}"
            val blockRef = db.collection("blocks").document(blockId)
            docPath = blockRef.path

            val alreadyBlocked = db.collection("blocks")
                .whereEqualTo("blockerUid", uid)
                .get()
                .await()
                .documents
                .any { it.id == blockId }

            val sortedParticipants = listOf(uid, targetUserId).sorted()
            val matchId = "${sortedParticipants[0]}_${sortedParticipants[1]}"
            val existingMatch = db.collection("matches")
                .whereArrayContains("participantUids", uid)
                .get()
                .await()
                .documents
                .any { it.id == matchId }

            if (alreadyBlocked && !existingMatch) {
                return Result.success(Unit)
            }

            val batch = db.batch()
            if (!alreadyBlocked) {
                val payload = mutableMapOf<String, Any>(
                    "blockerUid" to uid,
                    "blockedUid" to targetUserId,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                val cleanReason = reason?.trim()?.take(200)
                if (!cleanReason.isNullOrBlank()) {
                    payload["reason"] = cleanReason
                }
                batch.set(blockRef, payload)
            }
            if (existingMatch) {
                batch.delete(db.collection("matches").document(matchId))
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun unblockUser(targetUserId: String): Result<Unit> {
        var docPath = "blocks"
        return try {
            val uid = requireUserId()
            require(targetUserId.isNotBlank() && targetUserId != uid) {
                "Invalid user to unblock."
            }
            val blockId = "${uid}_${targetUserId}"
            val blockRef = db.collection("blocks").document(blockId)
            docPath = blockRef.path
            blockRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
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
        var docPath = "reports"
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
            val reportRef = db.collection("reports").document()
            docPath = reportRef.path
            val payload = mutableMapOf<String, Any>(
                "reporterUid" to uid,
                "reportedUid" to reportedUid,
                "reason" to cleanReason,
                "sourceSurface" to safeSurface,
                "createdAt" to FieldValue.serverTimestamp()
            )
            val cleanDetails = details.trim().take(500)
            if (cleanDetails.isNotBlank()) {
                payload["details"] = cleanDetails
            }
            if (!matchId.isNullOrBlank()) {
                payload["matchId"] = matchId
            }
            reportRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Mirrors the Firestore rules for a profile update so a rejected save names the field that is
     * wrong instead of surfacing a bare permission error.
     */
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
        payload["cityLabel"]?.let { v ->
            if (v !is String || v.length > 80) return "City must be 80 characters or fewer."
        }
        payload["country"]?.let { v ->
            if (v !is String || v.length > 80) return "Country must be 80 characters or fewer."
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

    private fun buildGeoCellPayload(
        uid: String,
        displayName: String,
        age: Long,
        gender: String,
        bio: String,
        cityLabel: String,
        country: String,
        coarseLat: Double,
        coarseLng: Double,
        interests: List<String>,
        photoDataUrl: String?,
        profilePhotos: List<String>,
        discoverable: Boolean,
        dateOfBirth: String = "",
        profileCompleted: Boolean = true,
        existingPublic: PublicProfile?,
        photoStoragePath: String? = existingPublic?.photoStoragePath,
        photoStoragePaths: List<String> = existingPublic?.photoStoragePaths ?: emptyList()
    ): Map<String, Any> {
        val map = mutableMapOf<String, Any>(
            "userId" to uid,
            "displayName" to displayName,
            "age" to age,
            "gender" to gender,
            "bio" to bio,
            "cityLabel" to cityLabel,
            "country" to country,
            "coarseLatitude" to coarseLat,
            "coarseLongitude" to coarseLng,
            "interests" to interests,
            "profilePhotos" to profilePhotos,
            "photoStoragePaths" to photoStoragePaths,
            "avatarSeed" to uid.take(40),
            "discoverable" to discoverable,
            "profileCompleted" to profileCompleted,
            "hideOnlineStatus" to (existingPublic?.hideOnlineStatus ?: false),
            "photosVisibility" to (existingPublic?.photosVisibility ?: VisibilityLevel.EVERYONE),
            "videosVisibility" to (existingPublic?.videosVisibility ?: VisibilityLevel.EVERYONE),
            "infoVisibility" to (existingPublic?.infoVisibility ?: VisibilityLevel.EVERYONE),
            "isVerified" to (existingPublic?.isVerified ?: false),
            "verifiedTier" to (existingPublic?.verifiedTier ?: ""),
            "createdAt" to (existingPublic?.createdAt ?: FieldValue.serverTimestamp()),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (dateOfBirth.isNotBlank()) {
            map["dateOfBirth"] = dateOfBirth
        }
        if (!photoDataUrl.isNullOrBlank() && photoDataUrl.length <= 180_000) {
            map["photoDataUrl"] = photoDataUrl
        }
        if (!photoStoragePath.isNullOrBlank() && (photoStoragePath.startsWith("users/") || photoStoragePath.startsWith("profile_pictures/"))) {
            map["photoStoragePath"] = photoStoragePath
        }
        return map
    }
}

package com.example.data

import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class WorkerMediaUploadResponse(
    val objectKey: String,
    val storagePath: String,
    val bucketBinding: String,
    val visibility: String,
    val mediaKind: String,
    val contentType: String,
    val byteSize: Long,
    val ownerUid: String,
    val mediaUrl: String,
    val originalUrl: String,
    val thumbnailUrl: String? = null,
    val cloudinaryPublicId: String? = null,
    val cloudinaryOptimized: Boolean = false,
    val uploadedAt: String = ""
)

data class WorkerHealthStatus(
    val ok: Boolean,
    val service: String,
    val publicBucketBound: Boolean,
    val privateBucketBound: Boolean,
    val cloudinaryConfigured: Boolean,
    val signingConfigured: Boolean,
    val d1DatabaseBound: Boolean = false
)

class WorkerMediaException(
    val httpStatus: Int,
    val errorCode: String,
    override val message: String,
    val isRetryable: Boolean = false,
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * Reusable OkHttp client for Kindred's Cloudflare Worker (`kindred-media-api`) backed by
 * Cloudflare R2 (`KINDRED_PUBLIC` / future `KINDRED_PRIVATE`) and Cloudinary.
 *
 * Guarantees:
 * - Authenticates every protected request with a live Firebase ID Token (`Authorization: Bearer`).
 * - Streams multipart uploads with real-time byte-level progress callbacks.
 * - Cancels the underlying OkHttp [Call] immediately when the calling coroutine is cancelled.
 * - Retries transient network errors and 5xx/429 responses with backoff, plus single forced ID
 *   token refresh on HTTP 401.
 * - Attaches Firebase ID tokens ONLY to configured Worker `/media/private/` URLs, never to
 *   public Cloudinary URLs or external third-party hosts.
 */
class KindredMediaApiClient(
    private val baseUrlProvider: () -> String = { KindredMediaConfig.defaultBaseUrl() },
    private val idTokenProvider: suspend (forceRefresh: Boolean) -> String? = { forceRefresh ->
        FirebaseAuth.getInstance().currentUser?.getIdToken(forceRefresh)?.await()?.token
    },
    private val httpClient: OkHttpClient = defaultOkHttpClient()
) {
    fun isConfigured(): Boolean = KindredMediaConfig.isConfiguredWorkerUrl(baseUrlProvider())

    fun buildAuthenticatedImageClient(): OkHttpClient {
        return httpClient.newBuilder()
            .addInterceptor(PrivateMediaAuthInterceptor(baseUrlProvider, idTokenProvider))
            .build()
    }

    suspend fun checkHealth(timeoutMs: Long = 10_000L): Result<WorkerHealthStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = requireConfiguredBaseUrl()
            val request = Request.Builder()
                .url(KindredMediaConfig.buildEndpoint(baseUrl, "/health"))
                .get()
                .build()
            withTimeout(timeoutMs) {
                executeCall(request).use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw parseWorkerError(response.code, bodyStr)
                    }
                    val json = JSONObject(bodyStr)
                    WorkerHealthStatus(
                        ok = json.optBoolean("ok", false),
                        service = json.optString("service"),
                        publicBucketBound = json.optBoolean("publicBucketBound", false),
                        privateBucketBound = json.optBoolean("privateBucketBound", false),
                        cloudinaryConfigured = json.optBoolean("cloudinaryConfigured", false),
                        signingConfigured = json.optBoolean("signingConfigured", false),
                        d1DatabaseBound = json.optBoolean("d1DatabaseBound", false)
                    )
                }
            }
        }
    }


    /**
     * Fetches a profile through the authenticated D1 API. Profile visibility and relationship
     * authorization are enforced by the Worker, never by client-side filtering.
     */
    suspend fun fetchD1Profile(
        profileUid: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val uid = profileUid.trim()
        if (uid.isBlank()) return@withContext Result.failure(IllegalArgumentException("Profile user ID is empty."))
        val baseUrl = runCatching { requireConfiguredBaseUrl() }.getOrElse { return@withContext Result.failure(it) }
        try {
            val result = withTimeout(timeoutMs) {
                executeWithAuthAndRetry(maxAttempts = 3) { token ->
                    val encodedUid = URLEncoder.encode(uid, "UTF-8")
                    val request = Request.Builder()
                        .url(KindredMediaConfig.buildEndpoint(baseUrl, "/v1/profile/$encodedUid"))
                        .header("Authorization", "Bearer $token")
                        .get()
                        .build()
                    executeCall(request).use { response ->
                        val bodyText = response.body?.string().orEmpty()
                        if (!response.isSuccessful) throw parseWorkerError(response.code, bodyText)
                        JSONObject(bodyText)
                    }
                }
            }
            Result.success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Saves the signed-in user's public profile through the authenticated D1 API.
     * The Worker derives the owner UID from the verified Firebase ID token.
     */
    suspend fun saveD1MyProfile(
        profile: JSONObject,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val baseUrl = runCatching { requireConfiguredBaseUrl() }.getOrElse { return@withContext Result.failure(it) }
        try {
            val result = withTimeout(timeoutMs) {
                executeWithAuthAndRetry(maxAttempts = 3) { token ->
                    val body = profile.toString().toRequestBody(JSON_MEDIA_TYPE)
                    val request = Request.Builder()
                        .url(KindredMediaConfig.buildEndpoint(baseUrl, "/v1/profile/me"))
                        .header("Authorization", "Bearer $token")
                        .put(body)
                        .build()
                    executeCall(request).use { response ->
                        val bodyText = response.body?.string().orEmpty()
                        if (!response.isSuccessful) throw parseWorkerError(response.code, bodyText)
                        JSONObject(bodyText)
                    }
                }
            }
            Result.success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Authenticated D1 post operations. The Worker derives the actor UID from Firebase
     * Authentication and enforces post ownership, blocks, private-profile access and staff roles.
     * These adapters are intentionally not enabled in the repositories until parity testing passes.
     */
    suspend fun fetchD1Highlights(
        authorUid: String? = null,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        val query = if (authorUid.isNullOrBlank()) "" else "?authorUid=${URLEncoder.encode(authorUid, "UTF-8")}"
        return d1Request("/v1/highlights$query", "GET", null, timeoutMs)
    }

    suspend fun createD1Highlight(
        highlight: JSONObject,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> = d1Request("/v1/highlights", "POST", highlight, timeoutMs)

    suspend fun updateD1Highlight(
        highlightId: String,
        highlight: JSONObject,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (highlightId.isBlank()) return Result.failure(IllegalArgumentException("Highlight ID is empty."))
        return d1Request("/v1/highlights/${URLEncoder.encode(highlightId, "UTF-8")}", "PUT", highlight, timeoutMs)
    }

    suspend fun deleteD1Highlight(
        highlightId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (highlightId.isBlank()) return Result.failure(IllegalArgumentException("Highlight ID is empty."))
        return d1Request("/v1/highlights/${URLEncoder.encode(highlightId, "UTF-8")}", "DELETE", null, timeoutMs)
    }

    suspend fun fetchD1Stories(
        authorUid: String? = null,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        val query = if (authorUid.isNullOrBlank()) "" else "?authorUid=${URLEncoder.encode(authorUid, "UTF-8")}"
        return d1Request("/v1/stories$query", "GET", null, timeoutMs)
    }

    suspend fun createD1Story(
        story: JSONObject,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> = d1Request("/v1/stories", "POST", story, timeoutMs)

    suspend fun markD1StoryViewed(
        storyId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (storyId.isBlank()) return Result.failure(IllegalArgumentException("Story ID is empty."))
        return d1Request("/v1/stories/${URLEncoder.encode(storyId, "UTF-8")}/view", "POST", JSONObject(), timeoutMs)
    }

    suspend fun setD1StoryLike(
        storyId: String,
        liked: Boolean,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (storyId.isBlank()) return Result.failure(IllegalArgumentException("Story ID is empty."))
        return d1Request(
            "/v1/stories/${URLEncoder.encode(storyId, "UTF-8")}/like",
            "PUT",
            JSONObject().put("liked", liked),
            timeoutMs
        )
    }

    suspend fun deleteD1Story(
        storyId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (storyId.isBlank()) return Result.failure(IllegalArgumentException("Story ID is empty."))
        return d1Request("/v1/stories/${URLEncoder.encode(storyId, "UTF-8")}", "DELETE", null, timeoutMs)
    }

    suspend fun fetchD1Posts(
        limit: Int = 20,
        before: String? = null,
        authorUid: String? = null,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        val query = buildString {
            append("?limit=")
            append(limit.coerceIn(1, 50))
            if (!before.isNullOrBlank()) {
                append("&before=")
                append(URLEncoder.encode(before, "UTF-8"))
            }
            if (!authorUid.isNullOrBlank()) {
                append("&authorUid=")
                append(URLEncoder.encode(authorUid, "UTF-8"))
            }
        }
        return d1Request("/v1/posts$query", "GET", null, timeoutMs)
    }

    suspend fun fetchD1Reels(
        limit: Int = 20,
        before: String? = null,
        authorUid: String? = null,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        val query = buildString {
            append("?limit=")
            append(limit.coerceIn(1, 50))
            if (!before.isNullOrBlank()) {
                append("&before=")
                append(URLEncoder.encode(before, "UTF-8"))
            }
            if (!authorUid.isNullOrBlank()) {
                append("&authorUid=")
                append(URLEncoder.encode(authorUid, "UTF-8"))
            }
        }
        return d1Request("/v1/reels$query", "GET", null, timeoutMs)
    }

    suspend fun createD1Reel(
        reel: JSONObject,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> = d1Request("/v1/reels", "POST", reel, timeoutMs)

    suspend fun fetchD1Post(
        postId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (postId.isBlank()) return Result.failure(IllegalArgumentException("Post ID is empty."))
        return d1Request("/v1/posts/${URLEncoder.encode(postId, "UTF-8")}", "GET", null, timeoutMs)
    }

    suspend fun fetchD1Reel(
        reelId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (reelId.isBlank()) return Result.failure(IllegalArgumentException("Reel ID is empty."))
        return d1Request("/v1/reels/${URLEncoder.encode(reelId, "UTF-8")}", "GET", null, timeoutMs)
    }

    suspend fun createD1Post(
        post: JSONObject,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> = d1Request("/v1/posts", "POST", post, timeoutMs)

    suspend fun setD1PostLike(
        postId: String,
        liked: Boolean,
        isReel: Boolean = false,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (postId.isBlank()) return Result.failure(IllegalArgumentException("Post ID is empty."))
        val collection = if (isReel) "reels" else "posts"
        return d1Request(
            "/v1/$collection/${URLEncoder.encode(postId, "UTF-8")}/like",
            "PUT",
            JSONObject().put("liked", liked),
            timeoutMs
        )
    }

    suspend fun setD1PostSave(
        postId: String,
        saved: Boolean,
        isReel: Boolean = false,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (postId.isBlank()) return Result.failure(IllegalArgumentException("Post ID is empty."))
        val collection = if (isReel) "reels" else "posts"
        return d1Request(
            "/v1/$collection/${URLEncoder.encode(postId, "UTF-8")}/save",
            "PUT",
            JSONObject().put("saved", saved),
            timeoutMs
        )
    }

    suspend fun addD1PostComment(
        postId: String,
        text: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (postId.isBlank()) return Result.failure(IllegalArgumentException("Post ID is empty."))
        return d1Request(
            "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/comments",
            "POST",
            JSONObject().put("text", text),
            timeoutMs
        )
    }

    suspend fun setD1CommentLike(
        postId: String,
        commentId: String,
        liked: Boolean,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (postId.isBlank() || commentId.isBlank()) return Result.failure(IllegalArgumentException("Post and comment IDs are required."))
        return d1Request(
            "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/comments/${URLEncoder.encode(commentId, "UTF-8")}/like",
            "PUT",
            JSONObject().put("liked", liked),
            timeoutMs
        )
    }

    suspend fun deleteD1Comment(
        postId: String,
        commentId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (postId.isBlank() || commentId.isBlank()) return Result.failure(IllegalArgumentException("Post and comment IDs are required."))
        return d1Request(
            "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/comments/${URLEncoder.encode(commentId, "UTF-8")}",
            "DELETE",
            null,
            timeoutMs
        )
    }

    suspend fun deleteD1Post(
        postId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (postId.isBlank()) return Result.failure(IllegalArgumentException("Post ID is empty."))
        return d1Request("/v1/posts/${URLEncoder.encode(postId, "UTF-8")}", "DELETE", null, timeoutMs)
    }

    suspend fun fetchD1GiftWallet(timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS): Result<JSONObject> =
        d1Request("/v1/wallet", "GET", null, timeoutMs)

    suspend fun sendD1GiftCoins(
        recipientUid: String,
        amountCoins: Long,
        message: String,
        requestId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (recipientUid.isBlank() || amountCoins !in 1L..100_000L || requestId.isBlank()) {
            return Result.failure(IllegalArgumentException("Invalid gift details."))
        }
        val payload = JSONObject()
            .put("recipientUid", recipientUid)
            .put("amountCoins", amountCoins)
            .put("message", message.take(140))
            .put("requestId", requestId)
        return d1Request("/v1/wallet/gifts", "POST", payload, timeoutMs)
    }

    suspend fun requestD1GiftWithdrawal(
        amountCoins: Long,
        requestId: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<JSONObject> {
        if (amountCoins < 1L || requestId.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter a valid withdrawal amount."))
        }
        return d1Request(
            "/v1/wallet/withdrawals",
            "POST",
            JSONObject().put("amountCoins", amountCoins).put("requestId", requestId),
            timeoutMs
        )
    }

    private suspend fun d1Request(
        path: String,
        method: String,
        payload: JSONObject?,
        timeoutMs: Long
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val baseUrl = runCatching { requireConfiguredBaseUrl() }
            .getOrElse { return@withContext Result.failure(it) }
        try {
            val result = withTimeout(timeoutMs) {
                executeWithAuthAndRetry(maxAttempts = 3) { token ->
                    val body = payload?.toString()?.toRequestBody(JSON_MEDIA_TYPE)
                    val request = Request.Builder()
                        .url(KindredMediaConfig.buildEndpoint(baseUrl, path))
                        .header("Authorization", "Bearer $token")
                        .method(method, body)
                        .build()
                    executeCall(request).use { response ->
                        val bodyText = response.body?.string().orEmpty()
                        if (!response.isSuccessful) throw parseWorkerError(response.code, bodyText)
                        if (bodyText.isBlank()) JSONObject() else JSONObject(bodyText)
                    }
                }
            }
            Result.success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun uploadFileMultipart(
        file: File,
        objectKey: String,
        contentType: String,
        participantUids: List<String> = emptyList(),
        timeoutMs: Long = DEFAULT_UPLOAD_TIMEOUT_MS,
        onProgress: (Float) -> Unit = {}
    ): Result<WorkerMediaUploadResponse> = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return@withContext Result.failure(IllegalArgumentException("Media file is missing or empty."))
        }
        val cleanContentType = normalizeMimeType(contentType)
        val validationError = validateUploadRequest(objectKey, cleanContentType, file.length())
        if (validationError != null) {
            return@withContext Result.failure(validationError)
        }
        val filePart = ProgressStreamingRequestBody(
            totalBytes = file.length(),
            mediaType = cleanContentType.toMediaTypeOrNull(),
            streamOpener = { FileInputStream(file) },
            onProgress = { fraction ->
                onProgress((0.02f + fraction * 0.93f).coerceIn(0.02f, 0.95f))
            }
        )
        executeMultipartUpload(
            objectKey = objectKey,
            fileName = file.name.ifBlank { objectKey.substringAfterLast('/') },
            contentType = cleanContentType,
            fileRequestBody = filePart,
            participantUids = participantUids,
            timeoutMs = timeoutMs,
            onProgress = onProgress
        )
    }

    suspend fun uploadBytesMultipart(
        bytes: ByteArray,
        objectKey: String,
        contentType: String,
        participantUids: List<String> = emptyList(),
        timeoutMs: Long = DEFAULT_UPLOAD_TIMEOUT_MS,
        onProgress: (Float) -> Unit = {}
    ): Result<WorkerMediaUploadResponse> = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Media payload is empty."))
        }
        val cleanContentType = normalizeMimeType(contentType)
        val validationError = validateUploadRequest(objectKey, cleanContentType, bytes.size.toLong())
        if (validationError != null) {
            return@withContext Result.failure(validationError)
        }
        val bytesPart = ProgressStreamingRequestBody(
            totalBytes = bytes.size.toLong(),
            mediaType = cleanContentType.toMediaTypeOrNull(),
            streamOpener = { bytes.inputStream() },
            onProgress = { fraction ->
                onProgress((0.02f + fraction * 0.93f).coerceIn(0.02f, 0.95f))
            }
        )
        executeMultipartUpload(
            objectKey = objectKey,
            fileName = objectKey.substringAfterLast('/').ifBlank { "upload.bin" },
            contentType = cleanContentType,
            fileRequestBody = bytesPart,
            participantUids = participantUids,
            timeoutMs = timeoutMs,
            onProgress = onProgress
        )
    }

    private suspend fun executeMultipartUpload(
        objectKey: String,
        fileName: String,
        contentType: String,
        fileRequestBody: RequestBody,
        participantUids: List<String>,
        timeoutMs: Long,
        onProgress: (Float) -> Unit
    ): Result<WorkerMediaUploadResponse> {
        val cleanKey = objectKey.trim().trimStart('/')
        if (cleanKey.isBlank()) {
            return Result.failure(IllegalArgumentException("Object key is missing."))
        }
        val baseUrl = runCatching { requireConfiguredBaseUrl() }.getOrElse {
            return Result.failure(it)
        }
        val cleanParticipants = participantUids
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(",")

        return try {
            val responseObj = withTimeout(timeoutMs) {
                executeWithAuthAndRetry(maxAttempts = DEFAULT_MAX_RETRY_ATTEMPTS) { token ->
                    onProgress(0.02f)
                    val multipart = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("objectKey", cleanKey)
                        .addFormDataPart("contentType", contentType)
                        .apply {
                            if (cleanParticipants.isNotBlank()) {
                                addFormDataPart("participants", cleanParticipants)
                            }
                        }
                        .addFormDataPart("file", fileName, fileRequestBody)
                        .build()

                    val reqBuilder = Request.Builder()
                        .url(KindredMediaConfig.buildEndpoint(baseUrl, "/media/upload"))
                        .header("Authorization", "Bearer $token")
                        .header("X-Object-Key", cleanKey)
                    if (cleanParticipants.isNotBlank()) {
                        reqBuilder.header("X-Match-Participants", cleanParticipants)
                    }
                    reqBuilder.post(multipart)

                    executeCall(reqBuilder.build()).use { response ->
                        val bodyText = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            throw parseWorkerError(response.code, bodyText)
                        }
                        onProgress(0.98f)
                        parseUploadResponse(bodyText)
                    }
                }
            }
            onProgress(1f)
            Result.success(responseObj)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun refreshSignedPrivateUrl(
        objectKey: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = objectKey.trim().trimStart('/')
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Object key is missing."))
        }
        val baseUrl = runCatching { requireConfiguredBaseUrl() }.getOrElse {
            return@withContext Result.failure(it)
        }
        return@withContext try {
            val signedUrl = withTimeout(timeoutMs) {
                executeWithAuthAndRetry(maxAttempts = 2) { token ->
                    val jsonBody = JSONObject().put("objectKey", cleanKey).toString()
                    val body = jsonBody.toRequestBody(JSON_MEDIA_TYPE)
                    val request = Request.Builder()
                        .url(KindredMediaConfig.buildEndpoint(baseUrl, "/media/sign-url"))
                        .header("Authorization", "Bearer $token")
                        .post(body)
                        .build()
                    executeCall(request).use { response ->
                        val bodyText = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            throw parseWorkerError(response.code, bodyText)
                        }
                        val json = JSONObject(bodyText)
                        val url = json.optString("url").trim()
                        if (url.isBlank()) {
                            throw WorkerMediaException(502, "INVALID_RESPONSE", "Signed URL was missing in response.")
                        }
                        url
                    }
                }
            }
            Result.success(signedUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteObject(
        objectKey: String,
        timeoutMs: Long = DEFAULT_CONTROL_TIMEOUT_MS
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val cleanKey = objectKey.trim().trimStart('/')
        if (cleanKey.isBlank()) return@withContext Result.success(true)
        val baseUrl = runCatching { requireConfiguredBaseUrl() }.getOrElse {
            return@withContext Result.failure(it)
        }
        return@withContext try {
            val deleted = withTimeout(timeoutMs) {
                executeWithAuthAndRetry(maxAttempts = 2) { token ->
                    val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
                    val request = Request.Builder()
                        .url(KindredMediaConfig.buildEndpoint(baseUrl, "/media/object?key=$encodedKey"))
                        .header("Authorization", "Bearer $token")
                        .delete()
                        .build()
                    executeCall(request).use { response ->
                        if (response.code == 404) {
                            return@executeWithAuthAndRetry true
                        }
                        val bodyText = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            throw parseWorkerError(response.code, bodyText)
                        }
                        true
                    }
                }
            }
            Result.success(deleted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadBytesAuthorized(
        url: String,
        timeoutMs: Long = DEFAULT_DOWNLOAD_TIMEOUT_MS
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Media URL is empty."))
        }
        return@withContext try {
            val isPrivate = shouldAttachBearerAuth(cleanUrl, baseUrlProvider())
            val bytes = withTimeout(timeoutMs) {
                executeDownloadWithRetry(isPrivate = isPrivate, maxAttempts = 2) { bearerToken ->
                    val request = buildDownloadRequest(cleanUrl, bearerToken)
                    executeCall(request).use { response ->
                        if (!response.isSuccessful) {
                            val errBody = response.body?.string().orEmpty()
                            throw parseWorkerError(response.code, errBody)
                        }
                        val data = response.body?.bytes() ?: ByteArray(0)
                        if (data.isEmpty()) throw IOException("Downloaded media was empty.")
                        data
                    }
                }
            }
            Result.success(bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadToFileAuthorized(
        url: String,
        targetFile: File,
        timeoutMs: Long = DEFAULT_DOWNLOAD_TIMEOUT_MS
    ): Result<File> = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Media URL is empty."))
        }
        targetFile.parentFile?.mkdirs()
        val stagingFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        return@withContext try {
            val isPrivate = shouldAttachBearerAuth(cleanUrl, baseUrlProvider())
            withTimeout(timeoutMs) {
                executeDownloadWithRetry(isPrivate = isPrivate, maxAttempts = 2) { bearerToken ->
                    if (stagingFile.exists()) stagingFile.delete()
                    val request = buildDownloadRequest(cleanUrl, bearerToken)
                    executeCall(request).use { response ->
                        if (!response.isSuccessful) {
                            val errBody = response.body?.string().orEmpty()
                            throw parseWorkerError(response.code, errBody)
                        }
                        val bodyStream = response.body?.byteStream()
                            ?: throw IOException("Downloaded media body was empty.")
                        bodyStream.use { input ->
                            FileOutputStream(stagingFile).use { output ->
                                val buf = ByteArray(32 * 1024)
                                while (true) {
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    output.write(buf, 0, read)
                                }
                                output.flush()
                            }
                        }
                    }
                    if (!stagingFile.exists() || stagingFile.length() <= 0L) {
                        stagingFile.delete()
                        throw IOException("Downloaded media file was empty.")
                    }
                    if (targetFile.exists()) targetFile.delete()
                    if (!stagingFile.renameTo(targetFile)) {
                        stagingFile.copyTo(targetFile, overwrite = true)
                        stagingFile.delete()
                    }
                    targetFile
                }
            }
            Result.success(targetFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { if (stagingFile.exists()) stagingFile.delete() }
        }
    }

    private fun buildDownloadRequest(url: String, bearerToken: String?): Request {
        val builder = Request.Builder().url(url).get()
        if (!bearerToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $bearerToken")
        }
        return builder.build()
    }

    private suspend fun <T> executeDownloadWithRetry(
        isPrivate: Boolean,
        maxAttempts: Int,
        block: suspend (bearerToken: String?) -> T
    ): T {
        if (isPrivate) {
            return executeWithAuthAndRetry(maxAttempts = maxAttempts) { token ->
                block(token)
            }
        }
        var lastError: Throwable? = null
        val safeAttempts = maxAttempts.coerceIn(1, 3)
        for (attempt in 1..safeAttempts) {
            try {
                return block(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkerMediaException) {
                lastError = e
                if (!e.isRetryable || attempt >= safeAttempts) throw e
                delay(retryBackoffMs(attempt))
            } catch (e: IOException) {
                lastError = e
                if (attempt >= safeAttempts) throw e
                delay(retryBackoffMs(attempt))
            }
        }
        throw lastError ?: IOException("Media download failed.")
    }

    private suspend fun <T> executeWithAuthAndRetry(
        maxAttempts: Int,
        block: suspend (token: String) -> T
    ): T {
        var refreshedOnUnauthorized = false
        var forceTokenRefreshNext = false
        var lastError: Throwable? = null
        val safeAttempts = maxAttempts.coerceIn(1, 4)

        for (attempt in 1..safeAttempts) {
            val token = idTokenProvider(forceTokenRefreshNext)?.trim().orEmpty()
            forceTokenRefreshNext = false
            if (token.isBlank()) {
                throw WorkerMediaException(
                    httpStatus = 401,
                    errorCode = "AUTH_REQUIRED",
                    message = "Authentication required: please sign in before accessing media.",
                    isRetryable = false
                )
            }
            try {
                return block(token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkerMediaException) {
                lastError = e
                if (e.httpStatus == 401 && !refreshedOnUnauthorized && attempt < safeAttempts) {
                    refreshedOnUnauthorized = true
                    forceTokenRefreshNext = true
                    delay(200L)
                    continue
                }
                if (!e.isRetryable || attempt >= safeAttempts) {
                    throw e
                }
                delay(retryBackoffMs(attempt))
            } catch (e: IOException) {
                lastError = e
                if (attempt >= safeAttempts) {
                    throw e
                }
                delay(retryBackoffMs(attempt))
            }
        }
        throw lastError ?: IOException("Media request failed after $safeAttempts attempts.")
    }

    private fun retryBackoffMs(attempt: Int): Long = when (attempt) {
        1 -> 350L
        2 -> 900L
        else -> 1_800L
    }

    private fun requireConfiguredBaseUrl(): String {
        val url = baseUrlProvider().trim().trimEnd('/')
        if (!KindredMediaConfig.isConfiguredWorkerUrl(url)) {
            throw WorkerMediaException(
                httpStatus = 503,
                errorCode = "WORKER_URL_NOT_CONFIGURED",
                message = "Cloudflare Worker URL is still set to the placeholder ($url).",
                isRetryable = false
            )
        }
        return url
    }

    private suspend fun executeCall(request: Request): Response = suspendCancellableCoroutine { cont ->
        val call = httpClient.newCall(request)
        cont.invokeOnCancellation {
            runCatching { call.cancel() }
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response)
                } else {
                    response.close()
                }
            }
        })
    }

    private fun parseUploadResponse(bodyText: String): WorkerMediaUploadResponse {
        val json = JSONObject(bodyText)
        val mediaUrl = json.optString("mediaUrl").trim()
        val objectKey = json.optString("objectKey").trim()
        if (mediaUrl.isBlank() || objectKey.isBlank()) {
            throw WorkerMediaException(
                httpStatus = 502,
                errorCode = "INVALID_UPLOAD_RESPONSE",
                message = "Media backend returned an incomplete upload response.",
                isRetryable = true
            )
        }
        val thumb = json.optString("thumbnailUrl").trim().takeIf { it.isNotBlank() }
        val publicId = json.optString("cloudinaryPublicId").trim().takeIf { it.isNotBlank() }
        return WorkerMediaUploadResponse(
            objectKey = objectKey,
            storagePath = json.optString("storagePath").trim().ifBlank { objectKey },
            bucketBinding = json.optString("bucketBinding"),
            visibility = json.optString("visibility").ifBlank { "public" },
            mediaKind = json.optString("mediaKind"),
            contentType = json.optString("contentType"),
            byteSize = json.optLong("byteSize", 0L),
            ownerUid = json.optString("ownerUid"),
            mediaUrl = mediaUrl,
            originalUrl = json.optString("originalUrl").trim().ifBlank { mediaUrl },
            thumbnailUrl = thumb,
            cloudinaryPublicId = publicId,
            cloudinaryOptimized = json.optBoolean("cloudinaryOptimized", false),
            uploadedAt = json.optString("uploadedAt")
        )
    }

    private fun parseWorkerError(httpStatus: Int, bodyText: String): WorkerMediaException {
        val json = runCatching { JSONObject(bodyText) }.getOrNull()
        val code = json?.optString("error")?.trim().orEmpty().ifBlank { "HTTP_$httpStatus" }
        val rawMsg = json?.optString("message")?.trim().orEmpty()
        val retryable = httpStatus == 408 || httpStatus == 429 || httpStatus in 500..599
        val message = when (httpStatus) {
            401 -> rawMsg.ifBlank { "Session expired (HTTP 401). Please sign in again." }
            403 -> rawMsg.ifBlank { "Permission denied by media security policy (HTTP 403)." }
            413 -> rawMsg.ifBlank { "Selected media exceeds maximum allowed upload size." }
            415 -> rawMsg.ifBlank { "Unsupported media file type." }
            429 -> "Too many media requests right now. Retrying shortly."
            in 500..599 -> rawMsg.ifBlank { "Media server error (HTTP $httpStatus). Please retry." }
            else -> rawMsg.ifBlank { "Media upload failed (HTTP $httpStatus)." }
        }
        return WorkerMediaException(
            httpStatus = httpStatus,
            errorCode = code,
            message = message,
            isRetryable = retryable
        )
    }

    private class ProgressStreamingRequestBody(
        private val totalBytes: Long,
        private val mediaType: MediaType?,
        private val streamOpener: () -> java.io.InputStream,
        private val onProgress: (Float) -> Unit
    ) : RequestBody() {
        override fun contentType(): MediaType? = mediaType
        override fun contentLength(): Long = totalBytes
        override fun isOneShot(): Boolean = false

        override fun writeTo(sink: BufferedSink) {
            val safeTotal = totalBytes.coerceAtLeast(1L)
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var uploaded = 0L
            var lastReportedPct = -1

            streamOpener().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    sink.write(buffer, 0, read)
                    uploaded += read
                    val fraction = (uploaded.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
                    val pct = (fraction * 100f).toInt()
                    if (pct != lastReportedPct) {
                        lastReportedPct = pct
                        onProgress(fraction)
                    }
                }
            }
        }
    }

    private class PrivateMediaAuthInterceptor(
        private val baseUrlProvider: () -> String,
        private val idTokenProvider: suspend (forceRefresh: Boolean) -> String?
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val urlStr = request.url.toString()
            if (!shouldAttachBearerAuth(urlStr, baseUrlProvider()) ||
                request.header("Authorization") != null
            ) {
                return chain.proceed(request)
            }
            val token = kotlinx.coroutines.runBlocking {
                runCatching { idTokenProvider(false)?.trim() }.getOrNull()
            }
            val firstRequest = if (token.isNullOrBlank()) {
                request
            } else {
                request.newBuilder()
                    .header("Authorization", "Bearer $token")
                    .build()
            }
            val response = chain.proceed(firstRequest)
            if (response.code != 401) {
                return response
            }
            val refreshedToken = kotlinx.coroutines.runBlocking {
                runCatching { idTokenProvider(true)?.trim() }.getOrNull()
            }
            if (refreshedToken.isNullOrBlank() || refreshedToken == token) {
                return response
            }
            response.close()
            val retriedRequest = request.newBuilder()
                .header("Authorization", "Bearer $refreshedToken")
                .build()
            return chain.proceed(retriedRequest)
        }
    }

    companion object {
        const val DEFAULT_UPLOAD_TIMEOUT_MS = 90_000L
        const val DEFAULT_CONTROL_TIMEOUT_MS = 15_000L
        const val DEFAULT_DOWNLOAD_TIMEOUT_MS = 30_000L
        const val MAX_IMAGE_BYTES = 15L * 1024L * 1024L
        const val MAX_AUDIO_BYTES = 25L * 1024L * 1024L
        const val MAX_VIDEO_BYTES = 150L * 1024L * 1024L
        private const val DEFAULT_MAX_RETRY_ATTEMPTS = 3
        private const val STREAM_BUFFER_BYTES = 16 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaTypeOrNull()

        private val SAFE_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")
        private val ALLOWED_USER_CATEGORIES = setOf(
            "profile_pictures",
            "feed_posts",
            "reels",
            "stories",
            "highlights",
            "profile_videos",
            "chat_media",
            "verification"
        )
        private val IMAGE_MIME_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")
        private val VIDEO_MIME_TYPES = setOf("video/mp4", "video/quicktime", "video/webm")
        private val AUDIO_MIME_TYPES = setOf(
            "audio/mp4",
            "audio/m4a",
            "audio/x-m4a",
            "audio/aac",
            "audio/mpeg",
            "audio/ogg",
            "audio/webm"
        )

        fun normalizeMimeType(rawContentType: String?): String {
            val clean = rawContentType.orEmpty().substringBefore(";").trim().lowercase()
            return if (clean == "image/jpg") "image/jpeg" else clean
        }

        internal fun validateUploadRequest(
            rawObjectKey: String,
            rawContentType: String?,
            byteSize: Long
        ): WorkerMediaException? {
            val cleanKey = rawObjectKey.trim().trimStart('/').trimEnd('/')
            if (cleanKey.isBlank() || cleanKey.length > 512 ||
                cleanKey.contains("..") || cleanKey.contains("\\") || cleanKey.contains("//")
            ) {
                return WorkerMediaException(
                    httpStatus = 400,
                    errorCode = "INVALID_OBJECT_KEY",
                    message = "Invalid media storage path.",
                    isRetryable = false
                )
            }
            val segments = cleanKey.split("/")
            if (segments.any { it.isBlank() || it == "." || it == ".." || !SAFE_SEGMENT_REGEX.matches(it) }) {
                return WorkerMediaException(
                    httpStatus = 400,
                    errorCode = "INVALID_OBJECT_KEY",
                    message = "Media path contains disallowed characters.",
                    isRetryable = false
                )
            }

            val category: String = when {
                segments.firstOrNull() == "profile_pictures" -> {
                    if (segments.size < 3) {
                        return WorkerMediaException(
                            httpStatus = 400,
                            errorCode = "INVALID_OBJECT_KEY",
                            message = "Profile picture path is incomplete.",
                            isRetryable = false
                        )
                    }
                    "profile_pictures"
                }
                segments.firstOrNull() == "users" -> {
                    if (segments.size < 4) {
                        return WorkerMediaException(
                            httpStatus = 400,
                            errorCode = "INVALID_OBJECT_KEY",
                            message = "User media path is incomplete.",
                            isRetryable = false
                        )
                    }
                    val cat = segments[2]
                    if (cat !in ALLOWED_USER_CATEGORIES) {
                        return WorkerMediaException(
                            httpStatus = 400,
                            errorCode = "INVALID_CATEGORY",
                            message = "Unsupported media category '$cat'.",
                            isRetryable = false
                        )
                    }
                    cat
                }
                else -> {
                    return WorkerMediaException(
                        httpStatus = 400,
                        errorCode = "INVALID_OBJECT_KEY",
                        message = "Media path must begin with 'profile_pictures/' or 'users/'.",
                        isRetryable = false
                    )
                }
            }

            val cleanType = normalizeMimeType(rawContentType)
            val (kind, maxBytes, limitLabel) = when {
                cleanType in IMAGE_MIME_TYPES -> Triple("image", MAX_IMAGE_BYTES, "15 MB")
                cleanType in VIDEO_MIME_TYPES -> Triple("video", MAX_VIDEO_BYTES, "150 MB")
                cleanType in AUDIO_MIME_TYPES -> Triple("audio", MAX_AUDIO_BYTES, "25 MB")
                else -> {
                    return WorkerMediaException(
                        httpStatus = 415,
                        errorCode = "UNSUPPORTED_MEDIA_TYPE",
                        message = "Unsupported media file type ($cleanType).",
                        isRetryable = false
                    )
                }
            }

            if ((category == "profile_pictures" || category == "verification") && kind != "image") {
                return WorkerMediaException(
                    httpStatus = 415,
                    errorCode = "UNSUPPORTED_MEDIA_TYPE",
                    message = "Only JPEG, PNG, or WEBP images are supported for this upload.",
                    isRetryable = false
                )
            }
            if ((category == "reels" || category == "profile_videos") && kind == "audio") {
                return WorkerMediaException(
                    httpStatus = 415,
                    errorCode = "UNSUPPORTED_MEDIA_TYPE",
                    message = "Audio-only files are not supported in video reels.",
                    isRetryable = false
                )
            }
            if (byteSize <= 0L) {
                return WorkerMediaException(
                    httpStatus = 400,
                    errorCode = "EMPTY_PAYLOAD",
                    message = "Media payload is empty.",
                    isRetryable = false
                )
            }
            if (byteSize > maxBytes) {
                return WorkerMediaException(
                    httpStatus = 413,
                    errorCode = "PAYLOAD_TOO_LARGE",
                    message = "Selected $kind exceeds maximum allowed upload size ($limitLabel).",
                    isRetryable = false
                )
            }
            return null
        }

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        internal fun shouldAttachBearerAuth(url: String, configuredBaseUrl: String): Boolean {
            if (!KindredMediaConfig.isPrivateMediaUrl(url)) return false
            val baseHost = configuredBaseUrl
                .trim()
                .substringAfter("://", "")
                .substringBefore("/")
                .lowercase()
            if (baseHost.isBlank()) return false
            val requestHost = url
                .trim()
                .substringAfter("://", "")
                .substringBefore("/")
                .lowercase()
            return requestHost == baseHost
        }
    }
}

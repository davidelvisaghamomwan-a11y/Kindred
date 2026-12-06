package com.example.data

import android.util.Log
import com.example.model.FeedPost
import com.example.model.PublicProfile
import com.example.model.VideoPost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import com.google.firebase.Timestamp
import java.net.URLEncoder
import java.time.Instant
import java.util.Date

internal fun parseD1FeedPostsPayload(
    payload: JSONObject,
    viewerUid: String,
    workerBaseUrl: String
): List<FeedPost> {
    val array = payload.optJSONArray("posts") ?: return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
            val singlePath = obj.optString("mediaStoragePath").takeIf { it.isNotBlank() }
            val pathArray = obj.optJSONArray("mediaStoragePaths")
            val storagePaths = buildList {
                if (singlePath != null) add(singlePath)
                if (pathArray != null) for (i in 0 until pathArray.length()) {
                    pathArray.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                }
            }.distinct()
            fun publicUrl(key: String): String {
                val encoded = key.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                return KindredMediaConfig.buildEndpoint(workerBaseUrl, "/media/public/$encoded")
            }
            val mediaUrls = storagePaths.map(::publicUrl)
            val thumbnailPath = obj.optString("thumbnailStoragePath").takeIf { it.isNotBlank() }
            val createdAt = runCatching { Timestamp(Date.from(Instant.parse(obj.optString("createdAt")))) }.getOrNull()
            add(
                FeedPost(
                    id = id,
                    postId = id,
                    userId = obj.optString("userId"),
                    authorId = obj.optString("authorId", obj.optString("userId")),
                    authorName = obj.optString("authorName"),
                    authorPhoto = obj.optString("authorPhoto").takeIf { it.isNotBlank() },
                    authorCountry = obj.optString("authorCountry").takeIf { it.isNotBlank() },
                    authorCity = obj.optString("authorCity").takeIf { it.isNotBlank() },
                    caption = obj.optString("caption"),
                    mediaType = obj.optString("mediaType", "NONE"),
                    mediaStoragePath = singlePath,
                    mediaStoragePaths = storagePaths,
                    mediaUrl = mediaUrls.firstOrNull(),
                    mediaUrls = mediaUrls,
                    thumbnailStoragePath = thumbnailPath,
                    thumbnailDataUrl = thumbnailPath?.let(::publicUrl),
                    mediaMimeType = obj.optString("mediaMimeType").takeIf { it.isNotBlank() },
                    mediaDurationSec = obj.optLong("mediaDurationSec", 0L),
                    mediaByteSize = obj.optLong("mediaByteSize", 0L),
                    chunkCount = obj.optLong("chunkCount", 0L),
                    likedByUids = if (obj.optBoolean("likedByMe")) listOf(viewerUid) else emptyList(),
                    likesCount = obj.optLong("likesCount", 0L),
                    savedByUids = if (obj.optBoolean("savedByMe")) listOf(viewerUid) else emptyList(),
                    commentCount = obj.optLong("commentCount", 0L),
                    commentsCount = obj.optLong("commentCount", 0L),
                    location = obj.optString("location"),
                    createdAt = createdAt
                )
            )
        }
    }
}

internal fun parseD1ReelsPayload(
    payload: JSONObject,
    viewerUid: String,
    workerBaseUrl: String
): List<VideoPost> {
    val array = payload.optJSONArray("reels") ?: return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
            val mediaPath = obj.optString("mediaStoragePath").takeIf { it.isNotBlank() }
            fun publicUrl(key: String): String {
                val encoded = key.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                return KindredMediaConfig.buildEndpoint(workerBaseUrl, "/media/public/$encoded")
            }
            val thumbnailPath = obj.optString("thumbnailStoragePath").takeIf { it.isNotBlank() }
            val createdAt = runCatching { Timestamp(Date.from(Instant.parse(obj.optString("createdAt")))) }.getOrNull()
            add(
                VideoPost(
                    id = id,
                    userId = obj.optString("userId"),
                    authorName = obj.optString("authorName"),
                    authorPhoto = obj.optString("authorPhoto").takeIf { it.isNotBlank() },
                    authorCountry = obj.optString("authorCountry").takeIf { it.isNotBlank() },
                    caption = obj.optString("caption"),
                    mediaStoragePath = mediaPath,
                    thumbnailStoragePath = thumbnailPath,
                    mediaDataUrl = mediaPath?.let(::publicUrl),
                    thumbnailDataUrl = thumbnailPath?.let(::publicUrl),
                    mediaMimeType = obj.optString("mediaMimeType").takeIf { it.isNotBlank() },
                    mediaDurationSec = obj.optLong("mediaDurationSec", 0L),
                    mediaByteSize = obj.optLong("mediaByteSize", 0L),
                    chunkCount = obj.optLong("chunkCount", 0L),
                    likedByUids = if (obj.optBoolean("likedByMe")) listOf(viewerUid) else emptyList(),
                    savedByUids = if (obj.optBoolean("savedByMe")) listOf(viewerUid) else emptyList(),
                    commentCount = obj.optLong("commentCount", 0L),
                    createdAt = createdAt
                )
            )
        }
    }
}

object FeedAndDiscoveryConfig {
    /**
     * Feature flag: Set to true once the Cloudflare Worker and KV binding are deployed.
     * When false (default), automatically falls back to Firestore queries.
     */
    var useCloudflareFeedOffload: Boolean = false
    var cloudflareWorkerBaseUrl: String = "https://api.kindred.worker.dev"
}

interface FeedAndDiscoveryDataSource {
    suspend fun fetchFeedPosts(viewerUid: String): Result<List<FeedPost>>
    suspend fun fetchVideoFeed(viewerUid: String): Result<List<VideoPost>>
    suspend fun fetchDiscoverableProfiles(userId: String): Result<List<PublicProfile>>
}

class FirestoreFeedAndDiscoveryDataSource(
    private val socialRepo: SocialAndMediaRepository,
    private val kindRepo: KindredRepository
) : FeedAndDiscoveryDataSource {
    override suspend fun fetchFeedPosts(viewerUid: String): Result<List<FeedPost>> {
        return socialRepo.fetchLatestFeedPosts(viewerUid)
    }

    override suspend fun fetchVideoFeed(viewerUid: String): Result<List<VideoPost>> {
        return socialRepo.fetchLatestVideoFeed(viewerUid)
    }

    override suspend fun fetchDiscoverableProfiles(userId: String): Result<List<PublicProfile>> {
        return runCatching {
            kindRepo.observeDiscoverableProfiles(userId).first()
        }
    }
}

class CloudflareWorkerFeedDataSource(
    private val fallbackSource: FeedAndDiscoveryDataSource,
    private val socialRepo: SocialAndMediaRepository? = null,
    private val kindRepo: KindredRepository? = null,
    private val httpClient: OkHttpClient = KindredMediaApiClient.defaultOkHttpClient()
) : FeedAndDiscoveryDataSource {
    private val TAG = "CloudflareWorkerFeed"

    override suspend fun fetchFeedPosts(viewerUid: String): Result<List<FeedPost>> {
        if (!FeedAndDiscoveryConfig.useCloudflareFeedOffload) {
            return fallbackSource.fetchFeedPosts(viewerUid)
        }
        return withContext(Dispatchers.IO) {
            try {
                val d1Result = d1ApiClient.fetchD1Posts(limit = 30)
                if (d1Result.isSuccess) {
                    val posts = parseD1FeedPostsPayload(
                        d1Result.getOrThrow(),
                        viewerUid,
                        FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl
                    )
                    if (posts.isNotEmpty()) socialRepo?.submitExternalRefreshedFeedPosts(posts)
                    return@withContext Result.success(posts)
                }
                val req = Request.Builder()
                    .url("${FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl}/feed?viewerUid=$viewerUid")
                    .get()
                    .build()
                val resp = httpClient.newCall(req).execute()
                if (resp.isSuccessful) {
                    val bodyString = resp.body?.string().orEmpty()
                    val posts = parseFeedPostsJson(bodyString)
                    if (posts.isNotEmpty()) {
                        socialRepo?.submitExternalRefreshedFeedPosts(posts)
                    }
                    Result.success(posts)
                } else {
                    Log.w(TAG, "Cloudflare worker feed fetch failed with HTTP ${resp.code}; falling back to Firestore")
                    fallbackSource.fetchFeedPosts(viewerUid)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cloudflare worker feed exception; falling back to Firestore", e)
                fallbackSource.fetchFeedPosts(viewerUid)
            }
        }
    }

    override suspend fun fetchVideoFeed(viewerUid: String): Result<List<VideoPost>> {
        if (!FeedAndDiscoveryConfig.useCloudflareFeedOffload) {
            return fallbackSource.fetchVideoFeed(viewerUid)
        }
        return withContext(Dispatchers.IO) {
            try {
                val d1Result = d1ApiClient.fetchD1Reels(limit = 30)
                if (d1Result.isSuccess) {
                    val reels = parseD1ReelsPayload(
                        d1Result.getOrThrow(),
                        viewerUid,
                        FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl
                    )
                    if (reels.isNotEmpty()) socialRepo?.submitExternalRefreshedVideoFeed(reels)
                    return@withContext Result.success(reels)
                }
                val req = Request.Builder()
                    .url("${FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl}/reels?viewerUid=$viewerUid")
                    .get()
                    .build()
                val resp = httpClient.newCall(req).execute()
                if (resp.isSuccessful) {
                    val bodyString = resp.body?.string().orEmpty()
                    val videos = parseVideoPostsJson(bodyString)
                    if (videos.isNotEmpty()) {
                        socialRepo?.submitExternalRefreshedVideoFeed(videos)
                    }
                    Result.success(videos)
                } else {
                    Log.w(TAG, "Cloudflare worker reels fetch failed with HTTP ${resp.code}; falling back to Firestore")
                    fallbackSource.fetchVideoFeed(viewerUid)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cloudflare worker reels exception; falling back to Firestore", e)
                fallbackSource.fetchVideoFeed(viewerUid)
            }
        }
    }

    override suspend fun fetchDiscoverableProfiles(userId: String): Result<List<PublicProfile>> {
        // D1 discovery has not been implemented yet. Never use the legacy public snapshot.
        return fallbackSource.fetchDiscoverableProfiles(userId)
    }

    private suspend fun legacyDiscoveryNotUsed(userId: String): Result<List<PublicProfile>> = withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url("${FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl}/discovery?userId=$userId")
                    .get()
                    .build()
                val resp = httpClient.newCall(req).execute()
                if (resp.isSuccessful) {
                    val bodyString = resp.body?.string().orEmpty()
                    val profiles = parsePublicProfilesJson(bodyString)
                    if (profiles.isNotEmpty()) {
                        kindRepo?.submitExternalDiscoverableProfiles(profiles)
                    }
                    Result.success(profiles)
                } else {
                    Log.w(TAG, "Cloudflare worker discovery fetch failed with HTTP ${resp.code}; falling back to Firestore")
                    fallbackSource.fetchDiscoverableProfiles(userId)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cloudflare worker discovery exception; falling back to Firestore", e)
                fallbackSource.fetchDiscoverableProfiles(userId)
            }
        }
    }

    private fun parseFeedPostsJson(jsonStr: String): List<FeedPost> {
        if (jsonStr.isBlank()) return emptyList()
        return try {
            val array = JSONArray(jsonStr)
            val list = mutableListOf<FeedPost>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val userId = obj.optString("userId", "")
                val authorId = obj.optString("authorId", userId)
                val authorName = obj.optString("authorName", "")
                val authorPhoto = if (obj.has("authorPhoto") && !obj.isNull("authorPhoto")) obj.optString("authorPhoto") else null
                val authorCountry = if (obj.has("authorCountry") && !obj.isNull("authorCountry")) obj.optString("authorCountry") else null
                val authorCity = if (obj.has("authorCity") && !obj.isNull("authorCity")) obj.optString("authorCity") else null
                val caption = obj.optString("caption", "")
                val mediaType = obj.optString("mediaType", "NONE")
                val mediaUrl = if (obj.has("mediaUrl") && !obj.isNull("mediaUrl")) obj.optString("mediaUrl") else null
                val mediaDataUrl = if (obj.has("mediaDataUrl") && !obj.isNull("mediaDataUrl")) obj.optString("mediaDataUrl") else null
                val thumbnailDataUrl = if (obj.has("thumbnailDataUrl") && !obj.isNull("thumbnailDataUrl")) obj.optString("thumbnailDataUrl") else null
                val location = obj.optString("location", "")
                val likesCount = obj.optLong("likesCount", 0L)
                val commentCount = obj.optLong("commentCount", 0L)
                list.add(
                    FeedPost(
                        id = id,
                        postId = id,
                        userId = userId,
                        authorId = authorId,
                        authorName = authorName,
                        authorPhoto = authorPhoto,
                        authorCountry = authorCountry,
                        authorCity = authorCity,
                        caption = caption,
                        mediaType = mediaType,
                        mediaUrl = mediaUrl,
                        mediaDataUrl = mediaDataUrl,
                        thumbnailDataUrl = thumbnailDataUrl,
                        location = location,
                        likesCount = likesCount,
                        commentCount = commentCount
                    )
                )
            }
            list
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse feed posts JSON from Cloudflare Worker", e)
            emptyList()
        }
    }

    private fun parseVideoPostsJson(jsonStr: String): List<VideoPost> {
        if (jsonStr.isBlank()) return emptyList()
        return try {
            val array = JSONArray(jsonStr)
            val list = mutableListOf<VideoPost>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val userId = obj.optString("userId", "")
                val authorName = obj.optString("authorName", "")
                val authorPhoto = if (obj.has("authorPhoto") && !obj.isNull("authorPhoto")) obj.optString("authorPhoto") else null
                val caption = obj.optString("caption", "")
                val mediaDataUrl = if (obj.has("mediaDataUrl") && !obj.isNull("mediaDataUrl")) obj.optString("mediaDataUrl") else null
                val thumbnailDataUrl = if (obj.has("thumbnailDataUrl") && !obj.isNull("thumbnailDataUrl")) obj.optString("thumbnailDataUrl") else null
                val mediaDurationSec = obj.optLong("mediaDurationSec", 0L)
                val commentCount = obj.optLong("commentCount", 0L)
                val isSponsored = obj.optBoolean("isSponsored", false)
                list.add(
                    VideoPost(
                        id = id,
                        userId = userId,
                        authorName = authorName,
                        authorPhoto = authorPhoto,
                        caption = caption,
                        mediaDataUrl = mediaDataUrl,
                        thumbnailDataUrl = thumbnailDataUrl,
                        mediaDurationSec = mediaDurationSec,
                        commentCount = commentCount,
                        isSponsored = isSponsored
                    )
                )
            }
            list
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse video posts JSON from Cloudflare Worker", e)
            emptyList()
        }
    }

    private fun parsePublicProfilesJson(jsonStr: String): List<PublicProfile> {
        if (jsonStr.isBlank()) return emptyList()
        return try {
            val array = JSONArray(jsonStr)
            val list = mutableListOf<PublicProfile>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val userId = obj.optString("userId", id)
                val displayName = obj.optString("displayName", "Kindred Member")
                val age = obj.optLong("age", 25L)
                val bio = obj.optString("bio", "")
                val cityLabel = obj.optString("cityLabel", "")
                val country = obj.optString("country", "")
                val photoDataUrl = if (obj.has("photoDataUrl") && !obj.isNull("photoDataUrl")) obj.optString("photoDataUrl") else null
                val discoverable = obj.optBoolean("discoverable", true)
                val isVerified = obj.optBoolean("isVerified", false)
                list.add(
                    PublicProfile(
                        id = id.ifBlank { userId },
                        userId = userId,
                        displayName = displayName,
                        age = age,
                        bio = bio,
                        cityLabel = cityLabel,
                        country = country,
                        photoDataUrl = photoDataUrl,
                        discoverable = discoverable,
                        isVerified = isVerified
                    )
                )
            }
            list
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse discovery profiles JSON from Cloudflare Worker", e)
            emptyList()
        }
    }
}

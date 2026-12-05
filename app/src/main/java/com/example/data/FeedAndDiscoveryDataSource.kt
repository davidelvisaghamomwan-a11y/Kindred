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

object FeedAndDiscoveryConfig {
    /**
     * Feature flag: set to true once the Cloudflare Worker has a bound, populated FEED_KV.
     * When false (default), automatically falls back to Firestore queries.
     *
     * The flag is ignored while [cloudflareWorkerBaseUrl] is not a configured worker URL, and an
     * empty snapshot from the worker always falls back to Firestore, so a stale or unbound KV can
     * never show an empty feed.
     */
    var useCloudflareFeedOffload: Boolean = false

    /** Worker serving the cached feed snapshots; the same build-time URL media uploads use. */
    var cloudflareWorkerBaseUrl: String = KindredMediaConfig.defaultBaseUrl()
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

    private fun offloadEnabled(): Boolean =
        FeedAndDiscoveryConfig.useCloudflareFeedOffload &&
            KindredMediaConfig.isConfiguredWorkerUrl(FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl)

    override suspend fun fetchFeedPosts(viewerUid: String): Result<List<FeedPost>> {
        if (!offloadEnabled()) {
            return fallbackSource.fetchFeedPosts(viewerUid)
        }
        return withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url("${FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl}/feed?viewerUid=$viewerUid")
                    .get()
                    .build()
                val resp = httpClient.newCall(req).execute()
                if (resp.isSuccessful) {
                    val bodyString = resp.body?.string().orEmpty()
                    val posts = parseFeedPostsJson(bodyString)
                    if (posts.isEmpty()) {
                        Log.i(TAG, "Cloudflare worker feed returned an empty snapshot; falling back to Firestore")
                        fallbackSource.fetchFeedPosts(viewerUid)
                    } else {
                        socialRepo?.submitExternalRefreshedFeedPosts(posts)
                        Result.success(posts)
                    }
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
        if (!offloadEnabled()) {
            return fallbackSource.fetchVideoFeed(viewerUid)
        }
        return withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url("${FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl}/reels?viewerUid=$viewerUid")
                    .get()
                    .build()
                val resp = httpClient.newCall(req).execute()
                if (resp.isSuccessful) {
                    val bodyString = resp.body?.string().orEmpty()
                    val videos = parseVideoPostsJson(bodyString)
                    if (videos.isEmpty()) {
                        Log.i(TAG, "Cloudflare worker reels returned an empty snapshot; falling back to Firestore")
                        fallbackSource.fetchVideoFeed(viewerUid)
                    } else {
                        socialRepo?.submitExternalRefreshedVideoFeed(videos)
                        Result.success(videos)
                    }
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
        if (!offloadEnabled()) {
            return fallbackSource.fetchDiscoverableProfiles(userId)
        }
        return withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url("${FeedAndDiscoveryConfig.cloudflareWorkerBaseUrl}/discovery?userId=$userId")
                    .get()
                    .build()
                val resp = httpClient.newCall(req).execute()
                if (resp.isSuccessful) {
                    val bodyString = resp.body?.string().orEmpty()
                    val profiles = parsePublicProfilesJson(bodyString)
                    if (profiles.isEmpty()) {
                        Log.i(TAG, "Cloudflare worker discovery returned an empty snapshot; falling back to Firestore")
                        fallbackSource.fetchDiscoverableProfiles(userId)
                    } else {
                        kindRepo?.submitExternalDiscoverableProfiles(profiles)
                        Result.success(profiles)
                    }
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

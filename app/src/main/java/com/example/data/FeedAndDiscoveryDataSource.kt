package com.example.data

import android.util.Log
import com.example.BuildConfig
import com.example.model.FeedPost
import com.example.model.PublicProfile
import com.example.model.VideoPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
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
            val rawAuthorPhoto = obj.optString("authorPhoto").takeIf { it.isNotBlank() }
            val authorPhoto = rawAuthorPhoto?.let { if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else publicUrl(it) }
            val createdAt = runCatching { Timestamp(Date.from(Instant.parse(obj.optString("createdAt")))) }.getOrNull()
            add(
                FeedPost(
                    id = id,
                    postId = id,
                    userId = obj.optString("userId"),
                    authorId = obj.optString("authorId", obj.optString("userId")),
                    authorName = obj.optString("authorName"),
                    authorPhoto = authorPhoto,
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
                    isTestAccount = obj.optBoolean("isTestAccount", false),
                    testCommunityId = obj.optString("testCommunityId"),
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
            val rawAuthorPhoto = obj.optString("authorPhoto").takeIf { it.isNotBlank() }
            val authorPhoto = rawAuthorPhoto?.let { if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else publicUrl(it) }
            val createdAt = runCatching { Timestamp(Date.from(Instant.parse(obj.optString("createdAt")))) }.getOrNull()
            add(
                VideoPost(
                    id = id,
                    userId = obj.optString("userId"),
                    authorName = obj.optString("authorName"),
                    authorPhoto = authorPhoto,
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

internal fun shouldUseD1FeedOffload(debugBuild: Boolean, workerUrlConfigured: Boolean): Boolean =
    debugBuild && workerUrlConfigured

object FeedAndDiscoveryConfig {
    /**
     * First migration stage: use authenticated D1 feed/reel reads only in debug builds.
     * Release builds remain on Firestore until the feed is validated in the installed app.
     * A missing Worker URL also keeps the D1 path disabled.
     */
    var useCloudflareFeedOffload: Boolean = shouldUseD1FeedOffload(
        debugBuild = BuildConfig.DEBUG,
        workerUrlConfigured = KindredMediaConfig.isConfiguredWorkerUrl()
    )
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
    private val d1ApiClient: KindredMediaApiClient = KindredMediaApiClient()
) : FeedAndDiscoveryDataSource {
    private val TAG = "CloudflareWorkerFeed"

    override suspend fun fetchFeedPosts(viewerUid: String): Result<List<FeedPost>> {
        if (!FeedAndDiscoveryConfig.useCloudflareFeedOffload) return fallbackSource.fetchFeedPosts(viewerUid)
        return try {
            val result = d1ApiClient.fetchD1Posts(limit = 30)
            result.fold(
                onSuccess = { payload ->
                    val posts = parseD1FeedPostsPayload(payload, viewerUid, KindredMediaConfig.defaultBaseUrl())
                    Log.i(TAG, "D1 feed read succeeded: ${posts.size} posts")
                    if (posts.isNotEmpty()) {
                        socialRepo?.submitExternalRefreshedFeedPosts(posts)
                        Result.success(posts)
                    } else {
                        // An empty D1 page is a valid result, not a signal to download the
                        // same feed from Firestore. This avoids duplicate full-feed reads
                        // after the D1 import is verified and the offload flag is enabled.
                        Result.success(emptyList())
                    }
                },
                onFailure = {
                    Log.w(TAG, "Authenticated D1 feed fetch failed; falling back to Firestore", it)
                    fallbackSource.fetchFeedPosts(viewerUid)
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Authenticated D1 feed exception; falling back to Firestore", e)
            fallbackSource.fetchFeedPosts(viewerUid)
        }
    }

    override suspend fun fetchVideoFeed(viewerUid: String): Result<List<VideoPost>> {
        if (!FeedAndDiscoveryConfig.useCloudflareFeedOffload) return fallbackSource.fetchVideoFeed(viewerUid)
        return try {
            val result = d1ApiClient.fetchD1Reels(limit = 30)
            result.fold(
                onSuccess = { payload ->
                    val reels = parseD1ReelsPayload(payload, viewerUid, KindredMediaConfig.defaultBaseUrl())
                    Log.i(TAG, "D1 reels read succeeded: ${reels.size} reels")
                    if (reels.isNotEmpty()) {
                        socialRepo?.submitExternalRefreshedVideoFeed(reels)
                        Result.success(reels)
                    } else {
                        // An empty D1 page is authoritative once feed offload is enabled.
                        // Do not turn an empty result into another Firestore collection read.
                        Result.success(emptyList())
                    }
                },
                onFailure = {
                    Log.w(TAG, "Authenticated D1 reels fetch failed; falling back to Firestore", it)
                    fallbackSource.fetchVideoFeed(viewerUid)
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Authenticated D1 reels exception; falling back to Firestore", e)
            fallbackSource.fetchVideoFeed(viewerUid)
        }
    }

    override suspend fun fetchDiscoverableProfiles(userId: String): Result<List<PublicProfile>> {
        // D1 discovery has not been implemented yet. Never use the legacy public snapshot.
        return fallbackSource.fetchDiscoverableProfiles(userId)
    }


}

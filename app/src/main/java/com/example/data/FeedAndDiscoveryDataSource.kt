package com.example.data

import com.example.model.FeedPost
import com.example.model.PublicProfile
import com.example.model.VideoPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Unified Data Source for Feed Posts, Video Reels, and Discovery Profiles backed by Cloudflare D1
 * through the `kindred-media-api` Worker (`/api/v1/posts`, `/api/v1/reels`, `/api/v1/discovery`).
 * Zero Firestore fallback is used for migrated reads/writes.
 */
object FeedAndDiscoveryConfig {
    val cloudflareWorkerBaseUrl: String
        get() = KindredMediaConfig.defaultBaseUrl()
}

interface FeedAndDiscoveryDataSource {
    suspend fun fetchFeedPosts(limit: Int = 25, offset: Int = 0): Result<List<FeedPost>>
    suspend fun fetchVideoReels(limit: Int = 25, offset: Int = 0): Result<List<VideoPost>>
    suspend fun fetchDiscoveryProfiles(limit: Int = 40, geohashCell: String? = null): Result<List<PublicProfile>>
}

class CloudflareD1FeedAndDiscoverySource(
    private val api: KindredD1ApiClient
) : FeedAndDiscoveryDataSource {

    override suspend fun fetchFeedPosts(limit: Int, offset: Int): Result<List<FeedPost>> = withContext(Dispatchers.IO) {
        try {
            api.getFeedPosts(limit = limit, offset = offset).map { it.first }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun fetchVideoReels(limit: Int, offset: Int): Result<List<VideoPost>> = withContext(Dispatchers.IO) {
        try {
            api.getReels(limit = limit, offset = offset).map { it.first }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun fetchDiscoveryProfiles(limit: Int, geohashCell: String?): Result<List<PublicProfile>> =
        withContext(Dispatchers.IO) {
            try {
                api.getDiscovery(limit = limit, geohashCell = geohashCell).map { it.first }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}

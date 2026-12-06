package com.example.data

import com.example.model.AdminActivityLogRecord
import com.example.model.BlockRecord
import com.example.model.CallAudioChunk
import com.example.model.CallSession
import com.example.model.CallVideoFrame
import com.example.model.ChatMessage
import com.example.model.CoinTransactionRecord
import com.example.model.CoinWalletRecord
import com.example.model.FavoriteRecord
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.FollowRecord
import com.example.model.FriendRequestRecord
import com.example.model.FriendshipRecord
import com.example.model.GiftRecord
import com.example.model.MatchRecord
import com.example.model.ModerationNoticeRecord
import com.example.model.PrivateUser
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
import com.example.model.TypingStatus
import com.example.model.UserPresence
import com.example.model.VideoPost
import com.example.model.VisibilityLevel
import com.example.util.GeoHashUtils
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Date

class D1ApiException(
    val httpStatus: Int,
    val errorCode: String,
    override val message: String
) : IOException(message)

/**
 * Authenticated OkHttp client for all Cloudflare D1 endpoints hosted on `kindred-media-api` (`/api/v1/...`).
 * Always attaches a verified Firebase ID Token and never silently falls back to Firestore.
 */
class KindredD1ApiClient(
    private val baseUrlProvider: () -> String = { KindredMediaConfig.defaultBaseUrl() },
    private val idTokenProvider: suspend (forceRefresh: Boolean) -> String? = { forceRefresh ->
        runCatching { FirebaseAuth.getInstance().currentUser?.getIdToken(forceRefresh)?.await()?.token }.getOrNull()
    },
    private val httpClient: OkHttpClient = KindredMediaApiClient.defaultOkHttpClient(),
    private val currentUidProvider: () -> String? = {
        runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
    }
) {
    private fun encodeParam(value: String): String = URLEncoder.encode(value, "UTF-8")

    private suspend fun executeJson(
        method: String,
        path: String,
        body: JSONObject? = null
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val baseUrl = baseUrlProvider().trim().trimEnd('/')
        if (!KindredMediaConfig.isConfiguredWorkerUrl(baseUrl)) {
            return@withContext Result.failure(
                D1ApiException(503, "WORKER_UNCONFIGURED", "Cloudflare Worker base URL is not configured.")
            )
        }
        val endpoint = KindredMediaConfig.buildEndpoint(baseUrl, path)
        try {
            var forceRefresh = false
            var lastErr: Exception? = null
            for (attempt in 1..2) {
                val token = idTokenProvider(forceRefresh)?.trim().orEmpty()
                forceRefresh = false
                if (token.isBlank()) {
                    return@withContext Result.failure(
                        D1ApiException(401, "AUTH_REQUIRED", "Firebase Authentication session expired. Please sign in.")
                    )
                }

                val builder = Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")

                val reqBody = body?.toString()?.toRequestBody(JSON_MEDIA_TYPE)
                when (method.uppercase()) {
                    "GET" -> builder.get()
                    "POST" -> builder.post(reqBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
                    "PUT" -> builder.put(reqBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
                    "PATCH" -> builder.patch(reqBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
                    "DELETE" -> if (reqBody != null) builder.delete(reqBody) else builder.delete()
                    else -> builder.method(method.uppercase(), reqBody)
                }

                httpClient.newCall(builder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val parsed = runCatching { JSONObject(raw) }.getOrNull()
                            ?: throw D1ApiException(resp.code, "INVALID_JSON", "Invalid JSON returned by Cloudflare D1 API.")
                        return@withContext Result.success(parsed)
                    }
                    if (resp.code == 401 && attempt == 1) {
                        forceRefresh = true
                        return@use
                    }
                    val errObj = runCatching { JSONObject(raw) }.getOrNull()
                    val code = errObj?.optString("error")?.takeIf { it.isNotBlank() } ?: "HTTP_${resp.code}"
                    val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
                        ?: "D1 request failed (HTTP ${resp.code})"
                    val ex = D1ApiException(resp.code, code, msg)
                    lastErr = ex
                    return@withContext Result.failure(ex)
                }
            }
            Result.failure(lastErr ?: IOException("D1 API call failed."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // --- 1. Profiles & Preferences ---

    suspend fun getMyProfileAndPreferences(): Result<Pair<PublicProfile?, PrivateUser?>> =
        executeJson("GET", "/api/v1/profile/me").map { json ->
            val profileObj = json.optJSONObject("profile")
            val prefObj = json.optJSONObject("preferences")
            val profile = profileObj?.let(::parsePublicProfile)
            val uid = prefObj?.optString("userId")?.takeIf { it.isNotBlank() } ?: profile?.userId.orEmpty()
            val privateUser = if (prefObj != null || profile != null) {
                val latRaw = prefObj?.optDouble("latitude", Double.NaN) ?: Double.NaN
                val lngRaw = prefObj?.optDouble("longitude", Double.NaN) ?: Double.NaN
                PrivateUser(
                    id = uid,
                    userId = uid,
                    email = prefObj?.optString("email")?.takeIf { it.isNotBlank() },
                    interestedIn = profileObj?.optString("interestedIn")?.takeIf { it.isNotBlank() } ?: "Everyone",
                    minAgePref = prefObj?.optInt("minAge", 18)?.toLong() ?: 18L,
                    maxAgePref = prefObj?.optInt("maxAge", 55)?.toLong() ?: 55L,
                    maxDistanceKm = prefObj?.optInt("maxDistanceKm", 50)?.toLong() ?: 50L,
                    hideOnlineStatus = profile?.hideOnlineStatus ?: false,
                    exactLatitude = latRaw.takeIf { !it.isNaN() && it != 0.0 },
                    exactLongitude = lngRaw.takeIf { !it.isNaN() && it != 0.0 },
                    createdAt = profile?.createdAt,
                    updatedAt = msToTimestamp(prefObj?.optLong("updatedAtMs", 0L) ?: 0L),
                    isTestAccount = profile?.isTestAccount ?: false,
                    testCommunityId = profile?.testCommunityId?.takeIf { it.isNotBlank() }
                )
            } else {
                null
            }
            profile to privateUser
        }

    suspend fun upsertMyProfile(payload: JSONObject): Result<PublicProfile?> =
        executeJson("PUT", "/api/v1/profile/me", payload).map { json ->
            json.optJSONObject("profile")?.let(::parsePublicProfile)
        }

    suspend fun checkUsernameAvailable(username: String): Result<Boolean> =
        executeJson("GET", "/api/v1/usernames/check?username=${encodeParam(username)}").map {
            it.optBoolean("available", false)
        }

    suspend fun getPublicProfile(uid: String): Result<PublicProfile> =
        executeJson("GET", "/api/v1/profiles/${encodeParam(uid)}").map { json ->
            parsePublicProfile(json.optJSONObject("profile") ?: JSONObject())
        }

    suspend fun listProfiles(query: String = "", limit: Int = 60, offset: Int = 0): Result<List<PublicProfile>> {
        val qPart = if (query.isNotBlank()) "&q=${encodeParam(query)}" else ""
        return executeJson("GET", "/api/v1/profiles?limit=$limit&offset=$offset$qPart").map { json ->
            parseArray(json.optJSONArray("profiles"), ::parsePublicProfile)
        }
    }

    suspend fun getDiscovery(limit: Int = 50, geohashCell: String? = null): Result<Pair<List<PublicProfile>, List<SwipeRecord>>> {
        val cellPart = if (!geohashCell.isNullOrBlank()) "&geohashCell=${encodeParam(geohashCell)}" else ""
        val currentUid = currentUidProvider().orEmpty()
        return executeJson("GET", "/api/v1/discovery?limit=$limit$cellPart").map { json ->
            val profiles = parseArray(json.optJSONArray("profiles"), ::parsePublicProfile)
            val swipes = parseArray(json.optJSONArray("swipes")) { obj ->
                val toUid = obj.optString("toUid")
                SwipeRecord(
                    id = if (currentUid.isNotBlank()) "${currentUid}_$toUid" else toUid,
                    fromUserId = currentUid,
                    toUserId = toUid,
                    direction = if (obj.optBoolean("superLike")) "SUPER" else if (obj.optBoolean("liked")) "LIKE" else "PASS",
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
            profiles to swipes
        }
    }

    suspend fun getIncomingSwipes(limit: Int = 100): Result<List<SwipeRecord>> =
        executeJson("GET", "/api/v1/swipes/incoming?limit=$limit").map { json ->
            parseArray(json.optJSONArray("swipes")) { obj ->
                SwipeRecord(
                    id = obj.optString("id"),
                    fromUserId = obj.optString("fromUid"),
                    toUserId = obj.optString("toUid"),
                    direction = if (obj.optBoolean("superLike")) "SUPER" else if (obj.optBoolean("liked")) "LIKE" else "PASS",
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun recordSwipe(targetUid: String, liked: Boolean, superLike: Boolean = false): Result<Pair<Boolean, String?>> {
        val body = JSONObject()
            .put("targetUid", targetUid)
            .put("liked", liked)
            .put("superLike", superLike)
        return executeJson("POST", "/api/v1/discovery/swipe", body).map { json ->
            val matched = json.optBoolean("matched", false)
            val matchId = json.optString("matchId").takeIf { it.isNotBlank() && it != "null" }
            matched to matchId
        }
    }

    suspend fun deleteSwipe(targetUid: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/discovery/swipe/${encodeParam(targetUid)}").map { }

    // --- 2, 3, 4. Social Graph: Follows, Friends, Blocks, Favorites, Likes, Views ---

    suspend fun getFollows(scope: String = "all"): Result<List<FollowRecord>> =
        executeJson("GET", "/api/v1/follows?scope=${encodeParam(scope)}").map { json ->
            parseArray(json.optJSONArray("follows")) { obj ->
                FollowRecord(
                    id = obj.optString("id"),
                    followerUid = obj.optString("followerUid"),
                    followingUid = obj.optString("followingUid"),
                    followerName = obj.optString("followerName"),
                    followerPhoto = obj.optString("followerPhoto").takeIf { it.isNotBlank() },
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun followUser(targetUid: String): Result<Unit> =
        executeJson("POST", "/api/v1/follows", JSONObject().put("targetUid", targetUid)).map { }

    suspend fun unfollowOrRemoveFollower(targetUid: String, mode: String = "unfollow"): Result<Unit> =
        executeJson("DELETE", "/api/v1/follows/${encodeParam(targetUid)}?mode=${encodeParam(mode)}").map { }

    suspend fun getFriendRequests(): Result<List<FriendRequestRecord>> =
        executeJson("GET", "/api/v1/friend-requests").map { json ->
            parseArray(json.optJSONArray("requests")) { obj ->
                FriendRequestRecord(
                    id = obj.optString("id"),
                    fromUid = obj.optString("fromUid"),
                    toUid = obj.optString("toUid"),
                    status = obj.optString("status", "PENDING"),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L)),
                    updatedAt = msToTimestamp(obj.optLong("updatedAtMs", 0L))
                )
            }
        }

    suspend fun sendFriendRequest(toUid: String): Result<Unit> =
        executeJson("POST", "/api/v1/friend-requests", JSONObject().put("toUid", toUid)).map { }

    suspend fun respondFriendRequest(requestId: String, accept: Boolean): Result<Unit> {
        val action = if (accept) "accept" else "decline"
        return executeJson("POST", "/api/v1/friend-requests/${encodeParam(requestId)}/$action", JSONObject()).map { }
    }

    suspend fun getFriendships(): Result<List<FriendshipRecord>> =
        executeJson("GET", "/api/v1/friends").map { json ->
            parseArray(json.optJSONArray("friendships")) { obj ->
                FriendshipRecord(
                    id = obj.optString("id"),
                    participantUids = jsonArrayToStrings(obj.optJSONArray("participantUids")),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun removeFriend(targetUid: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/friends/${encodeParam(targetUid)}").map { }

    suspend fun getBlocks(): Result<List<BlockRecord>> =
        executeJson("GET", "/api/v1/blocks").map { json ->
            parseArray(json.optJSONArray("blocks")) { obj ->
                BlockRecord(
                    id = obj.optString("id"),
                    blockerUid = obj.optString("blockerUid"),
                    blockedUid = obj.optString("blockedUid"),
                    reason = obj.optString("blockedDisplayName").takeIf { it.isNotBlank() },
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun blockUser(blockedUid: String, displayName: String = ""): Result<Unit> =
        executeJson(
            "POST",
            "/api/v1/blocks",
            JSONObject().put("blockedUid", blockedUid).put("blockedDisplayName", displayName)
        ).map { }

    suspend fun unblockUser(blockedUid: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/blocks/${encodeParam(blockedUid)}").map { }

    suspend fun getFavorites(): Result<List<FavoriteRecord>> =
        executeJson("GET", "/api/v1/favorites").map { json ->
            parseArray(json.optJSONArray("favorites")) { obj ->
                FavoriteRecord(
                    id = obj.optString("id"),
                    userId = obj.optString("ownerUid"),
                    targetUid = obj.optString("targetUid"),
                    displayName = obj.optString("targetDisplayName"),
                    photoDataUrl = obj.optString("targetPhotoUrl").takeIf { it.isNotBlank() },
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun toggleFavorite(targetUid: String, displayName: String, photoUrl: String?): Result<Boolean> =
        executeJson(
            "POST",
            "/api/v1/favorites",
            JSONObject()
                .put("targetUid", targetUid)
                .put("targetDisplayName", displayName)
                .put("targetPhotoUrl", photoUrl.orEmpty())
        ).map { it.optBoolean("favorited", false) }

    suspend fun getProfileLikes(): Result<List<ProfileLikeRecord>> =
        executeJson("GET", "/api/v1/profile-likes").map { json ->
            parseArray(json.optJSONArray("likes")) { obj ->
                ProfileLikeRecord(
                    id = obj.optString("id"),
                    fromUid = obj.optString("fromUid"),
                    toUid = obj.optString("toUid"),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun toggleProfileLike(targetUid: String): Result<Boolean> =
        executeJson("POST", "/api/v1/profile-likes", JSONObject().put("targetUid", targetUid)).map {
            it.optBoolean("liked", false)
        }

    suspend fun getProfileViews(): Result<List<ProfileViewRecord>> =
        executeJson("GET", "/api/v1/profile-views").map { json ->
            parseArray(json.optJSONArray("views")) { obj ->
                ProfileViewRecord(
                    id = obj.optString("id"),
                    viewerUid = obj.optString("viewerUid"),
                    targetUid = obj.optString("viewedUid"),
                    viewedAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun recordProfileView(viewedUid: String): Result<Unit> =
        executeJson("POST", "/api/v1/profile-views", JSONObject().put("viewedUid", viewedUid)).map { }

    // --- 6, 7, 8, 9. Posts, Reels, Profile Videos, Likes, Saves, Comments ---

    suspend fun getFeedPosts(limit: Int = 25, offset: Int = 0, userId: String? = null, savedOnly: Boolean = false): Result<Pair<List<FeedPost>, Boolean>> {
        val userParam = if (!userId.isNullOrBlank()) "&userId=${encodeParam(userId)}" else ""
        val savedParam = if (savedOnly) "&savedOnly=true" else ""
        return executeJson("GET", "/api/v1/posts?limit=$limit&offset=$offset$userParam$savedParam").map { json ->
            val list = parseArray(json.optJSONArray("posts"), ::parseFeedPost)
            list to json.optBoolean("hasMore", false)
        }
    }

    suspend fun createFeedPost(payload: JSONObject): Result<FeedPost?> =
        executeJson("POST", "/api/v1/posts", payload).map { json ->
            json.optJSONObject("post")?.let(::parseFeedPost)
        }

    suspend fun deleteFeedPost(postId: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/posts/${encodeParam(postId)}").map { }

    suspend fun toggleFeedPostLike(postId: String): Result<Boolean> =
        executeJson("POST", "/api/v1/posts/${encodeParam(postId)}/like", JSONObject()).map {
            it.optBoolean("liked", false)
        }

    suspend fun toggleFeedPostSave(postId: String): Result<Boolean> =
        executeJson("POST", "/api/v1/posts/${encodeParam(postId)}/save", JSONObject()).map {
            it.optBoolean("saved", false)
        }

    suspend fun getFeedPostComments(postId: String): Result<List<FeedComment>> =
        executeJson("GET", "/api/v1/posts/${encodeParam(postId)}/comments").map { json ->
            parseArray(json.optJSONArray("comments")) { parseComment(it, postId) }
        }

    suspend fun addFeedPostComment(postId: String, payload: JSONObject): Result<FeedComment?> =
        executeJson("POST", "/api/v1/posts/${encodeParam(postId)}/comments", payload).map { json ->
            json.optJSONObject("comment")?.let { parseComment(it, postId) }
        }

    suspend fun deleteFeedPostComment(postId: String, commentId: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/posts/${encodeParam(postId)}/comments/${encodeParam(commentId)}").map { }

    suspend fun getReels(limit: Int = 25, offset: Int = 0, userId: String? = null, savedOnly: Boolean = false): Result<Pair<List<VideoPost>, Boolean>> {
        val userParam = if (!userId.isNullOrBlank()) "&userId=${encodeParam(userId)}" else ""
        val savedParam = if (savedOnly) "&savedOnly=true" else ""
        return executeJson("GET", "/api/v1/reels?limit=$limit&offset=$offset$userParam$savedParam").map { json ->
            val list = parseArray(json.optJSONArray("reels"), ::parseVideoPost)
            list to json.optBoolean("hasMore", false)
        }
    }

    suspend fun createReel(payload: JSONObject): Result<VideoPost?> =
        executeJson("POST", "/api/v1/reels", payload).map { json ->
            json.optJSONObject("reel")?.let(::parseVideoPost)
        }

    suspend fun deleteReel(reelId: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/reels/${encodeParam(reelId)}").map { }

    suspend fun toggleReelLike(reelId: String): Result<Boolean> =
        executeJson("POST", "/api/v1/reels/${encodeParam(reelId)}/like", JSONObject()).map {
            it.optBoolean("liked", false)
        }

    suspend fun toggleReelSave(reelId: String): Result<Boolean> =
        executeJson("POST", "/api/v1/reels/${encodeParam(reelId)}/save", JSONObject()).map {
            it.optBoolean("saved", false)
        }

    suspend fun getReelComments(reelId: String): Result<List<FeedComment>> =
        executeJson("GET", "/api/v1/reels/${encodeParam(reelId)}/comments").map { json ->
            parseArray(json.optJSONArray("comments")) { parseComment(it, reelId) }
        }

    suspend fun addReelComment(reelId: String, payload: JSONObject): Result<FeedComment?> =
        executeJson("POST", "/api/v1/reels/${encodeParam(reelId)}/comments", payload).map { json ->
            json.optJSONObject("comment")?.let { parseComment(it, reelId) }
        }

    suspend fun deleteReelComment(reelId: String, commentId: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/reels/${encodeParam(reelId)}/comments/${encodeParam(commentId)}").map { }

    suspend fun toggleCommentLike(commentId: String): Result<Boolean> =
        executeJson("POST", "/api/v1/comments/${encodeParam(commentId)}/like", JSONObject()).map {
            it.optBoolean("liked", false)
        }

    suspend fun getProfileVideos(userId: String): Result<List<ProfileVideoItem>> =
        executeJson("GET", "/api/v1/profile-videos?userId=${encodeParam(userId)}").map { json ->
            parseArray(json.optJSONArray("videos")) { obj ->
                ProfileVideoItem(
                    id = obj.optString("id"),
                    userId = obj.optString("userId"),
                    caption = obj.optString("caption"),
                    mediaDataUrl = obj.optString("mediaDataUrl").takeIf { it.isNotBlank() },
                    mediaStoragePath = obj.optString("mediaStoragePath").takeIf { it.isNotBlank() },
                    thumbnailDataUrl = obj.optString("thumbnailDataUrl").takeIf { it.isNotBlank() },
                    mediaDurationSec = (obj.optLong("durationMs", 0L) / 1000L),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun createProfileVideo(payload: JSONObject): Result<String> =
        executeJson("POST", "/api/v1/profile-videos", payload).map { it.optString("id") }

    suspend fun deleteProfileVideo(videoId: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/profile-videos/${encodeParam(videoId)}").map { }

    // --- 10, 11, 12, 13. Stories & Highlights ---

    suspend fun getStories(): Result<List<StoryItem>> =
        executeJson("GET", "/api/v1/stories").map { json ->
            parseArray(json.optJSONArray("stories"), ::parseStoryItem)
        }

    suspend fun getStoriesArchive(userId: String): Result<List<StoryItem>> =
        executeJson("GET", "/api/v1/stories/archive/${encodeParam(userId)}").map { json ->
            parseArray(json.optJSONArray("stories"), ::parseStoryItem)
        }

    suspend fun createStory(payload: JSONObject): Result<StoryItem?> =
        executeJson("POST", "/api/v1/stories", payload).map { json ->
            json.optJSONObject("story")?.let(::parseStoryItem)
        }

    suspend fun deleteStory(storyId: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/stories/${encodeParam(storyId)}").map { }

    suspend fun markStoryViewed(storyId: String): Result<Unit> =
        executeJson("POST", "/api/v1/stories/${encodeParam(storyId)}/view", JSONObject()).map { }

    suspend fun toggleStoryLike(storyId: String): Result<Boolean> =
        executeJson("POST", "/api/v1/stories/${encodeParam(storyId)}/like", JSONObject()).map {
            it.optBoolean("liked", false)
        }

    suspend fun getStoryComments(storyId: String): Result<List<StoryCommentRecord>> =
        executeJson("GET", "/api/v1/stories/${encodeParam(storyId)}/comments").map { json ->
            parseArray(json.optJSONArray("comments")) { obj ->
                StoryCommentRecord(
                    id = obj.optString("id"),
                    storyId = obj.optString("storyId", storyId),
                    userId = obj.optString("userId"),
                    authorName = obj.optString("authorName"),
                    authorPhotoUrl = obj.optString("authorPhotoUrl").takeIf { it.isNotBlank() },
                    text = obj.optString("text"),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun addStoryComment(storyId: String, text: String): Result<StoryCommentRecord?> =
        executeJson("POST", "/api/v1/stories/${encodeParam(storyId)}/comments", JSONObject().put("text", text)).map { json ->
            json.optJSONObject("comment")?.let { obj ->
                StoryCommentRecord(
                    id = obj.optString("id"),
                    storyId = obj.optString("storyId", storyId),
                    userId = obj.optString("userId"),
                    authorName = obj.optString("authorName"),
                    authorPhotoUrl = obj.optString("authorPhotoUrl").takeIf { it.isNotBlank() },
                    text = obj.optString("text"),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun purgeExpiredStories(): Result<Int> =
        executeJson("POST", "/api/v1/stories/purge-expired", JSONObject()).map {
            it.optInt("purgedCount", 0)
        }

    suspend fun getHighlights(userId: String): Result<List<StoryHighlight>> =
        executeJson("GET", "/api/v1/highlights/${encodeParam(userId)}").map { json ->
            parseArray(json.optJSONArray("highlights")) { obj ->
                StoryHighlight(
                    id = obj.optString("id"),
                    userId = obj.optString("userId"),
                    title = obj.optString("title", "Highlight"),
                    coverUrl = obj.optString("coverUrl"),
                    coverStoragePath = obj.optString("coverStoragePath").takeIf { it.isNotBlank() },
                    storyItems = parseArray(obj.optJSONArray("items"), ::parseStoryItem),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun createHighlight(payload: JSONObject): Result<StoryHighlight?> =
        executeJson("POST", "/api/v1/highlights", payload).map { json ->
            json.optJSONObject("highlight")?.let { obj ->
                StoryHighlight(
                    id = obj.optString("id"),
                    userId = obj.optString("userId"),
                    title = obj.optString("title", "Highlight"),
                    coverUrl = obj.optString("coverUrl"),
                    coverStoragePath = obj.optString("coverStoragePath").takeIf { it.isNotBlank() },
                    storyItems = parseArray(obj.optJSONArray("items"), ::parseStoryItem),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun deleteHighlight(highlightId: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/highlights/${encodeParam(highlightId)}").map { }

    // --- 14, 15, 16, 17, 18. Messaging, Read Receipts, Typing, Presence, Calls ---

    suspend fun getConversations(): Result<List<MatchRecord>> =
        executeJson("GET", "/api/v1/conversations").map { json ->
            parseArray(json.optJSONArray("conversations"), ::parseMatchRecord)
        }

    suspend fun ensureDirectConversation(partnerUid: String, partnerName: String = ""): Result<MatchRecord> =
        executeJson(
            "POST",
            "/api/v1/conversations/direct",
            JSONObject().put("partnerUid", partnerUid).put("partnerName", partnerName)
        ).map { json ->
            parseMatchRecord(json.optJSONObject("conversation") ?: JSONObject())
        }

    suspend fun createGroupConversation(title: String, memberUids: List<String>, avatarUrl: String? = null): Result<MatchRecord> =
        executeJson(
            "POST",
            "/api/v1/conversations/group",
            JSONObject()
                .put("title", title)
                .put("memberUids", JSONArray(memberUids))
                .put("avatarUrl", avatarUrl.orEmpty())
        ).map { json ->
            parseMatchRecord(json.optJSONObject("conversation") ?: JSONObject())
        }

    suspend fun deleteConversation(matchId: String): Result<Unit> =
        executeJson("DELETE", "/api/v1/conversations/${encodeParam(matchId)}").map { }

    suspend fun setDisappearingTimer(matchId: String, ttlSeconds: Long): Result<Unit> =
        executeJson(
            "PUT",
            "/api/v1/conversations/${encodeParam(matchId)}/disappearing",
            JSONObject().put("disappearingTtlSeconds", ttlSeconds)
        ).map { }

    data class MessagePage(
        val messages: List<ChatMessage>,
        val hasMore: Boolean,
        val nextBeforeMs: Long?
    )

    suspend fun getMessages(matchId: String, limit: Int = 40, beforeMs: Long? = null): Result<MessagePage> {
        val cursor = if (beforeMs != null && beforeMs > 0L) "&beforeMs=$beforeMs" else ""
        return executeJson("GET", "/api/v1/conversations/${encodeParam(matchId)}/messages?limit=$limit$cursor").map { json ->
            MessagePage(
                messages = parseArray(json.optJSONArray("messages"), ::parseChatMessage),
                hasMore = json.optBoolean("hasMore", false),
                nextBeforeMs = if (json.has("nextBeforeMs") && !json.isNull("nextBeforeMs")) json.optLong("nextBeforeMs") else null
            )
        }
    }

    suspend fun sendMessage(matchId: String, payload: JSONObject): Result<ChatMessage> =
        executeJson("POST", "/api/v1/conversations/${encodeParam(matchId)}/messages", payload).map { json ->
            parseChatMessage(json.optJSONObject("message") ?: JSONObject())
        }

    suspend fun markConversationRead(matchId: String): Result<Unit> =
        executeJson("POST", "/api/v1/conversations/${encodeParam(matchId)}/read", JSONObject()).map { }

    suspend fun markViewOnceOpened(matchId: String, messageId: String, lingerSeconds: Int = 5): Result<Unit> =
        executeJson(
            "POST",
            "/api/v1/conversations/${encodeParam(matchId)}/messages/${encodeParam(messageId)}/view-once",
            JSONObject().put("lingerSeconds", lingerSeconds)
        ).map { }

    suspend fun unsendMessage(matchId: String, messageId: String): Result<Unit> =
        executeJson("POST", "/api/v1/conversations/${encodeParam(matchId)}/messages/${encodeParam(messageId)}/unsend", JSONObject()).map { }

    suspend fun deleteMessage(matchId: String, messageId: String, forEveryone: Boolean): Result<Unit> {
        val mode = if (forEveryone) "everyone" else "for_me"
        return executeJson("DELETE", "/api/v1/conversations/${encodeParam(matchId)}/messages/${encodeParam(messageId)}?mode=$mode").map { }
    }

    suspend fun searchMessages(query: String, limit: Int = 40): Result<List<ChatMessage>> =
        executeJson("GET", "/api/v1/messages/search?q=${encodeParam(query)}&limit=$limit").map { json ->
            parseArray(json.optJSONArray("messages"), ::parseChatMessage)
        }

    suspend fun setTypingStatus(matchId: String, isTyping: Boolean): Result<Unit> =
        executeJson(
            "PUT",
            "/api/v1/conversations/${encodeParam(matchId)}/typing",
            JSONObject().put("isTyping", isTyping)
        ).map { }

    suspend fun getTypingStatus(matchId: String, partnerUid: String): Result<TypingStatus?> =
        executeJson("GET", "/api/v1/conversations/${encodeParam(matchId)}/typing/${encodeParam(partnerUid)}").map { json ->
            val arr = json.optJSONArray("typing")
            val first = arr?.optJSONObject(0) ?: return@map null
            TypingStatus(
                id = first.optString("userId"),
                matchId = matchId,
                userId = first.optString("userId"),
                isTyping = first.optBoolean("isTyping", false),
                updatedAt = msToTimestamp(first.optLong("updatedAtMs", 0L))
            )
        }

    suspend fun updatePresence(online: Boolean, hideOnlineStatus: Boolean = false): Result<Unit> =
        executeJson(
            "PUT",
            "/api/v1/presence",
            JSONObject().put("online", online).put("hideOnlineStatus", hideOnlineStatus)
        ).map { }

    suspend fun getAllPresence(): Result<List<UserPresence>> =
        executeJson("GET", "/api/v1/presence").map { json ->
            parseArray(json.optJSONArray("presence")) { obj ->
                UserPresence(
                    id = obj.optString("userId"),
                    userId = obj.optString("userId"),
                    online = obj.optBoolean("online", false),
                    hideOnlineStatus = obj.optBoolean("hideOnlineStatus", false),
                    lastSeenAt = msToTimestamp(obj.optLong("lastSeenMs", 0L)),
                    updatedAt = msToTimestamp(obj.optLong("lastSeenMs", 0L))
                )
            }
        }

    suspend fun getActiveCalls(): Result<List<CallSession>> =
        executeJson("GET", "/api/v1/calls/active").map { json ->
            parseArray(json.optJSONArray("calls"), ::parseCallSession)
        }

    suspend fun getCallsForConversation(matchId: String): Result<List<CallSession>> =
        executeJson("GET", "/api/v1/conversations/${encodeParam(matchId)}/calls").map { json ->
            parseArray(json.optJSONArray("calls"), ::parseCallSession)
        }

    suspend fun startCall(matchId: String, payload: JSONObject): Result<CallSession> =
        executeJson("POST", "/api/v1/conversations/${encodeParam(matchId)}/calls", payload).map { json ->
            parseCallSession(json.optJSONObject("call") ?: JSONObject())
        }

    suspend fun updateCall(matchId: String, callId: String, payload: JSONObject): Result<CallSession> =
        executeJson("PATCH", "/api/v1/conversations/${encodeParam(matchId)}/calls/${encodeParam(callId)}", payload).map { json ->
            parseCallSession(json.optJSONObject("call") ?: JSONObject())
        }

    suspend fun getCallAudioChunks(matchId: String, callId: String, afterSeq: Long = -1L): Result<List<CallAudioChunk>> =
        executeJson(
            "GET",
            "/api/v1/conversations/${encodeParam(matchId)}/calls/${encodeParam(callId)}/chunks?kind=AUDIO&afterSeq=$afterSeq"
        ).map { json ->
            parseArray(json.optJSONArray("chunks")) { obj ->
                CallAudioChunk(
                    id = obj.optString("id"),
                    matchId = obj.optString("matchId", matchId),
                    callId = obj.optString("callId", callId),
                    senderUid = obj.optString("senderUid"),
                    seq = obj.optLong("sequence", 0L),
                    sampleRateHz = obj.optLong("sampleRateHz", 8000L),
                    audioBase64 = obj.optString("payloadData"),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun sendCallAudioChunk(
        matchId: String,
        callId: String,
        seq: Long,
        sampleRateHz: Int,
        audioBase64: String
    ): Result<Unit> =
        executeJson(
            "POST",
            "/api/v1/conversations/${encodeParam(matchId)}/calls/${encodeParam(callId)}/chunks",
            JSONObject()
                .put("chunkKind", "AUDIO")
                .put("sequence", seq)
                .put("sampleRateHz", sampleRateHz)
                .put("payloadData", audioBase64)
        ).map { }

    suspend fun getCallVideoFrames(matchId: String, callId: String, afterSeq: Long = -1L): Result<List<CallVideoFrame>> =
        executeJson(
            "GET",
            "/api/v1/conversations/${encodeParam(matchId)}/calls/${encodeParam(callId)}/chunks?kind=VIDEO_FRAME&afterSeq=$afterSeq"
        ).map { json ->
            parseArray(json.optJSONArray("chunks")) { obj ->
                CallVideoFrame(
                    id = obj.optString("id"),
                    matchId = obj.optString("matchId", matchId),
                    callId = obj.optString("callId", callId),
                    senderUid = obj.optString("senderUid"),
                    seq = obj.optLong("sequence", 0L),
                    frameBase64 = obj.optString("payloadData"),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun sendCallVideoFrame(
        matchId: String,
        callId: String,
        seq: Long,
        frameBase64: String
    ): Result<Unit> =
        executeJson(
            "POST",
            "/api/v1/conversations/${encodeParam(matchId)}/calls/${encodeParam(callId)}/chunks",
            JSONObject()
                .put("chunkKind", "VIDEO_FRAME")
                .put("sequence", seq)
                .put("payloadData", frameBase64)
        ).map { }

    // --- 19, 20, 21, 22, 23, 24. Notifications, Moderation, Reports, Verification, Tokens, Coins, Settings ---

    data class D1NotificationItem(
        val id: String,
        val userId: String,
        val actorUid: String,
        val actorName: String,
        val actorPhotoUrl: String?,
        val notificationType: String,
        val targetId: String,
        val title: String,
        val body: String,
        val read: Boolean,
        val createdAtMs: Long
    )

    suspend fun getNotifications(): Result<List<D1NotificationItem>> =
        executeJson("GET", "/api/v1/notifications").map { json ->
            parseArray(json.optJSONArray("notifications")) { obj ->
                D1NotificationItem(
                    id = obj.optString("id"),
                    userId = obj.optString("userId"),
                    actorUid = obj.optString("actorUid"),
                    actorName = obj.optString("actorName"),
                    actorPhotoUrl = obj.optString("actorPhotoUrl").takeIf { it.isNotBlank() },
                    notificationType = obj.optString("notificationType"),
                    targetId = obj.optString("targetId"),
                    title = obj.optString("title"),
                    body = obj.optString("body"),
                    read = obj.optBoolean("read", false),
                    createdAtMs = obj.optLong("createdAtMs", 0L)
                )
            }
        }

    suspend fun markNotificationsRead(notificationId: String? = null): Result<Unit> =
        executeJson(
            "POST",
            "/api/v1/notifications/read",
            JSONObject().apply { if (!notificationId.isNullOrBlank()) put("notificationId", notificationId) }
        ).map { }

    suspend fun getDismissedActivities(): Result<List<String>> =
        executeJson("GET", "/api/v1/activity/dismissed").map { json ->
            jsonArrayToStrings(json.optJSONArray("dismissedIds"))
        }

    suspend fun dismissActivities(activityIds: List<String>): Result<Unit> =
        executeJson("POST", "/api/v1/activity/dismiss", JSONObject().put("activityIds", JSONArray(activityIds))).map { }

    suspend fun getModerationNotices(): Result<List<ModerationNoticeRecord>> =
        executeJson("GET", "/api/v1/moderation-notices").map { json ->
            parseArray(json.optJSONArray("notices")) { obj ->
                ModerationNoticeRecord(
                    id = obj.optString("id"),
                    targetUid = obj.optString("userId"),
                    moderatorUid = obj.optString("moderatorUid"),
                    contentType = obj.optString("contentType", "POST"),
                    contentId = obj.optString("contentId"),
                    contentPreview = obj.optString("contentPreview").takeIf { it.isNotBlank() },
                    reason = obj.optString("reason"),
                    details = obj.optString("details").takeIf { it.isNotBlank() },
                    read = obj.optBoolean("read", false),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
        }

    suspend fun markModerationNoticesRead(noticeId: String? = null): Result<Unit> =
        executeJson(
            "POST",
            "/api/v1/moderation-notices/read",
            JSONObject().apply { if (!noticeId.isNullOrBlank()) put("noticeId", noticeId) }
        ).map { }

    suspend fun submitReport(payload: JSONObject): Result<String> =
        executeJson("POST", "/api/v1/reports", payload).map { it.optString("reportId") }

    suspend fun getMyVerification(): Result<ProfileVerificationRecord?> =
        executeJson("GET", "/api/v1/verification/me").map { json ->
            json.optJSONObject("verification")?.let(::parseVerificationRecord)
        }

    suspend fun savePhoneVerification(maskedPhone: String): Result<ProfileVerificationRecord?> =
        executeJson("POST", "/api/v1/verification/phone", JSONObject().put("phoneNumberMasked", maskedPhone)).map { json ->
            json.optJSONObject("verification")?.let(::parseVerificationRecord)
        }

    suspend fun saveSelfieVerification(selfieUrl: String, selfieStoragePath: String): Result<ProfileVerificationRecord?> =
        executeJson(
            "POST",
            "/api/v1/verification/selfie",
            JSONObject().put("selfieUrl", selfieUrl).put("selfieStoragePath", selfieStoragePath)
        ).map { json ->
            json.optJSONObject("verification")?.let(::parseVerificationRecord)
        }

    suspend fun submitVerification(planId: String, planTitle: String, tier: String): Result<ProfileVerificationRecord?> =
        executeJson(
            "POST",
            "/api/v1/verification/submit",
            JSONObject().put("planId", planId).put("planTitle", planTitle).put("tier", tier)
        ).map { json ->
            json.optJSONObject("verification")?.let(::parseVerificationRecord)
        }

    suspend fun registerDeviceToken(token: String, platform: String = "ANDROID"): Result<Unit> =
        executeJson("POST", "/api/v1/device-tokens", JSONObject().put("token", token).put("platform", platform)).map { }

    suspend fun unregisterDeviceToken(token: String? = null): Result<Unit> {
        val q = if (!token.isNullOrBlank()) "?token=${encodeParam(token)}" else ""
        return executeJson("DELETE", "/api/v1/device-tokens$q").map { }
    }

    suspend fun getCoinWallet(): Result<CoinWalletRecord> =
        executeJson("GET", "/api/v1/coins/wallet").map { json ->
            val w = json.optJSONObject("wallet") ?: JSONObject()
            CoinWalletRecord(
                userId = w.optString("userId"),
                balance = w.optLong("balance", 0L),
                totalEarned = w.optLong("totalEarned", 0L),
                totalSpent = w.optLong("totalSpent", 0L),
                updatedAtMs = w.optLong("updatedAtMs", 0L)
            )
        }

    suspend fun getCoinTransactions(): Result<List<CoinTransactionRecord>> =
        executeJson("GET", "/api/v1/coins/transactions").map { json ->
            parseArray(json.optJSONArray("transactions")) { obj ->
                CoinTransactionRecord(
                    id = obj.optString("id"),
                    userId = obj.optString("userId"),
                    amount = obj.optLong("amount", 0L),
                    transactionType = obj.optString("transactionType"),
                    referenceId = obj.optString("referenceId"),
                    note = obj.optString("note"),
                    createdAtMs = obj.optLong("createdAtMs", 0L)
                )
            }
        }

    suspend fun getGifts(): Result<List<GiftRecord>> =
        executeJson("GET", "/api/v1/gifts").map { json ->
            parseArray(json.optJSONArray("gifts")) { obj ->
                GiftRecord(
                    id = obj.optString("id"),
                    senderUid = obj.optString("senderUid"),
                    recipientUid = obj.optString("recipientUid"),
                    giftCode = obj.optString("giftCode"),
                    giftName = obj.optString("giftName"),
                    coinCost = obj.optLong("coinCost", 0L),
                    contextType = obj.optString("contextType"),
                    contextId = obj.optString("contextId"),
                    message = obj.optString("message"),
                    createdAtMs = obj.optLong("createdAtMs", 0L)
                )
            }
        }

    suspend fun sendGift(
        recipientUid: String,
        giftCode: String,
        giftName: String,
        coinCost: Long,
        contextType: String = "PROFILE",
        contextId: String = "",
        message: String = ""
    ): Result<CoinWalletRecord> =
        executeJson(
            "POST",
            "/api/v1/gifts/send",
            JSONObject()
                .put("recipientUid", recipientUid)
                .put("giftCode", giftCode)
                .put("giftName", giftName)
                .put("coinCost", coinCost)
                .put("contextType", contextType)
                .put("contextId", contextId)
                .put("message", message)
        ).map { json ->
            val w = json.optJSONObject("wallet") ?: JSONObject()
            CoinWalletRecord(
                userId = w.optString("userId"),
                balance = w.optLong("balance", 0L),
                totalEarned = w.optLong("totalEarned", 0L),
                totalSpent = w.optLong("totalSpent", 0L),
                updatedAtMs = w.optLong("updatedAtMs", 0L)
            )
        }

    data class AdminOverview(
        val reports: List<ReportRecord>,
        val profiles: List<PublicProfile>,
        val verifications: List<ProfileVerificationRecord>,
        val logs: List<AdminActivityLogRecord>
    )

    suspend fun getAdminOverview(): Result<AdminOverview> =
        executeJson("GET", "/api/v1/admin/overview").map { json ->
            val reports = parseArray(json.optJSONArray("reports")) { obj ->
                ReportRecord(
                    id = obj.optString("id"),
                    reporterUid = obj.optString("reporterUid"),
                    reportedUid = obj.optString("reportedUid"),
                    reason = obj.optString("reason"),
                    details = obj.optString("details").takeIf { it.isNotBlank() },
                    sourceSurface = obj.optString("sourceSurface", "CHAT"),
                    status = obj.optString("status", "OPEN"),
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
            val profiles = parseArray(json.optJSONArray("profiles"), ::parsePublicProfile)
            val verifications = parseArray(json.optJSONArray("verifications"), ::parseVerificationRecord)
            val logs = parseArray(json.optJSONArray("logs")) { obj ->
                AdminActivityLogRecord(
                    id = obj.optString("id"),
                    actorUid = obj.optString("adminUid"),
                    actorEmail = obj.optString("adminEmail"),
                    action = obj.optString("action"),
                    targetUid = obj.optString("targetUid"),
                    contentId = obj.optString("contentId"),
                    contentType = obj.optString("contentType"),
                    reason = obj.optString("reason"),
                    details = obj.optString("details").takeIf { it.isNotBlank() },
                    createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
                )
            }
            AdminOverview(reports, profiles, verifications, logs)
        }

    suspend fun adminUpdateReportStatus(reportId: String, status: String): Result<Unit> =
        executeJson("PATCH", "/api/v1/admin/reports/${encodeParam(reportId)}", JSONObject().put("status", status)).map { }

    suspend fun adminSetUserSuspended(targetUid: String, suspended: Boolean): Result<Unit> =
        executeJson("POST", "/api/v1/admin/users/${encodeParam(targetUid)}/suspend", JSONObject().put("suspended", suspended)).map { }

    suspend fun adminSetUserVerification(targetUid: String, verified: Boolean, tier: String): Result<Unit> =
        executeJson(
            "POST",
            "/api/v1/admin/users/${encodeParam(targetUid)}/verification",
            JSONObject().put("verified", verified).put("tier", tier)
        ).map { }

    suspend fun adminModerateDelete(
        contentType: String,
        contentId: String,
        targetUid: String,
        reason: String,
        details: String,
        contentPreview: String,
        relatedReportId: String? = null
    ): Result<Unit> =
        executeJson(
            "POST",
            "/api/v1/admin/moderate-delete",
            JSONObject()
                .put("contentType", contentType)
                .put("contentId", contentId)
                .put("targetUid", targetUid)
                .put("reason", reason)
                .put("details", details)
                .put("contentPreview", contentPreview)
                .put("relatedReportId", relatedReportId.orEmpty())
        ).map { }

    suspend fun getAppSettings(): Result<JSONObject> =
        executeJson("GET", "/api/v1/settings").map { it.optJSONObject("settings") ?: JSONObject() }

    suspend fun saveAppSettings(settings: JSONObject): Result<Unit> =
        executeJson("PUT", "/api/v1/settings", settings).map { }

    suspend fun deleteAccountD1Data(): Result<Unit> =
        executeJson("DELETE", "/api/v1/account").map { }

    // --- JSON Parsers ---

    private fun msToTimestamp(ms: Long): Timestamp? =
        if (ms > 0L) Timestamp(Date(ms)) else null

    private fun jsonArrayToStrings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotBlank()) add(s)
            }
        }
    }

    private inline fun <T> parseArray(arr: JSONArray?, mapper: (JSONObject) -> T): List<T> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(mapper(obj))
            }
        }
    }

    private fun normalizeVisibility(raw: String?): String = when (raw?.trim()?.uppercase()) {
        VisibilityLevel.FOLLOWERS_ONLY -> VisibilityLevel.FOLLOWERS_ONLY
        VisibilityLevel.FRIENDS_ONLY, VisibilityLevel.MATCHES_AND_FRIENDS -> VisibilityLevel.FRIENDS_ONLY
        else -> VisibilityLevel.EVERYONE
    }

    private fun parsePublicProfile(obj: JSONObject): PublicProfile {
        val uid = obj.optString("userId")
        val photos = jsonArrayToStrings(obj.optJSONArray("profilePhotos"))
        val storagePaths = jsonArrayToStrings(obj.optJSONArray("photoStoragePaths"))
        val geohash = obj.optString("geohash")
        val decodedBounds = geohash.takeIf { it.isNotBlank() }?.let {
            runCatching { GeoHashUtils.decodeBounds(it) }.getOrNull()
        }
        val coarseLat = obj.optDouble("coarseLatitude", Double.NaN).takeIf { !it.isNaN() }
            ?: decodedBounds?.centerLat
            ?: 37.77
        val coarseLng = obj.optDouble("coarseLongitude", Double.NaN).takeIf { !it.isNaN() }
            ?: decodedBounds?.centerLng
            ?: -122.42
        val geohashCell = obj.optString("geohashCell")
        return PublicProfile(
            id = uid,
            userId = uid,
            displayName = obj.optString("displayName"),
            age = obj.optLong("age", 18L),
            dateOfBirth = obj.optString("dateOfBirth"),
            gender = obj.optString("gender").ifBlank { "Woman" },
            bio = obj.optString("bio"),
            coarseLatitude = coarseLat,
            coarseLongitude = coarseLng,
            geohash = geohash,
            geohash3 = geohash.take(3),
            geohash4 = geohash.take(4).ifBlank { geohashCell.take(4) },
            interests = jsonArrayToStrings(obj.optJSONArray("interests")),
            photoDataUrl = photos.firstOrNull(),
            photoStoragePath = storagePaths.firstOrNull(),
            profilePhotos = photos,
            photoStoragePaths = storagePaths,
            discoverable = obj.optBoolean("discoverable", true),
            profileCompleted = obj.optBoolean("profileCompleted", true),
            suspended = obj.optBoolean("suspended", false),
            hideOnlineStatus = obj.optBoolean("hideOnlineStatus", false),
            photosVisibility = normalizeVisibility(obj.optString("photosVisibility")),
            videosVisibility = normalizeVisibility(obj.optString("videosVisibility")),
            infoVisibility = normalizeVisibility(obj.optString("infoVisibility")),
            username = obj.optString("username"),
            pronouns = obj.optString("pronouns"),
            profileLink = obj.optString("profileLink"),
            pageInfo = obj.optString("pageInfo"),
            category = obj.optString("category"),
            isVerified = obj.optBoolean("isVerified", false),
            verifiedTier = obj.optString("verifiedTier"),
            isTestAccount = obj.optString("accountType").equals("TEST_COMMUNITY", ignoreCase = true) ||
                obj.optBoolean("isTestAccount", false),
            testCommunityId = obj.optString("testCommunityId"),
            createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L)),
            updatedAt = msToTimestamp(obj.optLong("updatedAtMs", 0L))
        )
    }

    private fun parseFeedPost(obj: JSONObject): FeedPost {
        val id = obj.optString("id")
        val uid = obj.optString("userId")
        val mediaUrl = obj.optString("mediaUrl").takeIf { it.isNotBlank() }
        val likedByMe = obj.optBoolean("likedByMe", false)
        val savedByMe = obj.optBoolean("savedByMe", false)
        val currentUid = currentUidProvider().orEmpty()
        val likedUids = if (likedByMe && currentUid.isNotBlank()) listOf(currentUid) else emptyList()
        val savedUids = if (savedByMe && currentUid.isNotBlank()) listOf(currentUid) else emptyList()
        return FeedPost(
            id = id,
            postId = obj.optString("postId").ifBlank { id },
            userId = uid,
            authorId = uid,
            authorName = obj.optString("authorName"),
            authorPhoto = obj.optString("authorPhotoUrl").takeIf { it.isNotBlank() },
            caption = obj.optString("caption"),
            mediaType = obj.optString("mediaType", "PHOTO"),
            mediaDataUrl = mediaUrl,
            mediaUrl = mediaUrl,
            mediaStoragePath = obj.optString("mediaStoragePath").takeIf { it.isNotBlank() },
            mediaUrls = jsonArrayToStrings(obj.optJSONArray("mediaUrls")),
            mediaStoragePaths = jsonArrayToStrings(obj.optJSONArray("mediaStoragePaths")),
            thumbnailDataUrl = obj.optString("thumbnailUrl").takeIf { it.isNotBlank() },
            mediaDurationSec = obj.optLong("durationMs", 0L) / 1000L,
            likedByUids = likedUids,
            likesCount = obj.optLong("likeCount", 0L),
            savedByUids = savedUids,
            commentCount = obj.optLong("commentCount", 0L),
            commentsCount = obj.optLong("commentCount", 0L),
            createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
        )
    }

    private fun parseVideoPost(obj: JSONObject): VideoPost {
        val currentUid = currentUidProvider().orEmpty()
        val likedByMe = obj.optBoolean("likedByMe", false)
        val savedByMe = obj.optBoolean("savedByMe", false)
        return VideoPost(
            id = obj.optString("id"),
            userId = obj.optString("userId"),
            authorName = obj.optString("authorName"),
            authorPhoto = obj.optString("authorPhotoUrl").takeIf { it.isNotBlank() },
            caption = obj.optString("caption"),
            mediaDataUrl = obj.optString("videoUrl").takeIf { it.isNotBlank() },
            mediaStoragePath = obj.optString("videoStoragePath").takeIf { it.isNotBlank() },
            thumbnailDataUrl = obj.optString("thumbnailUrl").takeIf { it.isNotBlank() },
            mediaDurationSec = obj.optLong("durationMs", 0L) / 1000L,
            likedByUids = if (likedByMe && currentUid.isNotBlank()) listOf(currentUid) else emptyList(),
            savedByUids = if (savedByMe && currentUid.isNotBlank()) listOf(currentUid) else emptyList(),
            commentCount = obj.optLong("commentCount", 0L),
            isSponsored = obj.optBoolean("isSponsored", false),
            sponsorBrandName = obj.optString("sponsorName"),
            sponsorCtaLabel = obj.optString("sponsorCtaLabel").ifBlank { "Shop Now" },
            sponsorUrl = obj.optString("sponsorCtaUrl"),
            createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
        )
    }

    private fun parseComment(obj: JSONObject, targetId: String): FeedComment {
        val currentUid = currentUidProvider().orEmpty()
        val likedByMe = obj.optBoolean("likedByMe", false)
        val uid = obj.optString("userId")
        return FeedComment(
            id = obj.optString("id"),
            postId = obj.optString("targetId").ifBlank { targetId },
            userId = uid,
            authorId = uid,
            authorName = obj.optString("authorName"),
            authorPhoto = obj.optString("authorPhotoUrl").takeIf { it.isNotBlank() },
            text = obj.optString("text"),
            likedByUids = if (likedByMe && currentUid.isNotBlank()) listOf(currentUid) else emptyList(),
            replyToCommentId = obj.optString("replyToCommentId").takeIf { it.isNotBlank() },
            replyToAuthorName = obj.optString("replyToAuthorName").takeIf { it.isNotBlank() },
            createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
        )
    }

    private fun parseStoryItem(obj: JSONObject): StoryItem = StoryItem(
        id = obj.optString("id"),
        userId = obj.optString("userId"),
        authorName = obj.optString("authorName"),
        authorPhoto = obj.optString("authorPhotoUrl").takeIf { it.isNotBlank() },
        mediaType = obj.optString("mediaType", "PHOTO"),
        mediaDataUrl = obj.optString("mediaUrl").takeIf { it.isNotBlank() },
        mediaStoragePath = obj.optString("mediaStoragePath").takeIf { it.isNotBlank() },
        thumbnailDataUrl = obj.optString("thumbnailUrl").takeIf { it.isNotBlank() },
        caption = obj.optString("caption").takeIf { it.isNotBlank() },
        mediaDurationSec = obj.optLong("durationMs", 0L) / 1000L,
        viewerUids = jsonArrayToStrings(obj.optJSONArray("viewerUids")),
        likedByUids = jsonArrayToStrings(obj.optJSONArray("likedByUids")),
        expiresAtMs = obj.optLong("expiresAtMs", 0L),
        expiresAt = msToTimestamp(obj.optLong("expiresAtMs", 0L)),
        createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
    )

    private fun parseMatchRecord(obj: JSONObject): MatchRecord = MatchRecord(
        id = obj.optString("matchId"),
        participantUids = jsonArrayToStrings(obj.optJSONArray("userIds")),
        createdBy = obj.optString("creatorUid"),
        conversationType = obj.optString("conversationType", "MATCH"),
        title = obj.optString("title"),
        avatarUrl = obj.optString("avatarUrl"),
        creatorUid = obj.optString("creatorUid"),
        lastMessageId = obj.optString("lastMessageId"),
        lastMessageText = obj.optString("lastMessageText").takeIf { it.isNotBlank() },
        lastMessageSenderId = obj.optString("lastMessageSenderId").takeIf { it.isNotBlank() },
        lastMessageAt = msToTimestamp(obj.optLong("lastMessageAtMs", 0L)),
        lastMessageReadByUids = jsonArrayToStrings(obj.optJSONArray("lastMessageReadByUids")),
        disappearingTtlSeconds = obj.optLong("disappearingTtlSeconds", 0L),
        createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L)),
        updatedAt = msToTimestamp(obj.optLong("updatedAtMs", 0L))
    )

    private fun parseChatMessage(obj: JSONObject): ChatMessage = ChatMessage(
        id = obj.optString("id"),
        matchId = obj.optString("matchId"),
        senderId = obj.optString("senderId"),
        participantUids = jsonArrayToStrings(obj.optJSONArray("participantUids")),
        text = obj.optString("text"),
        messageType = obj.optString("messageType", "TEXT"),
        mediaDataUrl = obj.optString("mediaDataUrl").takeIf { it.isNotBlank() },
        mediaStoragePath = obj.optString("mediaStoragePath").takeIf { it.isNotBlank() },
        thumbnailDataUrl = obj.optString("thumbnailDataUrl").takeIf { it.isNotBlank() },
        thumbnailStoragePath = obj.optString("thumbnailStoragePath").takeIf { it.isNotBlank() },
        mediaMimeType = obj.optString("mediaMimeType").takeIf { it.isNotBlank() },
        mediaByteSize = obj.optLong("mediaByteSize", 0L),
        mediaGifId = obj.optString("mediaGifId").takeIf { it.isNotBlank() },
        mediaDurationSec = obj.optLong("mediaDurationSec", 0L),
        replyToMessageId = obj.optString("replyToMessageId").takeIf { it.isNotBlank() },
        replyToSenderId = obj.optString("replyToSenderId").takeIf { it.isNotBlank() },
        replyToText = obj.optString("replyToText").takeIf { it.isNotBlank() },
        replyToType = obj.optString("replyToType").takeIf { it.isNotBlank() },
        storyId = obj.optString("storyId").takeIf { it.isNotBlank() },
        storyAuthorUid = obj.optString("storyAuthorUid").takeIf { it.isNotBlank() },
        storyPreviewUrl = obj.optString("storyPreviewUrl").takeIf { it.isNotBlank() },
        storyPreviewCaption = obj.optString("storyPreviewCaption").takeIf { it.isNotBlank() },
        deletedForUids = jsonArrayToStrings(obj.optJSONArray("deletedForUids")),
        unsent = obj.optBoolean("unsent", false),
        unsentAt = msToTimestamp(obj.optLong("unsentAtMs", 0L)),
        readByUids = jsonArrayToStrings(obj.optJSONArray("readByUids")),
        readAt = msToTimestamp(obj.optLong("readAtMs", 0L)),
        disappearingSeconds = obj.optLong("disappearingSeconds", 0L),
        viewOnce = obj.optBoolean("viewOnce", false),
        openedByRecipient = obj.optBoolean("openedByRecipient", false),
        expiresAtMs = if (obj.has("expiresAtMs") && !obj.isNull("expiresAtMs")) obj.optLong("expiresAtMs") else null,
        createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L))
    )

    private fun parseCallSession(obj: JSONObject): CallSession = CallSession(
        id = obj.optString("id"),
        matchId = obj.optString("matchId"),
        callerUid = obj.optString("callerUid"),
        calleeUid = obj.optString("calleeUid"),
        participantUids = jsonArrayToStrings(obj.optJSONArray("participantUids")),
        callType = obj.optString("callType", "VIDEO"),
        status = obj.optString("status", "RINGING"),
        callerMuted = obj.optBoolean("callerMuted", false),
        calleeMuted = obj.optBoolean("calleeMuted", false),
        callerCameraOn = obj.optBoolean("callerCameraOn", true),
        calleeCameraOn = obj.optBoolean("calleeCameraOn", true),
        endedAtMs = if (obj.has("endedAtMs") && !obj.isNull("endedAtMs")) obj.optLong("endedAtMs") else null,
        createdAt = msToTimestamp(obj.optLong("createdAtMs", 0L)),
        updatedAt = msToTimestamp(obj.optLong("updatedAtMs", 0L))
    )

    private fun parseVerificationRecord(obj: JSONObject): ProfileVerificationRecord = ProfileVerificationRecord(
        id = obj.optString("userId"),
        userId = obj.optString("userId"),
        phoneNumberMasked = obj.optString("phoneNumberMasked"),
        phoneVerified = obj.optBoolean("phoneVerified", false),
        selfieDataUrl = obj.optString("selfieDataUrl").takeIf { it.isNotBlank() },
        selfieStoragePath = obj.optString("selfieStoragePath").takeIf { it.isNotBlank() },
        selfieCaptured = obj.optBoolean("selfieCaptured", false),
        planId = obj.optString("planId"),
        planTitle = obj.optString("planTitle"),
        verificationStatus = obj.optString("verificationStatus", "NOT_STARTED"),
        verifiedTier = obj.optString("verifiedTier"),
        reviewNotes = obj.optString("reviewNotes"),
        updatedAt = msToTimestamp(obj.optLong("updatedAtMs", 0L))
    )

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaTypeOrNull()
    }
}

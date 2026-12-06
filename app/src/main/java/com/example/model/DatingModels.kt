package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class PrivateUser(
    @DocumentId val id: String = "",
    val userId: String = "",
    val email: String? = null,
    val interestedIn: String = "Everyone",
    val minAgePref: Long = 20L,
    val maxAgePref: Long = 45L,
    val maxDistanceKm: Long = 50L,
    val hideOnlineStatus: Boolean = false,
    val exactLatitude: Double? = null,
    val exactLongitude: Double? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    @get:PropertyName("isTestAccount") @field:PropertyName("isTestAccount") val isTestAccount: Boolean = false,
    val testCommunityId: String? = null
)

@Keep
@IgnoreExtraProperties
data class PublicProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val age: Long = 25L,
    val dateOfBirth: String = "",
    val gender: String = "Woman",
    val bio: String = "",
    val coarseLatitude: Double = 37.77,
    val coarseLongitude: Double = -122.42,
    val geohash: String = "",
    val geohash3: String = "",
    val geohash4: String = "",
    val interests: List<String> = emptyList(),
    val photoDataUrl: String? = null,
    val photoStoragePath: String? = null,
    val profilePhotos: List<String> = emptyList(),
    val photoStoragePaths: List<String> = emptyList(),
    val avatarSeed: String = "kindred",
    val discoverable: Boolean = true,
    val profileCompleted: Boolean = true,
    val suspended: Boolean = false,
    val hideOnlineStatus: Boolean = false,
    val photosVisibility: String = VisibilityLevel.EVERYONE,
    val videosVisibility: String = VisibilityLevel.EVERYONE,
    val infoVisibility: String = VisibilityLevel.EVERYONE,
    val username: String = "",
    val usernameChangeMonth: String = "",
    val usernameChangesInMonth: Long = 0L,
    val pronouns: String = "",
    val profileLink: String = "",
    val pageInfo: String = "",
    val category: String = "",
    val isVerified: Boolean = false,
    val verifiedTier: String = "",
    @get:PropertyName("isTestAccount") @field:PropertyName("isTestAccount") val isTestAccount: Boolean = false,
    val testCommunityId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {

    fun isTestProfile(): Boolean = isTestAccount || testCommunityId.isNotBlank()

    fun allProfilePhotos(): List<String> =
        (listOfNotNull(photoDataUrl) + profilePhotos)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(KindredConstants.MAX_PROFILE_PHOTOS)

    /**
     * Returns the single currently active, valid profile picture URL (never old legacy dating gallery photos).
     */
    fun activeProfilePhotoUrl(): String? =
        com.example.util.ProfilePhotoAudit.resolveActiveProfilePhoto(this)

    /**
     * Returns at most 1 currently active, valid profile photo URL for display and counting.
     */
    fun activeProfilePhotos(): List<String> =
        com.example.util.ProfilePhotoAudit.activeProfilePhotos(this)

    /**
     * Produces an audit breakdown identifying active vs stale/legacy/malformed profile photo refs.
     */
    fun auditProfilePhotos(): com.example.util.ProfilePhotoAuditReport =
        com.example.util.ProfilePhotoAudit.audit(this)

    fun isPrivateAccount(): Boolean =
        photosVisibility != VisibilityLevel.EVERYONE &&
            videosVisibility != VisibilityLevel.EVERYONE &&
            infoVisibility != VisibilityLevel.EVERYONE

    fun hasRestrictedVisibility(): Boolean =
        !discoverable ||
            photosVisibility != VisibilityLevel.EVERYONE ||
            videosVisibility != VisibilityLevel.EVERYONE ||
            infoVisibility != VisibilityLevel.EVERYONE
}

object VisibilityLevel {
    const val EVERYONE = "EVERYONE"
    const val FOLLOWERS_ONLY = "FOLLOWERS_ONLY"
    const val MATCHES_AND_FRIENDS = "MATCHES_AND_FRIENDS"
    const val FRIENDS_ONLY = "FRIENDS_ONLY"

    fun labelFor(level: String): String = when (level) {
        FOLLOWERS_ONLY -> "Followers Only"
        FRIENDS_ONLY, MATCHES_AND_FRIENDS -> "Mutual Followers"
        else -> "Everyone"
    }
}

@Keep
@IgnoreExtraProperties
data class SwipeRecord(
    @DocumentId val id: String = "",
    val fromUserId: String = "",
    val toUserId: String = "",
    val direction: String = "PASS",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class MatchRecord(
    @DocumentId val id: String = "",
    val participantUids: List<String> = emptyList(),
    val createdBy: String = "",
    val conversationType: String = "MATCH",
    val title: String = "",
    val avatarUrl: String = "",
    val creatorUid: String = "",
    val lastMessageId: String = "",
    val lastMessageText: String? = null,
    val lastMessageSenderId: String? = null,
    val lastMessageAt: Timestamp? = null,
    val lastMessageReadByUids: List<String> = emptyList(),
    val disappearingTtlSeconds: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun isUnreadFor(uid: String): Boolean {
        if (uid.isBlank()) return false
        val sender = lastMessageSenderId
        if (lastMessageText.isNullOrBlank() || sender.isNullOrBlank() || sender == uid) return false
        return uid !in lastMessageReadByUids
    }
}

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val matchId: String = "",
    val senderId: String = "",
    val participantUids: List<String> = emptyList(),
    val text: String = "",
    val messageType: String = "TEXT",
    val mediaDataUrl: String? = null,
    val mediaStoragePath: String? = null,
    val thumbnailDataUrl: String? = null,
    val thumbnailStoragePath: String? = null,
    val mediaMimeType: String? = null,
    val mediaChunkCount: Long = 0L,
    val mediaByteSize: Long = 0L,
    val mediaGifId: String? = null,
    val mediaDurationSec: Long = 0L,
    val replyToMessageId: String? = null,
    val replyToSenderId: String? = null,
    val replyToText: String? = null,
    val replyToType: String? = null,
    val storyId: String? = null,
    val storyAuthorUid: String? = null,
    val storyPreviewUrl: String? = null,
    val storyPreviewCaption: String? = null,
    val deletedForUids: List<String> = emptyList(),
    val unsent: Boolean = false,
    val unsentAt: Timestamp? = null,
    val readByUids: List<String> = emptyList(),
    val readAt: Timestamp? = null,
    val disappearingSeconds: Long = 0L,
    val viewOnce: Boolean = false,
    val openedByRecipient: Boolean = false,
    val expiresAtMs: Long? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun isReadBy(uid: String): Boolean = uid.isNotBlank() && uid in readByUids

    fun isDeletedFor(uid: String): Boolean = uid.isNotBlank() && uid in deletedForUids

    fun isExpiredAt(nowMs: Long = System.currentTimeMillis()): Boolean {
        val exp = expiresAtMs
        if (exp != null && exp > 0L && nowMs >= exp) return true
        if (disappearingSeconds > 0L && createdAt != null) {
            val computedExpiry = createdAt.toDate().time + disappearingSeconds * 1000L
            if (nowMs >= computedExpiry) return true
        }
        return false
    }

    fun remainingSecondsAt(nowMs: Long = System.currentTimeMillis()): Long? {
        val targetMs = when {
            expiresAtMs != null && expiresAtMs > 0L -> expiresAtMs
            disappearingSeconds > 0L && createdAt != null ->
                createdAt.toDate().time + disappearingSeconds * 1000L
            else -> null
        } ?: return null
        return ((targetMs - nowMs).coerceAtLeast(0L) + 999L) / 1000L
    }
}

@Keep
@IgnoreExtraProperties
data class TypingStatus(
    @DocumentId val id: String = "",
    val matchId: String = "",
    val userId: String = "",
    val isTyping: Boolean = false,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CallSession(
    @DocumentId val id: String = "",
    val matchId: String = "",
    val callerUid: String = "",
    val calleeUid: String = "",
    val participantUids: List<String> = emptyList(),
    val callType: String = "VIDEO",
    val status: String = "RINGING",
    val callerMuted: Boolean = false,
    val calleeMuted: Boolean = false,
    val callerCameraOn: Boolean = true,
    val calleeCameraOn: Boolean = true,
    val endedAtMs: Long? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CallAudioChunk(
    @DocumentId val id: String = "",
    val matchId: String = "",
    val callId: String = "",
    val senderUid: String = "",
    val participantUids: List<String> = emptyList(),
    val seq: Long = 0L,
    val sampleRateHz: Long = 8000L,
    val audioBase64: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CallVideoFrame(
    @DocumentId val id: String = "",
    val matchId: String = "",
    val callId: String = "",
    val senderUid: String = "",
    val participantUids: List<String> = emptyList(),
    val seq: Long = 0L,
    val frameBase64: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class MediaChunkRecord(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val participantUids: List<String> = emptyList(),
    val seq: Long = 0L,
    val dataBase64: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ProfileVideoItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val caption: String = "",
    val mediaDataUrl: String? = null,
    val mediaStoragePath: String? = null,
    val thumbnailDataUrl: String? = null,
    val thumbnailStoragePath: String? = null,
    val mediaMimeType: String? = null,
    val mediaDurationSec: Long = 0L,
    val mediaByteSize: Long = 0L,
    val chunkCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FriendRequestRecord(
    @DocumentId val id: String = "",
    val fromUid: String = "",
    val toUid: String = "",
    val status: String = "PENDING",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FriendshipRecord(
    @DocumentId val id: String = "",
    val participantUids: List<String> = emptyList(),
    val createdBy: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FollowRecord(
    @DocumentId val id: String = "",
    val followerUid: String = "",
    val followingUid: String = "",
    val followerName: String = "",
    val followerPhoto: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

sealed interface SocialActivityItem {
    val id: String
    val timestampMs: Long
    val actorUid: String
    val actorName: String
    val actorPhoto: String?

    data class NewFollower(
        override val id: String,
        override val timestampMs: Long,
        override val actorUid: String,
        override val actorName: String,
        override val actorPhoto: String?,
        val follow: FollowRecord
    ) : SocialActivityItem

    data class PostLike(
        override val id: String,
        override val timestampMs: Long,
        override val actorUid: String,
        override val actorName: String,
        override val actorPhoto: String?,
        val post: FeedPost
    ) : SocialActivityItem

    data class ReelLike(
        override val id: String,
        override val timestampMs: Long,
        override val actorUid: String,
        override val actorName: String,
        override val actorPhoto: String?,
        val reel: VideoPost
    ) : SocialActivityItem

    data class PostComment(
        override val id: String,
        override val timestampMs: Long,
        override val actorUid: String,
        override val actorName: String,
        override val actorPhoto: String?,
        val post: FeedPost,
        val comment: FeedComment
    ) : SocialActivityItem

    data class ReelComment(
        override val id: String,
        override val timestampMs: Long,
        override val actorUid: String,
        override val actorName: String,
        override val actorPhoto: String?,
        val reel: VideoPost,
        val comment: FeedComment
    ) : SocialActivityItem

    data class ModerationRemoval(
        override val id: String,
        override val timestampMs: Long,
        override val actorUid: String,
        override val actorName: String,
        override val actorPhoto: String?,
        val notice: ModerationNoticeRecord
    ) : SocialActivityItem
}

/**
 * Drops activity rows the user has already dismissed, so a tapped notification stays gone
 * after the list is rebuilt from Firestore. Moderation notices are never dropped: they are
 * safety information the user may need to re-read.
 */
fun List<SocialActivityItem>.filterOutDismissedActivity(dismissedIds: Set<String>): List<SocialActivityItem> {
    if (dismissedIds.isEmpty()) return this
    return filterNot { item ->
        item !is SocialActivityItem.ModerationRemoval && item.id in dismissedIds
    }
}

/**
 * Counts only activity items and unread moderation notices the user has not yet seen,
 * so previously viewed notifications do not re-trigger the top-bar badge on app reopen.
 */
fun computeActivityBadgeCount(
    activities: List<SocialActivityItem>,
    seenActivityIds: Set<String>,
    moderationNotices: List<ModerationNoticeRecord> = emptyList()
): Int {
    val unseenActivities = activities.count { it.id !in seenActivityIds }
    val unseenUnreadNotices = moderationNotices.count {
        !it.read && "modnotice_${it.id}" !in seenActivityIds
    }
    return maxOf(unseenActivities, unseenUnreadNotices)
}

@Keep
@IgnoreExtraProperties
data class ProfileViewRecord(
    @DocumentId val id: String = "",
    val viewerUid: String = "",
    val targetUid: String = "",
    val viewerName: String = "",
    val viewerPhoto: String? = null,
    @ServerTimestamp val viewedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ProfileLikeRecord(
    @DocumentId val id: String = "",
    val fromUid: String = "",
    val toUid: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FavoriteRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val targetUid: String = "",
    val displayName: String = "",
    val age: Long = 25L,
    val photoDataUrl: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class StoryItem(
    val id: String = "",
    val userId: String = "",
    val authorName: String = "",
    val authorPhoto: String? = null,
    val mediaType: String = "PHOTO",
    val mediaDataUrl: String? = null,
    val mediaStoragePath: String? = null,
    val thumbnailDataUrl: String? = null,
    val thumbnailStoragePath: String? = null,
    val caption: String? = null,
    val mediaDurationSec: Long = 0L,
    val chunkCount: Long = 0L,
    val viewerUids: List<String> = emptyList(),
    val likedByUids: List<String> = emptyList(),
    val expiresAt: Timestamp? = null,
    val expiresAtMs: Long = 0L,
    @get:PropertyName("isTestAccount") @field:PropertyName("isTestAccount") val isTestAccount: Boolean = false,
    val testCommunityId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun expiryTimestampMs(): Long? {
        val explicit = expiresAt?.toDate()?.time?.takeIf { it > 0L }
            ?: expiresAtMs.takeIf { it > 0L }
        if (explicit != null) return explicit
        val created = createdAt?.toDate()?.time?.takeIf { it > 0L } ?: return null
        return created + STORY_TTL_MS
    }

    fun isExpiredAt(nowMs: Long = System.currentTimeMillis()): Boolean {
        val expiry = expiryTimestampMs() ?: return false
        return nowMs >= expiry
    }

    fun remainingTtlMs(nowMs: Long = System.currentTimeMillis()): Long {
        val expiry = expiryTimestampMs() ?: return Long.MAX_VALUE
        return (expiry - nowMs).coerceAtLeast(0L)
    }

    companion object {
        const val STORY_TTL_MS = 86_400_000L
    }
}

@Keep
@IgnoreExtraProperties
data class StoryHighlight(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "Highlight",
    val coverUrl: String = "",
    val coverStoragePath: String? = null,
    val storyItems: List<StoryItem> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class VideoPost(
    val id: String = "",
    val userId: String = "",
    val authorName: String = "",
    val authorPhoto: String? = null,
    val caption: String = "",
    val mediaDataUrl: String? = null,
    val mediaStoragePath: String? = null,
    val thumbnailDataUrl: String? = null,
    val thumbnailStoragePath: String? = null,
    val mediaMimeType: String? = null,
    val mediaDurationSec: Long = 0L,
    val mediaByteSize: Long = 0L,
    val chunkCount: Long = 0L,
    val likedByUids: List<String> = emptyList(),
    val savedByUids: List<String> = emptyList(),
    val commentCount: Long = 0L,
    val isSponsored: Boolean = false,
    val sponsorCtaLabel: String = "Shop Now",
    val sponsorUrl: String = "",
    val sponsorBrandName: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FeedPost(
    val id: String = "",
    val postId: String = "",
    val userId: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val authorPhoto: String? = null,
    val caption: String = "",
    val mediaType: String = "NONE",
    val mediaDataUrl: String? = null,
    val mediaStoragePath: String? = null,
    val mediaUrl: String? = null,
    val mediaUrls: List<String> = emptyList(),
    val mediaStoragePaths: List<String> = emptyList(),
    val thumbnailDataUrl: String? = null,
    val thumbnailStoragePath: String? = null,
    val mediaMimeType: String? = null,
    val mediaDurationSec: Long = 0L,
    val mediaByteSize: Long = 0L,
    val chunkCount: Long = 0L,
    val likedByUids: List<String> = emptyList(),
    val likesCount: Long = 0L,
    val savedByUids: List<String> = emptyList(),
    val commentCount: Long = 0L,
    val commentsCount: Long = 0L,
    @get:PropertyName("isTestAccount") @field:PropertyName("isTestAccount") val isTestAccount: Boolean = false,
    val testCommunityId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun allPhotoUrls(): List<String> {
        val list = buildList {
            mediaUrls.forEach { url ->
                val clean = url.trim()
                if (clean.isNotBlank()) add(clean)
            }
            val single = (mediaDataUrl ?: mediaUrl)?.trim().orEmpty()
            if (single.isNotBlank()) {
                if (single.startsWith("data:image") || single.startsWith("http://", ignoreCase = true) || single.startsWith("https://", ignoreCase = true)) {
                    if (mediaType != "VIDEO" || single != thumbnailDataUrl) {
                        add(single)
                    }
                } else if (mediaType.equals("PHOTO", ignoreCase = true) && isEmpty()) {
                    add(single)
                }
            }
        }
        return list.distinct().take(6)
    }
}

@Keep
@IgnoreExtraProperties
data class FeedComment(
    @DocumentId val id: String = "",
    val postId: String = "",
    val userId: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val authorPhoto: String? = null,
    val text: String = "",
    val likedByUids: List<String> = emptyList(),
    val replyToCommentId: String? = null,
    val replyToAuthorName: String? = null,
    val replyToText: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserPresence(
    @DocumentId val id: String = "",
    val userId: String = "",
    val online: Boolean = false,
    val hideOnlineStatus: Boolean = false,
    @ServerTimestamp val lastSeenAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class BlockRecord(
    @DocumentId val id: String = "",
    val blockerUid: String = "",
    val blockedUid: String = "",
    val reason: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FcmTokenRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val token: String = "",
    val platform: String = "android",
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ReportRecord(
    @DocumentId val id: String = "",
    val reporterUid: String = "",
    val reportedUid: String = "",
    val reason: String = "",
    val details: String? = null,
    val sourceSurface: String = "PROFILE",
    val matchId: String? = null,
    val status: String = "OPEN",
    val resolvedBy: String? = null,
    val resolvedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ModerationNoticeRecord(
    @DocumentId val id: String = "",
    val targetUid: String = "",
    val moderatorUid: String = "",
    val contentType: String = "POST",
    val contentId: String = "",
    val contentPreview: String? = null,
    val reason: String = "",
    val details: String? = null,
    val read: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun contentTypeLabel(): String = when (contentType.uppercase()) {
        "REEL", "VIDEO" -> "reel"
        "STORY" -> "story"
        else -> "post"
    }
}

@Keep
@IgnoreExtraProperties
data class AdminActivityLogRecord(
    @DocumentId val id: String = "",
    val actorUid: String = "",
    val actorEmail: String = "",
    val action: String = "",
    val targetUid: String = "",
    val contentId: String = "",
    val contentType: String = "",
    val reason: String = "",
    val details: String? = null,
    val relatedReportId: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun actionLabel(): String = when (action.uppercase()) {
        "DELETE_POST" -> "Removed a post"
        "DELETE_REEL" -> "Removed a reel"
        "DELETE_STORY" -> "Removed a story"
        "RESOLVE_REPORT" -> "Resolved a report"
        "DISMISS_REPORT" -> "Dismissed a report"
        "SUSPEND_USER" -> "Suspended a member"
        "REINSTATE_USER" -> "Reinstated a member"
        "GRANT_VERIFICATION" -> "Granted Blue Tick"
        "REVOKE_VERIFICATION" -> "Revoked Blue Tick"
        else -> action
    }
}

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

data class BlockedUserItem(
    val blockedUid: String,
    val displayName: String,
    val reason: String? = null
)

data class ActiveMemberPresenceItem(
    val profile: PublicProfile,
    val presence: UserPresence,
    val isOnline: Boolean,
    val isRecentlyLeft: Boolean,
    val statusLabel: String
)

data class SuggestedFriendItem(
    val profile: PublicProfile,
    val sharedInterests: List<String>,
    val distanceKm: Double,
    val score: Int
)

enum class FriendStatus {
    NONE,
    OUTGOING_PENDING,
    INCOMING_PENDING,
    FRIENDS
}

data class DiscoveryCandidate(
    val profile: PublicProfile,
    val distanceKm: Double,
    val sharedGeoPrefixLength: Int = 0,
    val proximityMatchScore: Int = 0,
    val sharedInterests: List<String> = emptyList(),
    val matchReasons: List<String> = emptyList(),
    val distanceScore: Int = 0,
    val interestScore: Int = 0
)

data class MatchingCriteria(
    val currentUserId: String,
    val latitude: Double?,
    val longitude: Double?,
    val geoHash: String = "",
    val maxDistanceKm: Double = 50.0,
    val minAge: Int = 18,
    val maxAge: Int = 99,
    val interestedIn: String = "Everyone",
    val myInterests: List<String> = emptyList(),
    val excludedUserIds: Set<String> = emptySet(),
    val blockedUserIds: Set<String> = emptySet()
)

data class MatchThreadItem(
    val match: MatchRecord,
    val partnerId: String,
    val partnerProfile: PublicProfile?,
    val distanceKm: Double?
)

object KindredConstants {
    const val MAX_PROFILE_PHOTOS = 12
    const val ADMIN_EMAIL = "davidelvisaghamomwan@gmail.com"

    // Video dimensions for Instagram-style feed
    const val FEED_VIDEO_WIDTH = 1080
    const val FEED_VIDEO_HEIGHT = 1350
    const val FEED_VIDEO_ASPECT_RATIO = 4f / 5f

    val MODERATION_VIOLATION_REASONS = listOf(
        "Harassment or bullying",
        "Hate speech or discrimination",
        "Nudity or explicit content",
        "Spam, scam, or fraud",
        "Violence or dangerous behavior",
        "Misinformation or impersonation",
        "Other guideline violation"
    )

    val GENDER_OPTIONS = listOf("Woman", "Man", "Non-binary")
    val INTERESTED_IN_OPTIONS = listOf("Everyone", "Women", "Men", "Non-binary")

    val COUNTRY_CITIES: LinkedHashMap<String, List<String>> = linkedMapOf(
        "United States" to listOf("San Francisco", "New York", "Los Angeles", "Chicago", "Austin", "Seattle", "Miami"),
        "United Kingdom" to listOf("London", "Manchester", "Edinburgh", "Bristol", "Birmingham", "Leeds"),
        "Canada" to listOf("Toronto", "Vancouver", "Montreal", "Calgary", "Ottawa", "Halifax"),
        "Nigeria" to listOf("Lagos", "Abuja", "Port Harcourt", "Ibadan", "Enugu", "Kano"),
        "France" to listOf("Paris", "Lyon", "Marseille", "Bordeaux", "Nice", "Toulouse"),
        "Germany" to listOf("Berlin", "Munich", "Hamburg", "Frankfurt", "Cologne", "Stuttgart"),
        "Spain" to listOf("Madrid", "Barcelona", "Valencia", "Seville", "Bilbao", "Malaga"),
        "Italy" to listOf("Rome", "Milan", "Florence", "Naples", "Turin", "Bologna"),
        "Netherlands" to listOf("Amsterdam", "Rotterdam", "Utrecht", "The Hague", "Eindhoven"),
        "Australia" to listOf("Sydney", "Melbourne", "Brisbane", "Perth", "Adelaide"),
        "Japan" to listOf("Tokyo", "Osaka", "Kyoto", "Yokohama", "Fukuoka", "Sapporo"),
        "South Korea" to listOf("Seoul", "Busan", "Incheon", "Daegu", "Jeju"),
        "India" to listOf("Mumbai", "Bengaluru", "New Delhi", "Hyderabad", "Pune", "Chennai"),
        "Brazil" to listOf("São Paulo", "Rio de Janeiro", "Belo Horizonte", "Curitiba", "Florianópolis"),
        "Kenya" to listOf("Nairobi", "Mombasa", "Kisumu", "Nakuru", "Eldoret"),
        "South Africa" to listOf("Cape Town", "Johannesburg", "Durban", "Pretoria", "Stellenbosch"),
        "Ghana" to listOf("Accra", "Kumasi", "Tamale", "Takoradi", "Cape Coast"),
        "United Arab Emirates" to listOf("Dubai", "Abu Dhabi", "Sharjah", "Ajman"),
        "Singapore" to listOf("Central Singapore", "Marina Bay", "Orchard", "Tampines", "Jurong"),
        "Mexico" to listOf("Mexico City", "Guadalajara", "Monterrey", "Playa del Carmen", "Oaxaca")
    )

    val COUNTRY_OPTIONS: List<String> = COUNTRY_CITIES.keys.toList()

    fun citiesForCountry(country: String): List<String> {
        val exact = COUNTRY_CITIES[country.trim()]
        if (exact != null) return exact
        return COUNTRY_CITIES.entries
            .firstOrNull { it.key.equals(country.trim(), ignoreCase = true) }
            ?.value
            ?: emptyList()
    }

    val REPORT_REASONS = listOf(
        "Harassment or abusive behavior",
        "Spam, scam, or fake profile",
        "Inappropriate photos or explicit content",
        "Underage or misleading age",
        "Safety concern outside Kindred"
    )
}

enum class BlueTickPlan(
    val planId: String,
    val productId: String,
    val tier: String,
    val title: String,
    val defaultPriceDisplay: String,
    val billingPeriodLabel: String,
    val savingsBadge: String,
    val durationMs: Long,
    val features: List<String>
) {
    MONTHLY_BLUE(
        planId = "monthly_blue",
        productId = "kindred_verified_monthly",
        tier = "BLUE_MONTHLY",
        title = "Monthly Blue",
        defaultPriceDisplay = "$9.99 / mo",
        billingPeriodLabel = "Billed monthly",
        savingsBadge = "Flexible",
        durationMs = 31L * 24L * 60L * 60L * 1000L,
        features = listOf(
            "Verified Blue Tick across your profile, posts, reels & DMs",
            "Verified phone + live selfie authenticity seal",
            "Priority creator discovery placement"
        )
    ),
    QUARTERLY_BLUE(
        planId = "quarterly_blue",
        productId = "kindred_verified_quarterly",
        tier = "BLUE_QUARTERLY",
        title = "Quarterly Plus",
        defaultPriceDisplay = "$24.99 / 3 mo",
        billingPeriodLabel = "Billed every 3 months",
        savingsBadge = "Save 17%",
        durationMs = 93L * 24L * 60L * 60L * 1000L,
        features = listOf(
            "Everything in Monthly Blue for 3 months",
            "Verified creator trust signal in Explore & messages",
            "Proactive impersonation monitoring"
        )
    ),
    ANNUAL_BLUE(
        planId = "annual_blue",
        productId = "kindred_verified_annual",
        tier = "BLUE_ANNUAL",
        title = "Annual Creator",
        defaultPriceDisplay = "$79.99 / yr",
        billingPeriodLabel = "Billed yearly",
        savingsBadge = "Best Value • Save 33%",
        durationMs = 366L * 24L * 60L * 60L * 1000L,
        features = listOf(
            "Full year of Blue Tick creator verification",
            "Highest impersonation protection & support priority",
            "Lowest monthly rate across Kindred"
        )
    ),
    STARTER_EUR199(
        planId = "starter_eur199",
        productId = "kindred_verified_eur199",
        tier = "BLUE_STARTER",
        title = "Blue Tick Creator",
        defaultPriceDisplay = "€1.99",
        billingPeriodLabel = "Billed monthly",
        savingsBadge = "€1.99",
        durationMs = 31L * 24L * 60L * 60L * 1000L,
        features = listOf(
            "Verified Blue Tick across profile, posts, reels & DMs",
            "Verified phone + live selfie authenticity seal",
            "Priority creator discovery placement"
        )
    );

    companion object {
        fun fromPlanId(planId: String?): BlueTickPlan =
            entries.firstOrNull { it.planId.equals(planId?.trim(), ignoreCase = true) } ?: MONTHLY_BLUE

        fun fromProductId(productId: String?): BlueTickPlan? =
            entries.firstOrNull { it.productId.equals(productId?.trim(), ignoreCase = true) }

        fun fromTier(tier: String?): BlueTickPlan =
            entries.firstOrNull { it.tier.equals(tier?.trim(), ignoreCase = true) } ?: MONTHLY_BLUE
    }
}

@Keep
@IgnoreExtraProperties
data class ProfileVerificationRecord(
    @DocumentId val id: String = "current",
    val userId: String = "",
    val phoneNumberMasked: String = "",
    val phoneVerified: Boolean = false,
    val phoneVerifiedAt: Timestamp? = null,
    val selfieDataUrl: String? = null,
    val selfieStoragePath: String? = null,
    val selfieCaptured: Boolean = false,
    val selfieCapturedAt: Timestamp? = null,
    val planId: String = "",
    val planTitle: String = "",
    val planPriceDisplay: String = "",
    val billingProductId: String = "",
    val billingPurchaseToken: String = "",
    val billingOrderId: String = "",
    val paymentStatus: String = "NONE",
    val verificationStatus: String = "UNVERIFIED",
    val verifiedTier: String = "",
    val reviewNotes: String = "",
    val paidUntilMs: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val isFullyVerified: Boolean
        get() = verificationStatus == "VERIFIED" &&
            phoneVerified &&
            selfieCaptured
}

@Keep
data class StoryCommentRecord(
    val id: String = "",
    val storyId: String = "",
    val userId: String = "",
    val authorName: String = "",
    val authorPhotoUrl: String? = null,
    val text: String = "",
    val createdAt: Timestamp? = null
)

@Keep
data class CoinWalletRecord(
    val userId: String = "",
    val balance: Long = 0L,
    val totalEarned: Long = 0L,
    val totalSpent: Long = 0L,
    val updatedAtMs: Long = 0L
)

@Keep
data class CoinTransactionRecord(
    val id: String = "",
    val userId: String = "",
    val amount: Long = 0L,
    val transactionType: String = "",
    val referenceId: String = "",
    val note: String = "",
    val createdAtMs: Long = 0L
)

@Keep
data class GiftRecord(
    val id: String = "",
    val senderUid: String = "",
    val recipientUid: String = "",
    val giftCode: String = "",
    val giftName: String = "",
    val coinCost: Long = 0L,
    val contextType: String = "PROFILE",
    val contextId: String = "",
    val message: String = "",
    val createdAtMs: Long = 0L
)


package com.example.notifications

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.example.communication.CallRingtoneController
import com.example.data.KindredD1ApiClient
import com.example.model.CallSession
import com.example.model.FeedPost
import com.example.model.FollowRecord
import com.example.model.MatchRecord
import com.example.model.StoryItem
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Background notification and 24-hour story expiry service backed by Cloudflare D1
 * ([KindredD1ApiClient]) with zero Firestore dependency.
 */
class KindredBackgroundService : Service() {
    private val d1Api by lazy { KindredD1ApiClient() }
    private val displayNameCache = ConcurrentHashMap<String, String>()

    private val activeRingingCallIds = mutableSetOf<String>()
    private val knownLastMessageMs = mutableMapOf<String, Long>()
    private var matchesInitialized = false

    private val knownPostLikes = mutableMapOf<String, Long>()
    private var postsInitialized = false

    private val initializedCommentPosts = mutableSetOf<String>()
    private val seenCommentIds = mutableSetOf<String>()

    private val seenFollowIds = mutableSetOf<String>()
    private var followsInitialized = false
    private val serviceStartTimeMs = System.currentTimeMillis()

    private val trackedStories = mutableListOf<StoryItem>()
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(
        serviceJob + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            Log.w(TAG, "Background service scope error", t)
        }
    )
    private var pollingJob: Job? = null
    private var storyExpiryTimerJob: Job? = null
    private var ringtoneController: CallRingtoneController? = null

    @Volatile
    private var isForegroundPromoted: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        KindredNotificationHelper.ensureChannels(this)
        ringtoneController = runCatching { CallRingtoneController(applicationContext) }.getOrNull()
    }

    private fun promoteToForegroundSafely() {
        if (isForegroundPromoted) return
        if (Build.VERSION.SDK_INT >= 31) {
            return
        }
        val notification = KindredNotificationHelper.buildBackgroundServiceNotification(this)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    KindredNotificationHelper.NOTIFICATION_ID_BACKGROUND_SERVICE,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(
                    KindredNotificationHelper.NOTIFICATION_ID_BACKGROUND_SERVICE,
                    notification
                )
            }
            isForegroundPromoted = true
        }.onFailure { err ->
            Log.w(TAG, "Background sync listener staying non-foreground: ${err.message}", err)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val startedViaFgsApi = intent?.getBooleanExtra(EXTRA_STARTED_AS_FOREGROUND, false) == true
        if (startedViaFgsApi) {
            runCatching { promoteToForegroundSafely() }
        }
        stopSelf()
        return START_NOT_STICKY
    }

    private fun startD1SyncLoop(uid: String) {
        if (pollingJob?.isActive == true) return
        pollingJob = serviceScope.launch {
            while (isActive) {
                if (Firebase.auth.currentUser?.uid != uid) break
                runCatching {
                    val conversations = d1Api.getConversations().getOrDefault(emptyList())
                    handleMatchMessagesUpdate(uid, conversations)

                    val activeCalls = d1Api.getActiveCalls().getOrDefault(emptyList())
                    handleCallSessionsUpdate(uid, activeCalls)

                    val (myPosts, _) = d1Api.getFeedPosts(limit = 15, offset = 0, userId = uid)
                        .getOrDefault(emptyList<FeedPost>() to false)
                    handleMyPostsLikesUpdate(uid, myPosts)
                    checkNewPostComments(uid, myPosts)

                    val follows = d1Api.getFollows(scope = "followers").getOrDefault(emptyList())
                    handleFollowsUpdate(uid, follows)

                    val stories = d1Api.getStories().getOrDefault(emptyList())
                    val myStories = stories.filter { it.userId == uid }
                    synchronized(trackedStories) {
                        trackedStories.clear()
                        trackedStories.addAll(myStories)
                    }
                    rescheduleStoryExpiryTimer()
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "Background D1 sync tick failed", err)
                }
                delay(SYNC_POLL_INTERVAL_MS)
            }
        }
    }

    private fun rescheduleStoryExpiryTimer() {
        storyExpiryTimerJob?.cancel()
        storyExpiryTimerJob = serviceScope.launch {
            while (isActive) {
                val snapshotCopy = synchronized(trackedStories) { trackedStories.toList() }
                val nowMs = System.currentTimeMillis()
                val expired = snapshotCopy.filter { it.id.isNotBlank() && it.isExpiredAt(nowMs) }
                if (expired.isNotEmpty()) {
                    runCatching { d1Api.purgeExpiredStories() }
                        .onFailure { err -> Log.w(TAG, "Failed to purge expired D1 stories", err) }
                }
                val nextWaitMs = snapshotCopy
                    .filter { !it.isExpiredAt(nowMs) }
                    .mapNotNull { it.remainingTtlMs(nowMs).takeIf { rem -> rem < Long.MAX_VALUE } }
                    .minOrNull()
                    ?.coerceIn(5_000L, 15 * 60_000L)
                    ?: (15 * 60_000L)
                delay(nextWaitMs)
            }
        }
    }

    private suspend fun resolveDisplayName(targetUid: String, fallback: String): String {
        displayNameCache[targetUid]?.let { return it }
        val resolved = d1Api.getPublicProfile(targetUid).getOrNull()?.displayName
            ?.takeIf { it.isNotBlank() }
        if (resolved != null) {
            displayNameCache[targetUid] = resolved
            return resolved
        }
        return fallback
    }

    private suspend fun handleMatchMessagesUpdate(uid: String, records: List<MatchRecord>) {
        if (!matchesInitialized) {
            records.forEach { m ->
                knownLastMessageMs[m.id] = m.lastMessageAt?.toDate()?.time ?: 0L
            }
            if (records.isNotEmpty()) {
                matchesInitialized = true
            }
            return
        }

        for (match in records) {
            val msgMs = match.lastMessageAt?.toDate()?.time ?: 0L
            val prevMs = knownLastMessageMs[match.id] ?: 0L
            if (msgMs <= serviceStartTimeMs) {
                knownLastMessageMs[match.id] = maxOf(prevMs, msgMs)
                continue
            }
            if (msgMs > prevMs) {
                knownLastMessageMs[match.id] = msgMs
                val senderId = match.lastMessageSenderId
                if (!senderId.isNullOrBlank() &&
                    senderId != uid &&
                    !KindredNotificationHelper.shouldSuppressForegroundMessageNotification(match.id)
                ) {
                    val previewText = match.lastMessageText?.takeIf { it.isNotBlank() } ?: "Sent you a new message"
                    val senderName = resolveDisplayName(senderId, "Kindred Member")
                    KindredNotificationHelper.showMessageNotification(
                        context = this,
                        matchId = match.id,
                        senderName = senderName,
                        messageText = previewText
                    )
                }
            }
        }
    }

    private fun handleMyPostsLikesUpdate(uid: String, myPosts: List<FeedPost>) {
        if (!postsInitialized) {
            myPosts.forEach { post ->
                val count = maxOf(post.likesCount, post.likedByUids.size.toLong())
                knownPostLikes[post.id] = count
            }
            postsInitialized = true
            return
        }

        for (post in myPosts) {
            val prevCount = knownPostLikes[post.id]
            val currentCount = maxOf(post.likesCount, post.likedByUids.size.toLong())
            knownPostLikes[post.id] = currentCount
            if (prevCount != null && currentCount > prevCount && post.userId == uid) {
                KindredNotificationHelper.showPostLikeNotification(
                    context = this,
                    postId = post.id,
                    likerName = "Someone",
                    postPreview = post.caption
                )
            }
        }
    }

    private suspend fun checkNewPostComments(uid: String, myPosts: List<FeedPost>) {
        val trackedPostIds = myPosts.take(15).map { it.id }.toSet()
        initializedCommentPosts.retainAll(trackedPostIds)

        for (postId in trackedPostIds) {
            val comments = d1Api.getFeedPostComments(postId).getOrDefault(emptyList())
            if (postId !in initializedCommentPosts) {
                comments.forEach { seenCommentIds += it.id }
                initializedCommentPosts += postId
                continue
            }
            for (comment in comments) {
                val createdAtMs = comment.createdAt?.toDate()?.time ?: 0L
                if (createdAtMs <= serviceStartTimeMs) {
                    seenCommentIds += comment.id
                    continue
                }
                if (seenCommentIds.add(comment.id) && comment.userId != uid) {
                    val commenterName = comment.authorName.ifBlank { "Kindred Member" }
                    KindredNotificationHelper.showPostCommentNotification(
                        context = this,
                        postId = postId,
                        commenterName = commenterName,
                        commentText = comment.text
                    )
                }
            }
        }
    }

    private suspend fun handleFollowsUpdate(uid: String, follows: List<FollowRecord>) {
        if (!followsInitialized) {
            follows.forEach { seenFollowIds += it.id }
            if (follows.isNotEmpty()) {
                followsInitialized = true
            }
            return
        }

        for (follow in follows) {
            val createdAtMs = follow.createdAt?.toDate()?.time ?: 0L
            if (createdAtMs <= serviceStartTimeMs) {
                seenFollowIds += follow.id
                continue
            }
            if (seenFollowIds.add(follow.id) && follow.followerUid != uid) {
                val followerName = resolveDisplayName(
                    follow.followerUid,
                    follow.followerName.ifBlank { "Kindred Member" }
                )
                KindredNotificationHelper.showSocialNotification(
                    context = this,
                    title = "New Follower",
                    body = "$followerName started following you.",
                    notificationType = KindredNotificationHelper.TYPE_NEW_FOLLOWER,
                    tagKey = "follow_${follow.followerUid}"
                )
            }
        }
    }

    private suspend fun handleCallSessionsUpdate(uid: String, sessions: List<CallSession>) {
        val now = System.currentTimeMillis()
        val ringingForMe = sessions.filter { session ->
            if (session.status != "RINGING" || session.calleeUid != uid) return@filter false
            val callCreatedAtMs = session.createdAt?.toDate()?.time ?: 0L
            !(callCreatedAtMs > 0L && (now - callCreatedAtMs) > 60_000L)
        }
        val ringingIdsNow = ringingForMe.map { it.id }.toSet()

        val staleIds = activeRingingCallIds - ringingIdsNow
        staleIds.forEach { oldCallId ->
            activeRingingCallIds.remove(oldCallId)
            KindredNotificationHelper.cancelIncomingCallNotification(this, oldCallId)
        }
        if (ringingForMe.isEmpty()) {
            ringtoneController?.stopAll()
        }

        for (session in ringingForMe) {
            if (activeRingingCallIds.add(session.id)) {
                val callerName = resolveDisplayName(session.callerUid, "Kindred Member")
                KindredNotificationHelper.showIncomingCallNotification(
                    context = this,
                    matchId = session.matchId,
                    callId = session.id,
                    callerName = callerName,
                    callType = session.callType
                )
                if (KindredNotificationHelper.activeMatchIdInForeground != session.matchId) {
                    ringtoneController?.startIncomingRing()
                }
            }
        }
    }

    override fun onDestroy() {
        pollingJob?.cancel()
        pollingJob = null
        storyExpiryTimerJob?.cancel()
        storyExpiryTimerJob = null
        serviceScope.cancel()
        synchronized(trackedStories) { trackedStories.clear() }
        displayNameCache.clear()
        activeRingingCallIds.clear()
        knownLastMessageMs.clear()
        knownPostLikes.clear()
        initializedCommentPosts.clear()
        seenCommentIds.clear()
        seenFollowIds.clear()
        ringtoneController?.release()
        ringtoneController = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KindredBgService"
        private const val SYNC_POLL_INTERVAL_MS = 15_000L
        private const val PREFS_NAME = "kindred_background_sync"
        private const val KEY_ENABLED = "background_listener_enabled"
        private const val EXTRA_STARTED_AS_FOREGROUND = "extra_started_as_foreground"

        fun isEnabled(context: Context): Boolean {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)
        }

        fun setEnabled(context: Context, enabled: Boolean) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
            if (enabled) {
                startIfEnabled(context, fromForeground = true)
            } else {
                stop(context)
            }
        }

        fun startIfEnabled(context: Context, fromForeground: Boolean = true) {
            // Disabled: Push notifications are handled via KindredMessagingService (FCM),
            // and in-app updates are handled via ViewModel Cloudflare D1 pollers.
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, KindredBackgroundService::class.java)
                )
            }
        }
    }
}

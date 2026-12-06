package com.example.ui.components

import android.net.Uri
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.model.PublicProfile
import com.example.model.StoryItem
import com.example.ui.theme.CoralRose
import com.example.util.PreparedVideoUpload
import com.example.util.MediaImageHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.sin
import kotlin.random.Random

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState

private val InstagramStoryGradient = Brush.sweepGradient(
    listOf(
        Color(0xFFFBAA47),
        Color(0xFFD91A46),
        Color(0xFFA60F93),
        Color(0xFF833AB4),
        Color(0xFF4F5BD5),
        Color(0xFFFBAA47)
    )
)

private val ViewedStoryGrayBrush = Brush.linearGradient(
    listOf(
        Color(0xFFC7C7CC),
        Color(0xFFC7C7CC)
    )
)

fun orderStoriesGroupedByAuthor(
    stories: List<StoryItem>,
    currentUserId: String,
    nowMs: Long = System.currentTimeMillis()
): List<StoryItem> {
    if (stories.isEmpty()) return emptyList()
    val nonExpired = stories.filter { !it.isExpiredAt(nowMs) }
    if (nonExpired.isEmpty()) return emptyList()

    fun storyChronoKey(story: StoryItem): Long =
        story.createdAt?.toDate()?.time
            ?: story.expiresAtMs.takeIf { it > StoryItem.STORY_TTL_MS }?.minus(StoryItem.STORY_TTL_MS)
            ?: 0L

    val grouped = nonExpired.groupBy { it.userId }
    val ordered = mutableListOf<StoryItem>()

    grouped[currentUserId]?.let { mine ->
        ordered.addAll(mine.sortedBy(::storyChronoKey))
    }

    val otherEntries = grouped.entries
        .filter { it.key != currentUserId }
        .sortedWith(
            compareBy<Map.Entry<String, List<StoryItem>>> { (_, items) ->
                items.all { currentUserId in it.viewerUids }
            }.thenByDescending { (_, items) ->
                items.maxOfOrNull(::storyChronoKey) ?: 0L
            }
        )

    otherEntries.forEach { (_, items) ->
        ordered.addAll(items.sortedBy(::storyChronoKey))
    }
    return ordered
}

internal fun formatStoryAgeLabel(
    story: StoryItem,
    nowMs: Long = System.currentTimeMillis()
): String {
    val createdMs = story.createdAt?.toDate()?.time?.takeIf { it > 0L }
        ?: story.expiresAtMs.takeIf { it > StoryItem.STORY_TTL_MS }?.minus(StoryItem.STORY_TTL_MS)
        ?: return ""
    val elapsedMs = (nowMs - createdMs).coerceAtLeast(0L)
    val mins = elapsedMs / 60_000L
    val hours = elapsedMs / 3_600_000L
    return when {
        mins < 1L -> "Just now"
        hours < 1L -> "${mins}m"
        else -> "${hours.coerceAtMost(23L)}h"
    }
}

private data class StoryAuthorTrayItem(
    val authorId: String,
    val authorName: String,
    val authorPhoto: String?,
    val targetStoryIndex: Int,
    val allViewed: Boolean,
    val representativeStoryId: String
)

@Composable
fun StoriesTrayRow(
    myProfile: PublicProfile?,
    stories: List<StoryItem>,
    currentUserId: String,
    onOpenStory: (Int) -> Unit,
    onPostPhotoStory: (photoDataUrl: String, caption: String, onComplete: (Boolean) -> Unit) -> Unit,
    onPostVideoStory: (prepared: PreparedVideoUpload, caption: String, onComplete: (Boolean) -> Unit) -> Unit,
    uploadProgress: Float? = null,
    onPostPhotoStoryWithResult: ((photoDataUrl: String, caption: String, onComplete: (Boolean, String?) -> Unit) -> Unit)? = null,
    onPostVideoStoryWithResult: ((prepared: PreparedVideoUpload, caption: String, onComplete: (Boolean, String?) -> Unit) -> Unit)? = null,
    onOpenVideoFeed: () -> Unit = {},
    onStatusMessage: (String) -> Unit = {},
    /**
     * Opens the shared media picker for a new Story. When the host supplies this, the tray uses the
     * same picker as the Create sheet instead of the in-app camera studio; without it the studio
     * stays reachable so the tray works on its own (e.g. in previews and tests).
     */
    onCreateStory: (() -> Unit)? = null,
    onLoadMoreStories: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showCreateStoryStudio by remember { mutableStateOf(false) }
    var showFallbackStoryPicker by remember { mutableStateOf(false) }
    var fallbackStoryMedia by remember { mutableStateOf<List<com.example.model.KindredMediaItem>>(emptyList()) }
    val openStoryComposer: () -> Unit = {
        val hostComposer = onCreateStory
        if (hostComposer != null) {
            hostComposer()
        } else {
            fallbackStoryMedia = emptyList()
            showFallbackStoryPicker = true
        }
    }

    val myStories = remember(stories, currentUserId) { stories.filter { it.userId == currentUserId } }
    val trayContext = LocalContext.current
    val mutedStoryAuthorIds = remember(stories, currentUserId) {
        trayContext.getSharedPreferences("kindred_story_preferences", android.content.Context.MODE_PRIVATE)
            .getStringSet("muted_authors_$currentUserId", mutableSetOf<String>()).orEmpty().toSet()
    }
    val myTargetStoryIndex = remember(stories, currentUserId) {
        val unviewedMine = stories.indexOfFirst { it.userId == currentUserId && currentUserId !in it.viewerUids }
        if (unviewedMine >= 0) unviewedMine else stories.indexOfFirst { it.userId == currentUserId }
    }
    val hasMyStory = myTargetStoryIndex >= 0
    val isMyStoryAllViewed = hasMyStory && myStories.all { currentUserId in it.viewerUids }

    val otherStoryAuthors = remember(stories, currentUserId, mutedStoryAuthorIds) {
        val authorMap = linkedMapOf<String, MutableList<Pair<Int, StoryItem>>>()
        stories.forEachIndexed { index, story ->
            if (story.userId != currentUserId && story.userId !in mutedStoryAuthorIds) {
                authorMap.getOrPut(story.userId) { mutableListOf() }.add(index to story)
            }
        }
        authorMap.map { (uid, storyPairs) ->
            val unviewedPair = storyPairs.firstOrNull { currentUserId !in it.second.viewerUids }
            val targetPair = unviewedPair ?: storyPairs.first()
            val allViewed = storyPairs.all { currentUserId in it.second.viewerUids }
            val repStory = storyPairs.first().second
            StoryAuthorTrayItem(
                authorId = uid,
                authorName = repStory.authorName.ifBlank { "Member" },
                authorPhoto = repStory.authorPhoto,
                targetStoryIndex = targetPair.first,
                allViewed = allViewed,
                representativeStoryId = repStory.id
            )
        }.sortedBy { it.allViewed }
    }

    val storiesListState = rememberLazyListState()
    LaunchedEffect(storiesListState, otherStoryAuthors.size) {
        snapshotFlow {
            val lastVisible = storiesListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = storiesListState.layoutInfo.totalItemsCount
            lastVisible to total
        }.collect { (lastVisible, total) ->
            if (total > 1 && lastVisible >= total - 3) onLoadMoreStories()
        }
    }

    LazyRow(
        state = storiesListState,
        modifier = modifier
            .fillMaxWidth()
            .testTag("stories_tray_row"),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // First item: "Your Story" with + badge
        item(key = "add_story_ring") {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(74.dp)
                    .clickable {
                        if (hasMyStory) {
                            onOpenStory(myTargetStoryIndex)
                        } else {
                            openStoryComposer()
                        }
                    }
                    .testTag("add_story_button")
            ) {
                Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(70.dp)
                            .then(
                                if (hasMyStory) {
                                    Modifier
                                        .border(
                                            width = if (isMyStoryAllViewed) 1.5.dp else 2.5.dp,
                                            brush = if (isMyStoryAllViewed) ViewedStoryGrayBrush else InstagramStoryGradient,
                                            shape = CircleShape
                                        )
                                        .padding(2.5.dp)
                                        .border(2.dp, Color.White, CircleShape)
                                        .padding(2.dp)
                                } else {
                                    Modifier.padding(2.dp)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        ProfileAvatarImage(
                            photoDataUrl = myProfile?.photoDataUrl,
                            displayName = myProfile?.displayName ?: "You",
                            seed = myProfile?.avatarSeed ?: currentUserId,
                            modifier = Modifier.fillMaxSize(),
                            shape = CircleShape,
                            initialsFontSizeSp = 20
                        )
                    }

                    // Circular + badge on bottom right
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF0095F6),
                        border = BorderStroke(2.dp, Color.White),
                        modifier = Modifier
                            .size(24.dp)
                            .align(Alignment.BottomEnd)
                            .clickable { openStoryComposer() }
                            .testTag("your_story_plus_badge")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = "Add story",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = "Your Story",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasMyStory && !isMyStoryAllViewed) Color(0xFF111111) else Color(0xFF737373),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Active stories for other users
        items(otherStoryAuthors, key = { it.authorId }) { authorGroup ->
            val seen = authorGroup.allViewed
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(74.dp)
                    .clickable { onOpenStory(authorGroup.targetStoryIndex) }
                    .testTag("story_ring_${authorGroup.representativeStoryId}")
            ) {
                Box(
                    modifier = Modifier
                        .size(70.dp)
                        .border(
                            width = if (seen) 1.5.dp else 2.5.dp,
                            brush = if (seen) ViewedStoryGrayBrush else InstagramStoryGradient,
                            shape = CircleShape
                        )
                        .padding(2.5.dp)
                        .border(2.dp, Color.White, CircleShape)
                        .padding(2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ProfileAvatarImage(
                        photoDataUrl = authorGroup.authorPhoto,
                        displayName = authorGroup.authorName,
                        seed = authorGroup.authorId,
                        modifier = Modifier.fillMaxSize(),
                        shape = CircleShape,
                        initialsFontSizeSp = 20
                    )
                }
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = authorGroup.authorName,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (seen) Color(0xFF737373) else Color(0xFF111111),
                    fontWeight = if (seen) FontWeight.Normal else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    if (showFallbackStoryPicker) {
        KindredMediaPicker(
            mode = com.example.model.MediaPickerMode.STORY,
            maxSelection = 1,
            onDismiss = { showFallbackStoryPicker = false },
            onMediaSelected = { items ->
                showFallbackStoryPicker = false
                fallbackStoryMedia = com.example.model.StoryMediaHandoff.toStudio(items)
                showCreateStoryStudio = true
            }
        )
    }

    if (showCreateStoryStudio) {
        CreateStoryStudioDialog(
            myProfile = myProfile,
            currentUserId = currentUserId,
            uploadProgress = uploadProgress,
            onPostPhotoStory = onPostPhotoStory,
            onPostVideoStory = onPostVideoStory,
            onPostPhotoStoryWithResult = onPostPhotoStoryWithResult,
            onPostVideoStoryWithResult = onPostVideoStoryWithResult,
            onStatusMessage = onStatusMessage,
            initialMedia = fallbackStoryMedia,
            onDismiss = {
                showCreateStoryStudio = false
                fallbackStoryMedia = emptyList()
            },
            onCancelToMediaPicker = {
                showCreateStoryStudio = false
                fallbackStoryMedia = emptyList()
                val hostComposer = onCreateStory
                if (hostComposer != null) hostComposer() else showFallbackStoryPicker = true
            }
        )
    }
}

private data class FloatingStoryReaction(
    val id: Long,
    val emoji: String,
    val startXFraction: Float,
    val swayAmount: Float,
    val targetHeight: Float,
    val baseScale: Float,
    val animatable: Animatable<Float, AnimationVector1D> = Animatable(0f)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoryViewerDialog(
    stories: List<StoryItem>,
    initialIndex: Int,
    currentUserId: String,
    profilesByUid: Map<String, PublicProfile> = emptyMap(),
    resolveVideoFile: suspend (StoryItem) -> Result<File>,
    onMarkViewed: (String) -> Unit,
    onDeleteStory: (String) -> Unit,
    onOpenAuthorProfile: (String) -> Unit,
    onReplyToStory: ((authorUid: String, replyText: String) -> Unit)? = null,
    onReplyToStoryWithReference: ((story: StoryItem, replyText: String) -> Unit)? = null,
    onToggleStoryLike: (storyId: String, currentlyLiked: Boolean) -> Unit = { _, _ -> },
    onReportStory: (StoryItem) -> Unit = {},
    isModerator: Boolean = false,
    onModeratorDeleteStory: ((story: StoryItem, reason: String, details: String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    LaunchedEffect(stories.isEmpty()) {
        if (stories.isEmpty()) {
            onDismiss()
        }
    }
    if (stories.isEmpty()) {
        return
    }
    var activeIndex by remember(initialIndex) {
        mutableIntStateOf(initialIndex.coerceIn(0, stories.lastIndex))
    }
    val safeActiveIndex = activeIndex.coerceIn(0, stories.lastIndex)
    val context = LocalContext.current
    var previousStoryIndex by remember(initialIndex) { mutableIntStateOf(safeActiveIndex) }
    val storySlideOffset = remember { Animatable(0f) }
    LaunchedEffect(safeActiveIndex) {
        if (safeActiveIndex != previousStoryIndex) {
            val direction = if (safeActiveIndex > previousStoryIndex) 1f else -1f
            previousStoryIndex = safeActiveIndex
            storySlideOffset.snapTo(direction * 0.08f)
            storySlideOffset.animateTo(0f, tween(220))
        }
    }
    var mutedStoryAuthorIds by remember(currentUserId) {
        mutableStateOf(
            context.getSharedPreferences("kindred_story_preferences", android.content.Context.MODE_PRIVATE)
                .getStringSet("muted_authors_$currentUserId", mutableSetOf<String>()).orEmpty().toSet()
        )
    }
    val story = stories[safeActiveIndex]
    val storyAuthorProfile = profilesByUid[story.userId]
    val storyHeaderName = storyAuthorProfile?.username?.trim()?.takeIf { it.isNotBlank() }?.let { "@$it" }
        ?: story.authorName.ifBlank { "Member" }
    val storyHeaderPhoto = storyAuthorProfile?.activeProfilePhotoUrl() ?: story.authorPhoto
    val isOwner = currentUserId.isNotBlank() && story.userId == currentUserId
    var optimisticStoryLike by remember(story.id) { mutableStateOf<Boolean?>(null) }
    val isStoryLiked = optimisticStoryLike ?: (currentUserId in story.likedByUids)
    LaunchedEffect(story.likedByUids) {
        if (optimisticStoryLike == (currentUserId in story.likedByUids)) optimisticStoryLike = null
    }
    val storyLikeScale = remember { Animatable(1f) }
    LaunchedEffect(isStoryLiked) {
        if (isStoryLiked) {
            storyLikeScale.snapTo(0.78f)
            storyLikeScale.animateTo(1f, tween(220))
        }
    }

    // Determine contiguous author story block for clean Instagram-style segmented progress bars
    var authorBlockStart = safeActiveIndex
    while (authorBlockStart > 0 && stories[authorBlockStart - 1].userId == story.userId) {
        authorBlockStart--
    }
    var authorBlockEnd = safeActiveIndex
    while (authorBlockEnd < stories.lastIndex && stories[authorBlockEnd + 1].userId == story.userId) {
        authorBlockEnd++
    }

    var resolvedVideo by remember(story.id) { mutableStateOf<File?>(null) }
    var isLoadingVideo by remember(story.id) { mutableStateOf(false) }
    var activeVideoView by remember { mutableStateOf<VideoView?>(null) }
    var videoProgress by remember(story.id, safeActiveIndex) { mutableFloatStateOf(0f) }

    var isHeldPaused by remember { mutableStateOf(false) }
    var showStoryOptions by remember(story.id) { mutableStateOf(false) }
    val isStoryMutedForSession = story.userId in mutedStoryAuthorIds
    var isReplyFocused by remember(story.id) { mutableStateOf(false) }
    var showDeleteConfirm by remember(story.id) { mutableStateOf(false) }
    var showModeratorDeleteDialog by remember(story.id) { mutableStateOf(false) }
    var showViewerListSheet by remember { mutableStateOf(false) }
    var replyDraft by remember(story.id) { mutableStateOf("") }
    var isSendingReply by remember(story.id) { mutableStateOf(false) }
    var selectedReactionEmoji by remember(story.id) { mutableStateOf<String?>(null) }
    var feedbackPillMessage by remember(story.id) { mutableStateOf<String?>(null) }
    val isStoryPaused = isHeldPaused ||
        isReplyFocused ||
        replyDraft.isNotBlank() ||
        showDeleteConfirm ||
        showModeratorDeleteDialog ||
        showViewerListSheet

    val latestSafeIndex by rememberUpdatedState(safeActiveIndex)
    val latestLastIndex by rememberUpdatedState(stories.lastIndex)
    val latestIsPaused by rememberUpdatedState(isStoryPaused)
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    val scope = rememberCoroutineScope()
    var floatingReactions by remember { mutableStateOf<List<FloatingStoryReaction>>(emptyList()) }
    val quickReactionEmojis = remember { listOf("❤️", "🔥", "😂", "😮", "😢", "👏") }

    LaunchedEffect(safeActiveIndex, mutedStoryAuthorIds) {
        if (story.userId in mutedStoryAuthorIds) {
            val nextIndex = (authorBlockEnd + 1..stories.lastIndex).firstOrNull { stories[it].userId !in mutedStoryAuthorIds }
            if (nextIndex != null) activeIndex = nextIndex else onDismiss()
        }
    }

    LaunchedEffect(feedbackPillMessage) {
        if (feedbackPillMessage != null) {
            delay(1600L)
            feedbackPillMessage = null
        }
    }

    fun triggerQuickReaction(emoji: String) {
        if (story.isExpiredAt()) {
            feedbackPillMessage = "Cannot reply to expired story"
            return
        }
        selectedReactionEmoji = emoji
        feedbackPillMessage = "Reacted $emoji"
        if (onReplyToStoryWithReference != null) onReplyToStoryWithReference.invoke(story, emoji) else onReplyToStory?.invoke(story.userId, emoji)
        val newParticles = (0 until 8).map { index ->
            FloatingStoryReaction(
                id = System.nanoTime() + index + Random.nextInt(1000),
                emoji = emoji,
                startXFraction = 0.15f + (Random.nextFloat() * 0.7f),
                swayAmount = (Random.nextFloat() - 0.5f) * 110f,
                targetHeight = 440f + (Random.nextFloat() * 300f),
                baseScale = 0.95f + (Random.nextFloat() * 0.65f),
                animatable = Animatable(0f)
            )
        }
        floatingReactions = floatingReactions + newParticles
        newParticles.forEachIndexed { i, particle ->
            scope.launch {
                delay(i * 35L)
                particle.animatable.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = 1350 + Random.nextInt(300),
                        easing = FastOutSlowInEasing
                    )
                )
                floatingReactions = floatingReactions.filter { it.id != particle.id }
            }
        }
    }

    val storyDurationMs = 5000L
    val timerStepMs = 50L
    var elapsedMs by remember(story.id, safeActiveIndex) { mutableLongStateOf(0L) }

    LaunchedEffect(story.id, safeActiveIndex) {
        elapsedMs = 0L
        videoProgress = 0f
        if (story.id.isNotBlank() && currentUserId.isNotBlank() && currentUserId != story.userId) {
            onMarkViewed(story.id)
        }
        if (story.mediaType == "VIDEO") {
            isLoadingVideo = true
            resolvedVideo = resolveVideoFile(story).getOrNull()
            isLoadingVideo = false
        } else {
            resolvedVideo = null
            isLoadingVideo = false
        }
    }

    // Photo story (or unavailable-video fallback) timer loop that pauses on hold/reply/dialog
    LaunchedEffect(story.id, safeActiveIndex, isStoryPaused, isLoadingVideo, resolvedVideo) {
        val shouldRunFallbackTimer = story.mediaType != "VIDEO" || (!isLoadingVideo && resolvedVideo == null)
        if (shouldRunFallbackTimer && !isStoryPaused) {
            while (elapsedMs < storyDurationMs) {
                delay(timerStepMs)
                if (!isStoryPaused) {
                    elapsedMs += timerStepMs
                }
            }
            if (safeActiveIndex < stories.lastIndex) {
                activeIndex = safeActiveIndex + 1
            } else {
                onDismiss()
            }
        }
    }

    // Video story progress bar ticker & pause/resume sync
    LaunchedEffect(story.id, safeActiveIndex, isStoryPaused, activeVideoView) {
        val vv = activeVideoView
        if (story.mediaType == "VIDEO" && vv != null) {
            if (isStoryPaused) {
                runCatching { vv.pause() }
            } else {
                runCatching { vv.start() }
                while (!isStoryPaused) {
                    val dur = runCatching { vv.duration }.getOrDefault(0)
                    val pos = runCatching { vv.currentPosition }.getOrDefault(0)
                    if (dur > 0) {
                        videoProgress = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                    }
                    delay(50L)
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .testTag("story_viewer_dialog")
        ) {
            // Top Header: Segmented Progress Bars & Author Details
            if (!isHeldPaused) Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Segmented Progress Bar for the current author's story block
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    (authorBlockStart..authorBlockEnd).forEach { idx ->
                        val pVal = when {
                            idx < safeActiveIndex -> 1f
                            idx == safeActiveIndex -> {
                                if (story.mediaType == "VIDEO" && resolvedVideo != null) {
                                    videoProgress
                                } else {
                                    (elapsedMs.toFloat() / storyDurationMs.toFloat()).coerceIn(0f, 1f)
                                }
                            }
                            else -> 0f
                        }
                        LinearProgressIndicator(
                            progress = { pVal },
                            color = Color.White,
                            trackColor = Color.White.copy(alpha = 0.35f),
                            modifier = Modifier
                                .weight(1f)
                                .height(2.5.dp)
                                .clip(CircleShape)
                        )
                    }
                }

                // Author Header Row
                val ageLabel = remember(story.id, story.createdAt, story.expiresAtMs) {
                    formatStoryAgeLabel(story)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .clickable {
                                onDismiss()
                                onOpenAuthorProfile(story.userId)
                            }
                    ) {
                        ProfileAvatarImage(
                            photoDataUrl = storyHeaderPhoto,
                            displayName = storyHeaderName,
                            seed = story.userId,
                            modifier = Modifier.size(38.dp),
                            shape = CircleShape,
                            initialsFontSizeSp = 15
                        )
                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = storyHeaderName,
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                if (ageLabel.isNotBlank()) {
                                    Text(
                                        text = ageLabel,
                                        color = Color.White.copy(alpha = 0.72f),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                            if (isOwner) {
                                Text(
                                    text = "${story.viewerUids.size} ${if (story.viewerUids.size == 1) "view" else "views"}",
                                    color = Color.White.copy(alpha = 0.78f),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.testTag("story_owner_view_count_header")
                                )
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!isOwner) {
                            Box {
                                IconButton(onClick = { showStoryOptions = true }, modifier = Modifier.testTag("story_options_button")) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = "Story options", tint = Color.White)
                                }
                                DropdownMenu(expanded = showStoryOptions, onDismissRequest = { showStoryOptions = false }) {
                                    DropdownMenuItem(text = { Text("Report story") }, onClick = {
                                        showStoryOptions = false
                                        onReportStory(story)
                                        feedbackPillMessage = "Submitting report..."
                                    })
                                    DropdownMenuItem(text = { Text(if (isStoryMutedForSession) "Unmute stories" else "Mute stories") }, onClick = {
                                        showStoryOptions = false
                                        mutedStoryAuthorIds = if (isStoryMutedForSession) mutedStoryAuthorIds - story.userId else mutedStoryAuthorIds + story.userId
                                        context.getSharedPreferences("kindred_story_preferences", android.content.Context.MODE_PRIVATE)
                                            .edit()
                                            .putStringSet("muted_authors_$currentUserId", mutedStoryAuthorIds)
                                            .apply()
                                        feedbackPillMessage = if (!isStoryMutedForSession) "Stories muted" else "Stories unmuted"
                                        if (!isStoryMutedForSession && authorBlockEnd < stories.lastIndex) activeIndex = authorBlockEnd + 1
                                    })
                                    DropdownMenuItem(text = { Text("Copy story ID") }, onClick = {
                                        showStoryOptions = false
                                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Kindred story", story.id))
                                        feedbackPillMessage = "Story ID copied"
                                    })
                                }
                            }
                        }
                        if (isOwner) {
                            IconButton(
                                onClick = { showDeleteConfirm = true },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete story", tint = Color.White)
                            }
                        } else if (isModerator && onModeratorDeleteStory != null) {
                            IconButton(
                                onClick = { showModeratorDeleteDialog = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("moderator_delete_story_button_${story.id}")
                            ) {
                                Icon(
                                    Icons.Filled.Shield,
                                    contentDescription = "Remove story (Moderator)",
                                    tint = Color(0xFFFF6B6B)
                                )
                            }
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Close story", tint = Color.White)
                        }
                    }
                }
            }

            // Story Media Container (shrinks smoothly above pinned reply bar using weight(1f) & ContentScale.Fit)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer { translationX = storySlideOffset.value * size.width }
                    .testTag("story_media_container"),
                contentAlignment = Alignment.Center
            ) {
                if (story.mediaType == "VIDEO") {
                    val vidFile = resolvedVideo
                    if (vidFile != null) {
                        androidx.compose.runtime.key(story.id, vidFile.absolutePath) {
                            AndroidView(
                                factory = { ctx ->
                                    VideoView(ctx).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                        setVideoURI(Uri.fromFile(vidFile))
                                        setOnPreparedListener { mp ->
                                            mp.isLooping = false
                                            activeVideoView = this
                                            if (!latestIsPaused) start()
                                        }
                                        setOnCompletionListener {
                                            if (latestSafeIndex < latestLastIndex) {
                                                activeIndex = latestSafeIndex + 1
                                            } else {
                                                latestOnDismiss()
                                            }
                                        }
                                    }
                                },
                                onRelease = {
                                    if (activeVideoView == it) activeVideoView = null
                                    runCatching { it.stopPlayback() }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            val thumbBitmap = remember(story.thumbnailDataUrl) {
                                story.thumbnailDataUrl?.let { MediaImageHelper.decodeBase64DataUrl(it) }
                            }
                            if (thumbBitmap != null) {
                                Image(
                                    bitmap = thumbBitmap,
                                    contentDescription = "Story video preview by ${story.authorName}",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else if (!story.thumbnailDataUrl.isNullOrBlank() &&
                                (story.thumbnailDataUrl.startsWith("http://", true) ||
                                    story.thumbnailDataUrl.startsWith("https://", true))
                            ) {
                                AsyncImage(
                                    model = story.thumbnailDataUrl,
                                    contentDescription = "Story video preview by ${story.authorName}",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            if (isLoadingVideo) {
                                CircularProgressIndicator(color = CoralRose)
                            } else if (story.thumbnailDataUrl.isNullOrBlank()) {
                                Text("Video unavailable", color = Color.White)
                            }
                        }
                    }
                } else {
                    val bitmap = remember(story.mediaDataUrl) {
                        story.mediaDataUrl?.let { MediaImageHelper.decodeBase64DataUrl(it) }
                    }
                    val isRemoteHttp = story.mediaDataUrl?.startsWith("http://", ignoreCase = true) == true ||
                        story.mediaDataUrl?.startsWith("https://", ignoreCase = true) == true
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "Story photo by ${story.authorName}",
                            contentScale = ContentScale.Fit,
                            filterQuality = FilterQuality.High,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (isRemoteHttp) {
                        AsyncImage(
                            model = story.mediaDataUrl,
                            contentDescription = "Story photo by ${story.authorName}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                // Touch gesture detector inside media bounds: Tap left to go back, tap right to advance, hold to pause
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(story.id, safeActiveIndex) {
                            var dragX = 0f
                            var dragY = 0f
                            detectDragGestures(
                                onDragEnd = {
                                    val threshold = 72.dp.toPx()
                                    when {
                                        dragY > threshold -> latestOnDismiss()
                                        dragX < -threshold -> {
                                            val nextAuthorIndex = authorBlockEnd + 1
                                            if (nextAuthorIndex <= stories.lastIndex) activeIndex = nextAuthorIndex
                                        }
                                        dragX > threshold -> {
                                            val previousIndex = authorBlockStart - 1
                                            if (previousIndex >= 0) {
                                                val previousAuthor = stories[previousIndex].userId
                                                activeIndex = (previousIndex downTo 0).firstOrNull { stories[it].userId == previousAuthor } ?: previousIndex
                                            }
                                        }
                                    }
                                    dragX = 0f
                                    dragY = 0f
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragX += amount.x
                                    dragY += amount.y
                                }
                            )
                        }
                        .pointerInput(story.id) {
                            detectTapGestures(
                                onPress = {
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        isHeldPaused = false
                                    }
                                },
                                onLongPress = {
                                    isHeldPaused = true
                                },
                                onTap = { offset ->
                                    if (offset.x < size.width * 0.30f) {
                                        if (safeActiveIndex > 0) activeIndex = safeActiveIndex - 1
                                    } else {
                                        if (safeActiveIndex < stories.lastIndex) activeIndex = safeActiveIndex + 1 else onDismiss()
                                    }
                                }
                            )
                        }
                )

                // Optional Text Overlay in center of story
                if (!story.caption.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Black.copy(alpha = 0.6f),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp)
                    ) {
                        Text(
                            text = story.caption,
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                }

                // Floating Quick Reaction Animations
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("story_floating_reactions_overlay")
                ) {
                    val screenWidth = maxWidth
                    floatingReactions.forEach { particle ->
                        val progress = particle.animatable.value
                        if (progress > 0f) {
                            val yOffset = -1f * (progress * particle.targetHeight)
                            val sway = sin(progress * Math.PI.toFloat() * 2f) * particle.swayAmount
                            val alpha = if (progress < 0.65f) 1f else (1f - ((progress - 0.65f) / 0.35f)).coerceIn(0f, 1f)
                            val scale = if (progress < 0.2f) {
                                (progress / 0.2f) * particle.baseScale
                            } else {
                                particle.baseScale * (1f + 0.12f * (1f - progress))
                            }

                            Text(
                                text = particle.emoji,
                                fontSize = 34.sp,
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .offset(
                                        x = (screenWidth * particle.startXFraction) + sway.dp,
                                        y = (-12).dp + yOffset.dp
                                    )
                                    .graphicsLayer {
                                        this.scaleX = scale
                                        this.scaleY = scale
                                        this.alpha = alpha
                                    }
                            )
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = feedbackPillMessage != null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = Color.Black.copy(alpha = 0.78f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                            modifier = Modifier.testTag("story_reply_feedback_pill")
                        ) {
                            Text(
                                text = feedbackPillMessage.orEmpty(),
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }

            // Pinned Bottom Controls with dark translucent background:
            // Viewer count for owner OR reaction emojis + "Send a reply..." bar for other users
            if (!isHeldPaused) Surface(
                color = Color.Black.copy(alpha = 0.72f),
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .testTag("story_bottom_controls_bar")
            ) {
                if (isOwner) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .clickable { showViewerListSheet = true }
                            .testTag("story_viewer_list_trigger"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Viewed by",
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Filled.Visibility, contentDescription = "Viewers", tint = Color.White, modifier = Modifier.size(17.dp))
                                Text(
                                    text = "${story.viewerUids.size} ${if (story.viewerUids.size == 1) "viewer" else "viewers"} · See all",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                        if (story.viewerUids.isEmpty()) {
                            Text("No views yet", color = Color.White.copy(alpha = 0.65f), style = MaterialTheme.typography.labelSmall)
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                story.viewerUids.takeLast(5).reversed().forEach { viewerUid ->
                                    val viewerProfile = profilesByUid[viewerUid]
                                    val viewerName = viewerProfile?.displayName?.takeIf { it.isNotBlank() }
                                        ?: if (viewerUid == currentUserId) "You" else "Member"
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                        modifier = Modifier.width(54.dp)
                                    ) {
                                        ProfileAvatarImage(
                                            photoDataUrl = viewerProfile?.activeProfilePhotoUrl() ?: viewerProfile?.photoDataUrl,
                                            displayName = viewerName,
                                            seed = viewerUid,
                                            modifier = Modifier.size(36.dp),
                                            shape = CircleShape,
                                            initialsFontSizeSp = 13
                                        )
                                        Text(
                                            text = viewerName,
                                            color = Color.White.copy(alpha = 0.9f),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Quick Reaction Emojis Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            quickReactionEmojis.forEach { emoji ->
                                val isSelectedReaction = selectedReactionEmoji == emoji
                                Surface(
                                    shape = CircleShape,
                                    color = if (isSelectedReaction) CoralRose.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.12f),
                                    border = BorderStroke(
                                        width = if (isSelectedReaction) 1.5.dp else 1.dp,
                                        color = if (isSelectedReaction) CoralRose else Color.White.copy(alpha = 0.22f)
                                    ),
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clickable { triggerQuickReaction(emoji) }
                                        .testTag("story_quick_reaction_$emoji")
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(text = emoji, fontSize = 21.sp)
                                    }
                                }
                            }
                        }

                        // Send reply bar directly to DM
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(onClick = { optimisticStoryLike = !isStoryLiked; onToggleStoryLike(story.id, isStoryLiked) }, modifier = Modifier.size(44.dp).testTag("story_like_button")) {
                                Icon(
                                    if (isStoryLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                    contentDescription = if (isStoryLiked) "Unlike story" else "Like story",
                                    tint = if (isStoryLiked) Color(0xFFFF3040) else Color.White,
                                    modifier = Modifier.size(26.dp).graphicsLayer {
                                        scaleX = storyLikeScale.value
                                        scaleY = storyLikeScale.value
                                    }
                                )
                            }
                            OutlinedTextField(
                                value = replyDraft,
                                onValueChange = { replyDraft = it },
                                placeholder = {
                                    Text(
                                        "Send message",
                                        color = Color.White.copy(alpha = 0.7f)
                                    )
                                },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color.White,
                                    unfocusedBorderColor = Color.White.copy(alpha = 0.55f),
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    cursorColor = Color.White,
                                    focusedContainerColor = Color.White.copy(alpha = 0.08f),
                                    unfocusedContainerColor = Color.White.copy(alpha = 0.06f)
                                ),
                                shape = RoundedCornerShape(24.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .onFocusChanged { isReplyFocused = it.isFocused }
                                    .testTag("story_reply_input")
                            )
                            IconButton(
                                onClick = {
                                    val text = replyDraft.trim()
                                    if (text.isNotBlank()) {
                                        if (story.isExpiredAt()) {
                                            feedbackPillMessage = "Cannot reply to expired story"
                                            return@IconButton
                                        }
                                        isSendingReply = true
                                        try {
                                            if (onReplyToStoryWithReference != null) onReplyToStoryWithReference.invoke(story, text) else onReplyToStory?.invoke(story.userId, text)
                                            replyDraft = ""
                                            feedbackPillMessage = "Reply sent"
                                        } catch (e: Exception) {
                                            feedbackPillMessage = e.localizedMessage ?: "Failed to send reply"
                                        } finally {
                                            isSendingReply = false
                                        }
                                    }
                                },
                                enabled = replyDraft.isNotBlank() && !isSendingReply,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("story_reply_send_button")
                            ) {
                                if (isSendingReply) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Send,
                                        contentDescription = "Send Reply",
                                        tint = if (replyDraft.isNotBlank()) Color(0xFF0095F6) else Color.White.copy(alpha = 0.45f),
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Story Viewers Modal Bottom Sheet
    if (showViewerListSheet) {
        ModalBottomSheet(
            onDismissRequest = { showViewerListSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF1E1E1E),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .testTag("story_viewer_list_sheet"),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Viewers (${story.viewerUids.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                if (story.viewerUids.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No viewers yet",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.6f)
                        )
                    }
                } else {
                    story.viewerUids.forEach { viewerUid ->
                        val viewerProfile = profilesByUid[viewerUid]
                        val name = viewerProfile?.displayName ?: if (viewerUid == currentUserId) "You" else "Member"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showViewerListSheet = false
                                    onDismiss()
                                    onOpenAuthorProfile(viewerUid)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ProfileAvatarImage(
                                photoDataUrl = viewerProfile?.photoDataUrl,
                                displayName = name,
                                seed = viewerUid,
                                modifier = Modifier.size(42.dp),
                                shape = CircleShape,
                                initialsFontSizeSp = 15
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = if (viewerUid in story.likedByUids) "Liked your story" else "Viewed story",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (viewerUid in story.likedByUids) Color(0xFFFF6B7A) else Color.White.copy(alpha = 0.6f)
                                )
                            }
                            if (viewerUid in story.likedByUids) {
                                Icon(Icons.Filled.Favorite, contentDescription = "Liked", tint = Color(0xFFFF3040), modifier = Modifier.size(18.dp))
                            } else {
                                Icon(Icons.Filled.Visibility, contentDescription = null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(if (story.mediaType == "VIDEO") "Delete Video Story?" else "Delete Story?") },
            text = { Text("Are you sure you want to delete this story? This action cannot be undone.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteStory(story.id)
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showModeratorDeleteDialog && onModeratorDeleteStory != null) {
        ModeratorDeletePostDialog(
            targetAuthorName = story.authorName.ifBlank { "Member" },
            contentTypeLabel = "story",
            contentPreview = story.caption,
            onDismiss = { showModeratorDeleteDialog = false },
            onConfirmDelete = { reason, details ->
                showModeratorDeleteDialog = false
                onModeratorDeleteStory(story, reason, details)
                onDismiss()
            }
        )
    }
}

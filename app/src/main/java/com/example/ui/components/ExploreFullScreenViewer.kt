package com.example.ui.components

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.data.CloudMediaStorageService
import com.example.model.FeedPost
import com.example.model.PublicProfile
import com.example.model.VideoPost
import com.example.ui.theme.CoralRose
import com.example.util.MediaImageHelper
import com.example.video.ReelsPlaybackEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs

sealed interface ExplorePostItem {
    val key: String
    val userId: String
    val authorName: String
    val authorUsername: String
    val imageUrl: String?
    val isVideo: Boolean
    val isCarousel: Boolean
    val durationSec: Long

    data class FeedEntry(
        val post: FeedPost,
        val resolvedAuthor: PublicProfile?
    ) : ExplorePostItem {
        private val photos = post.allPhotoUrls()
        override val key: String = "feed_${post.id}"
        override val userId: String = post.userId
        override val authorName: String = resolvedAuthor?.displayName?.takeIf { it.isNotBlank() }
            ?: post.authorName
        override val authorUsername: String = resolvedAuthor?.username?.trim().orEmpty()
        override val imageUrl: String? = if (post.mediaType == "VIDEO") {
            post.thumbnailDataUrl
        } else {
            photos.firstOrNull()
        }
        override val isVideo: Boolean = post.mediaType == "VIDEO"
        override val isCarousel: Boolean = !isVideo && photos.size > 1
        override val durationSec: Long = post.mediaDurationSec
    }

    data class ReelEntry(
        val videoPost: VideoPost,
        val resolvedAuthor: PublicProfile?
    ) : ExplorePostItem {
        override val key: String = "reel_${videoPost.id}"
        override val userId: String = videoPost.userId
        override val authorName: String = resolvedAuthor?.displayName?.takeIf { it.isNotBlank() }
            ?: videoPost.authorName
        override val authorUsername: String = resolvedAuthor?.username?.trim().orEmpty()
        override val imageUrl: String? = videoPost.thumbnailDataUrl
        override val isVideo: Boolean = true
        override val isCarousel: Boolean = false
        override val durationSec: Long = videoPost.mediaDurationSec
    }
}

@Composable
fun ExploreFullScreenViewerDialog(
    items: List<ExplorePostItem>,
    initialIndex: Int,
    feedPosts: List<FeedPost>,
    videoPosts: List<VideoPost>,
    profilesByUid: Map<String, PublicProfile>,
    currentUserId: String,
    isFollowingUid: (String) -> Boolean,
    isModerator: Boolean,
    hasActiveCommentsModal: Boolean,
    resolveFeedPostVideoFile: suspend (FeedPost) -> Result<File>,
    resolveVideoPostFile: suspend (VideoPost) -> Result<File>,
    onToggleFeedPostLike: (postId: String, currentlyLiked: Boolean) -> Unit,
    onToggleFeedPostSave: (postId: String, currentlySaved: Boolean) -> Unit,
    onToggleVideoPostLike: (postId: String, currentlyLiked: Boolean) -> Unit,
    onToggleVideoPostSave: (postId: String, currentlySaved: Boolean) -> Unit,
    onToggleFollow: (PublicProfile) -> Unit,
    onOpenAuthorProfile: (String) -> Unit,
    onOpenComments: (ExplorePostItem) -> Unit,
    onDeleteFeedPost: (String) -> Unit,
    onDeleteVideoPost: (String) -> Unit,
    onModeratorDeleteFeedPost: (FeedPost, String, String) -> Unit,
    onModeratorDeleteVideoPost: (VideoPost, String, String) -> Unit,
    onDismiss: () -> Unit
) {
    if (items.isEmpty()) return
    val context = LocalContext.current
    val clampedStart = initialIndex.coerceIn(0, items.lastIndex)
    val pagerState = rememberPagerState(
        initialPage = clampedStart,
        pageCount = { items.size }
    )
    var isMuted by remember { mutableStateOf(false) }
    var muteToastVisible by remember { mutableStateOf(false) }
    var muteToastCounter by remember { mutableIntStateOf(0) }

    LaunchedEffect(muteToastCounter) {
        if (muteToastCounter > 0) {
            muteToastVisible = true
            delay(1_000L)
            muteToastVisible = false
        }
    }

    // Pre-buffer upcoming/previous video entries in the full-screen Explore stream
    LaunchedEffect(pagerState.currentPage, items) {
        val candidateIndices = listOf(
            pagerState.currentPage + 1,
            pagerState.currentPage - 1
        ).filter { it in items.indices }
        candidateIndices.forEach { idx ->
            when (val upcoming = items[idx]) {
                is ExplorePostItem.FeedEntry -> if (upcoming.isVideo) {
                    val live = feedPosts.firstOrNull { it.id == upcoming.post.id } ?: upcoming.post
                    val remote = live.mediaDataUrl?.trim().orEmpty()
                    if (CloudMediaStorageService.isRemoteHttpUrl(remote)) {
                        launch { ReelsPlaybackEngine.prefetchRemoteVideo(context, remote) }
                    } else if (live.chunkCount > 0L || remote.isNotBlank()) {
                        launch { runCatching { resolveFeedPostVideoFile(live) } }
                    }
                }
                is ExplorePostItem.ReelEntry -> {
                    val live = videoPosts.firstOrNull { it.id == upcoming.videoPost.id } ?: upcoming.videoPost
                    val remote = live.mediaDataUrl?.trim().orEmpty()
                    if (CloudMediaStorageService.isRemoteHttpUrl(remote)) {
                        launch { ReelsPlaybackEngine.prefetchRemoteVideo(context, remote) }
                    } else if (live.chunkCount > 0L || remote.isNotBlank()) {
                        launch { runCatching { resolveVideoPostFile(live) } }
                    }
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
        BackHandler { onDismiss() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("explore_fullscreen_viewer")
        ) {
            VerticalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                key = { idx -> items[idx].key },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("explore_fullscreen_pager")
            ) { page ->
                val item = items[page]
                val isCurrentActive = pagerState.currentPage == page
                val shouldPreload = abs(page - pagerState.currentPage) <= 1

                when (item) {
                    is ExplorePostItem.FeedEntry -> {
                        val livePost = feedPosts.firstOrNull { it.id == item.post.id } ?: item.post
                        val authorProfile = profilesByUid[livePost.userId] ?: item.resolvedAuthor
                        ExploreFullScreenFeedPage(
                            post = livePost,
                            authorProfile = authorProfile,
                            currentUserId = currentUserId,
                            isActive = isCurrentActive,
                            shouldPreload = shouldPreload,
                            isMuted = isMuted,
                            hasActiveModal = hasActiveCommentsModal,
                            isFollowing = isFollowingUid(livePost.userId),
                            isModerator = isModerator,
                            resolveVideoFile = resolveFeedPostVideoFile,
                            onToggleMute = {
                                isMuted = !isMuted
                                muteToastCounter++
                            },
                            onToggleLike = {
                                val resolvedId = livePost.id.ifBlank { livePost.postId }
                                onToggleFeedPostLike(resolvedId, currentUserId in livePost.likedByUids)
                            },
                            onToggleSave = {
                                val resolvedId = livePost.id.ifBlank { livePost.postId }
                                onToggleFeedPostSave(resolvedId, currentUserId in livePost.savedByUids)
                            },
                            onToggleFollow = {
                                val target = authorProfile ?: PublicProfile(
                                    userId = livePost.userId,
                                    displayName = livePost.authorName
                                )
                                onToggleFollow(target)
                            },
                            onOpenAuthor = {
                                onDismiss()
                                onOpenAuthorProfile(livePost.userId)
                            },
                            onOpenComments = { onOpenComments(item) },
                            onDelete = {
                                onDeleteFeedPost(livePost.id.ifBlank { livePost.postId })
                                if (items.size <= 1) onDismiss()
                            },
                            onModeratorDelete = { reason, details ->
                                onModeratorDeleteFeedPost(livePost, reason, details)
                                if (items.size <= 1) onDismiss()
                            }
                        )
                    }

                    is ExplorePostItem.ReelEntry -> {
                        val liveReel = videoPosts.firstOrNull { it.id == item.videoPost.id } ?: item.videoPost
                        val authorProfile = profilesByUid[liveReel.userId] ?: item.resolvedAuthor
                        ExploreFullScreenReelPage(
                            videoPost = liveReel,
                            authorProfile = authorProfile,
                            currentUserId = currentUserId,
                            isActive = isCurrentActive,
                            shouldPreload = shouldPreload,
                            isMuted = isMuted,
                            hasActiveModal = hasActiveCommentsModal,
                            isFollowing = isFollowingUid(liveReel.userId),
                            isModerator = isModerator,
                            resolveVideoFile = resolveVideoPostFile,
                            onToggleMute = {
                                isMuted = !isMuted
                                muteToastCounter++
                            },
                            onToggleLike = {
                                onToggleVideoPostLike(liveReel.id, currentUserId in liveReel.likedByUids)
                            },
                            onToggleSave = {
                                onToggleVideoPostSave(liveReel.id, currentUserId in liveReel.savedByUids)
                            },
                            onToggleFollow = {
                                val target = authorProfile ?: PublicProfile(
                                    userId = liveReel.userId,
                                    displayName = liveReel.authorName
                                )
                                onToggleFollow(target)
                            },
                            onOpenAuthor = {
                                onDismiss()
                                onOpenAuthorProfile(liveReel.userId)
                            },
                            onOpenComments = { onOpenComments(item) },
                            onDelete = {
                                onDeleteVideoPost(liveReel.id)
                                if (items.size <= 1) onDismiss()
                            },
                            onModeratorDelete = { reason, details ->
                                onModeratorDeleteVideoPost(liveReel, reason, details)
                                if (items.size <= 1) onDismiss()
                            }
                        )
                    }
                }
            }

            // Mute/Unmute feedback badge
            AnimatedVisibility(
                visible = muteToastVisible,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(240)),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.65f),
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (isMuted) "Muted" else "Unmuted",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
            }

            // Top safe-area scrim & back/close header
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)
                        )
                    )
            )

            val currentItem = items[pagerState.currentPage]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.38f), CircleShape)
                            .testTag("explore_fullscreen_close")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Explore",
                            tint = Color.White
                        )
                    }
                    Text(
                        text = if (currentItem.isVideo) "Reels" else "Explore",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                if (items.size > 1) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color.Black.copy(alpha = 0.45f)
                    ) {
                        Text(
                            text = "${pagerState.currentPage + 1} / ${items.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExploreFullScreenFeedPage(
    post: FeedPost,
    authorProfile: PublicProfile?,
    currentUserId: String,
    isActive: Boolean,
    shouldPreload: Boolean,
    isMuted: Boolean,
    hasActiveModal: Boolean,
    isFollowing: Boolean,
    isModerator: Boolean,
    resolveVideoFile: suspend (FeedPost) -> Result<File>,
    onToggleMute: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleSave: () -> Unit,
    onToggleFollow: () -> Unit,
    onOpenAuthor: () -> Unit,
    onOpenComments: () -> Unit,
    onDelete: () -> Unit,
    onModeratorDelete: (reason: String, details: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isVideo = post.mediaType == "VIDEO"
    val photoUrls = remember(post.id, post.mediaDataUrl, post.mediaUrls) {
        if (isVideo) emptyList() else post.allPhotoUrls()
    }
    val isLiked = currentUserId in post.likedByUids
    val isSaved = currentUserId in post.savedByUids
    val isOwner = post.userId == currentUserId
    val likeCount = maxOf(post.likedByUids.size.toLong(), post.likesCount)
    val commentCount = maxOf(post.commentCount, post.commentsCount)

    var showMenu by remember(post.id) { mutableStateOf(false) }
    var confirmDelete by remember(post.id) { mutableStateOf(false) }
    var showModeratorDeleteDialog by remember(post.id) { mutableStateOf(false) }
    var captionExpanded by remember(post.id) { mutableStateOf(false) }

    // Video state
    val remoteStreamUrl = remember(post.id, post.mediaDataUrl) {
        if (!isVideo) null
        else post.mediaDataUrl?.trim()?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }
    }
    var resolvedVideoFile by remember(post.id) { mutableStateOf<File?>(null) }
    var loadingVideo by remember(post.id) { mutableStateOf(false) }
    var streamFallbackRequested by remember(post.id) { mutableStateOf(false) }
    var isBuffering by remember(post.id) { mutableStateOf(false) }
    var isFirstFrameRendered by remember(post.id) { mutableStateOf(false) }
    var userPaused by remember(post.id) { mutableStateOf(false) }
    var playbackProgress by remember(post.id) { mutableFloatStateOf(0f) }

    // Double-tap heart burst
    var showHeartPop by remember(post.id) { mutableStateOf(false) }
    val heartScale = remember { Animatable(0f) }
    val heartAlpha = remember { Animatable(0f) }
    val currentIsLiked by rememberUpdatedState(isLiked)
    val currentOnToggleLike by rememberUpdatedState(onToggleLike)

    fun triggerDoubleTapLike() {
        if (!currentIsLiked) currentOnToggleLike()
        scope.launch {
            showHeartPop = true
            heartScale.snapTo(0.45f)
            heartAlpha.snapTo(1f)
            heartScale.animateTo(
                targetValue = 1.25f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                )
            )
            delay(360L)
            launch { heartScale.animateTo(1.4f, tween(220)) }
            heartAlpha.animateTo(0f, tween(220))
            showHeartPop = false
        }
    }

    LaunchedEffect(post.id, isVideo, shouldPreload, remoteStreamUrl, streamFallbackRequested) {
        if (isVideo && shouldPreload && (remoteStreamUrl == null || streamFallbackRequested) &&
            resolvedVideoFile == null && !loadingVideo
        ) {
            loadingVideo = true
            resolvedVideoFile = resolveVideoFile(post).getOrNull()
            loadingVideo = false
        }
    }

    LaunchedEffect(isActive) {
        if (!isActive) userPaused = false
    }

    val displayAuthorName = authorProfile?.displayName?.takeIf { it.isNotBlank() }
        ?: post.authorName.ifBlank { "Kindred Member" }
    val displayHandle = remember(authorProfile?.username, displayAuthorName) {
        val u = authorProfile?.username?.trim().orEmpty()
        if (u.isNotBlank()) "@$u" else displayAuthorName
    }
    val displayAuthorPhoto = authorProfile?.activeProfilePhotoUrl() ?: post.authorPhoto
    val timeLabel = remember(post.createdAt) {
        post.createdAt?.toDate()?.let { date ->
            val diffMin = ((System.currentTimeMillis() - date.time).coerceAtLeast(0L)) / 60_000L
            when {
                diffMin < 1 -> "Just now"
                diffMin < 60 -> "${diffMin}m ago"
                diffMin < 1440 -> "${diffMin / 60}h ago"
                diffMin < 10_080 -> "${diffMin / 1440}d ago"
                else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(date)
            }
        } ?: "Public post"
    }

    val anyModalOpen = hasActiveModal || showMenu || confirmDelete || showModeratorDeleteDialog
    val shouldPlay = isVideo && isActive && !userPaused && !anyModalOpen

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        val isWideViewport = maxWidth > maxHeight && (maxWidth.value / maxHeight.value.coerceAtLeast(1f)) > 0.72f
        val videoStageModifier = if (isWideViewport) {
            Modifier.fillMaxHeight().aspectRatio(9f / 16f)
        } else {
            Modifier.fillMaxSize()
        }

        if (isVideo) {
            Box(
                modifier = videoStageModifier
                    .background(Color(0xFF0B0A0E))
                    .combinedClickable(
                        onClick = { userPaused = !userPaused },
                        onDoubleClick = { triggerDoubleTapLike() }
                    )
            ) {
                if (resolvedVideoFile != null || (remoteStreamUrl != null && !streamFallbackRequested)) {
                    LoopingVideoPlayer(
                        videoFile = resolvedVideoFile,
                        streamUri = if (streamFallbackRequested) null else remoteStreamUrl,
                        shouldPlay = shouldPlay,
                        isMuted = isMuted,
                        fitVideoToBounds = false,
                        resetToStartWhenPausedOutOfView = true,
                        isActiveInViewport = isActive,
                        onFirstFrameRendered = { isFirstFrameRendered = true },
                        onBufferingChanged = { isBuffering = it },
                        onPlaybackError = {
                            if (remoteStreamUrl != null && !streamFallbackRequested) {
                                streamFallbackRequested = true
                            }
                        },
                        onProgress = { playbackProgress = it },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (!isFirstFrameRendered) {
                    ExploreFullScreenPhotoSurface(
                        url = post.thumbnailDataUrl,
                        contentDescription = post.caption,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (loadingVideo || (shouldPlay && isBuffering && !isFirstFrameRendered)) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier
                            .size(34.dp)
                            .align(Alignment.Center)
                    )
                }

                if (userPaused) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.55f),
                        modifier = Modifier
                            .size(64.dp)
                            .align(Alignment.Center)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Paused",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }
            }
        } else if (photoUrls.size > 1) {
            val carouselPagerState = rememberPagerState(pageCount = { photoUrls.size })
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Tap detection is drag-aware, leaving horizontal carousel and vertical
                    // post-pager gestures free to their matching scroll containers.
                    .combinedClickable(
                        onClick = {},
                        onDoubleClick = { triggerDoubleTapLike() }
                    )
            ) {
                HorizontalPager(
                    state = carouselPagerState,
                    key = { idx -> "${post.id}_photo_$idx" },
                    modifier = Modifier.fillMaxSize()
                ) { photoIdx ->
                    ExploreFullScreenPhotoSurface(
                        url = photoUrls[photoIdx],
                        contentDescription = post.caption,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Carousel dots near top-center below header
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 64.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    repeat(photoUrls.size) { idx ->
                        val active = carouselPagerState.currentPage == idx
                        Box(
                            modifier = Modifier
                                .size(if (active) 7.dp else 5.dp)
                                .clip(CircleShape)
                                .background(if (active) Color.White else Color.White.copy(alpha = 0.45f))
                        )
                    }
                }
            }
        } else {
            var zoomScale by remember(post.id) { mutableFloatStateOf(1f) }
            var panOffset by remember(post.id) { mutableStateOf(Offset.Zero) }
            val transformState = rememberTransformableState { zoomChange, panChange, _ ->
                val nextScale = (zoomScale * zoomChange).coerceIn(1f, 3.5f)
                zoomScale = nextScale
                panOffset = if (nextScale > 1.02f) panOffset + panChange else Offset.Zero
            }
            val singleUrl = photoUrls.firstOrNull()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (zoomScale > 1.02f) {
                            Modifier.transformable(state = transformState)
                        } else {
                            Modifier
                        }
                    )
                    .combinedClickable(
                        onClick = {},
                        onDoubleClick = {
                            if (zoomScale > 1.02f) {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            } else {
                                triggerDoubleTapLike()
                            }
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                ExploreFullScreenPhotoSurface(
                    url = singleUrl,
                    contentDescription = post.caption,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = zoomScale
                            scaleY = zoomScale
                            translationX = panOffset.x
                            translationY = panOffset.y
                        }
                )
            }
        }

        // Double-tap heart pop
        if (showHeartPop) {
            Icon(
                imageVector = Icons.Filled.Favorite,
                contentDescription = null,
                tint = CoralRose,
                modifier = Modifier
                    .size(96.dp)
                    .align(Alignment.Center)
                    .graphicsLayer {
                        scaleX = heartScale.value
                        scaleY = heartScale.value
                        alpha = heartAlpha.value
                    }
            )
        }

        // Safe-area Bottom Overlay (author + caption + action rail)
        ExploreFullScreenBottomOverlay(
            isActive = isActive,
            authorName = displayAuthorName,
            authorHandle = displayHandle,
            authorPhoto = displayAuthorPhoto,
            authorUserId = post.userId,
            subtitle = listOfNotNull(
                if (isVideo) "Original audio • Reel" else null,
                timeLabel
            ).joinToString(" • "),
            caption = post.caption,
            captionExpanded = captionExpanded,
            onToggleCaption = { captionExpanded = !captionExpanded },
            isOwner = isOwner,
            isFollowing = isFollowing,
            isLiked = isLiked,
            likeCount = likeCount,
            isSaved = isSaved,
            commentCount = commentCount,
            isVideo = isVideo,
            isMuted = isMuted,
            playbackProgress = playbackProgress,
            isModerator = isModerator,
            showMenu = showMenu,
            onShowMenuChange = { showMenu = it },
            onToggleMute = onToggleMute,
            onToggleFollow = onToggleFollow,
            onOpenAuthor = onOpenAuthor,
            onToggleLike = onToggleLike,
            onOpenComments = onOpenComments,
            onToggleSave = onToggleSave,
            onShare = {
                val sendIntent = Intent().apply {
                    action = Intent.ACTION_SEND
                    putExtra(Intent.EXTRA_TEXT, "$displayAuthorName on Kindred: ${post.caption}")
                    type = "text/plain"
                }
                context.startActivity(Intent.createChooser(sendIntent, "Share post"))
            },
            onRequestDelete = { confirmDelete = true },
            onRequestModeratorDelete = { showModeratorDeleteDialog = true },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete Post?") },
            text = { Text("Are you sure you want to delete this post permanently?") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }

    if (showModeratorDeleteDialog) {
        ModeratorDeletePostDialog(
            targetAuthorName = displayAuthorName,
            contentTypeLabel = if (isVideo) "video" else "post",
            contentPreview = post.caption,
            onDismiss = { showModeratorDeleteDialog = false },
            onConfirmDelete = { reason, details ->
                showModeratorDeleteDialog = false
                onModeratorDelete(reason, details)
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExploreFullScreenReelPage(
    videoPost: VideoPost,
    authorProfile: PublicProfile?,
    currentUserId: String,
    isActive: Boolean,
    shouldPreload: Boolean,
    isMuted: Boolean,
    hasActiveModal: Boolean,
    isFollowing: Boolean,
    isModerator: Boolean,
    resolveVideoFile: suspend (VideoPost) -> Result<File>,
    onToggleMute: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleSave: () -> Unit,
    onToggleFollow: () -> Unit,
    onOpenAuthor: () -> Unit,
    onOpenComments: () -> Unit,
    onDelete: () -> Unit,
    onModeratorDelete: (reason: String, details: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val remoteStreamUrl = remember(videoPost.id, videoPost.mediaDataUrl) {
        videoPost.mediaDataUrl?.trim()?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }
    }
    var resolvedFile by remember(videoPost.id) { mutableStateOf<File?>(null) }
    var isLoading by remember(videoPost.id) { mutableStateOf(false) }
    var isBuffering by remember(videoPost.id) { mutableStateOf(false) }
    var streamFallbackRequested by remember(videoPost.id) { mutableStateOf(false) }
    var userPaused by remember(videoPost.id) { mutableStateOf(false) }
    var isFirstFrameRendered by remember(videoPost.id) { mutableStateOf(false) }
    var playbackProgress by remember(videoPost.id) { mutableFloatStateOf(0f) }

    var showMenu by remember(videoPost.id) { mutableStateOf(false) }
    var confirmDelete by remember(videoPost.id) { mutableStateOf(false) }
    var showModeratorDeleteDialog by remember(videoPost.id) { mutableStateOf(false) }
    var captionExpanded by remember(videoPost.id) { mutableStateOf(false) }

    var showHeartPop by remember(videoPost.id) { mutableStateOf(false) }
    val heartScale = remember { Animatable(0f) }
    val heartAlpha = remember { Animatable(0f) }
    val currentIsLiked by rememberUpdatedState(currentUserId in videoPost.likedByUids)
    val currentOnToggleLike by rememberUpdatedState(onToggleLike)

    fun triggerDoubleTapLike() {
        if (!currentIsLiked) currentOnToggleLike()
        scope.launch {
            showHeartPop = true
            heartScale.snapTo(0.45f)
            heartAlpha.snapTo(1f)
            heartScale.animateTo(
                targetValue = 1.25f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                )
            )
            delay(360L)
            launch { heartScale.animateTo(1.4f, tween(220)) }
            heartAlpha.animateTo(0f, tween(220))
            showHeartPop = false
        }
    }

    LaunchedEffect(videoPost.id, shouldPreload, remoteStreamUrl, streamFallbackRequested) {
        val needsFile = remoteStreamUrl == null || streamFallbackRequested
        if (shouldPreload && needsFile && resolvedFile == null && !isLoading) {
            isLoading = true
            resolvedFile = resolveVideoFile(videoPost).getOrNull()
            isLoading = false
        }
    }

    LaunchedEffect(isActive) {
        if (!isActive) userPaused = false
    }

    val isLiked = currentUserId in videoPost.likedByUids
    val isSaved = currentUserId in videoPost.savedByUids
    val isOwner = videoPost.userId == currentUserId
    val anyModalOpen = hasActiveModal || showMenu || confirmDelete || showModeratorDeleteDialog
    val shouldPlay = isActive && !userPaused && !anyModalOpen

    val displayAuthorName = authorProfile?.displayName?.takeIf { it.isNotBlank() }
        ?: videoPost.authorName.ifBlank { "Kindred Member" }
    val displayHandle = remember(authorProfile?.username, displayAuthorName) {
        val u = authorProfile?.username?.trim().orEmpty()
        if (u.isNotBlank()) "@$u" else displayAuthorName
    }
    val displayAuthorPhoto = authorProfile?.activeProfilePhotoUrl() ?: videoPost.authorPhoto

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        val isWideViewport = maxWidth > maxHeight && (maxWidth.value / maxHeight.value.coerceAtLeast(1f)) > 0.72f
        val stageModifier = if (isWideViewport) {
            Modifier.fillMaxHeight().aspectRatio(9f / 16f)
        } else {
            Modifier.fillMaxSize()
        }

        Box(
            modifier = stageModifier
                .background(Color(0xFF0B0A0E))
                .combinedClickable(
                    onClick = { userPaused = !userPaused },
                    onDoubleClick = { triggerDoubleTapLike() }
                )
        ) {
            if (resolvedFile != null || (remoteStreamUrl != null && !streamFallbackRequested)) {
                LoopingVideoPlayer(
                    videoFile = resolvedFile,
                    streamUri = if (streamFallbackRequested) null else remoteStreamUrl,
                    shouldPlay = shouldPlay,
                    isMuted = isMuted,
                    fitVideoToBounds = false,
                    resetToStartWhenPausedOutOfView = true,
                    isActiveInViewport = isActive,
                    onFirstFrameRendered = { isFirstFrameRendered = true },
                    onBufferingChanged = { isBuffering = it },
                    onPlaybackError = {
                        if (remoteStreamUrl != null && !streamFallbackRequested) {
                            streamFallbackRequested = true
                        }
                    },
                    onProgress = { playbackProgress = it },
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (!isFirstFrameRendered) {
                ExploreFullScreenPhotoSurface(
                    url = videoPost.thumbnailDataUrl,
                    contentDescription = videoPost.caption,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (isLoading || (shouldPlay && isBuffering && !isFirstFrameRendered)) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier
                        .size(34.dp)
                        .align(Alignment.Center)
                )
            }

            if (userPaused) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier
                        .size(64.dp)
                        .align(Alignment.Center)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Paused",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }
            }
        }

        if (showHeartPop) {
            Icon(
                imageVector = Icons.Filled.Favorite,
                contentDescription = null,
                tint = CoralRose,
                modifier = Modifier
                    .size(96.dp)
                    .align(Alignment.Center)
                    .graphicsLayer {
                        scaleX = heartScale.value
                        scaleY = heartScale.value
                        alpha = heartAlpha.value
                    }
            )
        }

        ExploreFullScreenBottomOverlay(
            isActive = isActive,
            authorName = displayAuthorName,
            authorHandle = displayHandle,
            authorPhoto = displayAuthorPhoto,
            authorUserId = videoPost.userId,
            subtitle = "Original audio • Reel",
            caption = videoPost.caption,
            captionExpanded = captionExpanded,
            onToggleCaption = { captionExpanded = !captionExpanded },
            isOwner = isOwner,
            isFollowing = isFollowing,
            isLiked = isLiked,
            likeCount = videoPost.likedByUids.size.toLong(),
            isSaved = isSaved,
            commentCount = videoPost.commentCount,
            isVideo = true,
            isMuted = isMuted,
            playbackProgress = playbackProgress,
            isModerator = isModerator,
            showMenu = showMenu,
            onShowMenuChange = { showMenu = it },
            onToggleMute = onToggleMute,
            onToggleFollow = onToggleFollow,
            onOpenAuthor = onOpenAuthor,
            onToggleLike = onToggleLike,
            onOpenComments = onOpenComments,
            onToggleSave = onToggleSave,
            onShare = {
                val sendIntent = Intent().apply {
                    action = Intent.ACTION_SEND
                    putExtra(Intent.EXTRA_TEXT, "$displayAuthorName's Reel on Kindred: ${videoPost.caption}")
                    type = "text/plain"
                }
                context.startActivity(Intent.createChooser(sendIntent, "Share reel"))
            },
            onRequestDelete = { confirmDelete = true },
            onRequestModeratorDelete = { showModeratorDeleteDialog = true },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete Reel?") },
            text = { Text("Are you sure you want to delete this reel permanently?") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }

    if (showModeratorDeleteDialog) {
        ModeratorDeletePostDialog(
            targetAuthorName = displayAuthorName,
            contentTypeLabel = "reel",
            contentPreview = videoPost.caption,
            onDismiss = { showModeratorDeleteDialog = false },
            onConfirmDelete = { reason, details ->
                showModeratorDeleteDialog = false
                onModeratorDelete(reason, details)
            }
        )
    }
}

@Composable
private fun ExploreFullScreenPhotoSurface(
    url: String?,
    contentDescription: String,
    contentScale: ContentScale,
    modifier: Modifier = Modifier
) {
    val cleanUrl = url?.trim().orEmpty()
    val bitmap = remember(cleanUrl) {
        if (cleanUrl.startsWith("data:image")) MediaImageHelper.decodeBase64DataUrl(cleanUrl) else null
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            contentScale = contentScale,
            filterQuality = FilterQuality.High,
            modifier = modifier
        )
    } else if (cleanUrl.isNotBlank()) {
        AsyncImage(
            model = cleanUrl,
            contentDescription = contentDescription,
            contentScale = contentScale,
            filterQuality = FilterQuality.High,
            modifier = modifier
        )
    } else {
        Box(modifier = modifier.background(Color(0xFF141418)))
    }
}

@Composable
private fun ExploreFullScreenBottomOverlay(
    isActive: Boolean,
    authorName: String,
    authorHandle: String,
    authorPhoto: String?,
    authorUserId: String,
    subtitle: String,
    caption: String,
    captionExpanded: Boolean,
    onToggleCaption: () -> Unit,
    isOwner: Boolean,
    isFollowing: Boolean,
    isLiked: Boolean,
    likeCount: Long,
    isSaved: Boolean,
    commentCount: Long,
    isVideo: Boolean,
    isMuted: Boolean,
    playbackProgress: Float,
    isModerator: Boolean,
    showMenu: Boolean,
    onShowMenuChange: (Boolean) -> Unit,
    onToggleMute: () -> Unit,
    onToggleFollow: () -> Unit,
    onOpenAuthor: () -> Unit,
    onToggleLike: () -> Unit,
    onOpenComments: () -> Unit,
    onToggleSave: () -> Unit,
    onShare: () -> Unit,
    onRequestDelete: () -> Unit,
    onRequestModeratorDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.45f),
                        Color.Black.copy(alpha = 0.85f)
                    )
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 14.dp, end = 10.dp, top = 28.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Bottom-left creator metadata + caption
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clickable(onClick = onOpenAuthor)
                                .then(if (isActive) Modifier.testTag("explore_fullscreen_author") else Modifier)
                        ) {
                            ProfileAvatarImage(
                                photoDataUrl = authorPhoto,
                                displayName = authorName,
                                seed = authorUserId,
                                modifier = Modifier
                                    .size(38.dp)
                                    .border(1.5.dp, Color.White, CircleShape),
                                shape = CircleShape,
                                initialsFontSizeSp = 15
                            )
                            Column(modifier = Modifier.weight(1f, fill = false)) {
                                Text(
                                    text = authorHandle,
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (!isOwner) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isFollowing) Color.White.copy(alpha = 0.16f) else Color.Transparent,
                                modifier = Modifier
                                    .border(
                                        width = 1.dp,
                                        color = Color.White.copy(alpha = 0.85f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClick = onToggleFollow)
                                    .then(if (isActive) Modifier.testTag("explore_fullscreen_follow") else Modifier)
                            ) {
                                Text(
                                    text = if (isFollowing) "Following" else "Follow",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }

                    if (caption.isNotBlank()) {
                        Text(
                            text = caption,
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (captionExpanded) 8 else 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(onClick = onToggleCaption)
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isVideo) {
                            Icon(
                                imageVector = Icons.Filled.MusicNote,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.88f),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = subtitle,
                            color = Color.White.copy(alpha = 0.82f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Bottom-right vertical Instagram action rail
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = onToggleLike,
                            modifier = Modifier
                                .size(48.dp)
                                .then(if (isActive) Modifier.testTag("explore_fullscreen_like") else Modifier)
                        ) {
                            Icon(
                                imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                contentDescription = if (isLiked) "Unlike" else "Like",
                                tint = if (isLiked) CoralRose else Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        if (likeCount > 0L) {
                            Text(
                                text = likeCount.toString(),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = onOpenComments,
                            modifier = Modifier
                                .size(48.dp)
                                .then(if (isActive) Modifier.testTag("explore_fullscreen_comments") else Modifier)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ChatBubbleOutline,
                                contentDescription = "Comments",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        if (commentCount > 0L) {
                            Text(
                                text = commentCount.toString(),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    IconButton(
                        onClick = onToggleSave,
                        modifier = Modifier
                            .size(48.dp)
                            .then(if (isActive) Modifier.testTag("explore_fullscreen_save") else Modifier)
                    ) {
                        Icon(
                            imageVector = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = if (isSaved) "Saved" else "Save",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    IconButton(
                        onClick = onShare,
                        modifier = Modifier
                            .size(48.dp)
                            .then(if (isActive) Modifier.testTag("explore_fullscreen_share") else Modifier)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Send,
                            contentDescription = "Share",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    if (isVideo) {
                        IconButton(
                            onClick = onToggleMute,
                            modifier = Modifier
                                .size(48.dp)
                                .then(if (isActive) Modifier.testTag("explore_fullscreen_mute") else Modifier)
                        ) {
                            Icon(
                                imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = if (isMuted) "Unmute" else "Mute",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    if (isOwner || isModerator) {
                        Box {
                            IconButton(
                                onClick = { onShowMenuChange(true) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = "More options",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { onShowMenuChange(false) }
                            ) {
                                if (isOwner) {
                                    DropdownMenuItem(
                                        text = { Text("Delete") },
                                        leadingIcon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null) },
                                        onClick = {
                                            onShowMenuChange(false)
                                            onRequestDelete()
                                        }
                                    )
                                } else if (isModerator) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "Remove (Moderator)",
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Filled.Shield,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        onClick = {
                                            onShowMenuChange(false)
                                            onRequestModeratorDelete()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isVideo) {
                LinearProgressIndicator(
                    progress = { playbackProgress.coerceIn(0f, 1f) },
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.25f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                )
            }
        }
    }
}

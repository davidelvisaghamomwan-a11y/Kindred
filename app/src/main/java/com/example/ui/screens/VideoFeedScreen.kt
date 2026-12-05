package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.CloudMediaStorageService
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.PublicProfile
import com.example.model.VideoPost
import com.example.ui.components.LoopingVideoPlayer
import com.example.ui.components.ModeratorDeletePostDialog
import com.example.ui.components.PostCommentsSheet
import com.example.ui.components.ProfileAvatarImage
import com.example.ui.components.VerifiedBadgeIcon
import com.example.ui.theme.CoralRose
import com.example.util.CountryFlagHelper
import com.example.util.MediaImageHelper
import com.example.util.PreparedVideoUpload
import com.example.util.VideoClipHelper
import com.example.video.ReelsPlaybackEngine
import com.example.video.ReelPlaybackPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoFeedScreen(
    videoPosts: List<VideoPost>,
    currentUserId: String,
    profilesByUid: Map<String, PublicProfile> = emptyMap(),
    resolveVideoFile: suspend (VideoPost) -> Result<File>,
    onPublishVideoPost: (caption: String, prepared: PreparedVideoUpload) -> Unit,
    onPublishVideoPostWithResult: ((caption: String, prepared: PreparedVideoUpload, onComplete: (Boolean, String?) -> Unit) -> Unit)? = null,
    onToggleLike: (postId: String, currentlyLiked: Boolean) -> Unit,
    onToggleSave: (postId: String, currentlySaved: Boolean) -> Unit = { _, _ -> },
    onDeletePost: (postId: String) -> Unit,
    onOpenAuthorProfile: (String) -> Unit,
    onBack: () -> Unit,
    onStatusMessage: (String) -> Unit = {},
    isFollowingUid: (String) -> Boolean = { false },
    onToggleFollow: (String) -> Unit = {},
    myProfile: PublicProfile? = null,
    observeComments: (String) -> Flow<List<FeedComment>> = { flowOf(emptyList()) },
    onAddComment: (String, String, FeedComment?) -> Unit = { _, _, _ -> },
    onDeleteComment: (String, String) -> Unit = { _, _ -> },
    onToggleCommentLike: (postId: String, commentId: String, currentlyLiked: Boolean) -> Unit = { _, _, _ -> },
    isModerator: Boolean = false,
    onModeratorDeletePost: ((post: VideoPost, reason: String, details: String) -> Unit)? = null,
    initialPostId: String? = null,
    uploadProgress: Float? = null,
    onLoadMore: () -> Unit = {}
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingUpload by remember { mutableStateOf<PreparedVideoUpload?>(null) }
    var captionDraft by remember { mutableStateOf("") }
    var isPreparing by remember { mutableStateOf(false) }
    var isPublishing by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    var isMuted by remember { mutableStateOf(false) }
    var muteToastVisible by remember { mutableStateOf(false) }
    var muteToastCounter by remember { mutableStateOf(0) }
    var activeCommentsVideoPost by remember { mutableStateOf<VideoPost?>(null) }
    var dismissedReelIds by remember(currentUserId) { mutableStateOf(emptySet<String>()) }
    var isReelHoldActive by remember { mutableStateOf(false) }
    val visibleVideoPosts = remember(videoPosts, dismissedReelIds) {
        videoPosts.filterNot { it.id in dismissedReelIds }
    }

    LaunchedEffect(muteToastCounter) {
        if (muteToastCounter > 0) {
            muteToastVisible = true
            delay(1_100L)
            muteToastVisible = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            VideoClipHelper.cleanupPreparedUpload(pendingUpload)
        }
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isPreparing = true
                val res = VideoClipHelper.prepareVideoForUpload(context, uri)
                isPreparing = false
                res.onSuccess { clip ->
                    VideoClipHelper.cleanupPreparedUpload(pendingUpload)
                    pendingUpload = clip
                }.onFailure { err ->
                    onStatusMessage(err.localizedMessage ?: "Unable to prepare video")
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("video_feed_screen")
    ) {
        when {
            isPreparing -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(color = CoralRose)
                    Text(
                        text = "Preparing Reel...",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            visibleVideoPosts.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Movie,
                        contentDescription = null,
                        tint = CoralRose,
                        modifier = Modifier.size(56.dp)
                    )
                    Text(
                        text = "No Reels Yet",
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Be the first to share a short 9:16 video clip on Kindred Reels.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.72f),
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = {
                            videoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CoralRose)
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Create Reel")
                    }
                }
            }

            else -> {
                val targetIndex = remember(initialPostId, visibleVideoPosts) {
                    if (initialPostId.isNullOrBlank()) 0
                    else visibleVideoPosts.indexOfFirst { it.id == initialPostId }.coerceAtLeast(0)
                }
                val pagerState = rememberPagerState(
                    initialPage = targetIndex,
                    pageCount = { visibleVideoPosts.size }
                )
                LaunchedEffect(pagerState.currentPage, visibleVideoPosts.size) {
                    if (visibleVideoPosts.isNotEmpty() && pagerState.currentPage >= visibleVideoPosts.size - 4) {
                        onLoadMore()
                    }
                }
                LaunchedEffect(initialPostId, visibleVideoPosts.size) {
                    if (!initialPostId.isNullOrBlank()) {
                        val idx = visibleVideoPosts.indexOfFirst { it.id == initialPostId }
                        if (idx >= 0 && idx != pagerState.currentPage) {
                            pagerState.scrollToPage(idx)
                        }
                    }
                }

                // Pre-buffer the next 2 upcoming Reels and 1 previous Reel for instant swipe playback
                LaunchedEffect(pagerState.currentPage, visibleVideoPosts) {
                    val candidateIndices = listOf(
                        pagerState.currentPage + 1,
                        pagerState.currentPage + 2,
                        pagerState.currentPage - 1
                    ).filter { it in visibleVideoPosts.indices }

                    candidateIndices.forEach { idx ->
                        val upcoming = visibleVideoPosts[idx]
                        val remoteUrl = upcoming.mediaDataUrl?.trim().orEmpty()
                        if (CloudMediaStorageService.isRemoteHttpUrl(remoteUrl)) {
                            launch {
                                ReelsPlaybackEngine.prefetchRemoteVideo(context, remoteUrl)
                            }
                        } else if (upcoming.chunkCount > 0L || remoteUrl.isNotBlank()) {
                            launch {
                                runCatching { resolveVideoFile(upcoming) }
                            }
                        }
                    }
                }

                VerticalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    key = { index -> visibleVideoPosts[index].id },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("reels_vertical_pager")
                ) { page ->
                    val post = visibleVideoPosts[page]
                    val isCurrentActive = !pagerState.isScrollInProgress && pagerState.currentPage == page
                    val shouldPreload = ReelPlaybackPolicy.shouldCreatePlayer(page, pagerState.currentPage)
                    ReelPageItem(
                        post = post,
                        authorProfile = profilesByUid[post.userId],
                        isActive = isCurrentActive,
                        shouldPreload = shouldPreload,
                        isMuted = isMuted,
                        currentUserId = currentUserId,
                        isFollowing = isFollowingUid(post.userId),
                        resolveVideoFile = resolveVideoFile,
                        onToggleMute = {
                            isMuted = !isMuted
                            muteToastCounter++
                        },
                        onToggleLike = { onToggleLike(post.id, currentUserId in post.likedByUids) },
                        onToggleSave = { onToggleSave(post.id, currentUserId in post.savedByUids) },
                        onDelete = { onDeletePost(post.id) },
                        onOpenAuthor = { onOpenAuthorProfile(post.userId) },
                        onToggleFollow = { onToggleFollow(post.userId) },
                        onOpenComments = { activeCommentsVideoPost = post },
                        isModerator = isModerator,
                        onModeratorDelete = onModeratorDeletePost?.let { cb ->
                            { reason, details -> cb(post, reason, details) }
                        },
                        onStatusMessage = onStatusMessage,
                        onDismissReel = { dismissedReelIds = dismissedReelIds + post.id },
                        onHoldStateChanged = { isReelHoldActive = it }
                    )
                }
            }
        }

        // Transient Mute / Unmute Feedback Pill
        AnimatedVisibility(
            visible = muteToastVisible && !isReelHoldActive,
            enter = fadeIn(tween(140)),
            exit = fadeOut(tween(240)),
            modifier = Modifier
                .align(Alignment.Center)
                .testTag("reels_mute_status_pill")
        ) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.65f),
                modifier = Modifier.size(64.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isMuted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                        contentDescription = if (isMuted) "Muted" else "Unmuted",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
        }

        // Top Gradient Scrim for header readability
        if (!isReelHoldActive) Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                    )
                )
        )

        // Floating Overlay Top Bar (Reels title, Back / Upload)
        if (!isReelHoldActive) Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                        .testTag("video_feed_back_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }
                Text(
                    text = "Reels",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    color = Color.White
                )
            }

            Surface(
                shape = RoundedCornerShape(50),
                color = CoralRose,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable {
                        videoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                        )
                    }
                    .testTag("video_feed_upload_fab")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Post Reel", tint = Color.White, modifier = Modifier.size(18.dp))
                    Text("New Reel", color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    pendingUpload?.let { upload ->
        AlertDialog(
            onDismissRequest = {
                if (!isPublishing) {
                    VideoClipHelper.cleanupPreparedUpload(pendingUpload)
                    pendingUpload = null
                    captionDraft = ""
                    uploadError = null
                }
            },
            title = { Text("Publish Reel") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Duration: ${VideoClipHelper.formatDurationLabel(upload.durationSec)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = captionDraft,
                        onValueChange = { if (it.length <= 240) captionDraft = it },
                        label = { Text("Caption & #hashtags") },
                        maxLines = 3,
                        enabled = !isPublishing,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isPublishing) {
                        val pct = ((uploadProgress ?: 0f).coerceIn(0f, 1f) * 100).toInt()
                        if (uploadProgress != null) {
                            LinearProgressIndicator(
                                progress = { uploadProgress.coerceIn(0f, 1f) },
                                color = CoralRose,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(
                                color = CoralRose,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Text(
                            text = if (pct > 0) "Uploading Reel... $pct%" else "Uploading Reel...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (uploadError != null) {
                        Text(
                            text = uploadError.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isPublishing) return@Button
                        isPublishing = true
                        uploadError = null
                        val cap = captionDraft.trim()
                        scope.launch {
                            try {
                                kotlinx.coroutines.withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                                    val pubRes = onPublishVideoPostWithResult
                                    if (pubRes != null) {
                                        var done = false
                                        pubRes(cap, upload) { success, errMsg ->
                                            done = true
                                            isPublishing = false
                                            if (success) {
                                                pendingUpload = null
                                                captionDraft = ""
                                                uploadError = null
                                            } else {
                                                if (!upload.localCachedFile.exists()) {
                                                    pendingUpload = null
                                                }
                                                uploadError = errMsg ?: "Publish failed"
                                            }
                                        }
                                        while (!done) { delay(100L) }
                                    } else {
                                        onPublishVideoPost(cap, upload)
                                        isPublishing = false
                                        pendingUpload = null
                                        captionDraft = ""
                                    }
                                }
                            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                                android.util.Log.e("VideoFeed", "Reel publish timed out", e)
                                if (!upload.localCachedFile.exists()) pendingUpload = null
                                uploadError = "Upload timed out. Check network connection."
                                isPublishing = false
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                isPublishing = false
                                throw e
                            } catch (e: Exception) {
                                android.util.Log.e("VideoFeed", "Reel publish error", e)
                                if (!upload.localCachedFile.exists()) pendingUpload = null
                                uploadError = e.localizedMessage ?: "Publish failed"
                                isPublishing = false
                            } finally {
                                isPublishing = false
                            }
                        }
                    },
                    enabled = !isPublishing,
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRose)
                ) {
                    if (isPublishing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Text("Post Reel")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (!isPublishing) {
                            VideoClipHelper.cleanupPreparedUpload(pendingUpload)
                            pendingUpload = null
                            captionDraft = ""
                            uploadError = null
                        }
                    },
                    enabled = !isPublishing
                ) { Text("Cancel") }
            }
        )
    }

    activeCommentsVideoPost?.let { vidPost ->
        val livePost = videoPosts.firstOrNull { it.id == vidPost.id } ?: vidPost
        PostCommentsSheet(
            post = FeedPost(
                id = livePost.id,
                userId = livePost.userId,
                authorName = livePost.authorName,
                authorPhoto = livePost.authorPhoto,
                authorCountry = livePost.authorCountry,
                caption = livePost.caption,
                mediaType = "VIDEO",
                mediaDataUrl = livePost.mediaDataUrl,
                thumbnailDataUrl = livePost.thumbnailDataUrl,
                likedByUids = livePost.likedByUids,
                savedByUids = livePost.savedByUids,
                commentCount = livePost.commentCount,
                createdAt = livePost.createdAt
            ),
            currentUserId = currentUserId,
            myProfile = myProfile,
            profilesByUid = profilesByUid,
            observeComments = observeComments,
            onAddComment = { postId, text, replyTo, onDone ->
                onAddComment(postId, text, replyTo)
                onDone()
            },
            onDeleteComment = onDeleteComment,
            onToggleCommentLike = onToggleCommentLike,
            onOpenProfile = { uid ->
                activeCommentsVideoPost = null
                onOpenAuthorProfile(uid)
            },
            onDismiss = { activeCommentsVideoPost = null }
        )
    }
}

@Composable
private fun ReelPageItem(
    post: VideoPost,
    authorProfile: PublicProfile? = null,
    isActive: Boolean,
    shouldPreload: Boolean = isActive,
    isMuted: Boolean,
    currentUserId: String,
    isFollowing: Boolean,
    resolveVideoFile: suspend (VideoPost) -> Result<File>,
    onToggleMute: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleSave: () -> Unit,
    onDelete: () -> Unit,
    onOpenAuthor: () -> Unit,
    onToggleFollow: () -> Unit,
    onOpenComments: () -> Unit,
    isModerator: Boolean = false,
    onModeratorDelete: ((reason: String, details: String) -> Unit)? = null,
    onStatusMessage: (String) -> Unit = {},
    onDismissReel: () -> Unit = {},
    onHoldStateChanged: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val remoteStreamUrl = remember(post.id, post.mediaDataUrl) {
        post.mediaDataUrl?.trim()?.takeIf { CloudMediaStorageService.isRemoteHttpUrl(it) }
    }
    var resolvedFile by remember(post.id) { mutableStateOf<File?>(null) }
    var isLoading by remember(post.id) { mutableStateOf(false) }
    var isBuffering by remember(post.id) { mutableStateOf(false) }
    var streamFallbackRequested by remember(post.id) { mutableStateOf(false) }
    var userPaused by remember(post.id) { mutableStateOf(false) }
    var holdPaused by remember(post.id) { mutableStateOf(false) }
    var captionExpanded by remember(post.id) { mutableStateOf(false) }
    var showOptionsMenu by remember(post.id) { mutableStateOf(false) }
    var showDeleteConfirm by remember(post.id) { mutableStateOf(false) }
    var showModeratorDeleteDialog by remember(post.id) { mutableStateOf(false) }
    var isFirstFrameRendered by remember(post.id) { mutableStateOf(false) }
    var playbackProgress by remember(post.id) { mutableFloatStateOf(0f) }

    var showHeartPop by remember(post.id) { mutableStateOf(false) }
    val heartScale = remember { Animatable(0f) }
    val heartAlpha = remember { Animatable(0f) }
    val likeScale = remember { Animatable(1f) }

    val shouldPlay = isActive && !userPaused && !holdPaused && !showDeleteConfirm && !showModeratorDeleteDialog
    val isLiked = currentUserId in post.likedByUids
    val isSaved = currentUserId in post.savedByUids
    val isOwner = post.userId == currentUserId
    val currentIsLiked by androidx.compose.runtime.rememberUpdatedState(isLiked)
    val currentOnToggleLike by androidx.compose.runtime.rememberUpdatedState(onToggleLike)

    fun triggerDoubleTapHeart() {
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
            launch {
                heartScale.animateTo(1.4f, tween(220))
            }
            heartAlpha.animateTo(0f, tween(220))
            showHeartPop = false
        }
    }

    LaunchedEffect(isLiked) {
        if (isLiked) {
            likeScale.snapTo(0.85f)
            likeScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy)
            )
        }
    }

    // Stream directly via Media3 ExoPlayer when a remote URL exists; only materialize local files
    // for inline Base64 / chunked videos or if direct streaming fails.
    LaunchedEffect(post.id, shouldPreload, remoteStreamUrl, streamFallbackRequested) {
        val needsFileResolution = remoteStreamUrl == null || streamFallbackRequested
        if (shouldPreload && needsFileResolution && resolvedFile == null && !isLoading) {
            isLoading = true
            resolvedFile = resolveVideoFile(post).getOrNull()
            isLoading = false
        }
    }

    LaunchedEffect(isActive) {
        if (!isActive) {
            userPaused = false
            holdPaused = false
        }
    }

    val displayAuthorName = authorProfile?.displayName?.takeIf { it.isNotBlank() }
        ?: post.authorName.ifBlank { "Member" }
    val displayUsername = remember(authorProfile?.username, displayAuthorName) {
        val explicit = authorProfile?.username?.trim().orEmpty()
        if (explicit.isNotBlank()) {
            "@$explicit"
        } else {
            "@" + displayAuthorName.lowercase().replace(Regex("[^a-z0-9._]"), "").ifBlank { "member" }
        }
    }
    val displayAuthorPhoto = authorProfile?.allProfilePhotos()?.firstOrNull() ?: post.authorPhoto
    val flag = CountryFlagHelper.flagEmojiForCountry(
        authorProfile?.country?.takeIf { it.isNotBlank() } ?: post.authorCountry.orEmpty()
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        val isWideViewport = maxWidth > maxHeight && (maxWidth.value / maxHeight.value.coerceAtLeast(1f)) > 0.72f
        val stageModifier = if (isWideViewport) {
            Modifier
                .fillMaxHeight()
                .aspectRatio(9f / 16f)
        } else {
            Modifier.fillMaxSize()
        }

        Box(
            modifier = stageModifier
                .background(Color(0xFF0B0A0E))
                .pointerInput(post.id, isLiked) {
                    detectTapGestures(
                        onDoubleTap = {
                            triggerDoubleTapHeart()
                        },
                        onLongPress = {
                            holdPaused = true
                            onHoldStateChanged(true)
                        },
                        onPress = {
                            tryAwaitRelease()
                            if (holdPaused) {
                                holdPaused = false
                                onHoldStateChanged(false)
                            }
                        },
                        onTap = {
                            onToggleMute()
                        }
                    )
                }
                .testTag("reel_page_${post.id}")
        ) {
            val activeStreamUri = if (streamFallbackRequested) null else remoteStreamUrl
            val activeFile = resolvedFile
            val hasMediaSource = activeFile != null || activeStreamUri != null

            if (shouldPreload && hasMediaSource) {
                LoopingVideoPlayer(
                    videoFile = activeFile,
                    streamUri = activeStreamUri,
                    shouldPlay = shouldPlay,
                    isMuted = isMuted,
                    fitVideoToBounds = false,
                    resetToStartWhenPausedOutOfView = true,
                    isActiveInViewport = isActive,
                    onFirstFrameRendered = { isFirstFrameRendered = true },
                    onBufferingChanged = { buffering -> isBuffering = buffering },
                    onPlaybackError = {
                        if (activeFile == null && remoteStreamUrl != null && !streamFallbackRequested) {
                            streamFallbackRequested = true
                        }
                    },
                    onProgress = { playbackProgress = it },
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (!hasMediaSource || !isFirstFrameRendered) {
                val thumb = remember(post.thumbnailDataUrl) {
                    post.thumbnailDataUrl?.let { MediaImageHelper.decodeBase64DataUrl(it) }
                }
                val isRemoteThumb = post.thumbnailDataUrl?.startsWith("http://", ignoreCase = true) == true ||
                    post.thumbnailDataUrl?.startsWith("https://", ignoreCase = true) == true
                if (thumb != null) {
                    Image(
                        bitmap = thumb,
                        contentDescription = "Reel thumbnail",
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (isRemoteThumb) {
                    AsyncImage(
                        model = post.thumbnailDataUrl,
                        contentDescription = "Reel thumbnail",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            if ((isLoading || (isBuffering && isActive)) && !userPaused && !holdPaused) {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.85f),
                    strokeWidth = 2.5.dp,
                    modifier = Modifier
                        .size(34.dp)
                        .align(Alignment.Center)
                )
            }

            // Play/Pause indicator overlay
            AnimatedVisibility(
                visible = userPaused && !isLoading,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(180)),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier.size(68.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Paused",
                            tint = Color.White,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }
            }

            // Double-Tap Floating Heart Overlay
            if (showHeartPop) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Favorite,
                        contentDescription = "Liked",
                        tint = Color.White.copy(alpha = heartAlpha.value),
                        modifier = Modifier
                            .size(108.dp)
                            .scale(heartScale.value)
                            .graphicsLayer { shadowElevation = 24f }
                    )
                }
            }

            // Bottom Gradient Scrim for text readability
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(310.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.42f),
                                Color.Black.copy(alpha = 0.88f)
                            )
                        )
                    )
            )

            // Bottom Left: Author profile, username, follow button, expandable caption, audio pill
            if (!holdPaused) Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(0.76f)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, bottom = 22.dp, end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clickable(onClick = onOpenAuthor)
                            .testTag("reel_author_row_${post.id}")
                    ) {
                        ProfileAvatarImage(
                            photoDataUrl = displayAuthorPhoto,
                            displayName = displayAuthorName,
                            seed = post.userId,
                            modifier = Modifier
                                .size(38.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape),
                            shape = CircleShape,
                            initialsFontSizeSp = 14
                        )
                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = buildString {
                                        append(displayUsername)
                                        if (flag.isNotBlank()) append(" $flag")
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (authorProfile?.isVerified == true || authorProfile?.verifiedTier == "MODERATOR_VERIFIED") {
                                    VerifiedBadgeIcon(size = 15.dp)
                                }
                            }
                            if (displayAuthorName.isNotBlank()) {
                                Text(
                                    text = if (post.isSponsored) "Sponsored • Paid partnership" else displayAuthorName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (post.isSponsored) Color(0xFF8E8E93) else Color.White.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (!isOwner) {
                        val label = if (isFollowing) "Following" else "Follow"
                        OutlinedButton(
                            onClick = onToggleFollow,
                            border = BorderStroke(
                                1.dp,
                                if (isFollowing) Color.White.copy(alpha = 0.75f) else CoralRose
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isFollowing) Color.Black.copy(alpha = 0.35f) else CoralRose,
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            modifier = Modifier
                                .height(30.dp)
                                .testTag("reel_follow_btn_${post.id}")
                        ) {
                            Text(
                                text = label,
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (post.caption.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .clickable { captionExpanded = !captionExpanded }
                            .testTag("reel_caption_${post.id}")
                    ) {
                        Text(
                            text = post.caption,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.5.sp,
                                lineHeight = 18.sp
                            ),
                            color = Color.White.copy(alpha = 0.95f),
                            maxLines = if (captionExpanded) 8 else 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (post.caption.length > 72 || post.caption.contains('\n')) {
                            Text(
                                text = if (captionExpanded) "Show less" else "more",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.72f)
                            )
                        }
                    }
                }

                if (post.isSponsored) {
                    Button(
                        onClick = {
                            val targetUrl = post.sponsorUrl.takeIf { it.isNotBlank() } ?: "https://www.kindredapp.example"
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))
                                context.startActivity(intent)
                            }.onFailure {
                                onStatusMessage("Opening sponsored link...")
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF0095F6), // Instagram Blue Ad CTA
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 4.dp)
                            .testTag("reel_ad_cta_button_${post.id}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = post.sponsorCtaLabel.ifBlank { "Shop Now" },
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelLarge
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.42f))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = "$displayUsername • Original audio",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                        color = Color.White.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE)
                    )
                }
            }

            // Bottom Right Action Column: Like, Comment, Share, Save, Mute/Unmute, Pause/Play, Delete
            if (!holdPaused) Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 14.dp, bottom = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Like
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = onToggleLike,
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                            .testTag("reel_like_btn_${post.id}")
                    ) {
                        Icon(
                            imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = "Like reel",
                            tint = if (isLiked) CoralRose else Color.White,
                            modifier = Modifier
                                .size(27.dp)
                                .scale(likeScale.value)
                        )
                    }
                    Text(
                        text = "${post.likedByUids.size}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Comment
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = onOpenComments,
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                            .testTag("reel_comment_btn_${post.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ChatBubble,
                            contentDescription = "Comments",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = "${post.commentCount}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Share
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = {
                            val sendIntent = Intent().apply {
                                action = Intent.ACTION_SEND
                                putExtra(
                                    Intent.EXTRA_TEXT,
                                    "Watch $displayAuthorName's Reel on Kindred: ${post.caption}"
                                )
                                type = "text/plain"
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Share Reel"))
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                            .testTag("reel_share_btn_${post.id}")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Share reel",
                            tint = Color.White,
                            modifier = Modifier.size(23.dp)
                        )
                    }
                    Text(
                        text = "Share",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // More options: session dismissal, copy/share, report entry point and save.
                Box {
                    IconButton(
                        onClick = { showOptionsMenu = true },
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                            .testTag("reel_more_btn_${post.id}")
                    ) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = Color.White)
                    }
                    DropdownMenu(
                        expanded = showOptionsMenu,
                        onDismissRequest = { showOptionsMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Not interested") },
                            onClick = { showOptionsMenu = false; onDismissReel() }
                        )
                        DropdownMenuItem(
                            text = { Text("Copy Reel ID") },
                            leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                            onClick = {
                                showOptionsMenu = false
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Kindred Reel", post.id))
                                onStatusMessage("Reel ID copied")
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Report") },
                            leadingIcon = { Icon(Icons.Filled.Flag, contentDescription = null) },
                            onClick = {
                                showOptionsMenu = false
                                onStatusMessage("Reporting is not connected to this Reels menu yet.")
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (isSaved) "Remove saved Reel" else "Save Reel") },
                            onClick = { showOptionsMenu = false; onToggleSave() }
                        )
                    }
                }

                // Save / Bookmark
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = onToggleSave,
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                            .testTag("reel_save_btn_${post.id}")
                    ) {
                        Icon(
                            imageVector = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = if (isSaved) "Unsave reel" else "Save reel",
                            tint = if (isSaved) Color(0xFFFFD54F) else Color.White,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                    Text(
                        text = if (isSaved) "Saved" else "Save",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Mute / Unmute
                IconButton(
                    onClick = onToggleMute,
                    modifier = Modifier
                        .size(48.dp)
                        .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                        .testTag("reel_mute_btn_${post.id}")
                ) {
                    Icon(
                        imageVector = if (isMuted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                        contentDescription = if (isMuted) "Unmute" else "Mute",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }

                // Play / Pause
                IconButton(
                    onClick = { userPaused = !userPaused },
                    modifier = Modifier
                        .size(48.dp)
                        .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                        .testTag("reel_play_pause_btn_${post.id}")
                ) {
                    Icon(
                        imageVector = if (userPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        contentDescription = if (userPaused) "Play" else "Pause",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }

                if (isOwner) {
                    IconButton(
                        onClick = { showDeleteConfirm = true },
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                            .testTag("delete_video_reel_button_${post.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "Delete reel",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                } else if (isModerator && onModeratorDelete != null) {
                    IconButton(
                        onClick = { showModeratorDeleteDialog = true },
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.36f), CircleShape)
                            .testTag("moderator_delete_video_reel_button_${post.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = "Remove reel (Moderator)",
                            tint = Color(0xFFFF6B6B),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

                // Spinning audio artwork badge. An infinite transition replaces the hand-rolled
                // `while (true) animateTo` loop, which never completed: Compose idling therefore
                // never went idle (Robolectric tests timed out) and the badge kept requesting
                // frames even while the reel was not the active page.
                val albumRotationDegrees = if (isActive) {
                    val albumTransition = rememberInfiniteTransition(label = "reel_album_rotation")
                    albumTransition.animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 8_000, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart
                        ),
                        label = "reel_album_rotation_degrees"
                    ).value
                } else {
                    0f
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 16.dp, bottom = 92.dp)
                        .size(42.dp)
                        .graphicsLayer { rotationZ = albumRotationDegrees }
                        .clip(CircleShape)
                        .border(2.dp, Color.White.copy(alpha = 0.8f), CircleShape)
                        .background(Color.DarkGray),
                    contentAlignment = Alignment.Center
                ) {
                    val albumThumb = post.thumbnailDataUrl ?: displayAuthorPhoto
                    if (!albumThumb.isNullOrBlank()) {
                        AsyncImage(
                            model = albumThumb,
                            contentDescription = "Audio artwork",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(CircleShape)
                        )
                    } else {
                        Icon(Icons.Filled.MusicNote, contentDescription = "Audio", tint = Color.White)
                    }
                }


            // Thin playback progress bar at the very bottom inside safe area
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .fillMaxWidth()
                    .padding(bottom = 6.dp, start = 14.dp, end = 14.dp)
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.28f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(playbackProgress.coerceIn(0f, 1f))
                        .background(Color.White)
                )
            }
        }

        if (showDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = { Text("Delete Video?") },
                text = { Text("Are you sure you want to delete this video? This action cannot be undone.") },
                confirmButton = {
                    Button(
                        onClick = {
                            showDeleteConfirm = false
                            onDelete()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("confirm_delete_video_reel_${post.id}")
                    ) {
                        Text("Delete")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showDeleteConfirm = false },
                        modifier = Modifier.testTag("cancel_delete_video_reel_${post.id}")
                    ) {
                        Text("Cancel")
                    }
                }
            )
        }

        if (showModeratorDeleteDialog && onModeratorDelete != null) {
            ModeratorDeletePostDialog(
                targetAuthorName = displayAuthorName,
                contentTypeLabel = "reel",
                contentPreview = post.caption,
                onDismiss = { showModeratorDeleteDialog = false },
                onConfirmDelete = { reason, details ->
                    showModeratorDeleteDialog = false
                    onModeratorDelete(reason, details)
                }
            )
        }
    }
}

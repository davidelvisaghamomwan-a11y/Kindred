package com.example.ui.components

import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.KindredConstants
import com.example.model.PublicProfile
import com.example.ui.theme.CoralRose
import com.example.util.CountryFlagHelper
import com.example.util.MediaImageHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

private val InstagramBlue = Color(0xFF0095F6)

/**
 * Stable Instagram-style photo frame. Every carousel page and every post keeps the same
 * 4:5 measurement while Coil loads images; ContentScale.Fit preserves the complete upload.
 */
private const val PHOTO_FRAME_ASPECT_RATIO = 4f / 5f
private val FeedCardSurface = Color(0xFFFFFFFF)
private val FeedCardPrimaryInk = Color(0xFF111111)
private val FeedCardSecondaryInk = Color(0xFF737373)
private val FeedCardTimestampInk = Color(0xFF8E8E93)
private val FeedCardPillSurface = Color(0xFFEFEFEF)
private val FeedCardPillFollowingSurface = Color(0xFFFAFAFA)
private val FeedCardBorderSubtle = Color(0xFFDBDBDB)
private val FeedCardMediaPlaceholder = Color(0xFFF5F5F5)

@Composable
fun InstagramFeedPostCard(
    post: FeedPost,
    authorProfile: PublicProfile? = null,
    currentUserId: String,
    isFollowing: Boolean = false,
    isSuggested: Boolean = false,
    onDismissSuggestion: () -> Unit = {},
    onToggleFollow: () -> Unit = {},
    resolveVideoFile: suspend (FeedPost) -> Result<File>,
    onToggleLike: () -> Unit,
    onToggleSave: () -> Unit,
    onOpenComments: () -> Unit,
    onDeletePost: () -> Unit,
    onOpenAuthor: () -> Unit,
    hasUnviewedStory: Boolean = false,
    onOpenStory: () -> Unit = {},
    onOpenMention: (String) -> Unit = {},
    onOpenHashtag: (String) -> Unit = {},
    onReportPost: () -> Unit = {},
    isModerator: Boolean = false,
    onModeratorDeletePost: ((reason: String, details: String) -> Unit)? = null,
    isVisibleForAutoPlay: Boolean = false,
    isMuted: Boolean? = null,
    onToggleMute: (() -> Unit)? = null,
    observeComments: ((String) -> Flow<List<FeedComment>>)? = null,
    onToggleCommentLike: (postId: String, commentId: String, currentlyLiked: Boolean) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLiked = currentUserId in post.likedByUids
    val isSaved = currentUserId in post.savedByUids
    val isOwner = post.userId == currentUserId

    val displayAuthorName = authorProfile?.displayName?.takeIf { it.isNotBlank() }
        ?: post.authorName.ifBlank { "Kindred Member" }
    val displayAuthorPhoto = authorProfile?.activeProfilePhotoUrl() ?: post.authorPhoto

    val timeLabel = remember(post.createdAt) {
        post.createdAt?.toDate()?.let { date ->
            val diffMs = (System.currentTimeMillis() - date.time).coerceAtLeast(0L)
            val diffMinutes = diffMs / 60_000
            val diffHours = diffMinutes / 60
            val diffDays = diffHours / 24
            when {
                diffMinutes < 1 -> "Just now"
                diffMinutes < 60 -> "${diffMinutes}m ago"
                diffHours < 24 -> "${diffHours}h ago"
                diffDays < 7 -> "${diffDays}d ago"
                else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(date)
            }
        } ?: "Just now"
    }

    var showMenu by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember(post.id) { mutableStateOf(false) }
    var showModeratorDeleteDialog by remember(post.id) { mutableStateOf(false) }
    var showHeartPop by remember { mutableStateOf(false) }
    val heartScale = remember { Animatable(0.2f) }
    val heartAlpha = remember { Animatable(1f) }
    val likeScale = remember { Animatable(1f) }

    val currentIsLiked by rememberUpdatedState(isLiked)
    val currentOnToggleLike by rememberUpdatedState(onToggleLike)

    fun handlePostTapLikeToggle() {
        val willLike = !currentIsLiked
        currentOnToggleLike()
        scope.launch {
            launch {
                likeScale.animateTo(1.35f, spring(Spring.DampingRatioMediumBouncy))
                likeScale.animateTo(1f)
            }
            if (willLike) {
                showHeartPop = true
                heartScale.snapTo(0.2f)
                heartAlpha.snapTo(1f)
                heartScale.animateTo(
                    targetValue = 1.3f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )
                heartScale.animateTo(
                    targetValue = 1.0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessLow
                    )
                )
                delay(500L)
                launch {
                    heartScale.animateTo(
                        targetValue = 1.2f,
                        animationSpec = tween(durationMillis = 250)
                    )
                }
                heartAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 250)
                )
                showHeartPop = false
            }
        }
    }

    // Video State: Prefetch video file immediately so it starts playing muted on scroll into view
    var userPaused by remember(post.id) { mutableStateOf(false) }
    var localMuted by remember(post.id) { mutableStateOf(true) }
    val effectiveMuted = isMuted ?: localMuted
    val handleToggleMute: () -> Unit = onToggleMute ?: { localMuted = !localMuted }
    var resolvedVideoFile by remember(post.id) { mutableStateOf<File?>(null) }
    var loadingVideo by remember(post.id) { mutableStateOf(false) }
    var isFirstFrameRendered by remember(post.id) { mutableStateOf(false) }

    LaunchedEffect(isVisibleForAutoPlay) {
        if (!isVisibleForAutoPlay) {
            userPaused = false
        }
    }

    val playVideo = isVisibleForAutoPlay && !userPaused

    LaunchedEffect(post.id, post.mediaType) {
        if (post.mediaType == "VIDEO" && resolvedVideoFile == null && !loadingVideo) {
            loadingVideo = true
            resolvedVideoFile = resolveVideoFile(post).getOrNull()
            loadingVideo = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(FeedCardSurface)
            .testTag("feed_post_card_${post.id}")
    ) {
        if (isSuggested) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Suggested for you",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = FeedCardSecondaryInk
                )
                IconButton(
                    onClick = onDismissSuggestion,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Dismiss suggestion",
                        tint = FeedCardSecondaryInk,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // 1. Instagram-style identity header: story avatar, username, badge, metadata and actions.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clickable(onClick = onOpenStory)
                    .testTag("post_story_avatar_${post.id}"),
                contentAlignment = Alignment.Center
            ) {
                ProfileAvatarImage(
                    photoDataUrl = displayAuthorPhoto,
                    displayName = displayAuthorName,
                    seed = post.userId,
                    modifier = Modifier
                        .size(if (hasUnviewedStory) 31.dp else 34.dp)
                        .clip(CircleShape),
                    shape = CircleShape,
                    initialsFontSizeSp = 14
                )
                if (hasUnviewedStory) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .border(
                                width = 2.dp,
                                brush = Brush.sweepGradient(
                                    listOf(
                                        Color(0xFFFFC857),
                                        Color(0xFFFF5A5F),
                                        Color(0xFFB12CDB),
                                        Color(0xFF7B61FF),
                                        Color(0xFFFFC857)
                                    )
                                ),
                                shape = CircleShape
                            )
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .border(0.5.dp, FeedCardBorderSubtle, CircleShape)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val headerHandle = authorProfile?.username?.trim()?.takeIf { it.isNotBlank() }
                    Text(
                        text = headerHandle ?: displayAuthorName,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = FeedCardPrimaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clickable(onClick = onOpenAuthor)
                            .testTag("post_author_username_${post.id}")
                    )
                    if (authorProfile?.isVerified == true || authorProfile?.verifiedTier == "MODERATOR_VERIFIED") {
                        VerifiedBadgeIcon(size = 14.dp)
                    }
                    TestBadgePill(
                        isTestAccount = post.isTestAccount || authorProfile?.isTestAccount == true,
                        isModerator = isModerator
                    )
                }

                val secondaryMetadata = when {
                    post.mediaType == "VIDEO" -> "$displayAuthorName • Original audio"
                    post.location.isNotBlank() -> post.location
                    else -> ""
                }
                if (secondaryMetadata.isNotBlank()) {
                    Text(
                        text = secondaryMetadata,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            lineHeight = 14.sp
                        ),
                        color = FeedCardSecondaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (!isOwner) {
                    val followLabel = if (isFollowing) "Following" else "Follow"
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = if (isFollowing) FeedCardPillFollowingSurface else FeedCardPillSurface,
                        modifier = Modifier
                            .height(32.dp)
                            .then(
                                if (isFollowing) {
                                    Modifier.border(0.8.dp, FeedCardBorderSubtle, RoundedCornerShape(18.dp))
                                } else {
                                    Modifier
                                }
                            )
                            .clickable(onClick = onToggleFollow)
                            .testTag("post_follow_btn_${post.id}")
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = followLabel,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (isFollowing) FeedCardSecondaryInk else FeedCardPrimaryInk
                            )
                        }
                    }
                }

                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "Post options",
                            tint = FeedCardPrimaryInk,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        if (isOwner) {
                            DropdownMenuItem(
                                text = { Text("Delete Post") },
                                leadingIcon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    showDeleteConfirm = true
                                }
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Report Post") },
                                leadingIcon = { Icon(Icons.Filled.Flag, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onReportPost()
                                }
                            )
                            if (isModerator && onModeratorDeletePost != null) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Remove Post (Moderator)",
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
                                        showMenu = false
                                        showModeratorDeleteDialog = true
                                    },
                                    modifier = Modifier.testTag("moderator_delete_post_menu_${post.id}")
                                )
                            }
                        }
                        DropdownMenuItem(
                            text = { Text("Share Post") },
                            leadingIcon = { Icon(Icons.Filled.Share, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                val sendIntent = Intent().apply {
                                    action = Intent.ACTION_SEND
                                    putExtra(Intent.EXTRA_TEXT, "$displayAuthorName's post on Kindred: ${post.caption}")
                                    type = "text/plain"
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "Share post"))
                            }
                        )
                    }
                }
            }
        }

        // 2. Post Media Presentation (Full-bleed, high-resolution, aspect-ratio-preserving)
        val photoUrls = remember(post.id, post.mediaDataUrl, post.mediaUrls) { post.allPhotoUrls() }
        val decodedBitmaps = remember(post.id, photoUrls) {
            photoUrls.associateWith { url ->
                if (url.startsWith("data:image")) MediaImageHelper.decodeBase64DataUrl(url) else null
            }
        }
        var detectedVideoAspectRatio by remember(post.id) {
            mutableFloatStateOf(KindredConstants.FEED_VIDEO_ASPECT_RATIO)
        }
        // Derive local photo geometry before first paint so portrait, landscape and square
        // uploads retain their native proportions. Remote photos use the stable 4:5 fallback
        // until dimensions are available, preventing a late layout jump.
        val firstPhotoAspectRatio = remember(photoUrls, decodedBitmaps) {
            photoUrls.firstOrNull()?.let { url ->
                decodedBitmaps[url]?.let { bitmap ->
                    if (bitmap.height > 0) bitmap.width.toFloat() / bitmap.height.toFloat() else null
                }
            }?.coerceIn(0.5f, 1.91f)
        }
        val mediaAspectRatio = when {
            post.mediaType == "TEXT" && photoUrls.isEmpty() -> 1.5f
            post.mediaType == "VIDEO" -> detectedVideoAspectRatio.coerceIn(0.8f, 1.91f)
            else -> firstPhotoAspectRatio ?: PHOTO_FRAME_ASPECT_RATIO
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .aspectRatio(mediaAspectRatio)
                .background(if (post.mediaType == "VIDEO") Color(0xFF0D0C10) else FeedCardMediaPlaceholder)
                // Tap handling yields drag gestures to the horizontal carousel or vertical feed.
                .clickable(onClick = { handlePostTapLikeToggle() })
                .testTag("feed_post_media_${post.id}"),
            contentAlignment = Alignment.Center
        ) {
            when {
                post.mediaType == "VIDEO" -> {
                    val file = resolvedVideoFile
                    if (file != null) {
                        LoopingVideoPlayer(
                            videoFile = file,
                            shouldPlay = playVideo,
                            isMuted = effectiveMuted,
                            isActiveInViewport = isVisibleForAutoPlay,
                            fitVideoToBounds = true,
                            onVideoSizeChanged = { width, height ->
                                if (width > 0 && height > 0) {
                                    detectedVideoAspectRatio =
                                        (width.toFloat() / height.toFloat()).coerceIn(0.8f, 1.91f)
                                }
                            },
                            onFirstFrameRendered = { isFirstFrameRendered = true },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (file == null || !isFirstFrameRendered || (!playVideo && !loadingVideo)) {
                        val thumb = remember(post.thumbnailDataUrl) {
                            post.thumbnailDataUrl?.let { MediaImageHelper.decodeBase64DataUrl(it) }
                        }
                        val isRemoteThumb = post.thumbnailDataUrl?.startsWith("http://", ignoreCase = true) == true ||
                            post.thumbnailDataUrl?.startsWith("https://", ignoreCase = true) == true
                        if ((file == null || !isFirstFrameRendered) && thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = "Video preview",
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.High,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if ((file == null || !isFirstFrameRendered) && isRemoteThumb) {
                            val optimizedThumbModel = remember(post.thumbnailDataUrl) {
                                com.example.data.KindredMediaConfig.optimizedImageModel(
                                    post.thumbnailDataUrl,
                                    maxWidth = 720
                                ) ?: post.thumbnailDataUrl
                            }
                            AsyncImage(
                                model = optimizedThumbModel,
                                contentDescription = "Video preview",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (loadingVideo && file == null) {
                            CircularProgressIndicator(color = CoralRose)
                        } else if (userPaused || file == null) {
                            Surface(
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.45f),
                                modifier = Modifier.size(56.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.PlayArrow,
                                        contentDescription = "Play video",
                                        tint = Color.White,
                                        modifier = Modifier.size(34.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Play/Pause control bottom-start so tapping post still toggles like/unlike
                    if (file != null) {
                        IconButton(
                            onClick = { userPaused = !userPaused },
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(10.dp)
                                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                                .size(34.dp)
                                .testTag("feed_video_play_pause_${post.id}")
                        ) {
                            Icon(
                                imageVector = if (playVideo) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (playVideo) "Pause video" else "Play video",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // Mute/Unmute audio control
                    IconButton(
                        onClick = handleToggleMute,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp)
                            .size(48.dp)
                            .testTag("feed_post_mute_${post.id}")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (effectiveMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = if (effectiveMuted) "Unmute audio" else "Mute audio",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                photoUrls.size > 1 -> {
                    val pagerState = rememberPagerState(pageCount = { photoUrls.size })
                    HorizontalPager(
                        state = pagerState,
                        key = { page -> "${post.id}_photo_$page" },
                        beyondViewportPageCount = 1,
                        userScrollEnabled = true,
                        modifier = Modifier.fillMaxSize()
                    ) { page ->
                        val url = photoUrls[page]
                        val bmp = decodedBitmaps[url]
                        val pagerImageModifier = Modifier.fillMaxSize()
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "Photo ${page + 1}",
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.High,
                                modifier = pagerImageModifier
                            )
                        } else {
                            val optimizedSlideModel = remember(url) {
                                com.example.data.KindredMediaConfig.optimizedImageModel(url, maxWidth = 1080) ?: url
                            }
                            AsyncImage(
                                model = optimizedSlideModel,
                                contentDescription = "Photo ${page + 1}",
                                contentScale = ContentScale.Fit,
                                modifier = pagerImageModifier
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Black.copy(alpha = 0.65f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = "${pagerState.currentPage + 1}/${photoUrls.size}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 8.dp)
                    ) {
                        repeat(photoUrls.size) { i ->
                            val active = pagerState.currentPage == i
                            Box(
                                modifier = Modifier
                                    .size(if (active) 7.dp else 5.dp)
                                    .clip(CircleShape)
                                    .background(if (active) InstagramBlue else Color.White.copy(alpha = 0.55f))
                            )
                        }
                    }
                }

                photoUrls.size == 1 -> {
                    val url = photoUrls.first()
                    val bmp = decodedBitmaps[url]
                    val singlePhotoModifier = Modifier.fillMaxSize()
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = "Post photo",
                            contentScale = ContentScale.Fit,
                            filterQuality = FilterQuality.High,
                            modifier = singlePhotoModifier
                        )
                    } else {
                        val optimizedPhotoModel = remember(url) {
                            com.example.data.KindredMediaConfig.optimizedImageModel(url, maxWidth = 1080) ?: url
                        }
                        AsyncImage(
                            model = optimizedPhotoModel,
                            contentDescription = "Post photo",
                            contentScale = ContentScale.Fit,
                            modifier = singlePhotoModifier
                        )
                    }
                }

                else -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(FeedCardMediaPlaceholder),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = post.caption.take(120),
                            style = MaterialTheme.typography.headlineSmall,
                            color = FeedCardPrimaryInk,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                }
            }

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
                            .size(105.dp)
                            .scale(heartScale.value)
                            .graphicsLayer {
                                shadowElevation = 20f
                            }
                    )
                }
            }
        }

        // 3. Post Actions Row: Minimalist Instagram icons aligned with header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clickable {
                            scope.launch {
                                likeScale.animateTo(1.35f, spring(Spring.DampingRatioMediumBouncy))
                                likeScale.animateTo(1f)
                            }
                            onToggleLike()
                        }
                        .padding(vertical = 2.dp)
                        .testTag("feed_like_button_${post.id}")
                ) {
                    Icon(
                        imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = "Like",
                        tint = if (isLiked) CoralRose else FeedCardPrimaryInk,
                        modifier = Modifier
                            .size(25.dp)
                            .scale(likeScale.value)
                    )
                    if (post.likedByUids.isNotEmpty()) {
                        Text(
                            text = "${post.likedByUids.size}",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = FeedCardPrimaryInk
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clickable(onClick = onOpenComments)
                        .padding(vertical = 2.dp)
                        .testTag("feed_comment_button_${post.id}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ChatBubbleOutline,
                        contentDescription = "Comment",
                        tint = FeedCardPrimaryInk,
                        modifier = Modifier.size(23.dp)
                    )
                    if (post.commentCount > 0) {
                        Text(
                            text = "${post.commentCount}",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = FeedCardPrimaryInk
                        )
                    }
                }

                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Send,
                    contentDescription = "Share",
                    tint = FeedCardPrimaryInk,
                    modifier = Modifier
                        .size(23.dp)
                        .clickable {
                            val sendIntent = Intent().apply {
                                action = Intent.ACTION_SEND
                                putExtra(Intent.EXTRA_TEXT, "Check out $displayAuthorName's post on Kindred: ${post.caption}")
                                type = "text/plain"
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Share post"))
                        }
                        .testTag("feed_share_button_${post.id}")
                )
            }

            Icon(
                imageVector = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                contentDescription = "Save post",
                tint = FeedCardPrimaryInk,
                modifier = Modifier
                    .size(25.dp)
                    .clickable(onClick = onToggleSave)
                    .testTag("feed_save_button_${post.id}")
            )
        }

        // 4. Expandable Caption, Hashtags, Expandable Comments & Timestamp
        var isCaptionExpanded by remember(post.id) { mutableStateOf(false) }
        var hasCaptionOverflow by remember(post.id, post.caption) { mutableStateOf(false) }
        var isCommentsExpanded by remember(post.id) { mutableStateOf(false) }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize()
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (post.caption.isNotBlank()) {
                val captionAuthorLabel = authorProfile?.username?.trim()?.takeIf { it.isNotBlank() }
                    ?: displayAuthorName
                val captionAnnotated = remember(post.caption, captionAuthorLabel) {
                    buildAnnotatedString {
                        pushStringAnnotation("author", post.userId)
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = FeedCardPrimaryInk)) {
                            append(captionAuthorLabel)
                        }
                        pop()
                        append(" ")
                        val tokenRegex = Regex("(?<![A-Za-z0-9_])([@#][A-Za-z0-9_.]+)")
                        var cursor = 0
                        tokenRegex.findAll(post.caption).forEach { match ->
                            if (match.range.first > cursor) {
                                append(post.caption.substring(cursor, match.range.first))
                            }
                            val token = match.value
                            val tag = if (token.startsWith("@")) "mention" else "hashtag"
                            pushStringAnnotation(tag, token.drop(1))
                            withStyle(
                                SpanStyle(
                                    color = InstagramBlue,
                                    fontWeight = FontWeight.Medium
                                )
                            ) { append(token) }
                            pop()
                            cursor = match.range.last + 1
                        }
                        if (cursor < post.caption.length) append(post.caption.substring(cursor))
                    }
                }
                ClickableText(
                    text = captionAnnotated,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        color = FeedCardPrimaryInk
                    ),
                    maxLines = if (isCaptionExpanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { layout ->
                        if (!isCaptionExpanded) hasCaptionOverflow = layout.hasVisualOverflow
                    },
                    onClick = { offset ->
                        val annotation = captionAnnotated.getStringAnnotations(
                            start = offset,
                            end = offset
                        ).firstOrNull()
                        if (annotation != null) {
                            when (annotation.tag) {
                                "author" -> onOpenAuthor()
                                "mention" -> onOpenMention(annotation.item)
                                "hashtag" -> onOpenHashtag(annotation.item)
                            }
                        } else if (hasCaptionOverflow || isCaptionExpanded || post.caption.length > 90) {
                            isCaptionExpanded = !isCaptionExpanded
                        }
                    },
                    modifier = Modifier.testTag("feed_caption_${post.id}")
                )
                if (hasCaptionOverflow || post.caption.length > 90 || isCaptionExpanded) {
                    Text(
                        text = if (isCaptionExpanded) "less" else "... more",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = FeedCardSecondaryInk,
                        modifier = Modifier
                            .clickable { isCaptionExpanded = !isCaptionExpanded }
                            .padding(vertical = 1.dp)
                            .testTag("feed_caption_toggle_${post.id}")
                    )
                }
            }

            val count = post.commentCount.coerceAtLeast(0L)
            if (count > 0) {
                Text(
                    text = if (isCommentsExpanded) {
                        "Hide comments"
                    } else {
                        "View all $count ${if (count == 1L) "comment" else "comments"}"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = FeedCardSecondaryInk,
                    modifier = Modifier
                        .clickable {
                            if (observeComments != null) {
                                isCommentsExpanded = !isCommentsExpanded
                            } else {
                                onOpenComments()
                            }
                        }
                        .padding(vertical = 1.dp)
                        .testTag("feed_expand_comments_${post.id}")
                )

                if (isCommentsExpanded && observeComments != null) {
                    val inlineComments by remember(post.id, observeComments) {
                        observeComments(post.id)
                    }.collectAsStateWithLifecycle(initialValue = emptyList())
                    val threads = remember(inlineComments) { buildCommentThreads(inlineComments) }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp, bottom = 2.dp)
                            .testTag("feed_inline_comments_${post.id}")
                    ) {
                        threads.take(4).forEach { thread ->
                            val c = thread.rootComment
                            val cProfile = profilesByUidSafe(authorProfile, c)
                            val cAuthor = c.authorName.ifBlank { cProfile?.displayName ?: "Member" }
                            val cPhoto = c.authorPhoto ?: cProfile?.activeProfilePhotoUrl()
                            val cLiked = currentUserId in c.likedByUids
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ProfileAvatarImage(
                                    photoDataUrl = cPhoto,
                                    displayName = cAuthor,
                                    seed = c.userId,
                                    modifier = Modifier.size(22.dp),
                                    shape = CircleShape,
                                    initialsFontSizeSp = 9
                                )
                                Text(
                                    text = buildAnnotatedString {
                                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = FeedCardPrimaryInk)) {
                                            append(cAuthor)
                                            append(" ")
                                        }
                                        withStyle(SpanStyle(color = FeedCardPrimaryInk)) {
                                            append(c.text)
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = if (cLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                    contentDescription = "Like comment",
                                    tint = if (cLiked) CoralRose else FeedCardSecondaryInk,
                                    modifier = Modifier
                                        .size(15.dp)
                                        .clickable { onToggleCommentLike(post.id, c.id, cLiked) }
                                )
                            }
                            thread.replies.firstOrNull()?.let { firstReply ->
                                val rAuthor = firstReply.authorName.ifBlank { "Member" }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 30.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = buildAnnotatedString {
                                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = FeedCardPrimaryInk)) {
                                                append(rAuthor)
                                                append(" ")
                                            }
                                            withStyle(SpanStyle(color = FeedCardPrimaryInk)) {
                                                append(firstReply.text)
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                        Text(
                            text = "Add a comment or reply...",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = FeedCardSecondaryInk,
                            modifier = Modifier
                                .clickable(onClick = onOpenComments)
                                .padding(vertical = 2.dp)
                        )
                    }
                }
            } else {
                Text(
                    text = "Add a comment...",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = FeedCardSecondaryInk,
                    modifier = Modifier
                        .clickable(onClick = onOpenComments)
                        .padding(vertical = 1.dp)
                )
            }

            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = FeedCardTimestampInk
            )
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = FeedCardBorderSubtle
        )
    }

    if (showDeleteConfirm) {
        val hasPhotos = remember(post.id, post.mediaDataUrl, post.mediaUrls) {
            post.allPhotoUrls().isNotEmpty()
        }
        val itemLabel = when {
            post.mediaType == "VIDEO" -> "video"
            hasPhotos -> "photo post"
            else -> "post"
        }
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = {
                Text(
                    text = when {
                        post.mediaType == "VIDEO" -> "Delete Video?"
                        hasPhotos -> "Delete Photo Post?"
                        else -> "Delete Post?"
                    }
                )
            },
            text = {
                Text("Are you sure you want to delete this $itemLabel? This action cannot be undone.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDeletePost()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_delete_post_${post.id}")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirm = false },
                    modifier = Modifier.testTag("cancel_delete_post_${post.id}")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showModeratorDeleteDialog && onModeratorDeletePost != null) {
        val contentLabel = when {
            post.mediaType == "VIDEO" -> "video"
            post.allPhotoUrls().isNotEmpty() -> "photo post"
            else -> "post"
        }
        ModeratorDeletePostDialog(
            targetAuthorName = displayAuthorName,
            contentTypeLabel = contentLabel,
            contentPreview = post.caption,
            onDismiss = { showModeratorDeleteDialog = false },
            onConfirmDelete = { reason, details ->
                showModeratorDeleteDialog = false
                onModeratorDeletePost(reason, details)
            }
        )
    }
}

private fun profilesByUidSafe(
    authorProfile: PublicProfile?,
    comment: FeedComment
): PublicProfile? = if (authorProfile != null && authorProfile.userId == comment.userId) authorProfile else null

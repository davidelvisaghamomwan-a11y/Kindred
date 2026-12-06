package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBox
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.AccountBox
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.example.R
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.GiftWalletUiState
import com.example.model.ProfileVideoItem
import com.example.model.PublicProfile
import com.example.model.StoryHighlight
import com.example.ui.components.TestBadgePill
import com.example.model.StoryItem
import com.example.model.UserPresence
import com.example.model.VideoPost
import com.example.model.VisibilityLevel
import com.example.ui.components.HighlightViewerDialog
import com.example.ui.components.GiftSendDialog
import com.example.ui.components.GiftBalanceCard
import com.example.ui.components.GiftWalletDialog
import com.example.ui.components.PartnerPhotoGalleryDialog
import com.example.ui.components.ProfileAvatarImage
import com.example.ui.components.ProfilePostStreamDialog
import com.example.ui.components.ReportUserDialog
import com.example.ui.components.ShowcaseVideoPlayerDialog
import com.example.ui.components.VerifiedBadgeIcon
import com.example.ui.components.WarmProfileGridThumbnailsEffect
import com.example.ui.theme.CoralRose
import com.example.util.CountryFlagHelper
import com.example.util.PresenceUtils
import com.example.util.ProfileCompletionUtils
import com.example.util.MediaImageHelper
import com.example.util.VideoClipHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.io.File

private val KindredActionBlue = Color(0xFF0095F6)
private val StoryRingColors = listOf(
    Color(0xFFFBAA47),
    Color(0xFFD91A46),
    Color(0xFFA60F93),
    Color(0xFFFBAA47)
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun UserProfileDetailScreen(
    profile: PublicProfile,
    currentUserId: String,
    myProfile: PublicProfile? = null,
    profilesByUid: Map<String, PublicProfile> = emptyMap(),
    videos: List<ProfileVideoItem> = emptyList(),
    followerIds: Set<String> = emptySet(),
    followingIds: Set<String> = emptySet(),
    mutualFollowerProfiles: List<PublicProfile> = emptyList(),
    isFollowing: Boolean = false,
    isFriend: Boolean = false,
    presence: UserPresence? = null,
    distanceKm: Double? = null,
    isLiked: Boolean = false,
    isFavorited: Boolean = false,
    isBlocked: Boolean = false,
    resolveVideoFile: (suspend (ProfileVideoItem) -> Result<File>)? = null,
    onBack: () -> Unit,
    onRecordProfileView: () -> Unit = {},
    onOpenMutualProfile: (PublicProfile) -> Unit = {},
    onOpenFollowersFollowing: (Int) -> Unit = {},
    onMessageClick: (PublicProfile) -> Unit,
    giftWallet: GiftWalletUiState = GiftWalletUiState(),
    onSendGift: (recipientUid: String, amountCoins: Long, message: String, onComplete: (Boolean, String?) -> Unit) -> Unit = { _, _, _, done -> done(false, "Gifting is not available right now.") },
    onRefreshGiftWallet: () -> Unit = {},
    onRequestGiftWithdrawal: (Long) -> Unit = {},
    onToggleFollow: () -> Unit = {},
    onToggleLike: () -> Unit = {},
    onToggleFavorite: () -> Unit = {},
    onReportUser: (reason: String, details: String, alsoBlock: Boolean) -> Unit,
    onBlockUser: () -> Unit,
    onUnblockUser: () -> Unit = {},
    highlights: List<StoryHighlight> = emptyList(),
    resolveStoryVideoFile: (suspend (StoryItem) -> Result<File>)? = null,
    onDeleteHighlight: (String) -> Unit = {},
    userPosts: List<FeedPost> = emptyList(),
    userReels: List<VideoPost> = emptyList(),
    isModerator: Boolean = false,
    onOpenReelInVideoFeed: (String) -> Unit = {},
    onOpenUserProfile: (String) -> Unit = { _ -> },
    onToggleFeedPostLike: (postId: String, currentlyLiked: Boolean) -> Unit = { _, _ -> },
    onToggleFeedPostSave: (postId: String, currentlySaved: Boolean) -> Unit = { _, _ -> },
    observeFeedComments: (postId: String) -> Flow<List<FeedComment>> = { flowOf(emptyList()) },
    onAddFeedPostComment: (postId: String, text: String, replyTo: FeedComment?, onDone: () -> Unit) -> Unit = { _, _, _, done -> done() },
    onDeleteFeedPostComment: (postId: String, commentId: String) -> Unit = { _, _ -> },
    onToggleCommentLike: (postId: String, commentId: String, currentlyLiked: Boolean) -> Unit = { _, _, _ -> },
    onDeleteFeedPost: (postId: String) -> Unit = {},
    onToggleProfilePostPin: (postId: String) -> Unit = {},
    resolveFeedPostVideoFile: suspend (FeedPost) -> Result<File> = { Result.failure(IllegalStateException("Unavailable")) },
    onStatusMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val isOwner = profile.userId == currentUserId
    var showGiftDialog by remember(profile.userId) { mutableStateOf(false) }
    var showGiftWalletDialog by remember(profile.userId) { mutableStateOf(false) }
    var giftSendError by remember(profile.userId) { mutableStateOf<String?>(null) }
    val isPrivateAccount = profile.isPrivateAccount()
    if (showGiftWalletDialog && isOwner) {
        GiftWalletDialog(
            wallet = giftWallet,
            onDismiss = { showGiftWalletDialog = false },
            onRequestWithdrawal = onRequestGiftWithdrawal,
            onRefresh = onRefreshGiftWallet
        )
    }
    if (showGiftDialog && !isOwner) {
        GiftSendDialog(
            recipientName = profile.displayName.ifBlank { "this member" },
            availableCoins = giftWallet.coinBalance,
            isSending = giftWallet.isSending,
            error = giftSendError ?: giftWallet.error,
            onDismiss = { if (!giftWallet.isSending) showGiftDialog = false },
            onSend = { amount, message ->
                onSendGift(profile.userId, amount, message) { success, error ->
                    if (success) {
                        showGiftDialog = false
                        giftSendError = null
                    } else {
                        giftSendError = error
                    }
                }
            }
        )
    }
    // Private accounts require an approved follow. Friendship alone never unlocks private media.
    val isPrivateLocked = !isOwner && isPrivateAccount && !isFollowing
    val friendAccess = isFriend && !isPrivateAccount
    val canSeePhotos = ProfileCompletionUtils.canViewerSeeSection(profile.photosVisibility, isOwner, isFollowing, isFriend = friendAccess)
    val canSeeVideos = ProfileCompletionUtils.canViewerSeeSection(profile.videosVisibility, isOwner, isFollowing, isFriend = friendAccess)
    val canSeeInfo = ProfileCompletionUtils.canViewerSeeSection(profile.infoVisibility, isOwner, isFollowing, isFriend = friendAccess)

    val cleanHandle = remember(profile.username, profile.displayName) {
        val explicit = profile.username.trim()
        if (explicit.isNotBlank()) {
            explicit
        } else {
            val sanitized = profile.displayName.lowercase()
                .replace(" ", "_")
                .filter { it.isLetterOrDigit() || it == '_' }
                .take(24)
            sanitized.ifBlank { "member" }
        }
    }

    val photos = remember(profile.userId, profile.photoDataUrl, profile.profilePhotos, canSeePhotos) {
        if (canSeePhotos) profile.activeProfilePhotos() else emptyList()
    }
    val visibleVideos = remember(videos, canSeeVideos) {
        if (canSeeVideos) videos else emptyList()
    }
    val galleryPhotos = remember(photos, userPosts, canSeePhotos) {
        if (canSeePhotos) {
            (photos + userPosts.flatMap { it.allPhotoUrls() }).distinct()
        } else {
            emptyList()
        }
    }

    val flag = profile.flagEmoji()
    val presenceDisplay = remember(presence, profile.hideOnlineStatus) {
        if (profile.hideOnlineStatus || presence?.hideOnlineStatus == true) null
        else PresenceUtils.resolvePresenceDisplay(presence)
    }

    val profileListState = rememberLazyListState()
    var selectedTabIndex by remember(profile.userId) { mutableIntStateOf(0) }
    var galleryInitialIndex by remember(profile.userId) { mutableStateOf<Int?>(null) }
    var selectedFeedPost by remember(profile.userId) { mutableStateOf<FeedPost?>(null) }
    var selectedShowcaseVideo by remember(profile.userId) { mutableStateOf<ProfileVideoItem?>(null) }

    LaunchedEffect(profile.userId) {
        profileListState.scrollToItem(0)
        selectedTabIndex = 0
        galleryInitialIndex = null
        selectedFeedPost = null
        selectedShowcaseVideo = null
    }
    LaunchedEffect(userPosts, selectedFeedPost?.id) {
        val opened = selectedFeedPost ?: return@LaunchedEffect
        val openedId = opened.id.ifBlank { opened.postId }
        if (userPosts.none { it.id.ifBlank { it.postId } == openedId }) {
            selectedFeedPost = null
        }
    }
    LaunchedEffect(visibleVideos, selectedShowcaseVideo?.id) {
        val openedId = selectedShowcaseVideo?.id ?: return@LaunchedEffect
        if (visibleVideos.none { it.id == openedId }) {
            selectedShowcaseVideo = null
        }
    }
    var activeHighlightViewer by remember { mutableStateOf<StoryHighlight?>(null) }

    LaunchedEffect(canSeePhotos, canSeeVideos, isPrivateLocked) {
        if (!canSeePhotos) {
            galleryInitialIndex = null
            if (selectedFeedPost?.mediaType != "VIDEO") {
                selectedFeedPost = null
            }
        }
        if (!canSeeVideos) {
            selectedShowcaseVideo = null
            if (selectedFeedPost?.mediaType == "VIDEO") {
                selectedFeedPost = null
            }
        }
        if (isPrivateLocked) {
            activeHighlightViewer = null
        }
    }

    // Bottom Sheets & Dialogs for 3-dot menu matching Screenshot 2
    var showOverflowSheet by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showBlockDialog by remember { mutableStateOf(false) }
    var showAboutAccountSheet by remember { mutableStateOf(false) }
    var showQrCodeDialog by remember { mutableStateOf(false) }
    var isRestricted by remember { mutableStateOf(false) }
    var isStoryHidden by remember { mutableStateOf(false) }

    val overflowSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val aboutSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(profile.userId) {
        if (!isOwner) onRecordProfileView()
    }

    val displayHighlights = remember(highlights, isPrivateLocked) {
        if (isPrivateLocked) emptyList() else highlights
    }

    // Grid items for Tab 0 matching ProfileScreen: newest-first combined Posts & showcase videos.
    val pinnedPostIds = remember(profile.pinnedPostIds) { profile.pinnedPostIds.distinct().take(3) }
    fun pinSortIndex(entry: ProfileGridEntry): Int {
        if (entry !is ProfileGridEntry.PostEntry) return Int.MAX_VALUE
        val id = entry.post.id.ifBlank { entry.post.postId }
        return pinnedPostIds.indexOf(id).takeIf { it >= 0 } ?: Int.MAX_VALUE
    }
    val gridItems = remember(userPosts, visibleVideos, canSeePhotos, canSeeVideos, pinnedPostIds) {
        buildList {
            if (canSeePhotos) {
                addAll(
                    userPosts
                        .filter { it.mediaType != "VIDEO" || canSeeVideos }
                        .map { ProfileGridEntry.PostEntry(it) }
                )
            }
            if (canSeeVideos) {
                addAll(visibleVideos.map { ProfileGridEntry.ShowcaseVideoEntry(it) })
            }
        }
            .distinctBy { it.key }
            .sortedWith(compareBy<ProfileGridEntry> { pinSortIndex(it) }.thenByDescending { it.sortTimestamp })
    }

    // Grid items for Tab 1 (Reels) sorted newest-first like ProfileScreen.
    val reelItems = remember(userPosts, userReels, visibleVideos, canSeeVideos, pinnedPostIds) {
        if (!canSeeVideos) {
            emptyList()
        } else {
            (userPosts.filter { it.mediaType == "VIDEO" }.map { ProfileGridEntry.PostEntry(it) } +
                visibleVideos.map { ProfileGridEntry.ShowcaseVideoEntry(it) } +
                userReels.map { ProfileGridEntry.ReelEntry(it) })
                .distinctBy { it.key }
                .sortedWith(compareBy<ProfileGridEntry> { pinSortIndex(it) }.thenByDescending { it.sortTimestamp })
        }
    }

    // Grid items for Tab 2 (Photo posts) sorted newest-first.
    val taggedPhotoItems = remember(userPosts, canSeePhotos, pinnedPostIds) {
        if (!canSeePhotos) {
            emptyList()
        } else {
            userPosts
                .filter { it.mediaType != "VIDEO" }
                .map { ProfileGridEntry.PostEntry(it) }
                .distinctBy { it.key }
                .sortedWith(compareBy<ProfileGridEntry> { pinSortIndex(it) }.thenByDescending { it.sortTimestamp })
        }
    }

    val currentItems = when (selectedTabIndex) {
        1 -> reelItems
        2 -> taggedPhotoItems
        else -> gridItems
    }

    // Ordered post sequence for vertical post stream when tapping any photo/video post tile.
    val userAlbumFeedPosts = remember(userPosts, selectedTabIndex, canSeePhotos, canSeeVideos) {
        userPosts
            .filter { post ->
                when (selectedTabIndex) {
                    1 -> canSeeVideos && post.mediaType == "VIDEO"
                    2 -> canSeePhotos && post.mediaType != "VIDEO"
                    else -> canSeePhotos && (post.mediaType != "VIDEO" || canSeeVideos)
                }
            }
            .distinctBy { it.id.ifBlank { it.postId } }
            .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
    }

    WarmProfileGridThumbnailsEffect(
        activeEntries = currentItems,
        listState = profileListState,
        headerItemCount = if (displayHighlights.isNotEmpty()) 3 else 2
    )

    val totalPostsCount = gridItems.size

    val followersDisplay = remember(followerIds) {
        val count = followerIds.size
        when {
            count >= 1_000_000 -> String.format("%.1fM", count / 1_000_000.0)
            count >= 1_000 -> String.format("%.1fK", count / 1_000.0)
            else -> count.toString()
        }
    }

    val followingDisplay = remember(followingIds) {
        val count = followingIds.size
        when {
            count >= 1_000_000 -> String.format("%.1fM", count / 1_000_000.0)
            count >= 1_000 -> String.format("%.1fK", count / 1_000.0)
            else -> count.toString()
        }
    }

    // A blocked profile must never continue showing cached profile details. Keep this
    // state check ahead of the normal profile content so stale/deep-linked entries also show
    // the same unavailable-account result.
    if (isBlocked) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Account not found", fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .testTag("blocked_account_not_found"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Account not found",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isPrivateAccount) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = stringResource(R.string.profile_private_badge),
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier
                                    .size(16.dp)
                                    .testTag("user_detail_private_lock_icon")
                            )
                        }
                        Text(
                            text = cleanHandle,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (profile.isVerified || profile.verifiedTier == "MODERATOR_VERIFIED") {
                            VerifiedBadgeIcon(
                                size = 18.dp,
                                modifier = Modifier.testTag("user_detail_header_verified_badge")
                            )
                        }
                        TestBadgePill(
                            isTestAccount = profile.isTestAccount,
                            isModerator = isModerator
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("user_detail_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    // 3-dot menu button in top right corner (Screenshot 1 & 2)
                    IconButton(
                        onClick = { showOverflowSheet = true },
                        modifier = Modifier.testTag("user_detail_more_options_button")
                    ) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Options")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
        ) {
            LazyColumn(
                state = profileListState,
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp)
                    .align(Alignment.TopCenter)
                    .testTag("user_profile_detail_screen"),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
            // Profile Header Row (Avatar + 3 Stat Columns)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Avatar with colorful Instagram Story Ring
                        Box(
                            modifier = Modifier
                                .size(88.dp)
                                .border(
                                    BorderStroke(2.5.dp, Brush.sweepGradient(StoryRingColors)),
                                    CircleShape
                                )
                                .padding(4.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !isPrivateLocked) {
                                    if (!isPrivateLocked && (photos.isNotEmpty() || visibleVideos.isNotEmpty())) {
                                        galleryInitialIndex = 0
                                    }
                                }
                                .testTag("user_detail_avatar_story_ring")
                        ) {
                            ProfileAvatarImage(
                                photoDataUrl = profile.activeProfilePhotoUrl(),
                                displayName = profile.displayName,
                                seed = profile.avatarSeed,
                                modifier = Modifier.fillMaxSize(),
                                shape = CircleShape,
                                initialsFontSizeSp = 28
                            )
                        }

                        // 3 Stat Columns: Posts, Followers, Following
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ProfileStatColumn(
                                count = totalPostsCount.toString(),
                                label = "Posts",
                                testTag = "user_detail_stat_posts"
                            )
                            ProfileStatColumn(
                                count = followersDisplay,
                                label = "Followers",
                                testTag = "user_detail_stat_followers",
                                onClick = { onOpenFollowersFollowing(0) }
                            )
                            ProfileStatColumn(
                                count = followingDisplay,
                                label = "Following",
                                testTag = "user_detail_stat_following",
                                onClick = { onOpenFollowersFollowing(1) }
                            )
                        }
                    }

                    // Display Name, Category, Bio
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = profile.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            if (profile.isVerified || profile.verifiedTier == "MODERATOR_VERIFIED") {
                                VerifiedBadgeIcon(
                                    size = 16.dp,
                                    modifier = Modifier.testTag("user_detail_name_verified_badge")
                                )
                            }
                            TestBadgePill(
                                isTestAccount = profile.isTestAccount,
                                isModerator = isModerator
                            )
                        }

                        // Location subtitle from profile metadata
                        val profileLocation = if (profile.cityLabel.isBlank() && profile.country.isBlank()) {
                            ""
                        } else {
                            profile.formattedLocation()
                        }
                        if (canSeeInfo && profileLocation.isNotBlank()) {
                            Text(
                                text = profileLocation,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Bio
                        if (canSeeInfo && profile.bio.isNotBlank()) {
                            Text(
                                text = profile.bio,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }

                        // Other members can be gifted; the owner sees their own gift balance.
                        if (isOwner) {
                            GiftBalanceCard(
                                wallet = giftWallet,
                                onClick = {
                                    onRefreshGiftWallet()
                                    showGiftWalletDialog = true
                                },
                                modifier = Modifier.padding(top = 8.dp).testTag("user_detail_gift_balance_card")
                            )
                        } else {
                            OutlinedButton(
                                onClick = {
                                    giftSendError = null
                                    showGiftDialog = true
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .testTag("user_detail_gift_button"),
                                shape = RoundedCornerShape(9.dp)
                            ) {
                                Text("🎁 Gift")
                            }
                        }

                        // Mutual Followers Row
                        if (mutualFollowerProfiles.isNotEmpty()) {
                            val firstFollower = mutualFollowerProfiles.first()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .clickable { onOpenMutualProfile(firstFollower) }
                                    .padding(top = 4.dp)
                            ) {
                                ProfileAvatarImage(
                                    photoDataUrl = firstFollower.photoDataUrl,
                                    displayName = firstFollower.displayName,
                                    seed = firstFollower.avatarSeed,
                                    modifier = Modifier.size(16.dp),
                                    shape = CircleShape,
                                    initialsFontSizeSp = 8
                                )
                                Text(
                                    text = buildString {
                                        append("Followed by ")
                                        append(firstFollower.displayName)
                                        if (mutualFollowerProfiles.size > 1) {
                                            append(" +${mutualFollowerProfiles.size - 1} others")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // Action Buttons Row: Follow, Message, Suggestion
                    if (!isOwner) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Primary Follow Button
                            val followBtnColor = if (isFollowing) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                KindredActionBlue
                            }
                            val followTextColor = if (isFollowing) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                Color.White
                            }
                            val followBtnLabel = if (isFollowing) "Following" else "Follow"

                            Button(
                                onClick = onToggleFollow,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = followBtnColor,
                                    contentColor = followTextColor
                                ),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .testTag("user_detail_friend_button")
                            ) {
                                Text(
                                    text = followBtnLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            // Secondary Message Button
                            Button(
                                onClick = { onMessageClick(profile) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                ),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .testTag("user_detail_message_button")
                            ) {
                                Text(
                                    text = "Message",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            // Tertiary Suggestion Button
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onOpenFollowersFollowing(2) }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.PersonAdd,
                                        contentDescription = "Suggested profiles",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Story Highlights Tray (Screenshot 1)
            if (displayHighlights.isNotEmpty()) {
                item {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        itemsIndexed(
                            items = displayHighlights,
                            key = { idx, hl -> "ud_hl_${idx}_${hl.id}" }
                        ) { _, hl ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clickable { activeHighlightViewer = hl }
                                    .testTag("user_detail_highlight_${hl.id}")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .border(
                                            BorderStroke(1.5.dp, MaterialTheme.colorScheme.outlineVariant),
                                            CircleShape
                                        )
                                        .padding(3.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                ) {
                                    val bmp = remember(hl.coverUrl) {
                                        if (hl.coverUrl.startsWith("data:image", ignoreCase = true)) {
                                            MediaImageHelper.decodeBase64DataUrl(hl.coverUrl)
                                        } else null
                                    }
                                    val isRemoteHttpCover = hl.coverUrl.startsWith("http://", ignoreCase = true) ||
                                        hl.coverUrl.startsWith("https://", ignoreCase = true)
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp,
                                            contentDescription = hl.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else if (isRemoteHttpCover) {
                                        AsyncImage(
                                            model = hl.coverUrl,
                                            contentDescription = hl.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        ProfileAvatarImage(
                                            photoDataUrl = profile.photoDataUrl,
                                            displayName = hl.title,
                                            seed = hl.id,
                                            modifier = Modifier.fillMaxSize(),
                                            shape = CircleShape,
                                            initialsFontSizeSp = 18
                                        )
                                    }
                                }
                                Text(
                                    text = hl.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.widthIn(max = 68.dp),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }

            if (isPrivateLocked) {
                item {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )
                    PrivateAccountGateCard(
                        cleanHandle = cleanHandle,
                        onFollowClick = onToggleFollow
                    )
                }
            } else {
                // Sticky Tabs: Posts (Grid) | Reels | Photos (matching ProfileScreen)
                stickyHeader(key = "user_detail_profile_tabs") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.background)
                            .testTag("user_detail_sticky_tabs")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ProfileGridTabItem(
                                selected = selectedTabIndex == 0,
                                icon = if (selectedTabIndex == 0) Icons.Filled.GridOn else Icons.Outlined.GridOn,
                                contentDescription = "Posts",
                                onClick = { selectedTabIndex = 0 },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("user_detail_tab_posts")
                            )
                            ProfileGridTabItem(
                                selected = selectedTabIndex == 1,
                                icon = if (selectedTabIndex == 1) Icons.Filled.Movie else Icons.Outlined.Movie,
                                contentDescription = "Reels",
                                onClick = { selectedTabIndex = 1 },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("user_detail_tab_reels")
                            )
                            ProfileGridTabItem(
                                selected = selectedTabIndex == 2,
                                icon = if (selectedTabIndex == 2) Icons.Filled.AccountBox else Icons.Outlined.AccountBox,
                                contentDescription = "Tagged",
                                onClick = { selectedTabIndex = 2 },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("user_detail_tab_tagged")
                            )
                        }
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                }

                // 3-Column Grid content (matching ProfileScreen arrangement & vertical post stream)
                if (!canSeePhotos && (selectedTabIndex == 0 || selectedTabIndex == 2)) {
                item {
                    Box(modifier = Modifier.padding(24.dp)) {
                        PrivateSectionNotice(level = profile.photosVisibility, label = "Photos")
                    }
                }
            } else if (!canSeeVideos && selectedTabIndex == 1) {
                item {
                    Box(modifier = Modifier.padding(24.dp)) {
                        PrivateSectionNotice(level = profile.videosVisibility, label = "Videos")
                    }
                }
            } else if (currentItems.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = when (selectedTabIndex) {
                                1 -> Icons.Outlined.Movie
                                2 -> Icons.Outlined.AccountBox
                                else -> Icons.Outlined.GridOn
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(42.dp)
                        )
                        Text(
                            text = when (selectedTabIndex) {
                                1 -> "No Reels Yet"
                                2 -> "Photos of ${profile.displayName}"
                                else -> "No Posts Yet"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
            } else {
                val chunkedRows = currentItems.chunked(3)
                items(
                    count = chunkedRows.size,
                    contentType = { "profile_grid_row" },
                    key = { rowIndex ->
                        "user_profile_grid_${profile.userId}_${selectedTabIndex}_${chunkedRows[rowIndex].firstOrNull()?.key ?: rowIndex}"
                    }
                ) { rIdx ->
                    val rowItems = chunkedRows[rIdx]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 1.5.dp),
                        horizontalArrangement = Arrangement.spacedBy(1.5.dp)
                    ) {
                        for (colIdx in 0 until 3) {
                            val item = rowItems.getOrNull(colIdx)
                            if (item == null) {
                                Spacer(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(if (selectedTabIndex == 1) 9f / 16f else 1f)
                                )
                            } else {
                                ProfileGridTile(
                                    entry = item,
                                    aspectRatio = if (selectedTabIndex == 1) 9f / 16f else 1f,
                                    onClick = {
                                        when (item) {
                                            is ProfileGridEntry.PostEntry -> selectedFeedPost = item.post
                                            is ProfileGridEntry.ShowcaseVideoEntry -> selectedShowcaseVideo = item.video
                                            is ProfileGridEntry.ReelEntry -> onOpenReelInVideoFeed(item.reel.id)
                                            is ProfileGridEntry.SavedReelEntry -> onOpenReelInVideoFeed(item.reel.id)
                                        }
                                    },
                                    isPinned = item is ProfileGridEntry.PostEntry && (item.post.id.ifBlank { item.post.postId }) in pinnedPostIds,
                                    onLongClick = {
                                        if (isOwner && item is ProfileGridEntry.PostEntry) {
                                            onToggleProfilePostPin(item.post.id.ifBlank { item.post.postId })
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("user_detail_grid_item_${item.key}")
                                )
                            }
                        }
                    }
                }
            }
            }
        }
        }
    }

    // Modal Bottom Sheet: 3-Dot Options matching Screenshot 2
    if (showOverflowSheet) {
        ModalBottomSheet(
            onDismissRequest = { showOverflowSheet = false },
            sheetState = overflowSheetState,
            containerColor = Color(0xFF1E1E1E),
            contentColor = Color.White,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 24.dp)
                    .testTag("user_profile_overflow_sheet")
            ) {
                // 1. Report...
                InstagramActionRow(
                    text = "Report...",
                    isDestructive = true,
                    onClick = {
                        showOverflowSheet = false
                        showReportDialog = true
                    }
                )

                // 2. Block
                InstagramActionRow(
                    text = "Block",
                    isDestructive = true,
                    onClick = {
                        showOverflowSheet = false
                        showBlockDialog = true
                    }
                )

                // 3. About this account
                InstagramActionRow(
                    text = "About this account",
                    onClick = {
                        showOverflowSheet = false
                        showAboutAccountSheet = true
                    }
                )

                // 4. Restrict
                InstagramActionRow(
                    text = if (isRestricted) "Unrestrict" else "Restrict",
                    onClick = {
                        showOverflowSheet = false
                        isRestricted = !isRestricted
                        onStatusMessage(if (isRestricted) "Account restricted." else "Account unrestricted.")
                    }
                )

                // 5. Hide your story
                InstagramActionRow(
                    text = if (isStoryHidden) "Unhide your story" else "Hide your story",
                    onClick = {
                        showOverflowSheet = false
                        isStoryHidden = !isStoryHidden
                        onStatusMessage(if (isStoryHidden) "Your stories are hidden from ${profile.displayName}." else "Stories visible to ${profile.displayName}.")
                    }
                )

                // 6. Show QR code
                InstagramActionRow(
                    text = "Show QR code",
                    onClick = {
                        showOverflowSheet = false
                        showQrCodeDialog = true
                    }
                )

                // 7. Share this profile
                InstagramActionRow(
                    text = "Share this profile",
                    onClick = {
                        showOverflowSheet = false
                        val sendIntent = Intent().apply {
                            action = Intent.ACTION_SEND
                            putExtra(
                                Intent.EXTRA_TEXT,
                                "Check out ${profile.displayName}'s profile on Kindred (@$cleanHandle)"
                            )
                            type = "text/plain"
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "Share ${profile.displayName}'s profile"))
                    }
                )
            }
        }
    }

    // "About this account" Sheet matching Instagram
    if (showAboutAccountSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAboutAccountSheet = false },
            sheetState = aboutSheetState,
            containerColor = Color(0xFF1E1E1E),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                ProfileAvatarImage(
                    photoDataUrl = profile.photoDataUrl,
                    displayName = profile.displayName,
                    seed = profile.avatarSeed,
                    modifier = Modifier.size(72.dp),
                    shape = CircleShape,
                    initialsFontSizeSp = 24
                )
                Text(
                    text = profile.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.15f))

                val joinedLabel = remember(profile.createdAt) {
                    profile.createdAt?.toDate()?.let { date ->
                        java.text.SimpleDateFormat("MMMM yyyy", java.util.Locale.getDefault()).format(date)
                    } ?: "Kindred Member"
                }
                AboutAccountDetailRow(
                    label = "Date joined",
                    value = joinedLabel,
                    icon = Icons.Filled.Info
                )
                AboutAccountDetailRow(
                    label = "Account based in",
                    value = profile.country.ifBlank { profile.cityLabel.ifBlank { "United States" } },
                    icon = Icons.Filled.AccountBox
                )
                AboutAccountDetailRow(
                    label = "Former usernames",
                    value = "0",
                    icon = Icons.Filled.ContentCopy
                )

                Button(
                    onClick = { showAboutAccountSheet = false },
                    colors = ButtonDefaults.buttonColors(containerColor = KindredActionBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                ) {
                    Text("Close")
                }
            }
        }
    }

    // QR Code / Nametag Dialog matching Instagram
    if (showQrCodeDialog) {
        Dialog(onDismissRequest = { showQrCodeDialog = false }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF181818),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "KINDRED NAMETAG",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Black,
                        color = Color.White.copy(alpha = 0.7f),
                        letterSpacing = 2.sp
                    )

                    Box(
                        modifier = Modifier
                            .size(180.dp)
                            .background(
                                Brush.linearGradient(StoryRingColors),
                                RoundedCornerShape(20.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White,
                            modifier = Modifier
                                .size(160.dp)
                                .padding(8.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.QrCode,
                                    contentDescription = "QR Code",
                                    tint = Color.Black,
                                    modifier = Modifier.size(130.dp)
                                )
                                Surface(shape = CircleShape, color = Color.White, modifier = Modifier.size(40.dp)) {
                                    ProfileAvatarImage(
                                        photoDataUrl = profile.photoDataUrl,
                                        displayName = profile.displayName,
                                        seed = profile.avatarSeed,
                                        modifier = Modifier.fillMaxSize(),
                                        shape = CircleShape,
                                        initialsFontSizeSp = 14
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = "@$cleanHandle",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Button(
                        onClick = {
                            showQrCodeDialog = false
                            val sendIntent = Intent().apply {
                                action = Intent.ACTION_SEND
                                putExtra(Intent.EXTRA_TEXT, "Check out my Kindred profile (@$cleanHandle)")
                                type = "text/plain"
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Share QR Nametag"))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = KindredActionBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Share Profile")
                    }
                }
            }
        }
    }

    // Vertical post stream matching own-profile album scroll & card interactions.
    selectedFeedPost?.let { opened ->
        ProfilePostStreamDialog(
            title = when (selectedTabIndex) {
                1 -> "Reels"
                2 -> "Photos"
                else -> "Posts"
            },
            openedPost = opened,
            posts = userAlbumFeedPosts,
            currentUserId = currentUserId,
            myProfile = myProfile,
            profilesByUid = profilesByUid,
            fallbackAuthorProfile = profile,
            isFollowingUid = { uid -> uid == profile.userId && isFollowing },
            onToggleFollow = { target ->
                if (target.userId == profile.userId) {
                    onToggleFollow()
                }
            },
            resolveFeedPostVideoFile = resolveFeedPostVideoFile,
            onToggleLike = onToggleFeedPostLike,
            onToggleSave = onToggleFeedPostSave,
            observeComments = observeFeedComments,
            onAddComment = onAddFeedPostComment,
            onDeleteComment = onDeleteFeedPostComment,
            onToggleCommentLike = onToggleCommentLike,
            onDeletePost = onDeleteFeedPost,
            onOpenAuthor = { uid ->
                if (uid != currentUserId && uid != profile.userId) {
                    selectedFeedPost = null
                    onOpenUserProfile(uid)
                }
            },
            onDismiss = { selectedFeedPost = null }
        )
    }

    selectedShowcaseVideo?.let { video ->
        ShowcaseVideoPlayerDialog(
            video = video,
            resolveProfileVideoFile = resolveVideoFile
                ?: { Result.failure(IllegalStateException("Unavailable")) },
            canDelete = false,
            onDismiss = { selectedShowcaseVideo = null }
        )
    }

    // Photo Gallery Dialog when tapping the user's profile avatar
    val startGalleryIdx = galleryInitialIndex
    if (startGalleryIdx != null && (galleryPhotos.isNotEmpty() || visibleVideos.isNotEmpty())) {
        PartnerPhotoGalleryDialog(
            photos = galleryPhotos,
            initialIndex = startGalleryIdx.coerceIn(0, (galleryPhotos.size + visibleVideos.size - 1).coerceAtLeast(0)),
            partnerName = profile.displayName,
            videos = visibleVideos,
            resolveVideoFile = resolveVideoFile,
            onDismiss = { galleryInitialIndex = null }
        )
    }

    // Report User Dialog
    if (showReportDialog) {
        ReportUserDialog(
            targetName = profile.displayName,
            onDismiss = { showReportDialog = false },
            onSubmitReport = { reason, details, alsoBlock ->
                showReportDialog = false
                onReportUser(reason, details, alsoBlock)
            }
        )
    }

    // Block User Dialog
    if (showBlockDialog) {
        AlertDialog(
            onDismissRequest = { showBlockDialog = false },
            title = { Text("Block ${profile.displayName}?") },
            text = { Text("They won't be able to find your profile, posts, or stories on Kindred. They won't be notified that you blocked them.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBlockDialog = false
                        onBlockUser()
                    },
                    modifier = Modifier.testTag("user_detail_confirm_block_button")
                ) {
                    Text("Block", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBlockDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Highlights Viewer
    activeHighlightViewer?.let { highlight ->
        HighlightViewerDialog(
            highlight = highlight,
            isOwner = isOwner,
            onDismiss = { activeHighlightViewer = null },
            onDeleteHighlight = onDeleteHighlight,
            resolveVideoFile = resolveStoryVideoFile
        )
    }
}

@Composable
private fun ProfileStatColumn(
    count: String,
    label: String,
    testTag: String? = null,
    onClick: (() -> Unit)? = null
) {
    val baseModifier = if (onClick != null) {
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    } else {
        Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = if (testTag != null) baseModifier.testTag(testTag) else baseModifier
    ) {
        Text(
            text = count,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground
        )
    }
}

@Composable
private fun InstagramActionRow(
    text: String,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isDestructive) Color(0xFFED4956) else Color.White,
            fontWeight = if (isDestructive) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun AboutAccountDetailRow(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
            Text(label, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium)
        }
        Text(value, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun PrivateAccountGateCard(
    cleanHandle: String,
    onFollowClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 36.dp)
            .testTag("private_profile_gate"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .border(
                    BorderStroke(2.dp, MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f)),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = stringResource(R.string.private_profile_gate_title),
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(32.dp)
            )
        }
        Text(
            text = stringResource(R.string.private_profile_gate_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.private_profile_gate_subtitle, cleanHandle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Button(
            onClick = onFollowClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = KindredActionBlue,
                contentColor = Color.White
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .padding(top = 4.dp)
                .minimumInteractiveComponentSize()
                .testTag("private_profile_follow_button")
        ) {
            Text(
                text = "Follow",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun PrivateSectionNotice(
    level: String,
    label: String
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = CoralRose, modifier = Modifier.size(16.dp))
            Text(
                text = "$label visible to ${VisibilityLevel.labelFor(level).lowercase()} only.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

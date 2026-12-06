package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.KindredMediaApiClient
import com.example.model.AdminActivityLogRecord
import com.example.model.BlueTickPlan
import com.example.model.FeedPost
import com.example.model.GenuineAnalyticsSummary
import com.example.model.ProfileVerificationRecord
import com.example.model.PublicProfile
import com.example.model.ReportRecord
import com.example.model.VideoPost
import com.example.ui.screens.AdminActivityLogScreen
import com.example.ui.screens.AdminDashboardScreen
import com.example.ui.components.KindredVerifiedBlue
import com.example.ui.components.ModeratorDeletePostDialog
import com.example.ui.components.ProfileAvatarImage
import com.example.ui.components.TestBadgePill
import com.example.ui.components.VerifiedBadgeIcon
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CoralRose
import com.example.ui.theme.EmeraldMint
import com.example.util.MediaImageHelper
import com.example.util.TestCommunityAnalytics
import org.json.JSONObject

private sealed interface AdminModerationContentItem {
    val key: String
    val contentId: String
    val userId: String
    val authorName: String
    val isTestAccount: Boolean
    val typeBadge: String
    val caption: String
    val createdAtSeconds: Long

    data class PostItem(
        val post: FeedPost,
        override val authorName: String,
        override val isTestAccount: Boolean
    ) : AdminModerationContentItem {
        override val contentId: String = post.id.ifBlank { post.postId }
        override val key: String = "admin_post_$contentId"
        override val userId: String = post.userId
        override val typeBadge: String = when {
            post.mediaType == "VIDEO" -> "VIDEO"
            post.allPhotoUrls().isNotEmpty() -> "PHOTO"
            else -> "POST"
        }
        override val caption: String = post.caption
        override val createdAtSeconds: Long = post.createdAt?.seconds ?: 0L
    }

    data class ReelItem(
        val reel: VideoPost,
        override val authorName: String,
        override val isTestAccount: Boolean
    ) : AdminModerationContentItem {
        override val contentId: String = reel.id
        override val key: String = "admin_reel_$contentId"
        override val userId: String = reel.userId
        override val typeBadge: String = "REEL"
        override val caption: String = reel.caption
        override val createdAtSeconds: Long = reel.createdAt?.seconds ?: 0L
    }
}

private sealed interface AdminDeleteTarget {
    val authorName: String
    val contentLabel: String
    val preview: String
    val relatedReportId: String?

    data class FeedPostTarget(
        val post: FeedPost,
        override val authorName: String,
        override val relatedReportId: String? = null
    ) : AdminDeleteTarget {
        override val contentLabel: String = when {
            post.mediaType == "VIDEO" -> "video"
            post.allPhotoUrls().isNotEmpty() -> "photo post"
            else -> "post"
        }
        override val preview: String = post.caption
    }

    data class VideoPostTarget(
        val reel: VideoPost,
        override val authorName: String,
        override val relatedReportId: String? = null
    ) : AdminDeleteTarget {
        override val contentLabel: String = "reel"
        override val preview: String = reel.caption
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdminDashboardScreen(
    reports: List<ReportRecord>,
    allProfiles: List<PublicProfile>,
    onBack: () -> Unit,
    onUpdateReportStatus: (reportId: String, status: String) -> Unit,
    onSetUserSuspended: (targetUid: String, suspended: Boolean) -> Unit,
    onOpenProfile: (PublicProfile) -> Unit,
    feedPosts: List<FeedPost> = emptyList(),
    videoPosts: List<VideoPost> = emptyList(),
    onModeratorDeleteFeedPost: (post: FeedPost, reason: String, details: String, relatedReportId: String?) -> Unit = { _, _, _, _ -> },
    onModeratorDeleteVideoPost: (reel: VideoPost, reason: String, details: String, relatedReportId: String?) -> Unit = { _, _, _, _ -> },
    verifications: List<ProfileVerificationRecord> = emptyList(),
    onSetUserVerification: (targetUid: String, verified: Boolean, tier: String) -> Unit = { _, _, _ -> },
    onOpenActivityLog: () -> Unit = {},
    genuineAnalytics: GenuineAnalyticsSummary? = null,
    onOpenTestCommunity: () -> Unit = {}
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var deleteTarget by remember { mutableStateOf<AdminDeleteTarget?>(null) }
    var infrastructureMetrics by remember { mutableStateOf<JSONObject?>(null) }
    var infrastructureMetricsError by remember { mutableStateOf<String?>(null) }
    var infrastructureMetricsLoading by remember { mutableStateOf(false) }
    var infrastructureRefresh by remember { mutableIntStateOf(0) }
    val infrastructureApi = remember { KindredMediaApiClient() }

    LaunchedEffect(selectedTab, infrastructureRefresh) {
        if (selectedTab == 5) {
            infrastructureMetricsLoading = true
            infrastructureMetricsError = null
            infrastructureApi.fetchAdminInfrastructureMetrics().fold(
                onSuccess = { infrastructureMetrics = it },
                onFailure = { infrastructureMetricsError = it.message ?: "Unable to load infrastructure metrics." }
            )
            infrastructureMetricsLoading = false
        }
    }
    val profilesByUid = remember(allProfiles) { allProfiles.associateBy { it.userId } }
    val effectiveGenuineAnalytics = remember(genuineAnalytics, allProfiles, feedPosts, verifications) {
        genuineAnalytics ?: TestCommunityAnalytics.summarizeGenuineAnalytics(
            allProfiles = allProfiles,
            feedPosts = feedPosts,
            stories = emptyList(),
            verifications = verifications
        )
    }

    val moderationContentItems = remember(feedPosts, videoPosts, profilesByUid) {
        buildList {
            feedPosts.forEach { post ->
                val author = profilesByUid[post.userId]
                val resolvedName = author?.displayName?.takeIf { it.isNotBlank() }
                    ?: post.authorName.ifBlank { post.userId }
                val isTest = post.isTestAccount || TestCommunityAnalytics.isTestProfile(author)
                add(
                    AdminModerationContentItem.PostItem(
                        post = post,
                        authorName = resolvedName,
                        isTestAccount = isTest
                    )
                )
            }
            videoPosts.forEach { reel ->
                val author = profilesByUid[reel.userId]
                val resolvedName = author?.displayName?.takeIf { it.isNotBlank() }
                    ?: reel.authorName.ifBlank { reel.userId }
                val isTest = TestCommunityAnalytics.isTestProfile(author)
                add(
                    AdminModerationContentItem.ReelItem(
                        reel = reel,
                        authorName = resolvedName,
                        isTestAccount = isTest
                    )
                )
            }
        }.sortedByDescending { it.createdAtSeconds }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Admin Moderation") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("admin_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    androidx.compose.material3.TextButton(
                        onClick = onOpenTestCommunity,
                        modifier = Modifier.testTag("admin_open_test_community_button")
                    ) {
                        Text("Test Community")
                    }
                    androidx.compose.material3.TextButton(
                        onClick = onOpenActivityLog,
                        modifier = Modifier.testTag("admin_open_activity_log_button")
                    ) {
                        Text("Log")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .testTag("admin_dashboard_screen")
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Reports (${reports.size})") },
                    modifier = Modifier.testTag("admin_tab_reports")
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Members (${allProfiles.size})") },
                    modifier = Modifier.testTag("admin_tab_members")
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("Content (${moderationContentItems.size})", maxLines = 1) },
                    modifier = Modifier.testTag("admin_tab_content")
                )
                Tab(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    text = { Text("Blue Tick (${verifications.size})", maxLines = 1) },
                    modifier = Modifier.testTag("admin_tab_verifications")
                )
                Tab(
                    selected = selectedTab == 4,
                    onClick = { selectedTab = 4 },
                    text = { Text("Test Community", maxLines = 1) },
                    modifier = Modifier.testTag("admin_test_community_tab")
                )
                Tab(
                    selected = selectedTab == 5,
                    onClick = { selectedTab = 5 },
                    text = { Text("Storage & Health", maxLines = 1) },
                    modifier = Modifier.testTag("admin_storage_health_tab")
                )
            }

            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 640.dp)
                        .align(Alignment.TopCenter),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (selectedTab) {
                        0 -> {
                            items(reports, key = { it.id }) { report ->
                                val target = profilesByUid[report.reportedUid]
                                val authorLabel = target?.displayName?.takeIf { it.isNotBlank() }
                                    ?: report.reportedUid
                                val matchingUserPosts = remember(feedPosts, report.reportedUid) {
                                    feedPosts.filter { it.userId == report.reportedUid }.take(3)
                                }
                                val matchingUserReels = remember(videoPosts, report.reportedUid) {
                                    videoPosts.filter { it.userId == report.reportedUid }.take(2)
                                }

                                Card(
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "$authorLabel (${report.sourceSurface})",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = report.status,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (report.status == "OPEN") CoralRose else EmeraldMint
                                            )
                                        }
                                        Text(text = "Reason: ${report.reason}", style = MaterialTheme.typography.bodyMedium)
                                        if (!report.details.isNullOrBlank()) {
                                            Text(
                                                text = report.details,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }

                                        if (matchingUserPosts.isNotEmpty() || matchingUserReels.isNotEmpty()) {
                                            HorizontalDivider(
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                            )
                                            Text(
                                                text = "Reported user's active posts",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            matchingUserPosts.forEach { post ->
                                                val postId = post.id.ifBlank { post.postId }
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(
                                                        text = post.caption.ifBlank { "[${post.mediaType} post]" },
                                                        style = MaterialTheme.typography.bodySmall,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .padding(end = 8.dp)
                                                    )
                                                    OutlinedButton(
                                                        onClick = {
                                                            deleteTarget = AdminDeleteTarget.FeedPostTarget(
                                                                post = post,
                                                                authorName = authorLabel,
                                                                relatedReportId = report.id
                                                            )
                                                        },
                                                        modifier = Modifier.testTag("admin_report_remove_post_${report.id}_$postId")
                                                    ) {
                                                        Text("Remove Post", color = MaterialTheme.colorScheme.error)
                                                    }
                                                }
                                            }
                                            matchingUserReels.forEach { reel ->
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(
                                                        text = reel.caption.ifBlank { "[Reel video]" },
                                                        style = MaterialTheme.typography.bodySmall,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .padding(end = 8.dp)
                                                    )
                                                    OutlinedButton(
                                                        onClick = {
                                                            deleteTarget = AdminDeleteTarget.VideoPostTarget(
                                                                reel = reel,
                                                                authorName = authorLabel,
                                                                relatedReportId = report.id
                                                            )
                                                        },
                                                        modifier = Modifier.testTag("admin_report_remove_reel_${report.id}_${reel.id}")
                                                    ) {
                                                        Text("Remove Reel", color = MaterialTheme.colorScheme.error)
                                                    }
                                                }
                                            }
                                        }

                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedButton(onClick = { onUpdateReportStatus(report.id, "RESOLVED") }) {
                                                Text("Mark Resolved")
                                            }
                                            OutlinedButton(onClick = { onUpdateReportStatus(report.id, "DISMISSED") }) {
                                                Text("Dismiss")
                                            }
                                            if (target != null) {
                                                Button(
                                                    onClick = { onSetUserSuspended(target.userId, !target.suspended) },
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = if (target.suspended) EmeraldMint else MaterialTheme.colorScheme.error
                                                    )
                                                ) {
                                                    Text(if (target.suspended) "Reinstate" else "Suspend User")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        1 -> {
                            item(key = "admin_genuine_analytics_card") {
                                Card(
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("admin_genuine_analytics_card")
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Genuine Community Metrics (Test Accounts Excluded)",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                        Text(
                                            text = "Genuine members: ${effectiveGenuineAnalytics.genuineMembersCount} • " +
                                                "Verified: ${effectiveGenuineAnalytics.genuineVerifiedMembersCount} • " +
                                                "Posts: ${effectiveGenuineAnalytics.genuineFeedPostsCount} • " +
                                                "Test excluded: ${effectiveGenuineAnalytics.testMembersExcludedCount}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                        OutlinedButton(
                                            onClick = onOpenTestCommunity,
                                            modifier = Modifier.testTag("admin_manage_test_community_button")
                                        ) {
                                            Text("Open Test Community Manager")
                                        }
                                    }
                                }
                            }
                            items(allProfiles, key = { it.userId }) { member ->
                                Card(
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenProfile(member) }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Text(
                                                    text = "${member.displayName}, ${member.age} ${member.flagEmoji()}",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (member.isVerified) {
                                                    VerifiedBadgeIcon(size = 15.dp)
                                                }
                                                TestBadgePill(
                                                    isTestAccount = member.isTestAccount || member.testCommunityId.isNotBlank(),
                                                    isModerator = true
                                                )
                                            }
                                            Text(
                                                text = "${member.formattedLocation()} • ${if (member.suspended) "SUSPENDED" else "Active"}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (member.suspended) MaterialTheme.colorScheme.error else ChampagneGold
                                            )
                                        }
                                        OutlinedButton(onClick = { onSetUserSuspended(member.userId, !member.suspended) }) {
                                            Text(if (member.suspended) "Reinstate" else "Suspend")
                                        }
                                    }
                                }
                            }
                        }

                        2 -> {
                            if (moderationContentItems.isEmpty()) {
                                item(key = "admin_content_empty") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "No posts or reels available to moderate.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            } else {
                                items(moderationContentItems, key = { it.key }) { item ->
                                    Card(
                                        shape = RoundedCornerShape(18.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = MaterialTheme.colorScheme.secondaryContainer
                                                    ) {
                                                        Text(
                                                            text = item.typeBadge,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.Bold,
                                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                    Text(
                                                        text = item.authorName,
                                                        style = MaterialTheme.typography.titleSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    TestBadgePill(
                                                        isTestAccount = item.isTestAccount,
                                                        isModerator = true
                                                    )
                                                }
                                                Text(
                                                    text = item.caption.ifBlank { "[No caption]" },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }

                                            Button(
                                                onClick = {
                                                    deleteTarget = when (item) {
                                                        is AdminModerationContentItem.PostItem ->
                                                            AdminDeleteTarget.FeedPostTarget(item.post, item.authorName)
                                                        is AdminModerationContentItem.ReelItem ->
                                                            AdminDeleteTarget.VideoPostTarget(item.reel, item.authorName)
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = MaterialTheme.colorScheme.error
                                                ),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                modifier = Modifier.testTag("admin_remove_content_${item.contentId}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Shield,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.size(4.dp))
                                                Text("Remove")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        3 -> {
                            if (verifications.isEmpty()) {
                                item(key = "admin_verifications_empty") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "No verification submissions yet.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            } else {
                                items(verifications, key = { "verif_${it.userId}" }) { record ->
                                    val member = profilesByUid[record.userId]
                                    val memberName = member?.displayName?.takeIf { it.isNotBlank() } ?: record.userId
                                    val isCurrentlyVerified = member?.isVerified == true || record.verificationStatus == "VERIFIED"
                                    val resolvedTier = member?.verifiedTier?.takeIf { it.isNotBlank() }
                                        ?: BlueTickPlan.fromPlanId(record.planId).tier
                                    Card(
                                        shape = RoundedCornerShape(18.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("admin_verification_card_${record.userId}")
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                                            ) {
                                                // Selfie thumbnail or member avatar
                                                val selfieUrl = record.selfieDataUrl
                                                val selfieBmp = remember(selfieUrl) {
                                                    if (!selfieUrl.isNullOrBlank() && selfieUrl.startsWith("data:image")) {
                                                        MediaImageHelper.decodeBase64DataUrl(selfieUrl)
                                                    } else null
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .size(54.dp)
                                                        .clip(CircleShape)
                                                        .border(
                                                            1.5.dp,
                                                            if (isCurrentlyVerified) KindredVerifiedBlue else MaterialTheme.colorScheme.outlineVariant,
                                                            CircleShape
                                                        )
                                                ) {
                                                    when {
                                                        selfieBmp != null -> Image(
                                                            bitmap = selfieBmp,
                                                            contentDescription = "Verification selfie for $memberName",
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.fillMaxSize()
                                                        )
                                                        !selfieUrl.isNullOrBlank() -> AsyncImage(
                                                            model = selfieUrl,
                                                            contentDescription = "Verification selfie for $memberName",
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.fillMaxSize()
                                                        )
                                                        else -> ProfileAvatarImage(
                                                            photoDataUrl = member?.photoDataUrl,
                                                            displayName = memberName,
                                                            seed = member?.avatarSeed ?: record.userId,
                                                            modifier = Modifier.fillMaxSize(),
                                                            shape = CircleShape,
                                                            initialsFontSizeSp = 20
                                                        )
                                                    }
                                                }

                                                Column(modifier = Modifier.weight(1f)) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                    ) {
                                                        Text(
                                                            text = memberName,
                                                            style = MaterialTheme.typography.titleSmall,
                                                            fontWeight = FontWeight.Bold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f, fill = false)
                                                        )
                                                        if (isCurrentlyVerified) {
                                                            VerifiedBadgeIcon(size = 15.dp)
                                                        }
                                                    }
                                                    Text(
                                                        text = "Phone: ${if (record.phoneVerified) record.phoneNumberMasked.ifBlank { "Verified" } else "Pending"} • Selfie: ${if (record.selfieCaptured) "Captured" else "Pending"}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                    Text(
                                                        text = "Status: ${record.verificationStatus} • Plan: ${record.planTitle.ifBlank { "None" }} (${record.paymentStatus})",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = if (isCurrentlyVerified) KindredVerifiedBlue else ChampagneGold
                                                    )
                                                }
                                            }

                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (member != null) {
                                                    OutlinedButton(onClick = { onOpenProfile(member) }) {
                                                        Text("View Profile")
                                                    }
                                                }
                                                Button(
                                                    onClick = {
                                                        onSetUserVerification(
                                                            record.userId,
                                                            !isCurrentlyVerified,
                                                            resolvedTier
                                                        )
                                                    },
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = if (isCurrentlyVerified) MaterialTheme.colorScheme.error else KindredVerifiedBlue,
                                                        contentColor = Color.White
                                                    ),
                                                    modifier = Modifier.testTag("admin_toggle_verify_${record.userId}")
                                                ) {
                                                    Text(if (isCurrentlyVerified) "Revoke Blue Tick" else "Approve Blue Tick")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        4 -> {
                            item(key = "admin_test_community") {
                                val state = remember(allProfiles) {
                                    buildTestCommunityDashboardState(allProfiles)
                                }
                                TestCommunityPanel(
                                    state = state,
                                    onOpenTestCommunity = onOpenTestCommunity
                                )
                            }
                        }
                        else -> {
                            item(key = "admin_storage_health") {
                                StorageHealthPanel(
                                    metrics = infrastructureMetrics,
                                    loading = infrastructureMetricsLoading,
                                    error = infrastructureMetricsError,
                                    onRefresh = { infrastructureRefresh++ }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        ModeratorDeletePostDialog(
            targetAuthorName = target.authorName,
            contentTypeLabel = target.contentLabel,
            contentPreview = target.preview,
            onDismiss = { deleteTarget = null },
            onConfirmDelete = { reason, details ->
                when (target) {
                    is AdminDeleteTarget.FeedPostTarget ->
                        onModeratorDeleteFeedPost(target.post, reason, details, target.relatedReportId)
                    is AdminDeleteTarget.VideoPostTarget ->
                        onModeratorDeleteVideoPost(target.reel, reason, details, target.relatedReportId)
                }
                deleteTarget = null
            }
        )
    }
}

@Composable
@Composable
private fun StorageHealthPanel(
    metrics: JSONObject?,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit
) {
    val firebase = metrics?.optJSONObject("firebase")
    val d1 = metrics?.optJSONObject("d1")
    val archive = d1?.optJSONObject("firestoreArchive")
    val r2 = metrics?.optJSONObject("r2")
    val publicBucket = r2?.optJSONObject("public")
    val privateBucket = r2?.optJSONObject("private")
    fun bucketSummary(bucket: JSONObject?): String {
        if (bucket == null) return "No live data returned"
        if (!bucket.optBoolean("connected", false)) return "Not connected"
        val count = bucket.optLong("objectCount", -1L)
        val bytes = bucket.optLong("bytes", -1L)
        if (count < 0 || bytes < 0) return "Connected; object listing unavailable"
        val size = when {
            bytes >= 1_073_741_824L -> "%.2f GB".format(bytes / 1_073_741_824.0)
            bytes >= 1_048_576L -> "%.2f MB".format(bytes / 1_048_576.0)
            bytes >= 1024L -> "%.2f KB".format(bytes / 1024.0)
            else -> "$bytes bytes"
        }
        return "$count objects • $size" + if (bucket.optBoolean("capped")) " (scan capped)" else ""
    }
    Column(
        modifier = Modifier.fillMaxWidth().testTag("admin_storage_health_panel"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Storage & Infrastructure", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = onRefresh, enabled = !loading) { Text(if (loading) "Loading…" else "Refresh") }
        }
        Text(
            "Live operational overview. Credentials, object keys and private media contents are never displayed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (loading) Text("Loading protected infrastructure metrics…", style = MaterialTheme.typography.bodySmall)
        error?.let { Text("Metrics unavailable: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        StorageHealthCard(
            title = "Firebase",
            status = if (firebase?.optBoolean("projectConfigured", false) == true) "Project configured" else "Status unavailable",
            details = listOf(
                firebase?.optString("authentication", "Firebase Authentication remains the identity provider.") ?: "Firebase Authentication remains the identity provider.",
                if (firebase?.optBoolean("userCountsAvailable", false) == true) "Auth user counts available" else "Auth user counts are not exposed by this endpoint."
            )
        )
        StorageHealthCard(
            title = "Cloudflare D1",
            status = if (d1?.optBoolean("connected", false) == true) "${d1.optInt("tableCount")} tables • ${d1.optLong("totalRows")} rows" else "Not connected / unavailable",
            details = listOf(
                "Firestore archive: ${archive?.optLong("documents") ?: 0L} documents",
                "Migration state: ${archive?.optString("state", "UNKNOWN") ?: "UNKNOWN"}",
                archive?.optString("lastError")?.takeIf { it.isNotBlank() && it != "null" }?.let { "Last migration error: $it" } ?: "No migration error reported"
            )
        )
        StorageHealthCard(
            title = "Cloudflare R2",
            status = "Bucket metrics",
            details = listOf("Public: ${bucketSummary(publicBucket)}", "Private: ${bucketSummary(privateBucket)}")
        )
        StorageHealthCard(
            title = "Worker & security",
            status = "Protected staff endpoint",
            details = listOf(
                "Metrics are fetched using the signed-in Firebase ID token and checked against the existing staff records.",
                "R2 listing scans are capped to avoid unbounded dashboard requests.",
                "Firebase Authentication remains enabled; no credentials or private media are returned."
            )
        )
        metrics?.optString("collectedAt")?.takeIf { it.isNotBlank() }?.let {
            Text("Last updated: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StorageHealthCard(title: String, status: String, details: List<String>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            details.forEach { detail ->
                Text("• $detail", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Global Test Community — Phase 2 shell.
 *
 * Test accounts are flagged on the existing profile documents (`isTestAccount` / `testCommunityId`),
 * so the counters here come from the profiles the dashboard already holds and every test account is
 * kept out of the real-member figure. The controls stay disabled until the backend phases exist.
 */
internal data class TestCommunityDashboardState(
    val testAccountCount: Int = 0,
    val realMemberCount: Int = 0,
    val testCommunityId: String? = null
)

internal fun buildTestCommunityDashboardState(profiles: List<PublicProfile>): TestCommunityDashboardState {
    val testAccounts = profiles.filter { it.isTestAccount }
    return TestCommunityDashboardState(
        testAccountCount = testAccounts.size,
        realMemberCount = profiles.size - testAccounts.size,
        testCommunityId = testAccounts.mapNotNull { it.testCommunityId }.firstOrNull { it.isNotBlank() }
    )
}

@Composable
private fun TestCommunityPanel(
    state: TestCommunityDashboardState,
    onOpenTestCommunity: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_test_community_panel")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Global Test Community",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Test accounts are flagged on their profiles (isTestAccount) and excluded from genuine member metrics.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                Column {
                    Text(
                        text = state.testAccountCount.toString(),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Test accounts",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column {
                    Text(
                        text = state.realMemberCount.toString(),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Genuine members",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            state.testCommunityId?.let { communityId ->
                Text(
                    text = "Community id: $communityId",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Button(
                onClick = onOpenTestCommunity,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("admin_tab_open_test_community_button")
            ) {
                Text("Open Global Test Community Manager")
            }
        }
    }
}

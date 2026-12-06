package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.GenuineAnalyticsSummary
import com.example.model.TestCommunityAccountSummary
import com.example.model.TestCommunityAutomationStatus
import com.example.model.TestCommunityOverview
import com.example.model.TestCommunitySummary
import com.example.model.TestDeletionJobSummary
import com.example.ui.components.ProfileAvatarImage
import com.example.ui.components.TestBadgePill
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CoralRose
import com.example.ui.theme.EmeraldMint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TestCommunityManagerScreen(
    overview: TestCommunityOverview,
    genuineAnalytics: GenuineAnalyticsSummary = GenuineAnalyticsSummary(),
    isBusy: Boolean = false,
    errorMessage: String? = null,
    deletionReport: TestDeletionJobSummary? = null,
    onBack: () -> Unit,
    onRefresh: () -> Unit = {},
    onGenerateCommunity: () -> Unit = {},
    onControlAutomation: (action: String) -> Unit = {},
    onDeleteSelectedAccounts: (uids: List<String>) -> Unit = {},
    onDeleteEntireCommunity: (confirmationText: String, resumeJobId: String?) -> Unit = { _, _ -> },
    onOpenAccountProfile: (TestCommunityAccountSummary) -> Unit = {},
    onDismissDeletionReport: () -> Unit = {},
    onDismissError: () -> Unit = {}
) {
    BackHandler(onBack = onBack)

    var searchQuery by remember { mutableStateOf("") }
    var selectedUids by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBulkDeleteDialog by remember { mutableStateOf(false) }
    var deleteConfirmationInput by remember { mutableStateOf("") }
    var pendingSingleDeleteAccount by remember { mutableStateOf<TestCommunityAccountSummary?>(null) }

    val summary = overview.summary
    val filteredAccounts = remember(overview.accounts, searchQuery) {
        val q = searchQuery.trim().lowercase()
        overview.accounts.filter { account ->
            q.isBlank() ||
                account.displayName.lowercase().contains(q) ||
                account.username.lowercase().contains(q)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Global Test Community") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("test_community_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !isBusy,
                        modifier = Modifier.testTag("test_community_refresh_button")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh overview")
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
                .testTag("test_community_manager_screen")
        ) {
            if (isBusy) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("test_community_loading_indicator")
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp)
                    .align(Alignment.CenterHorizontally)
                    .testTag("test_community_lazy_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                    item(key = "error_banner") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = onDismissError) {
                                    Text("Dismiss")
                                }
                            }
                        }
                    }
                }

                deletionReport?.let { report ->
                    item(key = "deletion_report_card") {
                        DeletionReportCard(
                            report = report,
                            isBusy = isBusy,
                            onResume = {
                                onDeleteEntireCommunity(TestCommunitySummary.DELETE_CONFIRMATION_PHRASE, report.jobId)
                            },
                            onDismiss = onDismissDeletionReport
                        )
                    }
                }

                item(key = "status_and_controls_card") {
                    StatusAndControlsCard(
                        summary = summary,
                        isBusy = isBusy,
                        onGenerate = onGenerateCommunity,
                        onControl = onControlAutomation
                    )
                }

                item(key = "metrics_overview_card") {
                    MetricsOverviewCard(summary = summary, genuine = genuineAnalytics)
                }

                item(key = "directory_controls_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Test Accounts Directory (${filteredAccounts.size}/${overview.accounts.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search name or @username") },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("test_community_search_input")
                        )
                        if (selectedUids.isNotEmpty()) {
                            Button(
                                onClick = {
                                    onDeleteSelectedAccounts(selectedUids.toList())
                                    selectedUids = emptySet()
                                },
                                enabled = !isBusy,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("test_community_delete_selected_button")
                            ) {
                                Text("Delete Selected (${selectedUids.size})")
                            }
                        }
                    }
                }

                if (filteredAccounts.isEmpty()) {
                    item(key = "empty_accounts") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (overview.accounts.isEmpty()) {
                                    "No test accounts generated yet. Tap Generate 50 Test Accounts above."
                                } else {
                                    "No test accounts match \"$searchQuery\"."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                } else {
                    items(filteredAccounts, key = { "tc_acc_${it.uid}" }) { account ->
                        val isChecked = account.uid in selectedUids
                        TestAccountRowCard(
                            account = account,
                            isChecked = isChecked,
                            isBusy = isBusy,
                            onToggleChecked = {
                                selectedUids = if (isChecked) selectedUids - account.uid else selectedUids + account.uid
                            },
                            onOpenProfile = { onOpenAccountProfile(account) },
                            onDeleteSingle = { pendingSingleDeleteAccount = account }
                        )
                    }
                }

                if (overview.recentLogs.isNotEmpty()) {
                    item(key = "activity_logs_card") {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Recent Automation Activity & Errors",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                overview.recentLogs.take(15).forEach { log ->
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${log.actionType} • ${log.actorName.ifBlank { log.actorUid }}",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (log.status == "FAILED") CoralRose else MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = if (log.status == "FAILED" && log.errorMessage.isNotBlank()) {
                                                    log.errorMessage
                                                } else {
                                                    log.summary
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(
                                            text = formatTimestamp(log.createdAtMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "danger_zone_card") {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("test_community_danger_zone_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Text(
                                    text = "Danger Zone: Permanent Bulk Deletion",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Text(
                                text = "Permanently deletes all test accounts, Firebase Auth users, test posts, stories, comments, likes, follows, conversations, R2/Cloudinary media, and automation logs. Genuine user accounts are never touched.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Button(
                                onClick = {
                                    deleteConfirmationInput = ""
                                    showBulkDeleteDialog = true
                                },
                                enabled = !isBusy,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("test_community_delete_all_button")
                            ) {
                                Icon(Icons.Filled.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("Delete Entire Test Community")
                            }
                        }
                    }
                }
            }
        }
    }

    pendingSingleDeleteAccount?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingSingleDeleteAccount = null },
            title = { Text("Delete ${target.displayName}?") },
            text = {
                Text("This permanently removes test user @${target.username}, their posts, stories, follows, messages, and R2/Cloudinary media.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteSelectedAccounts(listOf(target.uid))
                        pendingSingleDeleteAccount = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("test_community_confirm_single_delete")
                ) {
                    Text("Delete Account")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSingleDeleteAccount = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showBulkDeleteDialog) {
        val exactMatch = deleteConfirmationInput.trim() == TestCommunitySummary.DELETE_CONFIRMATION_PHRASE
        Dialog(
            onDismissRequest = { showBulkDeleteDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 460.dp)
                    .testTag("test_community_bulk_delete_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Delete Entire Test Community?",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Type ${TestCommunitySummary.DELETE_CONFIRMATION_PHRASE} exactly below to permanently wipe all ${overview.accounts.size} test accounts and generated media.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = deleteConfirmationInput,
                        onValueChange = { deleteConfirmationInput = it },
                        placeholder = { Text(TestCommunitySummary.DELETE_CONFIRMATION_PHRASE) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("test_community_delete_confirm_input")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { showBulkDeleteDialog = false }) {
                            Text("Cancel")
                        }
                        Spacer(modifier = Modifier.size(8.dp))
                        Button(
                            onClick = {
                                showBulkDeleteDialog = false
                                onDeleteEntireCommunity(deleteConfirmationInput.trim(), null)
                            },
                            enabled = exactMatch && !isBusy,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.testTag("test_community_delete_confirm_button")
                        ) {
                            Text("Delete Everything")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusAndControlsCard(
    summary: TestCommunitySummary,
    isBusy: Boolean,
    onGenerate: () -> Unit,
    onControl: (String) -> Unit
) {
    val statusColor = when (summary.status) {
        TestCommunityAutomationStatus.ACTIVE -> EmeraldMint
        TestCommunityAutomationStatus.PAUSED -> ChampagneGold
        TestCommunityAutomationStatus.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant
        TestCommunityAutomationStatus.DELETING -> CoralRose
    }
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Automation Status", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (summary.lastActivityAtMs > 0L) {
                            "Last activity: ${formatTimestamp(summary.lastActivityAtMs)}"
                        } else {
                            "No scheduled runs yet"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = statusColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = summary.status.displayLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                            .testTag("test_community_status_label")
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onGenerate,
                    enabled = !isBusy,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("test_community_generate_button")
                ) {
                    Text(if (summary.totalGeneratedAccounts >= summary.targetAccountCount) "Sync 50 Accounts" else "Generate 50 Test Accounts")
                }
                val nextToggleAction = if (summary.status == TestCommunityAutomationStatus.ACTIVE) "PAUSE" else "RESUME"
                OutlinedButton(
                    onClick = { onControl(nextToggleAction) },
                    enabled = !isBusy && summary.totalGeneratedAccounts > 0,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("test_community_toggle_pause_button")
                ) {
                    Icon(
                        imageVector = if (nextToggleAction == "PAUSE") Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(if (nextToggleAction == "PAUSE") "Pause" else "Resume")
                }
                OutlinedButton(
                    onClick = { onControl("STOP") },
                    enabled = !isBusy && summary.status != TestCommunityAutomationStatus.STOPPED,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("test_community_stop_button")
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("Stop")
                }
                OutlinedButton(
                    onClick = { onControl("TICK") },
                    enabled = !isBusy && summary.totalGeneratedAccounts >= 2,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("test_community_tick_button")
                ) {
                    Text("Run Activity Now")
                }
            }
        }
    }
}

@Composable
private fun MetricsOverviewCard(
    summary: TestCommunitySummary,
    genuine: GenuineAnalyticsSummary
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Community Metrics", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
                text = "Test Accounts: ${summary.totalGeneratedAccounts} (Active ${summary.activeAccountsCount}) • Posts: ${summary.totalPostsCount} • Stories: ${summary.totalStoriesCount}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "Follows: ${summary.totalFollowsCount} • Likes: ${summary.totalLikesCount} • Comments: ${summary.totalCommentsCount} • Replies: ${summary.totalRepliesCount}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "Conversations: ${summary.totalConversationsCount} • Messages: ${summary.totalMessagesCount} • Errors: ${summary.totalErrorsCount}",
                style = MaterialTheme.typography.bodySmall
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Text(
                text = "Genuine User Analytics (Test Excluded): ${genuine.genuineMembersCount} members • ${genuine.genuineVerifiedMembersCount} verified • ${genuine.genuineFeedPostsCount} posts",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("test_community_genuine_analytics_label")
            )
        }
    }
}

@Composable
private fun TestAccountRowCard(
    account: TestCommunityAccountSummary,
    isChecked: Boolean,
    isBusy: Boolean,
    onToggleChecked: () -> Unit,
    onOpenProfile: () -> Unit,
    onDeleteSingle: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenProfile)
            .testTag("test_community_account_card_${account.uid}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Checkbox(
                checked = isChecked,
                onCheckedChange = { onToggleChecked() },
                modifier = Modifier.testTag("test_community_select_${account.uid}")
            )
            ProfileAvatarImage(
                photoDataUrl = account.avatarUrl.takeIf { it.isNotBlank() },
                displayName = account.displayName,
                seed = account.uid,
                modifier = Modifier.size(44.dp),
                shape = CircleShape,
                initialsFontSizeSp = 15
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = account.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    TestBadgePill(isTestAccount = true, isModerator = true)
                }
                Text(
                    text = "@${account.username}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${account.postsCount} posts • ${account.storiesCount} stories • ${account.followsCount} follows • ${account.messagesCount} DMs",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onDeleteSingle,
                enabled = !isBusy,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("test_community_delete_account_${account.uid}")
            ) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun DeletionReportCard(
    report: TestDeletionJobSummary,
    isBusy: Boolean,
    onResume: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("test_community_deletion_report_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Deletion Report (${report.status})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Accounts: ${report.completedCount}/${report.totalTargets} • Failed: ${report.failedCount} • Docs: ${report.deletedDocsCount} • Media: ${report.deletedMediaCount} • Auth: ${report.deletedAuthCount}",
                style = MaterialTheme.typography.bodySmall
            )
            report.errors.take(3).forEach { msg ->
                Text(msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (report.failedCount > 0) {
                    Button(
                        onClick = onResume,
                        enabled = !isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("test_community_resume_delete_button")
                    ) {
                        Text("Resume Failed Batch")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Dismiss")
                }
            }
        }
    }
}

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0L) return "—"
    return SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(ms))
}

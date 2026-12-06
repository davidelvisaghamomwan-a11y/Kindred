package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.CallAudioChunk
import com.example.model.CallSession
import com.example.model.CallVideoFrame
import com.example.model.ChatMessage
import com.example.model.MatchThreadItem
import com.example.model.PublicProfile
import com.example.model.TypingStatus
import com.example.model.UiState
import com.example.model.UserPresence
import com.example.ui.components.ProfileAvatarImage
import com.example.ui.components.VerifiedBadgeIcon
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CoralRose
import com.example.ui.theme.EmeraldMint
import com.example.util.PreparedVideoUpload
import com.google.firebase.Timestamp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MatchesAndChatScreen(
    currentUserId: String,
    myProfile: PublicProfile? = null,
    matches: List<MatchThreadItem>,
    selectedMatchId: String?,
    messagesState: UiState<List<ChatMessage>>,
    followingProfiles: List<PublicProfile> = emptyList(),
    onlineUserIds: Set<String> = emptySet(),
    onMessageProfile: (PublicProfile) -> Unit = {},
    activePartnerPresence: UserPresence? = null,
    activePartnerTyping: TypingStatus? = null,
    activeCallSession: CallSession? = null,
    activeCallAudioChunks: List<CallAudioChunk> = emptyList(),
    activeCallVideoFrames: List<CallVideoFrame> = emptyList(),
    onSelectMatch: (String?) -> Unit,
    onOpenSearch: () -> Unit = {},
    onSendMessage: (String, List<String>, String, String) -> Unit,
    onSendMediaMessage: (
        (
            matchId: String,
            participantUids: List<String>,
            messageType: String,
            text: String,
            mediaDataUrl: String?,
            mediaGifId: String?,
            durationSec: Long,
            disappearingSec: Long,
            viewOnce: Boolean
        ) -> Unit
    )? = null,
    onSendRichMessageWithReply: (
        (
            matchId: String,
            participantUids: List<String>,
            messageType: String,
            text: String,
            mediaDataUrl: String?,
            mediaGifId: String?,
            durationSec: Long,
            disappearingSec: Long,
            viewOnce: Boolean,
            preparedVideo: PreparedVideoUpload?,
            replyTo: ChatMessage?
        ) -> Unit
    )? = null,
    onMarkMessagesRead: (matchId: String, messageIds: List<String>) -> Unit = { _, _ -> },
    onMarkViewOnceOpened: (matchId: String, messageId: String) -> Unit = { _, _ -> },
    onDeleteExpiredMessage: (matchId: String, messageId: String) -> Unit = { _, _ -> },
    onDeleteMessageForMe: (matchId: String, messageId: String) -> Unit = { _, _ -> },
    onUnsendMessage: (matchId: String, messageId: String, isLastMessage: Boolean) -> Unit = { _, _, _ -> },
    onResolveVideoFile: (suspend (ChatMessage) -> Result<File>)? = null,
    onTypingChanged: (matchId: String, isTyping: Boolean) -> Unit = { _, _ -> },
    onUpdateDisappearingTimer: (matchId: String, ttlSeconds: Long) -> Unit = { _, _ -> },
    onStartCall: (matchId: String, calleeUid: String, participantUids: List<String>, callType: String) -> Unit = { _, _, _, _ -> },
    onAnswerCall: (CallSession) -> Unit = {},
    onDeclineCall: (CallSession) -> Unit = {},
    onToggleCallMute: (CallSession) -> Unit = {},
    onToggleCallCamera: (CallSession) -> Unit = {},
    onSendCallAudioChunk: (session: CallSession, seq: Long, sampleRateHz: Int, audioBase64: String) -> Unit = { _, _, _, _ -> },
    onSendCallVideoFrame: (session: CallSession, seq: Long, frameBase64: String) -> Unit = { _, _, _ -> },
    onEndCall: (CallSession, Long) -> Unit = { _, _ -> },
    onUnmatch: (String) -> Unit,
    onBlockUser: (partnerId: String, partnerName: String) -> Unit = { _, _ -> },
    onReportUser: (partnerId: String, partnerName: String, reason: String, details: String, alsoBlock: Boolean) -> Unit = { _, _, _, _, _ -> },
    onRetryChat: () -> Unit = {},
    onStatusMessage: (String) -> Unit = {},
    isUploadingMedia: Boolean = false,
    uploadProgress: Float? = null,
    onOpenPartnerFullProfile: ((PublicProfile) -> Unit)? = null
) {
    val activeThread = remember(matches, selectedMatchId) {
        matches.firstOrNull { it.match.id == selectedMatchId }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isTwoPane = maxWidth >= 840.dp

        if (isTwoPane) {
            Row(modifier = Modifier.fillMaxSize()) {
                InboxListPane(
                    currentUserId = currentUserId,
                    myProfile = myProfile,
                    matches = matches,
                    selectedMatchId = selectedMatchId,
                    followingProfiles = followingProfiles,
                    onlineUserIds = onlineUserIds,
                    onSelectMatch = { onSelectMatch(it) },
                    onMessageProfile = onMessageProfile,
                    onOpenSearch = onOpenSearch,
                    modifier = Modifier
                        .width(380.dp)
                        .fillMaxHeight()
                )
                HorizontalDivider(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    if (activeThread != null) {
                        ChatScreen(
                            currentUserId = currentUserId,
                            thread = activeThread,
                            messagesState = messagesState,
                            partnerPresence = activePartnerPresence,
                            myProfile = myProfile,
                            partnerTyping = activePartnerTyping,
                            activeCallSession = activeCallSession,
                            activeCallAudioChunks = activeCallAudioChunks,
                            activeCallVideoFrames = activeCallVideoFrames,
                            isUploadingMedia = isUploadingMedia,
                            uploadProgress = uploadProgress,
                            showBackButton = false,
                            onBack = { onSelectMatch(null) },
                            onSendMessage = onSendMessage,
                            onSendMediaMessage = onSendMediaMessage,
                            onSendRichMessageWithReply = onSendRichMessageWithReply,
                            onMarkMessagesRead = onMarkMessagesRead,
                            onMarkViewOnceOpened = onMarkViewOnceOpened,
                            onDeleteExpiredMessage = onDeleteExpiredMessage,
                            onDeleteMessageForMe = onDeleteMessageForMe,
                            onUnsendMessage = onUnsendMessage,
                            onResolveVideoFile = onResolveVideoFile,
                            onTypingChanged = onTypingChanged,
                            onUpdateDisappearingTimer = onUpdateDisappearingTimer,
                            onStartCall = onStartCall,
                            onAnswerCall = onAnswerCall,
                            onDeclineCall = onDeclineCall,
                            onToggleCallMute = onToggleCallMute,
                            onToggleCallCamera = onToggleCallCamera,
                            onSendCallAudioChunk = onSendCallAudioChunk,
                            onSendCallVideoFrame = onSendCallVideoFrame,
                            onEndCall = onEndCall,
                            onUnmatch = onUnmatch,
                            onBlockUser = onBlockUser,
                            onReportUser = onReportUser,
                            onRetry = onRetryChat,
                            onStatusMessage = onStatusMessage,
                            onOpenPartnerFullProfile = onOpenPartnerFullProfile
                        )
                    } else {
                        SelectConversationPlaceholder()
                    }
                }
            }
        } else {
            if (activeThread != null) {
                BackHandler {
                    onSelectMatch(null)
                }
                ChatScreen(
                    currentUserId = currentUserId,
                    thread = activeThread,
                    messagesState = messagesState,
                    partnerPresence = activePartnerPresence,
                    myProfile = myProfile,
                    partnerTyping = activePartnerTyping,
                    activeCallSession = activeCallSession,
                    activeCallAudioChunks = activeCallAudioChunks,
                    activeCallVideoFrames = activeCallVideoFrames,
                    isUploadingMedia = isUploadingMedia,
                    uploadProgress = uploadProgress,
                    showBackButton = true,
                    onBack = { onSelectMatch(null) },
                    onSendMessage = onSendMessage,
                    onSendMediaMessage = onSendMediaMessage,
                    onSendRichMessageWithReply = onSendRichMessageWithReply,
                    onMarkMessagesRead = onMarkMessagesRead,
                    onMarkViewOnceOpened = onMarkViewOnceOpened,
                    onDeleteExpiredMessage = onDeleteExpiredMessage,
                    onDeleteMessageForMe = onDeleteMessageForMe,
                    onUnsendMessage = onUnsendMessage,
                    onResolveVideoFile = onResolveVideoFile,
                    onTypingChanged = onTypingChanged,
                    onUpdateDisappearingTimer = onUpdateDisappearingTimer,
                    onStartCall = onStartCall,
                    onAnswerCall = onAnswerCall,
                    onDeclineCall = onDeclineCall,
                    onToggleCallMute = onToggleCallMute,
                    onToggleCallCamera = onToggleCallCamera,
                    onSendCallAudioChunk = onSendCallAudioChunk,
                    onSendCallVideoFrame = onSendCallVideoFrame,
                    onEndCall = onEndCall,
                    onUnmatch = onUnmatch,
                    onBlockUser = onBlockUser,
                    onReportUser = onReportUser,
                    onRetry = onRetryChat,
                    onStatusMessage = onStatusMessage,
                    onOpenPartnerFullProfile = onOpenPartnerFullProfile
                )
            } else {
                InboxListPane(
                    currentUserId = currentUserId,
                    myProfile = myProfile,
                    matches = matches,
                    selectedMatchId = null,
                    followingProfiles = followingProfiles,
                    onlineUserIds = onlineUserIds,
                    onSelectMatch = { onSelectMatch(it) },
                    onMessageProfile = onMessageProfile,
                    onOpenSearch = onOpenSearch,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun InboxListPane(
    currentUserId: String,
    myProfile: PublicProfile?,
    matches: List<MatchThreadItem>,
    selectedMatchId: String?,
    followingProfiles: List<PublicProfile>,
    onlineUserIds: Set<String>,
    onSelectMatch: (String) -> Unit,
    onMessageProfile: (PublicProfile) -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }

    val filteredMatches = remember(matches, searchQuery, currentUserId) {
        val query = searchQuery.trim()
        if (query.isBlank()) matches else matches.filter { item ->
            val profile = item.partnerProfile
            profile?.username?.contains(query.removePrefix("@"), ignoreCase = true) == true ||
                profile?.displayName?.contains(query, ignoreCase = true) == true ||
                item.match.lastMessageText?.contains(query, ignoreCase = true) == true
        }
    }
    val quickMessageProfiles = remember(followingProfiles) { followingProfiles }

    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = myProfile?.username?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Kindred",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("inbox_account_username"),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Messages",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onOpenSearch,
                modifier = Modifier.testTag("inbox_search_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = stringResource(R.string.inbox_search_cd),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { if (it.length <= 60) searchQuery = it },
            placeholder = { Text("Search") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier.testTag("clear_inbox_filter_button")
                    ) {
                        Icon(imageVector = Icons.Filled.Close, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("inbox_filter_input")
        )

        if (quickMessageProfiles.isNotEmpty()) {
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "Following",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(10.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.testTag("inbox_following_dm_strip")
            ) {
                items(quickMessageProfiles, key = { "following_dm_${it.userId}" }) { person ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .width(66.dp)
                            .clickable { onMessageProfile(person) }
                            .testTag("inbox_following_dm_${person.userId}")
                    ) {
                        Box {
                            ProfileAvatarImage(
                                photoDataUrl = person.photoDataUrl,
                                displayName = person.displayName,
                                seed = person.avatarSeed,
                                modifier = Modifier.size(58.dp),
                                initialsFontSizeSp = 20
                            )
                            if (person.userId in onlineUserIds) {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .align(Alignment.BottomEnd)
                                        .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
                                        .clip(CircleShape)
                                        .background(EmeraldMint)
                                )
                            }
                        }
                        Text(
                            text = person.username.takeIf { it.isNotBlank() }?.let { "@$it" }
                                ?: person.displayName.ifBlank { "Member" },
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Messages",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (filteredMatches.isNotEmpty()) {
                Text(
                    text = " ${filteredMatches.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))

        if (matches.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.ChatBubbleOutline,
                    contentDescription = null,
                    tint = CoralRose,
                    modifier = Modifier.size(72.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Your messages will appear here",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Find people and start a conversation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onOpenSearch,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CoralRose,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.testTag("inbox_empty_search_button")
                ) {
                    Text("Find people")
                }
            }
        } else if (filteredMatches.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No results found",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("inbox_thread_list"),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(filteredMatches, key = { it.match.id }) { item ->
                    val partner = item.partnerProfile
                    val isUnread = item.match.isUnreadFor(currentUserId)
                    val isOnline = item.partnerId in onlineUserIds
                    val timestamp = formatInboxTimestamp(
                        item.match.lastMessageAt ?: item.match.updatedAt ?: item.match.createdAt
                    )
                    val username = partner?.username
                        ?.takeIf { it.isNotBlank() }
                        ?.let { "@$it" }
                        ?: partner?.displayName?.takeIf { it.isNotBlank() }
                        ?: "Kindred member"
                    val preview = when {
                        item.match.lastMessageText.isNullOrBlank() -> "Say hello 👋"
                        item.match.lastMessageSenderId == currentUserId ->
                            "You: ${item.match.lastMessageText}"
                        else -> item.match.lastMessageText.orEmpty()
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectMatch(item.match.id) }
                            .testTag("match_card_${item.match.id}")
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box {
                            ProfileAvatarImage(
                                photoDataUrl = partner?.photoDataUrl,
                                displayName = partner?.displayName ?: "Member",
                                seed = partner?.avatarSeed ?: item.partnerId,
                                modifier = Modifier.size(58.dp),
                                initialsFontSizeSp = 21
                            )
                            if (isOnline) {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .align(Alignment.BottomEnd)
                                        .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
                                        .clip(CircleShape)
                                        .background(EmeraldMint)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = username,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .testTag("inbox_username_${item.partnerId}")
                                )
                                if (partner?.isVerified == true) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    VerifiedBadgeIcon(size = 14.dp)
                                }
                                if (timestamp.isNotBlank()) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = timestamp,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = preview,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isUnread) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isUnread) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(CoralRose)
                                            .testTag("unread_dot_${item.match.id}")
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
            }
        }
    }
}

private fun formatInboxTimestamp(ts: Timestamp?): String {
    if (ts == null) return ""
    val diffMs = (System.currentTimeMillis() - ts.toDate().time).coerceAtLeast(0L)
    val diffMin = diffMs / 60_000L
    val diffHours = diffMin / 60L
    val diffDays = diffHours / 24L
    return when {
        diffMin < 1L -> "Now"
        diffMin < 60L -> "${diffMin}m"
        diffHours < 24L -> "${diffHours}h"
        diffDays < 7L -> "${diffDays}d"
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(ts.toDate().time))
    }
}

@Composable
private fun SelectConversationPlaceholder() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Select a Conversation",
            style = MaterialTheme.typography.headlineMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Choose any thread from your Inbox to read and message in real time.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

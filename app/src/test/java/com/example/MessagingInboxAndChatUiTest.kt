package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.example.model.MatchRecord
import com.example.model.MatchThreadItem
import com.example.model.PublicProfile
import com.example.model.UiState
import com.example.ui.screens.MatchesAndChatScreen
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class MessagingInboxAndChatUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun messagingInbox_showsUsernamesActiveNowAndSearchableThreads() {
        val partner1 = PublicProfile(
            userId = "partner_1",
            displayName = "Sienna Miller",
            username = "siennamiller",
            age = 26
        )
        val partner2 = PublicProfile(
            userId = "partner_2",
            displayName = "Marcus Vance",
            username = "marcusvance",
            age = 28
        )

        val match1 = MatchRecord(
            id = "match_1",
            participantUids = listOf("me_1", partner1.userId),
            lastMessageText = "Hey there! Check out this photo.",
            lastMessageSenderId = partner1.userId,
            lastMessageAt = Timestamp(System.currentTimeMillis() / 1000 - 120, 0),
            lastMessageReadByUids = emptyList()
        )
        val match2 = MatchRecord(
            id = "match_2",
            participantUids = listOf("me_1", partner2.userId),
            lastMessageText = "Sounds great!",
            lastMessageSenderId = "me_1",
            lastMessageAt = Timestamp(System.currentTimeMillis() / 1000 - 3600, 0),
            lastMessageReadByUids = listOf("me_1", partner2.userId)
        )

        var selectedMatchId by mutableStateOf<String?>(null)
        val threads = listOf(
            MatchThreadItem(match = match1, partnerId = partner1.userId, partnerProfile = partner1, distanceKm = null),
            MatchThreadItem(match = match2, partnerId = partner2.userId, partnerProfile = partner2, distanceKm = null)
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    MatchesAndChatScreen(
                        currentUserId = "me_1",
                        myProfile = PublicProfile(userId = "me_1", displayName = "Me", username = "kindreduser"),
                        matches = threads,
                        selectedMatchId = selectedMatchId,
                        messagesState = UiState.Success(emptyList()),
                        followingProfiles = listOf(partner1),
                        onlineUserIds = setOf(partner1.userId),
                        onSelectMatch = { selectedMatchId = it },
                        onSendMessage = { _, _, _, _ -> },
                        onUnmatch = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("inbox_account_username").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inbox_following_dm_strip").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inbox_username_partner_1", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("match_card_match_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("match_card_match_2").assertIsDisplayed()

        // Test inbox filter input search query
        composeTestRule.onNodeWithTag("inbox_filter_input").performTextInput("siennamiller")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("match_card_match_1").assertIsDisplayed()

        // Select match 1
        composeTestRule.onNodeWithTag("match_card_match_1").performClick()
        composeTestRule.waitForIdle()
        assertEquals("match_1", selectedMatchId)
    }
}

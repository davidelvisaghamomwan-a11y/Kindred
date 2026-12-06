package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.example.model.GenuineAnalyticsSummary
import com.example.model.TestCommunityAccountSummary
import com.example.model.TestCommunityAutomationStatus
import com.example.model.TestCommunityOverview
import com.example.model.TestCommunitySummary
import com.example.ui.components.TestBadgePill
import com.example.ui.screens.TestCommunityManagerScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class TestCommunityManagerUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun testBadgePillIsVisibleOnlyForModerators() {
        composeTestRule.setContent {
            MaterialTheme {
                Box {
                    TestBadgePill(isTestAccount = true, isModerator = false)
                }
            }
        }
        assertEquals(
            0,
            composeTestRule.onAllNodesWithTag("test_account_badge_pill").fetchSemanticsNodes().size
        )
    }

    @Test
    fun testBadgePillRendersForModeratorsOnTestAccounts() {
        composeTestRule.setContent {
            MaterialTheme {
                Box {
                    TestBadgePill(isTestAccount = true, isModerator = true)
                }
            }
        }
        composeTestRule.onNodeWithTag("test_account_badge_pill").assertIsDisplayed()
        composeTestRule.onNodeWithText("TEST").assertIsDisplayed()
    }

    @Test
    fun managerScreenRequiresExactPhraseBeforeBulkDeletionAndSupportsControls() {
        var generated = false
        var lastControlAction: String? = null
        var bulkDeletedConfirmation: String? = null

        val sampleOverview = TestCommunityOverview(
            summary = TestCommunitySummary(
                status = TestCommunityAutomationStatus.ACTIVE,
                totalGeneratedAccounts = 50,
                activeAccountsCount = 50,
                totalPostsCount = 12,
                totalStoriesCount = 8,
                totalFollowsCount = 45,
                totalMessagesCount = 14
            ),
            accounts = listOf(
                TestCommunityAccountSummary(
                    uid = "tc_global_01",
                    testCommunityId = TestCommunitySummary.DEFAULT_COMMUNITY_ID,
                    seedIndex = 1,
                    username = "camila_rio",
                    displayName = "Camila",
                    gender = "Woman",
                    age = 24,
                    avatarUrl = "",
                    status = "ACTIVE",
                    postsCount = 2
                )
            )
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    TestCommunityManagerScreen(
                        overview = sampleOverview,
                        genuineAnalytics = GenuineAnalyticsSummary(
                            genuineMembersCount = 18,
                            testMembersExcludedCount = 50,
                            genuineVerifiedMembersCount = 4,
                            genuineFeedPostsCount = 22
                        ),
                        onBack = {},
                        onGenerateCommunity = { generated = true },
                        onControlAutomation = { lastControlAction = it },
                        onDeleteEntireCommunity = { confirmation, _ -> bulkDeletedConfirmation = confirmation }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("test_community_manager_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("test_community_genuine_analytics_label").assertIsDisplayed()

        composeTestRule.onNodeWithTag("test_community_generate_button").performClick()
        assertTrue(generated)

        composeTestRule.onNodeWithTag("test_community_toggle_pause_button").performClick()
        assertEquals("PAUSE", lastControlAction)

        // Trigger Danger Zone bulk deletion dialog and verify typed phrase gate
        composeTestRule.onNodeWithTag("test_community_delete_all_button")
            .performScrollTo()
            .performClick()

        composeTestRule.onNodeWithTag("test_community_delete_confirm_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("test_community_delete_confirm_input")
            .performTextReplacement(TestCommunitySummary.DELETE_CONFIRMATION_PHRASE)

        composeTestRule.onNodeWithTag("test_community_delete_confirm_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("test_community_delete_confirm_button").performClick()

        assertEquals(TestCommunitySummary.DELETE_CONFIRMATION_PHRASE, bulkDeletedConfirmation)
    }
}

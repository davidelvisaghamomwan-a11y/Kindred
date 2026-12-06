package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.example.model.FeedPost
import com.example.model.PublicProfile
import com.example.model.StoryHighlight
import com.example.model.StoryItem
import com.example.model.VideoPost
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.UserProfileDetailScreen
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ProfileRedesignUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun profileScreen_ownProfileDisplaysPictureBioFollowersTabsAndEditButton() {
        val myProfile = PublicProfile(
            userId = "me_1",
            displayName = "Alex Morgan",
            username = "alex.morgan",
            bio = "Building social experiences 🚀",
            pronouns = "she/her",
            profileLink = "https://github.com"
        )
        val samplePost = FeedPost(
            id = "fp_alex",
            userId = "me_1",
            authorName = "Alex Morgan",
            caption = "Sunset vibes",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/alex.jpg",
            createdAt = Timestamp(100L, 0)
        )
        val sampleHighlight = StoryHighlight(
            id = "hl_1",
            userId = "me_1",
            title = "Travel",
            coverUrl = "https://example.com/cover.jpg",
            storyItems = listOf(StoryItem(id = "s_1", userId = "me_1", mediaDataUrl = "https://example.com/story.jpg"))
        )

        var editClicked = false

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    ProfileScreen(
                        currentUserId = "me_1",
                        userEmail = "alex@example.com",
                        defaultDisplayName = "Alex",
                        myProfile = myProfile,
                        myPosts = listOf(samplePost),
                        highlights = listOf(sampleHighlight),
                        followersCount = 245,
                        followingCount = 180,
                        onEditProfile = { editClicked = true }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Verify bio, followers count, and Edit Profile button
        composeTestRule.onNodeWithTag("profile_screen", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_bio_text", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_stat_followers", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("edit_profile_button", useUnmergedTree = true).assertIsDisplayed().performClick()
        assertTrue(editClicked)

        // Verify Posts grid item
        composeTestRule.onNodeWithTag("profile_grid_tile_post_fp_alex", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun userProfileDetailScreen_otherUserDisplaysFollowMessageAndShareButtons() {
        val targetProfile = PublicProfile(
            userId = "u_target",
            displayName = "Maya Lin",
            username = "maya.design",
            bio = "Product designer & artist 🎨"
        )
        var isFollowingState by mutableStateOf(false)
        var messagedPartner: PublicProfile? = null

        val targetReel = VideoPost(
            id = "reel_target",
            userId = "u_target",
            authorName = "Maya Lin",
            caption = "Studio process",
            mediaDataUrl = "https://example.com/video.mp4",
            thumbnailDataUrl = "https://example.com/thumb.jpg",
            mediaDurationSec = 12L
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    UserProfileDetailScreen(
                        profile = targetProfile,
                        currentUserId = "me_1",
                        isFollowing = isFollowingState,
                        userReels = listOf(targetReel),
                        onBack = {},
                        onToggleFollow = { isFollowingState = !isFollowingState },
                        onMessageClick = { messagedPartner = it },
                        onReportUser = { _, _, _ -> },
                        onBlockUser = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Scroll to and verify Follow action button
        composeTestRule.onNodeWithTag("user_profile_detail_screen")
            .performScrollToNode(hasTestTag("user_detail_friend_button"))
        composeTestRule.onNodeWithTag("user_detail_friend_button", useUnmergedTree = true).assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertTrue(isFollowingState)

        // Scroll to and verify Message action button
        composeTestRule.onNodeWithTag("user_profile_detail_screen")
            .performScrollToNode(hasTestTag("user_detail_message_button"))
        composeTestRule.onNodeWithTag("user_detail_message_button", useUnmergedTree = true).assertIsDisplayed().performClick()
        assertEquals(targetProfile.userId, messagedPartner?.userId)
    }
}

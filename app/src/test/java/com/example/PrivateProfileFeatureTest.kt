package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.model.PublicProfile
import com.example.model.VisibilityLevel
import com.example.ui.screens.UserProfileDetailScreen
import com.example.util.ProfileCompletionUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class PrivateProfileFeatureTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun testPublicProfileIsPrivateAccount() {
        val publicUser = PublicProfile(
            userId = "u1",
            photosVisibility = VisibilityLevel.EVERYONE,
            videosVisibility = VisibilityLevel.EVERYONE,
            infoVisibility = VisibilityLevel.EVERYONE
        )
        assertFalse(publicUser.isPrivateAccount())

        val privateUser = PublicProfile(
            userId = "u2",
            photosVisibility = VisibilityLevel.FOLLOWERS_ONLY,
            videosVisibility = VisibilityLevel.FOLLOWERS_ONLY,
            infoVisibility = VisibilityLevel.FOLLOWERS_ONLY
        )
        assertTrue(privateUser.isPrivateAccount())
    }

    @Test
    fun testProfileCompletionUtilsVisibility() {
        val privateProfile = PublicProfile(
            userId = "u_priv",
            photosVisibility = VisibilityLevel.FOLLOWERS_ONLY,
            videosVisibility = VisibilityLevel.FOLLOWERS_ONLY,
            infoVisibility = VisibilityLevel.FOLLOWERS_ONLY
        )

        // Owner can always see
        assertTrue(ProfileCompletionUtils.canViewerSeeSection(privateProfile.photosVisibility, isOwner = true, isFollowing = false))
        assertTrue(ProfileCompletionUtils.canViewerSeeProfilePost(privateProfile, "PHOTO", viewerId = "u_priv", isFollowing = false))

        // Non-follower cannot see private profile post or reel
        assertFalse(ProfileCompletionUtils.canViewerSeeProfilePost(privateProfile, "PHOTO", viewerId = "me", isFollowing = false))
        assertFalse(ProfileCompletionUtils.canViewerSeeProfileReel(privateProfile, viewerId = "me", isFollowing = false))
        assertFalse(ProfileCompletionUtils.canViewerSeeStory(privateProfile, viewerId = "me", isFollowing = false))

        // Follower can see private profile post
        assertTrue(ProfileCompletionUtils.canViewerSeeProfilePost(privateProfile, "PHOTO", viewerId = "me", isFollowing = true))
        assertTrue(ProfileCompletionUtils.canViewerSeeProfileReel(privateProfile, viewerId = "me", isFollowing = true))
        assertTrue(ProfileCompletionUtils.canViewerSeeStory(privateProfile, viewerId = "me", isFollowing = true))
    }

    @Test
    fun testUserProfileDetailScreen_showsPrivateGateForNonFollower() {
        val privateProfile = PublicProfile(
            userId = "u_target",
            displayName = "Secret Creator",
            username = "secret.user",
            photosVisibility = VisibilityLevel.FOLLOWERS_ONLY,
            videosVisibility = VisibilityLevel.FOLLOWERS_ONLY,
            infoVisibility = VisibilityLevel.FOLLOWERS_ONLY
        )

        var followClicked = false

        composeTestRule.setContent {
            MaterialTheme {
                UserProfileDetailScreen(
                    profile = privateProfile,
                    currentUserId = "me_1",
                    isFollowing = false,
                    onBack = {},
                    onMessageClick = {},
                    onToggleFollow = { followClicked = true },
                    onReportUser = { _, _, _ -> },
                    onBlockUser = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("user_detail_private_lock_icon").assertIsDisplayed()
        composeTestRule.onNodeWithTag("private_profile_gate").assertIsDisplayed()
        composeTestRule.onNodeWithTag("private_profile_follow_button").assertIsDisplayed()

        composeTestRule.onNodeWithTag("private_profile_follow_button").performClick()
        assertTrue(followClicked)
    }
}

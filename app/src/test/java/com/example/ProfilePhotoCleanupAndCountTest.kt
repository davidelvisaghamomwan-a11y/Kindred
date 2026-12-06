package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.model.PublicProfile
import com.example.model.VideoPost
import com.example.ui.components.PartnerProfileQuickSheet
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.UserProfileDetailScreen
import com.example.util.ProfileCompletionUtils
import com.example.util.ProfilePhotoAudit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ProfilePhotoCleanupAndCountTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun audit_identifiesFivePhotoLegacyStatePreservesActivePhotoAndGeneratesBackupJson() {
        val currentUrl = "https://res.cloudinary.com/demo/image/upload/v1/kindred/public/profile_pictures/u1/current.jpg"
        val currentPath = "profile_pictures/u1/current.jpg"
        val legacyProfile = PublicProfile(
            userId = "u1",
            displayName = "David",
            photoDataUrl = currentUrl,
            photoStoragePath = currentPath,
            profilePhotos = listOf(
                currentUrl,
                "https://res.cloudinary.com/demo/image/upload/v1/kindred/public/profile_pictures/u1/old_dating_2.jpg",
                "https://firebasestorage.googleapis.com/v0/b/kindred-app.appspot.com/o/old_3.jpg?alt=media",
                "gs://kindred-app.appspot.com/profile_pictures/u1/old_4.jpg",
                "https://kindred-media-api.example.workers.dev/media/private/users/u1/chat_media/leak_5.jpg"
            ),
            photoStoragePaths = listOf(
                currentPath,
                "profile_pictures/u1/old_dating_2.jpg",
                "profile_pictures/u1/old_3.jpg",
                "users/u1/photos/old_4.jpg",
                "users/u1/chat_media/leak_5.jpg"
            )
        )

        // Old helper returned 4-5; new active helpers strictly resolve 1 active valid photo
        assertEquals(currentUrl, legacyProfile.activeProfilePhotoUrl())
        assertEquals(listOf(currentUrl), legacyProfile.activeProfilePhotos())

        val audit = ProfilePhotoAudit.audit(legacyProfile)
        assertTrue(audit.needsFirestoreCleanup)
        assertEquals(currentUrl, audit.activePhotoUrl)
        assertEquals(currentPath, audit.activeStoragePath)
        assertEquals(1, audit.legacyExtraGalleryPhotos.size)
        assertEquals(1, audit.staleFirebaseStorageUrls.size)
        assertEquals(1, audit.malformedOrBlankEntries.size)
        assertEquals(1, audit.privateLeakedUrls.size)
        assertEquals(4, audit.orphanedStoragePaths.size)
        assertTrue(currentUrl !in audit.safeToRemoveFromFirestoreArrays)

        val backupJson = JSONObject(audit.toBackupJson("2026-12-02T20:00:00Z"))
        assertEquals("u1", backupJson.getString("userId"))
        assertEquals(currentUrl, backupJson.getString("activePhotoUrl"))
        assertEquals(5, backupJson.getInt("rawProfilePhotosCount"))
        assertEquals(4, backupJson.getJSONArray("orphanedStoragePaths").length())
    }

    @Test
    fun audit_preservesCurrentValidPhotoWhenCleanSingleAvatar() {
        val activeUrl = "https://res.cloudinary.com/demo/image/upload/v1/profile_pictures/u2/avatar.jpg"
        val activePath = "profile_pictures/u2/avatar.jpg"
        val cleanProfile = PublicProfile(
            userId = "u2",
            displayName = "Clean User",
            photoDataUrl = activeUrl,
            photoStoragePath = activePath,
            profilePhotos = listOf(activeUrl),
            photoStoragePaths = listOf(activePath)
        )

        val audit = cleanProfile.auditProfilePhotos()
        assertFalse(audit.needsFirestoreCleanup)
        assertEquals(listOf(activeUrl), cleanProfile.activeProfilePhotos())
        assertTrue(audit.safeToRemoveFromFirestoreArrays.isEmpty())
        assertTrue(audit.orphanedStoragePaths.isEmpty())
    }

    @Test
    fun profileCompletion_grantsFullPhotoScoreForSingleActiveAvatar() {
        val profile = PublicProfile(
            userId = "u3",
            displayName = "Alex",
            age = 26,
            gender = "Man",
            bio = "Building social apps and hiking outdoors.",
            cityLabel = "Austin",
            country = "United States",
            interests = listOf("Tech", "Hiking", "Coffee"),
            photoDataUrl = "https://res.cloudinary.com/demo/image/upload/v1/avatar.jpg",
            profilePhotos = listOf(
                "https://res.cloudinary.com/demo/image/upload/v1/avatar.jpg",
                "https://example.com/legacy2.jpg",
                "https://example.com/legacy3.jpg",
                "https://example.com/legacy4.jpg",
                "https://example.com/legacy5.jpg"
            )
        )
        val summary = ProfileCompletionUtils.calculate(profile, videoCount = 1)
        assertEquals(100, summary.percentage)
        assertTrue(summary.missingSteps.isEmpty())
    }

    @Test
    fun userProfileDetailScreen_showsZeroPostsInsteadOfFiveWhenProfileHasFiveLegacyPhotosAndNoPosts() {
        val fiveLegacyPhotos = (1..5).map { idx ->
            "https://example.com/legacy_photo_$idx.jpg"
        }
        val targetProfile = PublicProfile(
            userId = "target_5",
            displayName = "Jordan",
            username = "jordan.k",
            photoDataUrl = fiveLegacyPhotos.first(),
            profilePhotos = fiveLegacyPhotos
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    UserProfileDetailScreen(
                        profile = targetProfile,
                        currentUserId = "viewer_1",
                        userPosts = emptyList(),
                        userReels = emptyList(),
                        videos = emptyList(),
                        onBack = {},
                        onToggleFollow = {},
                        onMessageClick = {},
                        onReportUser = { _, _, _ -> },
                        onBlockUser = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("user_detail_stat_posts", useUnmergedTree = true)
            .assertIsDisplayed()
        // Should show "0" Posts (consistent with ProfileScreen) and "No Posts Yet", NOT "5"
        composeTestRule.onAllNodesWithText("5").assertCountEquals(0)
        composeTestRule.onNodeWithText("No Posts Yet").assertIsDisplayed()
    }

    @Test
    fun partnerProfileQuickSheet_countsOnlyActiveProfilePhotoNotLegacyFive() {
        val fiveLegacyPhotos = (1..5).map { idx ->
            "https://example.com/legacy_photo_$idx.jpg"
        }
        val partner = PublicProfile(
            userId = "partner_5",
            displayName = "Elena",
            age = 27,
            photoDataUrl = fiveLegacyPhotos.first(),
            profilePhotos = fiveLegacyPhotos
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    PartnerProfileQuickSheet(
                        partner = partner,
                        distanceKm = 4.2
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        // The quick sheet no longer exposes a separate gallery strip or View Photos action.
        composeTestRule.onAllNodesWithText("Profile Photos (1)").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("View Photos (1)").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Profile Photos (5)").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("View Photos (5)").assertCountEquals(0)
    }

    @Test
    fun ownProfileScreen_displaysZeroPostsWhenFiveLegacyPhotosAndZeroPosts() {
        val fiveLegacyPhotos = (1..5).map { idx ->
            "https://example.com/legacy_photo_$idx.jpg"
        }
        val myProfile = PublicProfile(
            userId = "me_5",
            displayName = "Alex",
            username = "alex",
            photoDataUrl = fiveLegacyPhotos.first(),
            profilePhotos = fiveLegacyPhotos
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    ProfileScreen(
                        currentUserId = "me_5",
                        userEmail = "alex@example.com",
                        defaultDisplayName = "Alex",
                        myProfile = myProfile,
                        myPosts = emptyList(),
                        myVideos = emptyList()
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("profile_screen").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("5").assertCountEquals(0)
        assertTrue(
            composeTestRule.onAllNodes(hasText("0")).fetchSemanticsNodes().isNotEmpty()
        )
    }
    @Test
    fun ownProfileScreen_showsPublishedReelsFromVideoFeed() {
        val reel = VideoPost(
            id = "reel_1",
            userId = "me_reel",
            authorName = "Alex",
            caption = "A published Reel",
            thumbnailDataUrl = "https://example.com/reel-thumb.jpg"
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    ProfileScreen(
                        currentUserId = "me_reel",
                        userEmail = "alex@example.com",
                        defaultDisplayName = "Alex",
                        myProfile = PublicProfile(userId = "me_reel", displayName = "Alex"),
                        myReels = listOf(reel)
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("profile_tab_reels").performClick()
        composeTestRule.onNodeWithTag("profile_grid_tile_reel_reel_1").assertIsDisplayed()
    }

}

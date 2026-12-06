package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.example.model.DiscoveryCandidate
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.PublicProfile
import com.example.model.VideoPost
import com.example.model.VisibilityLevel
import com.example.ui.screens.ExploreSearchScreen
import com.google.firebase.Timestamp
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ExploreScreenUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** Search results are debounced, so wait for the filtered node instead of just idling. */
    private fun waitForTag(tag: String, timeoutMillis: Long = 3_000) {
        composeTestRule.waitUntil(timeoutMillis) {
            composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun exploreSearchScreen_showsRecommendedAccountsAndFiltersPublicPhotoVideoGrid() {
        val publicCreator = PublicProfile(
            userId = "u_public",
            displayName = "Aria Chen",
            username = "aria.travels",
            interests = listOf("Photography"),
            photosVisibility = VisibilityLevel.EVERYONE,
            videosVisibility = VisibilityLevel.EVERYONE
        )
        val privateCreator = PublicProfile(
            userId = "u_private",
            displayName = "Liam Private",
            username = "liam.priv",
            photosVisibility = VisibilityLevel.FOLLOWERS_ONLY,
            videosVisibility = VisibilityLevel.FOLLOWERS_ONLY
        )

        val followingSet = mutableStateOf(emptySet<String>())

        val publicPhotoPosts = (1..4).map { idx ->
            FeedPost(
                id = "fp_pub_$idx",
                userId = publicCreator.userId,
                authorName = publicCreator.displayName,
                caption = "Shibuya sunset #$idx",
                mediaType = "PHOTO",
                mediaDataUrl = "https://example.com/photo_$idx.jpg",
                createdAt = Timestamp(100L + idx, 0)
            )
        }
        val privatePhotoPost = FeedPost(
            id = "fp_priv_1",
            userId = privateCreator.userId,
            authorName = privateCreator.displayName,
            caption = "Followers only photo",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/private.jpg",
            createdAt = Timestamp(200L, 0)
        )
        val publicReel = VideoPost(
            id = "reel_pub_1",
            userId = publicCreator.userId,
            authorName = publicCreator.displayName,
            caption = "Night neon walk",
            mediaDataUrl = "https://example.com/reel_1.mp4",
            thumbnailDataUrl = "https://example.com/reel_thumb_1.jpg",
            mediaDurationSec = 14L,
            createdAt = Timestamp(210L, 0)
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    ExploreSearchScreen(
                        currentUserId = "me_1",
                        myProfile = PublicProfile(
                            userId = "me_1",
                            displayName = "Me",
                            interests = listOf("Photography")
                        ),
                        searchableProfiles = listOf(
                            DiscoveryCandidate(
                                profile = publicCreator,
                                distanceKm = 12.0,
                                sharedInterests = listOf("Photography")
                            ),
                            DiscoveryCandidate(profile = privateCreator, distanceKm = 5.0)
                        ),
                        feedPosts = publicPhotoPosts + privatePhotoPost,
                        videoPosts = listOf(publicReel),
                        profilesByUid = mapOf(
                            publicCreator.userId to publicCreator,
                            privateCreator.userId to privateCreator
                        ),
                        isFollowingUid = { it in followingSet.value },
                        onToggleFollow = { target ->
                            followingSet.value = if (target.userId in followingSet.value) {
                                followingSet.value - target.userId
                            } else {
                                followingSet.value + target.userId
                            }
                        },
                        onOpenUserProfile = {},
                        onToggleFeedPostLike = { _, _ -> },
                        onToggleFeedPostSave = { _, _ -> },
                        resolveFeedPostVideoFile = { Result.failure(IllegalStateException("none")) }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Recommended accounts strip + Follow action
        composeTestRule.onNodeWithTag("explore_recommended_section").assertIsDisplayed()
        composeTestRule.onNodeWithTag("explore_recommended_card_${publicCreator.userId}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("explore_recommended_follow_${publicCreator.userId}").performClick()
        composeTestRule.waitForIdle()
        assertTrue(publicCreator.userId in followingSet.value)

        // Private post from unfollowed private creator is hidden from public discovery
        composeTestRule.onNodeWithTag("explore_grid_tile_feed_fp_pub_1").assertIsDisplayed()

        // Two-column square thumbnail grid: equal width/height, two tiles per row
        val firstTile = composeTestRule.onNodeWithTag("explore_grid_tile_feed_fp_pub_1")
            .fetchSemanticsNode().boundsInRoot
        val secondTile = composeTestRule.onNodeWithTag("explore_grid_tile_feed_fp_pub_2")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Thumbnails must be square, got ${firstTile.width}x${firstTile.height}",
            abs(firstTile.width - firstTile.height) < 1f
        )
        assertEquals("Thumbnails in a row must share a top edge", firstTile.top, secondTile.top, 1f)
        assertTrue(
            "Second thumbnail must sit in the right-hand column",
            secondTile.left >= firstTile.right
        )

        composeTestRule.onNodeWithTag("explore_grid_list")
            .performScrollToNode(hasTestTag("explore_grid_tile_reel_reel_pub_1"))
        composeTestRule.onNodeWithTag("explore_grid_tile_reel_reel_pub_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("explore_grid_tile_feed_fp_priv_1").assertDoesNotExist()

        // Filter to Reels only
        composeTestRule.onNodeWithTag("explore_filter_reels").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("explore_grid_tile_reel_reel_pub_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("explore_grid_tile_feed_fp_pub_1").assertDoesNotExist()

        // Filter back to Photos only
        composeTestRule.onNodeWithTag("explore_filter_photos").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("explore_grid_list")
            .performScrollToNode(hasTestTag("explore_grid_tile_feed_fp_pub_1"))
        composeTestRule.onNodeWithTag("explore_grid_tile_feed_fp_pub_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("explore_grid_tile_reel_reel_pub_1").assertDoesNotExist()
    }

    @Test
    fun exploreSearchScreen_searchesUsersByHandleAndPostsAndOpensFullScreenMode() {
        val creator = PublicProfile(
            userId = "u_creator",
            displayName = "Mateo Silva",
            username = "mateo_surf"
        )
        val likedPhoto = mutableStateOf(false)
        val savedPhoto = mutableStateOf(false)
        val savedReel = mutableStateOf(false)
        val followed = mutableStateOf(false)
        var openedProfileUid: String? = null

        val photoPost = FeedPost(
            id = "fp_surf",
            userId = creator.userId,
            authorName = creator.displayName,
            caption = "Atlantic dawn surf session",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/surf.jpg",
            likedByUids = emptyList(),
            savedByUids = emptyList(),
            createdAt = Timestamp(300L, 0)
        )
        val reelPost = VideoPost(
            id = "reel_surf",
            userId = creator.userId,
            authorName = creator.displayName,
            caption = "Ocean barrel clip",
            mediaDataUrl = "https://example.com/surf.mp4",
            thumbnailDataUrl = "https://example.com/surf_thumb.jpg",
            mediaDurationSec = 9L,
            createdAt = Timestamp(310L, 0)
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    ExploreSearchScreen(
                        currentUserId = "me_1",
                        myProfile = PublicProfile(userId = "me_1", displayName = "Me"),
                        searchableProfiles = listOf(DiscoveryCandidate(profile = creator, distanceKm = 8.0)),
                        feedPosts = listOf(
                            photoPost.copy(
                                likedByUids = if (likedPhoto.value) listOf("me_1") else emptyList(),
                                savedByUids = if (savedPhoto.value) listOf("me_1") else emptyList()
                            )
                        ),
                        videoPosts = listOf(
                            reelPost.copy(
                                savedByUids = if (savedReel.value) listOf("me_1") else emptyList()
                            )
                        ),
                        profilesByUid = mapOf(creator.userId to creator),
                        isFollowingUid = { followed.value },
                        onToggleFollow = { followed.value = !followed.value },
                        onOpenUserProfile = { openedProfileUid = it },
                        onToggleFeedPostLike = { _, curr -> likedPhoto.value = !curr },
                        onToggleFeedPostSave = { _, curr -> savedPhoto.value = !curr },
                        onToggleVideoPostSave = { _, curr -> savedReel.value = !curr },
                        observeFeedComments = { flowOf(listOf(FeedComment(id = "c1", authorName = "Fan", text = "Awesome wave!"))) },
                        resolveFeedPostVideoFile = { Result.failure(IllegalStateException("none")) },
                        resolveVideoPostFile = { Result.failure(IllegalStateException("none")) }
                    )
                }
            }
        }

        // Search by @username
        composeTestRule.onNodeWithTag("explore_search_input").performTextInput("@mateo_surf")
        waitForTag("explore_user_row_${creator.userId}")
        composeTestRule.onNodeWithTag("explore_user_row_${creator.userId}").assertIsDisplayed()
        composeTestRule.onNode(
            androidx.compose.ui.test.hasText("@mateo_surf") and
                androidx.compose.ui.test.hasAnyAncestor(hasTestTag("explore_user_row_${creator.userId}")),
            useUnmergedTree = true
        ).assertIsDisplayed()

        // Clear and search by post caption keyword
        composeTestRule.onNodeWithTag("explore_search_clear").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("explore_search_input").performTextInput("Atlantic")
        // Wait for the debounced query to actually filter the reels out of the grid.
        composeTestRule.waitUntil(3_000) {
            composeTestRule.onAllNodesWithTag("explore_grid_tile_reel_reel_surf")
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeTestRule.onNodeWithTag("explore_grid_tile_feed_fp_surf").assertIsDisplayed()

        // Tapping a thumbnail opens the full post in the feed card (complete-image framing)
        composeTestRule.onNodeWithTag("explore_grid_tile_feed_fp_surf").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_post_detail").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feed_post_media_fp_surf").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feed_comment_button_fp_surf").assertIsDisplayed()
        // Caption is part of the full card (below a tall photo it is reachable by scrolling).
        composeTestRule.onNodeWithText("Atlantic dawn surf session", substring = true).assertExists()

        composeTestRule.onNodeWithTag("feed_like_button_fp_surf").performClick()
        composeTestRule.onNodeWithTag("feed_save_button_fp_surf").performClick()
        composeTestRule.onNodeWithTag("post_follow_btn_fp_surf").performClick()
        composeTestRule.waitForIdle()
        assertTrue(likedPhoto.value)
        assertTrue(savedPhoto.value)
        assertTrue(followed.value)

        // Close the post, clear search, open Reel in full-screen mode, test Save & Author click
        composeTestRule.onNodeWithTag("discover_post_detail_close").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_post_detail").assertDoesNotExist()

        composeTestRule.onNodeWithTag("explore_search_clear").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("explore_grid_list")
            .performScrollToNode(hasTestTag("explore_grid_tile_reel_reel_surf"))
        composeTestRule.onNodeWithTag("explore_grid_tile_reel_reel_surf").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("explore_fullscreen_viewer").assertIsDisplayed()
        composeTestRule.onNodeWithTag("explore_fullscreen_mute").assertIsDisplayed()
        composeTestRule.onNodeWithTag("explore_fullscreen_save").performClick()
        composeTestRule.waitForIdle()
        assertTrue(savedReel.value)

        composeTestRule.onNodeWithTag("explore_fullscreen_author").performClick()
        composeTestRule.waitForIdle()
        assertEquals(creator.userId, openedProfileUid)
        assertFalse(composeTestRule.onNodeWithTag("explore_fullscreen_viewer").let {
            runCatching { it.assertIsDisplayed(); true }.getOrDefault(false)
        })
    }
}

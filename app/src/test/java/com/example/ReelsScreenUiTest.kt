package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.example.model.PublicProfile
import com.example.model.VideoPost
import com.example.ui.screens.VideoFeedScreen
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ReelsScreenUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun videoFeedScreen_supportsVerticalSwipeLikeCommentSaveFollowAndMute() {
        // The active Reel intentionally has an infinite rotating artwork animation.
        // Freeze the Compose test clock so Espresso can become idle deterministically.
        composeTestRule.mainClock.autoAdvance = false
        val creator1 = PublicProfile(
            userId = "creator_1",
            displayName = "Elena Vance",
            username = "elena.v",
            country = "United Kingdom"
        )
        val creator2 = PublicProfile(
            userId = "creator_2",
            displayName = "Mateo Silva",
            username = "mateo.films",
            country = "Spain"
        )
        val reel1 = VideoPost(
            id = "reel_a",
            userId = creator1.userId,
            authorName = creator1.displayName,
            caption = "Morning coffee run through Soho #london #reels",
            mediaDurationSec = 12L,
            likedByUids = emptyList(),
            savedByUids = emptyList(),
            commentCount = 4L,
            createdAt = Timestamp(500L, 0)
        )
        val reel2 = VideoPost(
            id = "reel_b",
            userId = creator2.userId,
            authorName = creator2.displayName,
            caption = "Golden hour skate session",
            mediaDurationSec = 18L,
            likedByUids = listOf("other_1"),
            savedByUids = emptyList(),
            commentCount = 9L,
            createdAt = Timestamp(400L, 0)
        )

        val reelsState = mutableStateOf(listOf(reel1, reel2))
        val followingState = mutableStateOf(setOf<String>())
        var commentsOpened = false

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    VideoFeedScreen(
                        videoPosts = reelsState.value,
                        currentUserId = "me_1",
                        profilesByUid = mapOf(
                            creator1.userId to creator1,
                            creator2.userId to creator2
                        ),
                        resolveVideoFile = { Result.failure(IllegalStateException("Offline test")) },
                        onPublishVideoPost = { _, _ -> },
                        onToggleLike = { postId, currentlyLiked ->
                            reelsState.value = reelsState.value.map { post ->
                                if (post.id == postId) {
                                    post.copy(
                                        likedByUids = if (currentlyLiked) {
                                            post.likedByUids - "me_1"
                                        } else {
                                            post.likedByUids + "me_1"
                                        }
                                    )
                                } else post
                            }
                        },
                        onToggleSave = { postId, currentlySaved ->
                            reelsState.value = reelsState.value.map { post ->
                                if (post.id == postId) {
                                    post.copy(
                                        savedByUids = if (currentlySaved) {
                                            post.savedByUids - "me_1"
                                        } else {
                                            post.savedByUids + "me_1"
                                        }
                                    )
                                } else post
                            }
                        },
                        onDeletePost = {},
                        onOpenAuthorProfile = {},
                        onBack = {},
                        isFollowingUid = { uid -> uid in followingState.value },
                        onToggleFollow = { uid ->
                            followingState.value = if (uid in followingState.value) {
                                followingState.value - uid
                            } else {
                                followingState.value + uid
                            }
                        },
                        onAddComment = { _, _, _ -> commentsOpened = true }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Username, display name, caption, Follow button, and action rail render on Reel 1
        composeTestRule.onNodeWithTag("reel_page_reel_a").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("@elena.v", substring = true)[0].assertIsDisplayed()
        composeTestRule.onNodeWithText("Morning coffee run through Soho #london #reels").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reel_follow_btn_reel_a").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reel_like_btn_reel_a").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reel_comment_btn_reel_a").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reel_share_btn_reel_a").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reel_save_btn_reel_a").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reel_mute_btn_reel_a").assertIsDisplayed()
        composeTestRule.onNodeWithText("4").assertIsDisplayed()

        // Toggle Follow -> updates to Following
        composeTestRule.onNodeWithTag("reel_follow_btn_reel_a").performClick()
        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()
        assertTrue(creator1.userId in followingState.value)
        composeTestRule.onNodeWithText("Following").assertIsDisplayed()

        // Toggle Like -> updates likedByUids
        composeTestRule.onNodeWithTag("reel_like_btn_reel_a").performClick()
        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()
        assertTrue("me_1" in reelsState.value.first().likedByUids)

        // Toggle Save -> updates savedByUids and label becomes Saved
        composeTestRule.onAllNodesWithText("Save")[0].assertIsDisplayed()
        composeTestRule.onNodeWithTag("reel_save_btn_reel_a").performClick()
        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()
        assertTrue("me_1" in reelsState.value.first().savedByUids)
        composeTestRule.onNodeWithText("Saved").assertIsDisplayed()

        // Toggle Mute / Unmute
        composeTestRule.onNodeWithTag("reel_mute_btn_reel_a").performClick()
        // The feedback pill is intentionally transient; do not wait for all
        // idling work because that advances its 1.1s dismissal delay.
        composeTestRule.mainClock.advanceTimeBy(200L)
        composeTestRule.onNodeWithTag("reels_mute_status_pill").assertIsDisplayed()

        // Swipe vertically to next Reel
        composeTestRule.onNodeWithTag("reels_vertical_pager").performTouchInput {
            swipeUp()
        }
        composeTestRule.mainClock.advanceTimeBy(700L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("reel_page_reel_b").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("@mateo.films", substring = true)[0].assertIsDisplayed()
        composeTestRule.onNodeWithText("Golden hour skate session").assertIsDisplayed()
        assertFalse(commentsOpened)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w900dp-h640dp-xxhdpi")
    fun videoFeedScreen_enforces9By16StageOnWideLandscapeViewport() {
        // Prevent the active Reel's intentional infinite rotation from blocking Espresso idleness.
        composeTestRule.mainClock.autoAdvance = false
        val reel = VideoPost(
            id = "reel_wide",
            userId = "creator_1",
            authorName = "Elena Vance",
            caption = "Wide screen 9:16 framing check",
            mediaDurationSec = 10L
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(900.dp, 640.dp)) {
                    VideoFeedScreen(
                        videoPosts = listOf(reel),
                        currentUserId = "me_1",
                        resolveVideoFile = { Result.failure(IllegalStateException("Offline test")) },
                        onPublishVideoPost = { _, _ -> },
                        onToggleLike = { _, _ -> },
                        onDeletePost = {},
                        onOpenAuthorProfile = {},
                        onBack = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        val bounds = composeTestRule.onNodeWithTag("reel_page_reel_wide")
            .fetchSemanticsNode().boundsInRoot
        val ratio = bounds.width / bounds.height
        assertTrue(
            "Expected 9:16 aspect ratio (~0.5625) on wide viewport, got $ratio (${bounds.width}x${bounds.height})",
            abs(ratio - (9f / 16f)) < 0.02f
        )
    }
}

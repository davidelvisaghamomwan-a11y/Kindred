package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.example.model.PublicProfile
import com.example.model.StoryHighlight
import com.example.model.StoryItem
import com.example.ui.components.HighlightViewerDialog
import com.example.ui.components.StoriesTrayRow
import com.example.ui.components.StoryHighlightsSection
import com.example.ui.components.StoryViewerDialog
import com.example.ui.components.orderStoriesGroupedByAuthor
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class StoryViewerAndExpiryTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun storyViewer_showsPinnedReplyBarAndReactionsForOtherUsersStoryWithoutViewCount() {
        composeTestRule.mainClock.autoAdvance = false
        val otherStory = StoryItem(
            id = "story_other_1",
            userId = "user_other",
            authorName = "Maya Lin",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/tall_story.jpg",
            caption = "Golden hour",
            viewerUids = listOf("user_other", "me_1", "user_3"),
            expiresAtMs = System.currentTimeMillis() + 36_000_000L
        )
        var sentReplyRecipient: String? = null
        var sentReplyText: String? = null

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryViewerDialog(
                        stories = listOf(otherStory),
                        initialIndex = 0,
                        currentUserId = "me_1",
                        profilesByUid = mapOf(
                            "user_other" to PublicProfile(userId = "user_other", displayName = "Maya Lin")
                        ),
                        resolveVideoFile = { Result.failure(IllegalStateException("Unused")) },
                        onMarkViewed = {},
                        onDeleteStory = {},
                        onOpenAuthorProfile = {},
                        onReplyToStory = { authorUid, replyText ->
                            sentReplyRecipient = authorUid
                            sentReplyText = replyText
                        },
                        onDismiss = {}
                    )
                }
            }
        }

        composeTestRule.mainClock.advanceTimeBy(100)

        composeTestRule.onNodeWithTag("story_viewer_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_media_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_bottom_controls_bar").assertIsDisplayed()
        composeTestRule.onNodeWithText("Send message").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_reply_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_reply_send_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_quick_reaction_❤️").assertIsDisplayed()

        // Verify media container is strictly above the pinned bottom controls bar (no overlap)
        val mediaBounds = composeTestRule.onNodeWithTag("story_media_container")
            .fetchSemanticsNode().boundsInRoot
        val bottomBarBounds = composeTestRule.onNodeWithTag("story_bottom_controls_bar")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Media container bottom (${mediaBounds.bottom}) must not overlap bottom controls top (${bottomBarBounds.top})",
            mediaBounds.bottom <= bottomBarBounds.top + 1f
        )

        // View count must NOT be displayed when viewing another user's story
        assertEquals(
            0,
            composeTestRule.onAllNodesWithTag("story_viewer_list_trigger").fetchSemanticsNodes().size
        )
        assertEquals(
            0,
            composeTestRule.onAllNodesWithTag("story_owner_view_count_header").fetchSemanticsNodes().size
        )
        assertEquals(
            0,
            composeTestRule.onAllNodesWithText("3 views").fetchSemanticsNodes().size
        )

        // Verify quick emoji reaction triggers callback and feedback pill
        composeTestRule.onNodeWithTag("story_quick_reaction_🔥").performClick()
        composeTestRule.mainClock.advanceTimeBy(80)
        assertEquals("user_other", sentReplyRecipient)
        assertEquals("🔥", sentReplyText)
        composeTestRule.onNodeWithTag("story_reply_feedback_pill").assertIsDisplayed()

        // Verify typing and sending a reply works
        composeTestRule.onNodeWithTag("story_reply_input").performTextInput("Love this shot!")
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.onNodeWithTag("story_reply_send_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(50)

        assertEquals("user_other", sentReplyRecipient)
        assertEquals("Love this shot!", sentReplyText)
    }

    @Test
    fun storyViewer_autoAdvancesBetweenStoriesAfterFiveSeconds() {
        composeTestRule.mainClock.autoAdvance = false
        val nowMs = System.currentTimeMillis()
        val firstStory = StoryItem(
            id = "s_auto_1",
            userId = "u_alice",
            authorName = "Alice",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/1.jpg",
            caption = "First Slide",
            expiresAtMs = nowMs + 36_000_000L
        )
        val secondStory = StoryItem(
            id = "s_auto_2",
            userId = "u_bob",
            authorName = "Bob",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/2.jpg",
            caption = "Second Slide",
            expiresAtMs = nowMs + 36_000_000L
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryViewerDialog(
                        stories = listOf(firstStory, secondStory),
                        initialIndex = 0,
                        currentUserId = "me_1",
                        resolveVideoFile = { Result.failure(IllegalStateException("Unused")) },
                        onMarkViewed = {},
                        onDeleteStory = {},
                        onOpenAuthorProfile = {},
                        onReplyToStory = { _, _ -> },
                        onDismiss = {}
                    )
                }
            }
        }

        composeTestRule.mainClock.advanceTimeBy(150)
        composeTestRule.onNodeWithText("First Slide").assertIsDisplayed()

        composeTestRule.mainClock.advanceTimeBy(5_150)
        composeTestRule.onNodeWithText("Second Slide").assertIsDisplayed()
    }

    @Test
    fun storyViewer_showsViewCountInsteadOfReplyBarForOwnStory() {
        composeTestRule.mainClock.autoAdvance = false
        val ownStory = StoryItem(
            id = "story_mine_1",
            userId = "me_1",
            authorName = "Me",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/my_story.jpg",
            viewerUids = listOf("me_1", "friend_2"),
            expiresAtMs = System.currentTimeMillis() + 36_000_000L
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryViewerDialog(
                        stories = listOf(ownStory),
                        initialIndex = 0,
                        currentUserId = "me_1",
                        resolveVideoFile = { Result.failure(IllegalStateException("Unused")) },
                        onMarkViewed = {},
                        onDeleteStory = {},
                        onOpenAuthorProfile = {},
                        onReplyToStory = { _, _ -> },
                        onDismiss = {}
                    )
                }
            }
        }

        composeTestRule.mainClock.advanceTimeBy(100)

        composeTestRule.onNodeWithTag("story_owner_view_count_header", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_viewer_list_trigger").assertIsDisplayed()
        composeTestRule.onNodeWithText("2 views").assertIsDisplayed()

        assertEquals(
            0,
            composeTestRule.onAllNodesWithTag("story_reply_input").fetchSemanticsNodes().size
        )
        assertEquals(
            0,
            composeTestRule.onAllNodesWithTag("story_quick_reaction_❤️").fetchSemanticsNodes().size
        )
    }

    @Test
    fun storiesTray_rendersHorizontalGradientRingsAndFiltersExpiredStoriesWhenOrdered() {
        val nowMs = 1_750_000_000_000L
        val myStory = StoryItem(
            id = "my_1",
            userId = "me_1",
            authorName = "Me",
            createdAt = Timestamp(Date(nowMs - 600_000L)),
            expiresAtMs = nowMs + 80_000_000L
        )
        val seenAuthorStory = StoryItem(
            id = "seen_1",
            userId = "u_seen",
            authorName = "Alex",
            viewerUids = listOf("u_seen", "me_1"),
            createdAt = Timestamp(Date(nowMs - 100_000L)),
            expiresAtMs = nowMs + 80_000_000L
        )
        val unseenAuthorOlder = StoryItem(
            id = "unseen_old",
            userId = "u_unseen",
            authorName = "Maya",
            viewerUids = listOf("u_unseen"),
            createdAt = Timestamp(Date(nowMs - 500_000L)),
            expiresAtMs = nowMs + 80_000_000L
        )
        val unseenAuthorNewer = StoryItem(
            id = "unseen_new",
            userId = "u_unseen",
            authorName = "Maya",
            viewerUids = listOf("u_unseen"),
            createdAt = Timestamp(Date(nowMs - 200_000L)),
            expiresAtMs = nowMs + 80_000_000L
        )
        val expiredStory = StoryItem(
            id = "exp_story",
            userId = "u_exp",
            authorName = "Expired",
            createdAt = Timestamp(Date(nowMs - StoryItem.STORY_TTL_MS - 10_000L)),
            expiresAtMs = nowMs - 10_000L
        )

        val ordered = orderStoriesGroupedByAuthor(
            stories = listOf(seenAuthorStory, unseenAuthorNewer, expiredStory, myStory, unseenAuthorOlder),
            currentUserId = "me_1",
            nowMs = nowMs
        )

        // Expired excluded; mine first; unseen author grouped chronologically; seen author last
        assertEquals(
            listOf("my_1", "unseen_old", "unseen_new", "seen_1"),
            ordered.map { it.id }
        )

        var openedIndex = -1
        composeTestRule.setContent {
            MaterialTheme {
                StoriesTrayRow(
                    myProfile = PublicProfile(userId = "me_1", displayName = "Me"),
                    stories = ordered,
                    currentUserId = "me_1",
                    onOpenStory = { openedIndex = it },
                    onPostPhotoStory = { _, _, cb -> cb(true) },
                    onPostVideoStory = { _, _, cb -> cb(true) }
                )
            }
        }

        composeTestRule.onNodeWithTag("stories_tray_row").assertIsDisplayed()
        composeTestRule.onNodeWithTag("add_story_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("your_story_plus_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_ring_unseen_old").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_ring_seen_1").assertIsDisplayed()

        composeTestRule.onNodeWithTag("story_ring_unseen_old").performClick()
        assertEquals(1, openedIndex)
    }

    @Test
    fun storyHighlights_displaysOnProfileAndPlaysHighlightItemsIncludingVideoResolution() {
        composeTestRule.mainClock.autoAdvance = false
        val photoItem = StoryItem(
            id = "hl_item_1",
            userId = "me_1",
            authorName = "Me",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/summer.jpg",
            caption = "Beach Day"
        )
        val videoItem = StoryItem(
            id = "hl_item_2",
            userId = "me_1",
            authorName = "Me",
            mediaType = "VIDEO",
            thumbnailDataUrl = "https://example.com/surf_thumb.jpg",
            caption = "Surf Clip"
        )
        val highlight = StoryHighlight(
            id = "hl_summer",
            userId = "me_1",
            title = "Summer",
            storyItems = listOf(photoItem, videoItem)
        )
        var createClicked = false
        var videoResolveCalledForId: String? = null

        composeTestRule.setContent {
            MaterialTheme {
                val openedHighlightState = androidx.compose.runtime.remember {
                    androidx.compose.runtime.mutableStateOf<StoryHighlight?>(null)
                }
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryHighlightsSection(
                        highlights = listOf(highlight),
                        isOwner = true,
                        onOpenHighlight = { openedHighlightState.value = it },
                        onOpenCreateHighlight = { createClicked = true },
                        compactInstagramStyle = true
                    )
                    openedHighlightState.value?.let { openedHighlight ->
                        HighlightViewerDialog(
                            highlight = openedHighlight,
                            isOwner = true,
                            onDismiss = { openedHighlightState.value = null },
                            resolveVideoFile = { story ->
                                videoResolveCalledForId = story.id
                                Result.failure<File>(IllegalStateException("Offline test"))
                            }
                        )
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("story_highlights_section").assertIsDisplayed()
        composeTestRule.onNodeWithTag("highlight_bubble_hl_summer").assertIsDisplayed()
        composeTestRule.onNodeWithTag("create_highlight_bubble").assertIsDisplayed()

        composeTestRule.onNodeWithTag("create_highlight_bubble").performClick()
        assertTrue(createClicked)

        composeTestRule.onNodeWithTag("highlight_bubble_hl_summer").performClick()
        composeTestRule.mainClock.advanceTimeBy(150)

        composeTestRule.onNodeWithTag("highlight_viewer_dialog").assertIsDisplayed()
        assertEquals(2, composeTestRule.onAllNodesWithText("Summer").fetchSemanticsNodes().size)
        composeTestRule.onNodeWithText("1 of 2").assertIsDisplayed()
        composeTestRule.onNodeWithText("Beach Day").assertIsDisplayed()

        // Auto-advance after 5 seconds to the second item (video highlight item)
        composeTestRule.mainClock.advanceTimeBy(5_150)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("2 of 2").assertIsDisplayed()
        composeTestRule.onNodeWithText("Surf Clip").assertIsDisplayed()
        assertEquals("hl_item_2", videoResolveCalledForId)
    }

    @Test
    fun storyExpiration_detects24HourBoundaryAcrossTimestampsAndRemainingTtl() {
        val nowMs = 1_750_000_000_000L
        val activeStory = StoryItem(
            id = "active_1",
            userId = "u1",
            expiresAt = Timestamp(Date(nowMs + 3_600_000L)),
            expiresAtMs = nowMs + 3_600_000L
        )
        assertFalse(activeStory.isExpiredAt(nowMs))
        assertEquals(3_600_000L, activeStory.remainingTtlMs(nowMs))

        val expiredByTimestamp = StoryItem(
            id = "exp_1",
            userId = "u1",
            expiresAt = Timestamp(Date(nowMs - 1_000L)),
            expiresAtMs = nowMs - 1_000L
        )
        assertTrue(expiredByTimestamp.isExpiredAt(nowMs))
        assertEquals(0L, expiredByTimestamp.remainingTtlMs(nowMs))

        val expiredByCreatedAtFallback = StoryItem(
            id = "exp_2",
            userId = "u1",
            expiresAt = null,
            expiresAtMs = 0L,
            createdAt = Timestamp(Date(nowMs - StoryItem.STORY_TTL_MS - 500L))
        )
        assertTrue(expiredByCreatedAtFallback.isExpiredAt(nowMs))
        assertEquals(0L, expiredByCreatedAtFallback.remainingTtlMs(nowMs))

        val freshByCreatedAtFallback = StoryItem(
            id = "fresh_2",
            userId = "u1",
            expiresAt = null,
            expiresAtMs = 0L,
            createdAt = Timestamp(Date(nowMs - 60_000L))
        )
        assertFalse(freshByCreatedAtFallback.isExpiredAt(nowMs))
        assertEquals(StoryItem.STORY_TTL_MS - 60_000L, freshByCreatedAtFallback.remainingTtlMs(nowMs))
    }

    @Test
    fun storyViewer_preventsReplyToExpiredStoryAndShowsCorrectPlaceholder() {
        composeTestRule.mainClock.autoAdvance = false
        val nowMs = System.currentTimeMillis()
        val expiredStory = StoryItem(
            id = "story_expired_1",
            userId = "user_other",
            authorName = "Maya Lin",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/expired.jpg",
            expiresAtMs = nowMs - 1000L
        )
        var replyInvoked = false

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryViewerDialog(
                        stories = listOf(expiredStory),
                        initialIndex = 0,
                        currentUserId = "me_1",
                        resolveVideoFile = { Result.failure(IllegalStateException("Unused")) },
                        onMarkViewed = {},
                        onDeleteStory = {},
                        onOpenAuthorProfile = {},
                        onReplyToStory = { _, _ -> replyInvoked = true },
                        onDismiss = {}
                    )
                }
            }
        }

        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithText("Send message").assertIsDisplayed()

        composeTestRule.onNodeWithTag("story_reply_input").performTextInput("You are beautiful ❤️")
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.onNodeWithTag("story_reply_send_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(50)

        assertFalse("Reply must not be sent for expired story", replyInvoked)
        composeTestRule.onNodeWithText("Cannot reply to expired story").assertIsDisplayed()
    }
}

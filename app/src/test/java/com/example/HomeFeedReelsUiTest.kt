package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.KindredConstants
import com.example.model.PublicProfile
import com.example.model.VideoPost
import com.example.ui.components.InstagramFeedPostCard
import com.example.ui.screens.HomeFeedScreen
import com.google.firebase.Timestamp
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class HomeFeedReelsUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun homeFeedScreen_displaysOtherUsersReelVideoPictureAndTextPost() {
        val currentUser = PublicProfile(userId = "me_1", displayName = "Me")
        val otherUser = PublicProfile(
            userId = "user_2",
            displayName = "Elena Vance",
            cityLabel = "London",
            country = "United Kingdom"
        )

        val picturePost = FeedPost(
            id = "pic_1",
            userId = otherUser.userId,
            authorName = otherUser.displayName,
            caption = "Sunset by the Thames #london",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/photo.jpg",
            createdAt = Timestamp(400L, 0)
        )
        val otherReel = VideoPost(
            id = "reel_1",
            userId = otherUser.userId,
            authorName = otherUser.displayName,
            caption = "City walk reel #reels",
            mediaDurationSec = 14L,
            createdAt = Timestamp(300L, 0)
        )
        val videoPost = FeedPost(
            id = "vid_1",
            userId = otherUser.userId,
            authorName = otherUser.displayName,
            caption = "Night lights video clip",
            mediaType = "VIDEO",
            mediaDurationSec = 10L,
            createdAt = Timestamp(200L, 0)
        )
        val textPost = FeedPost(
            id = "txt_1",
            userId = otherUser.userId,
            authorName = otherUser.displayName,
            caption = "Coffee spot recommendations?",
            mediaType = "TEXT",
            createdAt = Timestamp(100L, 0)
        )

        var openedReelId: String? = null
        var likedReelId: String? = null
        var likedFeedPostId: String? = null
        var likedFeedPostCurrentState: Boolean? = null

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    HomeFeedScreen(
                        myProfile = currentUser,
                        currentUserId = currentUser.userId,
                        feedPosts = listOf(picturePost, videoPost, textPost),
                        videoPosts = listOf(otherReel),
                        profilesByUid = mapOf(
                            currentUser.userId to currentUser,
                            otherUser.userId to otherUser
                        ),
                        onToggleFeedPostLike = { postId, currentlyLiked ->
                            likedFeedPostId = postId
                            likedFeedPostCurrentState = currentlyLiked
                        },
                        onToggleVideoPostLike = { postId, _ -> likedReelId = postId },
                        onOpenReelInVideoFeed = { reelId -> openedReelId = reelId }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Picture post at top & its like button
        composeTestRule.onNodeWithTag("feed_post_card_pic_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feed_like_button_pic_1").performClick()
        composeTestRule.waitForIdle()
        assertEquals("pic_1", likedFeedPostId)
        assertEquals(false, likedFeedPostCurrentState)

        // Suggested Reels shelf appears right under first post showing other user's reel
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("home_suggested_reels_shelf"))
        composeTestRule.onNodeWithTag("home_suggested_reels_shelf").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_shelf_reel_reel_1").assertIsDisplayed()

        // Inline Reel card in Home timeline
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("home_reel_card_reel_1"))
        composeTestRule.onNodeWithTag("home_reel_card_reel_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("home_reel_like_reel_1"))
        composeTestRule.onNodeWithTag("home_reel_like_reel_1").performClick()
        composeTestRule.waitForIdle()
        assertEquals("reel_1", likedReelId)

        // Video post and Text post in Home timeline
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("feed_post_card_vid_1"))
        composeTestRule.onNodeWithTag("feed_post_card_vid_1").assertIsDisplayed()

        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("feed_post_card_txt_1"))
        composeTestRule.onNodeWithTag("feed_post_card_txt_1").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Coffee spot recommendations?", substring = true)[0].assertIsDisplayed()

        // Clicking Suggested Reel shelf card opens full-screen Reels at that reel
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("home_suggested_reels_shelf"))
        composeTestRule.onNodeWithTag("home_shelf_reel_reel_1").performClick()
        assertEquals("reel_1", openedReelId)
    }

    @Test
    fun homeFeedScreen_deletingOwnPostRemovesItImmediatelyAfterConfirm() {
        val currentUser = PublicProfile(userId = "me_1", displayName = "Me")
        val myPost = FeedPost(
            id = "my_post_doc_1",
            postId = "my_post_doc_1",
            userId = currentUser.userId,
            authorName = currentUser.displayName,
            caption = "Temporary update",
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/update.jpg",
            createdAt = Timestamp(500L, 0)
        )
        val postsState = androidx.compose.runtime.mutableStateOf(listOf(myPost))
        var deletedPostId: String? = null

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    HomeFeedScreen(
                        myProfile = currentUser,
                        currentUserId = currentUser.userId,
                        feedPosts = postsState.value,
                        profilesByUid = mapOf(currentUser.userId to currentUser),
                        onDeleteFeedPost = { postId ->
                            deletedPostId = postId
                            postsState.value = postsState.value.filterNot { it.id == postId }
                        }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("feed_post_card_${myPost.id}").assertIsDisplayed()

        composeTestRule.onNodeWithContentDescription("Post options").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText("Delete Post")[0].performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("confirm_delete_post_${myPost.id}").performClick()
        composeTestRule.waitForIdle()

        assertEquals(myPost.id, deletedPostId)
        composeTestRule.onAllNodesWithText("Temporary update").let { nodes ->
            org.junit.Assert.assertEquals(0, nodes.fetchSemanticsNodes().size)
        }
    }

    @Test
    fun homeFeedScreen_triggersRefreshFeedWhenOpened() {
        val currentUser = PublicProfile(userId = "me_1", displayName = "Me")
        var refreshCalled = false

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    HomeFeedScreen(
                        myProfile = currentUser,
                        currentUserId = currentUser.userId,
                        onRefreshFeed = { refreshCalled = true }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        org.junit.Assert.assertTrue("Feed should be refreshed automatically when opening screen", refreshCalled)
    }

    @Test
    fun feedPost_singleTapLikesAndSecondTapUnlikes_andVideoUses4By5Ratio() {
        assertEquals(1080, KindredConstants.FEED_VIDEO_WIDTH)
        assertEquals(1350, KindredConstants.FEED_VIDEO_HEIGHT)
        assertEquals(4f / 5f, KindredConstants.FEED_VIDEO_ASPECT_RATIO, 0.0001f)

        val currentUser = PublicProfile(userId = "me_1", displayName = "Me")
        val initialVideoPost = FeedPost(
            id = "vid_feed_45",
            userId = "author_2",
            authorName = "Maya",
            caption = "Portrait 4:5 video",
            mediaType = "VIDEO",
            likedByUids = emptyList(),
            createdAt = Timestamp(500L, 0)
        )
        val postState = androidx.compose.runtime.mutableStateOf(initialVideoPost)

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    InstagramFeedPostCard(
                        post = postState.value,
                        authorProfile = PublicProfile(userId = "author_2", displayName = "Maya"),
                        currentUserId = currentUser.userId,
                        resolveVideoFile = { Result.failure(IllegalStateException("none")) },
                        onToggleLike = {
                            val liked = currentUser.userId in postState.value.likedByUids
                            postState.value = postState.value.copy(
                                likedByUids = if (liked) {
                                    postState.value.likedByUids - currentUser.userId
                                } else {
                                    postState.value.likedByUids + currentUser.userId
                                }
                            )
                        },
                        onToggleSave = {},
                        onOpenComments = {},
                        onDeletePost = {},
                        onOpenAuthor = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Verify 4:5 (1080x1350) full-width aspect ratio on feed post video container
        val bounds = composeTestRule.onNodeWithTag("feed_post_media_${initialVideoPost.id}")
            .fetchSemanticsNode().boundsInRoot
        val ratio = bounds.width / bounds.height
        assertTrue(
            "Expected 4:5 aspect ratio (0.8), got $ratio (${bounds.width}x${bounds.height})",
            abs(ratio - KindredConstants.FEED_VIDEO_ASPECT_RATIO) < 0.02f
        )

        // First tap on post -> likes it
        composeTestRule.onNodeWithTag("feed_post_media_${initialVideoPost.id}").performClick()
        composeTestRule.waitForIdle()
        assertTrue(
            "Single tap should like the post",
            currentUser.userId in postState.value.likedByUids
        )

        // Second tap on same post -> unlikes it
        composeTestRule.onNodeWithTag("feed_post_media_${initialVideoPost.id}").performClick()
        composeTestRule.waitForIdle()
        assertTrue(
            "Second tap on the same post should unlike it",
            currentUser.userId !in postState.value.likedByUids
        )
    }

    @Test
    fun homeFeedAndPostCard_displaysKindredHeaderAndExpandableCaptionAndComments() {
        val currentUser = PublicProfile(userId = "me_1", displayName = "Me", username = "me.kindred")
        val author = PublicProfile(userId = "author_3", displayName = "Clara Vance", username = "clara.v")
        val longCaption = "Golden hour walk through Kyoto streets with good coffee, film photography, and autumn leaves everywhere #kyoto #travel"
        val post = FeedPost(
            id = "exp_post_1",
            userId = author.userId,
            authorName = author.displayName,
            caption = longCaption,
            mediaType = "PHOTO",
            mediaDataUrl = "https://example.com/kyoto.jpg",
            commentCount = 2L,
            createdAt = Timestamp(600L, 0)
        )
        val comments = listOf(
            FeedComment(
                id = "c_1",
                postId = post.id,
                userId = "u_9",
                authorName = "Noah",
                text = "Amazing colors!"
            ),
            FeedComment(
                id = "c_2",
                postId = post.id,
                userId = "u_10",
                authorName = "Aria",
                text = "Love this spot"
            )
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    HomeFeedScreen(
                        myProfile = currentUser,
                        currentUserId = currentUser.userId,
                        feedPosts = listOf(post),
                        profilesByUid = mapOf(
                            currentUser.userId to currentUser,
                            author.userId to author
                        ),
                        unreadMessageCount = 3,
                        observeFeedComments = { flowOf(comments) }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("kindred_home_logo").assertIsDisplayed()
        composeTestRule.onNodeWithText("Kindred").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_dm_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("stories_tray_row").assertIsDisplayed()
        composeTestRule.onNodeWithTag("add_story_button").assertIsDisplayed()

        // Expandable caption toggle. Assert the label on the tagged toggle itself: the feed
        // refreshes in the background, so a separate text lookup can resolve after layout moved
        // the toggle and report a visible control as "not displayed".
        composeTestRule.onNodeWithTag("feed_caption_toggle_${post.id}")
            .assertIsDisplayed()
            .assertTextContains("more", substring = true)
        composeTestRule.onNodeWithTag("feed_caption_toggle_${post.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("feed_caption_toggle_${post.id}")
            .assertTextContains("less", substring = true)

        // Expandable inline comments toggle
        composeTestRule.onNodeWithTag("feed_expand_comments_${post.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("feed_inline_comments_${post.id}").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Amazing colors!", substring = true)[0].assertIsDisplayed()

        composeTestRule.onNodeWithTag("feed_expand_comments_${post.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText("Amazing colors!", substring = true).assertCountEquals(0)
    }

    @Test
    fun homeFeedScreen_reelAndVideoFeedPost_startMutedByDefaultUntilUserUnmutes() {
        val currentUser = PublicProfile(userId = "me_1", displayName = "Me")
        val creator = PublicProfile(userId = "creator_1", displayName = "Maya")
        val reel = VideoPost(
            id = "reel_muted_default",
            userId = creator.userId,
            authorName = creator.displayName,
            caption = "Ocean breeze reel",
            mediaDurationSec = 12L,
            createdAt = Timestamp(500L, 0)
        )
        val videoFeedPost = FeedPost(
            id = "vid_muted_default",
            userId = creator.userId,
            authorName = creator.displayName,
            caption = "City night feed video",
            mediaType = "VIDEO",
            mediaDurationSec = 10L,
            createdAt = Timestamp(400L, 0)
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    HomeFeedScreen(
                        myProfile = currentUser,
                        currentUserId = currentUser.userId,
                        feedPosts = listOf(videoFeedPost),
                        videoPosts = listOf(reel),
                        profilesByUid = mapOf(
                            currentUser.userId to currentUser,
                            creator.userId to creator
                        )
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Reel card on Home Feed starts muted by default
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("home_reel_card_${reel.id}"))
        composeTestRule.onNodeWithTag("home_reel_mute_${reel.id}", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNode(
            hasContentDescription("Unmute audio") and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("home_reel_card_${reel.id}")),
            useUnmergedTree = true
        ).assertIsDisplayed()

        // Feed video post also starts muted by default
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("feed_post_card_${videoFeedPost.id}"))
        composeTestRule.onNodeWithTag("feed_post_mute_${videoFeedPost.id}", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNode(
            hasContentDescription("Unmute audio") and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("feed_post_card_${videoFeedPost.id}")),
            useUnmergedTree = true
        ).assertIsDisplayed()

        // User taps unmute on the Reel -> switches to unmuted ("Mute audio")
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("home_reel_card_${reel.id}"))
        composeTestRule.onNodeWithTag("home_reel_mute_${reel.id}", useUnmergedTree = true)
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNode(
            hasContentDescription("Mute audio") and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("home_reel_card_${reel.id}")),
            useUnmergedTree = true
        ).assertIsDisplayed()

        // Feed video post reflects the user's unmuted session choice until muted again
        composeTestRule.onNodeWithTag("social_timeline_feed")
            .performScrollToNode(hasTestTag("feed_post_card_${videoFeedPost.id}"))
        composeTestRule.onNode(
            hasContentDescription("Mute audio") and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("feed_post_card_${videoFeedPost.id}")),
            useUnmergedTree = true
        ).assertIsDisplayed()

        // Tapping mute on the feed video post mutes audio again
        composeTestRule.onNodeWithTag("feed_post_mute_${videoFeedPost.id}", useUnmergedTree = true)
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(
            hasContentDescription("Unmute audio") and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("feed_post_card_${videoFeedPost.id}")),
            useUnmergedTree = true
        ).assertIsDisplayed()
    }

    @Test
    fun standaloneFeedPostCard_videoStartsMutedByDefaultAndTogglesOnTap() {
        val currentUser = PublicProfile(userId = "me_1", displayName = "Me")
        val videoPost = FeedPost(
            id = "standalone_vid_1",
            userId = "author_2",
            authorName = "Maya",
            caption = "Standalone feed video",
            mediaType = "VIDEO",
            mediaDurationSec = 8L,
            createdAt = Timestamp(500L, 0)
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    InstagramFeedPostCard(
                        post = videoPost,
                        authorProfile = PublicProfile(userId = "author_2", displayName = "Maya"),
                        currentUserId = currentUser.userId,
                        resolveVideoFile = { Result.failure(IllegalStateException("none")) },
                        onToggleLike = {},
                        onToggleSave = {},
                        onOpenComments = {},
                        onDeletePost = {},
                        onOpenAuthor = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Starts muted by default
        composeTestRule.onNodeWithTag("feed_post_mute_${videoPost.id}", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Unmute audio", useUnmergedTree = true)
            .assert(hasTestTag("feed_post_mute_${videoPost.id}").not() or hasContentDescription("Unmute audio"))
        composeTestRule.onNodeWithContentDescription("Unmute audio", useUnmergedTree = true)
            .assertIsDisplayed()

        // Tap unmute -> shows "Mute audio"
        composeTestRule.onNodeWithTag("feed_post_mute_${videoPost.id}", useUnmergedTree = true)
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Mute audio", useUnmergedTree = true)
            .assertIsDisplayed()
    }
}


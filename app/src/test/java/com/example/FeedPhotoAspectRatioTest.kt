package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.example.model.FeedPost
import com.example.model.PublicProfile
import com.example.ui.components.InstagramFeedPostCard
import com.google.firebase.Timestamp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Photo uploads must be shown complete in the Discover feed. Cards share one stable
 * Instagram-style 4:5 media frame (see `PHOTO_FRAME_ASPECT_RATIO`) and draw the upload with
 * `ContentScale.Fit`, so tall or wide photos are letterboxed rather than cropped, and the feed
 * never reflows while an image loads or while a carousel is swiped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class FeedPhotoAspectRatioTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val author = PublicProfile(userId = "author_photo", displayName = "Aria Chen")

    private fun photoDataUrl(width: Int, height: Int): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(android.graphics.Color.rgb(51, 102, 153))
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        return "data:image/png;base64," +
            Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    private fun photoPost(
        id: String,
        mediaDataUrl: String?,
        mediaUrls: List<String> = emptyList()
    ) = FeedPost(
        id = id,
        userId = author.userId,
        authorName = author.displayName.orEmpty(),
        caption = "Photo post $id",
        mediaType = "PHOTO",
        mediaDataUrl = mediaDataUrl,
        mediaUrls = mediaUrls,
        createdAt = Timestamp(700L, 0)
    )

    private fun renderCards(posts: List<FeedPost>) {
        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 4000.dp)) {
                    androidx.compose.foundation.layout.Column {
                        posts.forEach { post ->
                            InstagramFeedPostCard(
                                post = post,
                                authorProfile = author,
                                currentUserId = "me_1",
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
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun mediaRatio(post: FeedPost): Float {
        val bounds = composeTestRule
            .onNodeWithTag("feed_post_media_${post.id}")
            .fetchSemanticsNode().boundsInRoot
        return bounds.width / bounds.height
    }

    private fun assertMediaRatio(post: FeedPost, expected: Float) {
        val ratio = mediaRatio(post)
        assertTrue(
            "Expected media frame ratio $expected for ${post.id}, got $ratio",
            abs(ratio - expected) < 0.02f
        )
    }

    @Test
    fun feedPostCard_keepsOneStableFrameForPortraitLandscapeAndSquarePhotos() {
        val portrait = photoPost("photo_portrait_9x16", photoDataUrl(1080, 1920))
        val landscape = photoPost("photo_landscape_16x9", photoDataUrl(1920, 1080))
        val square = photoPost("photo_square_1x1", photoDataUrl(1080, 1080))

        renderCards(listOf(portrait, landscape, square))

        // The frame is 4:5 for every upload shape; ContentScale.Fit keeps the whole photo visible,
        // so a 9:16 photo is shown complete inside the frame instead of resizing the feed card.
        assertMediaRatio(portrait, 4f / 5f)
        assertMediaRatio(landscape, 4f / 5f)
        assertMediaRatio(square, 4f / 5f)
    }

    @Test
    fun feedPostCard_carouselFrameStaysStableWhileSwipingBetweenShapes() {
        val portrait = photoDataUrl(1080, 1350)
        val landscape = photoDataUrl(1600, 900)
        val post = photoPost(
            id = "photo_carousel_mixed",
            mediaDataUrl = portrait,
            mediaUrls = listOf(portrait, landscape)
        )

        renderCards(listOf(post))
        assertMediaRatio(post, 1080f / 1350f)

        composeTestRule.onNodeWithTag("feed_post_media_${post.id}")
            .performTouchInput { swipeLeft() }
        composeTestRule.waitForIdle()

        // The swipe landed on the second (landscape) photo...
        composeTestRule.onNodeWithText("2/2").assertIsDisplayed()
        // ...and the frame still matches the first photo, so the feed never reflows mid-swipe.
        assertMediaRatio(post, 1080f / 1350f)
    }

    @Test
    fun feedPostCard_usesStableFrameBeforeRemotePhotoLoads() {
        val post = photoPost("photo_remote_pending", "https://example.com/pending-photo.jpg")

        renderCards(listOf(post))
        val beforeLoad = mediaRatio(post)

        composeTestRule.waitForIdle()
        val afterLoad = mediaRatio(post)

        assertTrue(
            "Frame must not resize while a remote photo loads (was $beforeLoad, now $afterLoad)",
            abs(beforeLoad - afterLoad) < 0.001f
        )
        assertMediaRatio(post, 4f / 5f)
    }
}

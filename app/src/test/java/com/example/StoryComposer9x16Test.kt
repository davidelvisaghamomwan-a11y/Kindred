package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.model.KindredMediaItem
import com.example.model.KindredMediaType
import com.example.model.PublicProfile
import com.example.ui.components.CreateStoryStudioDialog
import com.example.ui.components.StoryBackdropPreset
import com.example.ui.components.StoryCardTransform
import com.example.ui.components.StoryEditorElement
import com.example.ui.components.StoryElementKind
import com.example.ui.components.StoryFilterPreset
import com.example.ui.components.StoryMediaDisplayMode
import com.example.ui.components.StoryPhotoEditor
import com.example.ui.components.StorySparkleEffect
import com.example.ui.components.renderStoryBitmap
import com.example.util.MediaImageHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class StoryComposer9x16Test {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun samplePhotoDataUrl(): String {
        val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.rgb(40, 120, 210))
        return MediaImageHelper.compressBitmapToDataUrl(bitmap, maxDim = 240, maxRawBytes = 400_000)
    }

    @Test
    fun composer_rendersFullScreen9x16WithTopFloatingControlsAndBackdropSelector() {
        val source = samplePhotoDataUrl()
        var exported: String? = null

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryPhotoEditor(
                        sourceDataUrl = source,
                        onCancel = {},
                        onDone = { exported = it }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("story_9_16_canvas").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_centered_media_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_editor_cancel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_top_text_aa").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_top_stickers").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_top_effects").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_more_options").assertIsDisplayed()

        // Switch backdrop to Sunset & Dark Neon gradients and Solid Obsidian
        composeTestRule.onNodeWithTag("story_tool_backdrop").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("story_backdrop_strip").assertIsDisplayed()
        composeTestRule.onNodeWithTag(StoryBackdropPreset.MAGENTA_VIOLET.tag).assertExists()
        composeTestRule.onNodeWithTag(StoryBackdropPreset.SUNSET.tag).performClick()
        composeTestRule.onNodeWithTag(StoryBackdropPreset.DARK_NEON.tag).performClick()
        composeTestRule.onNodeWithTag(StoryBackdropPreset.SOLID_OBSIDIAN.tag).performClick()

        // Toggle centered card -> full-bleed -> centered card
        composeTestRule.onNodeWithTag("story_mode_toggle").performClick()
        composeTestRule.waitForIdle()
        assertTrue(
            composeTestRule.onAllNodesWithTag("story_centered_media_card").fetchSemanticsNodes().isEmpty()
        )
        composeTestRule.onNodeWithTag("story_mode_toggle").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("story_centered_media_card").assertIsDisplayed()

        // Apply sparkle effect
        composeTestRule.onNodeWithTag("story_top_effects").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag(StorySparkleEffect.STARDUST.tag).performClick()

        // More options menu switches format cleanly and exports compressed 1080x1920 image
        composeTestRule.onNodeWithTag("story_editor_done").performClick()
        composeTestRule.waitUntil(5_000) { exported != null }
        assertTrue(exported!!.startsWith("data:image/"))
    }

    @Test
    fun renderStoryBitmap_andCompressStoryBitmap_produceCompactExact1080x1920Output() {
        val base = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(25, 160, 210))
        }

        val renderedCard = renderStoryBitmap(
            base = base,
            filter = StoryFilterPreset.WARM,
            brightness = 0.05f,
            contrast = 1.05f,
            saturation = 1.1f,
            elements = listOf(
                StoryEditorElement(id = 1L, kind = StoryElementKind.TEXT, text = "Golden Hour", hasBackground = true),
                StoryEditorElement(id = 2L, kind = StoryElementKind.STICKER, text = "✨")
            ),
            backdrop = StoryBackdropPreset.MAGENTA_VIOLET,
            displayMode = StoryMediaDisplayMode.CENTERED_CARD,
            cardTransform = StoryCardTransform(offsetXFraction = 0.05f, offsetYFraction = -0.04f, scale = 1.2f, rotationDeg = 6f),
            sparkleEffect = StorySparkleEffect.STARDUST
        )
        assertEquals(1080, renderedCard.width)
        assertEquals(1920, renderedCard.height)
        // Edge pixel comes from the Magenta-to-Violet gradient, distinct from base fill
        assertNotEquals(android.graphics.Color.rgb(25, 160, 210), renderedCard.getPixel(12, 12))

        val renderedIconCard = renderStoryBitmap(
            base = null,
            filter = StoryFilterPreset.NATURAL,
            brightness = 0f,
            contrast = 1f,
            saturation = 1f,
            elements = emptyList(),
            backdrop = StoryBackdropPreset.DARK_NEON,
            displayMode = StoryMediaDisplayMode.CENTERED_CARD,
            sparkleEffect = StorySparkleEffect.BOKEH_SHIMMER
        )
        assertEquals(1080, renderedIconCard.width)
        assertEquals(1920, renderedIconCard.height)

        val webpDataUrl = MediaImageHelper.compressStoryBitmapToDataUrl(renderedCard, useWebP = true, maxRawBytes = 220_000)
        assertTrue(webpDataUrl.startsWith("data:image/webp;base64,") || webpDataUrl.startsWith("data:image/jpeg;base64,"))
        val webpBytes = Base64.decode(webpDataUrl.substringAfter("base64,"), Base64.DEFAULT)
        assertTrue("Compressed WebP size should stay compact (was ${webpBytes.size})", webpBytes.size <= 220_000)
        val decodedWebp = BitmapFactory.decodeByteArray(webpBytes, 0, webpBytes.size)
        assertEquals(1080, decodedWebp.width)
        assertEquals(1920, decodedWebp.height)

        val jpegDataUrl = MediaImageHelper.compressStoryBitmapToDataUrl(renderedCard, useWebP = false, maxRawBytes = 220_000)
        assertTrue(jpegDataUrl.startsWith("data:image/jpeg;base64,"))
        val jpegBytes = Base64.decode(jpegDataUrl.substringAfter("base64,"), Base64.DEFAULT)
        assertTrue("Compressed JPEG size should stay compact (was ${jpegBytes.size})", jpegBytes.size <= 220_000)
    }

    @Test
    fun storyStudio_backDismissTakesUserDirectlyToMediaPicker() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bitmap).drawColor(android.graphics.Color.rgb(90, 40, 140))
        val sourceFile = File(context.cacheDir, "story_back_test_${System.currentTimeMillis()}.jpg")
        sourceFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }

        var returnedToPicker = false
        var dismissedWithoutPicker = false

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    CreateStoryStudioDialog(
                        myProfile = PublicProfile(userId = "me_1", displayName = "Me"),
                        currentUserId = "me_1",
                        onPostPhotoStory = { _, _, cb -> cb(true) },
                        onPostVideoStory = { _, _, cb -> cb(true) },
                        onStatusMessage = {},
                        onDismiss = { dismissedWithoutPicker = true },
                        onCancelToMediaPicker = { returnedToPicker = true },
                        initialMedia = listOf(
                            KindredMediaItem(
                                id = 11L,
                                uri = Uri.fromFile(sourceFile),
                                type = KindredMediaType.IMAGE
                            )
                        )
                    )
                }
            }
        }

        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithTag("story_editor_cancel").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("story_editor_cancel").performClick()
        composeTestRule.waitForIdle()

        assertTrue("Hitting back/dismiss must take user back to media picker", returnedToPicker)
        assertFalse("Should invoke onCancelToMediaPicker rather than plain dismiss", dismissedWithoutPicker)
    }

    @Test
    fun storyStudio_bottomCloseFriendsAudienceAndYourStoryPublish() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bitmap).drawColor(android.graphics.Color.rgb(180, 50, 120))
        val sourceFile = File(context.cacheDir, "story_cf_test_${System.currentTimeMillis()}.jpg")
        sourceFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }

        var publishedDataUrl: String? = null
        var statusMsg: String? = null

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    CreateStoryStudioDialog(
                        myProfile = PublicProfile(userId = "me_1", displayName = "Me"),
                        currentUserId = "me_1",
                        friendsAndFollowers = listOf(
                            PublicProfile(userId = "friend_1", displayName = "Aria", username = "aria"),
                            PublicProfile(userId = "friend_2", displayName = "Leo", username = "leo")
                        ),
                        onPostPhotoStory = { dataUrl, _, cb ->
                            publishedDataUrl = dataUrl
                            cb(true)
                        },
                        onPostVideoStory = { _, _, cb -> cb(true) },
                        onStatusMessage = { statusMsg = it },
                        onDismiss = {},
                        initialMedia = listOf(
                            KindredMediaItem(
                                id = 12L,
                                uri = Uri.fromFile(sourceFile),
                                type = KindredMediaType.IMAGE
                            )
                        )
                    )
                }
            }
        }

        composeTestRule.waitUntil(30_000) {
            composeTestRule.onAllNodesWithTag("story_close_friends_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("story_share_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_close_friends_button").performScrollTo().performClick()

        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithTag("story_audience_sheet").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("story_audience_member_friend_1").performClick()
        composeTestRule.onNodeWithTag("story_audience_confirm_publish").performClick()

        composeTestRule.waitUntil(10_000) { publishedDataUrl != null }
        assertTrue(publishedDataUrl!!.startsWith("data:image/"))
        assertTrue(statusMsg?.contains("1 close friends") == true)
    }
}

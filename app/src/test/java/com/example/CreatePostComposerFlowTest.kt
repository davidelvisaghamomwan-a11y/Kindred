package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Base64
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.example.model.PublicProfile
import com.example.ui.components.CreatePostComposerSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The post composer takes the caption first, then the photo edits. Sharing must publish that
 * caption together with the photo exported from the editing step, and a caption-only post must
 * not detour through an editing step it cannot use.
 *
 * The clock is driven by hand because the composer shows an indeterminate progress indicator
 * while a preview decodes; an animated indicator never lets Compose report itself idle, so
 * waiting on it would hang instead of failing. Every wait below is bounded.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class CreatePostComposerFlowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val me = PublicProfile(userId = "me_1", displayName = "Me")

    /** A real PNG so the composer's export path decodes, crops and re-encodes actual pixels. */
    private fun photoDataUrl(width: Int = 240, height: Int = 300): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(android.graphics.Color.rgb(51, 102, 153))
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** Advances a few frames and lets pending main-thread work run, without idling on spinners. */
    private fun pumpCompose(frames: Int = 3) {
        repeat(frames) {
            composeTestRule.mainClock.advanceTimeByFrame()
            composeTestRule.waitForIdle()
        }
    }

    /**
     * Waits for the composer's editor step, which decodes the picked photo off the main thread.
     * Fails with a clear assertion rather than blocking forever.
     */
    private fun awaitPublished(timeoutMillis: Long = PUBLISH_TIMEOUT_MS, published: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!published()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError(
                    "Publish callback was not invoked within $timeoutMillis ms; " +
                        "the composer either never reached its saving path or its export failed"
                )
            }
            pumpCompose(frames = 1)
            Thread.sleep(5L)
        }
    }

    /**
     * Decodes the published photo for real: the base64 payload must be non-empty, start with the
     * JPEG SOI marker, and decode into a bitmap, so a header-only match cannot pass.
     */
    private fun assertExportedJpeg(dataUrl: String): Bitmap {
        assertTrue(
            "Expected a JPEG data URL but got ${dataUrl.take(32)}",
            dataUrl.startsWith(JPEG_PREFIX)
        )
        val bytes = Base64.decode(dataUrl.removePrefix(JPEG_PREFIX), Base64.DEFAULT)
        assertTrue("Exported JPEG payload was empty", bytes.isNotEmpty())
        val header = bytes.take(3).joinToString(" ") { "%02X".format(it) }
        assertTrue(
            "Exported bytes are not a JPEG stream (started with $header)",
            bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
        )
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull("Exported JPEG bytes did not decode into a bitmap", decoded)
        val bitmap = requireNotNull(decoded)
        assertTrue("Decoded exported bitmap has no width", bitmap.width > 0)
        assertTrue("Decoded exported bitmap has no height", bitmap.height > 0)
        return bitmap
    }

    /**
     * The action button must be painted inside the dialog's visible area. Asserting the tag exists
     * is not enough: a bottom bar can reserve its height and still draw nothing, which is the
     * regression that left the caption step without a Next button on device.
     */
    private fun assertActionButtonVisible(tag: String) {
        val button = composeTestRule.onNodeWithTag(tag)
        val buttonBounds = button.fetchSemanticsNode().boundsInRoot
        val sheetBounds = composeTestRule
            .onNodeWithTag("create_post_composer_sheet")
            .fetchSemanticsNode()
            .boundsInRoot

        assertTrue("$tag has no size: $buttonBounds", buttonBounds.width > 0f && buttonBounds.height > 0f)
        assertTrue(
            "$tag starts above the dialog's visible area: $buttonBounds vs $sheetBounds",
            buttonBounds.top >= sheetBounds.top - TOLERANCE_PX
        )
        assertTrue(
            "$tag starts left of the dialog's visible area: $buttonBounds vs $sheetBounds",
            buttonBounds.left >= sheetBounds.left - TOLERANCE_PX
        )
        assertTrue(
            "$tag runs past the dialog's right edge: $buttonBounds vs $sheetBounds",
            buttonBounds.right <= sheetBounds.right + TOLERANCE_PX
        )
        assertTrue(
            "$tag sits below the dialog's visible bottom: $buttonBounds vs $sheetBounds",
            buttonBounds.bottom <= sheetBounds.bottom + TOLERANCE_PX
        )
        button.assertIsDisplayed()
    }

    @Test
    fun composerActionsArePaintedInsideTheDialogNotJustInTheSemanticsTree() {
        val pickedPhoto = photoDataUrl()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    CreatePostComposerSheet(
                        myProfile = me,
                        initialPhotos = listOf(pickedPhoto),
                        onDismiss = {},
                        onPublish = { _, _, _, _ -> },
                        onPublishWithResult = { _, _, _, _, onComplete -> onComplete(true, null) }
                    )
                }
            }
        }

        pumpCompose()
        // Caption step: Next has to be on screen, not merely present in the semantics tree.
        assertActionButtonVisible("composer_next_btn")

        composeTestRule.onNodeWithTag("composer_next_btn").performClick()
        pumpCompose()

        // Edit step: Share sits under the filters and has to be reachable the same way.
        assertActionButtonVisible("publish_post_submit_btn")
    }

    @Test
    fun captionThenNextThenSharePublishesTheCaptionWithTheExportedJpegPhoto() {
        var publishedCaption: String? = null
        var publishedPhotos: List<String> = emptyList()
        var dismissed = false
        // Built once, outside composition, so recomposition never re-encodes the pick.
        val pickedPhoto = photoDataUrl()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    CreatePostComposerSheet(
                        myProfile = me,
                        initialPhotos = listOf(pickedPhoto),
                        onDismiss = { dismissed = true },
                        onPublish = { _, _, _, _ -> },
                        onPublishWithResult = { caption, first, rest, _, onComplete ->
                            publishedCaption = caption
                            publishedPhotos = listOfNotNull(first) + rest
                            onComplete(true, null)
                        }
                    )
                }
            }
        }

        pumpCompose()
        composeTestRule.onNodeWithTag("composer_caption_input").performTextInput("Fine man")
        pumpCompose()
        composeTestRule.onNodeWithTag("composer_next_btn").performClick()
        pumpCompose()

        // A photo means there is something to bake, so Share lives under the editing controls.
        composeTestRule.onNodeWithTag("composer_photo_filter_editor").assertExists()
        composeTestRule.onNodeWithTag("publish_post_submit_btn").performClick()

        awaitPublished { publishedCaption != null }
        pumpCompose()

        assertEquals("Fine man", publishedCaption)
        assertEquals(1, publishedPhotos.size)
        // The picked PNG must have been exported as a real, decodable JPEG before publishing.
        assertExportedJpeg(publishedPhotos.single())
        assertTrue("The composer must close once the post publishes", dismissed)
    }

    @Test
    fun captionOnlyPostSharesFromTheCaptionStepWithoutAnEditingStep() {
        var publishedCaption: String? = null
        var publishedPhotoCount = -1

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    CreatePostComposerSheet(
                        myProfile = me,
                        onDismiss = {},
                        onPublish = { _, _, _, _ -> },
                        onPublishWithResult = { caption, first, rest, _, onComplete ->
                            publishedCaption = caption
                            publishedPhotoCount = listOfNotNull(first).size + rest.size
                            onComplete(true, null)
                        }
                    )
                }
            }
        }

        pumpCompose()
        composeTestRule.onNodeWithTag("composer_caption_input").performTextInput("Just words")
        pumpCompose()

        // No media means no editing step: the caption step's own action shares the post.
        composeTestRule.onNodeWithTag("composer_next_btn").assertDoesNotExist()
        composeTestRule.onNodeWithTag("publish_post_submit_btn").performClick()

        awaitPublished { publishedCaption != null }
        pumpCompose()

        assertEquals("Just words", publishedCaption)
        assertEquals(0, publishedPhotoCount)
    }

    private companion object {
        private const val JPEG_PREFIX = "data:image/jpeg;base64,"
        private const val PUBLISH_TIMEOUT_MS = 5_000L
        private const val TOLERANCE_PX = 1f
    }
}

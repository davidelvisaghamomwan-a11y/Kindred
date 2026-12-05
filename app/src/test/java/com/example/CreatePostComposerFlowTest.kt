package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.example.model.PublicProfile
import com.example.ui.components.CreatePostComposerSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/**
 * The post composer takes the caption first, then the photo edits. Sharing must publish that
 * caption together with the photo exported from the editing step, and a caption-only post must
 * not detour through an editing step it cannot use.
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
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        return "data:image/png;base64," +
            Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    @Test
    fun captionThenNextThenSharePublishesTheCaptionWithTheExportedPhoto() {
        var publishedCaption: String? = null
        var publishedPhotos: List<String> = emptyList()
        var dismissed = false
        // Built once, outside composition, so recomposition never re-encodes the pick.
        val pickedPhoto = photoDataUrl()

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

        composeTestRule.onNodeWithTag("composer_caption_input").performTextInput("Fine man")
        composeTestRule.onNodeWithTag("composer_next_btn").performClick()
        composeTestRule.waitForIdle()

        // A photo means there is something to bake, so Share lives under the editing controls.
        composeTestRule.onNodeWithTag("composer_photo_filter_editor").assertExists()
        composeTestRule.onNodeWithTag("publish_post_submit_btn").performClick()

        composeTestRule.waitUntil(timeoutMillis = 15_000) { publishedCaption != null }

        assertEquals("Fine man", publishedCaption)
        assertEquals(1, publishedPhotos.size)
        // The picked PNG was exported as JPEG before it reached the publish callback.
        assertTrue(
            "Expected an exported JPEG, got ${publishedPhotos.first().take(32)}",
            publishedPhotos.first().startsWith("data:image/jpeg;base64,")
        )
        assertTrue("The composer must close once the post publishes", dismissed)
    }

    @Test
    fun captionOnlyPostSharesFromTheCaptionStepWithoutAnEditingStep() {
        var publishedCaption: String? = null
        var publishedPhotoCount = -1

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

        composeTestRule.onNodeWithTag("composer_caption_input").performTextInput("Just words")
        composeTestRule.waitForIdle()

        // No media means no editing step: the caption step's own action shares the post.
        composeTestRule.onNodeWithTag("composer_next_btn").assertDoesNotExist()
        composeTestRule.onNodeWithTag("publish_post_submit_btn").performClick()

        composeTestRule.waitUntil(timeoutMillis = 10_000) { publishedCaption != null }

        assertEquals("Just words", publishedCaption)
        assertEquals(0, publishedPhotoCount)
    }
}

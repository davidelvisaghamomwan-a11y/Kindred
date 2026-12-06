package com.example

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.model.KindredMediaItem
import com.example.model.KindredMediaType
import com.example.model.PublicProfile
import com.example.ui.components.CreateStoryStudioDialog
import com.example.ui.components.StoryEditorElement
import com.example.ui.components.StoryEditorEmojis
import com.example.ui.components.StoryEditorStickers
import com.example.ui.components.StoryElementKind
import com.example.ui.components.StoryFilterPreset
import com.example.ui.components.StoryPhotoEditor
import com.example.ui.components.buildStoryColorMatrix
import com.example.ui.components.renderStoryBitmap
import com.example.util.MediaImageHelper
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class StoryEditorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun samplePhotoDataUrl(): String {
        val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.rgb(120, 90, 60))
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.WHITE }
        canvas.drawCircle(120f, 160f, 60f, paint)
        return MediaImageHelper.compressBitmapToDataUrl(bitmap, maxDim = 240, maxRawBytes = 400_000)
    }

    @Test
    fun storyEditor_exportsEditedPhotoAfterFilterAndAdjustment() {
        val source = samplePhotoDataUrl()
        var exported: String? = null
        var cancelled = false

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryPhotoEditor(
                        sourceDataUrl = source,
                        onCancel = { cancelled = true },
                        onDone = { exported = it }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("story_photo_editor").assertIsDisplayed()
        composeTestRule.onNodeWithTag("story_editor_tools").assertIsDisplayed()

        // Every requested preset is available.
        StoryFilterPreset.entries.forEach { preset ->
            composeTestRule.onNodeWithTag(preset.tag).assertExists()
        }

        composeTestRule.onNodeWithTag("story_filter_vintage").performClick()
        composeTestRule.onNodeWithTag("story_tool_adjust").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("story_adjust_brightness").assertExists()
        composeTestRule.onNodeWithTag("story_adjust_contrast").assertExists()
        composeTestRule.onNodeWithTag("story_adjust_saturation").assertExists()

        composeTestRule.onNodeWithTag("story_editor_done").performClick()
        composeTestRule.waitUntil(5_000) { exported != null }
        assertTrue(exported!!.startsWith("data:image/"))
        assertNotEquals(source, exported)
        assertTrue("Cancel must not have fired", !cancelled)
    }

    @Test
    fun storyEditor_addsTextEmojiAndSticker_thenUndoAndDeleteWork() {
        val source = samplePhotoDataUrl()
        // Manual frames: the text dialog runs a blinking caret that never lets the clock idle.
        composeTestRule.mainClock.autoAdvance = false

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryPhotoEditor(sourceDataUrl = source, onCancel = {}, onDone = {})
                }
            }
        }

        composeTestRule.mainClock.advanceTimeBy(64)

        // Text with a chosen font, colour and background.
        composeTestRule.onNodeWithTag("story_tool_text").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_text_input").performTextInput("Kyoto nights")
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_text_font_script").performClick()
        composeTestRule.onNodeWithTag("story_text_color_2").performClick()
        composeTestRule.onNodeWithTag("story_text_background_toggle").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_text_add").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_editor_element_1").assertExists()

        // Emoji element.
        composeTestRule.onNodeWithTag("story_tool_emoji").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_editor_emoji_${StoryEditorEmojis.first()}").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_editor_element_2").assertExists()

        // Sticker element.
        composeTestRule.onNodeWithTag("story_tool_stickers").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_chip_music").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_editor_element_3").assertExists()

        // Undo removes the sticker.
        composeTestRule.onNodeWithTag("story_editor_undo").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_editor_element_3").assertDoesNotExist()
        composeTestRule.onNodeWithTag("story_editor_element_1").assertExists()

        // Selected element controls resize, rotate and delete.
        composeTestRule.onNodeWithTag("story_editor_element_1").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_element_scale_up").performClick()
        composeTestRule.onNodeWithTag("story_element_rotate").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_editor_element_1").assertExists()

        composeTestRule.onNodeWithTag("story_element_delete").performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        composeTestRule.onNodeWithTag("story_editor_element_1").assertDoesNotExist()
    }

    @Test
    fun storyEditor_retakeReturnsToCameraWithoutExporting() {
        val source = samplePhotoDataUrl()
        var cancelled = false
        var exported: String? = null

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    StoryPhotoEditor(
                        sourceDataUrl = source,
                        onCancel = { cancelled = true },
                        onDone = { exported = it }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("story_editor_cancel").performClick()
        composeTestRule.waitForIdle()
        assertTrue(cancelled)
        assertTrue(exported == null)
    }

    @Test
    fun storyFilters_presetsProduceDifferentMatricesAndBakeNineBySixteen() {
        val natural = buildStoryColorMatrix(StoryFilterPreset.NATURAL, 0f, 1f, 1f)
        val mono = buildStoryColorMatrix(StoryFilterPreset.BLACK_AND_WHITE, 0f, 1f, 1f)
        val warm = buildStoryColorMatrix(StoryFilterPreset.WARM, 0f, 1f, 1f)

        assertNotEquals(natural.array.toList(), mono.array.toList())
        assertNotEquals(natural.array.toList(), warm.array.toList())
        // Black & white collapses every channel onto the same luminance weights.
        val monoArray = mono.array
        assertTrue(kotlin.math.abs(monoArray[0] - monoArray[5]) < 0.001f)
        assertTrue(kotlin.math.abs(monoArray[1] - monoArray[6]) < 0.001f)

        val base = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        val baked = renderStoryBitmap(
            base = base,
            filter = StoryFilterPreset.BLACK_AND_WHITE,
            brightness = 0.1f,
            contrast = 1.1f,
            saturation = 1f,
            elements = listOf(
                StoryEditorElement(id = 1, kind = StoryElementKind.STICKER, text = "★")
            )
        )
        assertEqualsInt(1080, baked.width)
        assertEqualsInt(1920, baked.height)
        // The original media is untouched by the export.
        assertEqualsInt(300, base.width)
        assertEqualsInt(400, base.height)
        assertNotNull(baked)
    }

    @Test
    fun storyStudio_publishesEditedPhotoThroughShareToStory() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bitmap).drawColor(android.graphics.Color.rgb(30, 90, 160))
        val sourceFile = File(context.cacheDir, "story_source_${System.currentTimeMillis()}.jpg")
        sourceFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }

        var publishedDataUrl: String? = null

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    CreateStoryStudioDialog(
                        myProfile = PublicProfile(userId = "me_1", displayName = "Me"),
                        currentUserId = "me_1",
                        uploadProgress = 0f,
                        onPostPhotoStory = { dataUrl, _, onComplete ->
                            publishedDataUrl = dataUrl
                            onComplete(true)
                        },
                        onPostVideoStory = { _, _, onComplete -> onComplete(true) },
                        onStatusMessage = {},
                        onDismiss = {},
                        initialMedia = listOf(
                            KindredMediaItem(
                                id = 1L,
                                uri = Uri.fromFile(sourceFile),
                                type = KindredMediaType.IMAGE
                            )
                        )
                    )
                }
            }
        }

        // Selected media opens the editor first.
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithTag("story_photo_editor").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("story_filter_warm").performClick()
        composeTestRule.onNodeWithTag("story_editor_done").performClick()

        // The publish step exposes an explicit Share to Story action.
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithTag("story_share_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("story_share_button").performClick()
        composeTestRule.waitUntil(10_000) { publishedDataUrl != null }
        assertTrue(publishedDataUrl!!.startsWith("data:image/"))
    }

    private fun assertEqualsInt(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}

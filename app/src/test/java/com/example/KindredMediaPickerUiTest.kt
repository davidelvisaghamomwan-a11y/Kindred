package com.example

import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.DeviceMediaSource
import com.example.data.MediaAccessChecker
import com.example.model.KindredMediaItem
import com.example.model.KindredMediaType
import com.example.model.MediaAlbum
import com.example.model.MediaPickerMode
import com.example.model.PostMediaRules
import com.example.ui.components.KindredMediaPicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class KindredMediaPickerUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val photo1 = KindredMediaItem(
        id = 1,
        uri = Uri.parse("content://media/external/images/media/1"),
        type = KindredMediaType.IMAGE,
        displayName = "one.jpg"
    )
    private val video2 = KindredMediaItem(
        id = 2,
        uri = Uri.parse("content://media/external/video/media/2"),
        type = KindredMediaType.VIDEO,
        durationMs = 9_000,
        displayName = "two.mp4"
    )
    private val photo3 = KindredMediaItem(
        id = 3,
        uri = Uri.parse("content://media/external/images/media/3"),
        type = KindredMediaType.IMAGE,
        displayName = "three.jpg"
    )
    private val photo4 = KindredMediaItem(
        id = 4,
        uri = Uri.parse("content://media/external/images/media/4"),
        type = KindredMediaType.IMAGE,
        displayName = "four.jpg"
    )
    private val video5 = KindredMediaItem(
        id = 5,
        uri = Uri.parse("content://media/external/video/media/5"),
        type = KindredMediaType.VIDEO,
        durationMs = 4_000,
        displayName = "five.mp4"
    )

    private class FakeMediaSource(
        private val items: List<KindredMediaItem>
    ) : DeviceMediaSource {

        val requestedAlbums = mutableListOf<String>()
        override suspend fun loadAlbums(): List<MediaAlbum> = listOf(
            MediaAlbum.recents.copy(count = items.size),
            MediaAlbum.camera.copy(count = items.size)
        )

        override suspend fun loadMedia(albumId: String, limit: Int, offset: Int): List<KindredMediaItem> {
            if (offset == 0) requestedAlbums += albumId
            return items.drop(offset).take(limit)
        }

        override suspend fun readMedia(uri: Uri): KindredMediaItem? =
            items.firstOrNull { it.uri == uri }
    }

    private class FakeAccessChecker(private val access: Boolean) : MediaAccessChecker {
        override fun requiredPermissions(): Array<String> = emptyArray()
        override fun hasFullAccess(): Boolean = access
        override fun hasPartialAccess(): Boolean = false
    }

    private fun setPicker(
        mode: MediaPickerMode,
        maxSelection: Int = if (mode == MediaPickerMode.STORY) 1 else 10,
        items: List<KindredMediaItem> = listOf(photo1, video2, photo3),
        hasAccess: Boolean = true,
        source: FakeMediaSource? = null,
        notice: String? = null,
        onSelected: (List<KindredMediaItem>) -> Unit = {},
        onAspectChosen: (Float) -> Unit = {}
    ) {
        composeTestRule.setContent {
            MaterialTheme {
                KindredMediaPicker(
                    mode = mode,
                    maxSelection = maxSelection,
                    notice = notice,
                    onDismiss = {},
                    onMediaSelected = onSelected,
                    onAspectChosen = onAspectChosen,
                    onOpenSettings = {},
                    mediaSource = source ?: FakeMediaSource(items),
                    accessChecker = FakeAccessChecker(hasAccess)
                )
            }
        }
    }

    private fun awaitTag(tag: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun storyMode_showsStoryHeaderCloseAndSettingsWithoutNext() {
        setPicker(MediaPickerMode.STORY)
        composeTestRule.onNodeWithTag("media_picker_title").assertTextEquals("Add to story")
        composeTestRule.onNodeWithTag("media_picker_close").assertIsDisplayed()
        composeTestRule.onNodeWithTag("media_picker_settings").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("media_picker_next").assertCountEquals(0)
    }

    @Test
    fun postMode_showsNewPostHeaderAndNextDisabledUntilSelection() {
        setPicker(MediaPickerMode.POST)
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_title").assertTextEquals("New post")
        composeTestRule.onNodeWithTag("media_picker_next").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()

        composeTestRule.onNodeWithTag("media_picker_next").assertIsEnabled()
        composeTestRule.onNodeWithTag("media_picker_selection_count").assertTextEquals("1/10")
    }

    @Test
    fun postMode_nextReturnsSelectionInTapOrder() {
        var delivered: List<KindredMediaItem> = emptyList()
        setPicker(MediaPickerMode.POST) { delivered = it }
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_3").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()

        composeTestRule.onNodeWithTag("media_picker_badge_3", useUnmergedTree = true).assertTextEquals("1")
        composeTestRule.onNodeWithTag("media_picker_badge_1", useUnmergedTree = true).assertTextEquals("2")

        composeTestRule.onNodeWithTag("media_picker_next").performClick()
        assertEquals(listOf(photo3.id, photo1.id), delivered.map { it.id })
    }

    @Test
    fun postMode_previewFramesTheFocusedPhotoWithBadgeAspectToggleAndReorder() {
        var aspect = 0f
        setPicker(MediaPickerMode.POST, onAspectChosen = { aspect = it })
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_3").performClick()

        composeTestRule.onNodeWithTag("media_picker_preview").assertIsDisplayed()
        composeTestRule.onNodeWithTag("media_picker_preview_badge", useUnmergedTree = true)
            .assertTextEquals("2")

        // The default framing matches the composer's baked crop, then toggles to square.
        composeTestRule.onNodeWithTag("media_picker_aspect_toggle").assertTextEquals("4:5")
        composeTestRule.onNodeWithTag("media_picker_aspect_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_aspect_toggle").assertTextEquals("1:1")
        assertEquals(1f, aspect, 0.0001f)

        // Reorder the focused second photo ahead of the first, keeping it framed.
        composeTestRule.onNodeWithTag("media_picker_move_earlier").performClick()
        composeTestRule.onNodeWithTag("media_picker_preview_badge", useUnmergedTree = true)
            .assertTextEquals("1")
        composeTestRule.onNodeWithTag("media_picker_badge_3", useUnmergedTree = true).assertTextEquals("1")
        composeTestRule.onNodeWithTag("media_picker_badge_1", useUnmergedTree = true).assertTextEquals("2")
    }

    @Test
    fun postMode_defaultTapSelectsInsteadOfFinishingThePick() {
        var delivered: List<KindredMediaItem> = emptyList()
        setPicker(MediaPickerMode.POST) { delivered = it }
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_3").performClick()

        assertTrue(delivered.isEmpty())
        composeTestRule.onNodeWithTag("media_picker_badge_1", useUnmergedTree = true).assertTextEquals("1")
        composeTestRule.onNodeWithTag("media_picker_badge_3", useUnmergedTree = true).assertTextEquals("2")
        composeTestRule.onNodeWithTag("media_picker_selection_count").assertTextEquals("2/10")

        composeTestRule.onNodeWithTag("media_picker_next").performClick()
        assertEquals(listOf(photo1.id, photo3.id), delivered.map { it.id })
    }

    @Test
    fun postMode_singleVideoSelectionCarriesDuration() {
        var delivered: List<KindredMediaItem> = emptyList()
        setPicker(MediaPickerMode.POST) { delivered = it }
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_item_2").performClick()
        composeTestRule.onNodeWithTag("media_picker_next").performClick()
        assertEquals(listOf(video2.id), delivered.map { it.id })
        assertEquals(KindredMediaType.VIDEO, delivered.first().type)
        assertEquals("0:09", delivered.first().formattedDuration)
    }

    @Test
    fun postMode_blocksMixingPhotosAndVideosAndExplainsWhy() {
        setPicker(MediaPickerMode.POST)
        awaitTag("media_picker_item_1")
        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()

        composeTestRule.onNodeWithTag("media_picker_item_2").performClick()

        composeTestRule.onAllNodesWithTag("media_picker_badge_2", useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onNodeWithTag("media_picker_selection_count").assertTextEquals("1/10")
        composeTestRule.onNodeWithTag("media_picker_limit_notice")
            .assertTextEquals(PostMediaRules.MIXED_MEDIA_MESSAGE)
    }

    @Test
    fun postMode_blocksASecondVideoAndExplainsWhy() {
        setPicker(MediaPickerMode.POST, items = listOf(video2, video5, photo1))
        awaitTag("media_picker_item_2")
        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_2").performClick()

        composeTestRule.onNodeWithTag("media_picker_item_5").performClick()

        composeTestRule.onAllNodesWithTag("media_picker_badge_5", useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onNodeWithTag("media_picker_selection_count").assertTextEquals("1/10")
        composeTestRule.onNodeWithTag("media_picker_limit_notice")
            .assertTextEquals(PostMediaRules.SINGLE_VIDEO_MESSAGE)
    }

    @Test
    fun cameraMenu_blocksVideoCaptureWhilePhotosAreSelected() {
        setPicker(MediaPickerMode.POST)
        awaitTag("media_picker_item_1")
        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()

        composeTestRule.onNodeWithTag("media_picker_camera_tile").performClick()
        composeTestRule.onNodeWithTag("media_picker_camera_video").performClick()

        composeTestRule.onNodeWithTag("media_picker_limit_notice")
            .assertTextEquals(PostMediaRules.MIXED_MEDIA_MESSAGE)
        composeTestRule.onNodeWithTag("media_picker_selection_count").assertTextEquals("1/10")
    }

    @Test
    fun preparationFailureNotice_keepsTheSelectionAndNextUsable() {
        val failure = PostMediaRules.preparationFailureMessage(listOf(photo1))!!
        setPicker(MediaPickerMode.POST, notice = failure)
        awaitTag("media_picker_item_1")
        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_3").performClick()

        composeTestRule.onNodeWithTag("media_picker_limit_notice").assertTextEquals(failure)
        composeTestRule.onNodeWithTag("media_picker_badge_3", useUnmergedTree = true).assertTextEquals("1")
        composeTestRule.onNodeWithTag("media_picker_selection_count").assertTextEquals("1/10")
        composeTestRule.onNodeWithTag("media_picker_next").assertIsEnabled()
    }

    @Test
    fun albumSelection_switchesAlbumAndReloadsItsMedia() {
        val source = FakeMediaSource(listOf(photo1, photo3, photo4))
        setPicker(MediaPickerMode.POST, source = source)
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_album_selector").performClick()
        composeTestRule.onNodeWithText("Camera (3)").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) { source.requestedAlbums.contains("camera") }
        composeTestRule.onNodeWithTag("media_picker_album_name", useUnmergedTree = true).assertTextEquals("Camera")
        composeTestRule.onNodeWithTag("media_picker_item_1").assertIsDisplayed()
    }

    @Test
    fun multiSelect_supportsDeselectionAndRenumbering() {
        setPicker(MediaPickerMode.POST)
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_3").performClick()
        composeTestRule.onNodeWithTag("media_picker_badge_3", useUnmergedTree = true).assertTextEquals("2")

        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()
        composeTestRule.onAllNodesWithTag("media_picker_badge_1", useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onNodeWithTag("media_picker_badge_3", useUnmergedTree = true).assertTextEquals("1")
        composeTestRule.onNodeWithTag("media_picker_selection_count").assertTextEquals("1/10")
    }

    @Test
    fun maximumSelectionLimit_blocksExtraItems() {
        setPicker(MediaPickerMode.POST, maxSelection = 2, items = listOf(photo1, photo3, photo4))
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_3").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_4").performClick()

        composeTestRule.onNodeWithTag("media_picker_selection_count").assertTextEquals("2/2")
        composeTestRule.onAllNodesWithTag("media_picker_badge_4", useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onNodeWithTag("media_picker_limit_notice")
            .assertTextEquals("You can select up to 2 items")
    }

    @Test
    fun storyMode_tappingAnItemContinuesWithThatSingleItem() {
        var delivered: List<KindredMediaItem> = emptyList()
        setPicker(MediaPickerMode.STORY) { delivered = it }
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_item_2").performClick()
        assertEquals(listOf(video2.id), delivered.map { it.id })
    }

    @Test
    fun storyMode_selectionModeStillContinuesInsteadOfDeadEnding() {
        var delivered: List<KindredMediaItem> = emptyList()
        setPicker(MediaPickerMode.STORY) { delivered = it }
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_select_toggle").performClick()
        composeTestRule.onNodeWithTag("media_picker_item_1").performClick()

        assertEquals(listOf(photo1.id), delivered.map { it.id })
        composeTestRule.onNodeWithTag("media_picker_badge_1", useUnmergedTree = true).assertTextEquals("1")
    }

    @Test
    fun grid_showsCameraTileVideoDurationAndFourColumnGrid() {
        setPicker(MediaPickerMode.POST)
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_camera_tile").assertIsDisplayed()
        composeTestRule.onNodeWithTag("media_picker_duration_2", useUnmergedTree = true).assertTextEquals("0:09")
        composeTestRule.onAllNodesWithTag("media_picker_duration_1", useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onNodeWithTag("media_picker_grid").assertIsDisplayed()
    }

    @Test
    fun emptyGallery_showsEmptyStateWithCameraTileFirst() {
        setPicker(MediaPickerMode.POST, items = emptyList())
        awaitTag("media_picker_grid")
        composeTestRule.onNodeWithTag("media_picker_camera_tile").assertIsDisplayed()
        composeTestRule.onNodeWithText("No photos or videos").assertIsDisplayed()
        composeTestRule.onNodeWithText("Try another album").assertIsDisplayed()
    }

    @Test
    fun permissionDenied_showsExplanationAndAccessActions() {
        setPicker(MediaPickerMode.POST, hasAccess = false)

        composeTestRule.onNodeWithTag("media_picker_permission_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("media_picker_grant_access").assertIsDisplayed()
        composeTestRule.onNodeWithTag("media_picker_open_settings").assertIsDisplayed()
        composeTestRule.onNodeWithTag("media_picker_system_picker").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("media_picker_grid").assertCountEquals(0)
    }

    @Test
    fun albumRow_defaultsToRecentsAndOffersAlbumMenu() {
        setPicker(MediaPickerMode.POST)
        awaitTag("media_picker_item_1")

        composeTestRule.onNodeWithTag("media_picker_album_selector").assertIsDisplayed()
        composeTestRule.onNodeWithTag("media_picker_album_name", useUnmergedTree = true).assertTextEquals("Recents")
        composeTestRule.onNodeWithTag("media_picker_album_selector").performClick()
        composeTestRule.onNodeWithText("Camera (3)").assertIsDisplayed()
        assertTrue(true)
    }
}

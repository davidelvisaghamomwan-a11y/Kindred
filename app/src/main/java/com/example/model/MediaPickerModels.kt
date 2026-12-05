package com.example.model

import android.net.Uri

/**
 * A single local device media item selected through [com.example.ui.components.KindredMediaPicker].
 *
 * The picker only ever returns local references and metadata; uploading stays with the existing
 * Cloudflare Worker / Cloudinary services after the user confirms a Story or Post.
 */
data class KindredMediaItem(
    val id: Long,
    val uri: Uri,
    val type: KindredMediaType,
    val durationMs: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    val displayName: String? = null,
    val sizeBytes: Long? = null,
    /** MediaStore DATE_ADDED (fallback DATE_TAKEN) in seconds; used for newest-first ordering. */
    val dateAddedSeconds: Long = 0L,
    /** MediaStore bucket (album) id, used to build and filter device albums. */
    val bucketId: Long? = null,
    val bucketName: String? = null,
    val relativePath: String? = null
) {
    val isVideo: Boolean get() = type == KindredMediaType.VIDEO

    /** "0:09", "1:23" — null for images. */
    val formattedDuration: String? get() = durationMs?.let { formatDuration(it) }

    companion object {
        fun formatDuration(durationMs: Long): String {
            val totalSeconds = (durationMs.coerceAtLeast(0L) / 1000L)
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return "%d:%02d".format(minutes, seconds)
        }
    }
}

enum class KindredMediaType { IMAGE, VIDEO }

/** Which parent flow opened the picker. */
enum class MediaPickerMode { STORY, POST }

/** A device album shown in the picker's album menu. */
data class MediaAlbum(
    val id: String,
    val name: String,
    val count: Int = 0
) {
    companion object {
        const val RECENTS = "recents"
        const val CAMERA = "camera"
        const val PHOTOS = "photos"
        const val VIDEOS = "videos"
        const val SCREENSHOTS = "screenshots"
        const val DOWNLOADS = "downloads"
        private const val BUCKET_PREFIX = "bucket:"

        /** "All" view: every photo and video on the device. */
        val recents = MediaAlbum(RECENTS, "Recents")
        val camera = MediaAlbum(CAMERA, "Camera")
        val photos = MediaAlbum(PHOTOS, "Photos")
        val videos = MediaAlbum(VIDEOS, "Videos")
        val screenshots = MediaAlbum(SCREENSHOTS, "Screenshots")
        val downloads = MediaAlbum(DOWNLOADS, "Downloads")

        fun forBucket(bucketId: Long, name: String, count: Int) =
            MediaAlbum("$BUCKET_PREFIX$bucketId", name.ifBlank { "Album" }, count)

        fun bucketIdOf(albumId: String?): Long? =
            albumId?.takeIf { it.startsWith(BUCKET_PREFIX) }
                ?.removePrefix(BUCKET_PREFIX)
                ?.toLongOrNull()
    }
}

/** Why a tap could not be applied to the selection. */
enum class MediaSelectionRejection { NONE, MAX_REACHED, MIXED_MEDIA, SINGLE_VIDEO }

/**
 * Crop framing offered by the post picker. The ratios are the same values
 * [com.example.ui.components.PhotoEditSettings.cropAspectRatio] uses, so the framing the user sees
 * in the picker is the framing [com.example.ui.components.KindredPhotoFilterProcessor.exportJpegDataUrl]
 * bakes into the uploaded JPEG. No extra post field is written for it.
 */
enum class PostAspect(val ratio: Float, val label: String) {
    SQUARE(1f, "1:1"),
    PORTRAIT(4f / 5f, "4:5");

    fun toggled(): PostAspect = if (this == SQUARE) PORTRAIT else SQUARE

    companion object {
        val DEFAULT: PostAspect = PORTRAIT

        fun fromRatio(ratio: Float): PostAspect = if (ratio >= 0.9f) SQUARE else PORTRAIT
    }
}

/** Outcome of a selection tap, exposing the rejection reason to the UI. */
data class MediaSelectionToggle(
    val state: MediaSelectionState,
    val rejection: MediaSelectionRejection = MediaSelectionRejection.NONE
) {
    val limitReached: Boolean get() = rejection == MediaSelectionRejection.MAX_REACHED
}

/** Supported Post media shape: multiple photos, or exactly one video — never both. */
object PostMediaRules {
    const val MAX_PHOTOS_OR_TOTAL_ITEMS = 6
    const val MAX_VIDEOS = 1
    const val MIXED_MEDIA_MESSAGE = "Posts can't mix photos and videos. Pick photos or one video."
    const val SINGLE_VIDEO_MESSAGE = "A post can contain one video, or up to 6 photos."

    const val VIDEO_PREPARATION_FAILED_MESSAGE =
        "Could not prepare the selected video. Tap Next to try again."
    const val PHOTO_PREPARATION_FAILED_MESSAGE =
        "Could not prepare the selected photos. Tap Next to try again."

    fun isMixed(items: List<KindredMediaItem>): Boolean =
        items.any { it.isVideo } && items.any { !it.isVideo }

    /** Recoverable failure text: names the media that failed so the user can deselect or retry. */
    fun preparationFailureMessage(failed: List<KindredMediaItem>): String? = when {
        failed.isEmpty() -> null
        failed.size == 1 ->
            "Couldn't prepare \"${failed.first().displayName}\". Deselect it or tap Next to try again."
        else ->
            "Couldn't prepare ${failed.size} photos. Deselect them or tap Next to try again."
    }
}

/** Which Story surface a picked item opens. Photos open the editor; videos open the preview. */
enum class StoryMediaDestination { EDITOR, VIDEO_PREVIEW }

/**
 * The Story hand-off from [com.example.ui.components.KindredMediaPicker] into the Story studio.
 *
 * A Story carries exactly one item, so extra selections are dropped rather than silently uploaded,
 * and the item's own type decides whether the editor or the video preview opens. Kept free of
 * Android/Compose types so the hand-off is unit-testable.
 */
object StoryMediaHandoff {
    fun toStudio(selected: List<KindredMediaItem>): List<KindredMediaItem> = selected.take(1)

    fun destinationFor(item: KindredMediaItem): StoryMediaDestination =
        if (item.isVideo) StoryMediaDestination.VIDEO_PREVIEW else StoryMediaDestination.EDITOR
}

/**
 * Ordered, duplicate-free selection state. Kept free of Android/Compose types so the rules are
 * unit-testable: order is preserved for the editor, duplicates are ignored, and the configurable
 * maximum is enforced (a single-item limit replaces instead of blocking, as expected for Stories).
 */
data class MediaSelectionState(
    val selected: List<KindredMediaItem> = emptyList(),
    /** Item currently framed by the large preview, independent of selection order. */
    val activeId: Long? = null,
    val selectionMode: Boolean = false,
    val maxSelection: Int = 1,
    val allowMixedMedia: Boolean = true,
    val maxVideos: Int = Int.MAX_VALUE
) {
    val count: Int get() = selected.size
    val canProceed: Boolean get() = selected.isNotEmpty()
    val atLimit: Boolean get() = maxSelection > 0 && selected.size >= maxSelection

    fun isSelected(id: Long): Boolean = selected.any { it.id == id }

    /** 1-based position in selection order, used for the numbered badges. */
    fun orderOf(id: Long): Int? {
        val index = selected.indexOfFirst { it.id == id }
        return if (index < 0) null else index + 1
    }

    fun withSelectionMode(enabled: Boolean): MediaSelectionState =
        copy(selectionMode = enabled)

    fun withMaxSelection(max: Int): MediaSelectionState =
        copy(maxSelection = max.coerceAtLeast(1))

    fun withMediaRules(allowMixedMedia: Boolean, maxVideos: Int): MediaSelectionState =
        copy(allowMixedMedia = allowMixedMedia, maxVideos = maxVideos)

    fun clear(): MediaSelectionState = copy(selected = emptyList(), activeId = null)

    fun withActive(id: Long?): MediaSelectionState = copy(activeId = id)

    /** Moves a selected item one or more places, keeping the numbered order the user sees. */
    fun moveSelected(from: Int, to: Int): MediaSelectionState {
        if (from !in selected.indices) return this
        val target = to.coerceIn(0, selected.lastIndex)
        if (target == from) return this
        val reordered = selected.toMutableList()
        val moved = reordered.removeAt(from)
        reordered.add(target, moved)
        return copy(selected = reordered)
    }

    fun toggle(item: KindredMediaItem): MediaSelectionToggle {
        val alreadySelected = selected.any { it.id == item.id || it.uri == item.uri }
        if (alreadySelected) {
            val remaining = selected.filterNot { it.id == item.id }
            return MediaSelectionToggle(
                copy(
                    selected = remaining,
                    activeId = activeId.takeIf { id -> remaining.any { it.id == id } }
                )
            )
        }
        // Each mode declares which media shapes it supports; an unsupported tap is rejected with
        // a reason instead of silently dropping media later in the editor.
        if (!allowMixedMedia) {
            val hasPhoto = selected.any { !it.isVideo }
            val hasVideo = selected.any { it.isVideo }
            if ((item.isVideo && hasPhoto) || (!item.isVideo && hasVideo)) {
                return MediaSelectionToggle(this, MediaSelectionRejection.MIXED_MEDIA)
            }
        }
        if (item.isVideo && maxVideos >= 0 && selected.count { it.isVideo } >= maxVideos) {
            return MediaSelectionToggle(this, MediaSelectionRejection.SINGLE_VIDEO)
        }
        if (atLimit) {
            if (maxSelection == 1) {
                return MediaSelectionToggle(copy(selected = listOf(item), activeId = item.id))
            }
            return MediaSelectionToggle(this, MediaSelectionRejection.MAX_REACHED)
        }
        return MediaSelectionToggle(copy(selected = selected + item, activeId = item.id))
    }
}

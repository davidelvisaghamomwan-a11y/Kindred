package com.example.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.AndroidMediaAccessChecker
import com.example.data.DeviceMediaSource
import com.example.data.MediaAccessChecker
import com.example.data.MediaQueryException
import com.example.data.MediaStoreDeviceMediaSource
import com.example.model.KindredMediaItem
import com.example.model.MediaAlbum
import com.example.model.MediaPickerMode
import com.example.model.PostAspect
import com.example.model.KindredMediaType
import com.example.model.MediaSelectionRejection
import com.example.model.MediaSelectionState
import com.example.model.PostMediaRules
import com.example.util.VideoClipHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val PickerBackground = Color(0xFF000000)
private val PickerTile = Color(0xFF121212)
private val PickerPrimaryText = Color(0xFFFFFFFF)
private val PickerSecondaryText = Color(0xFF9E9E9E)
private val PickerDivider = Color(0xFF1F1F1F)
private val PickerBadge = Color(0xFF0095F6)

private const val PAGE_SIZE = 60
private const val THUMBNAIL_PX = 360

private sealed interface PickerState {
    data object Loading : PickerState
    data object NeedsPermission : PickerState
    data class Ready(
        val albums: List<MediaAlbum>,
        val items: List<KindredMediaItem>,
        val endReached: Boolean,
        /** A query failed but gave us nothing: offer a retry instead of a dead empty grid. */
        val queryFailed: Boolean = false
    ) : PickerState
    data class Failure(val message: String) : PickerState
}

/**
 * Reusable Instagram-style dark media picker used by both Story and Post creation.
 *
 * It only reads device media metadata and returns local [KindredMediaItem]s through
 * [onMediaSelected]. Uploading and publishing stay in the existing Story/Post flows, which use the
 * Cloudflare Worker + Cloudinary pipeline after the user confirms.
 */
@Composable
fun KindredMediaPicker(
    mode: MediaPickerMode,
    onDismiss: () -> Unit,
    onMediaSelected: (List<KindredMediaItem>) -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenCamera: (() -> Unit)? = null,
    maxSelection: Int = if (mode == MediaPickerMode.STORY) 1 else 10,
    initialAlbumId: String? = null,
    /** Host-provided message (e.g. "preparation failed, try again") shown above the grid. */
    notice: String? = null,
    mediaSource: DeviceMediaSource? = null,
    accessChecker: MediaAccessChecker? = null,
    /** Reports the crop framing chosen in the preview so the host can bake it into the export. */
    onAspectChosen: ((Float) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val source = mediaSource ?: remember(context) { MediaStoreDeviceMediaSource(context) }
    val checker = accessChecker ?: remember(context) { AndroidMediaAccessChecker(context) }

    var hasAccess by remember { mutableStateOf(checker.canReadMedia()) }
    var partialAccess by remember { mutableStateOf(checker.hasPartialAccess() && !checker.hasFullAccess()) }
    var permissionDenied by remember { mutableStateOf(false) }
    var permissionRequests by remember { mutableStateOf(0) }
    var state by remember { mutableStateOf<PickerState>(PickerState.Loading) }
    var selectedAlbumId by remember { mutableStateOf(initialAlbumId ?: MediaAlbum.RECENTS) }
    var selection by remember(maxSelection, mode) {
        mutableStateOf(
            MediaSelectionState(maxSelection = maxSelection).withMediaRules(
                allowMixedMedia = mode == MediaPickerMode.STORY,
                maxVideos = if (mode == MediaPickerMode.STORY) 1 else PostMediaRules.MAX_VIDEOS
            )
                // A post picker starts in selection mode, like the reference gallery grid: every
                // tile shows its order badge and tapping adds another photo instead of finishing
                // the pick on the first tap. Single-item pickers keep their tap-to-continue mode.
                .withSelectionMode(maxSelection > 1)
        )
    }
    var reloadKey by remember { mutableStateOf(0) }
    var loadingMore by remember { mutableStateOf(false) }
    var limitNotice by remember { mutableStateOf<String?>(null) }
    var cameraMenuOpen by remember { mutableStateOf(false) }
    var pendingCaptureFile by remember { mutableStateOf<File?>(null) }
    var previewAspect by remember(mode) { mutableStateOf(PostAspect.DEFAULT) }
    var previewId by remember(selectedAlbumId) { mutableStateOf<Long?>(null) }

    val gridState: LazyGridState = rememberLazyGridState()

    fun syncAccessState(): Boolean {
        val previous = hasAccess
        hasAccess = checker.canReadMedia()
        partialAccess = checker.hasPartialAccess() && !checker.hasFullAccess()
        return hasAccess != previous || (hasAccess && partialAccess)
    }

    fun reloadMedia(refreshCache: Boolean = true) {
        // Re-read the real grant first: the user may have changed it in system settings.
        syncAccessState()
        scope.launch {
            if (refreshCache) source.refresh()
            reloadKey++
        }
    }

    DisposableEffect(lifecycleOwner, checker) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // Returning from system settings (or the picker) may have changed the grant.
                if (syncAccessState()) {
                    permissionDenied = false
                    reloadMedia()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionRequests++
        // A request is not a grant: always re-read the real grant state afterwards.
        syncAccessState()
        permissionDenied = !hasAccess
        reloadMedia()
    }

    val systemPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = maxSelection.coerceAtLeast(2))
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val mapped = mutableListOf<KindredMediaItem>()
            var failed = 0
            uris.forEach { uri ->
                // Photo Picker grants are per-session on many OEM builds; extend where allowed so
                // preparation and upload keep access to the exact URI the user picked.
                runCatching { source.persistSelectionAccess(uri) }
                val item = runCatching { source.readMedia(uri) }.getOrNull()
                if (item != null) mapped += item else failed++
            }
            if (mapped.isNotEmpty()) {
                limitNotice = if (failed > 0) {
                    "$failed selected item${if (failed == 1) "" else "s"} could not be read. The rest were kept."
                } else null
                onMediaSelected(mapped.take(maxSelection))
            } else {
                limitNotice = "Could not read the selected media. Choose it again or allow photo access."
            }
        }
    }

    val takePhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { saved ->
        val file = pendingCaptureFile
        pendingCaptureFile = null
        if (saved && file != null && file.length() > 0L) {
            val uri = runCatching {
                androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
            }.getOrNull()
            if (uri != null) {
                scope.launch {
                    val item = runCatching { source.readMedia(uri) }.getOrNull()
                    if (item != null) onMediaSelected(listOf(item)) else limitNotice = "Could not load the captured photo."
                }
            }
        }
    }

    val captureVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CaptureVideo()
    ) { saved ->
        val file = pendingCaptureFile
        pendingCaptureFile = null
        if (saved && file != null && file.length() > 0L) {
            val uri = runCatching {
                androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
            }.getOrNull()
            if (uri != null) {
                scope.launch {
                    val item = runCatching { source.readMedia(uri) }.getOrNull()
                    if (item != null) onMediaSelected(listOf(item)) else limitNotice = "Could not load the captured video."
                }
            }
        }
    }

    fun launchSystemCamera(photo: Boolean) {
        val (file, uri) = if (photo) {
            VideoClipHelper.createCaptureStoryPhotoUri(context)
        } else {
            VideoClipHelper.createCaptureStoryVideoUri(context)
        }
        pendingCaptureFile = file
        runCatching { if (photo) takePhotoLauncher.launch(uri) else captureVideoLauncher.launch(uri) }
    }

    LaunchedEffect(selectedAlbumId, hasAccess, reloadKey, source) {
        if (!hasAccess) {
            state = PickerState.NeedsPermission
            return@LaunchedEffect
        }
        state = PickerState.Loading
        state = try {
            val albums = source.loadAlbums()
            val page = source.loadMedia(selectedAlbumId, PAGE_SIZE, 0)
            PickerState.Ready(
                // Albums come only from real rows; a static album list would recreate the
                // "Videos album shown but empty" report when a query returns nothing.
                albums = albums.ifEmpty { listOf(MediaAlbum.recents) },
                items = page,
                endReached = page.size < PAGE_SIZE,
                queryFailed = page.isEmpty() &&
                    (source as? MediaStoreDeviceMediaSource)?.lastQueryFailed() == true
            )
        } catch (e: MediaQueryException) {
            PickerState.Failure(e.message ?: "Could not read photos and videos on this device.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PickerState.Failure(e.localizedMessage ?: "Could not load your media.")
        }
        gridState.scrollToItem(0)
    }

    LaunchedEffect(gridState, selectedAlbumId, hasAccess) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { lastVisible ->
                val ready = state as? PickerState.Ready ?: return@collect
                if (loadingMore || ready.endReached) return@collect
                if (lastVisible >= ready.items.size - 6) {
                    loadingMore = true
                    val next = runCatching {
                        source.loadMedia(selectedAlbumId, PAGE_SIZE, ready.items.size)
                    }.getOrDefault(emptyList())
                    val merged = (ready.items + next).distinctBy { it.id }
                    state = ready.copy(items = merged, endReached = next.size < PAGE_SIZE)
                    loadingMore = false
                }
            }
    }

    fun deliver(items: List<KindredMediaItem>) {
        if (items.isEmpty()) return
        onMediaSelected(items.take(maxSelection))
    }

    fun showRejection(rejection: MediaSelectionRejection) {
        limitNotice = when (rejection) {
            MediaSelectionRejection.MIXED_MEDIA -> PostMediaRules.MIXED_MEDIA_MESSAGE
            MediaSelectionRejection.SINGLE_VIDEO -> PostMediaRules.SINGLE_VIDEO_MESSAGE
            MediaSelectionRejection.MAX_REACHED -> "You can select up to $maxSelection items"
            MediaSelectionRejection.NONE -> null
        }
    }

    /** Camera results follow the same media-shape rules as gallery taps. */
    fun cameraAllowedFor(photo: Boolean): Boolean {
        val result = selection.toggle(
            KindredMediaItem(
                id = -1L,
                uri = Uri.parse("kindred://camera/probe"),
                type = if (photo) KindredMediaType.IMAGE else KindredMediaType.VIDEO
            )
        )
        if (result.rejection != MediaSelectionRejection.NONE) {
            showRejection(result.rejection)
            return false
        }
        limitNotice = null
        return true
    }

    fun handleItemTap(item: KindredMediaItem) {
        previewId = item.id
        // A Story carries exactly one item, so a tap always continues with that item — including
        // while the Select affordance is active (otherwise Story selection mode would dead-end,
        // because its header shows settings instead of Next).
        if (mode == MediaPickerMode.STORY) {
            selection = selection.toggle(item).state
            deliver(listOf(item))
            return
        }
        // A single-item picker has nothing to accumulate, so a tap continues straight away.
        if (maxSelection <= 1) {
            deliver(listOf(item))
            return
        }
        // Multi-item pickers (posts) only hand off on Next. Tapping used to deliver here, which
        // ended the pick with exactly one photo and made several-photo posts impossible.
        val result = selection.withSelectionMode(true).toggle(item)
        selection = result.state
        if (result.rejection != MediaSelectionRejection.NONE) {
            showRejection(result.rejection)
        } else {
            limitNotice = null
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = PickerBackground) {
        Column(modifier = Modifier.fillMaxSize()) {
            PickerHeader(
                mode = mode,
                canProceed = selection.canProceed,
                onDismiss = onDismiss,
                onOpenSettings = onOpenSettings,
                onRefresh = { reloadMedia() },
                onNext = {
                    if (mode == MediaPickerMode.STORY) {
                        deliver(selection.selected.take(1))
                    } else {
                        deliver(selection.selected)
                    }
                }
            )

            if (partialAccess && hasAccess) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF141414))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Only your selected photos are visible",
                        color = PickerSecondaryText,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f).testTag("media_picker_partial_access")
                    )
                    TextButton(
                        onClick = { permissionsLauncher.launch(checker.requiredPermissions()) },
                        modifier = Modifier.testTag("media_picker_partial_allow_full")
                    ) {
                        Text("Allow full access", color = PickerPrimaryText, fontSize = 12.sp)
                    }
                }
            }

            if (mode == MediaPickerMode.POST) {
                val readyItems = (state as? PickerState.Ready)?.items.orEmpty()
                val focusedId = previewId ?: selection.activeId
                val previewItem = readyItems.firstOrNull { it.id == focusedId }
                    ?: readyItems.firstOrNull { it.id == selection.activeId }
                    ?: readyItems.firstOrNull()
                if (previewItem != null) {
                    val order = selection.orderOf(previewItem.id)
                    SelectionPreviewCanvas(
                        item = previewItem,
                        order = order,
                        aspect = previewAspect,
                        onToggleAspect = {
                            previewAspect = previewAspect.toggled()
                            onAspectChosen?.invoke(previewAspect.ratio)
                        },
                        canReorder = order != null && selection.count > 1,
                        onMoveEarlier = {
                            val from = selection.selected.indexOfFirst { it.id == previewItem.id }
                            if (from > 0) selection = selection.moveSelected(from, from - 1)
                        },
                        onMoveLater = {
                            val from = selection.selected.indexOfFirst { it.id == previewItem.id }
                            if (from >= 0 && from < selection.selected.lastIndex) {
                                selection = selection.moveSelected(from, from + 1)
                            }
                        }
                    )
                }
            }

            PickerAlbumRow(
                albumName = (state as? PickerState.Ready)
                    ?.albums
                    ?.firstOrNull { it.id == selectedAlbumId }
                    ?.name
                    ?: MediaAlbum.recents.name,
                albums = (state as? PickerState.Ready)?.albums.orEmpty(),
                selectionMode = selection.selectionMode,
                selectedCount = selection.count,
                maxSelection = maxSelection,
                onAlbumSelected = { album ->
                    limitNotice = null
                    selectedAlbumId = album.id
                },
                onToggleSelectionMode = {
                    limitNotice = null
                    selection = selection.withSelectionMode(!selection.selectionMode).let {
                        if (it.selectionMode) it else it.clear()
                    }
                }
            )

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (val current = state) {
                    PickerState.Loading -> PickerCenteredMessage {
                        CircularProgressIndicator(
                            color = PickerPrimaryText,
                            strokeWidth = 2.dp,
                            modifier = Modifier.testTag("media_picker_loading")
                        )
                    }

                    PickerState.NeedsPermission -> PickerPermissionState(
                        permanentlyDenied = permissionDenied && permissionRequests >= 2,
                        partialAccess = partialAccess,
                        onRequestAccess = { permissionsLauncher.launch(checker.requiredPermissions()) },
                        onRetryAccess = { reloadMedia() },
                        onOpenAppSettings = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null)
                                    )
                                )
                            }
                        },
                        onUseSystemPicker = {
                            systemPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        }
                    )

                    is PickerState.Failure -> PickerCenteredMessage {
                        Text(
                            text = current.message,
                            color = PickerPrimaryText,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = { reloadMedia() },
                            modifier = Modifier.testTag("media_picker_failure_retry")
                        ) { Text("Try again") }
                    }

                    is PickerState.Ready -> {
                        LazyVerticalGrid(
                                state = gridState,
                                columns = GridCells.Fixed(4),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .navigationBarsPadding()
                                    .testTag("media_picker_grid")
                            ) {
                                item(key = "camera_tile", span = { GridItemSpan(1) }) {
                                    Box {
                                    CameraTile(
                                        enabled = true,
                                        onClick = {
                                            if (onOpenCamera != null) {
                                                onOpenCamera()
                                            } else {
                                                cameraMenuOpen = true
                                            }
                                        }
                                    )
                                    DropdownMenu(
                                        expanded = cameraMenuOpen,
                                        onDismissRequest = { cameraMenuOpen = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Take photo") },
                                            leadingIcon = {
                                                Icon(Icons.Filled.PhotoCamera, contentDescription = null)
                                            },
                                            onClick = {
                                                cameraMenuOpen = false
                                                if (cameraAllowedFor(photo = true)) {
                                                    launchSystemCamera(photo = true)
                                                }
                                            },
                                            modifier = Modifier.testTag("media_picker_camera_photo")
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Record video") },
                                            leadingIcon = {
                                                Icon(Icons.Filled.Videocam, contentDescription = null)
                                            },
                                            onClick = {
                                                cameraMenuOpen = false
                                                if (cameraAllowedFor(photo = false)) {
                                                    launchSystemCamera(photo = false)
                                                }
                                            },
                                            modifier = Modifier.testTag("media_picker_camera_video")
                                        )
                                    }
                                    }
                                }

                                items(current.items, key = { it.id }) { item ->
                                    MediaThumbnailTile(
                                        item = item,
                                        selectionMode = selection.selectionMode,
                                        order = selection.orderOf(item.id),
                                        onClick = { handleItemTap(item) }
                                    )
                                }

                                if (current.items.isEmpty()) {
                                    // The camera tile stays first even when the album is empty.
                                    item(key = "empty_album", span = { GridItemSpan(4) }) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(260.dp)
                                                .testTag("media_picker_empty_state"),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.PhotoLibrary,
                                                contentDescription = null,
                                                tint = PickerSecondaryText,
                                                modifier = Modifier.size(40.dp)
                                            )
                                            Spacer(Modifier.height(10.dp))
                                            Text("No photos or videos", color = PickerPrimaryText, fontWeight = FontWeight.SemiBold)
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = if (current.queryFailed) {
                                                    "Your library could not be read. Tap refresh to try again."
                                                } else if (partialAccess) {
                                                    "Kindred can only see the photos you shared. Allow full access or pick with Android."
                                                } else {
                                                    "Try another album"
                                                },
                                                color = PickerSecondaryText,
                                                fontSize = 13.sp,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                modifier = Modifier.padding(horizontal = 24.dp)
                                            )
                                            Spacer(Modifier.height(8.dp))
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                OutlinedButton(
                                                    onClick = { reloadMedia() },
                                                    modifier = Modifier.testTag("media_picker_retry")
                                                ) {
                                                    Text("Refresh", color = PickerPrimaryText)
                                                }
                                                if (partialAccess) {
                                                    OutlinedButton(
                                                        onClick = {
                                                            permissionsLauncher.launch(checker.requiredPermissions())
                                                        },
                                                        modifier = Modifier.testTag("media_picker_empty_allow_full")
                                                    ) {
                                                        Text("Allow full access", color = PickerPrimaryText)
                                                    }
                                                }
                                                OutlinedButton(
                                                    onClick = {
                                                        systemPickerLauncher.launch(
                                                            PickVisualMediaRequest(
                                                                ActivityResultContracts.PickVisualMedia.ImageAndVideo
                                                            )
                                                        )
                                                    },
                                                    modifier = Modifier.testTag("media_picker_empty_system_picker")
                                                ) {
                                                    Text("Android picker", color = PickerPrimaryText)
                                                }
                                            }
                                        }
                                    }
                                }

                                if (!current.endReached && current.items.isNotEmpty()) {
                                    item(key = "loading_more", span = { GridItemSpan(4) }) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(56.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator(
                                                color = PickerSecondaryText,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                    }
                }

                (notice ?: limitNotice)?.let { message ->
                    Surface(
                        color = Color(0xFF262626),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(16.dp)
                    ) {
                        Text(
                            text = message,
                            color = PickerPrimaryText,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .testTag("media_picker_limit_notice")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerHeader(
    mode: MediaPickerMode,
    canProceed: Boolean,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
    onNext: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("media_picker_close")
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Close",
                tint = PickerPrimaryText,
                modifier = Modifier.size(26.dp)
            )
        }

        Text(
            text = if (mode == MediaPickerMode.STORY) "Add to story" else "New post",
            color = PickerPrimaryText,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp)
                .testTag("media_picker_title")
        )

        IconButton(
            onClick = onRefresh,
            modifier = Modifier.testTag("media_picker_refresh")
        ) {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = "Refresh media",
                tint = PickerPrimaryText,
                modifier = Modifier.size(22.dp)
            )
        }

        if (mode == MediaPickerMode.STORY) {
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("media_picker_settings")
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = "Story settings",
                    tint = PickerPrimaryText,
                    modifier = Modifier.size(24.dp)
                )
            }
        } else {
            TextButton(
                onClick = onNext,
                enabled = canProceed,
                modifier = Modifier.testTag("media_picker_next")
            ) {
                Text(
                    text = "Next",
                    color = if (canProceed) PickerBadge else PickerSecondaryText,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                )
            }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(PickerDivider)
    )
}

@Composable
private fun PickerAlbumRow(
    albumName: String,
    albums: List<MediaAlbum>,
    selectionMode: Boolean,
    selectedCount: Int,
    maxSelection: Int,
    onAlbumSelected: (MediaAlbum) -> Unit,
    onToggleSelectionMode: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { menuOpen = true }
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .testTag("media_picker_album_selector"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = albumName,
                color = PickerPrimaryText,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("media_picker_album_name"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.Filled.ExpandMore,
                contentDescription = "Choose album",
                tint = PickerPrimaryText,
                modifier = Modifier.size(20.dp)
            )
        }

        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            albums.forEach { album ->
                DropdownMenuItem(
                    text = { Text(if (album.count > 0) "${album.name} (${album.count})" else album.name) },
                    trailingIcon = {
                        if (album.name == albumName) {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    },
                    onClick = {
                        menuOpen = false
                        onAlbumSelected(album)
                    },
                    modifier = Modifier.testTag("media_picker_album_${album.id}")
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        if (selectionMode) {
            Text(
                text = "$selectedCount/$maxSelection",
                color = PickerSecondaryText,
                fontSize = 13.sp,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .testTag("media_picker_selection_count")
            )
        }

        TextButton(
            onClick = onToggleSelectionMode,
            modifier = Modifier.testTag("media_picker_select_toggle")
        ) {
            Text(
                text = if (selectionMode) "Cancel" else "Select",
                color = PickerPrimaryText,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun CameraTile(enabled: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(2.dp))
            .background(PickerTile)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("media_picker_camera_tile"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Filled.CameraAlt,
            contentDescription = "Open camera",
            tint = PickerPrimaryText,
            modifier = Modifier.size(26.dp)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = "Camera", color = PickerPrimaryText, fontSize = 11.sp)
    }
}

@Composable
private fun MediaThumbnailTile(
    item: KindredMediaItem,
    selectionMode: Boolean,
    order: Int?,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(2.dp))
            .background(PickerTile)
            .clickable(onClick = onClick)
            .testTag("media_picker_item_${item.id}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("media_picker_thumbnail_container_${item.id}")
        ) {
            if (item.isVideo) {
                VideoThumbnail(context = context, item = item)
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Videocam,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(10.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = item.formattedDuration ?: "0:00",
                        color = Color.White,
                        fontSize = 10.sp,
                        modifier = Modifier.testTag("media_picker_duration_${item.id}")
                    )
                }
            } else {
                MediaImageThumbnail(context = context, item = item, modifier = Modifier.fillMaxSize())
            }
        }

        if (selectionMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (order != null) PickerBadge else Color.Black.copy(alpha = 0.35f))
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (order != null) {
                    Text(
                        text = order.toString(),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("media_picker_badge_${item.id}")
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerCenteredMessage(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            content()
        }
    }
}

@Composable
private fun PickerPermissionState(
    permanentlyDenied: Boolean,
    partialAccess: Boolean,
    onRequestAccess: () -> Unit,
    onRetryAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onUseSystemPicker: () -> Unit
) {
    PickerCenteredMessage {
        Icon(
            imageVector = Icons.Filled.PhotoLibrary,
            contentDescription = null,
            tint = PickerSecondaryText,
            modifier = Modifier.size(44.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (partialAccess) "Only selected photos are available" else "Allow access to your photos",
            color = PickerPrimaryText,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("media_picker_permission_title")
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (partialAccess) {
                "Kindred can only see the photos you chose to share. Allow full access to browse every album."
            } else {
                "Kindred needs access to your photos and videos so you can share them in stories and posts."
            },
            color = PickerSecondaryText,
            fontSize = 13.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onRequestAccess,
            colors = ButtonDefaults.buttonColors(containerColor = PickerBadge),
            modifier = Modifier.testTag("media_picker_grant_access")
        ) {
            Text(if (partialAccess) "Allow full access" else "Allow access")
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onOpenAppSettings,
            modifier = Modifier.testTag("media_picker_open_settings")
        ) {
            Text(if (permanentlyDenied) "Open settings" else "App settings")
        }
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = onRetryAccess,
            modifier = Modifier.testTag("media_picker_permission_retry")
        ) {
            Text("I already allowed access", color = PickerSecondaryText, fontSize = 13.sp)
        }
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = onUseSystemPicker,
            modifier = Modifier.testTag("media_picker_system_picker")
        ) {
            Text("Use Android photo picker", color = PickerSecondaryText, fontSize = 13.sp)
        }
    }
}

/**
 * Large framing preview above the grid.
 *
 * The image is drawn with [ContentScale.Crop] inside a box locked to [PostAspect.ratio], which
 * centres the source and trims the overflowing dimension — the exact centred crop
 * [KindredPhotoFilterProcessor.exportJpegDataUrl] applies, so the framing previewed here is the
 * framing that gets compressed, uploaded to Cloudflare and referenced in the post document.
 */
@Composable
private fun SelectionPreviewCanvas(
    item: KindredMediaItem,
    order: Int?,
    aspect: PostAspect,
    onToggleAspect: () -> Unit,
    canReorder: Boolean,
    onMoveEarlier: () -> Unit,
    onMoveLater: () -> Unit
) {
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag("media_picker_preview"),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect.ratio)
                .clip(RoundedCornerShape(10.dp))
                .background(PickerTile),
            contentAlignment = Alignment.Center
        ) {
            if (item.isVideo) {
                VideoThumbnail(context = context, item = item)
            } else {
                MediaImageThumbnail(
                    context = context,
                    item = item,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (order != null) {
                Text(
                    text = order.toString(),
                    color = PickerPrimaryText,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 14.dp)
                        .testTag("media_picker_preview_badge")
                )
            }

            TextButton(
                onClick = onToggleAspect,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                    .testTag("media_picker_aspect_toggle")
            ) {
                Text(
                    text = aspect.label,
                    color = PickerPrimaryText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (canReorder) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PreviewOrderButton(
                        icon = Icons.Filled.KeyboardArrowLeft,
                        label = "Move earlier",
                        tag = "media_picker_move_earlier",
                        onClick = onMoveEarlier
                    )
                    PreviewOrderButton(
                        icon = Icons.Filled.KeyboardArrowRight,
                        label = "Move later",
                        tag = "media_picker_move_later",
                        onClick = onMoveLater
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewOrderButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tag: String,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(30.dp)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
            .testTag(tag)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = PickerPrimaryText,
            modifier = Modifier.size(18.dp)
        )
    }
}

/** Real video frame thumbnail, decoded through MediaStore with a MediaMetadataRetriever fallback. */
@Composable
private fun VideoThumbnail(context: Context, item: KindredMediaItem) {
    val bitmap by androidx.compose.runtime.produceState<Bitmap?>(
        initialValue = null,
        key1 = item.uri,
        key2 = THUMBNAIL_PX
    ) {
        value = loadVideoThumbnail(context, item.uri, THUMBNAIL_PX)
    }
    val frame = bitmap
    if (frame != null) {
        androidx.compose.foundation.Image(
            bitmap = frame.asImageBitmap(),
            contentDescription = item.displayName ?: "Video",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .testTag("media_picker_thumbnail_${item.id}")
        )
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.Videocam,
                contentDescription = null,
                tint = PickerSecondaryText,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

/**
 * Real photo thumbnail with two independent decoders: Coil first, then MediaStore's own thumbnail
 * API. A failed decode shows an icon instead of a silently blank tile.
 */
@Composable
private fun MediaImageThumbnail(
    context: Context,
    item: KindredMediaItem,
    modifier: Modifier = Modifier
) {
    var loadFailed by remember(item.uri) { mutableStateOf(false) }

    if (!loadFailed) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(item.uri)
                .size(THUMBNAIL_PX)
                .crossfade(120)
                .build(),
            contentDescription = item.displayName ?: "Photo",
            contentScale = ContentScale.Crop,
            modifier = modifier.testTag("media_picker_thumbnail_${item.id}"),
            onError = { loadFailed = true }
        )
        return
    }

    val bitmap by androidx.compose.runtime.produceState<Bitmap?>(
        initialValue = null,
        key1 = item.uri,
        key2 = THUMBNAIL_PX
    ) {
        value = loadImageThumbnail(context, item.uri, THUMBNAIL_PX)
    }
    if (bitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = item.displayName ?: "Photo",
            contentScale = ContentScale.Crop,
            modifier = modifier.testTag("media_picker_thumbnail_${item.id}")
        )
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.PhotoLibrary,
                contentDescription = null,
                tint = PickerSecondaryText,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

private suspend fun loadImageThumbnail(
    context: Context,
    uri: Uri,
    sizePx: Int
): Bitmap? = withContext(Dispatchers.IO) {
    val key = "image:$uri@$sizePx"
    videoThumbnailCache.get(key)?.takeIf { !it.isRecycled }?.let { return@withContext it }

    val bitmap = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
        } else {
            null
        }
    }.getOrNull() ?: runCatching {
        val options = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = 4
        }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            android.graphics.BitmapFactory.decodeStream(stream, null, options)
        }
    }.getOrNull()

    if (bitmap != null) videoThumbnailCache.put(key, bitmap)
    bitmap
}

private val videoThumbnailCache = object : LruCache<String, Bitmap>(24) {
    override fun sizeOf(key: String, value: Bitmap): Int =
        (value.allocationByteCount / 1024).coerceAtLeast(1)
}

private suspend fun loadVideoThumbnail(
    context: Context,
    uri: Uri,
    sizePx: Int
): Bitmap? = withContext(Dispatchers.IO) {
    val key = "$uri@$sizePx"
    videoThumbnailCache.get(key)?.takeIf { !it.isRecycled }?.let { return@withContext it }

    val bitmap = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
        } else {
            null
        }
    }.getOrNull() ?: runCatching {
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.getFrameAtTime(0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    if (bitmap != null) videoThumbnailCache.put(key, bitmap)
    bitmap
}

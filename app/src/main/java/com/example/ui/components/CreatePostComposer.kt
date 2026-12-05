package com.example.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.PublicProfile
import com.example.ui.theme.CoralRose
import com.example.util.MediaImageHelper
import com.example.util.PreparedVideoUpload
import com.example.util.VideoClipHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CreatePostInlineBanner(
    myProfile: PublicProfile?,
    onOpenComposer: () -> Unit,
    onPhotoClick: () -> Unit,
    onVideoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier
            .fillMaxWidth()
            .testTag("create_post_inline_banner")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenComposer),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ProfileAvatarImage(
                    photoDataUrl = myProfile?.photoDataUrl,
                    displayName = myProfile?.displayName ?: "Me",
                    seed = myProfile?.avatarSeed ?: "me",
                    modifier = Modifier.size(42.dp),
                    shape = CircleShape,
                    initialsFontSizeSp = 15
                )

                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = "What's on your mind?",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = onPhotoClick,
                        modifier = Modifier.testTag("inline_add_photo_btn")
                    ) {
                        Icon(Icons.Filled.AddPhotoAlternate, contentDescription = null, tint = CoralRose, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Photo", style = MaterialTheme.typography.labelMedium)
                    }

                    FilledTonalButton(
                        onClick = onVideoClick,
                        modifier = Modifier.testTag("inline_add_video_btn")
                    ) {
                        Icon(Icons.Filled.VideoLibrary, contentDescription = null, tint = CoralRose, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Video", style = MaterialTheme.typography.labelMedium)
                    }
                }

                Button(
                    onClick = onOpenComposer,
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRose),
                    modifier = Modifier.testTag("inline_create_post_btn")
                ) {
                    Text("Post")
                }
            }
        }
    }
}

/** Step one: the caption, the picked photos and the ways to add more media. */
private const val COMPOSER_CAPTION_STEP = 0

/** Step two: filters, crop and adjustments, with the Share button underneath them. */
private const val COMPOSER_EDIT_STEP = 1

@Composable
fun CreatePostComposerSheet(
    myProfile: PublicProfile?,
    initialPhotos: List<String> = emptyList(),
    initialVideo: PreparedVideoUpload? = null,
    uploadProgress: Float? = null,
    onCreateStoryClick: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onPublish: (caption: String, photoDataUrl: String?, photoUrls: List<String>, video: PreparedVideoUpload?) -> Unit,
    onPublishWithResult: ((caption: String, photoDataUrl: String?, photoUrls: List<String>, video: PreparedVideoUpload?, onComplete: (Boolean, String?) -> Unit) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var caption by remember { mutableStateOf("") }
    val photoUrls = remember { mutableStateListOf<String>().apply { addAll(initialPhotos) } }
    val photoEditSettings = remember {
        mutableStateListOf<PhotoEditSettings>().apply {
            repeat(initialPhotos.size.coerceAtMost(6)) { add(PhotoEditSettings()) }
        }
    }
    var selectedPhotoIndex by remember { mutableIntStateOf(0) }
    var preparedVideo by remember { mutableStateOf<PreparedVideoUpload?>(initialVideo) }
    var isPreparingMedia by remember { mutableStateOf(false) }
    var isPublishing by remember { mutableStateOf(false) }
    var publishFailed by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    // Caption first, then the editing step. Photos picked from the inline banner land straight on
    // the caption step, where the picked media and the caption are visible together.
    var step by remember { mutableIntStateOf(COMPOSER_CAPTION_STEP) }

    DisposableEffect(Unit) {
        onDispose {
            VideoClipHelper.cleanupPreparedUpload(preparedVideo)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(6)
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                isPreparingMedia = true
                VideoClipHelper.cleanupPreparedUpload(preparedVideo)
                preparedVideo = null
                val totalTargetCount = (photoUrls.size + uris.size).coerceIn(1, 6)
                val perPhotoMaxBytes = if (totalTargetCount == 1) {
                    340_000
                } else {
                    (460_000 / totalTargetCount).coerceIn(72_000, 128_000)
                }
                val perPhotoMaxDim = if (totalTargetCount == 1) 1280 else 1080
                uris.forEach { uri ->
                    if (photoUrls.size < 6) {
                        val dataUrl = MediaImageHelper.compressUriForFeedPostDataUrl(
                            context = context,
                            uri = uri,
                            maxDim = perPhotoMaxDim,
                            maxRawBytes = perPhotoMaxBytes
                        )
                        if (dataUrl != null && dataUrl !in photoUrls) {
                            photoUrls.add(dataUrl)
                            photoEditSettings.add(PhotoEditSettings())
                            selectedPhotoIndex = photoUrls.lastIndex
                        }
                    }
                }
                isPreparingMedia = false
            }
        }
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isPreparingMedia = true
                photoUrls.clear()
                photoEditSettings.clear()
                selectedPhotoIndex = 0
                val res = VideoClipHelper.prepareVideoForUpload(context, uri)
                isPreparingMedia = false
                res.onSuccess { clip ->
                    VideoClipHelper.cleanupPreparedUpload(preparedVideo)
                    preparedVideo = clip
                }.onFailure { err ->
                    errorMsg = err.localizedMessage ?: "Could not process video"
                }
            }
        }
    }

    // Shared by the Share button and Retry so a failed publish keeps the caption and the edits.
    fun publishPost() {
        if (isPublishing) return
        val trimmedCaption = caption.trim()
        if (trimmedCaption.isBlank() && photoUrls.isEmpty() && preparedVideo == null) {
            errorMsg = "Add a caption or media before posting"
            return
        }
        isPublishing = true
        publishFailed = false
        errorMsg = null
        val finalCaption = trimmedCaption
        val sourcePhotos = photoUrls.toList()
        val editSettings = photoEditSettings.toList()
        val vid = preparedVideo

        scope.launch {
            try {
                // Bake the preview crop, filter and adjustments into each image before upload.
                val exportedPhotos = sourcePhotos.mapIndexed { index, source ->
                    KindredPhotoFilterProcessor.exportJpegDataUrl(
                        source,
                        editSettings.getOrElse(index) { PhotoEditSettings() }
                    ) ?: throw IllegalStateException("Could not export photo ${index + 1}")
                }
                val firstPhoto = exportedPhotos.firstOrNull()
                // The repository removes duplicates between firstPhoto and this list.
                val multiPhotos = if (exportedPhotos.size > 1) exportedPhotos else emptyList()
                kotlinx.coroutines.withTimeout(com.example.data.CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val pubResult = onPublishWithResult
                    if (pubResult != null) {
                        var done = false
                        pubResult(finalCaption, firstPhoto, multiPhotos, vid) { success, errMsg ->
                            done = true
                            isPublishing = false
                            if (success) {
                                onDismiss()
                            } else {
                                if (vid != null && !vid.localCachedFile.exists()) {
                                    preparedVideo = null
                                }
                                publishFailed = true
                                errorMsg = errMsg ?: "Publish failed. Please try again."
                            }
                        }
                        while (!done) { kotlinx.coroutines.delay(100L) }
                    } else {
                        onPublish(finalCaption, firstPhoto, multiPhotos, vid)
                        isPublishing = false
                        onDismiss()
                    }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                android.util.Log.e("CreatePostComposer", "Publish timed out", e)
                if (vid != null && !vid.localCachedFile.exists()) preparedVideo = null
                publishFailed = true
                errorMsg = "Publishing timed out. Check network connection."
                isPublishing = false
            } catch (e: kotlinx.coroutines.CancellationException) {
                isPublishing = false
                throw e
            } catch (e: Exception) {
                android.util.Log.e("CreatePostComposer", "Publish error", e)
                if (vid != null && !vid.localCachedFile.exists()) preparedVideo = null
                publishFailed = true
                errorMsg = e.localizedMessage ?: "Publish failed"
                isPublishing = false
            } finally {
                isPublishing = false
            }
        }
    }

    Dialog(
        // Back press and outside taps must not drop work in flight: the caption, the picked
        // photos and the baked edits only live in this composition. The close button is blocked
        // for the same reason.
        onDismissRequest = { if (!isPublishing && !isPreparingMedia) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(modifier = Modifier.fillMaxSize().imePadding()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 120.dp)
                    .testTag("create_post_composer_sheet"),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Top action bar: X on the caption step, back arrow while editing. Sharing only
                // happens from the button under the editing controls.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            if (isPublishing || isPreparingMedia) return@IconButton
                            if (step == COMPOSER_EDIT_STEP) step = COMPOSER_CAPTION_STEP else onDismiss()
                        }
                    ) {
                        if (step == COMPOSER_EDIT_STEP) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to caption"
                            )
                        } else {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    }
                    Text(
                        text = "New Post",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.width(48.dp))
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (isPreparingMedia) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(color = CoralRose, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("Preparing media...", style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    if (step == COMPOSER_CAPTION_STEP) {
                        ComposerCaptionStep(
                            myProfile = myProfile,
                            photos = photoUrls.toList(),
                            photoAspects = photoEditSettings.map { it.cropAspectRatio },
                            video = preparedVideo,
                            caption = caption,
                            onCaptionChange = { if (it.length <= 1000) caption = it },
                            onPickPhotos = {
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onPickVideo = {
                                videoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                )
                            },
                            onRemoveVideo = {
                                VideoClipHelper.cleanupPreparedUpload(preparedVideo)
                                preparedVideo = null
                            }
                        )
                    } else {
                        ComposerEditStep(
                            photos = photoUrls.toList(),
                            settings = photoEditSettings.toList(),
                            selectedIndex = selectedPhotoIndex,
                            video = preparedVideo,
                            onSelectPhoto = { selectedPhotoIndex = it },
                            onSettingsChange = { index, settings ->
                                if (index in photoEditSettings.indices) photoEditSettings[index] = settings
                            },
                            onApplyToAll = {
                                val selectedSettings = photoEditSettings.getOrNull(selectedPhotoIndex)
                                    ?: PhotoEditSettings()
                                photoEditSettings.indices.forEach { photoEditSettings[it] = selectedSettings }
                                selectedPhotoIndex = selectedPhotoIndex.coerceIn(0, (photoUrls.size - 1).coerceAtLeast(0))
                            },
                            onReset = {
                                if (selectedPhotoIndex in photoEditSettings.indices) {
                                    photoEditSettings[selectedPhotoIndex] = PhotoEditSettings()
                                }
                            },
                            onRemovePhoto = { index ->
                                if (index in photoUrls.indices) photoUrls.removeAt(index)
                                if (index in photoEditSettings.indices) photoEditSettings.removeAt(index)
                                selectedPhotoIndex = selectedPhotoIndex.coerceAtMost((photoUrls.size - 1).coerceAtLeast(0))
                            }
                        )
                    }
                }
            }

            // The single primary action stays pinned over the scrolling content, so a tall photo
            // cannot push Next or Share below the fold. Only media needs the editing step, so a
            // caption-only post shares straight from the caption step.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                    if (isPublishing) {
                        val hasMediaToUpload = preparedVideo != null || photoUrls.isNotEmpty()
                        val progressFraction = (uploadProgress ?: 0f).coerceIn(0f, 1f)
                        val pct = (progressFraction * 100).toInt()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("create_post_upload_progress"),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (hasMediaToUpload) {
                                // Photos and videos both use the real byte-transfer progress from Cloudflare.
                                LinearProgressIndicator(
                                    progress = { progressFraction },
                                    color = CoralRose,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("create_post_upload_progress_bar")
                                )
                                Text(
                                    text = if (preparedVideo != null) {
                                        "Uploading video... $pct%"
                                    } else if (photoUrls.size > 1) {
                                        "Uploading ${photoUrls.size} photos... $pct%"
                                    } else {
                                        "Uploading photo... $pct%"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("create_post_upload_progress_label")
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = CoralRose,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "Sharing post...",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (errorMsg != null) {
                        Text(
                            text = errorMsg.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    if (publishFailed && !isPublishing) {
                        OutlinedButton(
                            onClick = { publishPost() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("composer_retry_btn")
                        ) {
                            Text("Retry", color = CoralRose, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    val hasMedia = photoUrls.isNotEmpty() || preparedVideo != null
                    if (step == COMPOSER_EDIT_STEP || !hasMedia) {
                        Button(
                            onClick = { publishPost() },
                            colors = ButtonDefaults.buttonColors(containerColor = CoralRose),
                            enabled = !isPreparingMedia && !isPublishing &&
                                (hasMedia || caption.isNotBlank()),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("publish_post_submit_btn")
                        ) {
                            if (isPublishing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("Share")
                            }
                        }
                    } else {
                        Button(
                            onClick = {
                                errorMsg = null
                                step = COMPOSER_EDIT_STEP
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = CoralRose),
                            enabled = !isPreparingMedia,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("composer_next_btn")
                        ) {
                            Text("Next")
                        }
                    }
                }
            }
        }
    }
}

/** Caption step: author, the picked media, the caption itself and the ways to add more media. */
@Composable
private fun ComposerCaptionStep(
    myProfile: PublicProfile?,
    photos: List<String>,
    photoAspects: List<Float>,
    video: PreparedVideoUpload?,
    caption: String,
    onCaptionChange: (String) -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideo: () -> Unit,
    onRemoveVideo: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ProfileAvatarImage(
                photoDataUrl = myProfile?.photoDataUrl,
                displayName = myProfile?.displayName ?: "Me",
                seed = myProfile?.avatarSeed ?: "me",
                modifier = Modifier.size(46.dp),
                shape = CircleShape,
                initialsFontSizeSp = 16
            )
            Text(
                text = myProfile?.displayName ?: "Kindred Member",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
        }

        if (photos.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("composer_photo_preview_strip"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(photos.size) { index ->
                    ComposerPhotoPreview(
                        dataUrl = photos[index],
                        aspect = photoAspects.getOrElse(index) { 4f / 5f },
                        modifier = Modifier.fillParentMaxWidth(if (photos.size == 1) 1f else 0.82f)
                    )
                }
            }
        }

        if (video != null) {
            ComposerVideoPreview(video = video, onRemove = onRemoveVideo)
        }

        OutlinedTextField(
            value = caption,
            onValueChange = onCaptionChange,
            placeholder = { Text("Write a caption…") },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .testTag("composer_caption_input")
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(
                onClick = onPickPhotos,
                modifier = Modifier
                    .weight(1f)
                    .testTag("composer_pick_photos_btn")
            ) {
                Icon(Icons.Filled.AddPhotoAlternate, contentDescription = null, tint = CoralRose)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add Photos")
            }

            OutlinedButton(
                onClick = onPickVideo,
                modifier = Modifier
                    .weight(1f)
                    .testTag("composer_pick_video_btn")
            ) {
                Icon(Icons.Filled.VideoLibrary, contentDescription = null, tint = CoralRose)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add Video")
            }
        }
    }
}

/** Editing step: the same preview the export crops and colours, plus the Share action below it. */
@Composable
private fun ComposerEditStep(
    photos: List<String>,
    settings: List<PhotoEditSettings>,
    selectedIndex: Int,
    video: PreparedVideoUpload?,
    onSelectPhoto: (Int) -> Unit,
    onSettingsChange: (Int, PhotoEditSettings) -> Unit,
    onApplyToAll: () -> Unit,
    onReset: () -> Unit,
    onRemovePhoto: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            photos.isNotEmpty() -> KindredPhotoEditor(
                photos = photos,
                settings = settings,
                selectedIndex = selectedIndex,
                onSelectPhoto = onSelectPhoto,
                onSettingsChange = onSettingsChange,
                onApplyToAll = onApplyToAll,
                onReset = onReset,
                onRemovePhoto = onRemovePhoto,
                modifier = Modifier.testTag("composer_photo_filter_editor")
            )

            video != null -> {
                ComposerVideoPreview(video = video, onRemove = null)
                Text(
                    text = "Video clips keep their own framing, so there are no photo filters to apply.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            else -> Text(
                text = "Nothing to edit with a text-only post. Tap Share to publish your caption.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Cropped exactly like the exported JPEG: the same centred crop, at the chosen ratio. */
@Composable
private fun ComposerPhotoPreview(
    dataUrl: String,
    aspect: Float,
    modifier: Modifier = Modifier
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = dataUrl) {
        value = withContext(Dispatchers.IO) { MediaImageHelper.decodeBase64DataUrl(dataUrl) }
    }
    Box(
        modifier = modifier
            .aspectRatio(aspect.coerceIn(0.5f, 1.5f))
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF17131B))
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = "Selected photo preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            CircularProgressIndicator(
                color = CoralRose,
                strokeWidth = 2.dp,
                modifier = Modifier
                    .size(24.dp)
                    .align(Alignment.Center)
            )
        }
    }
}

@Composable
private fun ComposerVideoPreview(
    video: PreparedVideoUpload,
    onRemove: (() -> Unit)?
) {
    Text(
        text = "Attached Video Clip",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold
    )
    val thumb = remember(video.thumbnailDataUrl) {
        video.thumbnailDataUrl?.let { MediaImageHelper.decodeBase64DataUrl(it) }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(video.feedAspectRatio)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF14101A))
    ) {
        if (thumb != null) {
            Image(bitmap = thumb, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(42.dp).align(Alignment.Center))
        if (onRemove != null) {
            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(32.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Remove video", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

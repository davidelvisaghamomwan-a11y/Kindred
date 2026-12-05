package com.example.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.PublicProfile
import com.example.ui.theme.CoralRose
import com.example.util.PreparedVideoUpload
import com.example.util.MediaImageHelper
import com.example.util.VideoClipHelper
import kotlinx.coroutines.launch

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

private const val COMPOSER_EDIT_STEP = 0
private const val COMPOSER_SETTINGS_STEP = 1

@OptIn(ExperimentalMaterial3Api::class)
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
    var errorMsg by remember { mutableStateOf<String?>(null) }
    // Photo editing and post settings are separate steps, like the reference flow: edit the
    // selected photos, tap Next, then caption and share options. Text-only and video-only posts
    // open straight on the settings step.
    var step by remember {
        mutableIntStateOf(
            if (initialPhotos.isEmpty() && initialVideo == null) COMPOSER_SETTINGS_STEP else COMPOSER_EDIT_STEP
        )
    }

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
                // Freshly picked photos go to the editing step, then Next opens the settings.
                if (photoUrls.isNotEmpty()) step = COMPOSER_EDIT_STEP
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

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
                    .testTag("create_post_composer_sheet"),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Top Action Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val canReturnToEditing = step == COMPOSER_SETTINGS_STEP &&
                        (photoUrls.isNotEmpty() || preparedVideo != null)
                    IconButton(
                        onClick = {
                            if (canReturnToEditing) step = COMPOSER_EDIT_STEP else onDismiss()
                        }
                    ) {
                        if (canReturnToEditing) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to editing"
                            )
                        } else {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    }
                    Text(
                        text = "New Post",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(
                        onClick = {
                            if (isPublishing) return@TextButton
                            val trimmedCaption = caption.trim()
                            if (trimmedCaption.isBlank() && photoUrls.isEmpty() && preparedVideo == null) {
                                errorMsg = "Add a caption or media before posting"
                                return@TextButton
                            }
                            isPublishing = true
                            errorMsg = null
                            val finalCaption = trimmedCaption
                            val sourcePhotos = photoUrls.toList()
                            val editSettings = photoEditSettings.toList()
                            val vid = preparedVideo

                            scope.launch {
                                try {
                                    // Bake the preview edits into each selected image before upload.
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
                                    errorMsg = "Publishing timed out. Check network connection."
                                    isPublishing = false
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    isPublishing = false
                                    throw e
                                } catch (e: Exception) {
                                    android.util.Log.e("CreatePostComposer", "Publish error", e)
                                    if (vid != null && !vid.localCachedFile.exists()) preparedVideo = null
                                    errorMsg = e.localizedMessage ?: "Publish failed"
                                    isPublishing = false
                                } finally {
                                    isPublishing = false
                                }
                            }
                        },
                        enabled = !isPreparingMedia && !isPublishing && (caption.isNotBlank() || photoUrls.isNotEmpty() || preparedVideo != null),
                        modifier = Modifier.testTag("publish_post_submit_btn")
                    ) {
                        if (isPublishing) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = CoralRose, strokeWidth = 2.dp)
                        } else {
                            Text("Share", color = CoralRose, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (step == COMPOSER_EDIT_STEP) {
                // Author Header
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
                    Column {
                        Text(
                            text = myProfile?.displayName ?: "Kindred Member",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Loading media
                if (isPreparingMedia) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(color = CoralRose, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Preparing media...", style = MaterialTheme.typography.bodySmall)
                    }
                }

                // Original photo data URLs stay unchanged while filters are previewed.
                // The selected edits are exported to JPEG only when the user shares.
                if (photoUrls.isNotEmpty()) {
                    KindredPhotoEditor(
                        photos = photoUrls.toList(),
                        settings = photoEditSettings.toList(),
                        selectedIndex = selectedPhotoIndex,
                        onSelectPhoto = { selectedPhotoIndex = it },
                        onSettingsChange = { index, settings ->
                            if (index in photoEditSettings.indices) photoEditSettings[index] = settings
                        },
                        onApplyToAll = {
                            val selectedSettings = photoEditSettings.getOrNull(selectedPhotoIndex) ?: PhotoEditSettings()
                            photoEditSettings.indices.forEach { photoEditSettings[it] = selectedSettings }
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
                        },
                        modifier = Modifier.testTag("composer_photo_filter_editor")
                    )
                }

                if (preparedVideo != null) {
                    val clip = preparedVideo!!
                    Text(
                        text = "Attached Video Clip",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    val thumb = remember(clip.thumbnailDataUrl) {
                        clip.thumbnailDataUrl?.let { MediaImageHelper.decodeBase64DataUrl(it) }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(clip.feedAspectRatio)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF14101A))
                    ) {
                        if (thumb != null) {
                            Image(bitmap = thumb, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        }
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(42.dp).align(Alignment.Center))
                        IconButton(
                            onClick = {
                                VideoClipHelper.cleanupPreparedUpload(preparedVideo)
                                preparedVideo = null
                            },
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

                // Add Media Buttons
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("composer_pick_photos_btn")
                    ) {
                        Icon(Icons.Filled.AddPhotoAlternate, contentDescription = null, tint = CoralRose)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Photos")
                    }

                    OutlinedButton(
                        onClick = {
                            videoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("composer_pick_video_btn")
                    ) {
                        Icon(Icons.Filled.VideoLibrary, contentDescription = null, tint = CoralRose)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Video")
                    }
                }

                Button(
                    onClick = { step = COMPOSER_SETTINGS_STEP },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRose),
                    enabled = !isPreparingMedia && (photoUrls.isNotEmpty() || preparedVideo != null),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("composer_edit_next_btn")
                ) {
                    Text("Next")
                }
                }

                if (step == COMPOSER_SETTINGS_STEP) {
                    PostComposerSettingsBody(
                        caption = caption,
                        onCaptionChange = { if (it.length <= 1000) caption = it },
                        thumbnailDataUrl = photoUrls.firstOrNull(),
                        // A composer opened without media still needs a way in, since the
                        // Add Photos control lives on the editing step.
                        onAddMedia = if (photoUrls.isEmpty() && preparedVideo == null) {
                            {
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                        } else {
                            null
                        }
                    )
                }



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
                            // Videos and photos both use the real byte-transfer progress from Cloudflare.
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
            }
        }
    }
}

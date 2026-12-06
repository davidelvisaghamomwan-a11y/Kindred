package com.example.ui.components

import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.model.PublicProfile
import com.example.ui.theme.GrandHotelFamily
import com.example.ui.theme.PlusJakartaSansFamily
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Download
import com.example.util.MediaDownloadHelper
import com.example.util.MediaImageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

internal val StoryEditorBlue = Color(0xFF0095F6)
private val StoryCloseFriendsGreen = Color(0xFF1ED760)
private val FloatingControlBg = Color(0x8A111118)

private data class StoryEditorSnapshot(
    val elements: List<StoryEditorElement>,
    val filter: StoryFilterPreset,
    val brightness: Float,
    val contrast: Float,
    val saturation: Float,
    val backdrop: StoryBackdropPreset,
    val displayMode: StoryMediaDisplayMode,
    val cardTransform: StoryCardTransform,
    val sparkleEffect: StorySparkleEffect
)

internal enum class StoryEditorTool {
    BACKDROP,
    FILTERS,
    ADJUST,
    TEXT,
    EMOJI,
    STICKERS
}

data class StoryVideoExportSpec(
    val overlayBitmap: Bitmap?,
    val backdrop: StoryBackdropPreset,
    val displayMode: StoryMediaDisplayMode,
    val cardTransform: StoryCardTransform,
    val sparkleEffect: StorySparkleEffect
)

/**
 * Full-screen 9:16 social Story creation and editing view:
 * - Customizable multi-stop gradient, solid color, and uploaded photo/video backgrounds
 * - Centered rounded media/icon card mode with soft glow/shadow and pinch/drag/scale gestures
 * - Top floating controls (<, Aa, Stickers/Emoji, Filters/Sparkles, ...)
 * - Bottom publishing action buttons (Your Story & Close Friends / select audience)
 * - Client-side 1080x1920 JPEG/WebP export (and overlay + spec for 1080x1920 MP4 export)
 */
@Composable
fun StoryPhotoEditor(
    sourceDataUrl: String?,
    onCancel: () -> Unit,
    onDone: (editedDataUrl: String) -> Unit,
    modifier: Modifier = Modifier,
    videoFile: File? = null,
    myProfile: PublicProfile? = null,
    friendsAndFollowers: List<PublicProfile> = emptyList(),
    onPickGalleryMedia: (() -> Unit)? = null,
    onPublishPhotoDirect: ((editedDataUrl: String, caption: String, audience: StoryPublishAudience, selectedUids: Set<String>) -> Unit)? = null,
    onPublishVideoDirect: ((spec: StoryVideoExportSpec, caption: String, audience: StoryPublishAudience, selectedUids: Set<String>) -> Unit)? = null,
    isPublishingExternally: Boolean = false
) {
    val baseBitmap = remember(sourceDataUrl) {
        sourceDataUrl?.let { MediaImageHelper.decodeBitmapFromDataUrl(it) }
    }
    val hasMedia = baseBitmap != null || videoFile != null
    val scope = rememberCoroutineScope()

    if (sourceDataUrl != null && baseBitmap == null && videoFile == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("story_editor_error"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("Could not open this photo", color = Color.White)
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(containerColor = StoryEditorBlue)
            ) { Text("Back to Picker") }
        }
        return
    }

    var backdrop by remember { mutableStateOf(StoryBackdropPreset.MAGENTA_VIOLET) }
    var displayMode by remember(hasMedia) {
        mutableStateOf(
            if (hasMedia) StoryMediaDisplayMode.CENTERED_CARD else StoryMediaDisplayMode.CENTERED_CARD
        )
    }
    var cardTransform by remember { mutableStateOf(StoryCardTransform()) }
    var filter by remember { mutableStateOf(StoryFilterPreset.NATURAL) }
    var sparkleEffect by remember { mutableStateOf(StorySparkleEffect.NONE) }
    var brightness by remember { mutableFloatStateOf(0f) }
    var contrast by remember { mutableFloatStateOf(1f) }
    var saturation by remember { mutableFloatStateOf(1f) }
    var exportFormat by remember { mutableStateOf(StoryExportFormat.WEBP) }
    var elements by remember { mutableStateOf(emptyList<StoryEditorElement>()) }
    var selectedElementId by remember { mutableStateOf<Long?>(null) }
    var editingTextElementId by remember { mutableStateOf<Long?>(null) }
    var history by remember { mutableStateOf(emptyList<StoryEditorSnapshot>()) }
    val context = LocalContext.current
    var activeTool by remember { mutableStateOf(StoryEditorTool.FILTERS) }
    var textDraft by remember { mutableStateOf("") }
    var textFont by remember { mutableStateOf(StoryTextFont.STANDARD) }
    var textColor by remember { mutableStateOf(StoryTextColors.first()) }
    var textHasBackground by remember { mutableStateOf(false) }
    var captionDraft by remember { mutableStateOf("") }
    var showCaptionDialog by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showAudienceSheet by remember { mutableStateOf(false) }
    var selectedAudienceUids by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isExporting by remember { mutableStateOf(false) }

    fun pushHistory() {
        history = (history + StoryEditorSnapshot(
            elements = elements,
            filter = filter,
            brightness = brightness,
            contrast = contrast,
            saturation = saturation,
            backdrop = backdrop,
            displayMode = displayMode,
            cardTransform = cardTransform,
            sparkleEffect = sparkleEffect
        )).takeLast(25)
    }

    fun addOrUpdateTextElement() {
        val clean = textDraft.trim()
        if (clean.isBlank()) return
        pushHistory()
        val editId = editingTextElementId
        if (editId != null && elements.any { it.id == editId }) {
            elements = elements.map {
                if (it.id == editId) {
                    it.copy(text = clean, font = textFont, color = textColor, hasBackground = textHasBackground)
                } else it
            }
            selectedElementId = editId
        } else {
            val nextId = (elements.maxOfOrNull { it.id } ?: 0L) + 1L
            elements = elements + StoryEditorElement(
                id = nextId,
                kind = StoryElementKind.TEXT,
                text = clean,
                xFraction = 0.5f,
                yFraction = 0.54f,
                font = textFont,
                color = textColor,
                hasBackground = textHasBackground
            )
            selectedElementId = nextId
        }
        editingTextElementId = null
        textDraft = ""
        activeTool = StoryEditorTool.FILTERS
    }

    fun addElement(kind: StoryElementKind, text: String) {
        pushHistory()
        val nextId = (elements.maxOfOrNull { it.id } ?: 0L) + 1L
        val yPos = when (kind) {
            StoryElementKind.TEXT -> 0.54f
            StoryElementKind.EMOJI -> (0.34f + ((nextId - 1) % 3) * 0.06f).coerceIn(0.25f, 0.44f)
            StoryElementKind.STICKER -> (0.26f + ((nextId - 1) % 3) * 0.06f).coerceIn(0.22f, 0.42f)
        }
        elements = elements + StoryEditorElement(
            id = nextId,
            kind = kind,
            text = text,
            yFraction = yPos,
            scale = if (kind == StoryElementKind.STICKER) 1.15f else 1f
        )
        selectedElementId = nextId
    }

    fun addChip(chip: StoryStickerChip) {
        pushHistory()
        val nextId = (elements.maxOfOrNull { it.id } ?: 0L) + 1L
        elements = elements + StoryEditorElement(
            id = nextId,
            kind = StoryElementKind.TEXT,
            text = chip.label,
            yFraction = (0.40f + ((nextId - 1) % 3) * 0.07f).coerceIn(0.3f, 0.6f),
            scale = 1.1f,
            color = chip.textColor,
            font = StoryTextFont.STANDARD,
            hasBackground = true,
            backgroundColor = chip.backgroundColor
        )
        selectedElementId = nextId
    }

    fun undo() {
        val prev = history.lastOrNull() ?: return
        elements = prev.elements
        filter = prev.filter
        brightness = prev.brightness
        contrast = prev.contrast
        saturation = prev.saturation
        backdrop = prev.backdrop
        displayMode = prev.displayMode
        cardTransform = prev.cardTransform
        sparkleEffect = prev.sparkleEffect
        history = history.dropLast(1)
        if (elements.none { it.id == selectedElementId }) selectedElementId = null
    }

    fun resetAll() {
        pushHistory()
        backdrop = StoryBackdropPreset.MAGENTA_VIOLET
        displayMode = StoryMediaDisplayMode.CENTERED_CARD
        cardTransform = StoryCardTransform()
        filter = StoryFilterPreset.NATURAL
        sparkleEffect = StorySparkleEffect.NONE
        brightness = 0f
        contrast = 1f
        saturation = 1f
        elements = emptyList()
        selectedElementId = null
    }

    suspend fun exportPhoto1080x1920(): String = withContext(Dispatchers.Default) {
        val rendered = renderStoryBitmap(
            base = baseBitmap,
            filter = filter,
            brightness = brightness,
            contrast = contrast,
            saturation = saturation,
            elements = elements,
            backdrop = backdrop,
            displayMode = displayMode,
            cardTransform = cardTransform,
            sparkleEffect = sparkleEffect,
            targetWidth = 1080,
            targetHeight = 1920
        )
        MediaImageHelper.compressStoryBitmapToDataUrl(
            bitmap = rendered,
            useWebP = exportFormat == StoryExportFormat.WEBP,
            maxRawBytes = 220_000
        )
    }

    fun triggerPublish(audience: StoryPublishAudience) {
        if (isExporting || isPublishingExternally) return
        val vid = videoFile
        if (vid != null && onPublishVideoDirect != null) {
            scope.launch {
                isExporting = true
                val overlay = withContext(Dispatchers.Default) {
                    renderVideoOverlayBitmap(elements, sparkleEffect, backdrop)
                }
                isExporting = false
                onPublishVideoDirect(
                    StoryVideoExportSpec(
                        overlayBitmap = overlay,
                        backdrop = backdrop,
                        displayMode = displayMode,
                        cardTransform = cardTransform,
                        sparkleEffect = sparkleEffect
                    ),
                    captionDraft.trim(),
                    audience,
                    selectedAudienceUids
                )
            }
            return
        }

        scope.launch {
            isExporting = true
            val edited = exportPhoto1080x1920()
            isExporting = false
            if (onPublishPhotoDirect != null) {
                onPublishPhotoDirect(edited, captionDraft.trim(), audience, selectedAudienceUids)
            } else {
                onDone(edited)
            }
        }
    }

    val colorMatrix = remember(filter, brightness, contrast, saturation) {
        buildStoryColorMatrix(filter, brightness, contrast, saturation)
    }
    val previewColorFilter = remember(colorMatrix) {
        ColorFilter.colorMatrix(ColorMatrix(colorMatrix.array.copyOf()))
    }
    val previewBitmap = remember(baseBitmap) { baseBitmap?.asImageBitmap() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("story_photo_editor")
    ) {
        // 9:16 Full-Bleed Story Canvas centered nicely across phones/tablets
        BoxWithConstraints(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxHeight()
                .aspectRatio(9f / 16f, matchHeightConstraintsFirst = true)
                .clipToBounds()
                .background(backdrop.toComposeBrush())
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { selectedElementId = null })
                }
                .testTag("story_9_16_canvas")
        ) {
            val density = LocalDensity.current
            val stageWidth = maxWidth
            val stageHeight = maxHeight
            val containerWidthPx = with(density) { stageWidth.toPx() }
            val containerHeightPx = with(density) { stageHeight.toPx() }

            if (displayMode == StoryMediaDisplayMode.FULL_BLEED) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap,
                        contentDescription = "Full-bleed story photo",
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.High,
                        colorFilter = previewColorFilter,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (videoFile != null) {
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                setVideoURI(Uri.fromFile(videoFile))
                                setOnPreparedListener { mp ->
                                    mp.isLooping = true
                                    start()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                // Centered Media / Icon Card mode with glow halo, rounded corners, and multi-touch gestures
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset {
                            IntOffset(
                                (cardTransform.offsetXFraction * containerWidthPx).roundToInt(),
                                (cardTransform.offsetYFraction * containerHeightPx).roundToInt()
                            )
                        }
                        .graphicsLayer {
                            scaleX = cardTransform.scale
                            scaleY = cardTransform.scale
                            rotationZ = cardTransform.rotationDeg
                        }
                        .pointerInput(displayMode) {
                            detectTransformGestures { _, pan, zoom, rotation ->
                                val dx = if (containerWidthPx > 0f) pan.x / containerWidthPx else 0f
                                val dy = if (containerHeightPx > 0f) pan.y / containerHeightPx else 0f
                                cardTransform = cardTransform.copy(
                                    offsetXFraction = (cardTransform.offsetXFraction + dx).coerceIn(-0.42f, 0.42f),
                                    offsetYFraction = (cardTransform.offsetYFraction + dy).coerceIn(-0.42f, 0.42f),
                                    scale = (cardTransform.scale * zoom).coerceIn(0.45f, 2.3f),
                                    rotationDeg = (cardTransform.rotationDeg + rotation) % 360f
                                )
                            }
                        }
                        .pointerInput("reset_card") {
                            detectTapGestures(
                                onDoubleTap = { cardTransform = StoryCardTransform() }
                            )
                        }
                        .testTag("story_centered_media_card"),
                    contentAlignment = Alignment.Center
                ) {
                    // Ambient luminous glow halo behind the card
                    Box(
                        modifier = Modifier
                            .size(width = stageWidth * 0.84f, height = stageHeight * 0.56f)
                            .background(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        backdrop.glowColor.copy(alpha = 0.48f),
                                        Color.Transparent
                                    )
                                ),
                                shape = CircleShape
                            )
                    )

                    val cardModifier = Modifier
                        .width(stageWidth * 0.72f)
                        .then(
                            if (previewBitmap != null) {
                                val ratio = (previewBitmap.width.toFloat() / previewBitmap.height.coerceAtLeast(1).toFloat())
                                    .coerceIn(0.55f, 1.45f)
                                Modifier.aspectRatio(ratio)
                            } else {
                                Modifier.height(stageHeight * 0.46f)
                            }
                        )
                        .shadow(
                            elevation = 24.dp,
                            shape = RoundedCornerShape(24.dp),
                            ambientColor = backdrop.glowColor,
                            spotColor = Color.Black
                        )
                        .clip(RoundedCornerShape(24.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.30f), RoundedCornerShape(24.dp))

                    Box(modifier = cardModifier, contentAlignment = Alignment.Center) {
                        when {
                            previewBitmap != null -> {
                                Image(
                                    bitmap = previewBitmap,
                                    contentDescription = "Story media card",
                                    contentScale = ContentScale.Crop,
                                    filterQuality = FilterQuality.High,
                                    colorFilter = previewColorFilter,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            videoFile != null -> {
                                AndroidView(
                                    factory = { ctx ->
                                        VideoView(ctx).apply {
                                            layoutParams = ViewGroup.LayoutParams(
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                                ViewGroup.LayoutParams.MATCH_PARENT
                                            )
                                            setVideoURI(Uri.fromFile(videoFile))
                                            setOnPreparedListener { mp ->
                                                mp.isLooping = true
                                                start()
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            else -> {
                                // Stylized centered emblem / icon card when building a text or sticker story
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.linearGradient(
                                                listOf(
                                                    Color.White.copy(alpha = 0.24f),
                                                    Color.White.copy(alpha = 0.08f)
                                                )
                                            )
                                        )
                                        .padding(20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text("✨", fontSize = 44.sp)
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = "KINDRED",
                                        color = Color.White,
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 2.sp,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = "Drag or pinch card • Tap Aa to write",
                                        color = Color.White.copy(alpha = 0.78f),
                                        style = MaterialTheme.typography.labelSmall,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Sparkle & Prism Glow visual overlay
            StorySparklePreviewCanvas(effect = sparkleEffect, backdrop = backdrop)

            // Floating draggable/editable Text, Emoji & Sticker layers
            elements.forEach { element ->
                StoryEditorElementView(
                    element = element,
                    isSelected = element.id == selectedElementId,
                    containerWidthPx = containerWidthPx,
                    containerHeightPx = containerHeightPx,
                    modifier = Modifier.align(Alignment.Center),
                    onSelect = {
                        if (selectedElementId == element.id && element.kind == StoryElementKind.TEXT) {
                            editingTextElementId = element.id
                            textDraft = element.text
                            textFont = element.font
                            textColor = element.color
                            textHasBackground = element.hasBackground
                            activeTool = StoryEditorTool.TEXT
                        } else {
                            selectedElementId = element.id
                        }
                    },
                    onMove = { dxFraction, dyFraction ->
                        elements = elements.map {
                            if (it.id == element.id) {
                                it.copy(
                                    xFraction = (it.xFraction + dxFraction).coerceIn(0.05f, 0.95f),
                                    yFraction = (it.yFraction + dyFraction).coerceIn(0.05f, 0.95f)
                                )
                            } else it
                        }
                    },
                    onDragStart = { pushHistory() }
                )
            }
        }

        // Top Floating Overlay Controls (<, Aa, Stickers/Emoji, Effects/Sparkles, Undo, Done, ...)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            StoryFloatingCircleButton(
                onClick = onCancel,
                testTag = "story_editor_cancel"
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.story_back_to_picker_cd),
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (history.isNotEmpty()) {
                    StoryFloatingCircleButton(
                        onClick = { undo() },
                        testTag = "story_editor_undo"
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Undo,
                            contentDescription = "Undo",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    // Keep testTag mounted cleanly so undo state remains testable without layout shift
                    Box(modifier = Modifier.size(1.dp).testTag("story_editor_undo"))
                }

                // Aa Text overlay control
                StoryFloatingCircleButton(
                    onClick = {
                        editingTextElementId = null
                        activeTool = StoryEditorTool.TEXT
                    },
                    highlighted = activeTool == StoryEditorTool.TEXT,
                    testTag = "story_top_text_aa"
                ) {
                    Text(
                        text = "Aa",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp
                    )
                }

                // Stickers & Emojis control
                StoryFloatingCircleButton(
                    onClick = { activeTool = StoryEditorTool.STICKERS },
                    highlighted = activeTool == StoryEditorTool.STICKERS || activeTool == StoryEditorTool.EMOJI,
                    testTag = "story_top_stickers"
                ) {
                    Icon(
                        imageVector = Icons.Outlined.EmojiEmotions,
                        contentDescription = stringResource(R.string.story_add_stickers_cd),
                        tint = Color.White,
                        modifier = Modifier.size(21.dp)
                    )
                }

                // Filters & Sparkles control
                StoryFloatingCircleButton(
                    onClick = { activeTool = StoryEditorTool.FILTERS },
                    highlighted = activeTool == StoryEditorTool.FILTERS || activeTool == StoryEditorTool.ADJUST,
                    testTag = "story_top_effects"
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = stringResource(R.string.story_effects_cd),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }

                // Done button (exports 1080x1920 cleanly for standalone & publish review flows)
                Button(
                    onClick = {
                        if (isExporting) return@Button
                        isExporting = true
                        scope.launch {
                            val edited = exportPhoto1080x1920()
                            isExporting = false
                            onDone(edited)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StoryEditorBlue, contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .height(38.dp)
                        .testTag("story_editor_done")
                ) {
                    if (isExporting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Done", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }

                // More Options (...) menu
                Box {
                    StoryFloatingCircleButton(
                        onClick = { showMoreMenu = true },
                        testTag = "story_more_options"
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreHoriz,
                            contentDescription = stringResource(R.string.story_more_options_cd),
                            tint = Color.White,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false }
                    ) {
                        if (hasMedia) {
                            DropdownMenuItem(
                                text = { Text("Save") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Download, contentDescription = null)
                                },
                                onClick = {
                                    showMoreMenu = false
                                    scope.launch {
                                        val exported = exportPhoto1080x1920()
                                        MediaDownloadHelper.saveImageToDevice(context, exported)
                                    }
                                },
                                modifier = Modifier.testTag("story_menu_save")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) "Switch to Full-Bleed Fill"
                                        else "Switch to Centered Card"
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) Icons.Filled.CropFree
                                        else Icons.Filled.PhotoSizeSelectLarge,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    pushHistory()
                                    displayMode = if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) {
                                        StoryMediaDisplayMode.FULL_BLEED
                                    } else {
                                        StoryMediaDisplayMode.CENTERED_CARD
                                    }
                                },
                                modifier = Modifier.testTag("story_menu_toggle_card_mode")
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (exportFormat == StoryExportFormat.WEBP) "Export: WebP (Compact)"
                                    else "Export: JPEG (Standard)"
                                )
                            },
                            onClick = {
                                showMoreMenu = false
                                exportFormat = if (exportFormat == StoryExportFormat.WEBP) {
                                    StoryExportFormat.JPEG
                                } else {
                                    StoryExportFormat.WEBP
                                }
                            },
                            modifier = Modifier.testTag("story_menu_export_format")
                        )
                        DropdownMenuItem(
                            text = { Text("Add story caption") },
                            onClick = {
                                showMoreMenu = false
                                showCaptionDialog = true
                            },
                            modifier = Modifier.testTag("story_menu_caption")
                        )
                        if (onPickGalleryMedia != null) {
                            DropdownMenuItem(
                                text = { Text("Change photo or video") },
                                onClick = {
                                    showMoreMenu = false
                                    onPickGalleryMedia()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Reset edits") },
                            onClick = {
                                showMoreMenu = false
                                resetAll()
                            },
                            modifier = Modifier.testTag("story_menu_reset")
                        )
                    }
                }
            }
        }

        // Bottom Controls Dock (Selected element controls + Tool Tray + Bottom Publishing Action Bar)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f), Color.Black.copy(alpha = 0.88f))
                    )
                )
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(top = 12.dp, bottom = 10.dp)
                .testTag("story_editor_tools"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            selectedElementId?.let { id ->
                val selected = elements.firstOrNull { it.id == id }
                if (selected != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StoryElementControl("Smaller", "story_element_scale_down", {
                            Icon(Icons.Filled.Refresh, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        }) {
                            pushHistory()
                            elements = elements.map { if (it.id == id) it.copy(scale = (it.scale - 0.15f).coerceAtLeast(0.4f)) else it }
                        }
                        StoryElementControl("Rotate", "story_element_rotate", {
                            Icon(Icons.Filled.RotateRight, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        }) {
                            pushHistory()
                            elements = elements.map { if (it.id == id) it.copy(rotation = (it.rotation + 15f) % 360f) else it }
                        }
                        StoryElementControl("Bigger", "story_element_scale_up", {
                            Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        }) {
                            pushHistory()
                            elements = elements.map { if (it.id == id) it.copy(scale = (it.scale + 0.15f).coerceAtMost(3f)) else it }
                        }
                        StoryTextColorButton("story_element_color") {
                            pushHistory()
                            val next = StoryTextColors[(StoryTextColors.indexOf(selected.color) + 1).coerceAtLeast(0) % StoryTextColors.size]
                            elements = elements.map { if (it.id == id) it.copy(color = next) else it }
                        }
                        StoryElementControl("Delete", "story_element_delete", {
                            Icon(Icons.Filled.DeleteOutline, null, tint = Color(0xFFFF6B6B), modifier = Modifier.size(18.dp))
                        }) {
                            pushHistory()
                            elements = elements.filterNot { it.id == id }
                            selectedElementId = null
                        }
                    }
                }
            }

            // Active tool drawer
            when (activeTool) {
                StoryEditorTool.BACKDROP -> StoryBackdropSelectorStrip(
                    selectedBackdrop = backdrop,
                    hasUploadedMedia = hasMedia,
                    displayMode = displayMode,
                    onSelectBackdrop = {
                        pushHistory()
                        backdrop = it
                    },
                    onPickGalleryMedia = onPickGalleryMedia,
                    onToggleDisplayMode = {
                        pushHistory()
                        displayMode = if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) {
                            StoryMediaDisplayMode.FULL_BLEED
                        } else {
                            StoryMediaDisplayMode.CENTERED_CARD
                        }
                    }
                )
                StoryEditorTool.FILTERS, StoryEditorTool.ADJUST -> StoryEffectsAndFiltersTray(
                    selectedFilter = filter,
                    selectedSparkle = sparkleEffect,
                    brightness = brightness,
                    contrast = contrast,
                    saturation = saturation,
                    showAdjustSliders = activeTool == StoryEditorTool.ADJUST,
                    onSelectFilter = {
                        pushHistory()
                        filter = it
                    },
                    onSelectSparkle = {
                        pushHistory()
                        sparkleEffect = it
                    },
                    onBrightnessChange = { brightness = it },
                    onContrastChange = { contrast = it },
                    onSaturationChange = { saturation = it }
                )
                StoryEditorTool.TEXT -> StoryTextComposerTray(
                    textDraft = textDraft,
                    textFont = textFont,
                    textColor = textColor,
                    textHasBackground = textHasBackground,
                    isEditingExisting = editingTextElementId != null,
                    onDraftChange = { textDraft = it },
                    onFontChange = { textFont = it },
                    onColorChange = { textColor = it },
                    onToggleBackground = { textHasBackground = !textHasBackground },
                    onCommitText = { addOrUpdateTextElement() }
                )
                StoryEditorTool.EMOJI -> StoryStickersAndEmojiTray(
                    onAddEmoji = { addElement(StoryElementKind.EMOJI, it) },
                    onAddSticker = { addElement(StoryElementKind.STICKER, it) }
                )
                StoryEditorTool.STICKERS -> StoryStickerChipsTray(
                    onAddChip = { addChip(it) }
                )
            }

            // Tool selector pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StoryToolTabChip("Backdrop", "story_tool_backdrop", activeTool == StoryEditorTool.BACKDROP) {
                    activeTool = StoryEditorTool.BACKDROP
                }
                StoryToolTabChip("Filters", "story_tool_filters", activeTool == StoryEditorTool.FILTERS) {
                    activeTool = StoryEditorTool.FILTERS
                }
                StoryToolTabChip("Adjust", "story_tool_adjust", activeTool == StoryEditorTool.ADJUST) {
                    activeTool = StoryEditorTool.ADJUST
                }
                StoryToolTabChip("Text", "story_tool_text", activeTool == StoryEditorTool.TEXT) {
                    activeTool = StoryEditorTool.TEXT
                }
                StoryToolTabChip("Emoji", "story_tool_emoji", activeTool == StoryEditorTool.EMOJI) {
                    activeTool = StoryEditorTool.EMOJI
                }
                StoryToolTabChip("Stickers", "story_tool_stickers", activeTool == StoryEditorTool.STICKERS) {
                    activeTool = StoryEditorTool.STICKERS
                }
                if (hasMedia) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) {
                            Color.White.copy(alpha = 0.24f)
                        } else {
                            Color.White.copy(alpha = 0.12f)
                        },
                        modifier = Modifier
                            .clickable {
                                pushHistory()
                                displayMode = if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) {
                                    StoryMediaDisplayMode.FULL_BLEED
                                } else {
                                    StoryMediaDisplayMode.CENTERED_CARD
                                }
                            }
                            .testTag("story_mode_toggle")
                    ) {
                        Text(
                            text = if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) "Card Mode" else "Full Bleed",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            // Bottom Publishing Action Buttons (shown inside CreateStoryStudioDialog)
            if (onPublishPhotoDirect != null || onPublishVideoDirect != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Button 1: Post to Your Story
                    Surface(
                        shape = RoundedCornerShape(26.dp),
                        color = Color(0xFF1E1E26),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clickable(enabled = !isExporting && !isPublishingExternally) {
                                triggerPublish(StoryPublishAudience.YOUR_STORY)
                            }
                            .testTag("story_publish_your_story")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            if (myProfile != null) {
                                ProfileAvatarImage(
                                    photoDataUrl = myProfile.activeProfilePhotoUrl(),
                                    displayName = myProfile.displayName,
                                    seed = myProfile.avatarSeed.ifBlank { myProfile.userId },
                                    modifier = Modifier.size(24.dp),
                                    shape = CircleShape,
                                    initialsFontSizeSp = 10
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = stringResource(R.string.story_publish_your_story),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    // Button 2: Post to Close Friends / Select Audience
                    Surface(
                        shape = RoundedCornerShape(26.dp),
                        color = Color(0xFF1E1E26),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clickable(enabled = !isExporting && !isPublishingExternally) {
                                showAudienceSheet = true
                            }
                            .testTag("story_close_friends_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(StoryCloseFriendsGreen),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Star,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (selectedAudienceUids.isEmpty()) {
                                    stringResource(R.string.story_publish_close_friends)
                                } else {
                                    "Close (${selectedAudienceUids.size})"
                                },
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    // Round white arrow on the right, as in the reference video
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .clickable(enabled = !isExporting && !isPublishingExternally) {
                                triggerPublish(StoryPublishAudience.YOUR_STORY)
                            }
                            .testTag("story_next_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = Color.Black
                        )
                    }
                }
            }
        }

        if (isExporting) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF1A1A22),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.15f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = StoryEditorBlue,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = stringResource(R.string.story_preparing_export),
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    if (showAudienceSheet) {
        StoryAudiencePickerSheet(
            candidates = friendsAndFollowers,
            selectedUids = selectedAudienceUids,
            onToggleUid = { uid ->
                selectedAudienceUids = if (uid in selectedAudienceUids) {
                    selectedAudienceUids - uid
                } else {
                    selectedAudienceUids + uid
                }
            },
            onPublishCloseFriends = {
                showAudienceSheet = false
                triggerPublish(StoryPublishAudience.CLOSE_FRIENDS)
            },
            onDismiss = { showAudienceSheet = false }
        )
    }

    if (showCaptionDialog) {
        AlertDialog(
            onDismissRequest = { showCaptionDialog = false },
            title = { Text("Story Caption") },
            text = {
                OutlinedTextField(
                    value = captionDraft,
                    onValueChange = { if (it.length <= 150) captionDraft = it },
                    placeholder = { Text("Write a caption for your story…") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("story_caption_input")
                )
            },
            confirmButton = {
                TextButton(onClick = { showCaptionDialog = false }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCaptionDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun StoryFloatingCircleButton(
    onClick: () -> Unit,
    highlighted: Boolean = false,
    testTag: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = if (highlighted) StoryEditorBlue else FloatingControlBg,
        border = BorderStroke(1.dp, Color.White.copy(alpha = if (highlighted) 0.7f else 0.18f)),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(42.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun StoryToolTabChip(
    label: String,
    tag: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) StoryEditorBlue else Color.White.copy(alpha = 0.12f),
        modifier = Modifier
            .clickable(onClick = onClick)
            .testTag(tag)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun StoryEditorElementView(
    element: StoryEditorElement,
    isSelected: Boolean,
    containerWidthPx: Float,
    containerHeightPx: Float,
    onSelect: () -> Unit,
    onMove: (dxFraction: Float, dyFraction: Float) -> Unit,
    onDragStart: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .offset {
                IntOffset(
                    ((element.xFraction - 0.5f) * containerWidthPx).roundToInt(),
                    ((element.yFraction - 0.5f) * containerHeightPx).roundToInt()
                )
            }
            .graphicsLayer(
                rotationZ = element.rotation,
                scaleX = element.scale,
                scaleY = element.scale
            )
            .then(
                if (isSelected) {
                    Modifier.border(1.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                } else {
                    Modifier
                }
            )
            .pointerInput(element.id) {
                detectDragGestures(
                    onDragStart = { onDragStart() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        if (containerWidthPx > 0f && containerHeightPx > 0f) {
                            onMove(dragAmount.x / containerWidthPx, dragAmount.y / containerHeightPx)
                        }
                    }
                )
            }
            .clickable { onSelect() }
            .testTag("story_editor_element_${element.id}")
    ) {
        val fontSize = when (element.kind) {
            StoryElementKind.TEXT -> 20.sp
            StoryElementKind.EMOJI -> 34.sp
            StoryElementKind.STICKER -> 40.sp
        }
        val fontFamily = when (element.font) {
            StoryTextFont.STANDARD -> PlusJakartaSansFamily
            StoryTextFont.SERIF -> FontFamily.Serif
            StoryTextFont.SCRIPT -> GrandHotelFamily
        }
        Text(
            text = element.text,
            color = element.color,
            fontSize = fontSize,
            fontFamily = fontFamily,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.then(
                if (element.kind == StoryElementKind.TEXT && element.hasBackground) {
                    Modifier
                        .background(element.backgroundColor ?: Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                } else {
                    Modifier.padding(2.dp)
                }
            )
        )
    }
}

@Composable
private fun StoryElementControl(
    label: String,
    tag: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.testTag(tag)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            icon()
            Text(label, color = Color.White.copy(alpha = 0.85f), fontSize = 9.sp)
        }
    }
}

@Composable
private fun StoryTextColorButton(tag: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.testTag(tag)
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(StoryTextColors.first())
                .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape)
        )
    }
}

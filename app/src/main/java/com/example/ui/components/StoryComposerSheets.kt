package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.PublicProfile

private val CloseFriendsGreen = Color(0xFF1ED760)

@Composable
internal fun StoryBackdropSelectorStrip(
    selectedBackdrop: StoryBackdropPreset,
    hasUploadedMedia: Boolean,
    displayMode: StoryMediaDisplayMode,
    onSelectBackdrop: (StoryBackdropPreset) -> Unit,
    onPickGalleryMedia: (() -> Unit)?,
    onToggleDisplayMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp)
            .testTag("story_backdrop_strip")
    ) {
        if (onPickGalleryMedia != null) {
            Surface(
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.18f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                modifier = Modifier
                    .size(40.dp)
                    .clickable(onClick = onPickGalleryMedia)
                    .testTag("story_backdrop_pick_media")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.AddPhotoAlternate,
                        contentDescription = "Choose photo or video background",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (hasUploadedMedia) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) Color.White else Color.White.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                modifier = Modifier
                    .height(36.dp)
                    .clickable(onClick = onToggleDisplayMode)
                    .testTag("story_card_mode_chip")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) "Card" else "Fill",
                        color = if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) Color.Black else Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        StoryBackdropPreset.entries.forEach { preset ->
            val selected = preset == selectedBackdrop
            Box(
                modifier = Modifier
                    .size(if (selected) 40.dp else 34.dp)
                    .clip(CircleShape)
                    .background(preset.toComposeBrush())
                    .border(
                        width = if (selected) 2.5.dp else 1.dp,
                        color = if (selected) Color.White else Color.White.copy(alpha = 0.45f),
                        shape = CircleShape
                    )
                    .clickable { onSelectBackdrop(preset) }
                    .testTag(preset.tag),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "${preset.label} selected",
                        tint = if (preset == StoryBackdropPreset.SOLID_IVORY) Color.Black else Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun StoryEffectsAndFiltersTray(
    selectedFilter: StoryFilterPreset,
    selectedSparkle: StorySparkleEffect,
    brightness: Float,
    contrast: Float,
    saturation: Float,
    showAdjustSliders: Boolean,
    onSelectFilter: (StoryFilterPreset) -> Unit,
    onSelectSparkle: (StorySparkleEffect) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onContrastChange: (Float) -> Unit,
    onSaturationChange: (Float) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Sparkle & glow effects row
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp)
        ) {
            StorySparkleEffect.entries.forEach { effect ->
                val isSelected = effect == selectedSparkle
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) Color(0xFFFF0080).copy(alpha = 0.85f) else Color.White.copy(alpha = 0.14f),
                    border = if (isSelected) BorderStroke(1.dp, Color.White.copy(alpha = 0.65f)) else null,
                    modifier = Modifier
                        .clickable { onSelectSparkle(effect) }
                        .testTag(effect.tag)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = effect.label,
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Circular effect bubbles with a label under each one (matches the story effects row)
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp)
        ) {
            StoryFilterPreset.entries.forEach { preset ->
                val selected = preset == selectedFilter
                val bubbleLabel = if (preset == StoryFilterPreset.NATURAL) "No effect" else preset.label
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(64.dp)
                        .clickable { onSelectFilter(preset) }
                        .testTag(preset.tag)
                ) {
                    Box(
                        modifier = Modifier
                            .size(if (selected) 64.dp else 56.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f))
                            .then(
                                if (selected) Modifier.border(2.dp, Color.White, CircleShape) else Modifier
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (preset == StoryFilterPreset.NATURAL) "⊘" else preset.label.take(1),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = bubbleLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) Color.White else Color.White.copy(alpha = 0.7f),
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Caption pill under the bubbles: effect name, "by creators", bookmark and close
        val captionLabel = if (selectedFilter == StoryFilterPreset.NATURAL) "No effect" else selectedFilter.label
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("story_effect_caption"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.BookmarkBorder,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier.size(18.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = captionLabel,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "by creators",
                            color = Color.White.copy(alpha = 0.6f),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Clear effect",
                        tint = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { onSelectFilter(StoryFilterPreset.NATURAL) }
                    )
                }
            }
        }

        if (showAdjustSliders) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                StorySliderRow("Brightness", "story_adjust_brightness", brightness, -1f..1f, onBrightnessChange)
                StorySliderRow("Contrast", "story_adjust_contrast", contrast, 0.5f..1.8f, onContrastChange)
                StorySliderRow("Saturation", "story_adjust_saturation", saturation, 0f..2f, onSaturationChange)
            }
        }
    }
}

@Composable
private fun StorySliderRow(
    label: String,
    tag: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(72.dp)
        )
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = valueRange,
            modifier = Modifier
                .weight(1f)
                .testTag(tag)
        )
    }
}

@Composable
internal fun StoryTextComposerTray(
    textDraft: String,
    textFont: StoryTextFont,
    textColor: Color,
    textHasBackground: Boolean,
    isEditingExisting: Boolean,
    onDraftChange: (String) -> Unit,
    onFontChange: (StoryTextFont) -> Unit,
    onColorChange: (Color) -> Unit,
    onToggleBackground: () -> Unit,
    onCommitText: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = textDraft,
            onValueChange = { if (it.length <= 100) onDraftChange(it) },
            placeholder = { Text("Type story text…", color = Color.White.copy(alpha = 0.6f)) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.White.copy(alpha = 0.5f),
                cursorColor = Color.White,
                focusedContainerColor = Color.White.copy(alpha = 0.1f),
                unfocusedContainerColor = Color.White.copy(alpha = 0.07f)
            ),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("story_text_input")
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StoryTextFont.entries.forEach { option ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (textFont == option) Color.White else Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .clickable { onFontChange(option) }
                        .testTag(option.tag)
                ) {
                    Text(
                        text = option.label,
                        color = if (textFont == option) Color.Black else Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (textHasBackground) StoryEditorBlue else Color.White.copy(alpha = 0.16f),
                modifier = Modifier
                    .clickable(onClick = onToggleBackground)
                    .testTag("story_text_background_toggle")
            ) {
                Text(
                    text = if (textHasBackground) "Pill on" else "Pill",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StoryTextColors.forEachIndexed { index, option ->
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(option)
                        .border(
                            width = if (textColor == option) 2.5.dp else 1.dp,
                            color = Color.White,
                            shape = CircleShape
                        )
                        .clickable { onColorChange(option) }
                        .testTag("story_text_color_$index")
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = onCommitText,
                enabled = textDraft.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = StoryEditorBlue, contentColor = Color.White),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                modifier = Modifier
                    .height(36.dp)
                    .testTag("story_text_add")
            ) {
                Text(
                    text = if (isEditingExisting) "Update" else "Add",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
internal fun StoryStickersAndEmojiTray(
    onAddEmoji: (String) -> Unit,
    onAddSticker: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp)
        ) {
            StoryEditorEmojis.forEach { emoji ->
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .size(44.dp)
                        .clickable { onAddEmoji(emoji) }
                        .testTag("story_editor_emoji_$emoji")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(emoji, fontSize = 21.sp)
                    }
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp)
        ) {
            StoryEditorStickers.forEach { sticker ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .size(46.dp)
                        .clickable { onAddSticker(sticker) }
                        .testTag("story_editor_sticker_$sticker")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(sticker, fontSize = 22.sp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun StoryStickerChipsTray(
    onAddChip: (StoryStickerChip) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val visibleChips = StoryStickerChips.filter {
        query.isBlank() || it.label.contains(query.trim(), ignoreCase = true)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .testTag("story_sticker_chips"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("Search", color = Color.White.copy(alpha = 0.6f)) },
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = Color.White.copy(alpha = 0.35f),
                unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                cursorColor = Color.White
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("story_sticker_search")
        )
        visibleChips.chunked(3).forEach { rowChips ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                rowChips.forEach { chip ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = chip.backgroundColor,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clickable { onAddChip(chip) }
                            .testTag(chip.tag)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = chip.label,
                                color = chip.textColor,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                repeat(3 - rowChips.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StoryAudiencePickerSheet(
    candidates: List<PublicProfile>,
    selectedUids: Set<String>,
    onToggleUid: (String) -> Unit,
    onPublishCloseFriends: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF16161C),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("story_audience_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(CloseFriendsGreen),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Star,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Close Friends Audience",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = if (selectedUids.isEmpty()) {
                            "Share with your close circle or pick people below"
                        } else {
                            "${selectedUids.size} ${if (selectedUids.size == 1) "person" else "people"} selected"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f)
                    )
                }
            }

            if (candidates.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(candidates, key = { it.userId }) { profile ->
                        val checked = profile.userId in selectedUids
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (checked) CloseFriendsGreen.copy(alpha = 0.14f)
                                    else Color.White.copy(alpha = 0.06f)
                                )
                                .clickable { onToggleUid(profile.userId) }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("story_audience_member_${profile.userId}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ProfileAvatarImage(
                                photoDataUrl = profile.activeProfilePhotoUrl(),
                                displayName = profile.displayName,
                                seed = profile.avatarSeed.ifBlank { profile.userId },
                                modifier = Modifier.size(38.dp),
                                shape = CircleShape,
                                initialsFontSizeSp = 14
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.displayName.ifBlank { "Member" },
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val handle = profile.username.trim().takeIf { it.isNotBlank() }?.let { "@$it" }
                                    ?: profile.cityLabel.takeIf { it.isNotBlank() }
                                if (!handle.isNullOrBlank()) {
                                    Text(
                                        text = handle,
                                        color = Color.White.copy(alpha = 0.6f),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { onToggleUid(profile.userId) },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = CloseFriendsGreen,
                                    uncheckedColor = Color.White.copy(alpha = 0.55f),
                                    checkmarkColor = Color.Black
                                )
                            )
                        }
                    }
                }
            }

            Button(
                onClick = onPublishCloseFriends,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CloseFriendsGreen,
                    contentColor = Color.Black
                ),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("story_audience_confirm_publish")
            ) {
                Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (selectedUids.isEmpty()) "Share to Close Friends"
                    else "Share with ${selectedUids.size} Selected",
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

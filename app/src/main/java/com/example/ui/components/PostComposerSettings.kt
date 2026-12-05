package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CoralRose
import com.example.util.MediaImageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Body of the post settings step: the caption row with a media thumbnail, then the share options.
 *
 * The layout follows the reference composer, but only the caption is live here. Location, tagging,
 * audience, music, fundraisers, boosting and Facebook cross-posting need post fields that the
 * Firestore schema and security rules do not have yet (`feedPosts` only accepts the media and
 * caption keys), so those rows render as unavailable instead of pretending to save something the
 * backend would reject.
 */
@Composable
fun PostComposerSettingsBody(
    caption: String,
    onCaptionChange: (String) -> Unit,
    thumbnailDataUrl: String?,
    modifier: Modifier = Modifier,
    onAddMedia: (() -> Unit)? = null
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val thumbnail by produceState<ImageBitmap?>(initialValue = null, key1 = thumbnailDataUrl) {
                value = withContext(Dispatchers.IO) {
                    thumbnailDataUrl?.let { MediaImageHelper.decodeBase64DataUrl(it) }
                }
            }
            Box(
                modifier = Modifier
                    .width(46.dp)
                    .height(58.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .testTag("composer_caption_thumbnail")
            ) {
                val bitmap = thumbnail
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            OutlinedTextField(
                value = caption,
                onValueChange = onCaptionChange,
                placeholder = { Text("Write a caption…") },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 58.dp)
                    .testTag("composer_caption_input"),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent
                )
            )
        }

        if (onAddMedia != null) {
            TextButton(
                onClick = onAddMedia,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .testTag("composer_settings_add_media_btn")
            ) {
                Text("Add photos", color = CoralRose, fontWeight = FontWeight.SemiBold)
            }
        }

        PostSettingsDivider()
        PostSettingsRow(title = "Add location")
        PostSettingsRow(title = "Tag people")
        PostSettingsRow(title = "Tag products")
        PostSettingsRow(title = "Audience", value = "Everyone", showChevron = true)
        PostSettingsRow(title = "Add music")
        PostSettingsRow(title = "Add fundraiser")
        PostSettingsRow(
            title = "Boost post",
            trailing = { UnavailableSwitch() }
        )

        PostSettingsSectionHeader(text = "Also post to")
        PostSettingsRow(
            title = "Share to Facebook",
            trailing = { UnavailableSwitch() }
        )
        PostSettingsRow(title = "Advanced settings", showChevron = true)
    }
}

@Composable
private fun PostSettingsDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant)
    )
}

@Composable
private fun PostSettingsSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = 16.dp, bottom = 4.dp)
    )
    PostSettingsDivider()
}

@Composable
private fun PostSettingsRow(
    title: String,
    value: String? = null,
    showChevron: Boolean = false,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge
        )
        Spacer(modifier = Modifier.weight(1f))
        if (value != null) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (trailing != null) {
            trailing()
        } else {
            SoonPill()
        }
        if (showChevron) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
    PostSettingsDivider()
}

@Composable
private fun SoonPill() {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest
    ) {
        Text(
            text = "Soon",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun UnavailableSwitch() {
    Switch(
        checked = false,
        onCheckedChange = null,
        enabled = false
    )
}

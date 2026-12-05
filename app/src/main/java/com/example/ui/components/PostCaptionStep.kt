package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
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
 * Caption step reached from the picker's Next: a horizontal preview of the photos about to be
 * uploaded, the caption field, and nothing else. The photos shown here are the compressed data URLs
 * the repository uploads to the Cloudflare Worker, framed at the crop ratio the export bakes in.
 */
@Composable
fun PostCaptionStep(
    photos: List<String>,
    aspectRatio: Float,
    caption: String,
    onCaptionChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onAddMedia: (() -> Unit)? = null
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (photos.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .testTag("composer_caption_photo_strip"),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                photos.forEachIndexed { index, photo ->
                    CaptionPreviewThumbnail(
                        source = photo,
                        aspectRatio = aspectRatio,
                        index = index
                    )
                }
            }
        }

        OutlinedTextField(
            value = caption,
            onValueChange = onCaptionChange,
            placeholder = { Text("Write a caption…") },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .testTag("composer_caption_input"),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent
            )
        )

        // A composer opened without media still needs a way in, since Add Photos lives on the
        // editing step.
        if (photos.isEmpty() && onAddMedia != null) {
            TextButton(
                onClick = onAddMedia,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .testTag("composer_caption_add_media_btn")
            ) {
                Text("Add photos", color = CoralRose, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun CaptionPreviewThumbnail(
    source: String,
    aspectRatio: Float,
    index: Int
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = source) {
        value = withContext(Dispatchers.IO) { MediaImageHelper.decodeBase64DataUrl(source) }
    }
    Box(
        modifier = Modifier
            .height(120.dp)
            .aspectRatio(aspectRatio.coerceIn(0.5f, 1.5f))
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .testTag("composer_caption_photo_$index")
    ) {
        val frame = bitmap
        if (frame != null) {
            Image(
                bitmap = frame,
                contentDescription = "Selected photo ${index + 1}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.data.CloudMediaStorageService
import com.example.data.KindredMediaConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders a Kindred media URL.
 *
 * Public media (`/media/public/...`, Cloudinary, profile pictures, feed posts) is loaded by Coil
 * as before. Private media (`/media/private/...`, used for chat attachments and verification
 * captures) is fetched through [CloudMediaStorageService.downloadBytesFromUrl], which sends the
 * Firebase ID token the worker's `handlePrivateGet` accepts. Coil's default loader sends no such
 * token, so a plain `AsyncImage` on a private URL renders nothing (HTTP 403) whenever the worker
 * has no `MEDIA_SIGNING_SECRET` configured to mint signed links.
 *
 * Signed private links still work: the worker keeps the `/media/private/` path and the request is
 * simply authorised by the ID token instead of the `sig` parameter.
 */
@Composable
fun KindredMediaImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    storagePath: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    filterQuality: FilterQuality = FilterQuality.Low,
    placeholder: @Composable () -> Unit = {}
) {
    val cleanUrl = url?.trim().orEmpty()
    if (!KindredMediaConfig.isPrivateMediaUrl(cleanUrl)) {
        AsyncImage(
            model = cleanUrl,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier
        )
        return
    }

    val bitmap by produceState(
        initialValue = PrivateMediaBitmapCache.get(cleanUrl),
        key1 = cleanUrl,
        key2 = storagePath
    ) {
        if (value != null) return@produceState
        val loaded = withContext(Dispatchers.IO) {
            CloudMediaStorageService.downloadBytesFromUrl(url = cleanUrl, storagePath = storagePath)
                .getOrNull()
                ?.let { bytes -> decodeSampledBitmap(bytes) }
        }?.asImageBitmap()
        if (loaded != null) PrivateMediaBitmapCache.put(cleanUrl, loaded)
        value = loaded
    }

    val loadedBitmap = bitmap
    if (loadedBitmap != null) {
        Image(
            bitmap = loadedBitmap,
            contentDescription = contentDescription,
            contentScale = contentScale,
            filterQuality = filterQuality,
            modifier = modifier
        )
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.Center) { placeholder() }
    }
}

private const val PRIVATE_MEDIA_MAX_DECODE_PX = 1600

private fun decodeSampledBitmap(bytes: ByteArray): Bitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sampleSize = 1
    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
        while (bounds.outWidth / sampleSize > PRIVATE_MEDIA_MAX_DECODE_PX ||
            bounds.outHeight / sampleSize > PRIVATE_MEDIA_MAX_DECODE_PX
        ) {
            sampleSize *= 2
        }
    }
    return runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sampleSize
        })
    }.getOrNull()
}

/**
 * Small in-memory cache so scrolling the chat list does not re-download the same private photo.
 * Coil's disk cache cannot serve these URLs because the bytes arrive through an authorised request.
 */
private object PrivateMediaBitmapCache {
    private val cache = LruCache<String, ImageBitmap>(16)

    fun get(url: String): ImageBitmap? = cache.get(url)

    fun put(url: String, bitmap: ImageBitmap) {
        cache.put(url, bitmap)
    }
}

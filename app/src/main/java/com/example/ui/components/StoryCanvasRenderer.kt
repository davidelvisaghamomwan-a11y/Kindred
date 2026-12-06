package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Builds the colour matrix used for both the live preview and the baked export, so what the
 * user previews is exactly what gets published.
 */
internal fun buildStoryColorMatrix(
    filter: StoryFilterPreset,
    brightness: Float,
    contrast: Float,
    saturation: Float
): android.graphics.ColorMatrix {
    val matrix = android.graphics.ColorMatrix()

    val saturationMatrix = android.graphics.ColorMatrix()
    saturationMatrix.setSaturation((filter.saturation * saturation).coerceIn(0f, 2f))
    matrix.postConcat(saturationMatrix)

    val contrastValue = (filter.contrast * contrast).coerceIn(0.4f, 2.2f)
    val translate = (1f - contrastValue) * 128f
    matrix.postConcat(
        android.graphics.ColorMatrix(
            floatArrayOf(
                contrastValue, 0f, 0f, 0f, translate,
                0f, contrastValue, 0f, 0f, translate,
                0f, 0f, contrastValue, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    val brightnessValue = (filter.brightness + brightness * 100f).coerceIn(-100f, 140f)
    matrix.postConcat(
        android.graphics.ColorMatrix(
            floatArrayOf(
                1f, 0f, 0f, 0f, brightnessValue,
                0f, 1f, 0f, 0f, brightnessValue,
                0f, 0f, 1f, 0f, brightnessValue,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    matrix.postConcat(
        android.graphics.ColorMatrix(
            floatArrayOf(
                1f, 0f, 0f, 0f, filter.redShift,
                0f, 1f, 0f, 0f, filter.greenShift,
                0f, 0f, 1f, 0f, filter.blueShift,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )
    return matrix
}

private fun storyTypeface(font: StoryTextFont): Typeface = when (font) {
    StoryTextFont.STANDARD -> Typeface.DEFAULT_BOLD
    StoryTextFont.SERIF -> Typeface.create("serif", Typeface.BOLD)
    StoryTextFont.SCRIPT -> Typeface.create("cursive", Typeface.BOLD)
}

internal data class SparklePoint(
    val xFrac: Float,
    val yFrac: Float,
    val radiusFrac: Float,
    val alpha: Float,
    val isCrossStar: Boolean = false
)

internal val StardustPoints = listOf(
    SparklePoint(0.14f, 0.16f, 0.014f, 0.85f, true),
    SparklePoint(0.84f, 0.14f, 0.018f, 0.90f, true),
    SparklePoint(0.24f, 0.28f, 0.008f, 0.70f, false),
    SparklePoint(0.76f, 0.33f, 0.012f, 0.80f, true),
    SparklePoint(0.12f, 0.56f, 0.011f, 0.65f, false),
    SparklePoint(0.88f, 0.61f, 0.016f, 0.88f, true),
    SparklePoint(0.22f, 0.78f, 0.014f, 0.78f, true),
    SparklePoint(0.72f, 0.81f, 0.009f, 0.72f, false),
    SparklePoint(0.51f, 0.12f, 0.010f, 0.65f, false),
    SparklePoint(0.45f, 0.86f, 0.012f, 0.75f, true)
)

internal val BokehPoints = listOf(
    SparklePoint(0.16f, 0.20f, 0.055f, 0.16f),
    SparklePoint(0.82f, 0.24f, 0.070f, 0.14f),
    SparklePoint(0.28f, 0.45f, 0.042f, 0.12f),
    SparklePoint(0.74f, 0.58f, 0.065f, 0.15f),
    SparklePoint(0.20f, 0.76f, 0.075f, 0.14f),
    SparklePoint(0.84f, 0.80f, 0.048f, 0.18f)
)

/**
 * Bakes the customizable background (multi-stop gradient or solid), optional media card with
 * rounded corners + soft glow + transform, filters, sparkle overlay, and text/sticker layers
 * into an exact 9:16 (1080x1920) bitmap.
 */
internal fun renderStoryBitmap(
    base: Bitmap?,
    filter: StoryFilterPreset,
    brightness: Float,
    contrast: Float,
    saturation: Float,
    elements: List<StoryEditorElement>,
    backdrop: StoryBackdropPreset = StoryBackdropPreset.MAGENTA_VIOLET,
    displayMode: StoryMediaDisplayMode = if (base != null) StoryMediaDisplayMode.FULL_BLEED else StoryMediaDisplayMode.CENTERED_CARD,
    cardTransform: StoryCardTransform = StoryCardTransform(),
    sparkleEffect: StorySparkleEffect = StorySparkleEffect.NONE,
    targetWidth: Int = 1080,
    targetHeight: Int = 1920
): Bitmap {
    val output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(output)

    // 1. Full-bleed background (multi-stop gradient or solid color)
    drawStoryBackdrop(canvas, backdrop, targetWidth, targetHeight)

    val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        colorFilter = android.graphics.ColorMatrixColorFilter(
            buildStoryColorMatrix(filter, brightness, contrast, saturation)
        )
    }

    // 2. Media layer (full-bleed or centered interactive card with glow/shadow)
    if (base != null && displayMode == StoryMediaDisplayMode.FULL_BLEED) {
        drawBitmapCropped(canvas, base, RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat()), imagePaint)
    } else if (displayMode == StoryMediaDisplayMode.CENTERED_CARD) {
        drawCenteredMediaOrIconCard(
            canvas = canvas,
            base = base,
            imagePaint = imagePaint,
            backdrop = backdrop,
            transform = cardTransform,
            targetWidth = targetWidth,
            targetHeight = targetHeight
        )
    }

    // 3. Visual filter / sparkle / prism glow effects
    drawSparklesOnAndroidCanvas(canvas, sparkleEffect, backdrop, targetWidth, targetHeight)

    // 4. Floating text, emoji, and sticker elements
    drawElementsOnAndroidCanvas(canvas, elements, targetWidth, targetHeight)

    return output
}

/**
 * Renders only sparkles + text/emoji/stickers onto a transparent 1080x1920 overlay bitmap
 * so video stories exported via Media3 Transformer keep custom layers cleanly.
 */
internal fun renderVideoOverlayBitmap(
    elements: List<StoryEditorElement>,
    sparkleEffect: StorySparkleEffect,
    backdrop: StoryBackdropPreset,
    targetWidth: Int = 1080,
    targetHeight: Int = 1920
): Bitmap? {
    if (elements.isEmpty() && sparkleEffect == StorySparkleEffect.NONE) return null
    val output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(output)
    drawSparklesOnAndroidCanvas(canvas, sparkleEffect, backdrop, targetWidth, targetHeight)
    drawElementsOnAndroidCanvas(canvas, elements, targetWidth, targetHeight)
    return output
}

private fun drawStoryBackdrop(
    canvas: Canvas,
    backdrop: StoryBackdropPreset,
    width: Int,
    height: Int
) {
    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val argbColors = backdrop.toArgbArray()
    if (argbColors.size >= 2) {
        bgPaint.shader = LinearGradient(
            0f,
            0f,
            width.toFloat(),
            height.toFloat(),
            argbColors,
            null,
            Shader.TileMode.CLAMP
        )
    } else {
        bgPaint.color = argbColors.first()
    }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
}

private fun drawBitmapCropped(
    canvas: Canvas,
    base: Bitmap,
    dest: RectF,
    paint: Paint
) {
    val targetAspect = (dest.width() / dest.height().coerceAtLeast(1f)).coerceAtLeast(0.01f)
    val baseAspect = base.width.toFloat() / base.height.coerceAtLeast(1).toFloat()
    val sourceWidth: Int
    val sourceHeight: Int
    if (baseAspect > targetAspect) {
        sourceHeight = base.height
        sourceWidth = (base.height * targetAspect).roundToInt().coerceAtMost(base.width)
    } else {
        sourceWidth = base.width
        sourceHeight = (base.width / targetAspect).roundToInt().coerceAtMost(base.height)
    }
    val sourceLeft = ((base.width - sourceWidth) / 2).coerceAtLeast(0)
    val sourceTop = ((base.height - sourceHeight) / 2).coerceAtLeast(0)
    canvas.drawBitmap(
        base,
        Rect(sourceLeft, sourceTop, sourceLeft + sourceWidth, sourceTop + sourceHeight),
        dest,
        paint
    )
}

private fun drawCenteredMediaOrIconCard(
    canvas: Canvas,
    base: Bitmap?,
    imagePaint: Paint,
    backdrop: StoryBackdropPreset,
    transform: StoryCardTransform,
    targetWidth: Int,
    targetHeight: Int
) {
    val cardWidth: Float
    val cardHeight: Float
    if (base != null && base.width > 0 && base.height > 0) {
        val ratio = (base.width.toFloat() / base.height.toFloat()).coerceIn(0.55f, 1.45f)
        cardWidth = targetWidth * 0.72f
        cardHeight = (cardWidth / ratio).coerceIn(targetHeight * 0.34f, targetHeight * 0.68f)
    } else {
        cardWidth = targetWidth * 0.64f
        cardHeight = cardWidth * 1.15f
    }

    val centerX = targetWidth * 0.5f + transform.offsetXFraction * targetWidth
    val centerY = targetHeight * 0.5f + transform.offsetYFraction * targetHeight
    val halfW = cardWidth / 2f
    val halfH = cardHeight / 2f
    val cornerRadius = 56f

    canvas.save()
    canvas.translate(centerX, centerY)
    canvas.rotate(transform.rotationDeg)
    canvas.scale(transform.scale, transform.scale)

    // Soft ambient glow halo
    val glowRadius = min(cardWidth, cardHeight) * 0.85f
    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            0f,
            0f,
            glowRadius,
            intArrayOf(
                android.graphics.Color.argb(120, (backdrop.glowColor.red * 255).toInt(), (backdrop.glowColor.green * 255).toInt(), (backdrop.glowColor.blue * 255).toInt()),
                android.graphics.Color.TRANSPARENT
            ),
            floatArrayOf(0.35f, 1f),
            Shader.TileMode.CLAMP
        )
    }
    canvas.drawCircle(0f, 0f, glowRadius, glowPaint)

    // Soft drop shadow
    val cardRect = RectF(-halfW, -halfH, halfW, halfH)
    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(115, 0, 0, 0)
        maskFilter = BlurMaskFilter(36f, BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawRoundRect(
        RectF(-halfW, -halfH + 18f, halfW, halfH + 18f),
        cornerRadius,
        cornerRadius,
        shadowPaint
    )

    // Clipped card interior
    val clipPath = Path().apply {
        addRoundRect(cardRect, cornerRadius, cornerRadius, Path.Direction.CW)
    }
    canvas.save()
    canvas.clipPath(clipPath)
    if (base != null) {
        drawBitmapCropped(canvas, base, cardRect, imagePaint)
    } else {
        // Stylized Kindred glass emblem card when creating a backdrop-only / icon story
        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                -halfW,
                -halfH,
                halfW,
                halfH,
                intArrayOf(
                    android.graphics.Color.argb(66, 255, 255, 255),
                    android.graphics.Color.argb(26, 255, 255, 255)
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(cardRect, cardFill)

        val emblemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = android.graphics.Color.WHITE
            textSize = cardWidth * 0.24f
        }
        canvas.drawText("✨", 0f, -cardHeight * 0.02f, emblemPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = android.graphics.Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textSize = cardWidth * 0.085f
        }
        canvas.drawText("KINDRED STORY", 0f, cardHeight * 0.18f, titlePaint)
    }
    canvas.restore()

    // Crisp rim highlight
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = android.graphics.Color.argb(85, 255, 255, 255)
    }
    canvas.drawRoundRect(cardRect, cornerRadius, cornerRadius, borderPaint)

    canvas.restore()
}

private fun drawSparklesOnAndroidCanvas(
    canvas: Canvas,
    sparkleEffect: StorySparkleEffect,
    backdrop: StoryBackdropPreset,
    width: Int,
    height: Int
) {
    when (sparkleEffect) {
        StorySparkleEffect.NONE -> Unit
        StorySparkleEffect.STARDUST -> {
            StardustPoints.forEach { pt ->
                val cx = pt.xFrac * width
                val cy = pt.yFrac * height
                val r = pt.radiusFrac * width
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.argb((pt.alpha * 255).toInt(), 255, 255, 255)
                }
                if (pt.isCrossStar) {
                    val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.argb((pt.alpha * 255).toInt(), 255, 255, 255)
                        strokeWidth = (r * 0.28f).coerceAtLeast(2f)
                        strokeCap = Paint.Cap.ROUND
                    }
                    canvas.drawLine(cx - r * 1.8f, cy, cx + r * 1.8f, cy, beamPaint)
                    canvas.drawLine(cx, cy - r * 1.8f, cx, cy + r * 1.8f, beamPaint)
                    canvas.drawCircle(cx, cy, r * 0.55f, paint)
                } else {
                    canvas.drawCircle(cx, cy, r, paint)
                }
            }
        }
        StorySparkleEffect.PRISM_GLOW -> {
            val prismPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    width * 0.8f,
                    height * 0.18f,
                    width * 0.72f,
                    intArrayOf(
                        android.graphics.Color.argb(95, 255, 0, 140),
                        android.graphics.Color.argb(55, 110, 80, 255),
                        android.graphics.Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), prismPaint)
        }
        StorySparkleEffect.BOKEH_SHIMMER -> {
            val tint = backdrop.glowColor.toArgb()
            val rComp = android.graphics.Color.red(tint)
            val gComp = android.graphics.Color.green(tint)
            val bComp = android.graphics.Color.blue(tint)
            BokehPoints.forEach { pt ->
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.argb((pt.alpha * 255).toInt(), rComp, gComp, bComp)
                }
                canvas.drawCircle(pt.xFrac * width, pt.yFrac * height, pt.radiusFrac * width, paint)
                val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 3f
                    color = android.graphics.Color.argb(75, 255, 255, 255)
                }
                canvas.drawCircle(pt.xFrac * width, pt.yFrac * height, pt.radiusFrac * width, ring)
            }
        }
    }
}

private fun drawElementsOnAndroidCanvas(
    canvas: Canvas,
    elements: List<StoryEditorElement>,
    targetWidth: Int,
    targetHeight: Int
) {
    elements.forEach { element ->
        val x = element.xFraction * targetWidth
        val y = element.yFraction * targetHeight
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(element.rotation)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = android.graphics.Color.argb(
                (element.color.alpha * 255).roundToInt(),
                (element.color.red * 255).roundToInt(),
                (element.color.green * 255).roundToInt(),
                (element.color.blue * 255).roundToInt()
            )
            when (element.kind) {
                StoryElementKind.TEXT -> {
                    typeface = storyTypeface(element.font)
                    textSize = targetWidth * 0.065f * element.scale
                }
                StoryElementKind.EMOJI -> textSize = targetWidth * 0.13f * element.scale
                StoryElementKind.STICKER -> textSize = targetWidth * 0.18f * element.scale
            }
        }

        if (element.kind == StoryElementKind.TEXT && element.hasBackground) {
            val textWidth = paint.measureText(element.text)
            val pad = paint.textSize * 0.38f
            val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = element.backgroundColor?.let { c ->
                    android.graphics.Color.argb(
                        (c.alpha * 255).roundToInt(),
                        (c.red * 255).roundToInt(),
                        (c.green * 255).roundToInt(),
                        (c.blue * 255).roundToInt()
                    )
                } ?: android.graphics.Color.argb(145, 0, 0, 0)
            }
            val rect = RectF(
                -textWidth / 2f - pad,
                -paint.textSize * 0.95f,
                textWidth / 2f + pad,
                paint.textSize * 0.35f
            )
            canvas.drawRoundRect(rect, paint.textSize * 0.35f, paint.textSize * 0.35f, backgroundPaint)
        }

        val baselineOffset = paint.textSize * 0.35f
        canvas.drawText(element.text, 0f, baselineOffset, paint)
        canvas.restore()
    }
}

@Composable
internal fun StorySparklePreviewCanvas(
    effect: StorySparkleEffect,
    backdrop: StoryBackdropPreset,
    modifier: Modifier = Modifier
) {
    if (effect == StorySparkleEffect.NONE) return
    Canvas(modifier = modifier.fillMaxSize()) {
        when (effect) {
            StorySparkleEffect.NONE -> Unit
            StorySparkleEffect.STARDUST -> {
                StardustPoints.forEach { pt ->
                    val cx = pt.xFrac * size.width
                    val cy = pt.yFrac * size.height
                    val r = pt.radiusFrac * size.width
                    val c = Color.White.copy(alpha = pt.alpha)
                    if (pt.isCrossStar) {
                        val stroke = (r * 0.28f).coerceAtLeast(1.5f)
                        drawLine(c, Offset(cx - r * 1.8f, cy), Offset(cx + r * 1.8f, cy), strokeWidth = stroke)
                        drawLine(c, Offset(cx, cy - r * 1.8f), Offset(cx, cy + r * 1.8f), strokeWidth = stroke)
                        drawCircle(c, radius = r * 0.55f, center = Offset(cx, cy))
                    } else {
                        drawCircle(c, radius = r, center = Offset(cx, cy))
                    }
                }
            }
            StorySparkleEffect.PRISM_GLOW -> {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0x66FF008C),
                            Color(0x3A6E50FF),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.8f, size.height * 0.18f),
                        radius = size.width * 0.72f
                    )
                )
            }
            StorySparkleEffect.BOKEH_SHIMMER -> {
                BokehPoints.forEach { pt ->
                    val center = Offset(pt.xFrac * size.width, pt.yFrac * size.height)
                    val r = pt.radiusFrac * size.width
                    drawCircle(
                        color = backdrop.glowColor.copy(alpha = pt.alpha),
                        radius = r,
                        center = center
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.28f),
                        radius = r,
                        center = center,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f)
                    )
                }
            }
        }
    }
}

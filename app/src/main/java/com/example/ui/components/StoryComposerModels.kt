package com.example.ui.components

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

enum class StoryBackdropStyle {
    GRADIENT,
    SOLID
}

/**
 * Full-bleed background presets for the 9:16 Story Composer, including multi-stop gradients
 * (magenta-to-violet, sunset, dark neon) and crisp solid colors.
 */
enum class StoryBackdropPreset(
    val id: String,
    val label: String,
    val tag: String,
    val style: StoryBackdropStyle,
    val colors: List<Color>,
    val glowColor: Color
) {
    MAGENTA_VIOLET(
        id = "magenta_violet",
        label = "Magenta",
        tag = "story_bg_magenta_violet",
        style = StoryBackdropStyle.GRADIENT,
        colors = listOf(Color(0xFFFF0080), Color(0xFFC1129E), Color(0xFF7928CA)),
        glowColor = Color(0xFFFF4DA6)
    ),
    SUNSET(
        id = "sunset",
        label = "Sunset",
        tag = "story_bg_sunset",
        style = StoryBackdropStyle.GRADIENT,
        colors = listOf(Color(0xFFFF512F), Color(0xFFF09819), Color(0xFFDD2476)),
        glowColor = Color(0xFFFF9A52)
    ),
    DARK_NEON(
        id = "dark_neon",
        label = "Dark Neon",
        tag = "story_bg_dark_neon",
        style = StoryBackdropStyle.GRADIENT,
        colors = listOf(Color(0xFF070812), Color(0xFF1F0954), Color(0xFF00E5FF)),
        glowColor = Color(0xFF00F5D4)
    ),
    AURORA_OCEAN(
        id = "aurora",
        label = "Aurora",
        tag = "story_bg_aurora",
        style = StoryBackdropStyle.GRADIENT,
        colors = listOf(Color(0xFF0F2027), Color(0xFF203A43), Color(0xFF2AF598)),
        glowColor = Color(0xFF2AF598)
    ),
    ROSE_GOLD(
        id = "rose_gold",
        label = "Rose Dusk",
        tag = "story_bg_rose_gold",
        style = StoryBackdropStyle.GRADIENT,
        colors = listOf(Color(0xFF5B247A), Color(0xFFED4264), Color(0xFFFFB88C)),
        glowColor = Color(0xFFFF88A8)
    ),
    MIDNIGHT_VELVET(
        id = "midnight_velvet",
        label = "Velvet",
        tag = "story_bg_velvet",
        style = StoryBackdropStyle.GRADIENT,
        colors = listOf(Color(0xFF121826), Color(0xFF253252), Color(0xFF6A1B4D)),
        glowColor = Color(0xFFA855F7)
    ),
    SOLID_OBSIDIAN(
        id = "solid_obsidian",
        label = "Obsidian",
        tag = "story_bg_solid_obsidian",
        style = StoryBackdropStyle.SOLID,
        colors = listOf(Color(0xFF111116)),
        glowColor = Color(0xFFFFFFFF)
    ),
    SOLID_CRIMSON(
        id = "solid_crimson",
        label = "Crimson",
        tag = "story_bg_solid_crimson",
        style = StoryBackdropStyle.SOLID,
        colors = listOf(Color(0xFFE11D48)),
        glowColor = Color(0xFFFF8FA3)
    ),
    SOLID_VIOLET(
        id = "solid_violet",
        label = "Violet",
        tag = "story_bg_solid_violet",
        style = StoryBackdropStyle.SOLID,
        colors = listOf(Color(0xFF7C3AED)),
        glowColor = Color(0xFFC4B5FD)
    ),
    SOLID_COBALT(
        id = "solid_cobalt",
        label = "Cobalt",
        tag = "story_bg_solid_cobalt",
        style = StoryBackdropStyle.SOLID,
        colors = listOf(Color(0xFF2563EB)),
        glowColor = Color(0xFF93C5FD)
    ),
    SOLID_EMERALD(
        id = "solid_emerald",
        label = "Emerald",
        tag = "story_bg_solid_emerald",
        style = StoryBackdropStyle.SOLID,
        colors = listOf(Color(0xFF059669)),
        glowColor = Color(0xFF6EE7B7)
    ),
    SOLID_IVORY(
        id = "solid_ivory",
        label = "Ivory",
        tag = "story_bg_solid_ivory",
        style = StoryBackdropStyle.SOLID,
        colors = listOf(Color(0xFFF4F1EA)),
        glowColor = Color(0xFF1F2937)
    );

    fun toComposeBrush(): Brush = if (colors.size >= 2) {
        Brush.linearGradient(colors = colors)
    } else {
        Brush.linearGradient(colors = listOf(colors.first(), colors.first()))
    }

    fun toArgbArray(): IntArray = IntArray(colors.size) { idx -> colors[idx].toArgb() }

    companion object {
        val gradientPresets: List<StoryBackdropPreset> = entries.filter { it.style == StoryBackdropStyle.GRADIENT }
        val solidPresets: List<StoryBackdropPreset> = entries.filter { it.style == StoryBackdropStyle.SOLID }
    }
}

enum class StoryMediaDisplayMode(val label: String) {
    FULL_BLEED("Fill"),
    CENTERED_CARD("Card")
}

enum class StorySparkleEffect(val label: String, val tag: String) {
    NONE("Clean", "story_sparkle_none"),
    STARDUST("Stardust", "story_sparkle_stardust"),
    PRISM_GLOW("Prism", "story_sparkle_prism"),
    BOKEH_SHIMMER("Bokeh", "story_sparkle_bokeh")
}

internal enum class StoryExportFormat(val label: String, val mimeType: String, val tag: String) {
    JPEG("JPEG", "image/jpeg", "story_export_jpeg"),
    WEBP("WebP", "image/webp", "story_export_webp")
}

enum class StoryPublishAudience(val label: String) {
    YOUR_STORY("Your Story"),
    CLOSE_FRIENDS("Close Friends")
}

data class StoryCardTransform(
    val offsetXFraction: Float = 0f,
    val offsetYFraction: Float = 0f,
    val scale: Float = 1f,
    val rotationDeg: Float = 0f
)

internal enum class StoryFilterPreset(
    val label: String,
    val tag: String,
    val saturation: Float,
    val brightness: Float,
    val contrast: Float,
    val redShift: Float,
    val greenShift: Float,
    val blueShift: Float
) {
    NATURAL("Natural", "story_filter_natural", 1f, 0f, 1f, 0f, 0f, 0f),
    WARM("Warm", "story_filter_warm", 1.06f, 6f, 1.03f, 14f, 6f, -8f),
    COOL("Cool", "story_filter_cool", 1.02f, 4f, 1.03f, -8f, 2f, 14f),
    VINTAGE("Vintage", "story_filter_vintage", 0.72f, 10f, 0.9f, 12f, 4f, -6f),
    BLACK_AND_WHITE("Black & White", "story_filter_bw", 0f, 4f, 1.05f, 0f, 0f, 0f),
    BRIGHT("Bright", "story_filter_bright", 1.12f, 20f, 1.04f, 4f, 4f, 4f),
    CINEMATIC("Cinematic", "story_filter_cinematic", 0.85f, -6f, 1.18f, -4f, 0f, 10f),
    SOFT("Soft", "story_filter_soft", 0.95f, 14f, 0.92f, 6f, 4f, 4f)
}

internal enum class StoryElementKind { TEXT, EMOJI, STICKER }

internal enum class StoryTextFont(val label: String, val tag: String) {
    STANDARD("Modern", "story_text_font_standard"),
    SERIF("Serif", "story_text_font_serif"),
    SCRIPT("Script", "story_text_font_script")
}

internal data class StoryEditorElement(
    val id: Long,
    val kind: StoryElementKind,
    val text: String,
    val xFraction: Float = 0.5f,
    val yFraction: Float = 0.45f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val color: Color = Color.White,
    val font: StoryTextFont = StoryTextFont.STANDARD,
    val hasBackground: Boolean = false,
    val backgroundColor: Color? = null
)

internal val StoryEditorEmojis = listOf("❤️", "😂", "😮", "😢", "👏", "🔥", "✨", "🥰", "😎", "🎉")
internal val StoryEditorStickers = listOf("📍", "🌈", "⭐", "🎬", "🍕", "☀️", "🌙", "💫", "🌸", "🕶️")
internal data class StoryStickerChip(
    val label: String,
    val textColor: Color,
    val backgroundColor: Color,
    val tag: String
)

internal val StoryStickerChips = listOf(
    StoryStickerChip("MUSIC", Color.White, Color(0xFFE1306C), "story_chip_music"),
    StoryStickerChip("GIF", Color.White, Color(0xFF262626), "story_chip_gif"),
    StoryStickerChip("LOCATION", Color.White, Color(0xFF7B2FF7), "story_chip_location"),
    StoryStickerChip("MENTION", Color.White, Color(0xFFF56040), "story_chip_mention"),
    StoryStickerChip("QUESTIONS", Color(0xFFE1306C), Color.White, "story_chip_questions"),
    StoryStickerChip("ADD YOURS", Color.White, Color(0xFFED4956), "story_chip_add_yours"),
    StoryStickerChip("AVATAR", Color.White, Color(0xFF833AB4), "story_chip_avatar")
)

internal val StoryTextColors = listOf(
    Color.White,
    Color.Black,
    Color(0xFFFFD166),
    Color(0xFFEF476F),
    Color(0xFF06D6A0),
    Color(0xFF118AB2)
)

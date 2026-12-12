package com.mathhandwrite.app.model

// ---------------------------------------------------------------------------
// Paper
// ---------------------------------------------------------------------------

/** Background paper style used by the renderer. */
enum class PaperStyle(val displayName: String) {
    BLANK("纯白纸"),
    LINED("横线作业纸"),
    GRID("数学方格纸"),
    EXAM("试卷答题纸"),
    WARM_CREAM("护眼米黄纸")
}

// ---------------------------------------------------------------------------
// Ink
// ---------------------------------------------------------------------------

/** Ink colour simulating a specific pen type. */
enum class InkColor(val displayName: String, val argb: Int) {
    BLACK_GEL("黑色中性笔", 0xFF1A1D24.toInt()),
    BLUE_BALLPOINT("蓝色圆珠笔", 0xFF1A4B9C.toInt()),
    BLUE_BLACK_FOUNTAIN("蓝黑钢笔", 0xFF1C2D4A.toInt()),
    PENCIL_GRAY("2B铅笔", 0xFF4A4D52.toInt())
}

// ---------------------------------------------------------------------------
// Fonts
// ---------------------------------------------------------------------------

/**
 * Handwriting font families.
 *
 * [assetFileName] points into `assets/fonts/`; `null` means the family is
 * resolved at runtime (system serif or a user-supplied file).
 *
 * v1.5.1: every family declares the same `cjkFallbackAsset`
 * ([STUDENT_HAND]'s homework handwriting) so Latin-only faces and
 * user-imported fonts never drop to a system sans-serif mid-sentence.
 */
enum class HandwritingFont(
    val displayName: String,
    val assetFileName: String?,
    val cjkFallbackAsset: String? = "StudentHand-Regular.ttf"
) {
    STUDENT_HAND("学生手写作业体 (推荐)", "StudentHand-Regular.ttf", "StudentHand-Regular.ttf"),
    LONG_CANG("龙藏连笔行书", "LongCang-Regular.ttf", "StudentHand-Regular.ttf"),
    PEN_JASON("清松工整硬笔", "JasonHandwriting-Regular.ttf", "StudentHand-Regular.ttf"),
    ENGLISH_CAVEAT("英文手写+中文手写", "Caveat-Regular.ttf", "StudentHand-Regular.ttf"),
    CUSTOM("自定义字体", null, "StudentHand-Regular.ttf")
}

/** Camera photo realism filter presets applied on top of rendered pages. */
enum class PhotoFilterPreset(val displayName: String) {
    NONE("纯净电子稿"),
    DESK_PHOTO("课桌实拍"),
    NATURAL_DAYLIGHT("自然光实拍"),
    NIGHT_STUDY("台灯夜读实拍"),
    SCAN_ENHANCED("扫描增强")
}

// ---------------------------------------------------------------------------
// Render configuration
// ---------------------------------------------------------------------------

/**
 * Full description of how a page should be drawn.
 *
 * [seed] drives the deterministic jitter/texture pseudo-randomness so the same
 * document always renders identically.
 */
data class RenderConfig(
    val paperStyle: PaperStyle = PaperStyle.LINED,
    val inkColor: InkColor = InkColor.BLACK_GEL,
    val font: HandwritingFont = HandwritingFont.STUDENT_HAND,
    val customFontPath: String? = null,
    val fontSizeSp: Float = 24f,
    val lineSpacingMultiplier: Float = 1.65f,
    val jitterIntensity: Float = 0.72f,
    val paperTextureEnabled: Boolean = true,
    val inkWarpAndBleed: Boolean = true,
    val pageCurl3D: Boolean = true,
    val photoFilterPreset: PhotoFilterPreset = PhotoFilterPreset.NONE,
    val perspectiveTilt: Float = 0f,
    val shadowLighting: Float = 0.45f,
    val cameraGrain: Float = 0.30f,
    val autoCropToContent: Boolean = false,
    val pageWidthPx: Int = 1240,
    val pageHeightPx: Int = 1754,
    val marginPx: Int = 96,
    val seed: Long = 42L
)

// ---------------------------------------------------------------------------
// Document content
// ---------------------------------------------------------------------------

/** A single inline fragment: either plain text or embedded math. */
sealed interface InlineRun {
    data class TextRun(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false
    ) : InlineRun

    data class InlineMath(
        val latex: String,
        val node: MathNode
    ) : InlineRun
}

/** Block-level element of a document. */
sealed interface DocumentBlock {
    data class Heading(
        val level: Int,
        val runs: List<InlineRun>
    ) : DocumentBlock

    data class Paragraph(val runs: List<InlineRun>) : DocumentBlock

    data class BulletItem(
        val prefix: String,
        val runs: List<InlineRun>
    ) : DocumentBlock

    /** Centered math shown on its own line. */
    data class DisplayMath(
        val latex: String,
        val node: MathNode
    ) : DocumentBlock

    data object HorizontalRule : DocumentBlock

    data object BlankLine : DocumentBlock
}

// ---------------------------------------------------------------------------
// OCR
// ---------------------------------------------------------------------------

/** Which recognition backend performs the scan. */
enum class OcrMode(val displayName: String) {
    OFFLINE_MLKIT("本地离线识别 (ML Kit)"),
    AI_VISION_API("AI 视觉公式识别 (支持复杂LaTeX)")
}

/** OpenAI-compatible vision endpoints offered as one-tap presets. */
enum class VisionApiPreset(
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String
) {
    QWEN_VL("通义千问 VL (阿里云)", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-vl-max"),
    OPENAI("OpenAI GPT-4o", "https://api.openai.com/v1", "gpt-4o-mini"),
    SILICONFLOW("硅基流动 (Qwen2.5-VL)", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-VL-72B-Instruct"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "google/gemini-2.0-flash-001"),
    CUSTOM("自定义 OpenAI 兼容接口", "", "")
}

/** Persisted OCR settings. */
data class OcrConfig(
    val mode: OcrMode = OcrMode.OFFLINE_MLKIT,
    val preset: VisionApiPreset = VisionApiPreset.SILICONFLOW,
    val apiBaseUrl: String = VisionApiPreset.SILICONFLOW.defaultBaseUrl,
    val apiKey: String = "",
    val modelName: String = VisionApiPreset.SILICONFLOW.defaultModel
)

/** Outcome of a recognition attempt. */
sealed interface OcrResult {
    data class Success(
        val text: String,
        val engineUsed: String
    ) : OcrResult

    data class Error(val message: String) : OcrResult
}

// ---------------------------------------------------------------------------
// Rendered output
// ---------------------------------------------------------------------------

/** One rasterized page produced by the renderer. */
data class RenderedPage(
    val pageIndex: Int,
    val totalPages: Int,
    val width: Int,
    val height: Int,
    val bitmap: android.graphics.Bitmap
)

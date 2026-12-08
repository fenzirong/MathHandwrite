package com.mathhandwrite.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import com.mathhandwrite.app.model.DocumentBlock
import com.mathhandwrite.app.model.HandwritingFont
import com.mathhandwrite.app.model.InkColor
import com.mathhandwrite.app.model.OcrConfig
import com.mathhandwrite.app.model.OcrMode
import com.mathhandwrite.app.model.OcrResult
import com.mathhandwrite.app.model.PaperStyle
import com.mathhandwrite.app.model.PhotoFilterPreset
import com.mathhandwrite.app.model.RenderConfig
import com.mathhandwrite.app.model.RenderedPage
import com.mathhandwrite.app.ocr.OcrRepository
import com.mathhandwrite.app.ocr.OcrSettingsStore
import com.mathhandwrite.app.parser.MarkdownLatexParser
import com.mathhandwrite.app.renderer.FontManager
import com.mathhandwrite.app.renderer.HandwritingExporter
import com.mathhandwrite.app.renderer.HandwritingRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One immutable snapshot of everything the three tabs need to draw.
 *
 * A single data class keeps [MainViewModel.uiState] to one StateFlow, so the UI
 * collects once instead of juggling a dozen independent flows.
 */
data class MainUiState(
    val inputText: String = "",
    val renderConfig: RenderConfig = RenderConfig(),
    val ocrConfig: OcrConfig = OcrConfig(),
    val renderedPages: List<RenderedPage> = emptyList(),
    val isRendering: Boolean = false,
    val isRecognizing: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val customFontLabel: String? = null
) {
    /** True once there is something worth showing on the preview tab. */
    val hasPreview: Boolean get() = renderedPages.isNotEmpty()

    /** Whether the AI vision backend (instead of offline ML Kit) is selected. */
    val isAiOcrActive: Boolean get() = ocrConfig.mode == OcrMode.AI_VISION_API
}

/**
 * Owns parsing, rendering, OCR and export for the whole app.
 *
 * Rendering runs on [Dispatchers.Default] because it is pure CPU work; gallery
 * export runs on [Dispatchers.IO] because it hits MediaStore.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext

    /**
     * Owned scope instead of `viewModelScope`, so this file does not depend on
     * `androidx.lifecycle:lifecycle-viewmodel-ktx` being on the classpath.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val ocrSettingsStore = OcrSettingsStore(appContext)
    private val fontManager = FontManager(appContext)
    private val renderer = HandwritingRenderer(appContext)
    private val ocrRepository = OcrRepository(appContext)

    private val _uiState = MutableStateFlow(
        MainUiState(
            inputText = SAMPLE_MATH_SOLUTION,
            ocrConfig = ocrSettingsStore.load()
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        // Pre-render the bundled sample so the first launch already shows a
        // finished handwritten page instead of an empty preview tab.
        scope.launch { renderNow() }
    }

    // ------------------------------------------------------------------
    // Input editing
    // ------------------------------------------------------------------

    fun updateInputText(text: String) {
        _uiState.update { it.copy(inputText = text) }
    }

    fun clearInput() {
        _uiState.update {
            it.copy(
                inputText = "",
                renderedPages = emptyList(),
                statusMessage = "已清空输入",
                errorMessage = null
            )
        }
    }

    fun loadSampleMath() {
        _uiState.update { it.copy(inputText = SAMPLE_MATH_SOLUTION, errorMessage = null) }
        renderNow()
    }

    // ------------------------------------------------------------------
    // Render configuration
    // ------------------------------------------------------------------

    fun updateRenderConfig(transform: (RenderConfig) -> RenderConfig) {
        _uiState.update { it.copy(renderConfig = transform(it.renderConfig)) }
    }

    /** Applies a style change and re-renders in one shot (chip / dot taps). */
    fun applyStyleChangeAndRender(transform: (RenderConfig) -> RenderConfig) {
        updateRenderConfig(transform)
        renderNow()
    }

    fun randomizeHandwriting() {
        _uiState.update {
            it.copy(renderConfig = it.renderConfig.copy(seed = System.currentTimeMillis()))
        }
        renderNow()
    }

    /**
     * Applies a camera-realistic photo filter preset together with the smart
     * defaults that make that preset actually look like the real thing, then
     * re-renders.
     *
     * Keeping the six photo knobs (preset + tilt + lighting + grain + crop)
     * consistent inside one transaction is what makes the filter chips feel
     * like a single "look" instead of four unrelated sliders.
     */
    fun selectPhotoFilterPreset(preset: PhotoFilterPreset) {
        _uiState.update {
            it.copy(
                renderConfig = it.renderConfig.copy(
                    photoFilterPreset = preset,
                    perspectiveTilt = preset.defaultPerspectiveTilt,
                    shadowLighting = preset.defaultShadowLighting,
                    cameraGrain = preset.defaultCameraGrain
                )
            )
        }
        renderNow()
    }

    /** Toggles "auto crop the blank bottom" and re-renders immediately. */
    fun setAutoCropToContent(enabled: Boolean) {
        _uiState.update {
            it.copy(renderConfig = it.renderConfig.copy(autoCropToContent = enabled))
        }
        renderNow()
    }

    fun importCustomFont(uri: Uri) {
        scope.launch {
            val path = withContext(Dispatchers.IO) {
                runCatching { fontManager.importCustomFont(uri) }.getOrNull()
            }
            if (path.isNullOrBlank()) {
                _uiState.update {
                    it.copy(errorMessage = "字体导入失败：请确认所选文件是 .ttf 或 .otf")
                }
                return@launch
            }
            val label = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "自定义字体"
            _uiState.update {
                it.copy(
                    renderConfig = it.renderConfig.copy(
                        font = HandwritingFont.CUSTOM,
                        customFontPath = path
                    ),
                    customFontLabel = label,
                    statusMessage = "自定义字体已导入：$label",
                    errorMessage = null
                )
            }
            renderNow()
        }
    }

    // ------------------------------------------------------------------
    // OCR settings + recognition
    // ------------------------------------------------------------------

    fun updateOcrConfig(config: OcrConfig) {
        _uiState.update { it.copy(ocrConfig = config) }
        runCatching { ocrSettingsStore.save(config) }
            .onFailure { throwable ->
                _uiState.update {
                    it.copy(errorMessage = "识别设置保存失败：${throwable.message ?: "未知错误"}")
                }
            }
    }

    fun saveOcrConfig(config: OcrConfig) {
        updateOcrConfig(config)
        _uiState.update {
            it.copy(statusMessage = "识别设置已保存", errorMessage = null)
        }
    }

    fun recognizeImage(uri: Uri) {
        val config = _uiState.value.ocrConfig
        if (config.mode == OcrMode.AI_VISION_API && config.apiKey.isBlank()) {
            _uiState.update {
                it.copy(
                    errorMessage = "AI 视觉识别需要 API Key：请到「设置」填写，或切回本地离线识别"
                )
            }
            return
        }
        _uiState.update {
            it.copy(isRecognizing = true, errorMessage = null, statusMessage = null)
        }
        scope.launch {
            val result = runCatching { ocrRepository.recognizeImage(uri, config) }
                .getOrElse { OcrResult.Error(it.message ?: "图片识别失败") }
            when (result) {
                is OcrResult.Success -> {
                    _uiState.update {
                        it.copy(
                            inputText = result.text.ifBlank { it.inputText },
                            isRecognizing = false,
                            statusMessage = "识别完成（${result.engineUsed}），已填入编辑器"
                        )
                    }
                    renderNow()
                }

                is OcrResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isRecognizing = false,
                            errorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    fun renderNow() {
        val snapshot = _uiState.value
        if (snapshot.inputText.isBlank()) {
            _uiState.update {
                it.copy(
                    renderedPages = emptyList(),
                    isRendering = false,
                    errorMessage = "内容为空：先输入题目，或用「相册识图 / 拍照识图」识别一张数学题图片"
                )
            }
            return
        }
        _uiState.update { it.copy(isRendering = true, errorMessage = null) }
        scope.launch {
            val outcome = withContext(Dispatchers.Default) {
                runCatching {
                    val blocks: List<DocumentBlock> = MarkdownLatexParser.parse(snapshot.inputText)
                    renderer.render(blocks, snapshot.renderConfig)
                }
            }
            outcome
                .onSuccess { pages ->
                    _uiState.update {
                        it.copy(
                            renderedPages = pages,
                            isRendering = false,
                            statusMessage = if (pages.isEmpty()) {
                                "没有可渲染的内容，检查一下 Markdown / LaTeX 语法"
                            } else {
                                "已生成 ${pages.size} 页手写稿"
                            },
                            errorMessage = null
                        )
                    }
                }
                .onFailure { throwable ->
                    _uiState.update {
                        it.copy(
                            isRendering = false,
                            errorMessage = "渲染失败：${throwable.message ?: throwable::class.java.simpleName}"
                        )
                    }
                }
        }
    }

    // ------------------------------------------------------------------
    // Export / share
    // ------------------------------------------------------------------

    fun saveToGallery() {
        val pages = _uiState.value.renderedPages
        if (pages.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "还没有生成手写图片，先去预览页渲染一下") }
            return
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { HandwritingExporter.savePagesToGallery(appContext, pages) }
                    .getOrElse { Result.failure(it) }
            }
            result
                .onSuccess { uris ->
                    _uiState.update {
                        it.copy(
                            statusMessage = "已保存 ${uris.size} 张图片到相册（Pictures/$GALLERY_FOLDER_NAME）",
                            errorMessage = null
                        )
                    }
                }
                .onFailure { throwable ->
                    _uiState.update {
                        it.copy(errorMessage = "保存失败：${throwable.message ?: "未知错误"}")
                    }
                }
        }
    }

    fun createShareIntent(): Intent? {
        val pages = _uiState.value.renderedPages
        if (pages.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "还没有可分享的图片") }
            return null
        }
        return runCatching { HandwritingExporter.createShareIntent(appContext, pages) }
            .getOrElse { throwable ->
                _uiState.update { it.copy(errorMessage = "分享失败：${throwable.message}") }
                null
            }
    }

    override fun onCleared() {
        super.onCleared()
        runCatching { ocrRepository.release() }
        scope.cancel()
    }

    // ------------------------------------------------------------------
    // One-shot snackbar messages
    // ------------------------------------------------------------------

    fun consumeStatusMessage(): String? {
        val message = _uiState.value.statusMessage ?: return null
        _uiState.update { it.copy(statusMessage = null) }
        return message
    }

    fun consumeErrorMessage(): String? {
        val message = _uiState.value.errorMessage ?: return null
        _uiState.update { it.copy(errorMessage = null) }
        return message
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(statusMessage = message) }
    }

    fun showError(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    companion object {
        /** Sub-folder the exporter writes into under Pictures/. */
        const val GALLERY_FOLDER_NAME: String = "MathHandwrite"

        /** Mirrors `RenderConfig.seed`'s default so the first paint is deterministic. */
        const val DEFAULT_SEED: Long = 42L

        /** Palette defaults reused by the quick style strips. */
        val DEFAULT_PAPER_STYLE: PaperStyle = RenderConfig().paperStyle
        val DEFAULT_INK_COLOR: InkColor = RenderConfig().inkColor

        /**
         * A realistic Chinese AI-generated solution mixing inline math,
         * display math, fractions, radicals, a quadratic formula and an
         * integral, so the first launch produces a satisfying multi-section
         * handwritten page.
         */
        val SAMPLE_MATH_SOLUTION: String = """
# 高中数学 · 二次函数与定积分 手写笔记

## 一、题目

已知二次函数 ${'$'}f(x)=ax^{2}+bx+c${'$'} 满足 ${'$'}f(1)=0${'$'}，${'$'}f(-1)=8${'$'}，且图象顶点横坐标为 ${'$'}\dfrac{1}{2}${'$'}，求 ${'$'}f(x)${'$'} 的解析式与最小值。

## 二、解题步骤

**步骤 1 · 由顶点横坐标得到 ${'$'}b${'$'} 与 ${'$'}a${'$'} 的关系**

${'$'}${'$'}
-\frac{b}{2a}=\frac{1}{2}\quad\Longrightarrow\quad b=-a
${'$'}${'$'}

**步骤 2 · 代入两点条件列方程组**

由 ${'$'}f(1)=0${'$'} 得 ${'$'}a+b+c=0${'$'}；由 ${'$'}f(-1)=8${'$'} 得 ${'$'}a-b+c=8${'$'}。

${'$'}${'$'}
\begin{cases} a+b+c=0 \\ a-b+c=8 \end{cases}
${'$'}${'$'}

两式相减得 ${'$'}2b=-8${'$'}，所以 ${'$'}b=-4${'$'}，${'$'}a=4${'$'}，${'$'}c=0${'$'}。

**步骤 3 · 配方求最值**

${'$'}${'$'}
f(x)=4x^{2}-4x=4\left(x-\frac{1}{2}\right)^{2}-1
${'$'}${'$'}

因此当 ${'$'}x=\dfrac{1}{2}${'$'} 时取得最小值 ${'$'}f_{\min}=-1${'$'}。

**步骤 4 · 判别式与求根公式**

${'$'}${'$'}
\Delta=b^{2}-4ac=16>0,\qquad x=\frac{4\pm\sqrt{16}}{8}=\frac{1\pm 1}{2}
${'$'}${'$'}

所以两根为 ${'$'}x_{1}=0${'$'}，${'$'}x_{2}=1${'$'}，与 ${'$'}f(1)=0${'$'} 完全吻合。

## 三、拓展 · 用定积分复核

${'$'}${'$'}
\int_{0}^{1}\left(4x^{2}-4x\right)\,\mathrm{d}x=\left[\frac{4x^{3}}{3}-2x^{2}\right]_{0}^{1}=\frac{4}{3}-2=-\frac{2}{3}
${'$'}${'$'}

由于 ${'$'}\int_{0}^{1} f(x)\,\mathrm{d}x<0${'$'}，说明图象在 ${'$'}[0,1]${'$'} 上大部分位于 ${'$'}x${'$'} 轴下方，与最小值 ${'$'}-1${'$'} 的结论一致。

**均值不等式对照**

${'$'}${'$'}
\sqrt{\frac{a^{2}+b^{2}}{2}}\;\ge\;\frac{a+b}{2}\qquad(a,b>0)
${'$'}${'$'}

## 四、结论

- 解析式：${'$'}f(x)=4x^{2}-4x${'$'}
- 最小值：${'$'}-1${'$'}，在 ${'$'}x=\dfrac{1}{2}${'$'} 处取得
- 零点：${'$'}x=0${'$'} 与 ${'$'}x=1${'$'}
        """.trimIndent()
    }
}


// ---------------------------------------------------------------------------
// Photo filter preset defaults
// ---------------------------------------------------------------------------

/**
 * Camera-realism defaults applied in one tap by [MainViewModel.selectPhotoFilterPreset].
 *
 * The three knobs are tuned per preset so a chip tap produces a ready-to-use
 * look instead of dropping the user into three untouched sliders:
 *
 * - [PhotoFilterPreset.NONE] - clean electronic sheet: no tilt, no lighting, no grain.
 * - [PhotoFilterPreset.DESK_PHOTO] - shot from above on a desk: slight tilt,
 *   strong side shadow, noticeable sensor grain.
 * - [PhotoFilterPreset.NATURAL_DAYLIGHT] - handheld near a window: opposite
 *   tilt, softer light, mild grain.
 * - [PhotoFilterPreset.NIGHT_STUDY] - homework snapped under a single desk
 *   lamp: a decided right-leaning tilt, the heaviest lighting of any preset
 *   (so the lamp spotlight, the notebook page arch and the overhead phone
 *   shadow all read), and high-ISO grain because the sensor is straining.
 * - [PhotoFilterPreset.SCAN_ENHANCED] - flatbed-style scan: perfectly straight,
 *   minimal lighting, near-zero grain.
 */
private val PhotoFilterPreset.defaultPerspectiveTilt: Float
    get() = when (this) {
        PhotoFilterPreset.NONE -> 0f
        PhotoFilterPreset.DESK_PHOTO -> 0.35f
        PhotoFilterPreset.NATURAL_DAYLIGHT -> -0.25f
        PhotoFilterPreset.NIGHT_STUDY -> 0.42f
        PhotoFilterPreset.SCAN_ENHANCED -> 0f
    }

private val PhotoFilterPreset.defaultShadowLighting: Float
    get() = when (this) {
        PhotoFilterPreset.NONE -> 0f
        PhotoFilterPreset.DESK_PHOTO -> 0.55f
        PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.40f
        PhotoFilterPreset.NIGHT_STUDY -> 0.72f
        PhotoFilterPreset.SCAN_ENHANCED -> 0.20f
    }

private val PhotoFilterPreset.defaultCameraGrain: Float
    get() = when (this) {
        PhotoFilterPreset.NONE -> 0f
        PhotoFilterPreset.DESK_PHOTO -> 0.35f
        PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.25f
        PhotoFilterPreset.NIGHT_STUDY -> 0.45f
        PhotoFilterPreset.SCAN_ENHANCED -> 0.10f
    }
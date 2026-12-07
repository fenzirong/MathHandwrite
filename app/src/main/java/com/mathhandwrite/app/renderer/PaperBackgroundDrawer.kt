package com.mathhandwrite.app.renderer

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import com.mathhandwrite.app.model.PaperStyle
import com.mathhandwrite.app.model.RenderConfig
import kotlin.math.max
import kotlin.random.Random

/**
 * Paints the paper substrate behind the handwriting.
 *
 * Everything uses plain [Canvas] primitives — no bitmaps, no per-cell object
 * allocation beyond the shared [paint] — so a full A4 page at 1240x1754 stays
 * cheap enough to rasterize on a background thread with room to spare.
 *
 * `pageIndex` drives the exam header ("答题纸 / 第 X 页") and keeps the grain
 * generator from making page 2 look like a photocopy of page 1.
 */
object PaperBackgroundDrawer {

    // Base tints ------------------------------------------------------------
    private const val PAPER_WHITE = 0xFFFCFBF8.toInt()
    private const val PAPER_GRID_BASE = 0xFFFBFBF7.toInt()
    private const val PAPER_EXAM = 0xFFFEFDFA.toInt()
    private const val PAPER_CREAM = 0xFFF5EEDB.toInt()

    // Rule tints ------------------------------------------------------------
    private const val RULE_BLUE_GRAY = 0xFFAFBFD0.toInt()
    private const val RULE_RED_MARGIN = 0xFFD98A8A.toInt()
    private const val RULE_GRID = 0xFFCADDE4.toInt()
    private const val RULE_CREAM = 0xFFD8C9A8.toInt()
    private const val RULE_EXAM = 0xFFC2CBD6.toInt()
    private const val HEADER_INK = 0xFF7C8794.toInt()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * Fills the whole canvas with the chosen paper style, then (when
     * [RenderConfig.paperTextureEnabled]) overlays organic grain and a soft
     * desk-lighting vignette.
     *
     * @param canvas target canvas; its width/height define the page extent.
     * @param config active render configuration (paper style + texture flag).
     * @param lineHeightPx distance between ruled lines / grid rows, in pixels.
     * @param pageIndex zero-based page number, used by the exam header.
     * @param rng deterministic randomness source for grain placement.
     */
    fun drawPaper(
        canvas: Canvas,
        config: RenderConfig,
        lineHeightPx: Float,
        pageIndex: Int,
        rng: Random
    ) {
        val width = resolveWidth(canvas, config)
        val height = resolveHeight(canvas, config)
        if (width <= 0f || height <= 0f) return

        val safeLine = if (lineHeightPx.isFinite() && lineHeightPx > 4f) lineHeightPx else 64f

        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.alpha = 255

        when (config.paperStyle) {
            PaperStyle.BLANK -> drawBlank(canvas, width, height)
            PaperStyle.LINED -> drawLined(canvas, width, height, safeLine)
            PaperStyle.GRID -> drawGrid(canvas, width, height, safeLine)
            PaperStyle.EXAM -> drawExam(canvas, width, height, safeLine, pageIndex)
            PaperStyle.WARM_CREAM -> drawWarmCream(canvas, width, height, safeLine)
        }

        if (config.paperTextureEnabled) {
            drawGrain(canvas, width, height, rng)
            drawVignette(canvas, width, height)
        }
    }

    // ------------------------------------------------------------------
    // Styles
    // ------------------------------------------------------------------

    private fun drawBlank(canvas: Canvas, width: Float, height: Float) {
        canvas.drawColor(PAPER_WHITE)

        // Barely-there warm wash keeps the sheet from reading as flat white.
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFFDF6.toInt()
        paint.alpha = 14
        canvas.drawRect(0f, 0f, width, height * 0.2f, paint)
        paint.alpha = 255
    }

    private fun drawLined(canvas: Canvas, width: Float, height: Float, lineHeight: Float) {
        canvas.drawColor(PAPER_WHITE)

        val marginX = width * 0.095f
        val top = height * 0.075f

        // Horizontal ruled lines.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1.1f, lineHeight * 0.02f)
        paint.color = RULE_BLUE_GRAY
        paint.alpha = 118

        var y = top
        while (y <= height - top * 0.4f) {
            canvas.drawLine(marginX - lineHeight * 0.12f, y, width - marginX * 0.55f, y, paint)
            y += lineHeight
        }

        // Faint red vertical margin rule.
        paint.color = RULE_RED_MARGIN
        paint.alpha = 96
        paint.strokeWidth = max(1.4f, lineHeight * 0.028f)
        canvas.drawLine(marginX, top - lineHeight * 0.5f, marginX, height - top * 0.3f, paint)

        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    private fun drawGrid(canvas: Canvas, width: Float, height: Float, lineHeight: Float) {
        canvas.drawColor(PAPER_GRID_BASE)

        val cell = max(20f, lineHeight * 0.5f)
        val inset = width * 0.05f
        val right = width - inset
        val bottom = height - inset

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1f, cell * 0.018f)

        // Minor grid.
        paint.color = RULE_GRID
        paint.alpha = 92
        var x = inset
        while (x <= right) {
            canvas.drawLine(x, inset, x, bottom, paint)
            x += cell
        }
        var y = inset
        while (y <= bottom) {
            canvas.drawLine(inset, y, right, y, paint)
            y += cell
        }

        // Every fifth line slightly stronger, like real graph paper.
        paint.alpha = 150
        paint.strokeWidth = max(1.3f, cell * 0.026f)
        x = inset
        var column = 0
        while (x <= right) {
            if (column % 5 == 0) canvas.drawLine(x, inset, x, bottom, paint)
            x += cell
            column++
        }
        y = inset
        var row = 0
        while (y <= bottom) {
            if (row % 5 == 0) canvas.drawLine(inset, y, right, y, paint)
            y += cell
            row++
        }

        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    private fun drawExam(
        canvas: Canvas,
        width: Float,
        height: Float,
        lineHeight: Float,
        pageIndex: Int
    ) {
        canvas.drawColor(PAPER_EXAM)

        val marginX = width * 0.085f
        val headerTop = height * 0.052f
        val headerBaseline = headerTop + lineHeight * 0.52f

        // Subtle top header band.
        paint.style = Paint.Style.FILL
        paint.color = 0xFFF3F5F8.toInt()
        paint.alpha = 120
        canvas.drawRect(
            marginX * 0.5f,
            headerTop * 0.55f,
            width - marginX * 0.5f,
            headerBaseline + lineHeight * 0.34f,
            paint
        )
        paint.alpha = 255

        // Header text: "答题纸 / 第 X 页".
        paint.style = Paint.Style.FILL
        paint.color = HEADER_INK
        paint.alpha = 205
        paint.textSize = max(14f, lineHeight * 0.36f)
        paint.textAlign = Paint.Align.CENTER
        paint.letterSpacing = 0.04f

        val headerText = "答题纸 / 第 ${pageIndex + 1} 页"
        canvas.drawText(headerText, width / 2f, headerBaseline, paint)

        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0f
        paint.alpha = 255

        // Header divider.
        val dividerY = headerBaseline + lineHeight * 0.36f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1.6f, lineHeight * 0.03f)
        paint.color = RULE_EXAM
        paint.alpha = 190
        canvas.drawLine(marginX * 0.6f, dividerY, width - marginX * 0.6f, dividerY, paint)

        // Clean ruled writing area below the header.
        paint.strokeWidth = max(1f, lineHeight * 0.016f)
        paint.color = RULE_EXAM
        paint.alpha = 105
        var y = dividerY + lineHeight * 0.9f
        while (y <= height - lineHeight * 0.5f) {
            canvas.drawLine(marginX, y, width - marginX, y, paint)
            y += lineHeight
        }

        // Left border rule, giving the answer sheet a stitched binding edge.
        paint.alpha = 150
        paint.strokeWidth = max(1.4f, lineHeight * 0.022f)
        canvas.drawLine(
            marginX * 0.62f,
            headerTop * 0.55f,
            marginX * 0.62f,
            height - lineHeight * 0.35f,
            paint
        )

        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    private fun drawWarmCream(canvas: Canvas, width: Float, height: Float, lineHeight: Float) {
        canvas.drawColor(PAPER_CREAM)

        val marginX = width * 0.085f
        val top = height * 0.07f

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1f, lineHeight * 0.018f)
        paint.color = RULE_CREAM
        paint.alpha = 105

        var y = top
        while (y <= height - top * 0.4f) {
            canvas.drawLine(marginX, y, width - marginX * 0.55f, y, paint)
            y += lineHeight
        }

        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    // ------------------------------------------------------------------
    // Texture & lighting
    // ------------------------------------------------------------------

    private fun drawGrain(canvas: Canvas, width: Float, height: Float, rng: Random) {
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.shader = null

        // Speckle density scales with page area so a small canvas stays clean.
        val speckCount = ((width * height) / 5200f).toInt().coerceIn(320, 1700)
        var i = 0
        while (i < speckCount) {
            val px = rng.nextFloat() * width
            val py = rng.nextFloat() * height
            val radius = 0.35f + rng.nextFloat() * 1.05f
            val dark = rng.nextBoolean()
            paint.color = if (dark) 0xFF6E6250.toInt() else 0xFFFFFDF6.toInt()
            paint.alpha = 10 + rng.nextInt(0, 16)
            canvas.drawCircle(px, py, radius, paint)
            i++
        }

        // Faint horizontal fibre streaks, like laid paper.
        val streakCount = 26 + rng.nextInt(0, 18)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.8f
        paint.color = 0xFF7A6B55.toInt()
        paint.alpha = 8

        i = 0
        while (i < streakCount) {
            val py = rng.nextFloat() * height
            val startX = rng.nextFloat() * width * 0.35f
            val endX = startX + width * (0.25f + rng.nextFloat() * 0.6f)
            val wobble = (rng.nextFloat() - 0.5f) * 3.5f
            canvas.drawLine(startX, py, endX, py + wobble, paint)
            i++
        }

        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    private fun drawVignette(canvas: Canvas, width: Float, height: Float) {
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL

        // Edge falloff, as if the sheet curls away from the light.
        paint.shader = RadialGradient(
            width * 0.46f,
            height * 0.42f,
            max(width, height) * 0.82f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                0x0F000000,
                0x33000000
            ),
            floatArrayOf(0f, 0.52f, 0.82f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width, height, paint)

        // Soft warm highlight in the upper-left, as if lit from a window.
        paint.shader = RadialGradient(
            width * 0.18f,
            height * 0.12f,
            max(width, height) * 0.55f,
            intArrayOf(0x16FFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width, height, paint)

        paint.shader = null
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun resolveWidth(canvas: Canvas, config: RenderConfig): Float {
        val w = canvas.width.toFloat()
        return if (w > 0f) w else config.pageWidthPx.toFloat()
    }

    private fun resolveHeight(canvas: Canvas, config: RenderConfig): Float {
        val h = canvas.height.toFloat()
        return if (h > 0f) h else config.pageHeightPx.toFloat()
    }
}

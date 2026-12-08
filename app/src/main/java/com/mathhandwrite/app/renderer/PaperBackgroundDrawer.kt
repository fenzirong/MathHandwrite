package com.mathhandwrite.app.renderer

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.MaskFilter
import android.graphics.Paint
import android.graphics.Path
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

    // Fibre tints -----------------------------------------------------------
    /** Warm cellulose tone: the amber half of a paper's fibre network. */
    private const val PULP_WARM = 0xFF7A6B55.toInt()

    /** Cool cellulose tone, from the optical brighteners in the pulp. */
    private const val PULP_COOL = 0xFF6C7A86.toInt()

    // Binding physics -------------------------------------------------------
    /**
     * Spine shadow tint at the crease itself: `0x22` black, fading to fully
     * transparent by [BINDING_GUTTER_RATIO]. That is the soft, never-black
     * penumbra of a sheet curving into the binding of an open notebook.
     */
    private const val BINDING_SHADOW_EDGE = 0x22000000.toInt()

    /** Spine shadow spans this fraction of the page width. */
    private const val BINDING_GUTTER_RATIO = 0.04f

    /** How far one ruled line's printed density may wander around its nominal alpha. */
    private const val RULE_ALPHA_SWING = 22f

    /** Vertical registration drift of a printed rule, in px. Sub-pixel on purpose. */
    private const val RULE_REGISTRATION_DRIFT = 0.45f

    // Ruled-line registration ----------------------------------------------
    /**
     * The first baseline the renderer writes on sits this far below the top of
     * its line box, expressed in text sizes.
     *
     * `HandwritingRenderer` lays a baseline `ascent` below the box top and every
     * handwriting face here reports `-fontMetrics.ascent ≈ 0.95 · textSize`.
     * Putting the first printed rule exactly on that y is what makes the
     * writing *rest on* the rule instead of floating between two of them.
     */
    private const val ASCENT_RATIO = 0.95f

    /** Reference A4 width; must stay in sync with `HandwritingRenderer`'s page scale. */
    private const val A4_REFERENCE_WIDTH_PX = 1240f

    /** `fontSizeSp` -> page px multiplier; mirror of the renderer's base scale. */
    private const val BASE_TEXT_SCALE = 1.95f

    // Reverse-side ghost bleed-through --------------------------------------
    /** Shadowless cool gray-blue: what ink looks like through 70gsm of pulp. */
    private const val GHOST_INK = 0xFF8FA6C0.toInt()

    /** Blur radius of the ghost pass, in px — ink seen *through* the sheet. */
    private const val GHOST_BLUR = 3.5f

    /** Lowest ghost band alpha (a hint of a mirror image, nothing more). */
    private const val GHOST_MIN_ALPHA = 5

    /** Highest ghost band alpha. */
    private const val GHOST_MAX_ALPHA = 10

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
        val marginX = config.marginPx.coerceAtLeast(0).toFloat()
        val textSizePx = estimateTextSizePx(config)

        // Printed rules get a hair of blur at very low alpha: real ink spreads a
        // fraction of a pixel into the paper, which is exactly the difference
        // between "rule drawn by a graphics API" and "rule printed on paper".
        // BlurMaskFilter is a software-canvas feature; our canvas is always a
        // Bitmap, and any device that refuses it simply gets sharp rules back.
        val ruleSoftener: MaskFilter? = if (config.paperTextureEnabled) {
            runCatching { BlurMaskFilter(0.7f, BlurMaskFilter.Blur.NORMAL) as MaskFilter }
                .getOrNull()
        } else {
            null
        }

        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.alpha = 255

        // --- 1. Substrate -------------------------------------------------
        // Filled first, and only once, so every later pass is ink *in* the
        // sheet rather than a fill that wipes out what is already drawn.
        canvas.drawColor(baseColorOf(config.paperStyle))

        // --- 2. Reverse-side ghost bleed-through --------------------------
        // Drawn straight after the substrate and *under* the printed rules: the
        // ghost is ink on the far side of the sheet, so the front-side rules
        // have to sit on top of it, not the other way round.
        if (config.paperTextureEnabled && config.inkWarpAndBleed &&
            config.paperStyle != PaperStyle.BLANK
        ) {
            drawGhostBleedThrough(canvas, width, height, safeLine, marginX, rng)
        }

        // --- 3. Printed rules, locked to the baseline lattice --------------
        when (config.paperStyle) {
            PaperStyle.BLANK -> drawBlank(canvas, width, height)
            PaperStyle.LINED ->
                drawLined(
                    canvas, width, height, safeLine, marginX, textSizePx, rng, ruleSoftener
                )
            PaperStyle.GRID -> drawGrid(canvas, width, height, safeLine, rng, ruleSoftener)
            PaperStyle.EXAM ->
                drawExam(
                    canvas, width, height, safeLine, marginX, textSizePx,
                    pageIndex, rng, ruleSoftener
                )
            PaperStyle.WARM_CREAM ->
                drawWarmCream(
                    canvas, width, height, safeLine, marginX, textSizePx, rng, ruleSoftener
                )
        }

        if (config.paperTextureEnabled) {
            drawGrain(canvas, width, height, rng)
            // The binding shadow sits *over* the fibre grain: the sheet's own
            // texture is inside the paper, the spine shadow is the shape of the
            // paper blocking the light.
            if (config.paperStyle != PaperStyle.BLANK) {
                drawBindingShadow(canvas, width, height)
            }
            drawVignette(canvas, width, height)
        }
    }

    // ------------------------------------------------------------------
    // Styles
    // ------------------------------------------------------------------

    private fun drawBlank(canvas: Canvas, width: Float, height: Float) {
        // Substrate already filled by [drawPaper]: filling again here would wipe
        // any pass drawn underneath it (the reverse-side ghost lives there).
        // Barely-there warm wash keeps the sheet from reading as flat white.
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFFDF6.toInt()
        paint.alpha = 14
        canvas.drawRect(0f, 0f, width, height * 0.2f, paint)
        paint.alpha = 255
    }

    /**
     * Ruled notebook paper.
     *
     * The rules are not evenly spread over the page: they are locked to an
     * arithmetic lattice that starts at [firstRuleY]. That is the exact y the
     * renderer puts the baseline of its first text line on, and every following
     * baseline is one [lineHeight] lower, so handwriting sits *on* the rules
     * rather than hovering between them — the single biggest difference between
     * "lines drawn behind text" and "a hand writing on ruled paper".
     */
    private fun drawLined(
        canvas: Canvas,
        width: Float,
        height: Float,
        lineHeight: Float,
        marginX: Float,
        textSizePx: Float,
        rng: Random,
        softener: MaskFilter?
    ) {
        val ruleLeft = (marginX - lineHeight * 0.45f).coerceAtLeast(width * 0.018f)
        val ruleRight = width - marginX * 0.55f
        val marginRuleX = (marginX - lineHeight * 0.22f).coerceAtLeast(0f)
        val firstY = firstRuleY(marginX, lineHeight, textSizePx)
        val lastY = height - marginX * 0.55f

        // Horizontal ruled lines, one per text baseline.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1.1f, lineHeight * 0.02f)
        paint.color = RULE_BLUE_GRAY

        var y = firstY
        while (y <= lastY) {
            // Each rule is printed by a different pass of the same machine, so
            // no two neighbours share exactly the same ink density.
            drawPrintedRule(canvas, ruleLeft, y, ruleRight, y, 118, rng, softener)
            y += lineHeight
        }

        // Faint red vertical margin rule, just left of the text column.
        paint.color = RULE_RED_MARGIN
        paint.alpha = 96
        paint.strokeWidth = max(1.4f, lineHeight * 0.028f)
        canvas.drawLine(
            marginRuleX,
            max(0f, firstY - lineHeight * 0.72f),
            marginRuleX,
            height - lineHeight * 0.3f,
            paint
        )

        paint.alpha = 255
        paint.maskFilter = null
        paint.style = Paint.Style.FILL
    }

    private fun drawGrid(
        canvas: Canvas,
        width: Float,
        height: Float,
        lineHeight: Float,
        rng: Random,
        softener: MaskFilter?
    ) {
        // Substrate already filled by [drawPaper]; re-filling here would erase
        // the reverse-side ghost drawn underneath the grid.
        val cell = max(20f, lineHeight * 0.5f)
        val inset = width * 0.05f
        val right = width - inset
        val bottom = height - inset

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1f, cell * 0.018f)

        // Minor grid. Density wanders line by line: a printed grid is never a
        // mathematically uniform raster once the paper has absorbed the ink.
        paint.color = RULE_GRID
        var x = inset
        while (x <= right) {
            drawPrintedRule(canvas, x, inset, x, bottom, 92, rng, null)
            x += cell
        }
        var y = inset
        while (y <= bottom) {
            drawPrintedRule(canvas, inset, y, right, y, 92, rng, null)
            y += cell
        }

        // Every fifth line slightly stronger, like real graph paper.
        paint.strokeWidth = max(1.3f, cell * 0.026f)
        x = inset
        var column = 0
        while (x <= right) {
            if (column % 5 == 0) {
                drawPrintedRule(canvas, x, inset, x, bottom, 150, rng, softener)
            }
            x += cell
            column++
        }
        y = inset
        var row = 0
        while (y <= bottom) {
            if (row % 5 == 0) {
                drawPrintedRule(canvas, inset, y, right, y, 150, rng, softener)
            }
            y += cell
            row++
        }

        paint.alpha = 255
        paint.maskFilter = null
        paint.style = Paint.Style.FILL
    }

    /**
     * Exam answer sheet: printed header plus a ruled answer area.
     *
     * The answer-area rules use the same [firstRuleY] lattice as
     * [drawLined] — the first lattice row that clears the header divider is the
     * first rule — so the answers land on the rules here too, instead of on a
     * separate grid that only looks aligned because nobody measured it.
     */
    private fun drawExam(
        canvas: Canvas,
        width: Float,
        height: Float,
        lineHeight: Float,
        marginX: Float,
        textSizePx: Float,
        pageIndex: Int,
        rng: Random,
        softener: MaskFilter?
    ) {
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
        drawPrintedRule(
            canvas,
            marginX * 0.6f, dividerY,
            width - marginX * 0.6f, dividerY,
            190, rng, softener
        )

        // Clean ruled writing area below the header, on the baseline lattice.
        paint.strokeWidth = max(1f, lineHeight * 0.016f)
        paint.color = RULE_EXAM

        val bodyTop = dividerY + lineHeight * 0.55f
        var y = firstRuleY(marginX, lineHeight, textSizePx)
        while (y < bodyTop) y += lineHeight
        while (y <= height - lineHeight * 0.5f) {
            drawPrintedRule(canvas, marginX, y, width - marginX, y, 105, rng, softener)
            y += lineHeight
        }

        // Left border rule, giving the answer sheet a stitched binding edge.
        paint.strokeWidth = max(1.4f, lineHeight * 0.022f)
        val edgeX = (marginX - lineHeight * 0.62f).coerceAtLeast(width * 0.035f)
        drawPrintedRule(
            canvas,
            edgeX, headerTop * 0.55f,
            edgeX, height - lineHeight * 0.35f,
            150, rng, softener
        )

        paint.alpha = 255
        paint.maskFilter = null
        paint.style = Paint.Style.FILL
    }

    /**
     * Eye-friendly cream paper with a single ruling — same baseline lattice as
     * [drawLined], so the warm paper behaves like the white one under the pen.
     */
    private fun drawWarmCream(
        canvas: Canvas,
        width: Float,
        height: Float,
        lineHeight: Float,
        marginX: Float,
        textSizePx: Float,
        rng: Random,
        softener: MaskFilter?
    ) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1f, lineHeight * 0.018f)
        paint.color = RULE_CREAM

        val ruleLeft = (marginX - lineHeight * 0.45f).coerceAtLeast(width * 0.018f)
        val ruleRight = width - marginX * 0.55f
        val lastY = height - marginX * 0.55f

        var y = firstRuleY(marginX, lineHeight, textSizePx)
        while (y <= lastY) {
            drawPrintedRule(canvas, ruleLeft, y, ruleRight, y, 105, rng, softener)
            y += lineHeight
        }

        paint.alpha = 255
        paint.maskFilter = null
        paint.style = Paint.Style.FILL
    }

    // ------------------------------------------------------------------
    // Reverse-side ghost bleed-through (纸背透字)
    // ------------------------------------------------------------------

    /**
     * Faint mirrored writing showing *through* a thin 70gsm sheet from the
     * reverse side.
     *
     * This is the cue that no renderer ever draws but every real notebook has:
     * when you photograph or scan a page written on cheap paper, the lines on
     * the back appear as ultra-low-contrast, blurred, cool-toned shapes that sit
     * between your own rules. Nobody consciously notices them — but remove them
     * and the page immediately looks like a digital canvas.
     *
     * Two details make it read as physical rather than as a decorative texture:
     *  - **out of phase** — the reverse side is never registered to the front,
     *    so the bands start [lineHeight] * 0.86 down and drift by a few percent
     *    per line rather than locking to the front rules;
     *  - **blurred** — the ink is seen through ~100µm of pulp, so every stroke
     *    goes through [BlurMaskFilter] at [GHOST_BLUR] px. If the platform
     *    refuses the filter the pass degrades to a sharper, still-faint band.
     */
    private fun drawGhostBleedThrough(
        canvas: Canvas,
        width: Float,
        height: Float,
        lineHeight: Float,
        marginX: Float,
        rng: Random
    ) {
        if (width < 16f || height < 16f || lineHeight < 6f) return

        val softener: MaskFilter? = runCatching {
            BlurMaskFilter(GHOST_BLUR, BlurMaskFilter.Blur.NORMAL) as MaskFilter
        }.getOrNull()

        val left = marginX * 0.42f
        val right = width - marginX * 0.35f
        val span = right - left
        if (span <= 8f) return

        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = GHOST_INK
        paint.maskFilter = softener

        var bandY = lineHeight * 0.86f
        while (bandY < height) {
            paint.alpha = GHOST_MIN_ALPHA +
                rng.nextInt(0, GHOST_MAX_ALPHA - GHOST_MIN_ALPHA + 1)

            // Walk right-to-left: the reverse side is mirrored, so its writing
            // runs away from the spine the other way round.
            var x = right
            val clusters = 3 + rng.nextInt(0, 4)
            var cluster = 0
            while (cluster < clusters && x > left + span * 0.06f) {
                val clusterWidth = span * (0.06f + rng.nextFloat() * 0.13f)
                drawGhostCluster(canvas, x, bandY, clusterWidth, lineHeight, rng)
                x -= clusterWidth + span * (0.05f + rng.nextFloat() * 0.22f)
                cluster++
            }

            // No two reverse-side lines are the same distance apart either.
            bandY += lineHeight * (0.92f + rng.nextFloat() * 0.16f)
        }

        paint.maskFilter = null
        paint.alpha = 255
        paint.strokeWidth = 1f
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
        paint.style = Paint.Style.FILL
    }

    /**
     * One cluster of reverse-side strokes: a handful of short, almost straight
     * segments at slightly different heights and tilts, exactly what the back of
     * a line of handwriting looks like once it has bled through.
     */
    private fun drawGhostCluster(
        canvas: Canvas,
        rightX: Float,
        bandY: Float,
        clusterWidth: Float,
        lineHeight: Float,
        rng: Random
    ) {
        val strokes = 2 + rng.nextInt(0, 4)
        val path = Path()
        var segment = 0
        while (segment < strokes) {
            val cx = rightX - clusterWidth * (segment + 0.35f) / (strokes + 0.6f)
            val half = clusterWidth / (strokes + 0.6f) * (0.22f + rng.nextFloat() * 0.30f)
            val cy = bandY + (rng.nextFloat() - 0.5f) * lineHeight * 0.30f
            val tilt = (rng.nextFloat() - 0.5f) * lineHeight * 0.10f

            path.moveTo(cx - half, cy)
            path.quadTo(cx, cy + tilt, cx + half, cy + tilt * 0.35f)
            segment++
        }
        paint.strokeWidth = 1f + rng.nextFloat() * 1.5f
        canvas.drawPath(path, paint)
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

        // A few long laid-paper streaks, then the dense short fibre network.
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

        drawPulpFibers(canvas, width, height, rng)

        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    /**
     * Cellulose fibre network.
     *
     * A sheet of paper is a felted mat of wood fibres, not a solid fill. Up close
     * you see hundreds of short, almost invisible strands lying mostly flat but
     * never perfectly horizontal, half of them warmer (lignin) and half cooler
     * (optical brightener). Each one is drawn at alpha 8-16, so no single fibre
     * is ever identifiable — only the aggregate reads as *touchable paper*.
     */
    private fun drawPulpFibers(canvas: Canvas, width: Float, height: Float, rng: Random) {
        // Density tracks page area so a thumbnail stays clean and an A4 sheet
        // gets the full 180-260 strands.
        val fiberCount = ((width * height) / 8400f).toInt().coerceIn(180, 260)

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.maskFilter = null

        var i = 0
        while (i < fiberCount) {
            val px = rng.nextFloat() * width
            val py = rng.nextFloat() * height
            val length = 12f + rng.nextFloat() * 23f                 // 12..35px
            val tilt = (rng.nextFloat() - 0.5f) * 0.42f              // gentle diagonal
            val warm = rng.nextFloat() < 0.62f

            paint.color = if (warm) PULP_WARM else PULP_COOL
            paint.alpha = 8 + rng.nextInt(0, 9)                      // 8..16
            paint.strokeWidth = 0.8f + rng.nextFloat() * 0.6f        // 0.8..1.4px

            canvas.drawLine(px, py, px + length, py + length * tilt, paint)
            i++
        }

        paint.alpha = 255
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeWidth = 1f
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

    /**
     * Open-notebook binding shadow.
     *
     * A real notebook page is not a flat rectangle: near the spine the sheet
     * curves away from the reader, so it intercepts less light and darkens over
     * the first few percent of the width. A single horizontal gradient running
     * `0x22 -> 0x00` across [BINDING_GUTTER_RATIO] of the page reproduces that
     * penumbra in one draw call; the faint white band just right of the crease
     * is the paper turning back up towards the light, which is what makes the
     * shadow read as *curvature* rather than as a dirty edge.
     */
    private fun drawBindingShadow(canvas: Canvas, width: Float, height: Float) {
        val gutter = width * BINDING_GUTTER_RATIO
        if (gutter <= 0f || height <= 0f) return

        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.maskFilter = null
        paint.alpha = 255

        // Dark into the binding, then out to nothing at the crease's far side.
        paint.shader = LinearGradient(
            0f, 0f, gutter, 0f,
            intArrayOf(BINDING_SHADOW_EDGE, 0x17000000, 0x07000000, Color.TRANSPARENT),
            floatArrayOf(0f, 0.30f, 0.64f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, gutter, height, paint)

        // The sheet flattening back out catches a sliver of light.
        paint.shader = LinearGradient(
            gutter, 0f, gutter * 1.9f, 0f,
            intArrayOf(0x0CFFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(gutter, 0f, gutter * 1.9f, height, paint)

        paint.shader = null
        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    /**
     * One printed rule, with the density and registration imprecision of a real
     * printing plate.
     *
     * Three things wander line by line:
     *  - **ink density** — ±[RULE_ALPHA_SWING] around [baseAlpha]: a printing
     *    roll never lays down the same film twice;
     *  - **stroke weight** — ±10%: a worn plate thickens where the paper has
     *    abraded it;
     *  - **registration** — ±[RULE_REGISTRATION_DRIFT]/2 px, sub-pixel but
     *    enough that no two neighbouring rules are mathematically identical.
     *
     * When [softener] is present the same rule is restamped underneath at a
     * fraction of the alpha through a sub-pixel blur. That faint feather is ink
     * wicking into the fibre, and it is the difference between a rule that was
     * *printed on* the sheet and a rule the API drew on top of it.
     */
    private fun drawPrintedRule(
        canvas: Canvas,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        baseAlpha: Int,
        rng: Random,
        softener: MaskFilter?
    ) {
        val savedStyle = paint.style
        val savedWidth = paint.strokeWidth
        val density = inkDensity(baseAlpha, rng)

        paint.style = Paint.Style.STROKE
        paint.maskFilter = null
        paint.strokeWidth = (savedWidth * (0.90f + rng.nextFloat() * 0.20f)).coerceAtLeast(0.6f)
        paint.alpha = density

        val drift = (rng.nextFloat() - 0.5f) * RULE_REGISTRATION_DRIFT
        canvas.drawLine(startX, startY + drift, endX, endY + drift, paint)

        if (softener != null) {
            paint.maskFilter = softener
            paint.alpha = (density * 0.22f).toInt().coerceIn(6, 72)
            canvas.drawLine(startX, startY + drift, endX, endY + drift, paint)
            paint.maskFilter = null
        }

        paint.alpha = 255
        paint.strokeWidth = savedWidth
        paint.style = savedStyle
    }

    /** Ink density for one printed line: [baseAlpha] ± half of [RULE_ALPHA_SWING]. */
    private fun inkDensity(baseAlpha: Int, rng: Random): Int {
        val swing = (RULE_ALPHA_SWING * (rng.nextFloat() - 0.5f)).toInt()
        return (baseAlpha + swing).coerceIn(18, 255)
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Substrate tint of each paper style, painted once at the start of a page. */
    private fun baseColorOf(style: PaperStyle): Int = when (style) {
        PaperStyle.BLANK -> PAPER_WHITE
        PaperStyle.LINED -> PAPER_WHITE
        PaperStyle.GRID -> PAPER_GRID_BASE
        PaperStyle.EXAM -> PAPER_EXAM
        PaperStyle.WARM_CREAM -> PAPER_CREAM
    }

    /**
     * y of the first ruled line, i.e. the y of the first text baseline.
     *
     * `HandwritingRenderer` starts its layout cursor at
     * `marginPx + 0.08 * lineHeightPx` and drops each baseline `ascent` further,
     * where the handwriting faces report `ascent ≈ ASCENT_RATIO * textSize`.
     * Rebuilding that sum here is what locks printing to handwriting: rule *n*
     * is then exactly under baseline *n*, for every page and every style.
     */
    private fun firstRuleY(marginPx: Float, lineHeightPx: Float, textSizePx: Float): Float =
        marginPx + lineHeightPx * 0.08f + textSizePx * ASCENT_RATIO

    /**
     * Page text size in px for [config].
     *
     * Deliberately identical to `HandwritingRenderer.resolveTextSizePx`: the
     * drawing code owns the real value, and any drift between the two would show
     * up as handwriting floating a few pixels off the rules.
     */
    private fun estimateTextSizePx(config: RenderConfig): Float {
        val pageScale = config.pageWidthPx.coerceAtLeast(64) / A4_REFERENCE_WIDTH_PX
        return (config.fontSizeSp * BASE_TEXT_SCALE * pageScale).coerceIn(18f, 160f)
    }

    private fun resolveWidth(canvas: Canvas, config: RenderConfig): Float {
        val w = canvas.width.toFloat()
        return if (w > 0f) w else config.pageWidthPx.toFloat()
    }

    private fun resolveHeight(canvas: Canvas, config: RenderConfig): Float {
        val h = canvas.height.toFloat()
        return if (h > 0f) h else config.pageHeightPx.toFloat()
    }
}

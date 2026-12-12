package com.mathhandwrite.app.renderer

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.MaskFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import com.mathhandwrite.app.model.AccentType
import com.mathhandwrite.app.model.MathNode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Handwriting-flavoured layout and painting of [MathNode] trees.
 *
 * The engine is deliberately state-free: every measurement and every stroke is
 * derived from the arguments alone, so the box reserved by [measure] is exactly
 * the box painted by [draw]. That property is what lets the line breaker in
 * `HandwritingRenderer` reserve space before anything is rasterized.
 *
 * All metrics are baseline-relative: [MathMetrics.ascent] is the distance above
 * the baseline (positive up), [MathMetrics.descent] the distance below it.
 */
object MathLayoutEngine {

    /** Measurement result for one node, relative to its baseline. */
    data class MathMetrics(val width: Float, val ascent: Float, val descent: Float) {
        val height: Float get() = ascent + descent
    }

    // --- typographic constants -------------------------------------------
    private const val SCRIPT_SCALE = 0.68f
    private const val FRACTION_PART_SCALE = 0.82f
    private const val MATRIX_CELL_SCALE = 0.88f
    private const val LIMIT_SCALE = 0.55f
    private const val ROOT_INDEX_SCALE = 0.50f

    // --- pen-physics constants (all scaled by the jitter intensity) ------

    /** Per-character optical size swing: ±8.5% of the nominal size. */
    private const val SIZE_VARIATION = 0.17f

    /** Per-character rotation swing: ±4.5°. */
    private const val ROTATION_SWING_DEG = 9.0f

    /** Per-character skew swing around the natural forward lean: ±0.065. */
    private const val SKEW_SWING = 0.065f

    /** Per-character baseline bounce: ±10.5% of the nominal size. */
    private const val BASELINE_BOUNCE = 0.21f

    /**
     * Natural forward lean of a right-handed writer, before any per-character
     * swing is added.
     *
     * A right hand pushes the nib away from the body, so upright homework is
     * *always* slanted a little: `-0.065` is a ~3.7° forward lean, faint enough
     * to read as a habit rather than as an italic face. Italic contexts keep
     * the full [ITALIC_LEAN] (~10°), since that is deliberate emphasis.
     */
    private const val UPRIGHT_LEAN = -0.065f

    /** Emphasis (italic) lean, applied unattenuated by the jitter intensity. */
    private const val ITALIC_LEAN = -0.18f

    /**
     * Advance multiplier for a lone CJK ideograph; matches
     * `HandwritingRenderer.CJK_TRACKING_TIGHTEN`.
     *
     * Chinese handwriting is written *inside* the full-width em box, so
     * consecutive characters lean into each other instead of standing a full em
     * apart. Without this the renderer still produces the tell-tale printed
     * grid look even when every glyph comes from a real handwriting face.
     */
    private const val CJK_TRACKING_TIGHTEN = 0.93f

    /** Per-character tracking rhythm, as a fraction of the glyph advance. */
    private const val TRACKING_RHYTHM = 0.07f

    /** Bold is a 4% size bump, never [Paint.isFakeBoldText] (which smears pen fonts). */
    private const val BOLD_SIZE_BUMP = 1.04f

    /** Lateral ghost-stroke offset that reads as a second pen press. */
    private const val BOLD_PRESS_OFFSET_PX = 0.45f

    // --- ink / aspect physics -------------------------------------------

    /**
     * Independent per-glyph **width** swing: ±7.5% of the letterform.
     *
     * Real handwriting never scales a letterform uniformly — a hurried `m` is
     * often wide and short, the next one narrow and tall, because the wrist
     * rotates slightly differently on every stroke. This is the horizontal half
     * of that variation, applied through [Paint.setTextScaleX].
     */
    private const val WIDTH_SCALE_SWING = 0.15f

    /** Independent per-glyph **height** swing: ±5%, the vertical half. */
    private const val HEIGHT_SCALE_SWING = 0.10f

    /** Ink soak into the fibre only becomes visible past this jitter intensity. */
    private const val INK_BLEED_MIN_INTENSITY = 0.25f

    /**
     * Alpha of the halo the ink pushes into the surrounding paper fibre.
     *
     * At 38/255 this is invisible as a shape and only ever reads as the glyph
     * having a *soft edge*, which is precisely how gel ink behaves on uncoated
     * paper. A hard-edged, fully opaque glyph is the single biggest "this was
     * rendered by a computer" tell.
     */
    private const val INK_BLEED_ALPHA = 38

    /**
     * Deterministic fallback: when the platform refuses [BlurMaskFilter], the
     * halo becomes a 0.35px offset low-alpha restamp — same visual role, no
     * blur dependency.
     */
    private const val INK_SOAK_OFFSET = 0.35f

    /** Pen entry/exit overshoot on a hand-drawn rule, in px. */
    private const val STROKE_OVERSHOOT_MIN = 2f
    private const val STROKE_OVERSHOOT_MAX = 4f

    /** Nib-pressure swing on drawn strokes: ±14% of the nominal stroke width. */
    private const val STROKE_PRESSURE_SWING = 0.28f

    /**
     * Soft 0.45px mask for the ink-absorption halo.
     *
     * Built once and reused for every glyph. Construction is wrapped in
     * [runCatching] because a plain-JVM unit-test stub of `android.graphics`
     * throws from the constructor; when that happens this stays `null` and the
     * engine silently falls back to the 0.35px soak pass, so output never depends
     * on whether a real Skia backend is present.
     */
    private val inkBleedFilter: MaskFilter? by lazy {
        runCatching { BlurMaskFilter(0.45f, BlurMaskFilter.Blur.SOLID) as MaskFilter }
            .getOrNull()
    }

    // Paths are allocated per drawing helper rather than shared on the object,
    // so concurrent renders on different threads cannot corrupt each other.

    // =====================================================================
    // Public API
    // =====================================================================

    /**
     * Measures [node] as it would be drawn at [baseTextSizePx].
     *
     * [paint] supplies glyph metrics and is fully restored before returning, so
     * callers may reuse it immediately.
     *
     * @param fallbackTypeface handwritten CJK face used for every character that
     *        `paint` cannot draw itself (Chinese, or any glyph missing from the
     *        Latin face). `null` keeps the pure `paint.typeface` behaviour.
     */
    fun measure(
        node: MathNode,
        baseTextSizePx: Float,
        paint: Paint,
        fallbackTypeface: Typeface? = null
    ): MathMetrics {
        val base = baseTextSizePx.coerceAtLeast(1f)
        val saved = capture(paint)
        return try {
            paint.isAntiAlias = true
            measureNode(node, base, paint, fallbackTypeface)
        } finally {
            restore(paint, saved)
        }
    }

    /**
     * Draws [node] with the left edge of its box at [x] and its baseline at
     * [baselineY].
     *
     * @param jitterIntensity 0 = mechanical, 1 = natural handwriting wobble.
     * @param rng deterministic source for glyph jitter and stroke wobble.
     * @param fallbackTypeface handwritten CJK face used per character, so
     *        Chinese never silently degrades to the printed system font.
     */
    fun draw(
        canvas: Canvas,
        node: MathNode,
        x: Float,
        baselineY: Float,
        baseTextSizePx: Float,
        paint: Paint,
        jitterIntensity: Float,
        rng: Random,
        fallbackTypeface: Typeface? = null
    ) {
        val base = baseTextSizePx.coerceAtLeast(1f)
        val jitter = jitterIntensity.coerceIn(0f, 2f)
        val saved = capture(paint)
        try {
            paint.isAntiAlias = true
            drawNode(canvas, node, x, baselineY, base, paint, jitter, rng, fallbackTypeface)
        } finally {
            restore(paint, saved)
        }
    }

    // =====================================================================
    // Measurement
    // =====================================================================

    private fun measureNode(
        node: MathNode,
        base: Float,
        paint: Paint,
        fallback: Typeface?
    ): MathMetrics = when (node) {
        is MathNode.Row -> {
            var width = 0f
            var ascent = 0f
            var descent = 0f
            for (child in node.children) {
                val m = measureNode(child, base, paint, fallback)
                width += m.width
                ascent = max(ascent, m.ascent)
                descent = max(descent, m.descent)
            }
            MathMetrics(width, ascent, descent)
        }

        is MathNode.Text ->
            measureRun(node.text, base, paint, node.isItalic, node.isBold, fallback)
        is MathNode.Symbol -> measureRun(node.unicode, base, paint, false, false, fallback)
        is MathNode.Space -> MathMetrics(max(0f, node.widthEm) * base, 0f, 0f)
        is MathNode.Fraction -> fractionLayout(node, base, paint, fallback).metrics
        is MathNode.Sqrt -> sqrtLayout(node, base, paint, fallback).metrics
        is MathNode.Script -> scriptLayout(node, base, paint, fallback).metrics
        is MathNode.BigOp -> bigOpLayout(node, base, paint, fallback).metrics
        is MathNode.Delimited -> delimitedLayout(node, base, paint, fallback).metrics
        is MathNode.Matrix -> matrixLayout(node, base, paint, fallback).metrics
        is MathNode.Accent -> accentLayout(node, base, paint, fallback).metrics
    }

    // =====================================================================
    // Drawing
    // =====================================================================

    private fun drawNode(
        canvas: Canvas,
        node: MathNode,
        x: Float,
        baselineY: Float,
        base: Float,
        paint: Paint,
        jitter: Float,
        rng: Random,
        fallback: Typeface?
    ): MathMetrics = when (node) {
        is MathNode.Row -> {
            var cursor = x
            var ascent = 0f
            var descent = 0f
            for (child in node.children) {
                val m = drawNode(canvas, child, cursor, baselineY, base, paint, jitter, rng, fallback)
                cursor += m.width
                ascent = max(ascent, m.ascent)
                descent = max(descent, m.descent)
            }
            MathMetrics(cursor - x, ascent, descent)
        }

        is MathNode.Text -> {
            drawRun(
                canvas, node.text, x, baselineY, base, paint, jitter, rng,
                node.isItalic, node.isBold, fallback
            )
            measureRun(node.text, base, paint, node.isItalic, node.isBold, fallback)
        }

        is MathNode.Symbol -> {
            drawRun(canvas, node.unicode, x, baselineY, base, paint, jitter, rng, false, false, fallback)
            measureRun(node.unicode, base, paint, false, false, fallback)
        }

        is MathNode.Space -> MathMetrics(max(0f, node.widthEm) * base, 0f, 0f)

        is MathNode.Fraction -> {
            val layout = fractionLayout(node, base, paint, fallback)
            val partSize = base * FRACTION_PART_SCALE
            drawNode(
                canvas, node.numerator,
                x + (layout.width - layout.numMetrics.width) / 2f,
                baselineY + layout.numBaseline, partSize, paint, jitter, rng, fallback
            )
            drawNode(
                canvas, node.denominator,
                x + (layout.width - layout.denMetrics.width) / 2f,
                baselineY + layout.denBaseline, partSize, paint, jitter, rng, fallback
            )
            drawFractionBar(canvas, x, baselineY, layout, paint, jitter, rng)
            layout.metrics
        }

        is MathNode.Sqrt -> {
            val layout = sqrtLayout(node, base, paint, fallback)
            node.index?.let { index ->
                drawNode(
                    canvas, index,
                    x + layout.hookWidth * 0.06f,
                    baselineY + layout.indexBaseline,
                    base * ROOT_INDEX_SCALE,
                    paint, jitter, rng, fallback
                )
            }
            drawNode(
                canvas, node.radicand,
                x + layout.hookWidth,
                baselineY + layout.radicandBaseline,
                base, paint, jitter, rng, fallback
            )
            drawRadical(canvas, x, baselineY, layout, base, paint, jitter, rng)
            layout.metrics
        }

        is MathNode.Script -> {
            val layout = scriptLayout(node, base, paint, fallback)
            drawNode(canvas, node.base, x, baselineY, base, paint, jitter, rng, fallback)
            val scriptX = x + layout.baseMetrics.width + base * 0.03f
            node.sup?.let {
                drawNode(
                    canvas, it, scriptX, baselineY + layout.supBaseline,
                    base * SCRIPT_SCALE, paint, jitter, rng, fallback
                )
            }
            node.sub?.let {
                drawNode(
                    canvas, it, scriptX, baselineY + layout.subBaseline,
                    base * SCRIPT_SCALE, paint, jitter, rng, fallback
                )
            }
            layout.metrics
        }

        is MathNode.BigOp -> {
            val layout = bigOpLayout(node, base, paint, fallback)
            val limitSize = if (layout.verticalLimits) base * LIMIT_SCALE else base * SCRIPT_SCALE

            if (layout.verticalLimits) {
                node.upper?.let { upper ->
                    layout.upperBaseline?.let { upBase ->
                        val w = layout.upperMetrics?.width ?: 0f
                        drawNode(
                            canvas, upper,
                            x + (layout.width - w) / 2f,
                            baselineY + upBase, limitSize, paint, jitter, rng, fallback
                        )
                    }
                }
                drawNode(
                    canvas, MathNode.Symbol(node.symbol),
                    x + layout.opOffset, baselineY,
                    layout.opSize, paint, jitter, rng, fallback
                )
                node.lower?.let { lower ->
                    layout.lowerBaseline?.let { lowBase ->
                        val w = layout.lowerMetrics?.width ?: 0f
                        drawNode(
                            canvas, lower,
                            x + (layout.width - w) / 2f,
                            baselineY + lowBase, limitSize, paint, jitter, rng, fallback
                        )
                    }
                }
            } else {
                drawNode(
                    canvas, MathNode.Symbol(node.symbol),
                    x, baselineY,
                    layout.opSize, paint, jitter, rng, fallback
                )
                val limitX = x + layout.opMetrics.width + base * 0.05f
                node.upper?.let { upper ->
                    layout.upperBaseline?.let { upBase ->
                        drawNode(
                            canvas, upper, limitX, baselineY + upBase, limitSize,
                            paint, jitter, rng, fallback
                        )
                    }
                }
                node.lower?.let { lower ->
                    layout.lowerBaseline?.let { lowBase ->
                        drawNode(
                            canvas, lower, limitX, baselineY + lowBase, limitSize,
                            paint, jitter, rng, fallback
                        )
                    }
                }
            }
            layout.metrics
        }

        is MathNode.Delimited -> {
            val layout = delimitedLayout(node, base, paint, fallback)
            drawDelimiter(
                canvas, node.left, x, baselineY + layout.centerY, layout.delimHeight,
                base, paint, jitter, rng
            )
            drawNode(
                canvas, node.content,
                x + layout.leftWidth + layout.padding,
                baselineY, base, paint, jitter, rng, fallback
            )
            drawDelimiter(
                canvas, node.right,
                x + layout.width - layout.rightWidth,
                baselineY + layout.centerY, layout.delimHeight,
                base, paint, jitter, rng
            )
            layout.metrics
        }

        is MathNode.Matrix -> {
            val layout = matrixLayout(node, base, paint, fallback)
            if (layout.rowBaselines.isNotEmpty()) {
                drawDelimiter(
                    canvas, node.leftDelim, x, baselineY + layout.centerY, layout.delimHeight,
                    base, paint, jitter, rng
                )
                for (r in node.rows.indices) {
                    if (r >= layout.rowBaselines.size) continue
                    val rowCells = node.rows[r]
                    val xs = layout.cellX.getOrNull(r) ?: continue
                    for (c in rowCells.indices) {
                        if (c >= xs.size) continue
                        drawNode(
                            canvas, rowCells[c],
                            x + xs[c], baselineY + layout.rowBaselines[r],
                            base * MATRIX_CELL_SCALE,
                            paint, jitter, rng, fallback
                        )
                    }
                }
                drawDelimiter(
                    canvas, node.rightDelim,
                    x + layout.contentRight,
                    baselineY + layout.centerY, layout.delimHeight,
                    base, paint, jitter, rng
                )
            }
            layout.metrics
        }

        is MathNode.Accent -> {
            val layout = accentLayout(node, base, paint, fallback)
            drawNode(canvas, node.content, x, baselineY, base, paint, jitter, rng, fallback)
            drawAccentMark(canvas, node.type, x, baselineY, layout, base, paint, jitter, rng)
            layout.metrics
        }
    }

    // =====================================================================
    // Glyph layer
    // =====================================================================

    /**
     * True for characters that must always be sourced from the handwritten CJK
     * face, even when the Latin face technically carries a (printed-looking)
     * glyph for them.
     */
    private fun isCjkChar(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x2E80..0x2EFF) ||   // CJK Radicals Supplement
            (code in 0x3000..0x303F) ||      // CJK punctuation
            (code in 0x3040..0x30FF) ||      // Kana
            (code in 0x3100..0x312F) ||      // Bopomofo
            (code in 0x3200..0x32FF) ||      // Enclosed CJK
            (code in 0x3400..0x4DBF) ||      // Extension A
            (code in 0x4E00..0x9FFF) ||      // CJK Unified Ideographs
            (code in 0xF900..0xFAFF) ||      // Compatibility Ideographs
            (code in 0xFE30..0xFE4F) ||      // Compatibility forms
            (code in 0xFF00..0xFFEF)         // Full-width forms
    }

    /**
     * True for CJK **ideographs** only (Han characters) — the glyphs whose
     * advance is tightened by [CJK_TRACKING_TIGHTEN]. CJK punctuation, kana,
     * full-width forms and whitespace deliberately return `false` so they keep
     * their full font advance.
     */
    private fun isCjkIdeograph(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x4E00..0x9FFF) ||   // CJK Unified Ideographs
            (code in 0x3400..0x4DBF) ||      // Extension A
            (code in 0xF900..0xFAFF)         // Compatibility Ideographs
    }

    /**
     * Points `paint` at [fallbackTypeface] when [ch] cannot be drawn by the
     * current face.
     *
     * This is what stops Android's implicit fallback from stealing Chinese
     * characters and painting them with the printed Noto Sans CJK face: we
     * swap the typeface *per glyph* and restore it immediately afterwards.
     *
     * @return `true` when the caller must restore the previous typeface.
     */
    private fun switchToFallback(paint: Paint, ch: Char, fallbackTypeface: Typeface?): Boolean {
        if (fallbackTypeface == null) return false
        if (paint.typeface === fallbackTypeface) return false
        if (!isCjkChar(ch) && paint.hasGlyph(ch.toString())) return false
        paint.typeface = fallbackTypeface
        return true
    }

    private fun measureRun(
        text: String,
        size: Float,
        paint: Paint,
        italic: Boolean,
        bold: Boolean,
        fallbackTypeface: Typeface?
    ): MathMetrics {
        if (text.isEmpty()) return MathMetrics(0f, 0f, 0f)
        // Bold is a hair of extra size, never isFakeBoldText: the latter smears
        // thin gel-pen strokes into a fat printed blob.
        val runSize = if (bold) size * BOLD_SIZE_BUMP else size
        paint.textSize = runSize
        paint.textSkewX = if (italic) ITALIC_LEAN else 0f
        // Measurement is always taken at the nominal aspect ratio: the per-glyph
        // width/height swing is a *drawing* effect and must never move a box.
        paint.textScaleX = 1f
        paint.isFakeBoldText = false

        val primaryTypeface = paint.typeface
        var advance = 0f
        var ascent = runSize * 0.62f
        var descent = runSize * 0.20f
        for (i in text.indices) {
            val ch = text[i]
            val switched = switchToFallback(paint, ch, fallbackTypeface)
            try {
                val cell = paint.measureText(text, i, i + 1)
                // Must match drawRun's cursor step exactly, otherwise the painted
                // line drifts out of the box this measurement reserved.
                advance += if (isCjkIdeograph(ch)) cell * CJK_TRACKING_TIGHTEN else cell
                val fm = paint.fontMetrics
                ascent = max(ascent, -fm.ascent)
                descent = max(descent, fm.descent)
            } finally {
                if (switched) paint.typeface = primaryTypeface
            }
        }
        paint.textSkewX = 0f
        return MathMetrics(advance, ascent, descent)
    }

    /**
     * Draws [text] one glyph at a time with natural pen physics:
     *
     *  - optical size swing of ±8.5% ([SIZE_VARIATION]) so no two characters are
     *    stamped from the same mould;
     *  - rotation swing of ±4.5° ([ROTATION_SWING_DEG]);
     *  - a natural right-handed forward lean ([ITALIC_LEAN] `-0.18` italic,
     *    [UPRIGHT_LEAN] `-0.065` upright) plus a per-character skew swing
     *    ([SKEW_SWING]);
     *  - a baseline bounce of ±10.5% of the size ([BASELINE_BOUNCE]);
     *  - a horizontal tracking rhythm of ±3.5% of the advance
     *    ([TRACKING_RHYTHM]);
     *  - **independent** width and height swing ([WIDTH_SCALE_SWING],
     *    [HEIGHT_SCALE_SWING]) — a hand never applies one uniform scale factor,
     *    so a character can be wide and short or narrow and tall;
     *  - a slightly tightened advance for lone CJK ideographs
     *    ([CJK_TRACKING_TIGHTEN]) so Chinese flows like notebook writing;
     *  - an ink-absorption halo past [INK_BLEED_MIN_INTENSITY]: a 0.45px
     *    blurred under-pass at alpha [INK_BLEED_ALPHA], or a 0.35px offset
     *    restamp when no [BlurMaskFilter] is available;
     *  - an ink alpha between 215 and 255.
     *
     * Bold is expressed as a 4% size bump plus a 0.45px pen double-press instead
     * of [Paint.isFakeBoldText], which would destroy thin authentic strokes.
     * Characters the current face cannot draw are switched to
     * [fallbackTypeface] for that single glyph.
     */
    private fun drawRun(
        canvas: Canvas,
        text: String,
        x: Float,
        baselineY: Float,
        size: Float,
        paint: Paint,
        jitter: Float,
        rng: Random,
        italic: Boolean,
        bold: Boolean,
        fallbackTypeface: Typeface?
    ) {
        if (text.isEmpty()) return
        val runSize = if (bold) size * BOLD_SIZE_BUMP else size
        paint.textSize = runSize
        paint.textScaleX = 1f
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.isFakeBoldText = false
        paint.shader = null
        paint.pathEffect = null
        paint.maskFilter = null

        // Advances are taken at the nominal run size so the pen cursor never
        // walks away from the box that measureRun() reserved.
        val widths = FloatArray(text.length)
        paint.getTextWidths(text, widths)

        val primaryTypeface = paint.typeface
        val baseSkew = if (italic) ITALIC_LEAN else UPRIGHT_LEAN * jitter
        // Ink only soaks into the paper once the pen is behaving like a hand;
        // at zero jitter the caller is asking for mechanical output.
        val bleed = if (jitter >= INK_BLEED_MIN_INTENSITY) inkBleedFilter else null
        val soaking = jitter >= INK_BLEED_MIN_INTENSITY
        var cursor = x

        for (i in text.indices) {
            val ch = text[i]
            val advance = widths[i]
            if (advance <= 0f && ch.isWhitespace()) {
                cursor += advance
                continue
            }

            val switched = switchToFallback(paint, ch, fallbackTypeface)

            val charSize = (runSize * (1f + (rng.nextFloat() - 0.5f) * SIZE_VARIATION * jitter))
                .coerceAtLeast(1f)
            paint.textSize = charSize
            paint.textSkewX = baseSkew + (rng.nextFloat() - 0.5f) * SKEW_SWING * jitter

            // Width and height are jittered *independently*: paint.textScaleX
            // stretches the letterform horizontally, the canvas scale below
            // stretches it vertically. A real hand never applies one uniform
            // scale factor to every character it writes.
            val widthScale = (1f + (rng.nextFloat() - 0.5f) * WIDTH_SCALE_SWING * jitter)
                .coerceIn(0.78f, 1.22f)
            val heightScale = (1f + (rng.nextFloat() - 0.5f) * HEIGHT_SCALE_SWING * jitter)
                .coerceIn(0.78f, 1.22f)
            paint.textScaleX = widthScale

            val inkAlpha = 215 + rng.nextInt(0, 41)
            paint.alpha = inkAlpha

            val dx = (rng.nextFloat() - 0.5f) * advance * TRACKING_RHYTHM * jitter
            val dy = (rng.nextFloat() - 0.5f) * runSize * BASELINE_BOUNCE * jitter
            val angle = (rng.nextFloat() - 0.5f) * ROTATION_SWING_DEG * jitter

            val glyph = ch.toString()
            val glyphX = cursor + dx
            val glyphY = baselineY + dy
            val pivotX = glyphX + advance / 2f

            canvas.save()
            if (abs(angle) > 0.01f) canvas.rotate(angle, pivotX, glyphY)
            if (abs(heightScale - 1f) > 0.004f) canvas.scale(1f, heightScale, pivotX, glyphY)

            if (soaking) {
                // Ink sits *inside* the paper fibre before the nib's opaque core
                // lands on top. BlurMaskFilter gives a true feathered edge; if the
                // platform has none, a 0.35px offset restamp does the same job.
                if (bleed != null) {
                    paint.alpha = INK_BLEED_ALPHA
                    paint.maskFilter = bleed
                    canvas.drawText(glyph, glyphX, glyphY, paint)
                    paint.maskFilter = null
                } else {
                    paint.alpha = INK_BLEED_ALPHA
                    canvas.drawText(
                        glyph,
                        glyphX + INK_SOAK_OFFSET,
                        glyphY + INK_SOAK_OFFSET * 0.5f,
                        paint
                    )
                }
                paint.alpha = inkAlpha
            }

            canvas.drawText(glyph, glyphX, glyphY, paint)
            if (bold) {
                // Second press of the pen: a faint 0.45px ghost stroke reads as
                // extra pressure without fattening the letterform.
                paint.alpha = (paint.alpha * 0.55f).toInt().coerceIn(1, 255)
                canvas.drawText(
                    glyph,
                    glyphX + BOLD_PRESS_OFFSET_PX,
                    glyphY + BOLD_PRESS_OFFSET_PX * 0.35f,
                    paint
                )
            }
            canvas.restore()

            if (switched) paint.typeface = primaryTypeface
            // Chinese sits *inside* its em box: pull lone ideographs tighter so
            // a line reads as fast notebook handwriting, not a printed grid.
            cursor += if (isCjkIdeograph(ch)) advance * CJK_TRACKING_TIGHTEN else advance
        }

        paint.alpha = 255
        paint.isFakeBoldText = false
        paint.textSkewX = 0f
        paint.textScaleX = 1f
        paint.maskFilter = null
        paint.textSize = size
    }

    // =====================================================================
    // Fraction
    // =====================================================================

    private class FractionLayout(
        val numMetrics: MathMetrics,
        val denMetrics: MathMetrics,
        val barY: Float,
        val numBaseline: Float,
        val denBaseline: Float,
        val width: Float,
        val metrics: MathMetrics
    )

    private fun fractionLayout(
        node: MathNode.Fraction,
        base: Float,
        paint: Paint,
        fallback: Typeface?
    ): FractionLayout {
        val partSize = base * FRACTION_PART_SCALE
        val numMetrics = measureNode(node.numerator, partSize, paint, fallback)
        val denMetrics = measureNode(node.denominator, partSize, paint, fallback)

        val pad = base * 0.16f
        val contentWidth = max(numMetrics.width, denMetrics.width)
        val width = max(contentWidth + pad * 2f, base * 0.55f)

        val barY = -base * 0.30f
        val gap = base * 0.15f
        val numBaseline = barY - gap - numMetrics.descent
        val denBaseline = barY + gap + denMetrics.ascent

        val ascent = -numBaseline + numMetrics.ascent
        val descent = denBaseline + denMetrics.descent

        return FractionLayout(
            numMetrics = numMetrics,
            denMetrics = denMetrics,
            barY = barY,
            numBaseline = numBaseline,
            denBaseline = denBaseline,
            width = width,
            metrics = MathMetrics(width, max(ascent, base * 0.62f), max(descent, base * 0.34f))
        )
    }

    // Layouts are computed baseline-relative (baseline = 0) so they can be
    // measured once and then translated to any baseline at draw time.
    private fun drawFractionBar(
        canvas: Canvas,
        x: Float,
        baselineY: Float,
        layout: FractionLayout,
        paint: Paint,
        jitter: Float,
        rng: Random
    ) {
        // Pen entry/exit overshoot: the nib lands a little before the visual
        // start of the bar and lifts a little after its end. On a fraction bar
        // that 2..4px of slop is the clearest "drawn by hand" cue there is.
        val overshoot = strokeOvershoot(rng)
        val startX = x - overshoot * 0.55f
        val endX = x + layout.width + overshoot * 0.75f
        val barY = baselineY + layout.barY
        val wobble = (rng.nextFloat() - 0.5f) * 2.2f * jitter
        val midX = (startX + endX) / 2f

        val nominal = max(1.4f, layout.width * 0.012f + 1.1f)
        val pressure = penPressure(rng, jitter)

        beginStroke(paint, nominal * pressure, 236)
        val path = Path()
        path.reset()
        path.moveTo(startX, barY + wobble * 0.4f)
        path.quadTo(midX, barY + wobble, endX, barY - wobble * 0.35f)
        canvas.drawPath(path, paint)

        // The nib digs in through the middle of the stroke: a short, slightly
        // wider and slightly darker re-pass reads as pressure, not as a second
        // line, and it fades naturally into the ends.
        if (jitter > 0.05f) {
            beginStroke(paint, nominal * pressure * 1.30f, 202)
            val swell = Path()
            swell.reset()
            swell.moveTo(startX + (endX - startX) * 0.26f, barY + wobble * 0.26f)
            swell.quadTo(
                midX, barY + wobble * 0.94f,
                startX + (endX - startX) * 0.72f, barY - wobble * 0.16f
            )
            canvas.drawPath(swell, paint)
        }

        paint.alpha = 255
    }

    // =====================================================================
    // Radical
    // =====================================================================

    private class SqrtLayout(
        val radicandMetrics: MathMetrics,
        val indexMetrics: MathMetrics?,
        val indexBaseline: Float,
        val radicandBaseline: Float,
        val hookWidth: Float,
        val barY: Float,
        val width: Float,
        val metrics: MathMetrics
    )

    private fun sqrtLayout(
        node: MathNode.Sqrt,
        base: Float,
        paint: Paint,
        fallback: Typeface?
    ): SqrtLayout {
        val radicandMetrics = measureNode(node.radicand, base, paint, fallback)
        val pad = base * 0.14f
        val hookWidth = base * 0.62f

        val contentTop = -radicandMetrics.ascent
        val barY = contentTop - base * 0.12f

        val indexMetrics = node.index?.let {
            measureNode(it, base * ROOT_INDEX_SCALE, paint, fallback)
        }
        val indexBaseline = contentTop + (indexMetrics?.descent ?: 0f) * 0.15f

        val width = hookWidth + radicandMetrics.width + pad
        val topMost = min(barY, indexBaseline - (indexMetrics?.ascent ?: 0f) + base * 0.02f)
        val ascent = -topMost
        val descent = radicandMetrics.descent + base * 0.10f

        return SqrtLayout(
            radicandMetrics = radicandMetrics,
            indexMetrics = indexMetrics,
            indexBaseline = indexBaseline,
            radicandBaseline = 0f,
            hookWidth = hookWidth,
            barY = barY,
            width = width,
            metrics = MathMetrics(width, max(ascent, base * 0.55f), max(descent, base * 0.22f))
        )
    }

    private fun drawRadical(
        canvas: Canvas,
        x: Float,
        baselineY: Float,
        layout: SqrtLayout,
        base: Float,
        paint: Paint,
        jitter: Float,
        rng: Random
    ) {
        val height = max(layout.radicandMetrics.height, base)
        val strokeWidth = max(1.6f, height * 0.028f)
        val pressure = penPressure(rng, jitter)
        beginStroke(paint, strokeWidth * pressure, 238)

        val barY = baselineY + layout.barY
        val notchBottom = baselineY + layout.radicandMetrics.descent * 0.55f
        val midX = x + layout.hookWidth * 0.42f
        val topX = x + layout.hookWidth
        val wobble = (rng.nextFloat() - 0.5f) * 1.8f * jitter
        // The nib comes down slightly above/before the geometric corner and
        // trails slightly past the far end of the roof.
        val overshoot = strokeOvershoot(rng)
        val endX = x + layout.width + overshoot * 0.30f

        val leadX = x + layout.hookWidth * 0.06f
        val leadY = barY + height * 0.52f

        val path = Path()
        path.reset()
        // Lead-in stroke, the V notch, then the roof bar.
        path.moveTo(leadX - overshoot * 0.40f, leadY - overshoot * 0.30f)
        path.lineTo(midX, notchBottom + wobble)
        path.lineTo(topX - layout.hookWidth * 0.10f, barY - wobble * 0.5f)
        path.lineTo(endX - base * 0.10f, barY)
        canvas.drawPath(path, paint)

        // The descending notch is where the nib bears down hardest: a short
        // thicker re-pass along that leg reads as pressure build-up.
        if (jitter > 0.05f) {
            beginStroke(paint, strokeWidth * pressure * 1.32f, 214)
            val press = Path()
            press.reset()
            press.moveTo(leadX + (midX - leadX) * 0.42f, leadY + (notchBottom - leadY) * 0.32f)
            press.lineTo(midX, notchBottom + wobble)
            canvas.drawPath(press, paint)
        }

        // Small overshoot tick at the roof end, as a pen would leave behind. The
        // nib is already lifting, so this stroke is a touch lighter and thinner.
        beginStroke(paint, strokeWidth * pressure * 0.92f, 232)
        path.reset()
        path.moveTo(endX - base * 0.10f, barY)
        path.lineTo(endX, barY + height * 0.02f)
        canvas.drawPath(path, paint)

        paint.alpha = 255
    }

    // =====================================================================
    // Script
    // =====================================================================

    private class ScriptLayout(
        val baseMetrics: MathMetrics,
        val supBaseline: Float,
        val subBaseline: Float,
        val metrics: MathMetrics
    )

    private fun scriptLayout(
        node: MathNode.Script,
        base: Float,
        paint: Paint,
        fallback: Typeface?
    ): ScriptLayout {
        val baseMetrics = measureNode(node.base, base, paint, fallback)
        val scriptSize = base * SCRIPT_SCALE

        val supBaseline = -base * 0.44f
        val subBaseline = base * 0.14f

        val supMetrics = node.sup?.let { measureNode(it, scriptSize, paint, fallback) }
        val subMetrics = node.sub?.let { measureNode(it, scriptSize, paint, fallback) }

        val scriptWidth = max(supMetrics?.width ?: 0f, subMetrics?.width ?: 0f)
        val width = baseMetrics.width + if (scriptWidth > 0f) scriptWidth + base * 0.03f else 0f

        var ascent = baseMetrics.ascent
        var descent = baseMetrics.descent
        if (supMetrics != null) ascent = max(ascent, -supBaseline + supMetrics.ascent)
        if (subMetrics != null) descent = max(descent, subBaseline + subMetrics.descent)

        // Scripts stay visually tucked: never inherit the base's full reach.
        ascent = max(ascent, base * 0.68f)
        descent = max(descent, base * 0.24f)

        return ScriptLayout(
            baseMetrics = baseMetrics,
            supBaseline = supBaseline,
            subBaseline = subBaseline,
            metrics = MathMetrics(width, ascent, descent)
        )
    }

    // =====================================================================
    // Big operators
    // =====================================================================

    private class BigOpLayout(
        val opSize: Float,
        val opMetrics: MathMetrics,
        val opOffset: Float,
        val upperMetrics: MathMetrics?,
        val lowerMetrics: MathMetrics?,
        val upperBaseline: Float?,
        val lowerBaseline: Float?,
        val verticalLimits: Boolean,
        val width: Float,
        val metrics: MathMetrics
    )

    private fun bigOpLayout(
        node: MathNode.BigOp,
        base: Float,
        paint: Paint,
        fallback: Typeface?
    ): BigOpLayout {
        val symbol = node.symbol
        val isIntegral = symbol.contains('∫')
        val isWord = symbol.equals("lim", ignoreCase = true) ||
            symbol.equals("max", ignoreCase = true) ||
            symbol.equals("min", ignoreCase = true)

        val opSize = when {
            isIntegral -> base * 1.85f
            isWord -> base
            else -> base * 1.62f
        }

        val opMetrics = measureRun(symbol, opSize, paint, false, false, fallback)
        val limitSize = base * if (isIntegral) SCRIPT_SCALE else LIMIT_SCALE
        val upperMetrics = node.upper?.let { measureNode(it, limitSize, paint, fallback) }
        val lowerMetrics = node.lower?.let { measureNode(it, limitSize, paint, fallback) }

        if (isIntegral) {
            // Limits ride to the right of the sign, classical notation style.
            val limitWidth = max(upperMetrics?.width ?: 0f, lowerMetrics?.width ?: 0f)
            val width = opMetrics.width + if (limitWidth > 0f) limitWidth + base * 0.05f else 0f
            val upperBaseline = if (upperMetrics != null) -base * 0.62f else null
            val lowerBaseline = if (lowerMetrics != null) base * 0.20f else null

            var ascent = opMetrics.ascent
            var descent = opMetrics.descent
            if (upperMetrics != null && upperBaseline != null) {
                ascent = max(ascent, -upperBaseline + upperMetrics.ascent)
            }
            if (lowerMetrics != null && lowerBaseline != null) {
                descent = max(descent, lowerBaseline + lowerMetrics.descent)
            }

            return BigOpLayout(
                opSize = opSize,
                opMetrics = opMetrics,
                opOffset = 0f,
                upperMetrics = upperMetrics,
                lowerMetrics = lowerMetrics,
                upperBaseline = upperBaseline,
                lowerBaseline = lowerBaseline,
                verticalLimits = false,
                width = width,
                metrics = MathMetrics(width, ascent, descent)
            )
        }

        // Limits stacked above and below, each centred on the operator.
        val width = max(opMetrics.width, max(upperMetrics?.width ?: 0f, lowerMetrics?.width ?: 0f))
        val upperBaseline = upperMetrics?.let { -opMetrics.ascent - base * 0.16f - it.descent }
        val lowerBaseline = lowerMetrics?.let { opMetrics.descent + base * 0.12f + it.ascent }

        var ascent = opMetrics.ascent
        var descent = opMetrics.descent
        if (upperMetrics != null && upperBaseline != null) {
            ascent = max(ascent, -upperBaseline + upperMetrics.ascent)
        }
        if (lowerMetrics != null && lowerBaseline != null) {
            descent = max(descent, lowerBaseline + lowerMetrics.descent)
        }

        return BigOpLayout(
            opSize = opSize,
            opMetrics = opMetrics,
            opOffset = (width - opMetrics.width) / 2f,
            upperMetrics = upperMetrics,
            lowerMetrics = lowerMetrics,
            upperBaseline = upperBaseline,
            lowerBaseline = lowerBaseline,
            verticalLimits = true,
            width = width,
            metrics = MathMetrics(width, max(ascent, base * 0.8f), max(descent, base * 0.3f))
        )
    }

    // =====================================================================
    // Delimited
    // =====================================================================

    private class DelimitedLayout(
        val contentMetrics: MathMetrics,
        val leftWidth: Float,
        val rightWidth: Float,
        val padding: Float,
        val delimHeight: Float,
        val centerY: Float,
        val width: Float,
        val metrics: MathMetrics
    )

    private fun delimitedLayout(
        node: MathNode.Delimited,
        base: Float,
        paint: Paint,
        fallback: Typeface?
    ): DelimitedLayout {
        val contentMetrics = measureNode(node.content, base, paint, fallback)
        val delimHeight = max(base * 1.2f, contentMetrics.height * 1.10f)
        val leftWidth = delimiterWidth(node.left, delimHeight, base)
        val rightWidth = delimiterWidth(node.right, delimHeight, base)
        val padding = if (leftWidth > 0f || rightWidth > 0f) base * 0.06f else 0f

        val width = leftWidth + padding + contentMetrics.width + padding + rightWidth
        val centerY = (contentMetrics.descent - contentMetrics.ascent) / 2f

        val delimTop = centerY - delimHeight / 2f
        val delimBottom = centerY + delimHeight / 2f
        val ascent = max(contentMetrics.ascent, -delimTop)
        val descent = max(contentMetrics.descent, delimBottom)

        return DelimitedLayout(
            contentMetrics = contentMetrics,
            leftWidth = leftWidth,
            rightWidth = rightWidth,
            padding = padding,
            delimHeight = delimHeight,
            centerY = centerY,
            width = width,
            metrics = MathMetrics(width, ascent, descent)
        )
    }

    /** Width a scalable delimiter occupies at [height]. Zero for an empty pair. */
    private fun delimiterWidth(delim: String, height: Float, base: Float): Float {
        return when (delim) {
            "", " " -> 0f
            "(", ")" -> height * 0.30f
            "[", "]" -> height * 0.26f
            "|" -> max(height * 0.14f, base * 0.10f)
            "{", "}" -> height * 0.32f
            "〈", "〉", "<", ">" -> height * 0.30f
            else -> height * 0.26f
        }
    }

    private fun drawDelimiter(
        canvas: Canvas,
        delim: String,
        x: Float,
        centerY: Float,
        height: Float,
        base: Float,
        paint: Paint,
        jitter: Float,
        rng: Random
    ) {
        if (delim.isEmpty() || delim == " ") return
        val width = delimiterWidth(delim, height, base)
        if (width <= 0f) return

        // Pen-entry overshoot: the nib touches down before the bracket's
        // geometric top and lifts after its bottom, so no delimiter is ever a
        // mathematically perfect arc or spine.
        val overshoot = strokeOvershoot(rng)
        val top = centerY - height / 2f - overshoot
        val bottom = centerY + height / 2f + overshoot
        val midY = centerY
        val strokeWidth = max(1.5f, height * 0.030f)
        val pressure = penPressure(rng, jitter)
        val wob = (rng.nextFloat() - 0.5f) * 2.4f * jitter

        beginStroke(paint, strokeWidth * pressure, 240)

        val path = Path()
        when (delim) {
            "(" -> {
                path.reset()
                path.moveTo(x + width, top)
                path.quadTo(x - width * 0.30f, midY + wob, x + width, bottom)
                canvas.drawPath(path, paint)
            }

            ")" -> {
                path.reset()
                path.moveTo(x, top)
                path.quadTo(x + width * 1.30f, midY + wob, x, bottom)
                canvas.drawPath(path, paint)
            }

            "[" -> {
                val spineX = x + width * 0.58f
                path.reset()
                path.moveTo(x + width, top)
                path.lineTo(spineX, top + wob * 0.3f)
                path.lineTo(spineX, bottom)
                path.lineTo(x + width, bottom)
                canvas.drawPath(path, paint)
            }

            "]" -> {
                val spineX = x + width * 0.42f
                path.reset()
                path.moveTo(x, top)
                path.lineTo(spineX, top + wob * 0.3f)
                path.lineTo(spineX, bottom)
                path.lineTo(x, bottom)
                canvas.drawPath(path, paint)
            }

            "|" -> {
                val lineX = x + width / 2f
                path.reset()
                path.moveTo(lineX, top)
                path.lineTo(lineX + wob * 0.25f, bottom)
                canvas.drawPath(path, paint)
            }

            "{" -> {
                val spineX = x + width * 0.34f
                path.reset()
                path.moveTo(x + width, top)
                path.quadTo(spineX, top + height * 0.10f, spineX, midY - height * 0.075f)
                path.quadTo(spineX, midY + wob * 0.2f, x, midY)
                path.quadTo(spineX, midY - wob * 0.2f, spineX, midY + height * 0.075f)
                path.quadTo(spineX, bottom - height * 0.10f, x + width, bottom)
                canvas.drawPath(path, paint)
            }

            "}" -> {
                val spineX = x + width * 0.66f
                path.reset()
                path.moveTo(x, top)
                path.quadTo(spineX, top + height * 0.10f, spineX, midY - height * 0.075f)
                path.quadTo(spineX, midY + wob * 0.2f, x + width, midY)
                path.quadTo(spineX, midY - wob * 0.2f, spineX, midY + height * 0.075f)
                path.quadTo(spineX, bottom - height * 0.10f, x, bottom)
                canvas.drawPath(path, paint)
            }

            else -> {
                // Angle brackets and exotic pairs: two hand-drawn strokes.
                val opener = delim == "<" || delim == "〈"
                val apexX = if (opener) x else x + width
                val backX = if (opener) x + width else x
                path.reset()
                path.moveTo(backX, top)
                path.lineTo(apexX, midY + wob)
                path.lineTo(backX, bottom)
                canvas.drawPath(path, paint)
            }
        }

        // Pressure builds through the middle of the bracket, where the nib sits
        // deepest in the paper. Re-stroking the same path inside a clip band
        // gives every delimiter shape (paren, bracket, brace, bar, angle) the
        // same natural weight profile for the cost of one extra draw.
        if (jitter > 0.05f) {
            canvas.save()
            canvas.clipRect(
                x - width,
                centerY - height * 0.16f,
                x + width * 2f,
                centerY + height * 0.16f
            )
            beginStroke(paint, strokeWidth * pressure * 1.24f, 208)
            canvas.drawPath(path, paint)
            canvas.restore()
        }

        paint.alpha = 255
    }

    // =====================================================================
    // Matrix
    // =====================================================================

    private class MatrixLayout(
        val rowBaselines: FloatArray,
        val cellX: List<FloatArray>,
        val contentRight: Float,
        val delimHeight: Float,
        val centerY: Float,
        val metrics: MathMetrics
    )

    private fun matrixLayout(
        node: MathNode.Matrix,
        base: Float,
        paint: Paint,
        fallback: Typeface?
    ): MatrixLayout {
        val rows = node.rows
        if (rows.isEmpty() || rows.all { it.isEmpty() }) {
            return MatrixLayout(
                rowBaselines = FloatArray(0),
                cellX = emptyList(),
                contentRight = 0f,
                delimHeight = base * 1.2f,
                centerY = 0f,
                metrics = MathMetrics(0f, 0f, 0f)
            )
        }

        val cellSize = base * MATRIX_CELL_SCALE
        val rowCount = rows.size
        val colCount = rows.maxOf { it.size }

        val cellMetrics = Array(rowCount) { r ->
            Array(colCount) { c ->
                val cell = rows[r].getOrNull(c)
                if (cell == null) MathMetrics(0f, 0f, 0f)
                else measureNode(cell, cellSize, paint, fallback)
            }
        }

        val colWidths = FloatArray(colCount)
        for (c in 0 until colCount) {
            var w = 0f
            for (r in 0 until rowCount) w = max(w, cellMetrics[r][c].width)
            colWidths[c] = w
        }

        val rowAscents = FloatArray(rowCount)
        val rowDescents = FloatArray(rowCount)
        for (r in 0 until rowCount) {
            var asc = 0f
            var desc = 0f
            for (c in 0 until colCount) {
                asc = max(asc, cellMetrics[r][c].ascent)
                desc = max(desc, cellMetrics[r][c].descent)
            }
            rowAscents[r] = max(asc, cellSize * 0.62f)
            rowDescents[r] = max(desc, cellSize * 0.20f)
        }

        val colGap = base * 0.55f
        val rowGap = base * 0.28f

        var contentWidth = 0f
        for (c in 0 until colCount) {
            contentWidth += colWidths[c]
            if (c < colCount - 1) contentWidth += colGap
        }

        var contentHeight = 0f
        for (r in 0 until rowCount) {
            contentHeight += rowAscents[r] + rowDescents[r]
            if (r < rowCount - 1) contentHeight += rowGap
        }

        // Vertically centre the whole block on the math axis.
        val axisY = -base * 0.30f
        val contentTop = axisY - contentHeight / 2f

        val rowBaselines = FloatArray(rowCount)
        var cursorY = contentTop
        for (r in 0 until rowCount) {
            val baseline = cursorY + rowAscents[r]
            rowBaselines[r] = baseline
            cursorY = baseline + rowDescents[r] + rowGap
        }

        val delimHeight = contentHeight + base * 0.34f
        val leftWidth = delimiterWidth(node.leftDelim, delimHeight, base)
        val rightWidth = delimiterWidth(node.rightDelim, delimHeight, base)
        val padding = if (leftWidth > 0f || rightWidth > 0f) base * 0.10f else 0f

        val contentLeft = leftWidth + padding
        val cellX = ArrayList<FloatArray>(rowCount)
        for (r in 0 until rowCount) {
            val xs = FloatArray(colCount)
            var cx = contentLeft
            for (c in 0 until colCount) {
                xs[c] = cx + (colWidths[c] - cellMetrics[r][c].width) / 2f
                cx += colWidths[c] + colGap
            }
            cellX.add(xs)
        }

        val width = contentLeft + contentWidth + padding + rightWidth
        val contentBottom = contentTop + contentHeight

        val ascent = max(-contentTop, contentHeight * 0.5f)
        val descent = max(contentBottom, contentHeight * 0.35f)

        return MatrixLayout(
            rowBaselines = rowBaselines,
            cellX = cellX,
            contentRight = width - rightWidth,
            delimHeight = delimHeight,
            centerY = (contentTop + contentBottom) / 2f,
            metrics = MathMetrics(width, ascent, descent)
        )
    }

    // =====================================================================
    // Accents
    // =====================================================================

    private class AccentLayout(
        val contentMetrics: MathMetrics,
        val markY: Float,
        val markHeight: Float,
        val metrics: MathMetrics
    )

    private fun accentLayout(
        node: MathNode.Accent,
        base: Float,
        paint: Paint,
        fallback: Typeface?
    ): AccentLayout {
        val contentMetrics = measureNode(node.content, base, paint, fallback)
        val gap = base * 0.10f
        val markHeight = when (node.type) {
            AccentType.VECTOR -> base * 0.34f
            AccentType.DOT -> base * 0.20f
            AccentType.OVERLINE -> base * 0.16f
            else -> base * 0.26f
        }
        val contentTop = -contentMetrics.ascent
        val markY = contentTop - gap - markHeight * 0.35f

        val width = max(contentMetrics.width, base * 0.30f)
        return AccentLayout(
            contentMetrics = contentMetrics,
            markY = markY,
            markHeight = markHeight,
            metrics = MathMetrics(
                width,
                contentMetrics.ascent + gap + markHeight,
                max(contentMetrics.descent, base * 0.18f)
            )
        )
    }

    private fun drawAccentMark(
        canvas: Canvas,
        type: AccentType,
        x: Float,
        baselineY: Float,
        layout: AccentLayout,
        base: Float,
        paint: Paint,
        jitter: Float,
        rng: Random
    ) {
        val width = layout.contentMetrics.width
        if (width <= 0f) return
        val left = x + (layout.metrics.width - width) / 2f
        val right = left + width
        val y = baselineY + layout.markY
        val wob = (rng.nextFloat() - 0.5f) * 2f * jitter

        beginStroke(paint, max(1.5f, base * 0.052f), 238)

        val path = Path()
        when (type) {
            AccentType.VECTOR -> {
                path.reset()
                path.moveTo(left, y + wob * 0.3f)
                path.lineTo(right, y)
                canvas.drawPath(path, paint)

                val barb = max(base * 0.16f, width * 0.16f)
                path.reset()
                path.moveTo(right - barb, y - barb * 0.72f)
                path.lineTo(right, y)
                path.lineTo(right - barb, y + barb * 0.72f)
                canvas.drawPath(path, paint)
            }

            AccentType.OVERLINE -> {
                val mid = (left + right) / 2f
                path.reset()
                path.moveTo(left, y + wob * 0.4f)
                path.quadTo(mid, y - wob, right, y + wob * 0.2f)
                canvas.drawPath(path, paint)
            }

            AccentType.HAT -> {
                val mid = (left + right) / 2f
                val peakY = y - layout.markHeight * 0.55f
                path.reset()
                path.moveTo(left, y)
                path.lineTo(mid, peakY + wob * 0.4f)
                path.lineTo(right, y)
                canvas.drawPath(path, paint)
            }

            AccentType.DOT -> {
                beginFill(paint, 240)
                canvas.drawCircle(
                    (left + right) / 2f,
                    y - layout.markHeight * 0.20f,
                    max(1.8f, base * 0.075f),
                    paint
                )
            }

            AccentType.TILDE -> {
                val quarter = (right - left) / 4f
                val amplitude = layout.markHeight * 0.45f
                path.reset()
                path.moveTo(left, y + amplitude * 0.55f)
                path.cubicTo(
                    left + quarter, y - amplitude + wob,
                    left + quarter * 2f, y + amplitude - wob,
                    left + quarter * 3f, y - amplitude * 0.75f
                )
                path.lineTo(right, y + amplitude * 0.10f)
                canvas.drawPath(path, paint)
            }
        }

        paint.alpha = 255
    }

    // =====================================================================
    // Paint helpers
    // =====================================================================

    private fun beginStroke(paint: Paint, width: Float, alpha: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = width
        paint.alpha = alpha
        paint.shader = null
        paint.pathEffect = null
        paint.maskFilter = null
        paint.isFakeBoldText = false
        paint.textSkewX = 0f
        paint.textScaleX = 1f
    }

    /**
     * Nib pressure for one hand-drawn stroke.
     *
     * A gel pen on paper is never a constant-width beam: pressure builds as the
     * nib bites and eases as the hand lifts. Returns a multiplier around 1.0 of
     * ±[STROKE_PRESSURE_SWING]/2, scaled by the caller's jitter so a mechanical
     * render still produces mechanically even strokes.
     */
    private fun penPressure(rng: Random, jitter: Float): Float =
        (1f + (rng.nextFloat() - 0.5f) * STROKE_PRESSURE_SWING * jitter)
            .coerceIn(0.62f, 1.50f)

    /** Pen-down/pen-up overshoot for a drawn rule: 2..4px. */
    private fun strokeOvershoot(rng: Random): Float =
        STROKE_OVERSHOOT_MIN + rng.nextFloat() * (STROKE_OVERSHOOT_MAX - STROKE_OVERSHOOT_MIN)

    private fun beginFill(paint: Paint, alpha: Int) {
        paint.style = Paint.Style.FILL
        paint.alpha = alpha
        paint.shader = null
        paint.pathEffect = null
    }

    private class PaintState(
        val textSize: Float,
        val textSkewX: Float,
        /** Horizontal glyph aspect; the per-glyph width jitter mutates it. */
        val textScaleX: Float,
        val textAlign: Paint.Align,
        val style: Paint.Style,
        val strokeWidth: Float,
        val strokeCap: Paint.Cap,
        val strokeJoin: Paint.Join,
        val alpha: Int,
        val fakeBold: Boolean,
        val antialias: Boolean,
        val maskFilter: MaskFilter?,
        val typeface: Typeface?
    )

    private fun capture(paint: Paint): PaintState = PaintState(
        textSize = paint.textSize,
        textSkewX = paint.textSkewX,
        textScaleX = paint.textScaleX,
        textAlign = paint.textAlign,
        style = paint.style,
        strokeWidth = paint.strokeWidth,
        strokeCap = paint.strokeCap,
        strokeJoin = paint.strokeJoin,
        alpha = paint.alpha,
        fakeBold = paint.isFakeBoldText,
        antialias = paint.isAntiAlias,
        // The ink-bleed halo installs a mask filter mid-run; a failed draw must
        // never leave a blur attached to the caller's paint.
        maskFilter = paint.maskFilter,
        // Per-glyph CJK switching mutates the typeface mid-run; remember it so a
        // failure can never leak a fallback face into the caller's paint.
        typeface = paint.typeface
    )

    private fun restore(paint: Paint, state: PaintState) {
        paint.textSize = state.textSize
        paint.textSkewX = state.textSkewX
        paint.textScaleX = state.textScaleX
        paint.textAlign = state.textAlign
        paint.style = state.style
        paint.strokeWidth = state.strokeWidth
        paint.strokeCap = state.strokeCap
        paint.strokeJoin = state.strokeJoin
        paint.alpha = state.alpha
        paint.isFakeBoldText = state.fakeBold
        paint.isAntiAlias = state.antialias
        paint.maskFilter = state.maskFilter
        paint.typeface = state.typeface
    }
}

package com.mathhandwrite.app.renderer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.mathhandwrite.app.model.DocumentBlock
import com.mathhandwrite.app.model.InlineRun
import com.mathhandwrite.app.model.MathNode
import com.mathhandwrite.app.model.RenderConfig
import com.mathhandwrite.app.model.RenderedPage
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Orchestrates a full document render: text measurement, line breaking,
 * pagination, paper painting and glyph drawing.
 *
 * Layout runs in two passes so a line never straddles a page boundary:
 *  1. **Atomize + wrap** — every [InlineRun] becomes a sequence of indivisible
 *     [Atom]s (one CJK glyph, one Latin word, or one whole inline equation),
 *     then greedily packed into [Line]s that fit the content width.
 *  2. **Paginate + draw** — lines are placed top-down; when a line would
 *     overflow the bottom margin a fresh bitmap is allocated and the paper
 *     background for the new page index is painted first.
 *
 * All randomness comes from a single `Random(config.seed)`, so re-rendering the
 * same document with the same config reproduces identical page bitmaps.
 */
class HandwritingRenderer(private val context: Context) {

    private val fontManager = FontManager(context)

    /**
     * Renders [blocks] into one or more ARGB_8888 pages.
     *
     * @return at least one page; each carries its own `pageIndex`, the shared
     *         `totalPages`, and the rasterized [Bitmap].
     */
    fun render(blocks: List<DocumentBlock>, config: RenderConfig): List<RenderedPage> {
        val pageWidth = config.pageWidthPx.coerceAtLeast(64)
        val pageHeight = config.pageHeightPx.coerceAtLeast(64)
        val margin = config.marginPx.coerceAtLeast(0)
        val contentWidth = max(32f, (pageWidth - margin * 2).toFloat())

        val textSizePx = resolveTextSizePx(config)
        val lineHeightPx = max(textSizePx * 1.02f, textSizePx * config.lineSpacingMultiplier)

        val intensity = config.jitterIntensity.coerceIn(0f, 2f)

        // Every hand-wobble amplitude is proportional to the *text size*, not to
        // a hardcoded pixel count. On a 1240px A4 page a 46.8px glyph therefore
        // drifts by ~2.6px, and the same config behaves identically on any
        // screen density — no more invisible 2px jitter on high-DPI phones.
        val driftAmplitude = textSizePx * 0.055f * intensity
        val maxDrift = textSizePx * 0.095f * intensity
        val marginBreath = textSizePx * 0.22f * intensity

        val rng = Random(config.seed)

        // Primary handwritten face + the CJK face that must supply every
        // Chinese glyph (otherwise Android silently paints printed Noto Sans).
        val typefaces = fontManager.getTypefaces(config)
        val cjkFallback: Typeface? = typefaces.cjkFallback

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        paint.typeface = typefaces.primary
        paint.textSize = textSizePx
        paint.color = config.inkColor.argb
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND

        val lines = buildLines(
            blocks, paint, textSizePx, contentWidth, lineHeightPx, cjkFallback,
            underlineHeadings = config.inkWarpAndBleed
        )

        val pageBottom = (pageHeight - margin).toFloat()
        val bitmaps = ArrayList<Bitmap>()
        // Parallel list: lowest inked y per page, consumed by the photo pass.
        val inkBottoms = ArrayList<Float>()

        var pageIndex = 0

        // Paper and ink live in two separate buffers.
        //
        // Drawing glyphs straight onto the paper canvas is exactly what makes a
        // page look like a digital overlay: the strokes are stamped on top with
        // hard vector edges and identical shapes. Keeping ink on its own
        // transparent ARGB layer instead lets InkRealismEngine warp the whole
        // layer as one elastic sheet and then multiply it into the fibres, which
        // is the only way to get "ink absorbed by paper" rather than "text drawn
        // over paper".
        var bitmap = Bitmap.createBitmap(pageWidth, pageHeight, Bitmap.Config.ARGB_8888)
        var canvas = Canvas(bitmap)
        PaperBackgroundDrawer.drawPaper(canvas, config, lineHeightPx, pageIndex, rng)

        var inkBitmap = Bitmap.createBitmap(pageWidth, pageHeight, Bitmap.Config.ARGB_8888)
        var inkCanvas = Canvas(inkBitmap)

        var cursorY = margin + lineHeightPx * 0.08f

        // Lowest y that actually carries ink on the current page. Handed to
        // [PhotoRealismProcessor] so auto-crop can trim dead white space.
        var maxDrawnY = 0f

        // Manual-drift channels: a low-frequency sinusoid plus a slow random
        // walk gives a wandering hand without ever drifting off the page.
        var driftPhase = rng.nextFloat() * TWO_PI
        var driftWalk = 0f
        var marginWalk = 0f

        /**
         * Merges the current ink layer into the current paper sheet and files
         * the finished page away.
         *
         * The ink layer is recycled in a `finally`: it is an intermediate buffer
         * nobody outside this method may hold, and at A4/ARGB_8888 it is ~8.7MB,
         * so letting it survive into the next page would double peak memory for
         * the whole document.
         */
        fun flushPage() {
            val ink = inkBitmap
            try {
                runCatching {
                    InkRealismEngine.compositeInkOntoPaper(bitmap, ink, config, rng)
                }
            } finally {
                if (!ink.isRecycled) ink.recycle()
            }
            bitmaps.add(bitmap)
            inkBottoms.add(maxDrawnY)
        }

        fun newPage() {
            flushPage()
            pageIndex++
            bitmap = Bitmap.createBitmap(pageWidth, pageHeight, Bitmap.Config.ARGB_8888)
            canvas = Canvas(bitmap)
            PaperBackgroundDrawer.drawPaper(canvas, config, lineHeightPx, pageIndex, rng)
            inkBitmap = Bitmap.createBitmap(pageWidth, pageHeight, Bitmap.Config.ARGB_8888)
            inkCanvas = Canvas(inkBitmap)
            cursorY = margin + lineHeightPx * 0.08f
            maxDrawnY = 0f
            driftPhase = rng.nextFloat() * TWO_PI
            driftWalk = 0f
            marginWalk = 0f
        }

        // Advance the drift channels by one line. Amplitudes scale with the text
        // size, so ascenders never collide with the line above at any size.
        fun advanceDrift() {
            driftPhase += 0.55f + rng.nextFloat() * 0.25f
            driftWalk = (driftWalk * 0.72f + (rng.nextFloat() - 0.5f) * maxDrift * 0.55f)
                .coerceIn(-maxDrift * 0.72f, maxDrift * 0.72f)
            marginWalk = (marginWalk * 0.66f + (rng.nextFloat() - 0.5f) * marginBreath * 0.50f)
                .coerceIn(-marginBreath * 0.72f, marginBreath * 0.72f)
        }

        for (line in lines) {
            when (line.kind) {
                LineKind.SPACER -> {
                    val h = line.fixedHeight
                    if (cursorY + h > pageBottom && cursorY > margin + 1f) newPage()
                    cursorY += h
                    advanceDrift()
                }

                LineKind.RULE -> {
                    val h = max(lineHeightPx * 0.85f, line.fixedHeight)
                    if (cursorY + h > pageBottom) newPage()
                    val ruleCenter = cursorY + h / 2f
                    drawRule(
                        canvas = inkCanvas,
                        left = margin + line.indent,
                        right = (pageWidth - margin).toFloat(),
                        y = ruleCenter,
                        paint = paint,
                        jitterIntensity = config.jitterIntensity,
                        rng = rng
                    )
                    cursorY += h
                    if (ruleCenter > maxDrawnY) maxDrawnY = ruleCenter
                    advanceDrift()
                }

                LineKind.CONTENT -> {
                    var baseline = cursorY + line.ascent
                    if (baseline + line.descent > pageBottom) {
                        newPage()
                        baseline = cursorY + line.ascent
                    }

                    // --- line-level baseline drift ---------------------------
                    val wave = sin(driftPhase) * driftAmplitude
                    val drift = (wave + driftWalk).coerceIn(-maxDrift, maxDrift)
                    baseline += drift

                    var drawX = if (line.centered) {
                        margin + (contentWidth - line.width) / 2f
                    } else {
                        margin + line.indent
                    }

                    // --- left-margin breathing ------------------------------
                    if (!line.centered) {
                        val breathe = ((rng.nextFloat() - 0.5f) * marginBreath * 0.9f + marginWalk)
                            .coerceIn(-marginBreath, marginBreath)
                        drawX += breathe
                    }
                    if (drawX < margin) drawX = margin.toFloat()

                    // --- very slight per-line slope --------------------------
                    // A real sheet is never ruled perfectly parallel to the
                    // paper edge: each line leans up or down by up to ±0.45°,
                    // applied progressively from the start of the line.
                    val lineSlope = (rng.nextFloat() - 0.5f) * 2f * LINE_SLOPE_RAD * intensity
                    val lineStartX = drawX

                    // --- wrist-shift clusters -------------------------------
                    // A human hand does not glide across the sheet: it writes
                    // 4-7 characters in one comfortable wrist position, then
                    // shifts a couple of pixels to reset. Each shift leaves a
                    // *tiny* registration error in both axes, and the pen, having
                    // just been re-planted, lays down a hair more ink on the first
                    // 1-2 characters of the new phrase. The offset mean-reverts,
                    // so a long line stays straight while every phrase keeps its
                    // own micro misalignment.
                    var clusterLeft = CLUSTER_MIN + rng.nextInt(0, CLUSTER_SPAN)
                    var wristX = 0f
                    var wristY = 0f
                    var phraseHead = 0
                    var afterPunctuation = false

                    for (atom in line.atoms) {
                        if (clusterLeft <= 0) {
                            clusterLeft = CLUSTER_MIN + rng.nextInt(0, CLUSTER_SPAN)
                            wristX = (
                                wristX * 0.45f +
                                    (rng.nextFloat() - 0.5f) * 2f * textSizePx *
                                    WRIST_X_STEP * intensity
                                )
                                .coerceIn(
                                    -textSizePx * WRIST_X_STEP,
                                    textSizePx * WRIST_X_STEP
                                )
                            wristY = (
                                wristY * 0.45f +
                                    (rng.nextFloat() - 0.5f) * 2f * textSizePx *
                                    WRIST_Y_STEP * intensity
                                )
                                .coerceIn(
                                    -textSizePx * WRIST_Y_STEP,
                                    textSizePx * WRIST_Y_STEP
                                )
                            phraseHead = 1 + rng.nextInt(0, 2)
                        } else if (afterPunctuation) {
                            // Lifting the pen for 。，、 restarts the stroke the
                            // same way a wrist shift does.
                            phraseHead = max(phraseHead, 1)
                        }
                        clusterLeft--

                        // Heaviest on the first character, half of that on the
                        // second, then gone: ink pressure easing out naturally.
                        val inkBoost = when {
                            phraseHead <= 0 -> 0f
                            phraseHead >= 2 -> PHRASE_HEAD_BOOST * intensity
                            else -> PHRASE_HEAD_BOOST * 0.55f * intensity
                        }
                        if (phraseHead > 0) phraseHead--

                        val atomBaseline =
                            baseline + (drawX - lineStartX) * lineSlope + wristY
                        drawAtom(
                            inkCanvas, atom, drawX + wristX, atomBaseline,
                            paint, config, rng, cjkFallback, inkBoost
                        )
                        drawX += atom.width
                        afterPunctuation =
                            atom.text?.lastOrNull()?.let { it in PUNCTUATION } ?: false
                    }

                    // --- hand-drawn heading rule ------------------------------
                    // Real study notes almost never leave a heading floating: the
                    // writer rests the pen and pulls a quick underline, deliberately
                    // a hair short and never level. Only for the two big levels, and
                    // only when the ink-realism pass is on — it belongs to the same
                    // "a hand made this" language as the glyph warp.
                    if (line.headingUnderline && line.width > 4f) {
                        val headingSize = line.atoms.firstOrNull()?.size ?: textSizePx
                        val underlineY = baseline + headingSize * 0.30f
                        drawHeadingUnderline(
                            canvas = inkCanvas,
                            left = lineStartX + line.width * 0.015f,
                            right = lineStartX + line.width * 0.985f,
                            y = underlineY,
                            textSize = headingSize,
                            paint = paint,
                            jitterIntensity = config.jitterIntensity,
                            rng = rng
                        )
                        val underlineBottom = underlineY + headingSize * 0.05f + 2f
                        if (underlineBottom > maxDrawnY) maxDrawnY = underlineBottom
                    }

                    // Ink extent: the baseline plus the descenders, plus a hair
                    // for ink bleed and the jitter spill of a few glyphs.
                    val atomBottom = baseline + line.descent + textSizePx * 0.07f * intensity
                    if (atomBottom > maxDrawnY) maxDrawnY = atomBottom

                    val leading = max(
                        lineHeightPx * 0.06f,
                        lineHeightPx - (line.ascent + line.descent)
                    )
                    // Keep the layout cursor on the ideal baseline; only the ink
                    // moves. Otherwise one drifted line would push the whole
                    // page down and cumulative drift would look wrong.
                    cursorY += line.ascent + line.descent + leading
                    advanceDrift()
                }
            }
        }

        // Final page: same merge + ink-layer recycle as every page break, so the
        // ownership rule ("renderer recycles ink, caller owns pages") holds on
        // every path out of this method.
        flushPage()

        val total = bitmaps.size
        return bitmaps.mapIndexed { index, raw ->
            // Photo-realism pass: crop to ink, lay the sheet on a desk, tilt it,
            // relight it and dust it with sensor grain. Returns `raw` untouched
            // when the config asks for none of that, and never recycles `raw`.
            val finalBitmap = PhotoRealismProcessor.apply(
                raw, inkBottoms.getOrElse(index) { raw.height.toFloat() }, config, rng
            )
            RenderedPage(
                pageIndex = index,
                totalPages = total,
                width = finalBitmap.width,
                height = finalBitmap.height,
                bitmap = finalBitmap
            )
        }
    }

    // =====================================================================
    // Block -> line conversion
    // =====================================================================

    private fun buildLines(
        blocks: List<DocumentBlock>,
        paint: Paint,
        bodySize: Float,
        contentWidth: Float,
        lineHeightPx: Float,
        fallbackTypeface: Typeface?,
        underlineHeadings: Boolean
    ): List<Line> {
        val out = ArrayList<Line>()

        for (block in blocks) {
            when (block) {
                is DocumentBlock.Heading -> {
                    val size = bodySize * headingScale(block.level)
                    val atoms = buildAtoms(
                        block.runs, size, true, paint, contentWidth, fallbackTypeface
                    )
                    if (out.isNotEmpty()) out.add(Line.spacer(lineHeightPx * 0.22f))
                    val headingStart = out.size
                    out.addAll(wrapAtoms(atoms, contentWidth, 0f, 0f))
                    // Level 1 and 2 carry a hand-pulled underline; levels 3+
                    // stay bare, the way a real page of notes is written.
                    if (underlineHeadings &&
                        block.level <= HEADING_UNDERLINE_MAX_LEVEL &&
                        out.size > headingStart
                    ) {
                        out[out.size - 1].headingUnderline = true
                    }
                    out.add(Line.spacer(lineHeightPx * 0.30f))
                }

                is DocumentBlock.Paragraph -> {
                    val atoms = buildAtoms(
                        block.runs, bodySize, false, paint, contentWidth, fallbackTypeface
                    )
                    out.addAll(wrapAtoms(atoms, contentWidth, 0f, 0f))
                }

                is DocumentBlock.BulletItem -> {
                    val prefixAtom = buildPrefixAtom(
                        block.prefix, bodySize, paint, fallbackTypeface
                    )
                    val body = buildAtoms(
                        block.runs, bodySize, false, paint, contentWidth, fallbackTypeface
                    )
                    val hangIndent = if (prefixAtom != null) {
                        prefixAtom.width + bodySize * 0.18f
                    } else {
                        0f
                    }
                    val atoms = ArrayList<Atom>(body.size + 1)
                    if (prefixAtom != null) atoms.add(prefixAtom)
                    atoms.addAll(body)
                    out.addAll(wrapAtoms(atoms, contentWidth, 0f, hangIndent))
                }

                is DocumentBlock.DisplayMath -> {
                    out.add(Line.spacer(lineHeightPx * 0.18f))
                    out.add(
                        buildDisplayMathLine(
                            block.node, bodySize * 1.22f, contentWidth, paint, fallbackTypeface
                        )
                    )
                    out.add(Line.spacer(lineHeightPx * 0.24f))
                }

                DocumentBlock.HorizontalRule -> {
                    out.add(Line.spacer(lineHeightPx * 0.16f))
                    out.add(Line.rule(lineHeightPx * 0.7f))
                    out.add(Line.spacer(lineHeightPx * 0.20f))
                }

                DocumentBlock.BlankLine -> out.add(Line.spacer(lineHeightPx))
            }
        }
        return out
    }

    /** Renders an inline run list into indivisible atoms at [size]. */
    private fun buildAtoms(
        runs: List<InlineRun>,
        size: Float,
        forceBold: Boolean,
        paint: Paint,
        maxWidth: Float,
        fallbackTypeface: Typeface?
    ): List<Atom> {
        val atoms = ArrayList<Atom>()

        for (run in runs) {
            when (run) {
                is InlineRun.TextRun -> {
                    val bold = forceBold || run.bold
                    for (token in tokenize(run.text)) {
                        if (token == NEWLINE) {
                            atoms.add(Atom.forcedBreak(size))
                            continue
                        }
                        atoms.addAll(
                            textAtoms(
                                token, size, bold, run.italic, paint, maxWidth, fallbackTypeface
                            )
                        )
                    }
                }

                is InlineRun.InlineMath -> {
                    val m = MathLayoutEngine.measure(run.node, size, paint, fallbackTypeface)
                    atoms.add(
                        Atom(
                            text = null,
                            node = run.node,
                            size = size,
                            bold = forceBold,
                            italic = false,
                            width = m.width,
                            ascent = max(m.ascent, size * 0.30f),
                            descent = max(m.descent, size * 0.05f)
                        )
                    )
                }
            }
        }
        return atoms
    }

    private fun buildPrefixAtom(
        prefix: String,
        size: Float,
        paint: Paint,
        fallbackTypeface: Typeface?
    ): Atom? {
        if (prefix.isEmpty()) return null
        val m = measureToken(prefix, size, false, false, paint, fallbackTypeface)
        return Atom(
            text = prefix,
            node = null,
            size = size,
            bold = false,
            italic = false,
            width = m.width,
            ascent = m.ascent,
            descent = m.descent
        )
    }

    private fun textAtoms(
        token: String,
        size: Float,
        bold: Boolean,
        italic: Boolean,
        paint: Paint,
        maxWidth: Float,
        fallbackTypeface: Typeface?
    ): List<Atom> {
        val m = measureToken(token, size, bold, italic, paint, fallbackTypeface)
        if (m.width <= maxWidth || token.length <= 1) {
            return listOf(Atom(token, null, size, bold, italic, m.width, m.ascent, m.descent))
        }
        // Over-long Latin token: fall back to per-character atoms so it can wrap.
        val out = ArrayList<Atom>(token.length)
        for (ch in token) {
            val cm = measureToken(
                ch.toString(), size, bold, italic, paint, fallbackTypeface
            )
            out.add(Atom(ch.toString(), null, size, bold, italic, cm.width, cm.ascent, cm.descent))
        }
        return out
    }

    private class TokenMetrics(val width: Float, val ascent: Float, val descent: Float)

    /**
     * Measures [token] the same way [MathLayoutEngine.draw] will paint it.
     *
     * Every character is measured with the typeface that will actually draw it:
     * `typefaces.cjkFallback` for CJK and for any glyph the primary face is
     * missing. That keeps line-breaking widths 100% accurate — measuring a
     * Chinese glyph with an English face yields the wrong advance and produces
     * ragged right edges.
     *
     * A lone CJK *ideograph* is measured at [CJK_TRACKING_TIGHTEN] of its font
     * advance. Chinese handwriting never sits on the font's full-width em box:
     * a student writing quickly lets each character lean into the next, so a
     * real notebook line is visibly tighter than a printed column of
     * full-width blocks. Punctuation, kana and whitespace are exempt — they
     * need their whole advance or sentence rhythm collapses. [MathLayoutEngine]
     * applies the same factor to its own per-glyph cursor, so the reserved line
     * width and the painted glyphs stay in lockstep.
     *
     * Bold is a 4% size bump, never `isFakeBoldText`, which would smear the thin
     * gel-pen strokes the renderer is emulating.
     */
    private fun measureToken(
        token: String,
        size: Float,
        bold: Boolean,
        italic: Boolean,
        paint: Paint,
        fallbackTypeface: Typeface?
    ): TokenMetrics {
        val runSize = if (bold) size * BOLD_SIZE_BUMP else size
        paint.textSize = runSize
        paint.textSkewX = if (italic) -0.18f else 0f
        paint.isFakeBoldText = false

        val primaryTypeface = paint.typeface
        var width = 0f
        var ascent = runSize * 0.60f
        var descent = runSize * 0.18f

        for (i in token.indices) {
            val ch = token[i]
            val switched = fallbackTypeface != null &&
                primaryTypeface !== fallbackTypeface &&
                (isCjk(ch) || !paint.hasGlyph(ch.toString()))
            if (switched) paint.typeface = fallbackTypeface
            try {
                val cell = paint.measureText(token, i, i + 1)
                width += if (isCjkIdeograph(ch)) cell * CJK_TRACKING_TIGHTEN else cell
                val fm = paint.fontMetrics
                ascent = max(ascent, -fm.ascent)
                descent = max(descent, fm.descent)
            } finally {
                if (switched) paint.typeface = primaryTypeface
            }
        }
        paint.textSkewX = 0f
        paint.isFakeBoldText = false

        if (token.all { it.isWhitespace() }) {
            return TokenMetrics(width, 0f, 0f)
        }
        return TokenMetrics(width = width, ascent = ascent, descent = descent)
    }

    /**
     * True for CJK **ideographs** only (Han characters) — the glyphs that get
     * the tightened hand-written advance. CJK punctuation, kana, full-width
     * forms and whitespace deliberately return `false` and keep their font
     * advance.
     */
    private fun isCjkIdeograph(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x4E00..0x9FFF) ||   // CJK Unified Ideographs
            (code in 0x3400..0x4DBF) ||      // Extension A
            (code in 0xF900..0xFAFF)         // Compatibility Ideographs
    }

    /**
     * Splits text into break-safe tokens: CJK glyphs and whitespace each stand
     * alone, Latin runs stay glued into words, `\n` becomes a forced break.
     */
    private fun tokenize(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val tokens = ArrayList<String>()
        val word = StringBuilder()

        fun flushWord() {
            if (word.isNotEmpty()) {
                tokens.add(word.toString())
                word.setLength(0)
            }
        }

        for (ch in text) {
            when {
                ch == '\n' -> {
                    flushWord()
                    tokens.add(NEWLINE)
                }

                ch.isWhitespace() -> {
                    flushWord()
                    tokens.add(ch.toString())
                }

                isCjk(ch) -> {
                    flushWord()
                    tokens.add(ch.toString())
                }

                else -> word.append(ch)
            }
        }
        flushWord()
        return tokens
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x4E00..0x9FFF) ||   // CJK Unified Ideographs
            (code in 0x3400..0x4DBF) ||      // Extension A
            (code in 0xF900..0xFAFF) ||      // Compatibility Ideographs
            (code in 0x3000..0x303F) ||      // CJK punctuation
            (code in 0xFF00..0xFFEF) ||      // Full-width forms
            (code in 0x3040..0x30FF)         // Kana, also glyph-per-glyph
    }

    // =====================================================================
    // Wrapping
    // =====================================================================

    private fun wrapAtoms(
        atoms: List<Atom>,
        maxWidth: Float,
        indentFirst: Float,
        indentRest: Float
    ): List<Line> {
        val lines = ArrayList<Line>()
        var current = ArrayList<Atom>()
        var currentWidth = 0f
        var indent = indentFirst
        var avail = maxWidth - indentFirst

        fun flush() {
            while (current.isNotEmpty()) {
                val last = current.last()
                val t = last.text
                if (t != null && t.isNotEmpty() && t.all { it.isWhitespace() }) {
                    current.removeAt(current.size - 1)
                } else {
                    break
                }
            }
            if (current.isNotEmpty()) {
                var width = 0f
                var ascent = 0f
                var descent = 0f
                for (atom in current) {
                    width += atom.width
                    ascent = max(ascent, atom.ascent)
                    descent = max(descent, atom.descent)
                }
                lines.add(
                    Line(
                        kind = LineKind.CONTENT,
                        atoms = ArrayList(current),
                        width = width,
                        ascent = max(ascent, 1f),
                        descent = max(descent, 1f),
                        indent = indent
                    )
                )
            }
            current = ArrayList()
            currentWidth = 0f
            indent = indentRest
            avail = maxWidth - indentRest
        }

        for (atom in atoms) {
            if (atom.isForcedBreak) {
                flush()
                continue
            }
            // Drop whitespace that would land at the start of a line.
            if (current.isEmpty()) {
                val t = atom.text
                if (t != null && t.isNotEmpty() && t.all { it.isWhitespace() }) continue
            }
            if (current.isNotEmpty() && currentWidth + atom.width > avail) {
                flush()
            }
            current.add(atom)
            currentWidth += atom.width
        }
        flush()
        return lines
    }

    // =====================================================================
    // Display math
    // =====================================================================

    private fun buildDisplayMathLine(
        node: MathNode,
        preferredSize: Float,
        contentWidth: Float,
        paint: Paint,
        fallbackTypeface: Typeface?
    ): Line {
        var size = preferredSize.coerceAtLeast(6f)
        var metrics = MathLayoutEngine.measure(node, size, paint, fallbackTypeface)

        // Auto-shrink so long equations never clip past the content width.
        if (metrics.width > contentWidth && metrics.width > 0f) {
            val scale = (contentWidth / metrics.width) * 0.985f
            size = (size * scale).coerceAtLeast(4f)
            metrics = MathLayoutEngine.measure(node, size, paint, fallbackTypeface)
        }

        val atom = Atom(
            text = null,
            node = node,
            size = size,
            bold = false,
            italic = false,
            width = metrics.width,
            ascent = max(metrics.ascent, 1f),
            descent = max(metrics.descent, 1f)
        )
        return Line(
            kind = LineKind.CONTENT,
            atoms = listOf(atom),
            width = metrics.width,
            ascent = atom.ascent,
            descent = atom.descent,
            indent = 0f,
            centered = true
        )
    }

    // =====================================================================
    // Drawing primitives
    // =====================================================================

    /**
     * Draws one atom at [x] on [baselineY] under a small ink-pressure
     * modulation, so a page reads like gel pen / ballpoint / pencil instead of
     * a flat 100%-opacity glyph dump.
     *
     * Pressure is applied with a *bounded* alpha layer rather than by setting
     * `paint.alpha`, because [MathLayoutEngine.draw] owns the alpha channel for
     * each individual glyph and stroke. A bounded layer multiplies on top of
     * that, and stays cheap because it only covers the atom's own box.
     *
     * @param inkBoost extra ink pressure (0..~255-alpha units) added on top of
     *        the base wander. [render] uses it on the 1-2 characters that start
     *        a new wrist position, where a freshly re-planted pen writes darker.
     */
    private fun drawAtom(
        canvas: Canvas,
        atom: Atom,
        x: Float,
        baselineY: Float,
        paint: Paint,
        config: RenderConfig,
        rng: Random,
        fallbackTypeface: Typeface?,
        inkBoost: Float = 0f
    ) {
        val node = atom.node ?: MathNode.Text(atom.text.orEmpty(), atom.italic, atom.bold)
        val intensity = config.jitterIntensity.coerceIn(0f, 2f)

        // A wander around a comfortable 232, clamped into the human band, plus
        // whatever extra pressure the wrist-shift cluster contributes at the
        // start of a phrase.
        val pressure = 232f +
            (rng.nextFloat() - 0.5f) * 2f * PRESSURE_ALPHA_RANGE * intensity +
            inkBoost
        val alpha = pressure.toInt().coerceIn(210, 255)

        if (alpha >= 252 || atom.width <= 0f) {
            // Full pressure: no layer, no cost.
            MathLayoutEngine.draw(
                canvas, node, x, baselineY, atom.size, paint, intensity, rng, fallbackTypeface
            )
            return
        }

        val spill = atom.size * 0.35f + 6f
        val bounds = RectF(
            x - spill,
            baselineY - atom.ascent - spill,
            x + atom.width + spill,
            baselineY + atom.descent + spill
        )
        val layer = canvas.saveLayerAlpha(bounds, alpha)
        try {
            MathLayoutEngine.draw(
                canvas, node, x, baselineY, atom.size, paint, intensity, rng, fallbackTypeface
            )
        } finally {
            canvas.restoreToCount(layer)
        }
    }

    private fun drawRule(
        canvas: Canvas,
        left: Float,
        right: Float,
        y: Float,
        paint: Paint,
        jitterIntensity: Float,
        rng: Random
    ) {
        val savedStyle = paint.style
        val savedStrokeWidth = paint.strokeWidth
        val savedCap = paint.strokeCap
        val savedJoin = paint.strokeJoin
        val savedAlpha = paint.alpha

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = max(1.6f, paint.textSize * 0.042f)
        paint.alpha = 205

        val amplitude = paint.textSize * 0.05f * jitterIntensity.coerceIn(0f, 2f)
        val segments = 10
        val rulePath = Path()

        var prevX = left
        var prevY = y + (rng.nextFloat() - 0.5f) * amplitude
        rulePath.moveTo(prevX, prevY)

        for (i in 1..segments) {
            val t = i / segments.toFloat()
            val x = left + (right - left) * t
            val dy = y + (rng.nextFloat() - 0.5f) * 2f * amplitude
            val midX = (prevX + x) / 2f
            val midY = (prevY + dy) / 2f
            rulePath.quadTo(prevX, prevY, midX, midY)
            prevX = x
            prevY = dy
        }
        rulePath.lineTo(right, prevY)
        canvas.drawPath(rulePath, paint)

        paint.style = savedStyle
        paint.strokeWidth = savedStrokeWidth
        paint.strokeCap = savedCap
        paint.strokeJoin = savedJoin
        paint.alpha = savedAlpha
    }

    /**
     * A hand-pulled underline beneath a heading.
     *
     * [drawRule] draws a structural rule: thick, confident, one clean pass.
     * A person underlining a heading does something different — a thinner
     * stroke, pulled slightly short of the text on both ends, that dips and
     * recovers along its length, and often a second, lighter echo underneath
     * where the pen came back for a second pass. That echo is what sells it: no
     * graphics primitive draws two imperfect overlapping lines.
     */
    private fun drawHeadingUnderline(
        canvas: Canvas,
        left: Float,
        right: Float,
        y: Float,
        textSize: Float,
        paint: Paint,
        jitterIntensity: Float,
        rng: Random
    ) {
        if (right - left < 4f) return

        val savedStyle = paint.style
        val savedStrokeWidth = paint.strokeWidth
        val savedCap = paint.strokeCap
        val savedJoin = paint.strokeJoin
        val savedAlpha = paint.alpha

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = max(1.1f, textSize * 0.026f)

        val intensity = jitterIntensity.coerceIn(0f, 2f)
        val amplitude = textSize * 0.035f * intensity

        val mainPath = Path()
        val segments = 8
        var prevX = left
        var prevY = y + (rng.nextFloat() - 0.5f) * amplitude
        mainPath.moveTo(prevX, prevY)

        var i = 1
        while (i <= segments) {
            val t = i / segments.toFloat()
            val x = left + (right - left) * t
            val dy = y + (rng.nextFloat() - 0.5f) * 2f * amplitude
            val midX = (prevX + x) / 2f
            val midY = (prevY + dy) / 2f
            mainPath.quadTo(prevX, prevY, midX, midY)
            prevX = x
            prevY = dy
            i++
        }
        mainPath.lineTo(right, prevY)

        paint.alpha = 128
        canvas.drawPath(mainPath, paint)

        // Second, lighter pass a hair lower and slightly short on both ends.
        val echoDrop = max(1.2f, textSize * 0.022f)
        val echoLeft = left + (right - left) * 0.06f
        val echoRight = right - (right - left) * 0.04f
        val echo = Path()
        echo.moveTo(echoLeft, y + echoDrop)
        echo.quadTo(
            (echoLeft + echoRight) / 2f,
            y + echoDrop + (rng.nextFloat() - 0.5f) * amplitude * 1.6f,
            echoRight,
            y + echoDrop
        )

        paint.alpha = 62
        canvas.drawPath(echo, paint)

        paint.style = savedStyle
        paint.strokeWidth = savedStrokeWidth
        paint.strokeCap = savedCap
        paint.strokeJoin = savedJoin
        paint.alpha = savedAlpha
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    /**
     * Text size in *page* pixels.
     *
     * Typography is a property of the page, not of the phone screen: a
     * 1240×1754 A4 sheet must always hold roughly 22 Chinese characters per
     * line, like a real notebook or exam answer sheet. Deriving the size from
     * `scaledDensity` made glyphs balloon on high-DPI phones — and because the
     * jitter was a fixed pixel count, it then looked invisible next to the
     * oversized text.
     *
     * At the default `fontSizeSp = 24` on a 1240px page this yields ~46.8px.
     */
    private fun resolveTextSizePx(config: RenderConfig): Float {
        val pageScale = config.pageWidthPx.coerceAtLeast(64) / A4_REFERENCE_WIDTH_PX
        return (config.fontSizeSp * BASE_TEXT_SCALE * pageScale).coerceIn(18f, 160f)
    }

    private fun headingScale(level: Int): Float = when (level.coerceAtLeast(1)) {
        1 -> 1.55f
        2 -> 1.32f
        3 -> 1.15f
        else -> 1.05f
    }

    // =====================================================================
    // Internal layout model
    // =====================================================================

    /** One indivisible piece of a line: a text token or a whole math node. */
    private class Atom(
        val text: String?,
        val node: MathNode?,
        val size: Float,
        val bold: Boolean,
        val italic: Boolean,
        val width: Float,
        val ascent: Float,
        val descent: Float,
        val isForcedBreak: Boolean = false
    ) {
        companion object {
            fun forcedBreak(size: Float) = Atom(
                text = null,
                node = null,
                size = size,
                bold = false,
                italic = false,
                width = 0f,
                ascent = 0f,
                descent = 0f,
                isForcedBreak = true
            )
        }
    }

    private enum class LineKind { CONTENT, RULE, SPACER }

    private class Line(
        val kind: LineKind,
        val atoms: List<Atom> = emptyList(),
        val width: Float = 0f,
        val ascent: Float = 0f,
        val descent: Float = 0f,
        val indent: Float = 0f,
        val centered: Boolean = false,
        val fixedHeight: Float = 0f,
        /**
         * Set on the last line of a level 1-2 heading: the draw pass then pulls
         * a hand-made underline under it.
         */
        var headingUnderline: Boolean = false
    ) {
        companion object {
            fun spacer(height: Float) = Line(LineKind.SPACER, fixedHeight = height)
            fun rule(height: Float) = Line(LineKind.RULE, fixedHeight = height)
        }
    }

    private companion object {
        const val NEWLINE = "\n"

        /** Reference A4 page width in px; all type sizes are derived from it. */
        const val A4_REFERENCE_WIDTH_PX = 1240f

        /** `fontSizeSp` -> page px multiplier giving ~22 CJK chars per line. */
        const val BASE_TEXT_SCALE = 1.95f

        /** Peak per-line slope, in radians: ±0.45° at jitter 1.0. */
        const val LINE_SLOPE_RAD = 0.007854f

        /** Bold is a 4% size bump instead of `isFakeBoldText`. */
        const val BOLD_SIZE_BUMP = 1.04f

        /**
         * Advance multiplier for a lone CJK ideograph: 0.93 shrinks the
         * font's full-width em box by 7%.
         *
         * Real Chinese handwriting is written *inside* the em box, not edge to
         * edge: a student's characters lean into their neighbours, which is
         * what makes a notebook line look connected and fast instead of like a
         * printed grid of isolated blocks. Kept in sync with
         * `MathLayoutEngine`'s own tracking tighten factor so measured width and
         * painted advance never disagree.
         */
        const val CJK_TRACKING_TIGHTEN = 0.93f

        /** Half-range of the per-atom ink alpha swing, around 232. */
        const val PRESSURE_ALPHA_RANGE = 12f

        /** Fewest characters a hand writes before shifting its wrist. */
        const val CLUSTER_MIN = 4

        /** Extra characters folded into [CLUSTER_MIN], giving 4-7 per cluster. */
        const val CLUSTER_SPAN = 4

        /** Wrist micro-step horizontally, as a fraction of the text size (±5%). */
        const val WRIST_X_STEP = 0.05f

        /** Wrist micro-step vertically, as a fraction of the text size (±4.5%). */
        const val WRIST_Y_STEP = 0.045f

        /** Extra ink on the 1-2 characters that open a new stroke, in alpha units. */
        const val PHRASE_HEAD_BOOST = 20f

        /** Characters that make a writer lift the pen and restart the stroke. */
        const val PUNCTUATION = "。，、；：！？.!?,;:…—\"'”’）】》〉"

        /** Deepest heading level that gets the hand-pulled underline. */
        const val HEADING_UNDERLINE_MAX_LEVEL = 2

        /** One full turn, used to advance the baseline drift phase. */
        const val TWO_PI = 6.2831855f
    }
}

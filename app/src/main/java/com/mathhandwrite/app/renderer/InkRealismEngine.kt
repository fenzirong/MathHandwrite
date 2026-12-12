package com.mathhandwrite.app.renderer

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import com.mathhandwrite.app.model.RenderConfig
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Turns a flat "digital overlay" ink layer into ink that physically lives
 * inside the paper.
 *
 * The renderer never draws glyphs straight onto the page: it rasterizes every
 * stroke onto a *transparent* [Bitmap] and hands both layers here. Three passes
 * then run over that ink layer:
 *
 *  1. **Elastic anti-clone glyph mesh warp** — the ink layer is resampled through
 *     a fine `28 x 40` [Canvas.drawBitmapMesh] lattice whose interior vertices
 *     wander by ~2px. At a 1240px page that lattice cell is ~44px, i.e. roughly
 *     one glyph, so *every single occurrence* of the same character — the 4th
 *     `的`, the 9th `x`, every `=` — lands on a different cell and receives a
 *     slightly different local curvature. Identical glyph metrics, which is the
 *     loudest "this is a font" tell, are gone.
 *  2. **Paper-tooth micro-skip** — a couple of thousand sub-pixel `DST_OUT`
 *     dots are punched through the warped layer wherever there is ink, so a
 *     stroke is no longer a solid vector fill: the paper fibre bites holes in
 *     it exactly like real gel pen / ballpoint ink skipping over a tooth.
 *  3. **Physical ink-into-paper compositing** — the result is multiplied into
 *     the paper with the W3C multiply blend ([BlendMode.MULTIPLY] on API 29+),
 *     so ink *absorbs* into the sheet: it darkens naturally where it crosses a
 *     ruled line or a fibre, instead of painting an opaque band over them.
 *
 * **Compositing correctness note.** `PorterDuff.Mode.MULTIPLY` must never be
 * used for this step. Skia's Porter-Duff variant computes
 * `alpha_out = alpha_src * alpha_dst`, so every *transparent* pixel of the ink
 * layer (`alpha_src = 0`) drives the destination to alpha 0 — i.e. it punches
 * the paper background out to transparent/black and the page renders as "背景
 * 无法加载". The W3C multiply formula used by [BlendMode.MULTIPLY]
 * (`Sc*Dc + Sc*(1-Da) + Dc*(1-Sa)`) leaves the destination pixel completely
 * untouched wherever the source is transparent, which is exactly what a
 * background-preserving ink pass needs.
 *
 * Everything is deterministic: the same [RenderConfig.seed] and the same layer
 * contents always produce the same page.
 */
object InkRealismEngine {

    // ------------------------------------------------------------------
    // Mesh warp
    // ------------------------------------------------------------------

    /** Mesh columns. 28 x 40 cells over an A4 page ≈ one cell per glyph. */
    private const val MESH_WIDTH = 28

    /** Mesh rows. */
    private const val MESH_HEIGHT = 40

    /** Peak horizontal vertex displacement at jitter 1.0, in px. */
    private const val WARP_X_PX = 2.4f

    /** Peak vertical vertex displacement at jitter 1.0, in px. */
    private const val WARP_Y_PX = 2.1f

    /** Below this jitter there is nothing worth warping. */
    private const val WARP_MIN_INTENSITY = 0.05f

    /** Share of the local random hash folded into the smooth trig carrier. */
    private const val GRAIN_JITTER_SHARE = 0.30f

    /** Envelope exponent: <1 keeps the warp strong right up to the border. */
    private const val ENVELOPE_POWER = 0.32f

    // ------------------------------------------------------------------
    // Paper-tooth micro-skip
    // ------------------------------------------------------------------

    private const val SKIP_MIN_POINTS = 2200
    private const val SKIP_MAX_POINTS = 3600
    private const val SKIP_MIN_RADIUS = 0.6f
    private const val SKIP_MAX_RADIUS = 1.1f
    private const val SKIP_MIN_ALPHA = 25
    private const val SKIP_MAX_ALPHA = 55

    /** Fraction of skips drawn as a fibre-aligned slit instead of a round dot. */
    private const val SKIP_SLIT_CHANCE = 0.32f

    /** Sub-pixel scatter around the sampled anchor, in px. */
    private const val SKIP_DRIFT_PX = 1.2f

    /** An ink pixel must be at least this opaque to host a skip. */
    private const val ANCHOR_ALPHA_FLOOR = 24

    /** Upper bound on sampled ink anchors, to keep the scratch scan tiny. */
    private const val ANCHOR_CAP = 14000

    /** Never sample the ink mask finer than this stride, in px. */
    private const val ANCHOR_MIN_STRIDE = 4

    /** Nominal A4 page area, used to scale the skip count across page sizes. */
    private const val A4_AREA = 1240f * 1754f

    private const val TAU = 6.2831855f
    private const val PI_F = 3.1415927f

    // ------------------------------------------------------------------
    // Ink-into-paper compositing
    // ------------------------------------------------------------------

    /**
     * Ink alpha used by the API 26–28 fallback composite.
     *
     * Pre-Q there is no W3C [BlendMode], and `PorterDuff.Mode.MULTIPLY` is
     * unusable on a transparent overlay (it computes
     * `alpha_out = alpha_src * alpha_dst`, erasing the paper wherever the ink
     * layer is empty). So the legacy path uses plain `SRC_OVER` at this alpha:
     * the paper is preserved bit-for-bit and the ink merely sits a hair lighter,
     * which reads as sharp gel ink rather than a printed overlay.
     */
    private const val LEGACY_INK_ALPHA = 240

    // ==================================================================
    // Public API
    // ==================================================================

    /**
     * Composites [inkBitmap] into [paperBitmap], in place.
     *
     * Both arguments belong to the caller: they are read, and [paperBitmap] is
     * painted into, but neither is ever recycled here. Every intermediate
     * bitmap this object allocates is recycled before the call returns.
     *
     * When [RenderConfig.inkWarpAndBleed] is off (or
     * [RenderConfig.jitterIntensity] is below [WARP_MIN_INTENSITY]) the ink is
     * laid down cleanly — still through the background-preserving multiply
     * described on [compositeMultiply], because ink absorbing into paper is not
     * optional physics.
     */
    fun compositeInkOntoPaper(
        paperBitmap: Bitmap,
        inkBitmap: Bitmap,
        config: RenderConfig,
        rng: Random
    ) {
        if (paperBitmap.isRecycled || inkBitmap.isRecycled) return
        val width = min(paperBitmap.width, inkBitmap.width)
        val height = min(paperBitmap.height, inkBitmap.height)
        if (width <= 0 || height <= 0) return

        val intensity = config.jitterIntensity.coerceIn(0f, 2f)
        val shouldWarp = config.inkWarpAndBleed && intensity > WARP_MIN_INTENSITY

        if (!shouldWarp) {
            compositeMultiply(paperBitmap, inkBitmap, width, height)
            return
        }

        // --- Step A: mesh warp into a scratch layer ---------------------
        val warped = warpInkMesh(inkBitmap, intensity, config.seed)
        if (warped == null) {
            // Allocation or mesh failure: never lose the page over a texture.
            compositeMultiply(paperBitmap, inkBitmap, width, height)
            return
        }

        try {
            // --- Step B: paper-tooth micro-skip -------------------------
            applyPaperToothMicroSkip(warped, intensity, rng)
            // --- Step C: physical multiply ------------------------------
            compositeMultiply(paperBitmap, warped, width, height)
        } finally {
            // Caller owns paper/ink; this scratch layer is ours alone.
            if (!warped.isRecycled) warped.recycle()
        }
    }

    // ==================================================================
    // Step A — elastic anti-clone glyph mesh warp
    // ==================================================================

    /**
     * Resamples [source] through the perturbed mesh and returns a fresh layer,
     * or `null` when the platform refuses the operation.
     */
    private fun warpInkMesh(source: Bitmap, intensity: Float, seed: Long): Bitmap? {
        val srcWidth = source.width
        val srcHeight = source.height
        if (srcWidth < 8 || srcHeight < 8) return null

        val vertices = buildMeshVertices(srcWidth, srcHeight, intensity, seed)

        val out = runCatching {
            Bitmap.createBitmap(srcWidth, srcHeight, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null

        return runCatching {
            val canvas = Canvas(out)
            val paint = Paint(
                Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG
            )
            canvas.drawBitmapMesh(
                source, MESH_WIDTH, MESH_HEIGHT, vertices, 0, null, 0, paint
            )
            out
        }.getOrElse {
            if (!out.isRecycled) out.recycle()
            null
        }
    }

    /**
     * Builds the `(MESH_WIDTH+1) * (MESH_HEIGHT+1) * 2` vertex array.
     *
     * Displacement is the sum of three ingredients, because a single frequency
     * reads as a visible ripple:
     *  - a **multi-frequency trig carrier** (3.0/4.7/8.3 and 3.4/5.1/9.7 along
     *    u and v) whose phases come from the render seed — smooth, organic,
     *    never repeating across a page;
     *  - a **deterministic per-vertex hash** for the local paper-scale wobble;
     *  - a **sine envelope** that falls to exactly 0 on the mesh border, so the
     *    outer vertices stay pinned to `0..width` / `0..height` and no glyph is
     *    ever clipped or pulled off the page. The border check is explicit too,
     *    so not even a rounding error can move an edge vertex.
     */
    private fun buildMeshVertices(
        width: Int,
        height: Int,
        intensity: Float,
        seed: Long
    ): FloatArray {
        val columns = MESH_WIDTH + 1
        val rows = MESH_HEIGHT + 1
        val vertices = FloatArray(columns * rows * 2)

        val pageWidth = width.toFloat()
        val pageHeight = height.toFloat()

        val phaseA = phaseOf(seed, 0)
        val phaseB = phaseOf(seed, 16)
        val phaseC = phaseOf(seed, 32)

        var index = 0
        for (gy in 0 until rows) {
            val v = gy.toFloat() / MESH_HEIGHT
            for (gx in 0 until columns) {
                val u = gx.toFloat() / MESH_WIDTH
                var px = u * pageWidth
                var py = v * pageHeight

                val onBorder = gx == 0 || gy == 0 || gx == MESH_WIDTH || gy == MESH_HEIGHT
                if (!onBorder) {
                    val envelope = sin(PI_F * u) * sin(PI_F * v)
                    val fade = envelope.coerceIn(0f, 1f).pow(ENVELOPE_POWER)

                    val carrierX = sin(u * PI_F * 3.0f + phaseA) * 0.50f +
                        sin(v * PI_F * 4.7f + phaseB) * 0.32f +
                        sin((u + v) * PI_F * 8.3f + phaseC) * 0.18f
                    val carrierY = sin(v * PI_F * 3.4f + phaseB) * 0.50f +
                        sin(u * PI_F * 5.1f + phaseC) * 0.32f +
                        sin((u - v) * PI_F * 9.7f + phaseA) * 0.18f

                    val localX = hashUnit(gx, gy, seed)
                    val localY = hashUnit(gy, gx, seed xor 0x5DEECE66DL)

                    px += WARP_X_PX * intensity * fade *
                        (carrierX + localX * GRAIN_JITTER_SHARE)
                    py += WARP_Y_PX * intensity * fade *
                        (carrierY + localY * GRAIN_JITTER_SHARE)
                }

                vertices[index++] = px
                vertices[index++] = py
            }
        }
        return vertices
    }

    /** A trig phase in `0..TAU` taken from one 16-bit slice of [seed]. */
    private fun phaseOf(seed: Long, shift: Int): Float {
        val slice = (seed shr shift) and 0xFFFFL
        return slice.toFloat() / 65535f * TAU
    }

    /**
     * Deterministic hash of a mesh coordinate, mapped to `-1..1`.
     *
     * Uses a plain multiply/xor avalanche instead of [Random] so a vertex always
     * gets the same offset no matter how many other values were drawn first —
     * essential when several pages share one generator.
     */
    private fun hashUnit(gx: Int, gy: Int, seed: Long): Float {
        var x = gx.toLong() * 374761393L + gy.toLong() * 668265263L + seed * 2654435761L
        x = (x xor (x shr 13)) * 1274126177L
        x = x xor (x shr 16)
        val unit = (x and 0xFFFFL).toFloat() / 65535f
        return unit * 2f - 1f
    }

    // ==================================================================
    // Step B — paper-tooth micro-skip
    // ==================================================================

    /**
     * Erodes a few thousand sub-pixel holes out of [layer] wherever it carries
     * ink, so strokes read as ink that soaked unevenly into fibre instead of a
     * solid vector fill.
     *
     * The holes are punched with [PorterDuff.Mode.DST_OUT] at alpha 25..55,
     * which removes 10-22% of the ink at that point — dense enough to break up
     * the fill, light enough that the stroke never looks scratched.
     */
    private fun applyPaperToothMicroSkip(layer: Bitmap, intensity: Float, rng: Random) {
        val anchors = collectInkAnchors(layer)
        val anchorCount = anchors.size / 2
        if (anchorCount <= 0) return

        val areaScale = sqrt((layer.width.toFloat() * layer.height) / A4_AREA)
            .coerceIn(0.35f, 1.6f)
        val wanted = (2600f * areaScale * (0.85f + 0.35f * intensity))
            .toInt()
            .coerceIn(SKIP_MIN_POINTS, SKIP_MAX_POINTS)
        val points = min(wanted, anchorCount)
        if (points <= 0) return

        runCatching {
            val canvas = Canvas(layer)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.style = Paint.Style.FILL
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            val slit = RectF()

            var i = 0
            while (i < points) {
                val pick = rng.nextInt(anchorCount) * 2
                val cx = anchors[pick] + (rng.nextFloat() - 0.5f) * 2f * SKIP_DRIFT_PX
                val cy = anchors[pick + 1] + (rng.nextFloat() - 0.5f) * 2f * SKIP_DRIFT_PX
                val radius = SKIP_MIN_RADIUS +
                    rng.nextFloat() * (SKIP_MAX_RADIUS - SKIP_MIN_RADIUS)
                val alpha = SKIP_MIN_ALPHA +
                    rng.nextInt(0, SKIP_MAX_ALPHA - SKIP_MIN_ALPHA + 1)
                paint.color = Color.argb(alpha, 0, 0, 0)

                if (rng.nextFloat() < SKIP_SLIT_CHANCE) {
                    // Paper tooth bites along the fibre: short horizontal slits.
                    slit.set(
                        cx - radius * 1.7f,
                        cy - radius * 0.55f,
                        cx + radius * 1.7f,
                        cy + radius * 0.55f
                    )
                    canvas.drawOval(slit, paint)
                } else {
                    canvas.drawCircle(cx, cy, radius, paint)
                }
                i++
            }
            paint.xfermode = null
            paint.alpha = 255
        }
    }

    /**
     * Coarse scan of [src] collecting `x, y` pairs (two ints per point) where
     * the layer is actually inked.
     *
     * Scanning the full 1240x1754 alpha plane pixel by pixel would cost more
     * than the whole realism pass, so rows are read with a stride chosen from
     * the page area and stepped horizontally by the same stride. The skip pass
     * scatters each dot within ±[SKIP_DRIFT_PX] of its anchor, which hides the
     * lattice completely.
     */
    private fun collectInkAnchors(src: Bitmap): IntArray {
        val width = src.width
        val height = src.height
        if (width <= 0 || height <= 0) return IntArray(0)

        var stride = ANCHOR_MIN_STRIDE
        val naiveCount = (width.toLong() / stride) * (height.toLong() / stride)
        if (naiveCount > ANCHOR_CAP.toLong() * 3L) {
            val fitted = sqrt((width.toDouble() * height) / (ANCHOR_CAP * 3.0)).toInt()
            stride = fitted.coerceAtLeast(ANCHOR_MIN_STRIDE)
        }

        val packed = IntArray(ANCHOR_CAP * 2)
        val rowPixels = IntArray(width)
        var count = 0

        var y = 0
        while (y < height) {
            val read = runCatching { src.getPixels(rowPixels, 0, width, 0, y, width, 1) }
            if (read.isFailure) return IntArray(0)

            var x = 0
            while (x < width) {
                if ((rowPixels[x] ushr 24) >= ANCHOR_ALPHA_FLOOR) {
                    packed[count * 2] = x
                    packed[count * 2 + 1] = y
                    count++
                    if (count >= ANCHOR_CAP) {
                        return packed.copyOf(count * 2)
                    }
                }
                x += stride
            }
            y += stride
        }

        if (count == 0) return IntArray(0)
        return packed.copyOf(count * 2)
    }

    // ==================================================================
    // Step C — physical ink-into-paper multiply
    // ==================================================================

    /**
     * Multiplies [ink] into [paper] over the `width x height` overlap.
     *
     * Where the ink layer is transparent the destination must stay byte-for-byte
     * identical, so the paper keeps its own fibres, ruled lines and vignette;
     * where it is dark the paper is *darkened* rather than covered, so a ruled
     * line still shows through the stroke it crosses.
     *
     * Two completely different APIs are used because the Porter-Duff variant is
     * unusable here:
     *
     *  - **API 29+** — [BlendMode.MULTIPLY], the W3C separable blend:
     *    `Cr = Sc*Dc + Sc*(1-Da) + Dc*(1-Sa)`. A transparent source
     *    (`Sa = 0`) contributes `Dc*1`, i.e. the destination is preserved
     *    exactly. This is the only multiply that is safe for a transparent
     *    overlay.
     *  - **API 26–28** — [BlendMode] does not exist, so the pass degrades to a
     *    plain `SRC_OVER` alpha composite at [LEGACY_INK_ALPHA]. No Porter-Duff
     *    multiply is ever applied: that mode computes
     *    `alpha_out = alpha_src * alpha_dst`, so each transparent ink pixel
     *    (`alpha_src = 0`) would erase the paper to transparent/black — the
     *    exact cause of the "无法加载背景" blank-page failure.
     */
    private fun compositeMultiply(paper: Bitmap, ink: Bitmap, width: Int, height: Int) {
        if (paper.isRecycled || ink.isRecycled) return
        runCatching {
            val canvas = Canvas(paper)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                paint.alpha = 255
                paint.blendMode = BlendMode.MULTIPLY
            } else {
                // No W3C multiply available: standard alpha compositing keeps
                // the paper 100% intact under every transparent ink pixel.
                paint.xfermode = null
                paint.alpha = LEGACY_INK_ALPHA
            }
            try {
                if (ink.width == width && ink.height == height &&
                    paper.width == width && paper.height == height
                ) {
                    canvas.drawBitmap(ink, 0f, 0f, paint)
                } else {
                    val src = Rect(0, 0, width, height)
                    val dst = Rect(0, 0, width, height)
                    canvas.drawBitmap(ink, src, dst, paint)
                }
            } finally {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    paint.blendMode = null
                } else {
                    paint.xfermode = null
                }
                paint.alpha = 255
            }
        }
    }
}

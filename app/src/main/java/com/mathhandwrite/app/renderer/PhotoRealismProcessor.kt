package com.mathhandwrite.app.renderer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.mathhandwrite.app.model.PhotoFilterPreset
import com.mathhandwrite.app.model.RenderConfig
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Post-processes a flat rendered page into something that looks *photographed*
 * with a phone instead of exported from a text editor.
 *
 * The pipeline is deliberately whole-canvas [Canvas] work — matrix warps,
 * gradients, one colour matrix and a few thousand dust-sized dots. Nothing
 * walks individual pixels, so a 1240x1754 sheet stays cheap enough to rasterize
 * on a background thread right before it is shown or uploaded.
 *
 * Order of operations mirrors how a real photo comes out of a camera:
 *  1. optional auto-crop to the real content extent (a tight, deliberate sheet)
 *  2. substrate — the desk the paper is lying on
 *  3. keystone warp — the paper as a foreshortened trapezoid plus a drop shadow
 *  4. light — tungsten lamp / window gradients and a lens vignette
 *  5. sensor — ISO grain, a paper fold, corner wear
 *
 * **Ownership:** [source] is never recycled here. Every temporary bitmap this
 * object allocates is recycled before returning, so the caller keeps full
 * control of its own bitmaps.
 */
object PhotoRealismProcessor {

    // Substrate tints -------------------------------------------------------
    /** Warm matte wood desk used by [PhotoFilterPreset.DESK_PHOTO]. */
    private val DESK_WOOD = 0xFFC9B99F.toInt()
    private val DESK_WOOD_DARK = 0xFFB5A488.toInt()
    private val DESK_WOOD_GRAIN = 0xFF8C7A5E.toInt()

    /** Cool matte desk used by [PhotoFilterPreset.NATURAL_DAYLIGHT]. */
    private val DESK_COOL = 0xFFD6D9DE.toInt()
    private val DESK_COOL_DARK = 0xFFC0C5CD.toInt()

    /** Neutral light grey used by [PhotoFilterPreset.NONE] / [PhotoFilterPreset.SCAN_ENHANCED]. */
    private val DESK_NEUTRAL = 0xFFE6E8EC.toInt()
    private val DESK_NEUTRAL_DARK = 0xFFD3D6DB.toInt()

    private val PAGE_CONFIG = Bitmap.Config.ARGB_8888

    // =====================================================================
    // Public API
    // =====================================================================

    /**
     * Applies [config]'s photo-realism settings to [source].
     *
     * @param source flat page bitmap as produced by the renderer. Never
     *        recycled; the returned bitmap may be [source] itself.
     * @param contentBottomPx lowest y that actually carries ink. Only read when
     *        [RenderConfig.autoCropToContent] is on.
     * @param config active render configuration.
     * @param rng deterministic randomness: the same config renders the same photo.
     * @return either [source] untouched (no filter, no tilt, no crop) or a new
     *         bitmap that the caller owns.
     */
    fun apply(
        source: Bitmap,
        contentBottomPx: Float,
        config: RenderConfig,
        rng: Random
    ): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return source

        val tilted = abs(config.perspectiveTilt) >= 0.01f
        val filtered = config.photoFilterPreset != PhotoFilterPreset.NONE

        // Fast path: nothing at all to do — hand the caller its own bitmap back.
        if (!filtered && !tilted && !config.autoCropToContent) return source

        var current: Bitmap = source
        var owned = false // true once `current` is a bitmap this object allocated

        // --- 1. Auto-crop --------------------------------------------------
        if (config.autoCropToContent) {
            val cropped = cropToContent(current, contentBottomPx, config)
            if (cropped !== current) {
                if (owned) current.recycle()
                current = cropped
                owned = true
            }
        }

        // A tight crop alone is already a complete answer.
        if (!filtered && !tilted) return current

        // --- 2. Composite the photo ---------------------------------------
        val composed = composePhoto(current, config, rng)

        // `composed` is always a fresh bitmap, so anything we own is now dead.
        if (owned && composed !== current) current.recycle()
        return composed
    }

    // =====================================================================
    // Auto-crop
    // =====================================================================

    /**
     * Trims the page down to the real content extent, so a two-line answer
     * becomes a small tidy sheet instead of an A4 of blank white.
     *
     * Height is clamped to `[width * 0.45, height]` (or the full height when the
     * page is already shorter than that floor) to keep the result sheet-shaped
     * rather than a letterbox strip.
     */
    private fun cropToContent(source: Bitmap, contentBottomPx: Float, config: RenderConfig): Bitmap {
        val width = source.width
        val height = source.height
        if (height <= 1) return source

        val margin = config.marginPx.coerceAtLeast(0).toFloat()
        val safeBottom = if (contentBottomPx.isFinite()) contentBottomPx else 0f

        val minHeight = (width * 0.45f).toInt().coerceAtMost(height).coerceAtLeast(1)
        val wanted = (safeBottom + margin * 1.1f).toInt()
        val cropHeight = wanted.coerceIn(minHeight, height)

        // Nothing worth cropping: keep the original allocation.
        if (cropHeight >= height) return source

        val cropped = Bitmap.createBitmap(source, 0, 0, width, cropHeight)
        // createBitmap hands back the same instance when the rect covers everything.
        return if (cropped === source) source else cropped
    }

    // =====================================================================
    // Photo composition
    // =====================================================================

    private fun composePhoto(page: Bitmap, config: RenderConfig, rng: Random): Bitmap {
        val preset = config.photoFilterPreset
        val tilt = config.perspectiveTilt.coerceIn(-1f, 1f)
        val lighting = config.shadowLighting.coerceIn(0f, 1f)
        val grain = config.cameraGrain.coerceIn(0f, 1f)

        // A tilted phone photo is framed a little wider than the sheet; a flat
        // scan keeps the paper edge-to-edge.
        val keystone = when {
            abs(tilt) >= 0.01f -> abs(tilt)
            preset == PhotoFilterPreset.DESK_PHOTO -> 0.55f
            else -> 0f
        }

        val padFraction = when (preset) {
            PhotoFilterPreset.DESK_PHOTO -> 0.035f
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.030f
            else -> 0.025f
        } + keystone * 0.022f

        val outWidth = max(1, (page.width * (1f + padFraction * 2f)).toInt())
        val outHeight = max(1, (page.height * (1f + padFraction * 2f)).toInt())

        val output = Bitmap.createBitmap(outWidth, outHeight, PAGE_CONFIG)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

        // --- 2. substrate -------------------------------------------------
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.colorFilter = null
        paint.alpha = 255
        drawSubstrate(canvas, outWidth, outHeight, preset, lighting, rng, paint)

        // --- 3. paper quad ------------------------------------------------
        val padX = outWidth * padFraction
        val padY = outHeight * padFraction
        val paperRect = RectF(padX, padY, outWidth - padX, outHeight - padY)
        val corners = keystoneCorners(paperRect, tilt)

        drawPaperShadow(canvas, corners, paperRect, preset, lighting, keystone, paint)
        drawWarpedPaper(canvas, page, corners, keystone, preset, paint)

        // --- 4. light -----------------------------------------------------
        drawLighting(canvas, outWidth, outHeight, preset, lighting, paint)

        // --- 5. sensor ----------------------------------------------------
        drawSensorGrain(canvas, outWidth, outHeight, preset, grain, rng, paint)
        if (grain > 0.2f && preset == PhotoFilterPreset.DESK_PHOTO) {
            drawPaperCrease(canvas, paperRect, keystone, grain, rng, paint)
        }
        drawCornerWear(canvas, outWidth, outHeight, grain, rng, paint)

        return output
    }

    // =====================================================================
    // Substrate (the desk the sheet is lying on)
    // =====================================================================

    private fun drawSubstrate(
        canvas: Canvas,
        width: Int,
        height: Int,
        preset: PhotoFilterPreset,
        lighting: Float,
        rng: Random,
        paint: Paint
    ) {
        val topColor: Int
        val bottomColor: Int
        when (preset) {
            PhotoFilterPreset.DESK_PHOTO -> {
                topColor = DESK_WOOD
                bottomColor = DESK_WOOD_DARK
            }

            PhotoFilterPreset.NATURAL_DAYLIGHT -> {
                topColor = DESK_COOL
                bottomColor = DESK_COOL_DARK
            }

            else -> {
                topColor = DESK_NEUTRAL
                bottomColor = DESK_NEUTRAL_DARK
            }
        }

        paint.shader = LinearGradient(
            0f, 0f, width.toFloat(), height.toFloat(),
            topColor, bottomColor, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        if (preset == PhotoFilterPreset.DESK_PHOTO) {
            drawWoodGrain(canvas, width, height, lighting, rng, paint)
        } else {
            // A faint directional sheen keeps matte surfaces from reading flat.
            paint.shader = LinearGradient(
                0f, 0f, width.toFloat(), 0f,
                0x18FFFFFF, 0x08000000, Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
        }
    }

    /** Long horizontal grain streaks plus a few darker late-wood lines. */
    private fun drawWoodGrain(
        canvas: Canvas,
        width: Int,
        height: Int,
        lighting: Float,
        rng: Random,
        paint: Paint
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val lines = (h / 9f).toInt().coerceIn(48, 220)

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = null

        for (i in 0 until lines) {
            val y = rng.nextFloat() * h
            val dark = rng.nextFloat() < 0.42f
            paint.color = if (dark) DESK_WOOD_GRAIN else 0xFFF1E7D6.toInt()
            paint.alpha = if (dark) {
                (10f + rng.nextFloat() * 16f + lighting * 6f).toInt().coerceIn(0, 255)
            } else {
                (8f + rng.nextFloat() * 14f).toInt().coerceIn(0, 255)
            }
            paint.strokeWidth = 0.6f + rng.nextFloat() * 2.2f

            val startX = -w * 0.05f + rng.nextFloat() * w * 0.2f
            val endX = w * (1.02f - rng.nextFloat() * 0.25f)
            val wobble = (rng.nextFloat() - 0.5f) * h * 0.012f

            val path = Path()
            path.moveTo(startX, y)
            path.cubicTo(
                startX + (endX - startX) * 0.33f, y + wobble,
                startX + (endX - startX) * 0.66f, y - wobble,
                endX, y + wobble * 0.4f
            )
            canvas.drawPath(path, paint)
        }

        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    // =====================================================================
    // Keystone geometry + drop shadow
    // =====================================================================

    /**
     * Four corners of the paper as `x0,y0, x1,y1, x2,y2, x3,y3`, clockwise from
     * top-left: a real keystone trapezoid plus a touch of opposite-edge skew.
     */
    private fun keystoneCorners(rect: RectF, tilt: Float): FloatArray {
        val w = rect.width()
        val h = rect.height()

        // Positive tilt reads as "camera held to the right and low": the far
        // (top) edge falls away and narrows while the near edge grows.
        val topInset = w * 0.115f * tilt
        val bottomInset = -w * 0.115f * tilt
        val topShift = h * 0.030f * tilt
        val skew = h * 0.018f * tilt

        return floatArrayOf(
            rect.left + topInset + skew, rect.top + topShift,
            rect.right - topInset + skew, rect.top + topShift,
            rect.right + bottomInset - skew, rect.bottom,
            rect.left - bottomInset - skew, rect.bottom
        )
    }

    /** Soft, wide, multi-layer shadow so the sheet reads as physically lifted. */
    private fun drawPaperShadow(
        canvas: Canvas,
        corners: FloatArray,
        paperRect: RectF,
        preset: PhotoFilterPreset,
        lighting: Float,
        keystone: Float,
        paint: Paint
    ) {
        val spread = paperRect.width() * 0.028f + keystone * paperRect.width() * 0.030f
        val lift = paperRect.height() * 0.012f + keystone * paperRect.height() * 0.020f

        // A wood desk casts a warmer, denser shadow than a neutral scanner bed.
        val warmth = if (preset == PhotoFilterPreset.DESK_PHOTO) 1.0f else 0.78f
        val baseAlpha = ((58f + lighting * 74f) * warmth).toInt().coerceIn(0, 190)

        val poly = Path()
        poly.moveTo(corners[0], corners[1])
        poly.lineTo(corners[2], corners[3])
        poly.lineTo(corners[4], corners[5])
        poly.lineTo(corners[6], corners[7])
        poly.close()

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.colorFilter = null
        paint.color = Color.BLACK

        // Three growing, fading copies standing in for a blurred penumbra.
        val layers = 3
        for (i in layers downTo 1) {
            val grow = spread * i * 0.55f
            val dx = lift * 0.28f * i
            val dy = lift * 0.34f * i
            paint.alpha = (baseAlpha / (i + 1) * 0.85f).toInt().coerceIn(0, 255)

            canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(
                1f + grow / max(paperRect.width(), 1f),
                1f + grow / max(paperRect.height(), 1f),
                paperRect.centerX(),
                paperRect.centerY()
            )
            canvas.drawPath(poly, paint)
            canvas.restore()
        }

        paint.alpha = 255
    }

    private fun drawWarpedPaper(
        canvas: Canvas,
        page: Bitmap,
        corners: FloatArray,
        keystone: Float,
        preset: PhotoFilterPreset,
        paint: Paint
    ) {
        val w = page.width.toFloat()
        val h = page.height.toFloat()

        val src = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
        val matrix = Matrix()
        val mapped = matrix.setPolyToPoly(src, 0, corners, 0, 4)

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.alpha = 255
        paint.isFilterBitmap = true
        paint.isAntiAlias = true
        paint.isDither = true

        // Scanner preset: boost contrast and bleach the paper while the ink
        // deepens. Applied to the page itself, before it lands on the desk.
        paint.colorFilter = null
        if (preset == PhotoFilterPreset.SCAN_ENHANCED) {
            paint.colorFilter = ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        1.16f, 0f, 0f, 0f, 12f,
                        0f, 1.16f, 0f, 0f, 12f,
                        0f, 0f, 1.14f, 0f, 10f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }

        if (!mapped) {
            // Degenerate quad: fall back to an axis-aligned paste.
            val fallback = RectF(corners[0], corners[1], corners[4], corners[5])
            canvas.drawBitmap(page, null, fallback, paint)
            paint.colorFilter = null
            return
        }

        canvas.drawBitmap(page, matrix, paint)
        paint.colorFilter = null

        // Cylindrical shading across the sheet: the leading edge catches light,
        // the trailing edge falls into shade. Clipped to the paper quad so the
        // desk keeps its own lighting.
        if (keystone >= 0.01f) {
            val paper = Path()
            paper.moveTo(corners[0], corners[1])
            paper.lineTo(corners[2], corners[3])
            paper.lineTo(corners[4], corners[5])
            paper.lineTo(corners[6], corners[7])
            paper.close()

            canvas.save()
            canvas.clipPath(paper)
            paint.shader = LinearGradient(
                0f, corners[1], 0f, corners[7],
                intArrayOf(
                    scaleAlpha(0x16FFFFFF, keystone),
                    0x00000000,
                    scaleAlpha(0x22000000, keystone)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat(), paint)
            paint.shader = null
            canvas.restore()
        }

        paint.alpha = 255
    }

    // =====================================================================
    // Lighting
    // =====================================================================

    private fun drawLighting(
        canvas: Canvas,
        width: Int,
        height: Int,
        preset: PhotoFilterPreset,
        lighting: Float,
        paint: Paint
    ) {
        val w = width.toFloat()
        val h = height.toFloat()

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.colorFilter = null
        paint.alpha = 255

        when (preset) {
            PhotoFilterPreset.DESK_PHOTO -> {
                // Warm tungsten desk lamp from the upper-left ...
                paint.shader = RadialGradient(
                    w * 0.26f, h * 0.20f, max(w, h) * 0.82f,
                    intArrayOf(
                        scaleAlpha(0x28FFE6B8, 0.40f + lighting * 0.60f),
                        0x0AFFE6B8,
                        0x00000000
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)

                // ... and a cool cast shadow pooling in the lower-right.
                paint.shader = RadialGradient(
                    w * 0.82f, h * 0.88f, max(w, h) * 0.62f,
                    0x00000000,
                    scaleAlpha(0x441B140C, 0.55f + lighting * 0.45f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null

                // Diagonal hand/phone shadow band across the right side.
                if (lighting > 0.08f) {
                    val x0 = w * 1.02f
                    val bandWidth = w * 0.20f
                    val band = Path()
                    band.moveTo(x0, -h * 0.10f)
                    band.lineTo(x0 + bandWidth * 0.70f, -h * 0.10f)
                    band.lineTo(x0 + bandWidth, h * 1.05f)
                    band.lineTo(x0 + bandWidth * 0.52f, h * 1.05f)
                    band.close()

                    paint.shader = LinearGradient(
                        x0 + bandWidth * 0.70f, 0f, x0 + bandWidth, 0f,
                        intArrayOf(0x00000000, scaleAlpha(0x30000000, lighting)),
                        null,
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawPath(band, paint)
                    paint.shader = null
                }
            }

            PhotoFilterPreset.NATURAL_DAYLIGHT -> {
                // Cool bright window light spilling from the left/top edge.
                paint.shader = LinearGradient(
                    0f, 0f, w * 0.90f, h,
                    intArrayOf(
                        scaleAlpha(0x22F2F8FF, 0.45f + lighting * 0.55f),
                        0x0CF2F8FF,
                        scaleAlpha(0x38202834, 0.50f + lighting * 0.50f)
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
            }

            PhotoFilterPreset.SCAN_ENHANCED -> {
                // Flint-scanner bar: a whisper of shadow where the lid meets the
                // platen, top and bottom.
                val bar = min(w, h) * 0.016f
                val alpha = (18f + lighting * 30f).toInt().coerceIn(0, 255)
                val barColor = alpha shl 24
                paint.shader = LinearGradient(0f, 0f, 0f, bar, 0x00000000, barColor, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, bar, paint)
                paint.shader = LinearGradient(0f, h, 0f, h - bar, 0x00000000, barColor, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, h - bar, w, h, paint)
                paint.shader = null
            }

            PhotoFilterPreset.NONE -> {
                // Only reachable when the caller forced a tilt on a plain page.
                paint.shader = LinearGradient(
                    0f, 0f, w * 0.5f, h,
                    0x14F4F6FA, 0x1A0E1116, Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
            }
        }

        // Lens vignette plus gentle corner falloff on every preset.
        val vignette = 0.35f + lighting * 0.45f
        paint.shader = RadialGradient(
            w * 0.50f, h * 0.48f, max(w, h) * 0.78f,
            intArrayOf(0x00000000, 0x0A000000, scaleAlpha(0x5E000000, vignette)),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        // Phone lenses are not flat-field: a sliver of falloff at the long edges.
        val edge = min(w, h) * 0.045f
        val edgeAlpha = (0x22 * (0.40f + lighting)).toInt().coerceIn(0, 255) shl 24
        paint.shader = LinearGradient(
            0f, 0f, 0f, edge, edgeAlpha, 0x00000000, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, edge, paint)
        paint.shader = LinearGradient(
            0f, h, 0f, h - edge, edgeAlpha, 0x00000000, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h - edge, w, h, paint)
        paint.shader = null

        paint.colorFilter = null
        paint.alpha = 255
    }

    // =====================================================================
    // Sensor grain, crease, wear
    // =====================================================================

    /**
     * Deterministic ISO speckle. Dots are painted as tiny 1–2px rects; at
     * 1800–4500 of them this is orders of magnitude cheaper than a per-pixel
     * loop and reads identically at viewing size.
     */
    private fun drawSensorGrain(
        canvas: Canvas,
        width: Int,
        height: Int,
        preset: PhotoFilterPreset,
        grain: Float,
        rng: Random,
        paint: Paint
    ) {
        if (grain <= 0.01f) return

        val w = width.toFloat()
        val h = height.toFloat()

        // A scanner enforces more light than a phone sensor can clean up.
        val density = when (preset) {
            PhotoFilterPreset.DESK_PHOTO -> 1.00f
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.85f
            PhotoFilterPreset.SCAN_ENHANCED -> 0.45f
            PhotoFilterPreset.NONE -> 0.60f
        }
        val count = (1800f + grain * 2700f * density).toInt().coerceIn(600, 4500)

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.colorFilter = null
        paint.pathEffect = null

        // Light speckle: dust catching the light.
        paint.color = 0xFFFFFFFF.toInt()
        paint.alpha = (34f + grain * 46f).toInt().coerceIn(0, 255)
        for (i in 0 until count) {
            val x = rng.nextFloat() * w
            val y = rng.nextFloat() * h
            val s = if (rng.nextFloat() < 0.78f) 1f else 2f
            canvas.drawRect(x, y, x + s, y + s, paint)
        }

        // Dark speckle: sensor noise floor.
        paint.color = 0xFF14161A.toInt()
        paint.alpha = (26f + grain * 38f).toInt().coerceIn(0, 255)
        for (i in 0 until (count * 0.72f).toInt()) {
            val x = rng.nextFloat() * w
            val y = rng.nextFloat() * h
            val s = if (rng.nextFloat() < 0.82f) 1f else 2f
            canvas.drawRect(x, y, x + s, y + s, paint)
        }

        paint.alpha = 255
    }

    /** A fold line: bright ridge with a shadowed valley just below it. */
    private fun drawPaperCrease(
        canvas: Canvas,
        paperRect: RectF,
        keystone: Float,
        grain: Float,
        rng: Random,
        paint: Paint
    ) {
        val strength = ((grain - 0.2f) / 0.8f).coerceIn(0f, 1f)
        if (strength <= 0.01f) return

        val midY = paperRect.centerY() + (rng.nextFloat() - 0.5f) * paperRect.height() * 0.10f
        val lean = (rng.nextFloat() - 0.5f) * paperRect.height() * 0.045f
        val left = paperRect.left - paperRect.width() * 0.02f
        val right = paperRect.right + paperRect.width() * 0.02f

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = null
        paint.colorFilter = null

        // Highlight ridge.
        paint.color = 0xFFFFFDF6.toInt()
        paint.alpha = (26f + 42f * strength).toInt().coerceIn(0, 255)
        paint.strokeWidth = 1.4f + keystone * 1.2f
        val ridge = Path()
        ridge.moveTo(left, midY)
        ridge.quadTo(paperRect.centerX(), midY + lean, right, midY + lean * 0.4f)
        canvas.drawPath(ridge, paint)

        // Shadow valley underneath it.
        paint.color = 0xFF3A3229.toInt()
        paint.alpha = (18f + 30f * strength).toInt().coerceIn(0, 255)
        paint.strokeWidth = 2.0f + keystone * 1.6f
        val valley = Path()
        valley.moveTo(left, midY + 2.2f)
        valley.quadTo(paperRect.centerX(), midY + lean + 3.4f, right, midY + lean * 0.4f + 2.0f)
        canvas.drawPath(valley, paint)

        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    /** Faint corner darkening where a sheet rubs against a desk or a palm. */
    private fun drawCornerWear(
        canvas: Canvas,
        width: Int,
        height: Int,
        grain: Float,
        rng: Random,
        paint: Paint
    ) {
        if (grain <= 0.05f) return

        val radius = min(width, height) * (0.10f + grain * 0.06f)
        paint.style = Paint.Style.FILL
        paint.colorFilter = null

        val spots = arrayOf(
            floatArrayOf(0f, 0f),
            floatArrayOf(width.toFloat(), 0f),
            floatArrayOf(0f, height.toFloat()),
            floatArrayOf(width.toFloat(), height.toFloat())
        )

        for (spot in spots) {
            val jitterX = (rng.nextFloat() - 0.5f) * radius * 0.4f
            val jitterY = (rng.nextFloat() - 0.5f) * radius * 0.4f
            paint.shader = RadialGradient(
                spot[0] + jitterX, spot[1] + jitterY, radius,
                scaleAlpha(0x2A000000, grain), 0x00000000,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
        }

        paint.alpha = 255
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    /** Keeps an ARGB colour but multiplies its alpha channel by [factor]. */
    private fun scaleAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (color and 0x00FFFFFF)
    }
}

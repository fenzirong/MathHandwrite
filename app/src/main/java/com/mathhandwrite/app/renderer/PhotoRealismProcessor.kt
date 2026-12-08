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
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.mathhandwrite.app.model.PhotoFilterPreset
import com.mathhandwrite.app.model.RenderConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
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
 *  3. page geometry — the sheet as a foreshortened keystone quad, or, for the
 *     real-photo presets with [RenderConfig.pageCurl3D] on, a `24x32` curved 3D
 *     mesh ([Canvas.drawBitmapMesh]) carrying a cylindrical spine arch and a
 *     lifted outer corner. The drop shadow, the ambient-occlusion contact
 *     shadow, the arch lighting clip and the specular rim all key off that same
 *     curved silhouette
 *  4. light — tungsten lamp / window gradients and a lens vignette
 *  5. the photographer — the soft cast shadow of the hand and phone held above
 *     the notebook, plus the specular rim on the lit paper edges
 *  6. sensor — CMOS luminance grain with warm/cool chroma speckles, a paper
 *     fold, corner wear
 *  7. optics — the f/1.8 lens depth-of-field falloff on the far top and near
 *     bottom bands of an angled shot
 *
 * The three real-photo presets ([PhotoFilterPreset.DESK_PHOTO],
 * [PhotoFilterPreset.NATURAL_DAYLIGHT] and [PhotoFilterPreset.NIGHT_STUDY]) get
 * the full pass list; the flat presets skip the physical-object passes.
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

    /**
     * Warm deep-wood study desk used by [PhotoFilterPreset.NIGHT_STUDY].
     *
     * Darker and redder than [DESK_WOOD] on purpose: the only light on it is a
     * single desk lamp, so the wood stays in shadow and reads as oiled walnut
     * instead of a bright beech table top.
     */
    private val NIGHT_WOOD = 0xFF8B7358.toInt()
    private val NIGHT_WOOD_DARK = 0xFF6F5A43.toInt()
    private val NIGHT_WOOD_GRAIN = 0xFF43362A.toInt()
    private val NIGHT_WOOD_LIGHT_LINE = 0xFFC3AE90.toInt()

    /** Focused warm amber desk-lamp glow spilling in from the upper-left. */
    private val NIGHT_LAMP_GLOW = 0x44FFD58A

    /** Cozy cool-dark shadow the lamp light falls off into, lower-right. */
    private val NIGHT_SHADOW_CORE = 0x6E14100C

    /**
     * Tungsten white balance for [PhotoFilterPreset.NIGHT_STUDY]: a 2700K lamp
     * pushes the paper warm, so red/green are lifted a touch and blue is pulled
     * back down so the white sheet does not go yellow-orange or muddy.
     */
    private val NIGHT_TUNGSTEN_FILTER = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                1.052f, 0.014f, 0.000f, 0f, 7f,
                0.006f, 1.040f, 0.000f, 0f, 6f,
                0.000f, 0.000f, 0.938f, 0f, -4f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    /** Bleached, contrast-hardened look used by [PhotoFilterPreset.SCAN_ENHANCED]. */
    private val SCAN_FILTER = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                1.16f, 0f, 0f, 0f, 12f,
                0f, 1.16f, 0f, 0f, 12f,
                0f, 0f, 1.14f, 0f, 10f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    /**
     * The three presets that must read as a real photograph of a real notebook
     * resting on a real desk. Those get the page arch, the overhead phone
     * shadow and the paper-edge bevel on top of the shared photo pipeline.
     */
    private fun isRealPhoto(preset: PhotoFilterPreset): Boolean = when (preset) {
        PhotoFilterPreset.DESK_PHOTO -> true
        PhotoFilterPreset.NATURAL_DAYLIGHT -> true
        PhotoFilterPreset.NIGHT_STUDY -> true
        PhotoFilterPreset.SCAN_ENHANCED -> false
        PhotoFilterPreset.NONE -> false
    }

    /** Neutral light grey used by [PhotoFilterPreset.NONE] / [PhotoFilterPreset.SCAN_ENHANCED]. */
    private val DESK_NEUTRAL = 0xFFE6E8EC.toInt()
    private val DESK_NEUTRAL_DARK = 0xFFD3D6DB.toInt()

    private val PAGE_CONFIG = Bitmap.Config.ARGB_8888

    // True-3D page mesh ----------------------------------------------------
    /**
     * Mesh cells across the sheet. [Canvas.drawBitmapMesh] tiles *cells*, so the
     * vertex grid it wants is `(PAGE_MESH_W + 1) x (PAGE_MESH_H + 1)` = `25 x 33`
     * — 825 vertices, 1650 floats, built fresh per render and thrown away with
     * the frame. A 24x32 grid is fine enough that the spine roll and the corner
     * lift read as a smooth surface instead of a faceted low-poly sheet.
     */
    private const val PAGE_MESH_W = 24
    private const val PAGE_MESH_H = 32
    private const val PAGE_MESH_COLS = PAGE_MESH_W + 1
    private const val PAGE_MESH_ROWS = PAGE_MESH_H + 1

    /** Spine gutter: `u in [0, SPINE_END]` rolls down into the notebook binding. */
    private const val SPINE_END = 0.22f

    /** Arch crest band: `u in [SPINE_END, ARCH_END]` rises gently toward the lens. */
    private const val ARCH_END = 0.55f

    // Optical depth of field (f/1.8 phone lens) -----------------------------
    /** Far top edge: the first 18% of frame height is outside the focal plane. */
    private const val DOF_TOP_BAND = 0.18f

    /** Near bottom edge: the last 14% of frame height falls off again. */
    private const val DOF_BOTTOM_BAND = 0.14f

    /** Mask alphas for the soft-focus blend: `0 -> 115` at the frame edge. */
    private const val DOF_ALPHA_EDGE = 0x73FFFFFF // 115
    private const val DOF_ALPHA_MID = 0x5CFFFFFF  // 92
    private const val DOF_ALPHA_LOW = 0x2EFFFFFF  // 46

    /** Alpha-only compositing that applies the depth-of-field mask to the layer. */
    private val DST_IN = PorterDuffXfermode(PorterDuff.Mode.DST_IN)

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
        val realPhoto = isRealPhoto(preset)

        // A tilted phone photo is framed a little wider than the sheet; a flat
        // scan keeps the paper edge-to-edge.
        val keystone = when {
            abs(tilt) >= 0.01f -> abs(tilt)
            preset == PhotoFilterPreset.DESK_PHOTO -> 0.55f
            preset == PhotoFilterPreset.NIGHT_STUDY -> 0.42f
            preset == PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.30f
            else -> 0f
        }

        val padFraction = when (preset) {
            PhotoFilterPreset.DESK_PHOTO -> 0.035f
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.030f
            // Lamp-lit desk shots frame a touch wider: the wood nose and the
            // lamp falloff are part of the picture.
            PhotoFilterPreset.NIGHT_STUDY -> 0.038f
            PhotoFilterPreset.SCAN_ENHANCED -> 0.025f
            PhotoFilterPreset.NONE -> 0.025f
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

        // --- 3. page silhouette -------------------------------------------
        val padX = outWidth * padFraction
        val padY = outHeight * padFraction
        val paperRect = RectF(padX, padY, outWidth - padX, outHeight - padY)
        val corners = keystoneCorners(paperRect, tilt)

        // Real notebook paper is not a flat card. On the real-photo presets the
        // sheet is rebuilt as a curved 24x32 mesh so the spine rolls down into
        // the binding, the middle arches toward the lens and the free outer
        // corner floats a few pixels off the desk. Everything that has to touch
        // the paper — shadow, occlusion, arch light, specular rim — is then
        // keyed off that curved silhouette instead of the flat quad.
        val curvedPage = config.pageCurl3D && realPhoto
        val geom = if (curvedPage) {
            buildCurvedPageGeometry(
                corners = corners,
                sheetWidth = paperRect.width(),
                sheetHeight = paperRect.height(),
                tilt = tilt,
                rng = rng
            )
        } else {
            buildFlatPageGeometry(corners)
        }

        drawPaperShadow(canvas, geom, preset, lighting, keystone, paint)

        // Contact occlusion: the sheet physically rests on the desk, so the
        // shaded bottom/right edges must go darker than the free drop shadow
        // and must hug the edge instead of drifting away from it.
        if (realPhoto) {
            drawPaperContactOcclusion(canvas, geom, preset, lighting, keystone, paint)
        }

        drawWarpedPaper(canvas, page, geom, keystone, preset, paint)

        // The open-notebook arch: spine shade on the left, a gentle highlight
        // crest, then a slow dip toward the right edge — the cylindrical curl
        // of a page that is actually bound at the spine.
        if (realPhoto) {
            drawNotebookPageArch(canvas, geom, preset, lighting, paint)
        }

        // --- 4. light -----------------------------------------------------
        drawLighting(canvas, outWidth, outHeight, preset, lighting, paint)

        // The user holds the phone above the notebook to snap the homework, so
        // the hand and the phone body shade the near-bottom corner of frame.
        if (realPhoto && lighting > 0.2f) {
            drawOverheadPhoneShadow(canvas, outWidth, outHeight, preset, lighting, paint)
        }

        // Razor-thin paper thickness catching the lamp along the lit edges,
        // stroked along the curved perimeter so the rim rides the real
        // silhouette rather than a straight quad edge.
        if (realPhoto) {
            drawPaperEdgeSpecularRim(canvas, geom, preset, lighting, paint)
        }

        // --- 5. sensor ----------------------------------------------------
        drawSensorGrain(canvas, outWidth, outHeight, preset, grain, rng, paint)
        if (grain > 0.2f && realPhoto) {
            drawPaperCrease(canvas, paperRect, keystone, grain, rng, paint)
        }
        drawCornerWear(canvas, outWidth, outHeight, grain, rng, paint)

        // --- 6. optics ----------------------------------------------------
        // An angled phone shot has a crisp focal plane through the middle of
        // the sheet and real optical softness at the far and near edges.
        if (curvedPage && abs(tilt) >= 0.12f) {
            applyOpticalDepthOfField(canvas, output, paint)
        }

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

            // Deep-wood study desk under a single lamp: warm pine at the top of
            // the frame, oiled walnut as the lamp light dies away at the bottom.
            PhotoFilterPreset.NIGHT_STUDY -> {
                topColor = NIGHT_WOOD
                bottomColor = NIGHT_WOOD_DARK
            }

            PhotoFilterPreset.SCAN_ENHANCED -> {
                topColor = DESK_NEUTRAL
                bottomColor = DESK_NEUTRAL_DARK
            }

            PhotoFilterPreset.NONE -> {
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

        when (preset) {
            PhotoFilterPreset.DESK_PHOTO ->
                drawWoodGrain(canvas, width, height, lighting, rng, paint, night = false)

            PhotoFilterPreset.NIGHT_STUDY ->
                drawWoodGrain(canvas, width, height, lighting, rng, paint, night = true)

            PhotoFilterPreset.NATURAL_DAYLIGHT,
            PhotoFilterPreset.SCAN_ENHANCED,
            PhotoFilterPreset.NONE -> {
                // A faint directional sheen keeps matte surfaces from reading flat.
                paint.shader = LinearGradient(
                    0f, 0f, width.toFloat(), 0f,
                    0x18FFFFFF, 0x08000000, Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
                paint.shader = null
            }
        }
    }

    /**
     * Long horizontal grain streaks plus a few darker late-wood lines.
     *
     * @param night true for the lamp-lit [PhotoFilterPreset.NIGHT_STUDY] desk:
     *        the grain is finer, darker and loses contrast as it runs into the
     *        lower-right shadow, because the lamp only reaches part of the table.
     */
    private fun drawWoodGrain(
        canvas: Canvas,
        width: Int,
        height: Int,
        lighting: Float,
        rng: Random,
        paint: Paint,
        night: Boolean
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val lines = (h / 9f).toInt().coerceIn(48, 220)

        val darkLineColor = if (night) NIGHT_WOOD_GRAIN else DESK_WOOD_GRAIN
        val lightLineColor = if (night) NIGHT_WOOD_LIGHT_LINE else 0xFFF1E7D6.toInt()
        // A night desk is lit from one side only, so the grain has to lose
        // definition toward the bottom-right instead of staying uniform.
        val streakAlpha = if (night) 1.35f else 1f

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = null

        for (i in 0 until lines) {
            val y = rng.nextFloat() * h
            val xFade = if (night) {
                // 1.0 at the lamp (top-left) down to 0.25 in the far corner.
                (1f - 0.75f * (rng.nextFloat() * 0.35f + (y / h) * 0.65f)).coerceIn(0.25f, 1f)
            } else {
                1f
            }
            val dark = rng.nextFloat() < 0.42f
            paint.color = if (dark) darkLineColor else lightLineColor
            paint.alpha = if (dark) {
                ((10f + rng.nextFloat() * 16f + lighting * 6f) * streakAlpha * xFade)
                    .toInt().coerceIn(0, 255)
            } else {
                ((8f + rng.nextFloat() * 14f) * streakAlpha * xFade)
                    .toInt().coerceIn(0, 255)
            }
            paint.strokeWidth = if (night) {
                0.5f + rng.nextFloat() * 1.7f
            } else {
                0.6f + rng.nextFloat() * 2.2f
            }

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

    // =====================================================================
    // Curved page geometry (24x32 mesh + curved silhouette)
    // =====================================================================

    /**
     * One page's real silhouette in canvas space.
     *
     * Carries the [verts] array actually handed to [Canvas.drawBitmapMesh] plus
     * the four boundary [Path]s and the closed [outline], all derived *from
     * those very vertices*. The drop shadow, contact occlusion, arch lighting
     * and specular rim consume `outline` / the edge paths instead of the raw
     * keystone corners, so every one of them follows the curved 3D silhouette
     * exactly instead of approximating it with a flat quad.
     */
    private class PageGeometry(
        val verts: FloatArray,
        val meshCols: Int,
        val meshRows: Int,
        val corners: FloatArray,
        val outline: Path,
        val topEdge: Path,
        val rightEdge: Path,
        val bottomEdge: Path,
        val leftEdge: Path,
        val bounds: RectF,
        val curved: Boolean,
        val bottomRightX: Float,
        val bottomRightY: Float
    )

    /**
     * Flat fallback geometry: a `1 x 1` mesh whose four vertices *are* the
     * keystone corners. The silhouette and the drawn sheet are then guaranteed
     * to be the same shape, so the shadow / occlusion / rim passes stay correct
     * on the [RenderConfig.pageCurl3D] == false path.
     */
    private fun buildFlatPageGeometry(corners: FloatArray): PageGeometry {
        val verts = floatArrayOf(
            corners[0], corners[1], // row 0, col 0 -> top-left
            corners[2], corners[3], // row 0, col 1 -> top-right
            corners[6], corners[7], // row 1, col 0 -> bottom-left
            corners[4], corners[5]  // row 1, col 1 -> bottom-right
        )
        return assemblePageGeometry(verts, 2, 2, corners, curved = false)
    }

    /**
     * Builds the true 3D page surface: a `24 x 32` vertex grid (25 x 33 = 825
     * vertices) sampled over normalized page coordinates `(u, v) in [0..1]²`.
     *
     * Every vertex goes through three stages:
     *
     * 1. **Perspective interpolation** — a square-to-quad homography maps the
     *    unit square onto the four tilted keystone corners, so the sheet is a
     *    true perspective quadrilateral, not a bilinear smear of one. Bilinear
     *    would put the diagonal edges in the wrong place; the projective
     *    division puts them exactly where a lens puts them.
     * 2. **Cylindrical spine arch** — the bound edge cannot lie flat. Along
     *    `u in [0, 0.22]` the surface rolls down into the binding
     *    (`zSpine = -sin((1 - u/0.22) * PI/2)`, full depth at the gutter,
     *    zero at the crest), which pushes those vertices *down* the frame and
     *    foreshortens X toward the fold; along `u in [0.22, 0.55]` it arches
     *    gently *up* toward the camera and spreads very slightly.
     * 3. **Free corner lift** — near `(u -> 1, v -> 1)` the paper corner is not
     *    welded to the desk; it lifts `3..8px * (0.4 + |tilt|)` upward and
     *    inward with a smoothstep falloff, so the sheet never reads as a
     *    dead-flat rectangle.
     */
    private fun buildCurvedPageGeometry(
        corners: FloatArray,
        sheetWidth: Float,
        sheetHeight: Float,
        tilt: Float,
        rng: Random
    ): PageGeometry {
        val tiltAbs = abs(tilt).coerceIn(0f, 1f)

        // A corner that has been handled and riffled never sits dead flat: it
        // always lifts a couple of millimetres. Randomized per render so two
        // exports of the same page are not carbon copies, then scaled by how
        // low the camera is looking across the paper.
        val curlSeed = 0.15f + rng.nextFloat() * 0.85f
        val curlAmp = (3f + 5f * curlSeed) * (0.4f + tiltAbs)

        // Cylinder depths as fractions of sheet length, so the deformation is
        // independent of export resolution.
        val curvature = 0.55f + tiltAbs * 0.85f
        val spineDrop = sheetHeight * 0.018f * curvature
        val spineSqueeze = sheetWidth * 0.013f * curvature
        val archLift = sheetHeight * 0.011f * (0.60f + tiltAbs * 0.70f)
        val archSpread = sheetWidth * 0.0038f * (0.60f + tiltAbs * 0.70f)

        val h = squareToQuadHomography(corners)
        val verts = FloatArray(PAGE_MESH_COLS * PAGE_MESH_ROWS * 2)

        var index = 0
        for (row in 0 until PAGE_MESH_ROWS) {
            val v = row.toFloat() / PAGE_MESH_H
            // The corner lift only depends on v, so hoist its falloff outward.
            val vCurl = smoothStep(0.55f, 1f, v)

            for (col in 0 until PAGE_MESH_COLS) {
                val u = col.toFloat() / PAGE_MESH_W

                // --- 1. projective interpolation of the keystone quad ------
                var den = h[6] * u + h[7] * v + 1f
                if (abs(den) < 1e-5f) den = 1e-5f
                var x = (h[0] * u + h[1] * v + h[2]) / den
                var y = (h[3] * u + h[4] * v + h[5]) / den

                // --- 2a. spine gutter: roll down into the binding ----------
                if (u < SPINE_END) {
                    val t = u / SPINE_END
                    // -1 fully rolled into the gutter, 0 out at the crest.
                    val zSpine = -sin((1f - t) * (PI.toFloat() / 2f))
                    y += -zSpine * spineDrop
                    x -= -zSpine * spineSqueeze * t
                } else if (u < ARCH_END) {
                    // --- 2b. arch crest: paper lifts toward the lens -------
                    val t = (u - SPINE_END) / (ARCH_END - SPINE_END)
                    val arch = sin(t * PI.toFloat())
                    y -= arch * archLift
                    // A surface rising toward the camera spreads very slightly.
                    x += arch * archSpread * ((t - 0.5f) * 2f)
                }

                // --- 3. free outer bottom-right corner lift ---------------
                if (vCurl > 0f) {
                    val curlWeight = smoothStep(0.62f, 1f, u) * vCurl
                    if (curlWeight > 0f) {
                        y -= curlWeight * curlAmp          // lifts off the desk
                        x -= curlWeight * curlAmp * 0.55f  // and curls inward
                    }
                }

                verts[index++] = x
                verts[index++] = y
            }
        }

        return assemblePageGeometry(verts, PAGE_MESH_COLS, PAGE_MESH_ROWS, corners, curved = true)
    }

    /**
     * Walks the vertex grid once to derive the curved perimeter and its four
     * edges. The perimeter is traced from the *deformed* vertices, which is the
     * whole point: that is what makes the shadow, occlusion band and specular
     * rim hug the real 3D silhouette of the page.
     */
    private fun assemblePageGeometry(
        verts: FloatArray,
        cols: Int,
        rows: Int,
        corners: FloatArray,
        curved: Boolean
    ): PageGeometry {
        fun vx(col: Int, row: Int): Float = verts[(row * cols + col) * 2]
        fun vy(col: Int, row: Int): Float = verts[(row * cols + col) * 2 + 1]

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var i = 0
        while (i < cols * rows * 2) {
            val x = verts[i]
            val y = verts[i + 1]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            i += 2
        }

        // v = 0 edge, left to right: the far (top) cut edge.
        val topEdge = Path()
        topEdge.moveTo(vx(0, 0), vy(0, 0))
        for (col in 1 until cols) topEdge.lineTo(vx(col, 0), vy(col, 0))

        // u = 1 edge, top to bottom: the free right edge.
        val rightEdge = Path()
        rightEdge.moveTo(vx(cols - 1, 0), vy(cols - 1, 0))
        for (row in 1 until rows) rightEdge.lineTo(vx(cols - 1, row), vy(cols - 1, row))

        // v = 1 edge: the near (bottom) edge that touches the desk.
        val bottomEdge = Path()
        bottomEdge.moveTo(vx(0, rows - 1), vy(0, rows - 1))
        for (col in 1 until cols) bottomEdge.lineTo(vx(col, rows - 1), vy(col, rows - 1))

        // u = 0 edge: the bound edge at the spine.
        val leftEdge = Path()
        leftEdge.moveTo(vx(0, 0), vy(0, 0))
        for (row in 1 until rows) leftEdge.lineTo(vx(0, row), vy(0, row))

        // Closed perimeter, clockwise from top-left, following the mesh border.
        val outline = Path()
        outline.moveTo(vx(0, 0), vy(0, 0))
        for (col in 1 until cols) outline.lineTo(vx(col, 0), vy(col, 0))
        for (row in 1 until rows) outline.lineTo(vx(cols - 1, row), vy(cols - 1, row))
        for (col in cols - 2 downTo 0) outline.lineTo(vx(col, rows - 1), vy(col, rows - 1))
        for (row in rows - 2 downTo 1) outline.lineTo(vx(0, row), vy(0, row))
        outline.close()

        return PageGeometry(
            verts = verts,
            meshCols = cols,
            meshRows = rows,
            corners = corners,
            outline = outline,
            topEdge = topEdge,
            rightEdge = rightEdge,
            bottomEdge = bottomEdge,
            leftEdge = leftEdge,
            bounds = RectF(minX, minY, maxX, maxY),
            curved = curved,
            bottomRightX = vx(cols - 1, rows - 1),
            bottomRightY = vy(cols - 1, rows - 1)
        )
    }

    /**
     * Square-to-quad projective transform (Heckbert's closed form).
     *
     * Maps `(0,0) -> q0`, `(1,0) -> q1`, `(1,1) -> q2`, `(0,1) -> q3` — which is
     * exactly TL, TR, BR, BL of [keystoneCorners]. Returns
     * `[a, b, c, d, e, f, g, h]` for
     * `x = (a·u + b·v + c) / (g·u + h·v + 1)` and the same in `d..f` for `y`.
     * A pure keystone (no opposite-edge skew) degenerates to the affine case,
     * which the `sx`/`sy` guard handles by leaving `g = h = 0`.
     */
    private fun squareToQuadHomography(q: FloatArray): FloatArray {
        val x0 = q[0]
        val y0 = q[1]
        val x1 = q[2]
        val y1 = q[3]
        val x2 = q[4]
        val y2 = q[5]
        val x3 = q[6]
        val y3 = q[7]

        // Opposite-edge skew terms: both zero means the quad is a parallelogram
        // and the mapping is affine.
        val sx = x0 - x1 + x2 - x3
        val sy = y0 - y1 + y2 - y3

        var g = 0f
        var hh = 0f
        if (abs(sx) > 1e-4f || abs(sy) > 1e-4f) {
            val dx1 = x1 - x2
            val dx2 = x3 - x2
            val dy1 = y1 - y2
            val dy2 = y3 - y2
            val det = dx1 * dy2 - dx2 * dy1
            if (abs(det) > 1e-6f) {
                g = (sx * dy2 - dx2 * sy) / det
                hh = (dx1 * sy - sx * dy1) / det
            }
        }

        val a = x1 - x0 + g * x1
        val b = x3 - x0 + hh * x3
        val c = x0
        val d = y1 - y0 + g * y1
        val e = y3 - y0 + hh * y3
        val f = y0

        return floatArrayOf(a, b, c, d, e, f, g, hh)
    }

    /** Hermite smoothstep on `[edge0, edge1]`, clamped to 0..1. */
    private fun smoothStep(edge0: Float, edge1: Float, value: Float): Float {
        if (edge1 <= edge0) return if (value >= edge1) 1f else 0f
        val t = ((value - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Soft, wide, multi-layer shadow so the sheet reads as physically lifted.
     *
     * The penumbra is the page [PageGeometry.outline] itself, scaled and
     * translated outward — never a straight quad — so on the curved mesh path
     * the shadow follows the spine groove and the lifted corner instead of
     * poking out from under a flat rectangle.
     */
    private fun drawPaperShadow(
        canvas: Canvas,
        geom: PageGeometry,
        preset: PhotoFilterPreset,
        lighting: Float,
        keystone: Float,
        paint: Paint
    ) {
        val rect = geom.bounds
        val spread = rect.width() * 0.028f + keystone * rect.width() * 0.030f
        val lift = rect.height() * 0.012f + keystone * rect.height() * 0.020f

        // A wood desk casts a warmer, denser shadow than a neutral scanner bed;
        // a single-lamp night desk casts the densest, warmest one of all.
        val warmth = when (preset) {
            PhotoFilterPreset.DESK_PHOTO -> 1.0f
            PhotoFilterPreset.NIGHT_STUDY -> 1.10f
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.78f
            PhotoFilterPreset.SCAN_ENHANCED -> 0.70f
            PhotoFilterPreset.NONE -> 0.78f
        }
        val baseAlpha = ((58f + lighting * 74f) * warmth).toInt().coerceIn(0, 190)

        val poly = geom.outline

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
                1f + grow / max(rect.width(), 1f),
                1f + grow / max(rect.height(), 1f),
                rect.centerX(),
                rect.centerY()
            )
            canvas.drawPath(poly, paint)
            canvas.restore()
        }

        paint.alpha = 255
    }


    /**
     * Lays the rendered sheet onto the desk.
     *
     * Two paths:
     * - **curved** (`config.pageCurl3D && realPhoto`): [Canvas.drawBitmapMesh]
     *   with the 24x32 grid from [buildCurvedPageGeometry], so the paper itself
     *   carries the spine roll, the arch and the lifted corner.
     * - **flat fallback**: the original 4-corner [Matrix.setPolyToPoly] quad,
     *   untouched, for `pageCurl3D == false` and the non-photo presets.
     *
     * `drawBitmapMesh` is not dependable about `Paint.colorFilter` across Skia
     * versions, so on the mesh path the preset white balance is baked into one
     * scratch page-sized bitmap instead of being handed to the paint. That
     * scratch copy is recycled before returning — the caller's `page` is only
     * ever read.
     */
    private fun drawWarpedPaper(
        canvas: Canvas,
        page: Bitmap,
        geom: PageGeometry,
        keystone: Float,
        preset: PhotoFilterPreset,
        paint: Paint
    ) {
        val w = page.width.toFloat()
        val h = page.height.toFloat()

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.alpha = 255
        paint.isFilterBitmap = true
        paint.isAntiAlias = true
        paint.isDither = true

        // Per-preset white balance, applied to the page itself before it lands
        // on the desk. A flatbed bleaches and hardens the sheet; a 2700K desk
        // lamp pushes the whole page warm, so red/green lift a touch and blue
        // comes down gently instead of turning the paper orange.
        val whiteBalance = when (preset) {
            PhotoFilterPreset.SCAN_ENHANCED -> SCAN_FILTER
            PhotoFilterPreset.NIGHT_STUDY -> NIGHT_TUNGSTEN_FILTER
            PhotoFilterPreset.DESK_PHOTO -> null
            PhotoFilterPreset.NATURAL_DAYLIGHT -> null
            PhotoFilterPreset.NONE -> null
        }

        if (geom.curved) {
            var baked: Bitmap? = null
            try {
                if (whiteBalance != null) {
                    val scratch = Bitmap.createBitmap(page.width, page.height, PAGE_CONFIG)
                    val scratchCanvas = Canvas(scratch)
                    val scratchPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                    scratchPaint.colorFilter = whiteBalance
                    scratchCanvas.drawBitmap(page, 0f, 0f, scratchPaint)
                    baked = scratch
                }
                paint.colorFilter = null
                val meshSource = baked ?: page
                canvas.drawBitmapMesh(
                    meshSource,
                    geom.meshCols - 1,
                    geom.meshRows - 1,
                    geom.verts,
                    0,
                    null,
                    0,
                    paint
                )
            } finally {
                if (baked != null && !baked.isRecycled) baked.recycle()
            }
        } else {
            paint.colorFilter = whiteBalance
            val src = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
            val matrix = Matrix()
            val mapped = matrix.setPolyToPoly(src, 0, geom.corners, 0, 4)

            if (!mapped) {
                // Degenerate quad: fall back to an axis-aligned paste.
                val c = geom.corners
                val fallback = RectF(c[0], c[1], c[4], c[5])
                canvas.drawBitmap(page, null, fallback, paint)
                paint.colorFilter = null
                return
            }

            canvas.drawBitmap(page, matrix, paint)
            paint.colorFilter = null
        }

        // Cylindrical shading across the sheet: the leading edge catches light,
        // the trailing edge falls into shade. Clipped to the curved paper
        // silhouette so the desk keeps its own lighting.
        if (keystone >= 0.01f) {
            canvas.save()
            canvas.clipPath(geom.outline)
            paint.shader = LinearGradient(
                0f, geom.bounds.top, 0f, geom.bounds.bottom,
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

            PhotoFilterPreset.NIGHT_STUDY -> {
                // A single desk lamp above and to the left: one hot amber core
                // (#44FFD58A) with a slow, wide falloff so the lit quadrant of
                // the notebook reads as a spotlight, not a flat filter.
                paint.shader = RadialGradient(
                    w * 0.22f, h * 0.16f, max(w, h) * 0.88f,
                    intArrayOf(
                        scaleAlpha(NIGHT_LAMP_GLOW, 0.60f + lighting * 0.40f),
                        scaleAlpha(NIGHT_LAMP_GLOW, 0.30f),
                        scaleAlpha(NIGHT_LAMP_GLOW, 0.10f),
                        0x00000000
                    ),
                    floatArrayOf(0f, 0.28f, 0.62f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)

                // Warm tungsten spill travelling down-right across the desk.
                paint.shader = LinearGradient(
                    0f, 0f, w * 0.78f, h * 0.72f,
                    intArrayOf(
                        scaleAlpha(0x2CFFC98C, 0.55f + lighting * 0.45f),
                        scaleAlpha(0x14FFC98C, 0.40f + lighting * 0.30f),
                        0x00000000
                    ),
                    floatArrayOf(0f, 0.46f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)

                // ... then everything the lamp does not reach pools as a cozy
                // cool-dark shadow in the lower-right (#6E14100C).
                paint.shader = RadialGradient(
                    w * 0.88f, h * 0.92f, max(w, h) * 0.80f,
                    intArrayOf(
                        scaleAlpha(NIGHT_SHADOW_CORE, 0.58f + lighting * 0.42f),
                        scaleAlpha(NIGHT_SHADOW_CORE, 0.34f),
                        0x00000000
                    ),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null

                // Night shooting is where a phone sensor starts to hurt: a
                // faint diagonal band where the hand occludes the lamp.
                if (lighting > 0.10f) {
                    val bandTop = h * 0.62f
                    val band = Path()
                    band.moveTo(-w * 0.05f, h * 1.02f)
                    band.lineTo(w * 0.62f, -h * 0.02f)
                    band.lineTo(w * 0.86f, -h * 0.02f)
                    band.lineTo(w * 0.22f, h * 1.02f)
                    band.close()
                    paint.shader = LinearGradient(
                        0f, bandTop, w * 0.34f, bandTop + h * 0.26f,
                        scaleAlpha(NIGHT_SHADOW_CORE, 0.16f + lighting * 0.20f),
                        0x00000000,
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawPath(band, paint)
                    paint.shader = null
                }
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
    // Next-level camera realism (real-photo presets only)
    // =====================================================================

    /**
     * 1. Open-notebook page arch / cylindrical curl shading.
     *
     * A real page in a bound notebook does not lie flat: it climbs out of the
     * spine, arches across the middle and settles back down toward the outer
     * edge. That is a *horizontal* lighting variation, so it is painted as one
     * multi-stop [LinearGradient] clipped to the page silhouette
     * ([PageGeometry.outline]) — the curved mesh perimeter when the 3D path is
     * active, so the shaded arch lands on the actual rolled surface instead of
     * spilling past a flat quad:
     *
     * - `0 .. 10%` - the spine gully: soft, narrow, densest right at the binding
     * - `22 .. 38%` - the highlight crest where the arch faces the lamp
     * - `88 .. 100%` - the outer edge dipping away again into its own shade
     *
     * Everything scales with [lighting] (`RenderConfig.shadowLighting`), so the
     * arch disappears on a flat, evenly lit shot and reads clearly on a strongly
     * side-lit one. A faint vertical counter-gradient sells the second axis of
     * the curl without ever looking like a band.
     */
    private fun drawNotebookPageArch(
        canvas: Canvas,
        geom: PageGeometry,
        preset: PhotoFilterPreset,
        lighting: Float,
        paint: Paint
    ) {
        val rect = geom.bounds
        val left = rect.left
        val right = rect.right
        val top = rect.top
        val bottom = rect.bottom
        if (right - left < 16f || bottom - top < 16f) return

        val strength = (0.30f + lighting * 0.70f).coerceIn(0f, 1f)
        if (strength <= 0.01f) return

        // Night pages shade into warm brown-black, daylight pages into blue-black:
        // a shadow takes the colour of what is lighting the room.
        val shadeTint = when (preset) {
            PhotoFilterPreset.NIGHT_STUDY -> 0xFF1B1208.toInt()
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0xFF161B26.toInt()
            PhotoFilterPreset.DESK_PHOTO -> 0xFF201509.toInt()
            PhotoFilterPreset.SCAN_ENHANCED -> 0xFF1A1D22.toInt()
            PhotoFilterPreset.NONE -> 0xFF1A1D22.toInt()
        }
        val crestTint = when (preset) {
            PhotoFilterPreset.NIGHT_STUDY -> 0xFFFFF0CE.toInt()
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0xFFF2F7FF.toInt()
            PhotoFilterPreset.DESK_PHOTO -> 0xFFFFF7E6.toInt()
            PhotoFilterPreset.SCAN_ENHANCED -> 0xFFFFFFFF.toInt()
            PhotoFilterPreset.NONE -> 0xFFFFFFFF.toInt()
        }

        canvas.save()
        canvas.clipPath(geom.outline)

        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            left, 0f, right, 0f,
            intArrayOf(
                scaleAlpha(shadeTint, 0.62f * strength),  // 0.00 spine contact
                scaleAlpha(shadeTint, 0.34f * strength),  // 0.06 spine softens
                0x00000000,                                // 0.10 spine shade ends
                scaleAlpha(crestTint, 0.30f * strength),  // 0.22 crest opens
                scaleAlpha(crestTint, 0.12f * strength),  // 0.38 crest fades out
                0x00000000,                                // 0.55 flat mid page
                scaleAlpha(shadeTint, 0.10f * strength),  // 0.88 gentle dip
                scaleAlpha(shadeTint, 0.22f * strength)   // 1.00 edge falloff
            ),
            floatArrayOf(0f, 0.06f, 0.10f, 0.22f, 0.38f, 0.55f, 0.88f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(left, top, right, bottom, paint)

        // Second axis of the curl: the page also lifts mid-height and settles
        // again at the near (bottom) edge.
        paint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(
                scaleAlpha(crestTint, 0.06f * strength),
                0x00000000,
                scaleAlpha(shadeTint, 0.07f * strength)
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(left, top, right, bottom, paint)

        paint.shader = null
        canvas.restore()
        paint.alpha = 255
    }

    /**
     * 2. Realistic smartphone / hand overhead cast shadow.
     *
     * The whole point of a homework photo is that a person is holding a phone
     * *above* the notebook, so their hand and the phone body occlude the lamp
     * and drop a soft, wide, translucent shadow into the bottom-right of frame.
     *
     * Every layer is a gradient with no hard stop — two concentric radial
     * penumbrae standing in for a heavy blur, one soft band creeping up from the
     * bottom edge for the phone body, one falloff from the right edge for the
     * hand wrapping the grip. Only painted when `shadowLighting > 0.2f`, because
     * below that the shot reads as tripod-mounted and a cast shadow would look
     * fake.
     */
    private fun drawOverheadPhoneShadow(
        canvas: Canvas,
        width: Int,
        height: Int,
        preset: PhotoFilterPreset,
        lighting: Float,
        paint: Paint
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val strength = ((lighting - 0.2f) / 0.8f).coerceIn(0f, 1f)
        if (strength <= 0.01f) return

        // Shadows carry the colour of the ambient light around them: almost
        // colourless under a street lamp, faintly blue by a window.
        val tint = when (preset) {
            PhotoFilterPreset.NIGHT_STUDY -> 0xFF0C0804.toInt()
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0xFF121722.toInt()
            PhotoFilterPreset.DESK_PHOTO -> 0xFF171008.toInt()
            PhotoFilterPreset.SCAN_ENHANCED -> 0xFF14161A.toInt()
            PhotoFilterPreset.NONE -> 0xFF14161A.toInt()
        }

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.colorFilter = null
        paint.alpha = 255

        // Penumbra: two concentric wide ellipses, the outer one twice as broad
        // and half as dense, so no penumbra edge is ever visible.
        for (pass in 0 until 2) {
            val growRadius = pass * 0.18f
            val centerY = h * (1.04f + pass * 0.06f)
            val radius = max(w, h) * (0.58f + growRadius)
            paint.shader = RadialGradient(
                w * 0.82f, centerY, radius,
                intArrayOf(
                    scaleAlpha(tint, (0.26f / (pass + 1)) * strength),
                    scaleAlpha(tint, (0.11f / (pass + 1)) * strength),
                    0x00000000
                ),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)
        }

        // The phone body itself: a soft, slightly rotated band rising off the
        // bottom edge, as if the shutter finger is at the bottom-right.
        val lift = 0.26f * (0.45f + strength * 0.55f)
        val bandTop = h * (1f - lift)
        paint.shader = LinearGradient(
            0f, h, w * 0.18f, bandTop,
            intArrayOf(
                scaleAlpha(tint, 0.20f * strength),
                scaleAlpha(tint, 0.09f * strength),
                0x00000000
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        val band = Path()
        band.moveTo(-w * 0.04f, h * 1.01f)
        band.lineTo(w * 1.04f, h * 1.01f)
        band.lineTo(w * 1.04f, bandTop + h * 0.10f)
        band.lineTo(-w * 0.04f, bandTop)
        band.close()
        canvas.drawPath(band, paint)

        // The hand wrapping the phone: falloff from the right edge.
        paint.shader = LinearGradient(
            w, 0f, w * 0.86f, h * 0.55f,
            scaleAlpha(tint, 0.13f * strength),
            0x00000000,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(w * 0.74f, 0f, w, h, paint)

        paint.shader = null
        paint.alpha = 255
    }

    /**
     * 3a. Multi-pass ambient-occlusion contact shadow.
     *
     * A real sheet touches the desk along its shaded bottom/right edges and
     * floats a few millimetres everywhere else. That is *not* the same thing as
     * the wide free drop shadow painted earlier: this is the tight, dark line
     * of contact that makes the paper read as lying on the wood instead of
     * hovering above it.
     *
     * Three stroke passes with growing width and falling alpha approximate the
     * blur of an occluded contact region, all offset outward from the bottom and
     * right edges and drawn *before* the paper so the inner half hides under it.
     *
     * Both edges are the *curved* [PageGeometry] boundary sub-paths, so the
     * contact line dips into the spine groove and rides up over the lifted
     * outer corner exactly where the mesh put the paper.
     */
    private fun drawPaperContactOcclusion(
        canvas: Canvas,
        geom: PageGeometry,
        preset: PhotoFilterPreset,
        lighting: Float,
        keystone: Float,
        paint: Paint
    ) {
        val strength = (0.32f + lighting * 0.68f).coerceIn(0f, 1f)
        if (strength <= 0.01f) return

        val tint = when (preset) {
            PhotoFilterPreset.NIGHT_STUDY -> 0xFF100C07.toInt()
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0xFF161C26.toInt()
            PhotoFilterPreset.DESK_PHOTO -> 0xFF1E160D.toInt()
            PhotoFilterPreset.SCAN_ENHANCED -> 0xFF1C1F24.toInt()
            PhotoFilterPreset.NONE -> 0xFF1C1F24.toInt()
        }

        // How far the paper is assumed to sit off the desk: a strong keystone
        // means the camera is low and near, so the contact band is wider.
        val offsetUnit = geom.bounds.width() * (0.004f + keystone * 0.012f)

        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.BUTT
        paint.shader = null
        paint.colorFilter = null
        paint.color = tint

        val passes = 3
        for (i in 0 until passes) {
            val offset = offsetUnit * (1f + i * 2.1f)
            paint.strokeWidth = 1.3f + i * 3.4f
            paint.alpha = ((0.46f * 255f * strength) / (i * 1.15f + 1f))
                .toInt().coerceIn(0, 255)

            // Bottom edge: the heaviest contact, offset almost straight down.
            canvas.save()
            canvas.translate(offset * 0.45f, offset)
            canvas.drawPath(geom.bottomEdge, paint)
            canvas.restore()

            // Right edge: offset outward, a little lighter than the bottom.
            canvas.save()
            canvas.translate(offset, offset * 0.45f)
            canvas.drawPath(geom.rightEdge, paint)
            canvas.restore()
        }

        // A denser pool right at the true bottom-right corner — the vertex the
        // mesh actually curled, not the flat quad corner — where the lifted
        // corner lets more occlusion through.
        paint.style = Paint.Style.FILL
        val poolRadius = offsetUnit * 5.5f + 1f
        paint.shader = RadialGradient(
            geom.bottomRightX, geom.bottomRightY, poolRadius,
            scaleAlpha(tint, 0.34f * strength),
            0x00000000,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(geom.bottomRightX, geom.bottomRightY, poolRadius, paint)
        paint.shader = null

        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    /**
     * 3b. Paper-edge specular rim.
     *
     * The cut edge of a sheet is a few tenths of a millimetre of raw fibre that
     * catches the key light: a razor-thin `1.2px` warm/white line along the lit
     * top and left edges is what makes the paper look like an object with
     * thickness instead of a pasted rectangle.
     *
     * The shaded bottom/right edges get the opposite treatment — a sub-pixel
     * dark line standing in for the shadowed cut edge — which pairs with the
     * occlusion pass into a believable bevel.
     *
     * All four edges are stroked along the curved [PageGeometry] boundary, so
     * the rim travels the exact 3D silhouette of the page (down the spine roll,
     * up over the arch, around the lifted corner) rather than a straight quad.
     */
    private fun drawPaperEdgeSpecularRim(
        canvas: Canvas,
        geom: PageGeometry,
        preset: PhotoFilterPreset,
        lighting: Float,
        paint: Paint
    ) {
        val strength = (0.35f + lighting * 0.65f).coerceIn(0f, 1f)
        if (strength <= 0.01f) return

        // Tungsten paper edges are cream, daylight edges are paper-white.
        val rim = when (preset) {
            PhotoFilterPreset.NIGHT_STUDY -> 0xFFFFEFCE.toInt()
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0xFFF3F8FF.toInt()
            PhotoFilterPreset.DESK_PHOTO -> 0xFFFFFAF0.toInt()
            PhotoFilterPreset.SCAN_ENHANCED -> 0xFFFFFFFF.toInt()
            PhotoFilterPreset.NONE -> 0xFFFFFFFF.toInt()
        }

        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.BUTT
        paint.shader = null
        paint.colorFilter = null

        // Lit top edge: strongest specular of the whole sheet, exactly 1.2px.
        paint.color = rim
        paint.strokeWidth = 1.2f
        paint.alpha = (150f * strength + 40f).toInt().coerceIn(0, 255)
        canvas.drawPath(geom.topEdge, paint)

        // Lit left edge: same light, a slightly wider grazing angle.
        paint.alpha = (110f * strength + 30f).toInt().coerceIn(0, 255)
        canvas.drawPath(geom.leftEdge, paint)

        // Shaded bottom/right: a dark hairline instead of a highlight, which is
        // what an unlit cut edge looks like against a lit surface.
        paint.color = 0xFF33291E.toInt()
        paint.strokeWidth = 1.0f
        paint.alpha = (70f * strength + 18f).toInt().coerceIn(0, 255)
        canvas.drawPath(geom.bottomEdge, paint)
        canvas.drawPath(geom.rightEdge, paint)

        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    // =====================================================================
    // Sensor grain, crease, wear
    // =====================================================================

    /**
     * Deterministic ISO speckle. Dots are painted as tiny 1–2px rects; at
     * 1800–4500 of them this is orders of magnitude cheaper than a per-pixel
     * loop and reads identically at viewing size.
     *
     * Real CMOS sensors produce two different noises and both are needed for a
     * convincing photo:
     *
     * - **Luminance grain** (white + near-black speckle) — present on every
     *   preset, this is the photon shot noise the eye reads as "grain".
     * - **Chroma speckle** — tiny reddish-amber and blue-violet dots, only on
     *   the three real-photo presets and at low alpha. Colour noise is worst
     *   where the signal is weakest, so dots are accepted with a probability
     *   proportional to how dark that part of the frame is: the key light comes
     *   from the upper-left, so the lower-right corner collects noticeably more
     *   of them. [PhotoFilterPreset.NIGHT_STUDY] pushes the sensor hardest and
     *   gets roughly 1.7x the chroma density, plus rare magenta blotches.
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

        // A scanner enforces more light than a phone sensor can clean up. A
        // lamp-lit night shot is the noisiest of all: the sensor is pushed to a
        // high ISO, so grain reads about 15% stronger than a daylight desk shot.
        val density = when (preset) {
            PhotoFilterPreset.DESK_PHOTO -> 1.00f
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.85f
            PhotoFilterPreset.NIGHT_STUDY -> 1.15f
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

        // --- Chroma noise: the colour half of the CMOS signature ----------
        // Only real photographs get it; a flat scan and a clean export have no
        // sensor to speak of.
        val chromaBoost = when (preset) {
            PhotoFilterPreset.NIGHT_STUDY -> 1.70f
            PhotoFilterPreset.DESK_PHOTO -> 1.00f
            PhotoFilterPreset.NATURAL_DAYLIGHT -> 0.72f
            PhotoFilterPreset.SCAN_ENHANCED -> 0f
            PhotoFilterPreset.NONE -> 0f
        }

        if (chromaBoost > 0f) {
            val dots = (240f + grain * 760f * chromaBoost).toInt().coerceIn(90, 1600)

            // Reddish-amber and blue-violet: the two axes a Bayer demosaic gets
            // wrong first when the signal runs out.
            val warmChroma = 0xFFC2682C.toInt()
            val coolChroma = 0xFF3B3488.toInt()
            val magentaChroma = 0xFF8E3157.toInt()

            for (i in 0 until dots) {
                val x = rng.nextFloat() * w
                val y = rng.nextFloat() * h
                val nx = x / w
                val ny = y / h

                // Luminance proxy for this point: the lamp sits upper-left, so
                // bright is up-left and dark is down-right. No pixel reads —
                // the composition's own light rig is already known.
                val lit = (1f - nx) * 0.45f + (1f - ny) * 0.55f
                val shadowWeight = (0.20f + 0.80f * (1f - lit)).coerceIn(0f, 1f)

                // Reject in bright areas: colour noise hides in the shadows.
                if (rng.nextFloat() > shadowWeight) continue

                val roll = rng.nextFloat()
                paint.color = when {
                    roll < 0.48f -> warmChroma
                    roll < 0.90f -> coolChroma
                    preset == PhotoFilterPreset.NIGHT_STUDY -> magentaChroma
                    else -> warmChroma
                }

                // Deliberately faint: at alpha ~10-40 these read as sensor noise
                // at 100% zoom and vanish into clean paper at fit-to-screen.
                paint.alpha = ((8f + grain * 18f) * chromaBoost * (0.55f + 0.45f * shadowWeight))
                    .toInt().coerceIn(0, 60)

                val s = if (rng.nextFloat() < 0.86f) 1f else 2f
                canvas.drawRect(x, y, x + s, y + s, paint)
            }
        }

        paint.alpha = 255
    }

    // =====================================================================
    // Optical depth of field (phone lens, f/1.8)
    // =====================================================================

    /**
     * Real smartphone depth of field.
     *
     * A phone is focused on the middle of the sheet. With a wide f/1.8 lens held
     * at an angle, the far top edge of the paper and the near bottom edge both
     * sit outside the focal plane and go slightly soft, while the centre stays
     * razor sharp. That asymmetry is one of the strongest "this is a photo, not
     * a render" cues, and no amount of grain fakes it.
     *
     * The blur itself is a `1/3` bilinear downscale followed by an upscale —
     * two `createScaledBitmap` calls, well under 10ms for a full A4 frame on
     * CPU, no RenderScript, no stack blur, no per-pixel loop. The soft copy is
     * then composited back through a vertical alpha mask so only the far top
     * 18% and near bottom 14% of frame are affected.
     *
     * Both temporary bitmaps are recycled before returning, and [composed] is
     * only ever read — the canvas it owns is what gets written.
     */
    private fun applyOpticalDepthOfField(
        canvas: Canvas,
        composed: Bitmap,
        paint: Paint
    ) {
        val width = composed.width
        val height = composed.height
        if (width < 48 || height < 48) return

        val smallWidth = max(1, width / 3)
        val smallHeight = max(1, height / 3)

        // Downscale then upscale: the bilinear round trip *is* the blur.
        val small = Bitmap.createScaledBitmap(composed, smallWidth, smallHeight, true)
        var softOrNull: Bitmap? = null
        try {
            val soft = Bitmap.createScaledBitmap(small, width, height, true)
            softOrNull = soft

            blendSoftFocusBand(
                canvas = canvas,
                soft = soft,
                width = width,
                height = height,
                bandTop = 0f,
                bandBottom = height * DOF_TOP_BAND,
                farEdge = true,
                paint = paint
            )
            blendSoftFocusBand(
                canvas = canvas,
                soft = soft,
                width = width,
                height = height,
                bandTop = height * (1f - DOF_BOTTOM_BAND),
                bandBottom = height.toFloat(),
                farEdge = false,
                paint = paint
            )
        } finally {
            if (!small.isRecycled) small.recycle()
            val soft = softOrNull
            if (soft != null && soft !== small && soft !== composed && !soft.isRecycled) {
                soft.recycle()
            }
        }
    }

    /**
     * Composites [soft] into one horizontal band of [canvas] through a smooth
     * vertical alpha mask that ramps `0 -> 115`, strongest at the frame edge and
     * completely gone by the edge of the sharp focal plane.
     *
     * The mask is a [PorterDuff.Mode.DST_IN] gradient inside a saved layer, which
     * gives per-pixel alpha falloff with a single `drawRect` — no mask bitmap, no
     * allocation.
     */
    private fun blendSoftFocusBand(
        canvas: Canvas,
        soft: Bitmap,
        width: Int,
        height: Int,
        bandTop: Float,
        bandBottom: Float,
        farEdge: Boolean,
        paint: Paint
    ) {
        if (bandBottom - bandTop <= 0.5f) return
        val w = width.toFloat()
        val h = height.toFloat()

        canvas.save()
        canvas.clipRect(0f, bandTop, w, bandBottom)
        canvas.saveLayer(0f, bandTop, w, bandBottom, null)

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.colorFilter = null
        paint.isFilterBitmap = true
        paint.isAntiAlias = true
        paint.alpha = 255
        canvas.drawBitmap(soft, null, RectF(0f, 0f, w, h), paint)

        // Lens defocus falloff. `0 -> 115` alpha, densely packed near the frame
        // edge and feathering out well before the sharp middle of the sheet.
        paint.xfermode = DST_IN
        paint.shader = LinearGradient(
            0f, bandTop, 0f, bandBottom,
            if (farEdge) {
                intArrayOf(DOF_ALPHA_EDGE, DOF_ALPHA_MID, DOF_ALPHA_LOW, 0x00FFFFFF)
            } else {
                intArrayOf(0x00FFFFFF, DOF_ALPHA_LOW, DOF_ALPHA_MID, DOF_ALPHA_EDGE)
            },
            floatArrayOf(0f, 0.30f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, bandTop, w, bandBottom, paint)
        paint.shader = null
        paint.xfermode = null

        canvas.restore()
        canvas.restore()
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

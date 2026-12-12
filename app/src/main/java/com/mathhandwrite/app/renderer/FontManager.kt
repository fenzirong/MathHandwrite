package com.mathhandwrite.app.renderer

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.net.Uri
import android.os.Build
import android.util.Log
import com.mathhandwrite.app.model.HandwritingFont
import com.mathhandwrite.app.model.RenderConfig
import java.io.File
import java.io.FileOutputStream

/**
 * A handwriting font pair: the [primary] face that carries the "handwriting"
 * look (Latin glyphs, digits, operators) plus the [cjkFallback] face that
 * supplies Chinese glyphs.
 *
 * The renderer keeps both references alive because Android's implicit system
 * fallback silently swaps missing CJK glyphs for the *printed* Noto Sans CJK
 * face, which instantly destroys the handwritten illusion. Callers that draw
 * glyph-by-glyph (see [MathLayoutEngine] and `HandwritingRenderer`) switch
 * `Paint.typeface` to [cjkFallback] per character so Chinese always comes from
 * a handwriting font, on every API level.
 */
data class HandwritingTypefaces(
    val primary: Typeface,
    val cjkFallback: Typeface
)

/**
 * Resolves and caches [Typeface] instances for the handwriting renderer.
 *
 * Two sources are supported:
 *  - Bundled assets under `assets/fonts/<assetFileName>` (see [HandwritingFont]).
 *  - A user-imported `.ttf` / `.otf` file copied into `filesDir/fonts/` by
 *    [importCustomFont] and referenced through `RenderConfig.customFontPath`.
 *
 * Every lookup is defensive: a missing or corrupt font file never throws, it
 * silently falls back to another handwriting asset or to [Typeface.SERIF] so
 * rendering can always complete.
 */
class FontManager(private val context: Context) {

    /** Cache of asset-backed typefaces, keyed by asset file name. */
    private val typefaceCache = mutableMapOf<String, Typeface>()

    /** Cache of file-backed typefaces, keyed by absolute path + last modified. */
    private val fileTypefaceCache = mutableMapOf<String, Typeface>()

    /** Cache of composite (primary + CJK) typefaces, keyed by the asset pair. */
    private val compositeCache = mutableMapOf<String, Typeface>()

    /**
     * Returns the [Typeface] that matches [config]'s font choice.
     *
     * Kept for backward compatibility: it is exactly
     * `getTypefaces(config).primary`. New code should call [getTypefaces] so it
     * also receives the CJK fallback face and can perform explicit per-glyph
     * switching.
     */
    fun getTypeface(config: RenderConfig): Typeface = getTypefaces(config).primary

    /**
     * Returns the primary handwriting face for [config] together with the CJK
     * fallback face that must be used for Chinese glyphs.
     *
     * Resolution order:
     *  1. `cjkFallback` -> `config.font.cjkFallbackAsset` (default
     *     `"StudentHand-Regular.ttf"`), degrading through the other bundled
     *     handwriting CJK assets and finally [Typeface.SERIF].
     *  2. `primary` -> for [HandwritingFont.CUSTOM] `config.customFontPath`
     *     when that file exists; otherwise the family's bundled
     *     `assetFileName`.
     *  3. Any unresolved primary degrades to `cjkFallback`, so Chinese text is
     *     never rendered with a printed system face.
     *
     * On API 29+ a genuine composite [Typeface] (primary family + CJK custom
     * fallback) is built when possible, giving Android's own text stack the
     * right fallback for glyphs we cannot intercept individually. The returned
     * pair is still `(primary, cjkFallback)` so API 26–28 and custom file fonts
     * keep working through explicit per-glyph switching.
     */
    fun getTypefaces(config: RenderConfig): HandwritingTypefaces {
        val family = config.font
        val cjkFallback = resolveCjkFallback(family)

        val primaryAsset: String?
        val primary: Typeface
        if (family == HandwritingFont.CUSTOM) {
            primaryAsset = null
            val path = config.customFontPath
            val fromFile = if (!path.isNullOrBlank()) loadFromFile(path) else null
            // A custom request without a usable file degrades to the default
            // handwriting family rather than to a plain serif.
            primary = fromFile ?: cjkFallback
        } else {
            primaryAsset = family.assetFileName
            val fromAsset = primaryAsset?.let { loadFromAsset(it) }
            primary = fromAsset ?: cjkFallback
        }

        if (primary === cjkFallback) {
            // One face already covers everything we have; nothing to compose.
            return HandwritingTypefaces(primary, cjkFallback)
        }

        val declaredFallback = family.cjkFallbackAsset ?: DEFAULT_CJK_ASSET
        val composite = if (primaryAsset != null && primaryAsset != declaredFallback) {
            buildComposite(primaryAsset, declaredFallback)
        } else {
            null
        }

        return HandwritingTypefaces(primary = composite ?: primary, cjkFallback = cjkFallback)
    }

    /**
     * Copies a user-picked font file into app-private storage.
     *
     * @param uri content URI from `ActivityResultContracts.OpenDocument` (or
     *        `GetContent`). `.ttf`, `.otf`, `.ttc` and extension-less binary
     *        font streams are all accepted; the destination extension is
     *        normalised to `.ttf` because [Typeface.createFromFile] sniffs the
     *        actual container format itself.
     * @return absolute path of the copied file, or `null` when the copy failed
     *         or the source stream was empty.
     */
    fun importCustomFont(uri: Uri): String? {
        val dir = File(context.filesDir, "fonts")
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "Unable to create font directory: ${dir.absolutePath}")
            return null
        }

        val target = File(dir, "custom_${System.currentTimeMillis()}.ttf")
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            var copied = 0L
            input.use { source ->
                FileOutputStream(target).use { sink ->
                    copied = source.copyTo(sink)
                }
            }
            if (copied <= 0L) {
                target.delete()
                return null
            }
            // Validate immediately so a corrupt pick fails here, not at draw time.
            val probe = Typeface.createFromFile(target)
            fileTypefaceCache["${target.absolutePath}@${target.lastModified()}"] = probe
            target.absolutePath
        } catch (t: Throwable) {
            Log.w(TAG, "importCustomFont failed for $uri", t)
            target.delete()
            null
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Builds a single [Typeface] whose primary family is `fonts/[primaryAsset]`
     * and whose Android-level fallback family is `fonts/[fallbackAsset]`.
     *
     * Only meaningful from API 29 ([Typeface.CustomFallbackBuilder]) and only
     * for asset-backed pairs — a user-imported file cannot be turned into a
     * [Font] without a file-descriptor dance, so custom fonts rely on the
     * renderer's per-glyph switching instead. Any failure is swallowed: the
     * caller still receives two separate faces and switches per glyph.
     */
    private fun buildComposite(primaryAsset: String, fallbackAsset: String): Typeface? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val key = "$primaryAsset|$fallbackAsset"
        compositeCache[key]?.let { return it }
        return runCatching {
            val primaryFamily = FontFamily.Builder(
                Font.Builder(context.assets, "fonts/$primaryAsset").build()
            ).build()
            val fallbackFamily = FontFamily.Builder(
                Font.Builder(context.assets, "fonts/$fallbackAsset").build()
            ).build()
            Typeface.CustomFallbackBuilder(primaryFamily)
                .addCustomFallback(fallbackFamily)
                .build()
        }.onSuccess { compositeCache[key] = it }
            .getOrElse { t ->
                Log.w(TAG, "Composite typeface unavailable for $key", t)
                null
            }
    }

    /**
     * Resolves the CJK face used for Chinese glyphs, walking the bundled
     * handwriting assets before giving up on [Typeface.SERIF].
     */
    private fun resolveCjkFallback(family: HandwritingFont): Typeface {
        val declared = family.cjkFallbackAsset ?: DEFAULT_CJK_ASSET
        for (candidate in cjkFallbackChain(declared)) {
            loadFromAsset(candidate)?.let { return it }
        }
        Log.w(TAG, "No handwriting CJK asset readable; using Typeface.SERIF")
        return Typeface.SERIF
    }

    /**
     * Ordered, duplicate-free list of CJK assets to try: the family's declared
     * fallback first, then the other shipped handwriting faces.
     */
    private fun cjkFallbackChain(declared: String): List<String> =
        listOf(declared, DEFAULT_CJK_ASSET, SECONDARY_CJK_ASSET, TERTIARY_CJK_ASSET)
            .filter { it.isNotBlank() }
            .distinct()

    private fun loadFromAsset(assetFileName: String): Typeface? {
        typefaceCache[assetFileName]?.let { return it }
        return try {
            Typeface.createFromAsset(context.assets, "fonts/$assetFileName")
                .also { typefaceCache[assetFileName] = it }
        } catch (t: Throwable) {
            Log.w(TAG, "Missing or unreadable asset font: fonts/$assetFileName", t)
            null
        }
    }

    private fun loadFromFile(path: String): Typeface? {
        return try {
            val file = File(path)
            if (!file.isFile || !file.canRead() || file.length() <= 0L) return null
            val key = "${file.absolutePath}@${file.lastModified()}"
            fileTypefaceCache[key]?.let { return it }
            Typeface.createFromFile(file).also { fileTypefaceCache[key] = it }
        } catch (t: Throwable) {
            Log.w(TAG, "Unreadable custom font: $path", t)
            null
        }
    }

    private companion object {
        const val TAG = "FontManager"

        /** Default handwriting CJK face; also the enum's default fallback. */
        const val DEFAULT_CJK_ASSET = "StudentHand-Regular.ttf"

        /** Second-choice handwriting CJK face (fluent running hand). */
        const val SECONDARY_CJK_ASSET = "LongCang-Regular.ttf"

        /** Third-choice handwriting CJK face (neat hard-pen hand). */
        const val TERTIARY_CJK_ASSET = "JasonHandwriting-Regular.ttf"
    }
}

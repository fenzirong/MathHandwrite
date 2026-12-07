package com.mathhandwrite.app.renderer

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import com.mathhandwrite.app.model.HandwritingFont
import com.mathhandwrite.app.model.RenderConfig
import java.io.File
import java.io.FileOutputStream

/**
 * Resolves and caches [Typeface] instances for the handwriting renderer.
 *
 * Two sources are supported:
 *  - Bundled assets under `assets/fonts/<assetFileName>` (see [HandwritingFont]).
 *  - A user-imported `.ttf` / `.otf` file copied into `filesDir/fonts/` by
 *    [importCustomFont] and referenced through `RenderConfig.customFontPath`.
 *
 * Every lookup is defensive: a missing or corrupt font file never throws, it
 * silently falls back to [Typeface.SERIF] so rendering can always complete.
 */
class FontManager(private val context: Context) {

    /** Cache of asset-backed typefaces, keyed by asset file name. */
    private val typefaceCache = mutableMapOf<String, Typeface>()

    /** Cache of file-backed typefaces, keyed by absolute path + last modified. */
    private val fileTypefaceCache = mutableMapOf<String, Typeface>()

    /**
     * Returns the [Typeface] that matches [config]'s font choice.
     *
     * Resolution order:
     *  1. `CUSTOM` -> `config.customFontPath` when that file exists on disk.
     *  2. Any family with a non-null `assetFileName` -> bundled asset font.
     *  3. Fallback -> [Typeface.SERIF].
     */
    fun getTypeface(config: RenderConfig): Typeface {
        val family = config.font

        if (family == HandwritingFont.CUSTOM) {
            val path = config.customFontPath
            if (!path.isNullOrBlank()) {
                loadFromFile(path)?.let { return it }
            }
            // A custom request without a usable file degrades to the default
            // handwriting family rather than to a plain serif when one exists.
            val fallbackAsset = HandwritingFont.CHINESE_HAND.assetFileName
            if (fallbackAsset != null) {
                loadFromAsset(fallbackAsset)?.let { return it }
            }
            return Typeface.SERIF
        }

        val assetName = family.assetFileName
        if (assetName != null) {
            loadFromAsset(assetName)?.let { return it }
        }
        return Typeface.SERIF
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
    }
}

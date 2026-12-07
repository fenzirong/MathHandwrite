package com.mathhandwrite.app.renderer

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.mathhandwrite.app.model.RenderedPage
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Persists and shares the PNG pages produced by [HandwritingRenderer].
 *
 * Two delivery paths:
 *  - [savePagesToGallery] writes into the shared Pictures collection through
 *    `MediaStore.Images.Media`, which needs no storage permission on API 29+
 *    and falls back to a plain `File` write plus a media insert on API 26-28.
 *  - [createShareIntent] stages copies under `cacheDir/shared_pages/` and hands
 *    them out as `content://` URIs via the app's `FileProvider`, so the
 *    receiving app never needs direct filesystem access.
 */
object HandwritingExporter {

    /** Sub-folder created under `Pictures/` for exported pages. */
    private const val ALBUM_NAME = "MathHandwrite"

    /** MIME type used both for MediaStore rows and share intents. */
    private const val MIME_PNG = "image/png"

    /**
     * Saves every page as a PNG in `Pictures/MathHandwrite`.
     *
     * @param baseName filename prefix; each page becomes `<baseName>_1.png`,
     *        `<baseName>_2.png`, … A single-page document drops the index.
     * @return [Result.success] with the inserted URIs in page order, or
     *         [Result.failure] describing the first I/O or MediaStore error.
     */
    fun savePagesToGallery(
        context: Context,
        pages: List<RenderedPage>,
        baseName: String = "MathHandwrite"
    ): Result<List<Uri>> {
        if (pages.isEmpty()) return Result.success(emptyList())

        val safeBase = baseName.ifBlank { "MathHandwrite" }
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
        val ordered = pages.sortedBy { it.pageIndex }
        val single = ordered.size == 1

        val saved = ArrayList<Uri>(ordered.size)
        return try {
            for (page in ordered) {
                val fileName = if (single) {
                    "$safeBase.png"
                } else {
                    "${safeBase}_${page.pageIndex + 1}.png"
                }
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    insertViaMediaStore(context, page, fileName)
                } else {
                    writeToLegacyPictures(context, page, fileName)
                }
                saved.add(uri)
            }
            Result.success(saved)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Stages PNG copies in `cacheDir/shared_pages/` and returns a ready-to-send
     * intent: [Intent.ACTION_SEND] for one page, [Intent.ACTION_SEND_MULTIPLE]
     * for several.
     *
     * @throws IllegalStateException when no page could be written. Callers that
     *         prefer a soft failure can wrap the call in `runCatching`.
     */
    fun createShareIntent(context: Context, pages: List<RenderedPage>): Intent {
        require(pages.isNotEmpty()) { "createShareIntent requires at least one page" }

        val shareDir = File(context.cacheDir, "shared_pages")
        if (!shareDir.exists() && !shareDir.mkdirs()) {
            throw IllegalStateException("Unable to create ${shareDir.absolutePath}")
        }
        // Clear stale exports so the cache cannot grow without bound.
        shareDir.listFiles()?.forEach { stale ->
            if (stale.isFile && stale.name.endsWith(".png", ignoreCase = true)) stale.delete()
        }

        val authority = "${context.packageName}.fileprovider"
        val ordered = pages.sortedBy { it.pageIndex }
        val uris = ArrayList<Uri>(ordered.size)

        for (page in ordered) {
            val file = File(shareDir, "page_${page.pageIndex + 1}.png")
            FileOutputStream(file).use { out ->
                writePng(page.bitmap, out)
            }
            uris.add(FileProvider.getUriForFile(context, authority, file))
        }

        return if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = MIME_PNG
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = MIME_PNG
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    // ------------------------------------------------------------------
    // API 29+ : scoped storage via MediaStore
    // ------------------------------------------------------------------

    private fun insertViaMediaStore(
        context: Context,
        page: RenderedPage,
        fileName: String
    ): Uri {
        val resolver = context.contentResolver
        val relativePath = Environment.DIRECTORY_PICTURES + "/" + ALBUM_NAME

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, MIME_PNG)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore rejected $fileName")

        try {
            val stream = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("No output stream for $fileName")
            stream.use { out -> writePng(page.bitmap, out) }

            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (t: Throwable) {
            // Roll back the half-written row so the gallery stays clean.
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    // ------------------------------------------------------------------
    // API 26-28 : direct Pictures directory write + media insert
    // ------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun writeToLegacyPictures(
        context: Context,
        page: RenderedPage,
        fileName: String
    ): Uri {
        val pictures = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val dir = File(pictures, ALBUM_NAME)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("Unable to create ${dir.absolutePath}")
        }

        val file = File(dir, fileName)
        FileOutputStream(file).use { out ->
            writePng(page.bitmap, out)
        }

        // Register with MediaStore so the file shows up in the gallery app.
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, MIME_PNG)
            put(MediaStore.Images.Media.DATA, file.absolutePath)
        }
        context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)

        return Uri.fromFile(file)
    }

    // ------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------

    private fun writePng(bitmap: Bitmap, out: OutputStream) {
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
            throw IllegalStateException("PNG encode failed")
        }
        out.flush()
    }
}

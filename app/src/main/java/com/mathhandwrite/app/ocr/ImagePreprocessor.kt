package com.mathhandwrite.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 图像预处理：把相机原图安全地读进内存，并编码成可上传的 base64 JPEG。
 *
 * 设计重点是 **不 OOM**：先用 `inJustDecodeBounds = true` 只读尺寸，
 * 算出合适的 `inSampleSize` 再真正解码，最后按 [maxDimension] 二次缩放。
 * 只依赖 Android 框架自带的 `android.media.ExifInterface`，不引入额外库。
 */
object ImagePreprocessor {

    /** 单边最大像素的兜底上限，防止调用方传入离谱值。 */
    private const val HARD_LIMIT_DIMENSION = 6144

    /**
     * 从 [uri] 解码一张长边不超过 [maxDimension] 的 [Bitmap]。
     *
     * @return 解码失败（文件丢失、格式不支持、权限异常）时返回 `null`。
     */
    fun loadScaledBitmap(
        context: Context,
        uri: Uri,
        maxDimension: Int = 1920
    ): Bitmap? {
        val target = maxDimension.coerceIn(1, HARD_LIMIT_DIMENSION)
        return runCatching {
            // 第一遍：只读尺寸，不分配像素内存。
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val opened = openStream(context, uri) ?: return null
            opened.use { stream -> BitmapFactory.decodeStream(stream, null, bounds) }

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            // 第二遍：按采样率真正解码。
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(
                    bounds.outWidth,
                    bounds.outHeight,
                    target
                )
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
            }
            val decoded = openStream(context, uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            } ?: return null

            val oriented = applyExifOrientation(context, uri, decoded)
            scaleDownToFit(oriented, target)
        }.getOrNull()
    }

    /**
     * 把 [bitmap] 编码为 base64 JPEG 字符串（[Base64.NO_WRAP]，可直接放进 data URI）。
     *
     * @param quality JPEG 质量，取值会被夹到 1..100。
     */
    fun bitmapToBase64Jpeg(bitmap: Bitmap, quality: Int = 88): String {
        val safeQuality = quality.coerceIn(1, 100)
        val output = ByteArrayOutputStream(estimateJpegBytes(bitmap, safeQuality))
        runCatching { bitmap.compress(Bitmap.CompressFormat.JPEG, safeQuality, output) }
        return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
    }

    // -----------------------------------------------------------------------
    // internals
    // -----------------------------------------------------------------------

    private fun openStream(context: Context, uri: Uri): InputStream? =
        runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()

    /**
     * 计算 2 的幂次采样率：保证解码后的长边仍 >= 目标尺寸，
     * 余下的缩放交给 [scaleDownToFit]。
     */
    private fun calculateInSampleSize(
        width: Int,
        height: Int,
        maxDimension: Int
    ): Int {
        var sampleSize = 1
        var longest = maxOf(width, height)
        while (longest / 2 >= maxDimension) {
            longest /= 2
            sampleSize *= 2
        }
        return sampleSize
    }

    /** 若长边仍超过 [maxDimension]，等比缩小；否则原样返回（不做无意义复制）。 */
    private fun scaleDownToFit(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxDimension) return bitmap

        val ratio = maxDimension.toFloat() / longest.toFloat()
        val targetWidth = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)

        return runCatching {
            val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
            if (scaled !== bitmap) bitmap.recycle()
            scaled
        }.getOrDefault(bitmap)
    }

    /**
     * 按 EXIF 方向把图片摆正。手写笔记常被竖着拍，
     * 方向不纠正会明显拉低识别率。
     */
    private fun applyExifOrientation(
        context: Context,
        uri: Uri,
        bitmap: Bitmap
    ): Bitmap {
        val degrees = runCatching {
            openStream(context, uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (
                    exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                ) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)

        if (degrees == 0f) return bitmap

        return runCatching {
            val matrix = Matrix().apply { postRotate(degrees) }
            val rotated = Bitmap.createBitmap(
                bitmap,
                0,
                0,
                bitmap.width,
                bitmap.height,
                matrix,
                true
            )
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        }.getOrDefault(bitmap)
    }

    /** 粗估输出缓冲区大小，减少 [ByteArrayOutputStream] 扩容次数。 */
    private fun estimateJpegBytes(bitmap: Bitmap, quality: Int): Int {
        val pixels = bitmap.width.toLong() * bitmap.height.toLong()
        val bytesPerPixel = if (quality >= 80) 0.5 else 0.3
        return (pixels * bytesPerPixel).toInt().coerceIn(64 * 1024, 24 * 1024 * 1024)
    }
}

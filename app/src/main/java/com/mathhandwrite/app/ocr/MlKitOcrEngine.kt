package com.mathhandwrite.app.ocr

import android.content.Context
import android.net.Uri
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.mathhandwrite.app.model.OcrResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 本地离线识别引擎（ML Kit 中文文本识别）。
 *
 * 完全在本机运行、不联网、不上传图片，适合快速扫描印刷体与规整手写体；
 * 复杂公式会退化为纯文本，需要 LaTeX 时请使用 [VisionApiOcrEngine]。
 *
 * 这里用 [suspendCancellableCoroutine] 把 ML Kit 的 `Task<Text>` 桥接成挂起函数，
 * 因此不需要额外引入 play-services-coroutines 依赖。
 */
class MlKitOcrEngine(private val context: Context) {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /**
     * 识别 [uri] 指向的图片。
     *
     * @return 成功时返回 [OcrResult.Success]，失败时返回带中文说明的 [OcrResult.Error]。
     */
    suspend fun recognize(uri: Uri): OcrResult = withContext(Dispatchers.IO) {
        val image = try {
            InputImage.fromFilePath(context, uri)
        } catch (e: Exception) {
            return@withContext OcrResult.Error(
                buildString {
                    append("无法读取所选图片，请重新选择。")
                    e.message?.let { append("（").append(it).append("）") }
                }
            )
        }

        try {
            val text = recognizer.process(image).await()
            val cleaned = postProcess(text.text)
            if (cleaned.isBlank()) {
                OcrResult.Error("未在图片中识别到文字，请调整光线、或让文字占满取景框后重试。")
            } else {
                OcrResult.Success(text = cleaned, engineUsed = ENGINE_NAME)
            }
        } catch (e: Exception) {
            OcrResult.Error(
                buildString {
                    append("本地识别失败，请稍后重试。")
                    e.message?.let { append("（").append(it).append("）") }
                }
            )
        }
    }

    /** 释放底层识别器，退出识别页面时可调用。 */
    fun close() {
        runCatching { recognizer.close() }
    }

    // -----------------------------------------------------------------------
    // 文本后处理
    // -----------------------------------------------------------------------

    /**
     * 整理 ML Kit 的原始输出：统一换行符、去掉行尾空白、
     * 把连续空行压成一个，并保证首尾没有多余空行。
     */
    private fun postProcess(raw: String): String {
        if (raw.isBlank()) return ""

        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val builder = StringBuilder(normalized.length)
        var pendingBlankLines = 0

        for (line in normalized.split('\n')) {
            val trimmed = line.trimEnd()
            if (trimmed.isEmpty()) {
                pendingBlankLines++
            } else {
                if (builder.isNotEmpty()) {
                    // 段落之间最多保留一个空行。
                    repeat(pendingBlankLines.coerceAtMost(1)) { builder.append('\n') }
                }
                pendingBlankLines = 0
                builder.append(trimmed).append('\n')
            }
        }

        return builder.toString().trim()
    }

    companion object {
        const val ENGINE_NAME = "ML Kit 本地识别"
    }
}

/**
 * 把 ML Kit 的 [Task] 转成可取消的挂起调用。
 *
 * - 成功：resume 结果值。
 * - 失败：以异常形式抛出，由调用方统一捕获并转成中文提示。
 * - 协程被取消：`addOnCompleteListener` 仍会触发，但 [suspendCancellableCoroutine]
 *   已失效，`resume` 不会重复执行；ML Kit 的 Task 无 cancel 接口，忽略结果即可。
 */
private suspend fun <T> Task<T>.await(): T =
    suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { value ->
            if (continuation.isActive) continuation.resume(value)
        }
        addOnFailureListener { error ->
            if (continuation.isActive) continuation.resumeWithException(error)
        }
        addOnCanceledListener {
            if (continuation.isActive) {
                continuation.resumeWithException(IllegalStateException("识别任务已取消"))
            }
        }
    }

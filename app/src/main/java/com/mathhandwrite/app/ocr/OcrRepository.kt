package com.mathhandwrite.app.ocr

import android.content.Context
import android.net.Uri
import com.mathhandwrite.app.model.OcrConfig
import com.mathhandwrite.app.model.OcrMode
import com.mathhandwrite.app.model.OcrResult

/**
 * 识别入口：按 [OcrConfig.mode] 把请求分派给对应的引擎。
 *
 * UI 层只需要持有 [OcrRepository] 并传入当前配置，不必关心
 * 底层到底是本地 ML Kit 还是云端视觉模型。
 */
class OcrRepository(private val context: Context) {

    private val mlKitHolder = lazy { MlKitOcrEngine(context) }
    private val mlKitEngine: MlKitOcrEngine by mlKitHolder
    private val visionApiEngine: VisionApiOcrEngine by lazy { VisionApiOcrEngine(context) }

    /**
     * 识别 [uri] 指向的图片。
     *
     * - [OcrMode.OFFLINE_MLKIT]：本地离线识别，不联网。
     * - [OcrMode.AI_VISION_API]：调用 OpenAI 兼容的视觉接口，返回 Markdown + LaTeX。
     *
     * @return 始终返回 [OcrResult]，不会向调用方抛异常。
     */
    suspend fun recognizeImage(uri: Uri, config: OcrConfig): OcrResult {
        return when (config.mode) {
            OcrMode.OFFLINE_MLKIT -> mlKitEngine.recognize(uri)
            OcrMode.AI_VISION_API -> visionApiEngine.recognize(uri, config)
        }
    }

    /** 释放本地识别器占用的资源（仅在确实创建过 ML Kit 引擎时才初始化它）。 */
    fun release() {
        if (mlKitHolder.isInitialized()) mlKitEngine.close()
    }
}

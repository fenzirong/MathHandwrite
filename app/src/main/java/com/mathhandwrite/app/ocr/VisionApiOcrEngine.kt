package com.mathhandwrite.app.ocr

import android.content.Context
import android.net.Uri
import com.mathhandwrite.app.model.OcrConfig
import com.mathhandwrite.app.model.OcrResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * 云端视觉公式识别引擎（OpenAI 兼容 `chat/completions` 接口）。
 *
 * 相比本地 ML Kit，它能读懂手写公式并输出 Markdown + LaTeX，
 * 代价是需要联网和 API Key。支持通义千问 VL、硅基流动、OpenAI、
 * OpenRouter 等任意 OpenAI 兼容端点（见 `VisionApiPreset`）。
 */
class VisionApiOcrEngine(private val context: Context) {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * 识别 [uri] 指向的图片。
     *
     * @return 成功时返回 [OcrResult.Success]（文本为 Markdown + LaTeX），
     *         配置缺失或请求失败时返回带中文说明的 [OcrResult.Error]。
     */
    suspend fun recognize(uri: Uri, config: OcrConfig): OcrResult =
        withContext(Dispatchers.IO) {
            // 1) 配置校验——先给出可操作的提示，避免发一次注定失败的请求。
            validateConfiguration(config)?.let { return@withContext it }

            // 2) 读图 + 缩图 + base64 编码。
            val bitmap = ImagePreprocessor.loadScaledBitmap(context, uri)
                ?: return@withContext OcrResult.Error(
                    "无法读取所选图片，请重新选择或换一张图片重试。"
                )
            val base64 = try {
                ImagePreprocessor.bitmapToBase64Jpeg(bitmap, JPEG_QUALITY)
            } finally {
                runCatching { bitmap.recycle() }
            }
            if (base64.isEmpty()) {
                return@withContext OcrResult.Error("图片编码失败，请换一张图片重试。")
            }

            // 3) 组请求 + 4) 执行并解析。整段包在 try 里，
            //    因为接口地址非法或体积异常时也可能在组包阶段就抛异常。
            try {
                val endpoint = config.apiBaseUrl.trimEnd('/') + COMPLETIONS_PATH
                val payload = buildRequestBody(config, base64)
                val request = Request.Builder()
                    .url(endpoint)
                    .addHeader("Authorization", "Bearer " + config.apiKey.trim())
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "application/json")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyText = response.body?.string().orEmpty()

                    if (!response.isSuccessful) {
                        return@withContext OcrResult.Error(
                            httpErrorMessage(response.code, bodyText)
                        )
                    }
                    if (bodyText.isBlank()) {
                        return@withContext OcrResult.Error(
                            "服务器返回了空响应，请稍后重试或更换模型。"
                        )
                    }

                    val content = extractContent(bodyText)
                        ?: return@withContext OcrResult.Error(
                            "无法解析服务器返回的内容，请确认接口地址与模型名称是否与提供商一致。"
                        )

                    val cleaned = stripCodeFence(content)
                    if (cleaned.isBlank()) {
                        OcrResult.Error("模型没有返回任何文字，请换一张更清晰的图片重试。")
                    } else {
                        OcrResult.Success(
                            text = cleaned,
                            engineUsed = "AI 视觉识别 · " + config.modelName.trim()
                        )
                    }
                }
            } catch (e: SocketTimeoutException) {
                OcrResult.Error(
                    "请求超时（已等待 " + READ_TIMEOUT_SECONDS + " 秒），请检查网络后重试，或换用更快的模型。"
                )
            } catch (e: UnknownHostException) {
                OcrResult.Error("无法连接服务器，请检查网络连接或确认接口地址（apiBaseUrl）填写正确。")
            } catch (e: IllegalArgumentException) {
                // OkHttp 在 URL 非法时抛的是 IllegalArgumentException。
                OcrResult.Error(
                    "接口地址无效，请检查 apiBaseUrl 是否为完整的 http(s) 地址，例如 " +
                        "https://api.siliconflow.cn/v1。"
                )
            } catch (e: IOException) {
                OcrResult.Error(
                    buildString {
                        append("网络请求失败，请检查网络后重试。")
                        e.message?.let { append("（").append(it).append("）") }
                    }
                )
            } catch (e: Exception) {
                OcrResult.Error(
                    buildString {
                        append("识别过程出错，请稍后重试。")
                        e.message?.let { append("（").append(it).append("）") }
                    }
                )
            }
        }

    // -----------------------------------------------------------------------
    // 配置校验
    // -----------------------------------------------------------------------

    /** 配置有问题时返回对应的错误提示；配置齐全返回 `null`。 */
    private fun validateConfiguration(config: OcrConfig): OcrResult.Error? {
        val baseUrl = config.apiBaseUrl.trim()
        if (baseUrl.isEmpty()) {
            return OcrResult.Error(
                "尚未填写接口地址（apiBaseUrl）。请在设置中选择服务商预设，或手动填写类似 " +
                    "https://api.siliconflow.cn/v1 的 OpenAI 兼容地址。"
            )
        }
        if (!baseUrl.startsWith("http://", ignoreCase = true) &&
            !baseUrl.startsWith("https://", ignoreCase = true)
        ) {
            return OcrResult.Error(
                "接口地址格式不正确，需要以 http:// 或 https:// 开头，例如 https://api.openai.com/v1。"
            )
        }
        if (config.apiKey.isBlank()) {
            return OcrResult.Error(
                "尚未填写 API Key。请到设置页填入对应服务商的密钥（通常以 sk- 开头），保存后再识别。"
            )
        }
        if (config.modelName.isBlank()) {
            return OcrResult.Error(
                "尚未填写模型名称。请填写服务商提供的视觉模型，例如 qwen-vl-max、" +
                    "gpt-4o-mini 或 Qwen/Qwen2.5-VL-72B-Instruct。"
            )
        }
        return null
    }

    // -----------------------------------------------------------------------
    // 请求 / 响应
    // -----------------------------------------------------------------------

    private fun buildRequestBody(config: OcrConfig, base64Jpeg: String): String {
        val imageUrl = JSONObject().put("url", "data:image/jpeg;base64," + base64Jpeg)

        val userContent = JSONArray()
            .put(JSONObject().put("type", "text").put("text", USER_PROMPT))
            .put(JSONObject().put("type", "image_url").put("image_url", imageUrl))

        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
            .put(JSONObject().put("role", "user").put("content", userContent))

        return JSONObject()
            .put("model", config.modelName.trim())
            .put("messages", messages)
            .put("temperature", 0)
            .put("max_tokens", MAX_TOKENS)
            .toString()
    }

    /** 从 OpenAI 兼容响应里取出 `choices[0].message.content`。 */
    private fun extractContent(bodyText: String): String? {
        val root = runCatching { JSONObject(bodyText) }.getOrNull() ?: return null
        val choices = root.optJSONArray("choices") ?: return null
        if (choices.length() == 0) return null

        val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return null

        return when (val content = message.opt("content")) {
            is String -> content
            // 部分提供商会把 content 拆成片段数组。
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i) ?: continue
                    val piece = part.optString("text")
                    if (piece.isNotEmpty()) append(piece)
                }
            }.ifBlank { null }
            else -> null
        }
    }

    private fun httpErrorMessage(code: Int, bodyText: String): String {
        val hint = when (code) {
            401, 403 -> "API Key 无效或没有该模型的权限，请检查密钥与模型名称。"
            404 -> "接口地址或模型不存在，请确认 apiBaseUrl 是否缺少 /v1 等路径，以及模型名称是否正确。"
            413 -> "图片太大，已超出服务端限制，请换一张较小的图片。"
            429 -> "请求过于频繁或额度已用尽，请稍后再试或检查账户余额。"
            in 500..599 -> "服务端暂时不可用，请稍后重试或更换服务商。"
            else -> "请求失败，请检查配置后重试。"
        }
        val detail = extractServerMessage(bodyText)
        return buildString {
            append("识别失败（HTTP ").append(code).append("）：").append(hint)
            if (detail != null) append(" 服务器提示：").append(detail)
        }
    }

    /** 尽量从错误响应里挖出服务端的说明文字。 */
    private fun extractServerMessage(bodyText: String): String? {
        if (bodyText.isBlank()) return null
        val detail = runCatching {
            val root = JSONObject(bodyText)
            root.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: root.optString("message").takeIf { it.isNotBlank() }
        }.getOrNull() ?: return null
        return detail.take(MAX_ERROR_DETAIL_LENGTH)
    }

    /**
     * 去掉模型有时会擅自加上的一层整段 ```markdown ... ``` 围栏。
     * 只剥最外层，内部真正的代码块保持原样。
     */
    private fun stripCodeFence(raw: String): String {
        var text = raw.trim()
        if (!text.startsWith("```")) return text

        val firstNewline = text.indexOf('\n')
        if (firstNewline == -1) return text
        if (!text.substring(0, firstNewline).trim().startsWith("```")) return text
        text = text.substring(firstNewline + 1)

        val closingIndex = text.lastIndexOf("```")
        if (closingIndex != -1 && text.substring(closingIndex).trim() == "```") {
            text = text.substring(0, closingIndex)
        }
        return text.trim()
    }

    companion object {
        private const val CONNECT_TIMEOUT_SECONDS = 60L
        private const val READ_TIMEOUT_SECONDS = 60L
        private const val WRITE_TIMEOUT_SECONDS = 60L
        private const val COMPLETIONS_PATH = "/chat/completions"
        private const val JPEG_QUALITY = 88
        private const val MAX_TOKENS = 4096
        private const val MAX_ERROR_DETAIL_LENGTH = 300

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        const val SYSTEM_PROMPT: String =
            "你是一位严谨的数学与文字转录助手。你的唯一任务是把图片中出现的全部内容" +
                "（手写或印刷的文字、数学公式、符号、表格结构）逐字转录出来。" +
                "绝对不要解答题目、不要解释、不要补充图片中没有的内容、不要评论。" +
                "输出规则：" +
                "1) 数学公式必须使用 LaTeX：行内公式用 \$...\$ 包裹，独立成行的公式用 \$\$...\$\$ 包裹；" +
                "2) 普通文字保持原有段落和换行顺序，保留题号、选项标号与列表符号；" +
                "3) 分数、根号、上下标、积分求和、矩阵等结构必须用对应的 LaTeX 命令精确表达；" +
                "4) 只输出转录结果本身，不要加任何前后说明，也不要用 markdown 代码围栏包住整段结果。"

        const val USER_PROMPT: String =
            "请转录这张图片中的全部文字与公式，直接输出 Markdown + LaTeX 结果，不要添加任何解释。"
    }
}

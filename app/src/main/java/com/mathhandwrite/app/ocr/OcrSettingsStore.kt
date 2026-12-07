package com.mathhandwrite.app.ocr

import android.content.Context
import android.content.SharedPreferences
import com.mathhandwrite.app.model.OcrConfig

/**
 * 识别设置（OCR）的持久化存储。
 *
 * 所有字段保存在同一个 [SharedPreferences] 文件中，键名保持稳定。
 * 读到非法或损坏的枚举名时静默回退到 [OcrConfig] 的默认值，
 * 因此 [load] 的返回值永远是可直接使用的配置，调用方无需再兜底。
 */
class OcrSettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 读取当前配置；从未保存过的字段使用 [OcrConfig] 默认值。 */
    fun load(): OcrConfig {
        val defaults = OcrConfig()
        return OcrConfig(
            mode = enumOrDefault(prefs.getString(KEY_MODE, null), defaults.mode),
            preset = enumOrDefault(prefs.getString(KEY_PRESET, null), defaults.preset),
            apiBaseUrl = prefs.getString(KEY_BASE_URL, null) ?: defaults.apiBaseUrl,
            apiKey = prefs.getString(KEY_API_KEY, null) ?: defaults.apiKey,
            modelName = prefs.getString(KEY_MODEL, null) ?: defaults.modelName
        )
    }

    /** 整份覆盖保存。 */
    fun save(config: OcrConfig) {
        prefs.edit()
            .putString(KEY_MODE, config.mode.name)
            .putString(KEY_PRESET, config.preset.name)
            .putString(KEY_BASE_URL, config.apiBaseUrl)
            .putString(KEY_API_KEY, config.apiKey)
            .putString(KEY_MODEL, config.modelName)
            .apply()
    }

    /** 清空全部识别设置，回到默认配置。 */
    fun reset() {
        prefs.edit().clear().apply()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, fallback: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: fallback

    companion object {
        const val PREFS_NAME = "math_handwrite_ocr_prefs"

        private const val KEY_MODE = "ocr_mode"
        private const val KEY_PRESET = "ocr_preset"
        private const val KEY_BASE_URL = "ocr_api_base_url"
        private const val KEY_API_KEY = "ocr_api_key"
        private const val KEY_MODEL = "ocr_model_name"
    }
}

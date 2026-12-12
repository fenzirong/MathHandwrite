package com.mathhandwrite.app.renderer

import com.mathhandwrite.app.model.HandwritingFont
import com.mathhandwrite.app.model.RenderConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.5.1 回归守卫：字体默认值与混色模式。
 *
 * 这里守两件曾经真出过问题的事：
 *
 *  1. **字体默认值 / CJK 回退**：默认必须是学生手写作业体，且每个字体成员都必须把
 *     `cjkFallbackAsset` 指向同一个随包中文字体 —— 否则选中英文手写体时中文会掉回
 *     系统黑体，出现"英文手写 + 印刷黑体"的违和混排。
 *  2. **`PorterDuff.Mode.MULTIPLY` 吃纸背景的 bug**：PorterDuff 正片叠底会把离屏墨层
 *     与纸面图层按 alpha 直接相乘，纸张纹理与底色被乘成全透明，导出的图只剩字、纸没了。
 *     v1.5.1 改成 API 29+ 用 W3C 的 `BlendMode.MULTIPLY`、API 26–28 用 `SRC_OVER` 兜底，
 *     所以源码里**不允许**再出现这个 PorterDuff 模式。
 *
 * 另外校验 4 个字体资源确实随仓库提交且非空 —— 少一个，渲染器在真机上会直接硬失败。
 */
class InkRealismGuardTest {

    /** v1.5.1 随包提交的 4 个手写字体。 */
    private val bundledFontAssets = listOf(
        "StudentHand-Regular.ttf",
        "LongCang-Regular.ttf",
        "JasonHandwriting-Regular.ttf",
        "Caveat-Regular.ttf"
    )

    // =======================================================================
    // 路径解析
    // =======================================================================

    /**
     * 定位 Gradle 模块目录（`.../app`）。
     *
     * 跑单测时 `user.dir` 通常是模块目录，但 IDE 里点单测、或在仓库根执行
     * `gradle :app:test` 时会变成仓库根。于是两种形态都试，并逐级向上找，
     * 以"存在 `src/main/assets`"作为命中条件。
     */
    private fun moduleDir(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val candidates = LinkedHashSet<File>()
        var dir: File? = start
        while (dir != null) {
            val current = dir
            // 形态 A：user.dir 是模块目录 app/ -> src/main/assets
            candidates += current
            // 形态 B：user.dir 是仓库根 -> app/src/main/assets
            candidates += File(current, "app")
            dir = current.parentFile
        }
        return candidates.firstOrNull { File(it, "src/main/assets").isDirectory }
            ?: throw AssertionError(
                "无法从 user.dir=${start.path} 定位 Gradle 模块目录（找不到 src/main/assets）"
            )
    }

    private fun bundledFontsDir(): File = File(moduleDir(), "src/main/assets/fonts")

    private fun inkRealismEngineSource(): File = File(
        moduleDir(),
        "src/main/java/com/mathhandwrite/app/renderer/InkRealismEngine.kt"
    )

    // =======================================================================
    // 字体默认值
    // =======================================================================

    @Test
    fun default_render_config_uses_student_hand_font() {
        val config = RenderConfig()

        assertEquals(
            "默认手写字体必须是学生手写作业体",
            HandwritingFont.STUDENT_HAND,
            config.font
        )
        assertEquals("v1.5.1 把默认笔迹抖动提到 0.72", 0.72f, config.jitterIntensity, 1e-6f)
    }

    @Test
    fun every_font_falls_back_to_student_hand() {
        assertFalse(
            "字体枚举不能为空",
            HandwritingFont.entries.isEmpty()
        )

        assertTrue(
            "每个字体的 CJK 回退都必须是 StudentHand-Regular.ttf",
            HandwritingFont.entries.all { it.cjkFallbackAsset == "StudentHand-Regular.ttf" }
        )

        // 逐个再断言一遍，失败时能直接看到是哪个成员漏了。
        for (font in HandwritingFont.entries) {
            assertEquals(
                "字体 ${font.name} 的 CJK 回退必须指向 StudentHand-Regular.ttf",
                "StudentHand-Regular.ttf",
                font.cjkFallbackAsset
            )
        }
    }

    @Test
    fun student_hand_is_the_recommended_default_face() {
        assertEquals(
            "StudentHand-Regular.ttf",
            HandwritingFont.STUDENT_HAND.assetFileName
        )
        assertTrue(
            "默认字体应标注为推荐",
            HandwritingFont.STUDENT_HAND.displayName.contains("推荐")
        )
        assertEquals(
            "自定义字体没有随包资源文件",
            null,
            HandwritingFont.CUSTOM.assetFileName
        )
    }

    // =======================================================================
    // 随包字体资源
    // =======================================================================

    @Test
    fun bundled_font_assets_exist_and_are_non_empty() {
        val fontsDir = bundledFontsDir()
        assertTrue("字体目录不存在：${fontsDir.path}", fontsDir.isDirectory)

        for (asset in bundledFontAssets) {
            val file = File(fontsDir, asset)
            assertTrue("缺少随包字体：${file.path}", file.isFile)
            assertTrue("字体文件为空：${file.path}", file.length() > 0L)
            // 真实中日文字体至少几百 KB；几十字节只可能是 LFS 指针或错误页。
            assertTrue(
                "字体文件过小，疑似 LFS 指针或错误页：${file.path} (${file.length()} bytes)",
                file.length() > 100_000L
            )
        }
    }

    @Test
    fun bundled_font_assets_do_not_include_deleted_faces() {
        val fontsDir = bundledFontsDir()
        val onDisk = fontsDir.listFiles()?.map { it.name }?.toSet().orEmpty()

        for (deleted in listOf("Yozai-Regular.ttf", "XiaolaiSC-Regular.ttf")) {
            assertFalse(
                "$deleted 已在 v1.5.1 删除，assets/fonts 里不应再出现",
                deleted in onDisk
            )
        }
    }

    // =======================================================================
    // PorterDuff.Mode.MULTIPLY 回归守卫
    // =======================================================================

    @Test
    fun ink_realism_engine_does_not_use_porterduff_multiply() {
        val source = inkRealismEngineSource()
        assertTrue("找不到 InkRealismEngine.kt：${source.path}", source.isFile)

        val text = source.readText()
        assertTrue("InkRealismEngine.kt 内容为空", text.isNotBlank())

        // 拼出来是为了让本测试文件自己也不含这个字面量（避免自命中的假阳性）。
        val banned = "PorterDuff" + ".Mode" + ".MULTIPLY"

        // 只查**可执行代码**：源码里的注释会专门解释"为什么不能用它"，
        // 那是文档而不是 bug，不该把测试搞红。
        val code = stripComments(text)
        assertFalse(
            "InkRealismEngine.kt 仍在用 $banned —— 它会把纸张背景乘成透明，" +
                "请改用 API 29+ 的 BlendMode.MULTIPLY 与 API 26–28 的 SRC_OVER 兜底",
            code.contains(banned)
        )

        // 正向断言：修复必须真的到位，而不是把混色整段删掉。
        assertTrue(
            "API 29+ 必须使用 W3C 的 BlendMode.MULTIPLY",
            code.contains("BlendMode.MULTIPLY")
        )
        assertTrue(
            "API 26–28 必须留一条不带乘算的合成路径（SRC_OVER / 纯 alpha 叠加）",
            code.contains("SRC_OVER") || code.contains("xfermode = null") ||
                code.contains("LEGACY_INK_ALPHA")
        )
    }

    /** 去掉 `//` 行注释与 `/* */` 块注释，只留下可执行代码。 */
    private fun stripComments(source: String): String =
        source
            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .lineSequence()
            .joinToString("\n") { line ->
                val marker = line.indexOf("//")
                if (marker >= 0) line.substring(0, marker) else line
            }
}

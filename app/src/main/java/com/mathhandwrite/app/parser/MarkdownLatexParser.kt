package com.mathhandwrite.app.parser

import com.mathhandwrite.app.model.DocumentBlock
import com.mathhandwrite.app.model.InlineRun

/**
 * Markdown + LaTeX 混合文本 → [DocumentBlock] 列表。
 *
 * 面向 ChatGPT / DeepSeek / Gemini / Claude 常见数学回答格式，特点：
 * - **块级**：标题、段落、列表项、独立公式、分隔线、空行。
 * - **行内**：粗体、斜体、`$...$`、`\(...\)` 行内公式。
 * - **稳健**：货币 `$` 与未闭合定界符不会被误判成公式。
 *
 * 输入永远是"可能不干净"的 AI 文本，因此本解析器：
 * - 任何公式片段解析失败都退回 [InlineRun.TextRun]，不抛异常；
 * - 未闭合的 `$$` 会把剩余全文当作一段公式（比丢掉内容更友好）。
 */
object MarkdownLatexParser {

    private const val CIRCLE_NUMERALS =
        "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"

    // -----------------------------------------------------------------------
    // 入口
    // -----------------------------------------------------------------------

    fun parse(markdown: String): List<DocumentBlock> {
        if (markdown.isEmpty()) return emptyList()

        val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        val blocks = mutableListOf<DocumentBlock>()

        var i = 0
        while (i < lines.size) {
            val trimmed = lines[i].trim()

            // ---- 空行 ----
            if (trimmed.isEmpty()) {
                blocks.add(DocumentBlock.BlankLine)
                i++
                continue
            }

            // ---- 转义的独立公式 \$\$...\$\$（AI 常把 $$ 写成转义形式） ----
            if (trimmed.startsWith("\\$\\$")) {
                i += parseEscapedDollarDisplay(lines, i, blocks)
                continue
            }

            // ---- 独立公式 $$ ... $$ ----
            if (trimmed.startsWith("$$")) {
                i += parseDollarDisplay(lines, i, blocks)
                continue
            }

            // ---- 独立公式 \[ ... \] ----
            if (trimmed.startsWith("\\[")) {
                i += parseBracketDisplay(lines, i, blocks)
                continue
            }

            // ---- 分隔线 ----
            if (isHorizontalRule(trimmed)) {
                blocks.add(DocumentBlock.HorizontalRule)
                i++
                continue
            }

            // ---- 标题 ----
            val heading = matchHeading(trimmed)
            if (heading != null) {
                blocks.add(
                    DocumentBlock.Heading(level = heading.first, runs = parseInline(heading.second))
                )
                i++
                continue
            }

            // ---- 列表项 ----
            val bullet = matchBullet(trimmed)
            if (bullet != null) {
                blocks.add(
                    DocumentBlock.BulletItem(prefix = bullet.first, runs = parseInline(bullet.second))
                )
                i++
                continue
            }

            // ---- 普通段落：连续非空、非块起始行合并 ----
            val para = StringBuilder()
            var j = i
            while (j < lines.size) {
                val t = lines[j].trim()
                if (t.isEmpty()) break
                if (j > i && isBlockStarter(t)) break
                if (para.isNotEmpty()) para.append(' ')
                para.append(t)
                j++
            }
            if (para.isNotEmpty()) {
                blocks.add(DocumentBlock.Paragraph(parseInline(para.toString())))
                i = j
            } else {
                i++
            }
        }

        return blocks
    }

    // -----------------------------------------------------------------------
    // 独立公式
    // -----------------------------------------------------------------------

    /** 解析 `$$ ... $$`（可跨行），返回消耗的行数。 */
    private fun parseDollarDisplay(
        lines: List<String>,
        startLine: Int,
        out: MutableList<DocumentBlock>
    ): Int {
        val first = lines[startLine].trim()
        val afterOpen = first.substring(2) // 去掉开头的 $$

        // 单行成对：$$ ... $$
        val closeIdx = findUnescapedDoubleDollar(afterOpen)
        if (closeIdx >= 0) {
            emitDisplay(afterOpen.substring(0, closeIdx), out)
            val tail = afterOpen.substring(closeIdx + 2).trim()
            if (tail.isNotEmpty()) {
                out.add(DocumentBlock.Paragraph(parseInline(tail)))
            }
            return 1
        }

        // 多行：累积到出现 $$ 的行为止
        val body = StringBuilder()
        if (afterOpen.isNotBlank()) body.append(afterOpen)
        var k = startLine + 1
        while (k < lines.size) {
            val t = lines[k]
            val idx = findUnescapedDoubleDollar(t)
            if (idx >= 0) {
                body.append('\n').append(t.substring(0, idx))
                k++
                break
            }
            body.append('\n').append(t)
            k++
        }
        emitDisplay(body.toString(), out)
        return k - startLine
    }

    /**
     * 解析转义写法的 `\$\$ ... \$\$`（可跨行），返回消耗的行数。
     *
     * 分隔符在源码里是 4 个字符 `\$\$`，公式体需要从字面量还原成 LaTeX：
     * `\$\$x^{2}\$\$` → `$x^{2}$` → `x^{2}`，与未转义写法得到同一个 AST。
     */
    private fun parseEscapedDollarDisplay(
        lines: List<String>,
        startLine: Int,
        out: MutableList<DocumentBlock>
    ): Int {
        val first = lines[startLine].trim()
        val afterOpen = first.substring(4) // 去掉开头的 \$\$

        val closeIdx = afterOpen.indexOf("\\$\\$")
        if (closeIdx >= 0) {
            emitDisplay(resolveEscapedDollars(afterOpen.substring(0, closeIdx)), out)
            val tail = afterOpen.substring(closeIdx + 4).trim()
            if (tail.isNotEmpty()) {
                out.add(DocumentBlock.Paragraph(parseInline(tail)))
            }
            return 1
        }

        val body = StringBuilder()
        if (afterOpen.isNotBlank()) body.append(afterOpen)
        var k = startLine + 1
        while (k < lines.size) {
            val t = lines[k]
            val idx = t.indexOf("\\$\\$")
            if (idx >= 0) {
                body.append('\n').append(t.substring(0, idx))
                k++
                break
            }
            body.append('\n').append(t)
            k++
        }
        emitDisplay(resolveEscapedDollars(body.toString()), out)
        return k - startLine
    }

    /** 把转义定界符还原成真正的 `$`，其余 LaTeX 反斜杠原样保留。 */
    private fun resolveEscapedDollars(text: String): String = text.replace("\\$", "$")

    /** 解析 `\[ ... \]`（可跨行），返回消耗的行数。 */
    private fun parseBracketDisplay(
        lines: List<String>,
        startLine: Int,
        out: MutableList<DocumentBlock>
    ): Int {
        val first = lines[startLine].trim()
        val afterOpen = first.substring(2) // 去掉开头的 \[

        val closeIdx = afterOpen.indexOf("\\]")
        if (closeIdx >= 0) {
            emitDisplay(afterOpen.substring(0, closeIdx), out)
            val tail = afterOpen.substring(closeIdx + 2).trim()
            if (tail.isNotEmpty()) {
                out.add(DocumentBlock.Paragraph(parseInline(tail)))
            }
            return 1
        }

        val body = StringBuilder()
        if (afterOpen.isNotBlank()) body.append(afterOpen)
        var k = startLine + 1
        while (k < lines.size) {
            val t = lines[k]
            val idx = t.indexOf("\\]")
            if (idx >= 0) {
                body.append('\n').append(t.substring(0, idx))
                k++
                break
            }
            body.append('\n').append(t)
            k++
        }
        emitDisplay(body.toString(), out)
        return k - startLine
    }

    private fun emitDisplay(latex: String, out: MutableList<DocumentBlock>) {
        val cleaned = latex.trim()
        if (cleaned.isEmpty()) return
        out.add(
            DocumentBlock.DisplayMath(
                latex = cleaned,
                node = LatexMathParser.parse(cleaned)
            )
        )
    }

    /** 找到未被反斜杠转义的 `$$`，返回起始下标；没有返回 -1。 */
    private fun findUnescapedDoubleDollar(text: String): Int {
        var i = 0
        while (i < text.length - 1) {
            if (text[i] == '$' && text[i + 1] == '$') {
                if (i == 0 || text[i - 1] != '\\') return i
            }
            i++
        }
        return -1
    }

    // -----------------------------------------------------------------------
    // 块类型判定
    // -----------------------------------------------------------------------

    private fun isHorizontalRule(trimmed: String): Boolean {
        if (trimmed.length < 3) return false
        val c = trimmed[0]
        if (c != '-' && c != '*' && c != '_') return false
        if (!trimmed.all { it == c || it == ' ' }) return false
        return trimmed.count { it == c } >= 3
    }

    private fun matchHeading(trimmed: String): Pair<Int, String>? {
        if (!trimmed.startsWith("#")) return null
        var level = 0
        while (level < trimmed.length && trimmed[level] == '#') level++
        if (level > 6 || level >= trimmed.length) return null
        val rest = trimmed.substring(level)
        if (!rest.startsWith(" ") && !rest.startsWith("\u3000")) return null
        val text = rest.trim().trimEnd('#').trim()
        if (text.isEmpty()) return null
        return level to text
    }

    /**
     * 识别列表项，返回 (显示前缀, 内容)。
     * 支持 `- `、`* `、`• `、`· `、`+ `、`1. `、`1) `、`1、`、`（1）`、`(1) `、`① `。
     */
    private fun matchBullet(trimmed: String): Pair<String, String>? {
        for (mark in listOf("- ", "* ", "• ", "· ", "+ ")) {
            if (trimmed.startsWith(mark)) {
                val body = trimmed.substring(mark.length).trim()
                if (body.isEmpty()) return null
                return "•" to body
            }
        }
        // ① 系列
        val firstChar = trimmed.firstOrNull()
        if (firstChar != null) {
            val idx = CIRCLE_NUMERALS.indexOf(firstChar)
            if (idx >= 0) {
                val body = trimmed.substring(1).trim().trimStart('.', '、', ' ').trim()
                if (body.isNotEmpty()) return firstChar.toString() to body
            }
        }
        // （1） 全角括号
        val fullWidth = Regex("^（\\s*(\\d{1,2})\\s*）\\s*(.+)$").find(trimmed)
        if (fullWidth != null) {
            return "（${fullWidth.groupValues[1]}）" to fullWidth.groupValues[2].trim()
        }
        // (1) 半角括号：以 "(" 开头，走不到下面那条「以数字开头」的有序正则，
        // 必须单独匹配，否则半角括号列表会被当成普通段落。
        val halfWidth = Regex("^\\(\\s*(\\d{1,2})\\s*\\)\\s*(.+)$").find(trimmed)
        if (halfWidth != null) {
            val body = halfWidth.groupValues[2].trim()
            if (body.isNotEmpty()) return "${halfWidth.groupValues[1]}." to body
        }
        // 1. / 1) / 1、
        val ordered = Regex("^(\\d{1,2})([.)、])\\s*(.+)$").find(trimmed)
        if (ordered != null) {
            val n = ordered.groupValues[1]
            val sep = ordered.groupValues[2]
            val body = ordered.groupValues[3].trim()
            // 中文顿号原样保留；半角 ")" 与 "." 统一成 "."，贴合 KDoc 的 `1.` 显示约定。
            val suffix = if (sep == "、") "、" else "."
            if (body.isNotEmpty()) return "$n$suffix" to body
        }
        return null
    }

    /** 该行是否开启一个新块（段落合并时用于提前截断）。 */
    private fun isBlockStarter(trimmed: String): Boolean {
        if (trimmed.startsWith("\\$\\$")) return true
        if (trimmed.startsWith("$$")) return true
        if (trimmed.startsWith("\\[")) return true
        if (isHorizontalRule(trimmed)) return true
        if (matchHeading(trimmed) != null) return true
        if (matchBullet(trimmed) != null) return true
        return false
    }

    // -----------------------------------------------------------------------
    // 行内解析
    // -----------------------------------------------------------------------

    fun parseInline(text: String): List<InlineRun> {
        if (text.isEmpty()) return emptyList()

        val runs = mutableListOf<InlineRun>()
        val plain = StringBuilder()
        var i = 0

        while (i < text.length) {
            val c = text[i]

            // ---- 转义定界符 \$ 等：不加修饰地按字面量收进纯文本 ----
            // 公式体内部的反斜杠是 LaTeX 命令前缀，由 findInlineDollarClose 处理，
            // 那里会原样保留，不受此分支影响。
            if (c == '\\' && i + 1 < text.length && text[i + 1] == '$') {
                plain.append('$')
                i += 2
                continue
            }

            // ---- 行内公式 $ ... $ ----
            if (c == '$') {
                if (i + 1 < text.length && text[i + 1] == '$') {
                    // `$$` 是被拆开写进段落的，按定界符丢弃而不是塞回纯文本，
                    // 否则显示公式的定界符会漏进渲染文本。
                    i += 2
                    continue
                }
                val close = findInlineDollarClose(text, i + 1)
                if (close > i + 1) {
                    val latex = text.substring(i + 1, close)
                    flushPlain(plain, runs)
                    runs.add(InlineRun.InlineMath(latex = latex, node = LatexMathParser.parse(latex)))
                    i = close + 1
                    continue
                }
                plain.append(c)
                i++
                continue
            }

            // ---- 行内公式 \( ... \) ----
            if (c == '\\' && i + 1 < text.length && text[i + 1] == '(') {
                val close = text.indexOf("\\)", i + 2)
                if (close > i + 2) {
                    val latex = text.substring(i + 2, close)
                    flushPlain(plain, runs)
                    runs.add(InlineRun.InlineMath(latex = latex, node = LatexMathParser.parse(latex)))
                    i = close + 2
                    continue
                }
                plain.append("\\(")
                i += 2
                continue
            }

            plain.append(c)
            i++
        }
        flushPlain(plain, runs)
        return runs
    }

    private fun flushPlain(buf: StringBuilder, out: MutableList<InlineRun>) {
        if (buf.isEmpty()) return
        out.addAll(splitEmphasis(buf.toString()))
        buf.setLength(0)
    }

    /**
     * 从 [from] 开始找行内 `$` 的闭合位置。
     * 判据：闭合 `$` 后不能紧跟数字（避免把 "$5 和 $10" 当成公式）；
     * 公式内容不允许跨行；内容不能为空。
     */
    private fun findInlineDollarClose(text: String, from: Int): Int {
        var i = from
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == '\r') return -1
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == '$') {
                if (i == from) return -1
                if (i + 1 < text.length && text[i + 1] == '$') return -1
                if (looksLikeCurrency(text, from, i)) return -1
                return i
            }
            i++
        }
        return -1
    }

    /**
     * `$` 之间若形如 `12`、`3.5`、`1,000`，且闭合 `$` 后紧跟数字、
     * 或开口 `$` 前是数字，则判定为货币而不是公式。
     *
     * 注意判定顺序：数字邻接条件必须放在「内容是否纯数字」之前。
     * 形如 `$12 元，那本 $25 元` 的内容含中文，先查纯数字会永远短路成公式。
     */
    private fun looksLikeCurrency(text: String, open: Int, close: Int): Boolean {
        val inner = text.substring(open, close)
        if (inner.isEmpty()) return true
        if (close + 1 < text.length && text[close + 1].isDigit()) return true
        if (open > 0 && text[open - 1].isDigit()) return true
        return inner.all { it.isDigit() || it == '.' || it == ',' || it == ' ' }
    }

    // -----------------------------------------------------------------------
    // 粗体 / 斜体
    // -----------------------------------------------------------------------

    /**
     * 把纯文本片段切成 [InlineRun.TextRun]，处理 `**bold**`、`*italic*`、`_italic_`。
     * 未配对的强调符号原样保留。
     */
    private fun splitEmphasis(text: String): List<InlineRun> {
        val out = mutableListOf<InlineRun>()
        val buf = StringBuilder()
        var i = 0

        fun emit() {
            if (buf.isEmpty()) return
            out.add(InlineRun.TextRun(text = buf.toString()))
            buf.setLength(0)
        }

        while (i < text.length) {
            val c = text[i]

            // **bold**
            if (c == '*' && i + 1 < text.length && text[i + 1] == '*') {
                val close = text.indexOf("**", i + 2)
                if (close > i + 2) {
                    emit()
                    out.add(InlineRun.TextRun(text = text.substring(i + 2, close), bold = true))
                    i = close + 2
                    continue
                }
            }

            // *italic*
            if (c == '*' && !(i + 1 < text.length && text[i + 1] == '*')) {
                val close = indexOfSingleStar(text, i + 1)
                if (close > i + 1) {
                    emit()
                    out.add(InlineRun.TextRun(text = text.substring(i + 1, close), italic = true))
                    i = close + 1
                    continue
                }
            }

            // _italic_（要求左侧不是字母数字，避免吃掉 snake_case）
            if (c == '_' && (i == 0 || !text[i - 1].isLetterOrDigit()) &&
                i + 1 < text.length && text[i + 1].isLetter()
            ) {
                val close = text.indexOf('_', i + 1)
                if (close > i + 1) {
                    emit()
                    out.add(InlineRun.TextRun(text = text.substring(i + 1, close), italic = true))
                    i = close + 1
                    continue
                }
            }

            buf.append(c)
            i++
        }
        emit()

        if (out.isEmpty()) {
            out.add(InlineRun.TextRun(text = text))
        }
        return out
    }

    /** 找下一个单独的 `*`（跳过 `**` 与转义）。 */
    private fun indexOfSingleStar(text: String, from: Int): Int {
        var i = from
        while (i < text.length) {
            if (text[i] == '\\') {
                i += 2
                continue
            }
            if (text[i] == '*') {
                if (i + 1 < text.length && text[i + 1] == '*') {
                    i += 2
                    continue
                }
                return i
            }
            i++
        }
        return -1
    }
}

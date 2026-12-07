package com.mathhandwrite.app.parser

import com.mathhandwrite.app.model.MathNode

/**
 * LaTeX 数学表达式 → [MathNode] AST 的递归下降解析器。
 *
 * 设计目标：
 * - **零崩溃**：AI 输出的 LaTeX 经常残缺（括号不配对、命令被截断、环境没写 `\end`）。
 *   任何解析异常都在 [parse] 处被兜底成 [MathNode.Text]，绝不向上抛。
 * - **宽容优先**：遇到不认识的命令不报错，退化为文字；多余的 `}`、孤立的 `^`/`_`
 *   直接吞掉。
 * - **够用即止**：只覆盖手写渲染需要的结构（分式、根式、上下标、大运算符、
 *   可伸缩定界符、环境矩阵、重音、文本命令、空白）。
 *
 * 入口：
 * ```
 * val node: MathNode = LatexMathParser.parse("\\frac{a}{b}")
 * ```
 */
object LatexMathParser {

    /**
     * 解析 LaTeX 片段。永不抛异常；无法解析时返回包裹原文的 [MathNode.Text]。
     */
    fun parse(latex: String): MathNode {
        if (latex.isBlank()) return MathNode.Text("")
        return try {
            Parser(latex).parseAll()
        } catch (t: Throwable) {
            // 兜底：保留原文，让渲染层至少能画出东西
            MathNode.Text(latex.trim())
        }
    }

    // =======================================================================
    // 内部实现
    // =======================================================================

    /** `\left` / `\right` 后允许出现的定界符字符。 */
    private val DELIMITER_CHARS: Map<Char, String> = mapOf(
        '(' to "(", ')' to ")", '[' to "[", ']' to "]",
        '|' to "|", '.' to "", '/' to "/", '<' to "⟨", '>' to "⟩"
    )

    private class Parser(private val src: String) {

        private var pos: Int = 0
        private val len: Int get() = src.length

        // -------------------------------------------------------------------
        // 顶层
        // -------------------------------------------------------------------

        fun parseAll(): MathNode {
            val nodes = parseRow(stopChars = "", stopCommands = emptySet())
            return collapse(nodes)
        }

        // -------------------------------------------------------------------
        // 基础工具
        // -------------------------------------------------------------------

        private fun skipWhitespace() {
            while (pos < len && src[pos].isWhitespace()) pos++
        }

        /** 窥视当前位置的命令名（不带 `\`），不移动游标。 */
        private fun peekCommand(): String {
            if (pos >= len || src[pos] != '\\') return ""
            val i = pos + 1
            if (i >= len) return ""
            return if (src[i].isLetter()) {
                var j = i
                while (j < len && src[j].isLetter()) j++
                src.substring(i, j)
            } else {
                src[i].toString()
            }
        }

        /** 消费当前位置的命令名并移动游标。 */
        private fun consumeCommand(): String {
            val name = peekCommand()
            pos += 1 + name.length
            return name
        }

        private fun collapse(nodes: List<MathNode>): MathNode = when (nodes.size) {
            0 -> MathNode.Text("")
            1 -> nodes[0]
            else -> MathNode.Row(nodes)
        }

        private fun safeParse(text: String): MathNode {
            if (text.isBlank()) return MathNode.Text("")
            return try {
                Parser(text).parseAll()
            } catch (t: Throwable) {
                MathNode.Text(text.trim())
            }
        }

        // -------------------------------------------------------------------
        // 行解析
        // -------------------------------------------------------------------

        /**
         * 解析一串原子，直到遇到 [stopChars] 中的字符、[stopCommands] 中的命令、
         * 或输入结束。
         */
        private fun parseRow(stopChars: String, stopCommands: Set<String>): List<MathNode> {
            val out = mutableListOf<MathNode>()
            var guard = 0
            while (true) {
                if (guard++ > MAX_TOKENS) break
                skipWhitespace()
                if (pos >= len) break
                val c = src[pos]
                if (stopChars.indexOf(c) >= 0) break
                if (c == '\\' && stopCommands.isNotEmpty()) {
                    val name = peekCommand()
                    if (name in stopCommands) break
                }
                val node = parseAtom()
                if (node != null) out.add(node)
            }
            return out
        }

        private fun parseAtom(): MathNode? {
            skipWhitespace()
            if (pos >= len) return null
            val c = src[pos]
            val node: MathNode? = when {
                c == '{' -> {
                    pos++
                    val inner = collapse(parseRow(stopChars = "}", stopCommands = emptySet()))
                    skipWhitespace()
                    if (pos < len && src[pos] == '}') pos++
                    inner
                }
                // 孤立的闭括号/上下标：吞掉，不让它污染 AST
                c == '}' || c == '^' || c == '_' -> {
                    pos++
                    null
                }
                c == '\\' -> parseCommandAtom()
                else -> parseCharAtom()
            }
            if (node == null) return null
            return parsePostfix(node)
        }

        /** 解析"单个原子"，用于 `_`/`^`/`\frac` 的参数位置；不吞后续上下标。 */
        private fun parseSingleAtom(): MathNode {
            skipWhitespace()
            if (pos >= len) return MathNode.Text("")
            return when {
                src[pos] == '{' -> {
                    pos++
                    val inner = collapse(parseRow(stopChars = "}", stopCommands = emptySet()))
                    skipWhitespace()
                    if (pos < len && src[pos] == '}') pos++
                    inner
                }
                src[pos] == '\\' -> parseCommandAtom() ?: MathNode.Text("")
                else -> parseCharAtom() ?: MathNode.Text("")
            }
        }

        // -------------------------------------------------------------------
        // 字符原子
        // -------------------------------------------------------------------

        private fun parseCharAtom(): MathNode? {
            if (pos >= len) return null
            val c = src[pos]

            // 连续的字母 → 一个 Text（拉丁字母斜体，中文不斜体）
            if (c.isLetter()) {
                val sb = StringBuilder()
                while (pos < len && src[pos].isLetter()) {
                    sb.append(src[pos])
                    pos++
                }
                val run = sb.toString()
                return MathNode.Text(run, isItalic = run.all { it.code < 128 })
            }

            // 连续数字（含小数点）→ 正体 Text
            if (c.isDigit() || (c == '.' && pos + 1 < len && src[pos + 1].isDigit())) {
                val sb = StringBuilder()
                while (pos < len) {
                    val d = src[pos]
                    if (d.isDigit()) {
                        sb.append(d)
                        pos++
                    } else if (d == '.' && pos + 1 < len && src[pos + 1].isDigit()) {
                        sb.append(d)
                        pos++
                    } else {
                        break
                    }
                }
                return MathNode.Text(sb.toString(), isItalic = false)
            }

            pos++
            return when (c) {
                '+', '-', '=', '<', '>', '(', ')', '[', ']', '|', '/', '*', ',', ';', ':', '!' ->
                    MathNode.Symbol(c.toString())
                '&' -> MathNode.Space(0.5f)
                '\'' -> MathNode.Text("′", isItalic = false)
                else -> MathNode.Text(c.toString())
            }
        }

        // -------------------------------------------------------------------
        // 上下标
        // -------------------------------------------------------------------

        private fun parsePostfix(base: MathNode): MathNode {
            var sub: MathNode? = null
            var sup: MathNode? = null
            var touched = false
            val primes = StringBuilder()

            while (pos < len) {
                when (src[pos]) {
                    '_' -> {
                        pos++
                        val arg = parseSingleAtom()
                        sub = if (sub == null) arg else MathNode.Row(listOf(sub, arg))
                        touched = true
                    }
                    '^' -> {
                        pos++
                        val arg = parseSingleAtom()
                        sup = if (sup == null) arg else MathNode.Row(listOf(sup, arg))
                        touched = true
                    }
                    '\'' -> {
                        pos++
                        primes.append('′')
                        touched = true
                    }
                    else -> return finishPostfix(base, sub, sup, primes, touched)
                }
            }
            return finishPostfix(base, sub, sup, primes, touched)
        }

        private fun finishPostfix(
            base: MathNode,
            sub: MathNode?,
            sup: MathNode?,
            primes: StringBuilder,
            touched: Boolean
        ): MathNode {
            if (!touched) return base
            val finalSup: MathNode? = if (primes.isEmpty()) {
                sup
            } else {
                val p: MathNode = MathNode.Text(primes.toString(), isItalic = false)
                if (sup == null) p else MathNode.Row(listOf(p, sup))
            }
            if (base is MathNode.Script) {
                return base.copy(sub = base.sub ?: sub, sup = base.sup ?: finalSup)
            }
            return MathNode.Script(base = base, sub = sub, sup = finalSup)
        }

        // -------------------------------------------------------------------
        // 命令原子
        // -------------------------------------------------------------------

        private fun parseCommandAtom(): MathNode? {
            val name = consumeCommand()
            if (name.isEmpty()) return MathNode.Text("\\")

            return when {
                // 行分隔（在环境里由上层处理，这里当零宽空白）
                name == "\\" -> MathNode.Space(0f)

                name == "frac" || name == "dfrac" || name == "tfrac" || name == "cfrac" ->
                    MathNode.Fraction(parseSingleAtom(), parseSingleAtom())

                name == "binom" || name == "dbinom" || name == "tbinom" -> {
                    val top = parseSingleAtom()
                    val bottom = parseSingleAtom()
                    MathNode.Delimited(
                        left = "(",
                        right = ")",
                        content = MathNode.Fraction(top, bottom)
                    )
                }

                name == "sqrt" -> parseSqrt()

                name == "left" -> parseLeftRight()

                // 孤立的 \right：吞掉定界符
                name == "right" -> {
                    readDelimiter()
                    null
                }

                name == "begin" -> parseEnvironment()

                name == "end" -> {
                    readBracedRaw()
                    null
                }

                name == "middle" -> {
                    readDelimiter()
                    MathNode.Space(0f)
                }

                LatexSymbols.ACCENTS.containsKey(name) ->
                    MathNode.Accent(LatexSymbols.ACCENTS.getValue(name), parseSingleAtom())

                name in LatexSymbols.TEXT_COMMANDS -> parseTextCommand(name)

                LatexSymbols.SPACES.containsKey(name) ->
                    MathNode.Space(LatexSymbols.SPACES.getValue(name))

                LatexSymbols.BIG_OPERATORS.containsKey(name) -> parseBigOp(name)

                // 大型运算符尺寸修饰，直接忽略
                name == "limits" || name == "nolimits" || name == "displaylimits" -> null

                name == "big" || name == "Big" || name == "bigg" || name == "Bigg" ||
                    name == "bigl" || name == "bigr" || name == "Bigl" || name == "Bigr" ||
                    name == "biggl" || name == "biggr" -> MathNode.Symbol(readDelimiter())

                // 样式命令：无视觉影响
                name == "displaystyle" || name == "textstyle" ||
                    name == "scriptstyle" || name == "scriptscriptstyle" -> null

                name == "phantom" || name == "hphantom" || name == "vphantom" -> {
                    readBracedRaw()
                    MathNode.Space(0f)
                }

                // \not 不改变结构，只作用于下一个原子
                name == "not" -> parseSingleAtom()

                // 函数名：直立文字
                LatexSymbols.FUNCTIONS.containsKey(name) ->
                    MathNode.Text(LatexSymbols.FUNCTIONS.getValue(name), isItalic = false)

                // 普通符号查表
                LatexSymbols.SYMBOLS.containsKey(name) ->
                    MathNode.Symbol(LatexSymbols.SYMBOLS.getValue(name))

                // 未知命令：退化为文字，保留可读性
                else -> MathNode.Text(name, isItalic = false)
            }
        }

        // -------------------------------------------------------------------
        // 根式
        // -------------------------------------------------------------------

        private fun parseSqrt(): MathNode {
            skipWhitespace()
            var index: MathNode? = null
            if (pos < len && src[pos] == '[') {
                pos++
                index = collapse(parseRow(stopChars = "]", stopCommands = emptySet()))
                if (pos < len && src[pos] == ']') pos++
            }
            val radicand = parseSingleAtom()
            return MathNode.Sqrt(radicand = radicand, index = index)
        }

        // -------------------------------------------------------------------
        // \left ... \right
        // -------------------------------------------------------------------

        private fun parseLeftRight(): MathNode {
            val left = readDelimiter()
            val contentNodes = parseRow(stopChars = "", stopCommands = setOf("right"))
            var right = ""
            if (pos < len && peekCommand() == "right") {
                consumeCommand()
                right = readDelimiter()
            }
            return MathNode.Delimited(
                left = left,
                right = right,
                content = collapse(contentNodes)
            )
        }

        /** 读取一个定界符：普通字符、转义命令或 `.`（不可见，返回空串）。 */
        private fun readDelimiter(): String {
            skipWhitespace()
            if (pos >= len) return ""
            val c = src[pos]
            if (c == '\\') {
                val name = consumeCommand()
                return when (name) {
                    "{", "lbrace" -> "{"
                    "}", "rbrace" -> "}"
                    "Vert", "|" -> "‖"
                    "lvert", "rvert", "vert", "mid" -> "|"
                    "lVert", "rVert" -> "‖"
                    "langle" -> "⟨"
                    "rangle" -> "⟩"
                    "lfloor" -> "⌊"
                    "rfloor" -> "⌋"
                    "lceil" -> "⌈"
                    "rceil" -> "⌉"
                    "backslash" -> "\\"
                    "." -> ""
                    else -> LatexSymbols.SYMBOLS[name] ?: ""
                }
            }
            pos++
            return DELIMITER_CHARS[c] ?: c.toString()
        }

        // -------------------------------------------------------------------
        // 大运算符
        // -------------------------------------------------------------------

        private fun parseBigOp(name: String): MathNode {
            val symbol = LatexSymbols.BIG_OPERATORS[name] ?: name
            var lower: MathNode? = null
            var upper: MathNode? = null
            var guard = 0
            loop@ while (pos < len) {
                if (guard++ > 8) break
                skipWhitespace()
                if (pos >= len) break
                when (src[pos]) {
                    '_' -> {
                        pos++
                        lower = parseSingleAtom()
                    }
                    '^' -> {
                        pos++
                        upper = parseSingleAtom()
                    }
                    '\\' -> {
                        val nm = peekCommand()
                        if (nm == "limits" || nm == "nolimits" || nm == "displaylimits") {
                            consumeCommand()
                        } else {
                            break@loop
                        }
                    }
                    else -> break@loop
                }
            }
            return MathNode.BigOp(symbol = symbol, lower = lower, upper = upper)
        }

        // -------------------------------------------------------------------
        // 文本 / 字体命令
        // -------------------------------------------------------------------

        private fun parseTextCommand(name: String): MathNode {
            val raw = readBracedRaw()
            val bold = name in LatexSymbols.BOLD_COMMANDS
            val italic = name in LatexSymbols.ITALIC_COMMANDS
            if (name == "mathbb" || name == "Bbb") {
                val sb = StringBuilder()
                for (ch in raw) {
                    sb.append(LatexSymbols.BLACKBOARD[ch] ?: ch.toString())
                }
                return MathNode.Text(sb.toString(), isItalic = false, isBold = bold)
            }
            return MathNode.Text(unescapeText(raw), isItalic = italic, isBold = bold)
        }

        /** 把文本块里的转义还原成可显示字符，顺带把内嵌的数学命令换成 Unicode。 */
        private fun unescapeText(raw: String): String {
            if (raw.isEmpty()) return ""
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '\\' && i + 1 < raw.length) {
                    val n = raw[i + 1]
                    if (n in "{}%\$&_#") {
                        sb.append(n)
                        i += 2
                        continue
                    }
                    if (n == '\\') {
                        sb.append(' ')
                        i += 2
                        continue
                    }
                    if (n.isLetter()) {
                        var j = i + 1
                        while (j < raw.length && raw[j].isLetter()) j++
                        val cmd = raw.substring(i + 1, j)
                        sb.append(LatexSymbols.SYMBOLS[cmd] ?: cmd)
                        i = j
                        continue
                    }
                }
                sb.append(c)
                i++
            }
            return sb.toString()
        }

        /** 原样读取一个 `{...}` 块（含嵌套），返回内部文本。 */
        private fun readBracedRaw(): String {
            skipWhitespace()
            if (pos >= len) return ""
            if (src[pos] != '{') {
                val sb = StringBuilder()
                while (pos < len && !src[pos].isWhitespace() && src[pos] != '}') {
                    sb.append(src[pos])
                    pos++
                }
                return sb.toString()
            }
            pos++ // 跳过 '{'
            val sb = StringBuilder()
            var depth = 1
            while (pos < len) {
                val c = src[pos]
                if (c == '\\' && pos + 1 < len && (src[pos + 1] == '{' || src[pos + 1] == '}')) {
                    sb.append(c).append(src[pos + 1])
                    pos += 2
                    continue
                }
                if (c == '{') {
                    depth++
                } else if (c == '}') {
                    depth--
                    if (depth == 0) {
                        pos++
                        return sb.toString()
                    }
                }
                sb.append(c)
                pos++
            }
            // 缺右括号：返回已读内容
            return sb.toString()
        }

        // -------------------------------------------------------------------
        // 环境（cases / matrix / aligned ...）
        // -------------------------------------------------------------------

        private fun parseEnvironment(): MathNode {
            val envName = readBracedRaw().trim()

            // array/tabular 需要额外跳过列格式声明，如 {cc}
            if (envName == "array" || envName == "tabular" || envName == "tabularx") {
                skipWhitespace()
                if (pos < len && src[pos] == '{') readBracedRaw()
            }

            val body = captureEnvBody(envName)
            val rows = splitTopLevel(body, onRowBreak = true)
                .map { row -> splitTopLevel(row, onRowBreak = false) }
                .map { cells -> cells.map { cell -> safeParse(cell) } }
                .filter { row -> row.any { it !is MathNode.Text || it.text.isNotBlank() } }
                .ifEmpty { listOf(listOf<MathNode>(MathNode.Text(""))) }

            val (l, r) = envDelims(envName)
            return MathNode.Matrix(rows = rows, leftDelim = l, rightDelim = r)
        }

        private fun envDelims(name: String): Pair<String, String> = when (name) {
            "pmatrix" -> "(" to ")"
            "bmatrix" -> "[" to "]"
            "Bmatrix" -> "{" to "}"
            "vmatrix" -> "|" to "|"
            "Vmatrix" -> "‖" to "‖"
            "cases" -> "{" to ""
            "dcases" -> "{" to ""
            "rcases" -> "" to "}"
            else -> "" to ""   // matrix / aligned / align* / gathered / split
        }

        /**
         * 从当前位置扫描到匹配的 `\end{envName}`，返回环境体文本，
         * 并把游标推进到 `\end{...}` 之后。用名字栈处理嵌套环境。
         */
        private fun captureEnvBody(envName: String): String {
            val start = pos
            val stack = mutableListOf(envName)
            var i = pos
            while (i < len) {
                if (src[i] == '\\') {
                    var j = i + 1
                    if (j >= len) break
                    if (src[j].isLetter()) {
                        var k = j
                        while (k < len && src[k].isLetter()) k++
                        val cmd = src.substring(j, k)
                        if (cmd == "begin" || cmd == "end") {
                            var b = k
                            while (b < len && src[b].isWhitespace()) b++
                            if (b < len && src[b] == '{') {
                                val e = src.indexOf('}', b)
                                if (e > b) {
                                    val arg = src.substring(b + 1, e).trim()
                                    if (cmd == "begin") {
                                        stack.add(arg)
                                    } else {
                                        if (stack.isNotEmpty() && stack.last() == arg) {
                                            stack.removeAt(stack.size - 1)
                                            if (stack.isEmpty()) {
                                                pos = e + 1
                                                return src.substring(start, i)
                                            }
                                        } else if (arg == envName) {
                                            // 容错：名字不匹配但显式闭合了外层
                                            stack.clear()
                                            pos = e + 1
                                            return src.substring(start, i)
                                        }
                                    }
                                    i = e + 1
                                    continue
                                }
                            }
                        }
                        i = k
                        continue
                    } else {
                        i += 2
                        continue
                    }
                }
                i++
            }
            // 没有 \end：吃掉剩余全部内容
            pos = len
            return src.substring(start)
        }

        /**
         * 在顶层的 `\\`（[onRowBreak] = true）或 `&`（false）处切分文本，
         * 跳过花括号分组与嵌套环境内部的分隔符。
         */
        private fun splitTopLevel(text: String, onRowBreak: Boolean): List<String> {
            val parts = mutableListOf<String>()
            var depth = 0
            var i = 0
            var last = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '\\' && i + 1 < text.length && (text[i + 1] == '{' || text[i + 1] == '}')) {
                    i += 2
                    continue
                }
                if (c == '{') {
                    depth++
                } else if (c == '}') {
                    if (depth > 0) depth--
                } else if (c == '&' && !onRowBreak && depth == 0) {
                    parts.add(text.substring(last, i))
                    last = i + 1
                } else if (c == '\\') {
                    var j = i + 1
                    if (j < text.length && text[j].isLetter()) {
                        var k = j
                        while (k < text.length && text[k].isLetter()) k++
                        val cmd = text.substring(j, k)
                        if (cmd == "begin") {
                            i = skipNestedEnv(text, i)
                            continue
                        }
                        i = k
                        continue
                    }
                    // 行分隔符 `\\`
                    if (j < text.length && text[j] == '\\' && onRowBreak && depth == 0) {
                        parts.add(text.substring(last, i))
                        i = j + 1
                        last = i
                        continue
                    }
                    i += 2
                    continue
                }
                i++
            }
            parts.add(text.substring(last))
            return parts
        }

        /** 从 [beginIdx] 处的 `\begin` 跳到匹配 `\end{...}` 之后，返回索引。 */
        private fun skipNestedEnv(text: String, beginIdx: Int): Int {
            var i = beginIdx
            var depth = 0
            while (i < text.length) {
                if (text[i] == '\\') {
                    var j = i + 1
                    if (j >= text.length) return text.length
                    if (text[j].isLetter()) {
                        var k = j
                        while (k < text.length && text[k].isLetter()) k++
                        val cmd = text.substring(j, k)
                        if (cmd == "begin") {
                            depth++
                        } else if (cmd == "end") {
                            depth--
                            if (depth <= 0) {
                                var b = k
                                while (b < text.length && text[b].isWhitespace()) b++
                                if (b < text.length && text[b] == '{') {
                                    val e = text.indexOf('}', b)
                                    return if (e > b) e + 1 else text.length
                                }
                                return k
                            }
                        }
                        i = k
                        continue
                    }
                    i += 2
                    continue
                }
                i++
            }
            return text.length
        }

        companion object {
            /** 防止病态输入导致无限循环。 */
            private const val MAX_TOKENS = 20000
        }
    }
}

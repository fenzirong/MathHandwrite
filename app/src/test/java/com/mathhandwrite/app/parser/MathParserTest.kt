package com.mathhandwrite.app.parser

import com.mathhandwrite.app.model.AccentType
import com.mathhandwrite.app.model.DocumentBlock
import com.mathhandwrite.app.model.InlineRun
import com.mathhandwrite.app.model.MathNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LatexMathParser] / [MarkdownLatexParser] / [LatexSymbols] 的单元测试。
 *
 * 重点覆盖真实场景：二次公式、定积分、求和、分段函数、矩阵、
 * 中英混排的 AI 解答，以及各种残缺 LaTeX 的兜底行为。
 */
class MathParserTest {

    // =======================================================================
    // 符号表
    // =======================================================================

    @Test
    fun greek_letters_map_to_unicode() {
        assertEquals("α", LatexSymbols.symbol("alpha"))
        assertEquals("ω", LatexSymbols.symbol("omega"))
        assertEquals("Γ", LatexSymbols.symbol("Gamma"))
        assertEquals("Ω", LatexSymbols.symbol("Omega"))
        assertEquals("ε", LatexSymbols.symbol("varepsilon"))
        assertEquals("φ", LatexSymbols.symbol("varphi"))
        assertEquals("ϑ", LatexSymbols.symbol("vartheta"))
    }

    @Test
    fun relation_and_operator_symbols_are_present() {
        val expected = mapOf(
            "pm" to "±", "mp" to "∓", "times" to "×", "div" to "÷",
            "cdot" to "⋅", "ast" to "∗", "star" to "⋆",
            "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥",
            "ne" to "≠", "neq" to "≠", "approx" to "≈", "equiv" to "≡",
            "sim" to "∼", "simeq" to "≃", "cong" to "≅", "propto" to "∝",
            "ll" to "≪", "gg" to "≫"
        )
        expected.forEach { (cmd, glyph) -> assertEquals("\\$cmd", glyph, LatexSymbols.symbol(cmd)) }
    }

    @Test
    fun set_logic_calculus_and_arrow_symbols_are_present() {
        val expected = mapOf(
            "in" to "∈", "notin" to "∉", "subset" to "⊂", "subseteq" to "⊆",
            "supset" to "⊃", "supseteq" to "⊇", "cup" to "∪", "cap" to "∩",
            "emptyset" to "∅", "varnothing" to "∅", "forall" to "∀", "exists" to "∃",
            "neg" to "¬", "land" to "∧", "lor" to "∨", "infty" to "∞",
            "partial" to "∂", "nabla" to "∇", "because" to "∵", "therefore" to "∴",
            "to" to "→", "rightarrow" to "→", "leftarrow" to "←",
            "leftrightarrow" to "↔", "Rightarrow" to "⇒", "Leftarrow" to "⇐",
            "Leftrightarrow" to "⇔", "iff" to "⇔", "implies" to "⟹", "mapsto" to "↦",
            "angle" to "∠", "triangle" to "△", "perp" to "⊥", "parallel" to "∥",
            "circ" to "∘", "degree" to "°", "prime" to "′",
            "ldots" to "…", "cdots" to "⋯", "vdots" to "⋮", "ddots" to "⋱"
        )
        expected.forEach { (cmd, glyph) -> assertEquals("\\$cmd", glyph, LatexSymbols.symbol(cmd)) }
    }

    @Test
    fun escaped_literal_symbols_are_present() {
        assertEquals("%", LatexSymbols.symbol("%"))
        assertEquals("$", LatexSymbols.symbol("$"))
        assertEquals("{", LatexSymbols.symbol("{"))
        assertEquals("}", LatexSymbols.symbol("}"))
        assertEquals("_", LatexSymbols.symbol("_"))
    }

    @Test
    fun standard_functions_are_marked_upright() {
        val fns = listOf(
            "sin", "cos", "tan", "cot", "sec", "csc",
            "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
            "ln", "log", "lg", "exp", "lim", "max", "min",
            "sup", "inf", "det", "gcd", "mod", "arg", "deg"
        )
        fns.forEach { assertTrue("\\$it", LatexSymbols.isFunction(it)) }
        assertFalse(LatexSymbols.isFunction("alpha"))
        assertFalse(LatexSymbols.isFunction(null))
    }

    @Test
    fun spacing_commands_carry_em_widths() {
        assertEquals(0.1667, LatexSymbols.spaceWidth(",")!!.toDouble(), 0.001)
        assertEquals(0.2778, LatexSymbols.spaceWidth(";")!!.toDouble(), 0.001)
        assertEquals(0.2222, LatexSymbols.spaceWidth(":")!!.toDouble(), 0.001)
        assertEquals(-0.1667, LatexSymbols.spaceWidth("!")!!.toDouble(), 0.001)
        assertEquals(1.0, LatexSymbols.spaceWidth("quad")!!.toDouble(), 0.001)
        assertEquals(2.0, LatexSymbols.spaceWidth("qquad")!!.toDouble(), 0.001)
    }

    // =======================================================================
    // 基础结构
    // =======================================================================

    @Test
    fun fraction_dfrac_and_tfrac_all_produce_fraction() {
        listOf("frac", "dfrac", "tfrac").forEach { cmd ->
            assertTrue("\\$cmd", LatexMathParser.parse("\\$cmd{a}{b}") is MathNode.Fraction)
        }
        val f = LatexMathParser.parse("\\frac{a}{b}") as MathNode.Fraction
        assertEquals(MathNode.Text("a", isItalic = true), f.numerator)
        assertEquals(MathNode.Text("b", isItalic = true), f.denominator)
    }

    @Test
    fun sqrt_plain_and_indexed() {
        val plain = LatexMathParser.parse("\\sqrt{16}")
        assertTrue(plain is MathNode.Sqrt)
        assertTrue((plain as MathNode.Sqrt).index == null)

        val indexed = LatexMathParser.parse("\\sqrt[3]{8}")
        assertTrue(indexed is MathNode.Sqrt)
        assertEquals(MathNode.Text("3", isItalic = false), (indexed as MathNode.Sqrt).index)
    }

    @Test
    fun subscript_superscript_and_mixed_order() {
        val sup = LatexMathParser.parse("x^2") as MathNode.Script
        assertEquals(MathNode.Text("x", isItalic = true), sup.base)
        assertEquals(MathNode.Text("2", isItalic = false), sup.sup)

        val sub = LatexMathParser.parse("x_i") as MathNode.Script
        assertEquals(MathNode.Text("i", isItalic = true), sub.sub)

        val subThenSup = LatexMathParser.parse("x_i^2") as MathNode.Script
        assertEquals(MathNode.Text("i", isItalic = true), subThenSup.sub)
        assertEquals(MathNode.Text("2", isItalic = false), subThenSup.sup)

        val supThenSub = LatexMathParser.parse("x^2_i") as MathNode.Script
        assertEquals(MathNode.Text("i", isItalic = true), supThenSub.sub)
        assertEquals(MathNode.Text("2", isItalic = false), supThenSub.sup)

        val braced = LatexMathParser.parse("x^{2n+1}") as MathNode.Script
        assertTrue(braced.sup is MathNode.Row)
    }

    @Test
    fun big_operators_capture_limits() {
        val sum = LatexMathParser.parse("\\sum_{i=1}^{n}") as MathNode.BigOp
        assertEquals("∑", sum.symbol)
        assertEquals(3, (sum.lower as MathNode.Row).children.size)
        assertEquals(MathNode.Text("n", isItalic = true), sum.upper)

        assertEquals("∏", (LatexMathParser.parse("\\prod_{k=0}^{m}") as MathNode.BigOp).symbol)
        assertEquals("∬", (LatexMathParser.parse("\\iint") as MathNode.BigOp).symbol)
        assertEquals("∮", (LatexMathParser.parse("\\oint") as MathNode.BigOp).symbol)
        assertEquals("⋃", (LatexMathParser.parse("\\bigcup_{A}") as MathNode.BigOp).symbol)
        assertEquals("⋂", (LatexMathParser.parse("\\bigcap_{B}") as MathNode.BigOp).symbol)

        val lim = LatexMathParser.parse("\\lim_{x \\to 0}") as MathNode.BigOp
        assertEquals("lim", lim.symbol)
        assertNotNull(lim.lower)
    }

    @Test
    fun left_right_delimiters() {
        val paren = LatexMathParser.parse("\\left(x+1\\right)") as MathNode.Delimited
        assertEquals("(", paren.left)
        assertEquals(")", paren.right)

        val bracket = LatexMathParser.parse("\\left[a\\right]") as MathNode.Delimited
        assertEquals("[", bracket.left)
        assertEquals("]", bracket.right)

        val bar = LatexMathParser.parse("\\left|x\\right|") as MathNode.Delimited
        assertEquals("|", bar.left)
        assertEquals("|", bar.right)

        val brace = LatexMathParser.parse("\\left\\{x\\right\\}") as MathNode.Delimited
        assertEquals("{", brace.left)
        assertEquals("}", brace.right)

        val invisible = LatexMathParser.parse("\\left.\\frac{a}{b}\\right|") as MathNode.Delimited
        assertEquals("", invisible.left)
        assertEquals("|", invisible.right)
        assertTrue(invisible.content is MathNode.Fraction)
    }

    @Test
    fun accents_map_to_the_right_accent_type() {
        assertEquals(AccentType.VECTOR, (LatexMathParser.parse("\\vec{a}") as MathNode.Accent).type)
        assertEquals(
            AccentType.VECTOR,
            (LatexMathParser.parse("\\overrightarrow{AB}") as MathNode.Accent).type
        )
        assertEquals(
            AccentType.OVERLINE,
            (LatexMathParser.parse("\\overline{x}") as MathNode.Accent).type
        )
        assertEquals(AccentType.OVERLINE, (LatexMathParser.parse("\\bar{x}") as MathNode.Accent).type)
        assertEquals(AccentType.HAT, (LatexMathParser.parse("\\hat{x}") as MathNode.Accent).type)
        assertEquals(AccentType.DOT, (LatexMathParser.parse("\\dot{x}") as MathNode.Accent).type)
        assertEquals(AccentType.TILDE, (LatexMathParser.parse("\\tilde{x}") as MathNode.Accent).type)
    }

    @Test
    fun text_commands_and_blackboard_bold() {
        val text = LatexMathParser.parse("\\text{当}") as MathNode.Text
        assertEquals("当", text.text)
        assertFalse(text.isItalic)

        val bold = LatexMathParser.parse("\\textbf{答}") as MathNode.Text
        assertTrue(bold.isBold)

        val romanRow = LatexMathParser.parse("\\mathrm{d}x") as MathNode.Row
        val first = romanRow.children.first()
        assertTrue(first is MathNode.Text)
        assertFalse((first as MathNode.Text).isItalic)

        assertEquals("ℝ", (LatexMathParser.parse("\\mathbb{R}") as MathNode.Text).text)
        assertEquals("ℕ", (LatexMathParser.parse("\\mathbb{N}") as MathNode.Text).text)
        assertEquals("ℤ", (LatexMathParser.parse("\\mathbb{Z}") as MathNode.Text).text)
        assertEquals("ℚ", (LatexMathParser.parse("\\mathbb{Q}") as MathNode.Text).text)
        assertEquals("ℂ", (LatexMathParser.parse("\\mathbb{C}") as MathNode.Text).text)
    }

    @Test
    fun spacing_commands_become_space_nodes() {
        val quad = LatexMathParser.parse("a\\quad b") as MathNode.Row
        assertTrue(quad.children.any { it is MathNode.Space && it.widthEm == 1.0f })

        val qquad = LatexMathParser.parse("a\\qquad b") as MathNode.Row
        assertTrue(qquad.children.any { it is MathNode.Space && it.widthEm == 2.0f })

        val thin = LatexMathParser.parse("a\\,b") as MathNode.Row
        assertTrue(thin.children.any { it is MathNode.Space })
    }

    // =======================================================================
    // 真实公式
    // =======================================================================

    @Test
    fun quadratic_formula_parses() {
        val node = LatexMathParser.parse("x=\\frac{-b\\pm\\sqrt{b^{2}-4ac}}{2a}")
        assertTrue(node is MathNode.Row)
        val row = node as MathNode.Row

        val fraction = row.children.filterIsInstance<MathNode.Fraction>().firstOrNull()
        assertNotNull("quadratic formula must contain a fraction", fraction)
        assertTrue("numerator must contain a sqrt", containsSqrt(fraction!!.numerator))

        val flat = flatten(row)
        assertTrue("must contain ±", flat.contains("±"))
        assertTrue("must contain √", flat.contains("√"))
    }

    @Test
    fun definite_integral_parses() {
        val node = LatexMathParser.parse(
            "\\int_{0}^{1}\\left(4x^{2}-4x\\right)\\,\\mathrm{d}x=\\frac{4}{3}-2"
        )
        assertTrue(node is MathNode.Row)
        val row = node as MathNode.Row

        val bigOp = row.children.filterIsInstance<MathNode.BigOp>().firstOrNull()
        assertNotNull("integral must be a BigOp", bigOp)
        assertEquals("∫", bigOp!!.symbol)
        assertNotNull(bigOp.lower)
        assertNotNull(bigOp.upper)

        assertTrue("must contain \\left( ... \\right)", row.children.any { it is MathNode.Delimited })
        assertTrue("must contain a fraction", row.children.any { it is MathNode.Fraction })
    }

    @Test
    fun summation_with_limits_parses() {
        val node = LatexMathParser.parse("\\sum_{i=1}^{n}i^{2}=\\frac{n(n+1)(2n+1)}{6}")
        val row = node as MathNode.Row
        val sum = row.children.filterIsInstance<MathNode.BigOp>().first()
        assertEquals("∑", sum.symbol)
        assertNotNull(sum.lower)
        assertNotNull(sum.upper)
        assertTrue(row.children.any { it is MathNode.Fraction })
    }

    @Test
    fun nested_radical_and_fraction_parse() {
        val node = LatexMathParser.parse("\\sqrt{\\frac{a^{2}+b^{2}}{2}}")
        assertTrue(node is MathNode.Sqrt)
        assertTrue((node as MathNode.Sqrt).radicand is MathNode.Fraction)
    }

    // =======================================================================
    // 环境
    // =======================================================================

    @Test
    fun cases_environment_becomes_matrix_with_brace_delimiter() {
        val node = LatexMathParser.parse("\\begin{cases} a+b+c=0 \\\\ a-b+c=8 \\end{cases}")
        assertTrue(node is MathNode.Matrix)
        val m = node as MathNode.Matrix
        assertEquals("{", m.leftDelim)
        assertEquals("", m.rightDelim)
        assertEquals(2, m.rows.size)
        assertEquals(1, m.rows[0].size)
        assertEquals(1, m.rows[1].size)
    }

    @Test
    fun pmatrix_bmatrix_vmatrix_and_matrix_delimiters() {
        val p = LatexMathParser.parse(
            "\\begin{pmatrix} 1 & 2 \\\\ 3 & 4 \\end{pmatrix}"
        ) as MathNode.Matrix
        assertEquals("(", p.leftDelim)
        assertEquals(")", p.rightDelim)
        assertEquals(2, p.rows.size)
        assertEquals(2, p.rows[0].size)

        val b = LatexMathParser.parse(
            "\\begin{bmatrix} a & b \\\\ c & d \\end{bmatrix}"
        ) as MathNode.Matrix
        assertEquals("[", b.leftDelim)
        assertEquals("]", b.rightDelim)

        val v = LatexMathParser.parse(
            "\\begin{vmatrix} a & b \\\\ c & d \\end{vmatrix}"
        ) as MathNode.Matrix
        assertEquals("|", v.leftDelim)
        assertEquals("|", v.rightDelim)

        val plain = LatexMathParser.parse(
            "\\begin{matrix} 1 & 0 \\\\ 0 & 1 \\end{matrix}"
        ) as MathNode.Matrix
        assertEquals("", plain.leftDelim)
        assertEquals("", plain.rightDelim)
    }

    @Test
    fun aligned_environment_splits_rows_and_columns() {
        val node = LatexMathParser.parse(
            "\\begin{aligned} x &= 1 \\\\ y &= 2 \\end{aligned}"
        ) as MathNode.Matrix
        assertEquals(2, node.rows.size)
        assertTrue(node.rows[0].size >= 2)
        assertTrue(node.rows[1].size >= 2)
    }

    @Test
    fun align_star_environment_is_supported() {
        val node = LatexMathParser.parse(
            "\\begin{align*} a &= b + c \\\\ d &= e \\end{align*}"
        ) as MathNode.Matrix
        assertEquals(2, node.rows.size)
        assertEquals("", node.leftDelim)
    }

    @Test
    fun nested_fraction_inside_matrix_cell() {
        val node = LatexMathParser.parse(
            "\\begin{pmatrix} \\frac{1}{2} & 3 \\\\ 4 & \\frac{5}{6} \\end{pmatrix}"
        ) as MathNode.Matrix
        assertEquals(2, node.rows.size)
        assertTrue(node.rows[0][0] is MathNode.Fraction)
        assertTrue(node.rows[1][1] is MathNode.Fraction)
    }

    // =======================================================================
    // 容错
    // =======================================================================

    @Test
    fun malformed_latex_never_throws() {
        val nasty = listOf(
            "\\frac{a}",
            "\\frac{}{}",
            "\\sqrt",
            "\\sqrt[",
            "x^",
            "x_",
            "^2",
            "_i",
            "{{{{{{",
            "}}}}",
            "\\left( x",
            "\\right)",
            "\\begin{cases} a \\\\ b",
            "\\begin{matrix} 1 & 2",
            "\\end{cases}",
            "\\text{中文没闭合",
            "\\unknowncommand{arg}",
            "\\\\\\",
            "",
            "   ",
            "$$",
            "\\",
            "a & b & c",
            "\\frac{\\frac{\\frac{a}{b}}{c}}{d}",
            "\\begin{pmatrix}\\begin{matrix}1\\end{matrix}\\end{pmatrix}"
        )
        nasty.forEach { input ->
            val node = LatexMathParser.parse(input) // 不得抛异常
            assertNotNull("input=<$input>", node)
        }
    }

    @Test
    fun unclosed_environment_still_yields_content() {
        val node = LatexMathParser.parse("\\begin{cases} x=1 \\\\ y=2")
        assertTrue(node is MathNode.Matrix)
        assertEquals(2, (node as MathNode.Matrix).rows.size)
    }

    @Test
    fun unknown_command_degrades_to_text() {
        val node = LatexMathParser.parse("\\foobarbaz")
        assertTrue(node is MathNode.Text)
        assertEquals("foobarbaz", (node as MathNode.Text).text)
    }

    @Test
    fun blank_input_produces_empty_text() {
        assertEquals(MathNode.Text(""), LatexMathParser.parse(""))
        assertEquals(MathNode.Text(""), LatexMathParser.parse("   "))
    }

    // =======================================================================
    // Markdown 块级解析
    // =======================================================================

    @Test
    fun headings_bullets_and_rules() {
        val md = listOf(
            "# 标题一",
            "## 标题二",
            "### 标题三",
            "- 第一项",
            "* 第二项",
            "• 第三项",
            "1. 有序一",
            "（2）全角二",
            "(3) 半角三",
            "① 圆圈一",
            "---",
            "***",
            "___"
        ).joinToString("\n")

        val blocks = MarkdownLatexParser.parse(md)

        val headings = blocks.filterIsInstance<DocumentBlock.Heading>()
        assertEquals(3, headings.size)
        assertEquals(1, headings[0].level)
        assertEquals(2, headings[1].level)
        assertEquals(3, headings[2].level)

        val bullets = blocks.filterIsInstance<DocumentBlock.BulletItem>()
        assertEquals(7, bullets.size)
        assertEquals("•", bullets[0].prefix)
        assertEquals("•", bullets[1].prefix)
        assertEquals("•", bullets[2].prefix)
        assertEquals("1.", bullets[3].prefix)
        assertEquals("（2）", bullets[4].prefix)
        assertEquals("3.", bullets[5].prefix)
        assertEquals("①", bullets[6].prefix)

        val rules = blocks.filterIsInstance<DocumentBlock.HorizontalRule>()
        assertEquals(3, rules.size)
    }

    @Test
    fun blank_lines_and_paragraph_merging() {
        val blocks = MarkdownLatexParser.parse("第一段。\n\n第二段。\n附带续行。")
        assertTrue(blocks[0] is DocumentBlock.Paragraph)
        assertTrue(blocks[1] is DocumentBlock.BlankLine)
        assertTrue(blocks[2] is DocumentBlock.Paragraph)

        val second = blocks[2] as DocumentBlock.Paragraph
        val text = second.runs.filterIsInstance<InlineRun.TextRun>().joinToString("") { it.text }
        assertTrue(text.contains("第二段"))
        assertTrue(text.contains("附带续行"))
    }

    @Test
    fun display_math_multi_line_and_single_line() {
        val md = listOf(
            "前文",
            "$$",
            "\\frac{a}{b} = c",
            "$$",
            "后文",
            "\$\$x^{2}\$\$"
        ).joinToString("\n")

        val blocks = MarkdownLatexParser.parse(md)
        val displays = blocks.filterIsInstance<DocumentBlock.DisplayMath>()
        assertEquals(2, displays.size)
        assertTrue("first display must contain a fraction", containsFraction(displays[0].node))
        assertTrue(displays[1].node is MathNode.Script)
    }

    @Test
    fun bracket_display_math_works() {
        val md = "\\[\n\\int_0^1 x\\,dx = \\frac{1}{2}\n\\]"
        val blocks = MarkdownLatexParser.parse(md)
        val display = blocks.filterIsInstance<DocumentBlock.DisplayMath>().single()
        assertTrue(display.latex.contains("int"))
        assertTrue(containsFraction(display.node))
    }

    @Test
    fun inline_dollar_and_paren_math() {
        val blocks = MarkdownLatexParser.parse("设 \\(a=1\\) 且 \$b=2\$，求 \$a+b\$。")
        val para = blocks.filterIsInstance<DocumentBlock.Paragraph>().single()
        val maths = para.runs.filterIsInstance<InlineRun.InlineMath>()
        assertEquals(3, maths.size)
        assertEquals("a=1", maths[0].latex)
        assertEquals("b=2", maths[1].latex)
        assertEquals("a+b", maths[2].latex)
        maths.forEach { assertNotNull(it.node) }
    }

    @Test
    fun currency_dollars_are_not_treated_as_math() {
        val blocks = MarkdownLatexParser.parse("这本书 \$12 元，那本 \$25 元。")
        val para = blocks.filterIsInstance<DocumentBlock.Paragraph>().single()
        assertTrue(
            "currency must not become InlineMath",
            para.runs.none { it is InlineRun.InlineMath }
        )
        val text = para.runs.filterIsInstance<InlineRun.TextRun>().joinToString("") { it.text }
        assertTrue(text.contains("12"))
        assertTrue(text.contains("25"))
    }

    @Test
    fun unmatched_dollar_stays_as_text() {
        val blocks = MarkdownLatexParser.parse("只有左定界符 \$x+1 没有闭合")
        val para = blocks.filterIsInstance<DocumentBlock.Paragraph>().single()
        assertTrue(para.runs.none { it is InlineRun.InlineMath })
    }

    @Test
    fun bold_and_italic_runs() {
        val blocks = MarkdownLatexParser.parse("这是 **重点** 和 *斜体*，以及 _下划线斜体_。")
        val para = blocks.filterIsInstance<DocumentBlock.Paragraph>().single()
        assertTrue(para.runs.any { it is InlineRun.TextRun && it.bold })
        assertTrue(para.runs.any { it is InlineRun.TextRun && it.italic })
    }

    // =======================================================================
    // 中文 AI 解答端到端
    // =======================================================================

    @Test
    fun chinese_ai_solution_parses_end_to_end() {
        val md = """
            # 高中数学 · 二次函数与定积分 手写笔记

            ## 一、题目

            已知二次函数 ${'$'}f(x)=ax^{2}+bx+c${'$'} 满足 ${'$'}f(1)=0${'$'}，${'$'}f(-1)=8${'$'}，且图象顶点横坐标为 ${'$'}\dfrac{1}{2}${'$'}，求 ${'$'}f(x)${'$'} 的解析式与最小值。

            ## 二、解题步骤

            **步骤 1 · 由顶点横坐标得到 ${'$'}b${'$'} 与 ${'$'}a${'$'} 的关系**

            ${'$'}${'$'}
            -\frac{b}{2a}=\frac{1}{2}\quad\Longrightarrow\quad b=-a
            ${'$'}${'$'}

            ${'$'}${'$'}
            \begin{cases} a+b+c=0 \\ a-b+c=8 \end{cases}
            ${'$'}${'$'}

            因此当 ${'$'}x=\dfrac{1}{2}${'$'} 时取得最小值 ${'$'}f_{\min}=-1${'$'}。

            ${'$'}${'$'}
            \int_{0}^{1}\left(4x^{2}-4x\right)\,\mathrm{d}x=\frac{4}{3}-2=-\frac{2}{3}
            ${'$'}${'$'}

            - 解析式：${'$'}f(x)=4x^{2}-4x${'$'}
            - 最小值：${'$'}-1${'$'}，在 ${'$'}x=\dfrac{1}{2}${'$'} 处取得
        """.trimIndent()

        val blocks = MarkdownLatexParser.parse(md)
        assertTrue(blocks.isNotEmpty())

        // 标题
        val headings = blocks.filterIsInstance<DocumentBlock.Heading>()
        assertTrue("expected at least 3 headings", headings.size >= 3)
        assertEquals(1, headings.first().level)

        // 独立公式：3 段
        val displays = blocks.filterIsInstance<DocumentBlock.DisplayMath>()
        assertEquals(3, displays.size)
        assertTrue("display 1 must contain a fraction", containsFraction(displays[0].node))
        assertTrue("display 2 must be the cases matrix", displays[1].node is MathNode.Matrix)
        assertTrue("display 3 must contain an integral", containsBigOp(displays[2].node))

        // 行内公式
        val inline = blocks
            .filterIsInstance<DocumentBlock.Paragraph>()
            .flatMap { it.runs }
            .filterIsInstance<InlineRun.InlineMath>()
        assertTrue("expected inline math runs", inline.size >= 4)
        assertTrue(inline.any { it.latex.contains("ax^{2}") })

        // 列表
        val bullets = blocks.filterIsInstance<DocumentBlock.BulletItem>()
        assertEquals(2, bullets.size)
        assertTrue(bullets.all { item -> item.runs.any { run -> run is InlineRun.InlineMath } })
    }

    @Test
    fun mixed_chinese_english_and_math_survives() {
        val md = "In 数学, we write \$x^2 + y^2 = r^2\$ — 这是 **圆方程** (circle equation)。"
        val blocks = MarkdownLatexParser.parse(md)
        val para = blocks.filterIsInstance<DocumentBlock.Paragraph>().single()
        assertTrue(para.runs.any { it is InlineRun.InlineMath })
        assertTrue(para.runs.any { it is InlineRun.TextRun && it.bold })

        val text = para.runs.filterIsInstance<InlineRun.TextRun>().joinToString("") { it.text }
        assertTrue(text.contains("数学"))
        assertTrue(text.contains("circle equation"))
    }

    @Test
    fun empty_markdown_yields_empty_list() {
        assertTrue(MarkdownLatexParser.parse("").isEmpty())
    }

    // =======================================================================
    // 工具
    // =======================================================================

    private fun containsFraction(node: MathNode): Boolean = walk(node) { it is MathNode.Fraction }

    private fun containsSqrt(node: MathNode): Boolean = walk(node) { it is MathNode.Sqrt }

    private fun containsBigOp(node: MathNode): Boolean = walk(node) { it is MathNode.BigOp }

    private fun walk(node: MathNode, predicate: (MathNode) -> Boolean): Boolean {
        if (predicate(node)) return true
        return when (node) {
            is MathNode.Row -> node.children.any { walk(it, predicate) }
            is MathNode.Fraction ->
                walk(node.numerator, predicate) || walk(node.denominator, predicate)
            is MathNode.Sqrt ->
                walk(node.radicand, predicate) || (node.index?.let { walk(it, predicate) } ?: false)
            is MathNode.Script ->
                walk(node.base, predicate) ||
                    (node.sub?.let { walk(it, predicate) } ?: false) ||
                    (node.sup?.let { walk(it, predicate) } ?: false)
            is MathNode.BigOp ->
                (node.lower?.let { walk(it, predicate) } ?: false) ||
                    (node.upper?.let { walk(it, predicate) } ?: false)
            is MathNode.Delimited -> walk(node.content, predicate)
            is MathNode.Matrix -> node.rows.any { row -> row.any { walk(it, predicate) } }
            is MathNode.Accent -> walk(node.content, predicate)
            is MathNode.Text, is MathNode.Symbol, is MathNode.Space -> false
        }
    }

    /** 把 AST 摊平成文字，便于做包含性断言。 */
    private fun flatten(node: MathNode): String {
        val sb = StringBuilder()
        fun visit(n: MathNode) {
            when (n) {
                is MathNode.Row -> n.children.forEach { visit(it) }
                is MathNode.Text -> sb.append(n.text)
                is MathNode.Symbol -> sb.append(n.unicode)
                is MathNode.Fraction -> {
                    visit(n.numerator); sb.append('/'); visit(n.denominator)
                }
                is MathNode.Sqrt -> {
                    sb.append('√'); visit(n.radicand)
                }
                is MathNode.Script -> {
                    visit(n.base)
                    n.sub?.let { sb.append('_'); visit(it) }
                    n.sup?.let { sb.append('^'); visit(it) }
                }
                is MathNode.BigOp -> {
                    sb.append(n.symbol)
                    n.lower?.let { visit(it) }
                    n.upper?.let { visit(it) }
                }
                is MathNode.Delimited -> {
                    sb.append(n.left); visit(n.content); sb.append(n.right)
                }
                is MathNode.Matrix -> n.rows.forEach { row ->
                    row.forEach { visit(it) }
                    sb.append(';')
                }
                is MathNode.Accent -> visit(n.content)
                is MathNode.Space -> sb.append(' ')
            }
        }
        visit(node)
        return sb.toString()
    }
}

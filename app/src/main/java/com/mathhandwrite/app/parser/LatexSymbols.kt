package com.mathhandwrite.app.parser

import com.mathhandwrite.app.model.AccentType

/**
 * LaTeX 命令 → Unicode 字形的集中映射表。
 *
 * 设计约定：
 * - 键是 **不带反斜杠** 的命令名（`\alpha` → `"alpha"`）。
 * - 值是可安全渲染进文字的 Unicode 字符串（`"α"`、`"≤"`、`"…"` 等）。
 * - 表本身是不可变数据，解析器只做查表，不做二次解释。
 *
 * 覆盖范围：希腊字母、关系/算术符号、集合与逻辑、微积分、箭头、几何与杂项、
 * 标准直立函数名、大型运算符、显式空白宽度、重音类型、黑板粗体字母。
 */
object LatexSymbols {

    // -----------------------------------------------------------------------
    // 希腊字母（小写）
    // -----------------------------------------------------------------------

    private val greekLower: Map<String, String> = mapOf(
        "alpha" to "α",
        "beta" to "β",
        "gamma" to "γ",
        "delta" to "δ",
        "epsilon" to "ϵ",
        "varepsilon" to "ε",
        "zeta" to "ζ",
        "eta" to "η",
        "theta" to "θ",
        "vartheta" to "ϑ",
        "iota" to "ι",
        "kappa" to "κ",
        "varkappa" to "ϰ",
        "lambda" to "λ",
        "mu" to "μ",
        "nu" to "ν",
        "xi" to "ξ",
        "omicron" to "ο",
        "pi" to "π",
        "varpi" to "ϖ",
        "rho" to "ρ",
        "varrho" to "ϱ",
        "sigma" to "σ",
        "varsigma" to "ς",
        "tau" to "τ",
        "upsilon" to "υ",
        "phi" to "ϕ",
        "varphi" to "φ",
        "chi" to "χ",
        "psi" to "ψ",
        "omega" to "ω"
    )

    // -----------------------------------------------------------------------
    // 希腊字母（大写；LaTeX 中只有部分是独立命令）
    // -----------------------------------------------------------------------

    private val greekUpper: Map<String, String> = mapOf(
        "Gamma" to "Γ",
        "Delta" to "Δ",
        "Theta" to "Θ",
        "Lambda" to "Λ",
        "Xi" to "Ξ",
        "Pi" to "Π",
        "Sigma" to "Σ",
        "Upsilon" to "Υ",
        "Phi" to "Φ",
        "Psi" to "Ψ",
        "Omega" to "Ω"
    )

    // -----------------------------------------------------------------------
    // 关系与二元运算符
    // -----------------------------------------------------------------------

    private val relations: Map<String, String> = mapOf(
        "pm" to "±",
        "mp" to "∓",
        "times" to "×",
        "div" to "÷",
        "cdot" to "⋅",
        "cdotp" to "·",
        "ast" to "∗",
        "star" to "⋆",
        "bullet" to "•",
        "bigcirc" to "○",
        "diamond" to "⋄",
        "triangleleft" to "◁",
        "triangleright" to "▷",
        "le" to "≤",
        "leq" to "≤",
        "leqslant" to "⩽",
        "ge" to "≥",
        "geq" to "≥",
        "geqslant" to "⩾",
        "ne" to "≠",
        "neq" to "≠",
        "approx" to "≈",
        "equiv" to "≡",
        "sim" to "∼",
        "simeq" to "≃",
        "cong" to "≅",
        "propto" to "∝",
        "ll" to "≪",
        "gg" to "≫",
        "lt" to "<",
        "gt" to ">",
        "doteq" to "≐",
        "asymp" to "≍",
        "prec" to "≺",
        "succ" to "≻",
        "preceq" to "⪯",
        "succeq" to "⪰",
        "oplus" to "⊕",
        "ominus" to "⊖",
        "otimes" to "⊗",
        "oslash" to "⊘",
        "odot" to "⊙",
        "boxplus" to "⊞",
        "boxminus" to "⊟",
        "boxtimes" to "⊠",
        "boxdot" to "⊡",
        "uplus" to "⊎",
        "sqcup" to "⊔",
        "sqcap" to "⊓",
        "amalg" to "⨿",
        "wr" to "≀",
        "dagger" to "†",
        "ddagger" to "‡",
        "S" to "§",
        "copyright" to "©",
        "pounds" to "£"
    )

    // -----------------------------------------------------------------------
    // 集合、逻辑、微积分
    // -----------------------------------------------------------------------

    private val logicAndSets: Map<String, String> = mapOf(
        "in" to "∈",
        "notin" to "∉",
        "ni" to "∋",
        "subset" to "⊂",
        "subseteq" to "⊆",
        "subsetneq" to "⊊",
        "supset" to "⊃",
        "supseteq" to "⊇",
        "supsetneq" to "⊋",
        "cup" to "∪",
        "cap" to "∩",
        "setminus" to "∖",
        "smallsetminus" to "∖",
        "emptyset" to "∅",
        "varnothing" to "∅",
        "forall" to "∀",
        "exists" to "∃",
        "nexists" to "∄",
        "neg" to "¬",
        "lnot" to "¬",
        "land" to "∧",
        "wedge" to "∧",
        "lor" to "∨",
        "vee" to "∨",
        "therefore" to "∴",
        "because" to "∵",
        "infty" to "∞",
        "partial" to "∂",
        "nabla" to "∇",
        "top" to "⊤",
        "vdash" to "⊢",
        "models" to "⊨",
        "angle" to "∠",
        "measuredangle" to "∡",
        "aleph" to "ℵ",
        "hbar" to "ℏ",
        "ell" to "ℓ",
        "Re" to "ℜ",
        "Im" to "ℑ",
        "wp" to "℘",
        "prime" to "′",
        "degree" to "°"
    )

    // -----------------------------------------------------------------------
    // 箭头
    // -----------------------------------------------------------------------

    private val arrows: Map<String, String> = mapOf(
        "to" to "→",
        "rightarrow" to "→",
        "leftarrow" to "←",
        "gets" to "←",
        "leftrightarrow" to "↔",
        "Rightarrow" to "⇒",
        "Leftarrow" to "⇐",
        "Leftrightarrow" to "⇔",
        "iff" to "⇔",
        "implies" to "⟹",
        "impliedby" to "⟸",
        "mapsto" to "↦",
        "longmapsto" to "⟼",
        "longrightarrow" to "⟶",
        "longleftarrow" to "⟵",
        "longleftrightarrow" to "⟷",
        "Longrightarrow" to "⟹",
        "Longleftarrow" to "⟸",
        "Longleftrightarrow" to "⟺",
        "hookrightarrow" to "↪",
        "hookleftarrow" to "↩",
        "rightharpoonup" to "⇀",
        "leftharpoonup" to "↼",
        "rightleftharpoons" to "⇌",
        "uparrow" to "↑",
        "downarrow" to "↓",
        "updownarrow" to "↕",
        "nearrow" to "↗",
        "searrow" to "↘",
        "swarrow" to "↙",
        "nwarrow" to "↖",
        "rightsquigarrow" to "⇝",
        "leadsto" to "⇝"
    )

    // -----------------------------------------------------------------------
    // 几何、杂项、定界符、转义字符
    // -----------------------------------------------------------------------

    private val misc: Map<String, String> = mapOf(
        "triangle" to "△",
        "perp" to "⊥",
        "parallel" to "∥",
        "nparallel" to "∦",
        "mid" to "∣",
        "nmid" to "∤",
        "circ" to "∘",
        "ldots" to "…",
        "dots" to "…",
        "cdots" to "⋯",
        "vdots" to "⋮",
        "ddots" to "⋱",
        "dotsb" to "⋯",
        "dotsc" to "…",
        "%" to "%",
        "$" to "$",
        "&" to "&",
        "#" to "#",
        "_" to "_",
        "{" to "{",
        "}" to "}",
        "lbrace" to "{",
        "rbrace" to "}",
        "lbrack" to "[",
        "rbrack" to "]",
        "langle" to "⟨",
        "rangle" to "⟩",
        "lfloor" to "⌊",
        "rfloor" to "⌋",
        "lceil" to "⌈",
        "rceil" to "⌉",
        "vert" to "|",
        "lvert" to "|",
        "rvert" to "|",
        "Vert" to "‖",
        "lVert" to "‖",
        "rVert" to "‖",
        "|" to "‖",
        "backslash" to "\\",
        "square" to "□",
        "blacksquare" to "■",
        "checkmark" to "✓",
        "clubsuit" to "♣",
        "diamondsuit" to "♢",
        "heartsuit" to "♡",
        "spadesuit" to "♠"
    )

    // -----------------------------------------------------------------------
    // 标准直立函数名（Unicode 无专用字形，直接用正体单词）
    // -----------------------------------------------------------------------

    val FUNCTIONS: Map<String, String> = mapOf(
        "sin" to "sin",
        "cos" to "cos",
        "tan" to "tan",
        "cot" to "cot",
        "sec" to "sec",
        "csc" to "csc",
        "arcsin" to "arcsin",
        "arccos" to "arccos",
        "arctan" to "arctan",
        "sinh" to "sinh",
        "cosh" to "cosh",
        "tanh" to "tanh",
        "coth" to "coth",
        "ln" to "ln",
        "log" to "log",
        "lg" to "lg",
        "exp" to "exp",
        "lim" to "lim",
        "limsup" to "lim sup",
        "liminf" to "lim inf",
        "max" to "max",
        "min" to "min",
        "sup" to "sup",
        "inf" to "inf",
        "det" to "det",
        "gcd" to "gcd",
        "mod" to "mod",
        "bmod" to "mod",
        "arg" to "arg",
        "deg" to "deg",
        "dim" to "dim",
        "ker" to "ker",
        "hom" to "hom",
        "Pr" to "Pr",
        "sgn" to "sgn"
    )

    // -----------------------------------------------------------------------
    // 大型运算符（供 BigOp 使用，含上下限排版）
    // -----------------------------------------------------------------------

    val BIG_OPERATORS: Map<String, String> = mapOf(
        "sum" to "∑",
        "prod" to "∏",
        "coprod" to "∐",
        "int" to "∫",
        "iint" to "∬",
        "iiint" to "∭",
        "iiiint" to "⨌",
        "oint" to "∮",
        "oiint" to "∯",
        "oiiint" to "∰",
        "bigcup" to "⋃",
        "bigcap" to "⋂",
        "bigvee" to "⋁",
        "bigwedge" to "⋀",
        "bigoplus" to "⨁",
        "bigotimes" to "⨂",
        "bigodot" to "⨀",
        "biguplus" to "⨄",
        "bigsqcup" to "⨆",
        "lim" to "lim"
    )

    // -----------------------------------------------------------------------
    // 显式空白宽度（单位 em，负值为收紧）
    // -----------------------------------------------------------------------

    val SPACES: Map<String, Float> = mapOf(
        "," to 0.1667f,
        ";" to 0.2778f,
        ":" to 0.2222f,
        "!" to -0.1667f,
        " " to 0.25f,
        "thinspace" to 0.1667f,
        "medspace" to 0.2222f,
        "thickspace" to 0.2778f,
        "negthinspace" to -0.1667f,
        "negmedspace" to -0.2222f,
        "negthickspace" to -0.2778f,
        "enspace" to 0.5f,
        "enskip" to 0.5f,
        "quad" to 1.0f,
        "qquad" to 2.0f
    )

    // -----------------------------------------------------------------------
    // 文本 / 字体命令
    // -----------------------------------------------------------------------

    val TEXT_COMMANDS: Set<String> = setOf(
        "text", "textrm", "textnormal", "textup", "textsf", "texttt",
        "textbf", "textit", "textsl", "emph", "mbox", "hbox",
        "mathrm", "mathbf", "mathit", "mathsf", "mathtt", "mathbb", "Bbb",
        "mathcal", "mathscr", "mathfrak", "boldsymbol", "bm",
        "operatorname", "operatornamewithlimits"
    )

    /** 需要加粗渲染的文本命令。 */
    val BOLD_COMMANDS: Set<String> = setOf(
        "textbf", "mathbf", "boldsymbol", "bm"
    )

    /** 需要斜体渲染的文本命令。 */
    val ITALIC_COMMANDS: Set<String> = setOf(
        "textit", "textsl", "emph", "mathit", "mathcal", "mathscr", "mathfrak"
    )

    // -----------------------------------------------------------------------
    // 重音
    // -----------------------------------------------------------------------

    val ACCENTS: Map<String, AccentType> = mapOf(
        "vec" to AccentType.VECTOR,
        "overrightarrow" to AccentType.VECTOR,
        "overline" to AccentType.OVERLINE,
        "bar" to AccentType.OVERLINE,
        "hat" to AccentType.HAT,
        "widehat" to AccentType.HAT,
        "check" to AccentType.HAT,
        "dot" to AccentType.DOT,
        "ddot" to AccentType.DOT,
        "dddot" to AccentType.DOT,
        "tilde" to AccentType.TILDE,
        "widetilde" to AccentType.TILDE
    )

    // -----------------------------------------------------------------------
    // 黑板粗体
    // -----------------------------------------------------------------------

    val BLACKBOARD: Map<Char, String> = mapOf(
        'R' to "ℝ",
        'N' to "ℕ",
        'Z' to "ℤ",
        'Q' to "ℚ",
        'C' to "ℂ",
        'H' to "ℍ",
        'P' to "ℙ",
        'F' to "𝔽",
        'B' to "𝔹",
        'A' to "𝔸",
        'E' to "𝔼",
        'K' to "𝕂",
        '1' to "𝟙"
    )

    // -----------------------------------------------------------------------
    // 合并总表
    // -----------------------------------------------------------------------

    /** 全量符号表：命令名（不带 `\`）→ Unicode 字形。 */
    val SYMBOLS: Map<String, String> =
        greekLower + greekUpper + relations + logicAndSets + arrows + misc + FUNCTIONS

    /** 便捷查表，未命中返回 `null`。 */
    fun symbol(command: String): String? = SYMBOLS[command]

    /** 是否是需要直立排版的函数名。 */
    fun isFunction(command: String?): Boolean =
        command != null && FUNCTIONS.containsKey(command)

    /** 是否是大型运算符（需要上下限排版）。 */
    fun isBigOperator(command: String?): Boolean =
        command != null && BIG_OPERATORS.containsKey(command)

    /** 显式空白命令的宽度（em）；不是空白命令返回 `null`。 */
    fun spaceWidth(command: String?): Float? =
        if (command == null) null else SPACES[command]
}

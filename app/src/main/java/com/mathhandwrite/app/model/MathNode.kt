package com.mathhandwrite.app.model

/**
 * Types of accents that can be applied over a math expression
 * (e.g. vector arrow, overline, hat, dot, tilde).
 */
enum class AccentType {
    VECTOR,
    OVERLINE,
    HAT,
    DOT,
    TILDE
}

/**
 * Immutable AST for mathematical expressions.
 *
 * Every node is a plain data class so structural equality, `copy`, and
 * exhaustive `when` dispatch work without extra boilerplate. The tree is
 * renderer-agnostic: layout, LaTeX generation, and OCR all consume this AST.
 */
sealed interface MathNode {

    /** Horizontal sequence of nodes rendered left to right. */
    data class Row(val children: List<MathNode>) : MathNode

    /** Literal text, optionally italic and/or bold. */
    data class Text(
        val text: String,
        val isItalic: Boolean = false,
        val isBold: Boolean = false
    ) : MathNode

    /** A single Unicode math symbol such as "+", "∑", "√". */
    data class Symbol(val unicode: String) : MathNode

    /** Vertical fraction. */
    data class Fraction(
        val numerator: MathNode,
        val denominator: MathNode
    ) : MathNode

    /** Radical; when [index] is non-null it renders as an n-th root. */
    data class Sqrt(
        val radicand: MathNode,
        val index: MathNode? = null
    ) : MathNode

    /** Base with optional subscript and superscript. */
    data class Script(
        val base: MathNode,
        val sub: MathNode? = null,
        val sup: MathNode? = null
    ) : MathNode

    /** Large operator (sum, product, integral) with optional limits. */
    data class BigOp(
        val symbol: String,
        val lower: MathNode? = null,
        val upper: MathNode? = null
    ) : MathNode

    /** Content wrapped in scalable delimiters, e.g. parentheses or brackets. */
    data class Delimited(
        val left: String,
        val right: String,
        val content: MathNode
    ) : MathNode

    /** Row-major matrix with configurable delimiters. */
    data class Matrix(
        val rows: List<List<MathNode>>,
        val leftDelim: String = "(",
        val rightDelim: String = ")"
    ) : MathNode

    /** Accent mark drawn above [content]. */
    data class Accent(
        val type: AccentType,
        val content: MathNode
    ) : MathNode

    /** Explicit horizontal whitespace measured in em units. */
    data class Space(val widthEm: Float) : MathNode
}

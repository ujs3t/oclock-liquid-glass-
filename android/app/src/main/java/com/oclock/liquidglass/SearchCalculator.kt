package com.oclock.liquidglass

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

internal data class SearchCalculation(
    val expression: String,
    val result: String
)

/** Small, bounded arithmetic parser for Spotlight; never evaluates user text as code. */
internal object SearchCalculator {
    private const val MAX_EXPRESSION_LENGTH = 64

    fun evaluate(input: String): SearchCalculation? {
        if (input.length > MAX_EXPRESSION_LENGTH) return null
        val normalized = normalize(input).trim()
        if (normalized.isEmpty() || normalized.length > MAX_EXPRESSION_LENGTH) return null
        if (normalized.count { it == '=' } > 1) return null

        val equalsAt = normalized.indexOf('=')
        val expression = (if (equalsAt >= 0) normalized.substring(0, equalsAt) else normalized).trim()
        if (expression.isEmpty()) return null
        val parser = Parser(expression)
        val value = parser.parse() ?: return null
        if (parser.binaryOperatorCount == 0 || !value.isFinite() || abs(value) > 1.0e15) return null

        // An optional typed right-hand side is accepted only when it matches the calculated value.
        val suppliedResult = if (equalsAt >= 0) normalized.substring(equalsAt + 1).trim() else ""
        if (suppliedResult.isNotEmpty()) {
            val resultParser = Parser(suppliedResult)
            val typedValue = resultParser.parse() ?: return null
            if (!typedValue.isFinite() || abs(typedValue) > 1.0e15 || format(typedValue) != format(value)) return null
        }

        return SearchCalculation(
            expression = expression.filterNot(Char::isWhitespace),
            result = format(value)
        )
    }

    private fun normalize(input: String): String = buildString(input.length) {
        for (char in input) {
            append(
                when (char) {
                    in '\u0660'..'\u0669' -> ('0'.code + (char.code - '\u0660'.code)).toChar()
                    in '\u06f0'..'\u06f9' -> ('0'.code + (char.code - '\u06f0'.code)).toChar()
                    '\u066b' -> '.'
                    '\u00d7' -> '*'
                    '\u00f7' -> '/'
                    '\u2212', '\u2013' -> '-'
                    else -> char
                }
            )
        }
    }

    private fun format(value: Double): String {
        val rounded = BigDecimal.valueOf(value)
            .setScale(8, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        return if (rounded.compareTo(BigDecimal.ZERO) == 0) "0" else rounded.toPlainString()
    }

    private class Parser(private val source: String) {
        var binaryOperatorCount: Int = 0
            private set
        private var index = 0

        fun parse(): Double? {
            val value = expression() ?: return null
            skipWhitespace()
            return value.takeIf { index == source.length && it.isFinite() }
        }

        private fun expression(): Double? {
            var value = term() ?: return null
            while (true) {
                skipWhitespace()
                if (index >= source.length || source[index] !in charArrayOf('+', '-')) return value
                val operator = source[index++]
                binaryOperatorCount++
                val right = term() ?: return null
                value = if (operator == '+') value + right else value - right
                if (!value.isFinite()) return null
            }
        }

        private fun term(): Double? {
            var value = unary() ?: return null
            while (true) {
                skipWhitespace()
                if (index >= source.length || source[index] !in charArrayOf('*', '/')) return value
                val operator = source[index++]
                binaryOperatorCount++
                val right = unary() ?: return null
                if (operator == '/' && right == 0.0) return null
                value = if (operator == '*') value * right else value / right
                if (!value.isFinite()) return null
            }
        }

        private fun unary(): Double? {
            skipWhitespace()
            if (index >= source.length) return null
            return when (source[index]) {
                '+' -> { index++; unary() }
                '-' -> { index++; unary()?.let { -it } }
                else -> primary()
            }
        }

        private fun primary(): Double? {
            skipWhitespace()
            if (index >= source.length) return null
            if (source[index] == '(') {
                index++
                val value = expression() ?: return null
                skipWhitespace()
                if (index >= source.length || source[index] != ')') return null
                index++
                return value
            }

            val start = index
            var sawDigit = false
            var sawDecimal = false
            while (index < source.length) {
                when (val char = source[index]) {
                    in '0'..'9' -> { sawDigit = true; index++ }
                    '.' -> {
                        if (sawDecimal) return null
                        sawDecimal = true
                        index++
                    }
                    else -> break
                }
            }
            if (!sawDigit) return null
            return source.substring(start, index).toDoubleOrNull()?.takeIf { it.isFinite() }
        }

        private fun skipWhitespace() {
            while (index < source.length && source[index].isWhitespace()) index++
        }
    }
}

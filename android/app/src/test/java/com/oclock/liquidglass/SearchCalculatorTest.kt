package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchCalculatorTest {
    @Test
    fun evaluatesArithmeticWithPrecedenceAndParentheses() {
        assertEquals("11", SearchCalculator.evaluate("5+2*3")?.result)
        assertEquals("21", SearchCalculator.evaluate("(5+2)*3")?.result)
        assertEquals("-4", SearchCalculator.evaluate("-2-2")?.result)
    }

    @Test
    fun acceptsArabicDigitsCommonOperatorsAndTypedEquation() {
        assertEquals("10", SearchCalculator.evaluate("٥+٥")?.result)
        assertEquals("10", SearchCalculator.evaluate("5 × 2 = 10")?.result)
        assertEquals("5+5", SearchCalculator.evaluate("5+5=10")?.expression)
        assertEquals("0.5", SearchCalculator.evaluate("1÷2")?.result)
    }

    @Test
    fun ignoresPlainTextMalformedExpressionsAndDivisionByZero() {
        assertNull(SearchCalculator.evaluate("TikTok"))
        assertNull(SearchCalculator.evaluate("5+"))
        assertNull(SearchCalculator.evaluate("5/0"))
        assertNull(SearchCalculator.evaluate("5+5=10=10"))
        assertNull(SearchCalculator.evaluate("5+5=11"))
        assertNull(SearchCalculator.evaluate("1+2; System.exit(0)"))
        assertNull(SearchCalculator.evaluate("1".repeat(65) + "+1"))
    }
}

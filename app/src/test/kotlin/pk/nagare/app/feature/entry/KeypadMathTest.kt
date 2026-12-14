package pk.nagare.app.feature.entry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeypadMathTest {

    @Test
    fun evaluatesInlineAdditionAndSubtractionInExactPaisa() {
        val eval1 = KeypadMath.evaluate("850+400")
        assertEquals(125_000L, eval1.paisa)
        assertTrue(eval1.hasOperator)
        assertFalse(eval1.isError)

        val eval2 = KeypadMath.evaluate("1000.50+250.25-50.75")
        assertEquals(120_000L, eval2.paisa)
        assertTrue(eval2.hasOperator)

        val eval3 = KeypadMath.evaluate("500+")
        assertEquals(50_000L, eval3.paisa)
    }

    @Test
    fun rejectsNegativeTotalAndCapsDecimals() {
        val neg = KeypadMath.evaluate("100-250")
        assertNull(neg.paisa)
        assertTrue(neg.isError)

        var expr = ""
        listOf("1", "2", ".", "3", "4", "5").forEach { expr = KeypadMath.appendToken(expr, it) }
        assertEquals("12.34", expr)

        var expr2 = ""
        listOf("5", "00").forEach { expr2 = KeypadMath.appendToken(expr2, it) }
        assertEquals("500", expr2)
    }
}

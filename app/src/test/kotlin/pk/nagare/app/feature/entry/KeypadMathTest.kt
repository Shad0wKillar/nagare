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

    @Test
    fun liveDisplayPreservesExactTypedDecimalsWithoutPhantomZeros() {
        val style = pk.nagare.core.model.NumberGroupingStyle.STANDARD
        assertEquals("Rs.\u00A00", KeypadMath.formatLiveDisplay("", style))
        assertEquals("Rs.\u00A00.", KeypadMath.formatLiveDisplay("0.", style))
        assertEquals("Rs.\u00A00.4", KeypadMath.formatLiveDisplay("0.4", style))
        assertEquals("Rs.\u00A00.47", KeypadMath.formatLiveDisplay("0.47", style))
        assertEquals("Rs.\u00A01,250.5", KeypadMath.formatLiveDisplay("1250.5", style))
        assertFalse(KeypadMath.evaluate("0.").hasOperator)
        assertEquals(47L, KeypadMath.evaluate("0.47").paisa)
    }
}

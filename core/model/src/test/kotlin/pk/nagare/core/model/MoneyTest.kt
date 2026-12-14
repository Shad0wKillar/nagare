package pk.nagare.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MoneyTest {

    @Test
    fun parseDecimalExactPaisa() {
        assertEquals(125_050L, Money.parseDecimal("1,250.50").amountPaisa)
        assertEquals(50L, Money.parseDecimal("0.5").amountPaisa)
        assertEquals(5L, Money.parseDecimal("0.05").amountPaisa)
        assertEquals(-100_000L, Money.parseDecimal("-1000").amountPaisa)
        assertEquals(0L, Money.parseDecimal("0.00").amountPaisa)
    }

    @Test
    fun parseDecimalRejectsSubPaisaPrecision() {
        assertThrows(IllegalArgumentException::class.java) {
            Money.parseDecimal("12.345")
        }
    }

    @Test
    fun formattingStandardAndSouthAsian() {
        assertEquals(
            "-Rs.\u00A01,250.50",
            MoneyFormatter.format(-125_050L, groupingStyle = NumberGroupingStyle.STANDARD),
        )
        assertEquals(
            "+Rs.\u00A01,45,000.00",
            MoneyFormatter.format(
                14_500_000L,
                showPlusForPositive = true,
                groupingStyle = NumberGroupingStyle.SOUTH_ASIAN,
            ),
        )
        assertEquals(
            "Rs.\u00A014,200",
            MoneyFormatter.format(1_420_000L, showZeroDecimals = false),
        )
        assertEquals(
            "Rs.\u00A099,999,999.99",
            MoneyFormatter.format(9_999_999_999L),
        )
    }

    @Test
    fun arithmeticBoundsAndZero() {
        val a = Money.pkr(10_000L)
        val b = Money.pkr(2_344L)
        assertEquals(Money.pkr(12_344L), a + b)
        assertEquals(Money.pkr(7_656L), a - b)
        assertEquals(Money.ZERO, a - a)
    }
}

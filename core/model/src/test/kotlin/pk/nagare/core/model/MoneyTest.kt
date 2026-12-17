package pk.nagare.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MoneyTest {

    @Test
    fun parseDecimalExactPaisa() {
        assertEquals(125_050L, Money.parseDecimal("1,250.50").amountPaisa)
        assertEquals(14_500_000L, Money.parseDecimal("1,45,000").amountPaisa)
        assertEquals(50L, Money.parseDecimal("0.5").amountPaisa)
        assertEquals(5L, Money.parseDecimal("0.05").amountPaisa)
        assertEquals(-100_000L, Money.parseDecimal("-1000").amountPaisa)
        assertEquals(0L, Money.parseDecimal("0.00").amountPaisa)
        assertEquals(0L, Money.parseDecimal("-0.00").amountPaisa)
        assertEquals(47L, Money.parseDecimal("0.47").amountPaisa)
        assertEquals(47L, Money.parseDecimal(".47").amountPaisa)
        assertEquals(-47L, Money.parseDecimal("-.47").amountPaisa)
        assertEquals(1_200L, Money.parseDecimal("12.").amountPaisa)
    }

    @Test
    fun parseUserInputHandlesShortcutsAndCurrencyPrefixes() {
        assertEquals(47L, Money.parseUserInput("0.47").amountPaisa)
        assertEquals(47L, Money.parseUserInput(".47").amountPaisa)
        assertEquals(47L, Money.parseUserInput("0.470").amountPaisa)
        assertEquals(47L, Money.parseUserInput("Rs. 0.47").amountPaisa)
        assertEquals(14_500_050L, Money.parseUserInput("PKR 1,45,000.50").amountPaisa)
        assertEquals(1_500_00L, Money.parseUserInput("1,500.").amountPaisa)
        assertThrows(IllegalArgumentException::class.java) { Money.parseUserInput("0.475") }
        assertThrows(IllegalArgumentException::class.java) { Money.parseUserInput(".") }
    }

    @Test
    fun parseDecimalRejectsMalformedAndSubPaisa() {
        val badInputs = listOf(
            "",
            "12.345",
            "1,50",
            "1 2.34",
            "1e5",
            "1E999999",
            "12,,345",
            "1,234,56.00",
            "Rs. 100",
        )
        for (input in badInputs) {
            assertThrows("Expected rejection for '$input'", IllegalArgumentException::class.java) {
                Money.parseDecimal(input)
            }
        }
    }

    @Test
    fun formattingStandardSouthAsianAndExtremeBounds() {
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
        // Exact unsigned formatting for Long.MIN_VALUE ends in .08, never .07
        assertEquals(
            "-Rs.\u00A092,233,720,368,547,758.08",
            MoneyFormatter.format(Long.MIN_VALUE),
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

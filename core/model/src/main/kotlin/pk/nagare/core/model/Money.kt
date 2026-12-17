package pk.nagare.core.model

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/**
 * Exact integer minor-unit money value.
 * For PKR: 1 PKR = 100 paisa. Never uses Float or Double for calculations.
 */
data class Money(
    val amountPaisa: Long,
    val currencyCode: String = DEFAULT_CURRENCY,
) : Comparable<Money> {

    init {
        require(currencyCode.length == 3 && currencyCode.all { it in 'A'..'Z' }) {
            "Currency code must be a 3-letter uppercase ISO code: $currencyCode"
        }
        require(amountPaisa != Long.MIN_VALUE) {
            "Long.MIN_VALUE is disallowed so negation is always safe"
        }
        require(abs(amountPaisa) <= MAX_TRANSACTION_PAISA) {
            "Amount exceeds maximum allowed paisa bound: $amountPaisa"
        }
    }

    val isZero: Boolean get() = amountPaisa == 0L
    val isPositive: Boolean get() = amountPaisa > 0L
    val isNegative: Boolean get() = amountPaisa < 0L

    operator fun unaryMinus(): Money = Money(-amountPaisa, currencyCode)

    operator fun plus(other: Money): Money {
        requireSameCurrency(other)
        val sum = Math.addExact(amountPaisa, other.amountPaisa)
        return Money(sum, currencyCode)
    }

    operator fun minus(other: Money): Money {
        requireSameCurrency(other)
        val diff = Math.subtractExact(amountPaisa, other.amountPaisa)
        return Money(diff, currencyCode)
    }

    fun abs(): Money = if (amountPaisa < 0L) Money(-amountPaisa, currencyCode) else this

    override fun compareTo(other: Money): Int {
        requireSameCurrency(other)
        return amountPaisa.compareTo(other.amountPaisa)
    }

    private fun requireSameCurrency(other: Money) {
        require(currencyCode == other.currencyCode) {
            "Currency mismatch: $currencyCode vs ${other.currencyCode}"
        }
    }

    companion object {
        const val DEFAULT_CURRENCY: String = "PKR"
        const val MINOR_UNITS_PER_MAJOR: Long = 100L
        const val MAX_TRANSACTION_PAISA: Long = 9_000_000_000_000L
        private const val MAX_INPUT_LENGTH: Int = 32

        // Strict grammar: optional +/-, then either plain digits, standard 3-digit grouping,
        // or South Asian (2,2,...,3) grouping with optional .d/.dd (or trailing .), OR leading .d/.dd.
        // No spaces or exponents.
        private val STRICT_DECIMAL_REGEX = Regex(
            """^[+-]?(?:(?:\d+|\d{1,3}(?:,\d{3})+|\d{1,2}(?:,\d{2})*,\d{3})(?:\.\d{0,2})?|\.\d{1,2})$""",
        )

        private val TRAILING_ZERO_FRACTION_REGEX = Regex("""^([+-]?[^.]*\.\d{2})0+$""")

        val ZERO: Money = Money(0L, DEFAULT_CURRENCY)

        fun pkr(amountPaisa: Long): Money = Money(amountPaisa, DEFAULT_CURRENCY)

        /**
         * Parses a strictly validated decimal string (e.g., "1,250.50", "1,45,000", "-500", "0.47", ".47", "12.")
         * into exact integer paisa. Rejects malformed grouping ("1,50"), embedded spaces ("1 2.34"),
         * scientific notation ("1e5"), and >2 fractional digits.
         */
        fun parseDecimal(raw: String, currencyCode: String = DEFAULT_CURRENCY): Money {
            val trimmed = raw.trim()
            require(trimmed.isNotEmpty() && trimmed.length <= MAX_INPUT_LENGTH) {
                "Empty or oversized money string: '$raw'"
            }
            require(STRICT_DECIMAL_REGEX.matches(trimmed)) {
                "Invalid decimal money format: '$raw'"
            }
            val canonical = trimmed.replace(",", "")
            val bd = BigDecimal(canonical)
            val scaled = bd.movePointRight(2)
            val paisa = try {
                scaled.setScale(0, RoundingMode.UNNECESSARY).longValueExact()
            } catch (e: ArithmeticException) {
                throw IllegalArgumentException("Amount out of range: '$raw'", e)
            }
            return Money(paisa, currencyCode)
        }

        /**
         * Forgiving parser for user-entered balance/amount fields: strips optional "Rs."/"PKR"
         * prefix and whitespace, allows ".47", "0.47", "12.", and trims insignificant trailing zeros
         * past 2 decimal places (e.g. "0.470" -> "0.47") while rejecting >2 significant decimals.
         */
        fun parseUserInput(raw: String, currencyCode: String = DEFAULT_CURRENCY): Money {
            var cleaned = raw.trim()
                .replace("\u00A0", " ")
            if (cleaned.startsWith("Rs.", ignoreCase = true)) {
                cleaned = cleaned.substring(3).trim()
            } else if (cleaned.startsWith("Rs", ignoreCase = true) && cleaned.length > 2 && !cleaned[2].isLetter()) {
                cleaned = cleaned.substring(2).trim()
            } else if (cleaned.startsWith("PKR", ignoreCase = true)) {
                cleaned = cleaned.substring(3).trim()
            }
            val trailingMatch = TRAILING_ZERO_FRACTION_REGEX.matchEntire(cleaned)
            if (trailingMatch != null) {
                cleaned = trailingMatch.groupValues[1]
            }
            return parseDecimal(cleaned, currencyCode)
        }
    }
}

enum class NumberGroupingStyle {
    STANDARD,     // 1,234,567
    SOUTH_ASIAN,  // 12,34,567
}

data class FormattedMoneyParts(
    val signPrefix: String,     // "", "+", or "-"
    val currencyPrefix: String, // "Rs.\u00A0"
    val majorPart: String,      // e.g., "12,500"
    val minorPart: String,      // e.g., ".50" or ".00" or ""
    val isZeroMinor: Boolean,
) {
    val fullText: String get() = "$signPrefix$currencyPrefix$majorPart$minorPart"
}

object MoneyFormatter {
    const val PKR_PREFIX: String = "Rs.\u00A0"

    fun formatParts(
        amountPaisa: Long,
        showPlusForPositive: Boolean = false,
        showZeroDecimals: Boolean = true,
        groupingStyle: NumberGroupingStyle = NumberGroupingStyle.STANDARD,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): FormattedMoneyParts {
        val signPrefix = when {
            amountPaisa < 0L -> "-"
            amountPaisa > 0L && showPlusForPositive -> "+"
            else -> ""
        }
        val unsignedAbs: ULong = if (amountPaisa < 0L) {
            (amountPaisa.inv().toULong() + 1uL)
        } else {
            amountPaisa.toULong()
        }
        val major = unsignedAbs / 100uL
        val minor = (unsignedAbs % 100uL).toInt()
        val majorFormatted = formatInteger(major.toString(), groupingStyle)
        val isZeroMinor = minor == 0
        val minorPart = if (!isZeroMinor || showZeroDecimals) {
            ".${minor.toString().padStart(2, '0')}"
        } else {
            ""
        }
        val currencyPrefix = if (currencyCode == Money.DEFAULT_CURRENCY) PKR_PREFIX else "$currencyCode\u00A0"
        return FormattedMoneyParts(
            signPrefix = signPrefix,
            currencyPrefix = currencyPrefix,
            majorPart = majorFormatted,
            minorPart = minorPart,
            isZeroMinor = isZeroMinor,
        )
    }

    fun format(
        amountPaisa: Long,
        showPlusForPositive: Boolean = false,
        showZeroDecimals: Boolean = true,
        groupingStyle: NumberGroupingStyle = NumberGroupingStyle.STANDARD,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): String = formatParts(
        amountPaisa = amountPaisa,
        showPlusForPositive = showPlusForPositive,
        showZeroDecimals = showZeroDecimals,
        groupingStyle = groupingStyle,
        currencyCode = currencyCode,
    ).fullText

    private fun formatInteger(digits: String, style: NumberGroupingStyle): String {
        if (digits.length <= 3) return digits
        return when (style) {
            NumberGroupingStyle.STANDARD -> {
                val sb = StringBuilder(digits.length + digits.length / 3)
                val firstGroupLen = digits.length % 3
                var index = 0
                if (firstGroupLen > 0) {
                    sb.append(digits, 0, firstGroupLen)
                    index = firstGroupLen
                }
                while (index < digits.length) {
                    if (sb.isNotEmpty()) sb.append(',')
                    sb.append(digits, index, index + 3)
                    index += 3
                }
                sb.toString()
            }
            NumberGroupingStyle.SOUTH_ASIAN -> {
                val lastThree = digits.substring(digits.length - 3)
                val rest = digits.substring(0, digits.length - 3)
                val sb = StringBuilder(digits.length + digits.length / 2)
                val firstLen = rest.length % 2
                var index = 0
                if (firstLen > 0) {
                    sb.append(rest, 0, firstLen)
                    index = firstLen
                }
                while (index < rest.length) {
                    if (sb.isNotEmpty()) sb.append(',')
                    sb.append(rest, index, index + 2)
                    index += 2
                }
                sb.append(',').append(lastThree)
                sb.toString()
            }
        }
    }
}

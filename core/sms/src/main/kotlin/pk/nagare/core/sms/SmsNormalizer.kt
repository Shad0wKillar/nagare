package pk.nagare.core.sms

import pk.nagare.core.model.Money
import java.security.MessageDigest
import java.text.Normalizer

object SmsNormalizer {
    private val WHITESPACE = Regex("""\s+""")
    private val CURRENCY_TOKEN = Regex("""(?i)(?:\b(?:PKR|Rs)\.?|\bRupees\b|روپے)[ \t]*(?=\d)""")
    private val RUPEE_SYMBOL = Regex("""₨[ \t]*(?=\d)""")
    // Supports standard (1,250,000), South Asian (1,45,000), and plain (500) groupings.
    // Negative lookahead forbids partial matches before another digit or a grouping comma+digit (while allowing ", TID:").
    const val AMOUNT_NUMBER_PATTERN = """(\d{1,3}(?:,\d{3})+|\d{1,2}(?:,\d{2})*,\d{3}|\d+)(?:\.(\d{1,2}))?(?!(?:\d|,\d))"""
    private val AMOUNT_REGEX = Regex("""PKR $AMOUNT_NUMBER_PATTERN""")

    fun normalize(rawBody: String): String {
        val nfkc = Normalizer.normalize(rawBody, Normalizer.Form.NFKC)
        val asciiDigits = convertUrduArabicDigitsAndSeparators(nfkc)
        val singleSpaced = WHITESPACE.replace(asciiDigits, " ").trim()
        val withPkr = CURRENCY_TOKEN.replace(singleSpaced, "PKR ")
        return RUPEE_SYMBOL.replace(withPkr, "PKR ")
    }

    fun convertUrduArabicDigitsAndSeparators(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                '\u066C' -> sb.append(',') // Arabic/Urdu thousands separator ٬
                '\u066B' -> sb.append('.') // Arabic/Urdu decimal separator ٫
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun extractFirstAmountPaisa(normalized: String): Long? {
        val match = AMOUNT_REGEX.find(normalized) ?: return null
        return matchToPaisa(match)
    }

    fun parseNumberTokenToPaisa(rawNumber: String): Long? {
        val cleaned = rawNumber.trim().trimEnd('.')
        return runCatching { Money.parseDecimal(cleaned).amountPaisa }.getOrNull()
    }

    private fun matchToPaisa(match: MatchResult): Long? {
        val whole = match.groupValues[1].replace(",", "")
        val frac = match.groupValues[2]
        val canonical = if (frac.isNotEmpty()) "$whole.$frac" else whole
        return runCatching { Money.parseDecimal(canonical).amountPaisa }.getOrNull()
    }

    /**
     * 5-minute bucket hash protects against slight SMSC vs device receive timestamp drift
     * during backfill while preserving distinct transactions across time.
     */
    fun computeRawHash(sender: String, normalizedBody: String, receivedAtEpochMs: Long): String {
        val fiveMinBucket = receivedAtEpochMs / 300_000L
        val key = "${sender.trim().uppercase()}|$normalizedBody|$fiveMinBucket"
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

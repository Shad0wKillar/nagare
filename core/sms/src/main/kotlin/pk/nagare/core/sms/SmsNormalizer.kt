package pk.nagare.core.sms

import pk.nagare.core.model.Money
import java.security.MessageDigest
import java.text.Normalizer

object SmsNormalizer {
    private val WHITESPACE = Regex("""\s+""")
    private val CURRENCY_TOKEN = Regex("""(?i)\b(?:PKR|Rs)\.?[ \t]*(?=\d)""")
    private val RUPEE_SYMBOL = Regex("""₨[ \t]*(?=\d)""")
    private val AMOUNT_REGEX = Regex("""PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?(?!\d)""")

    fun normalize(rawBody: String): String {
        val nfkc = Normalizer.normalize(rawBody, Normalizer.Form.NFKC)
        val asciiDigits = convertUrduArabicDigits(nfkc)
        val singleSpaced = WHITESPACE.replace(asciiDigits, " ").trim()
        val withPkr = CURRENCY_TOKEN.replace(singleSpaced, "PKR ")
        return RUPEE_SYMBOL.replace(withPkr, "PKR ")
    }

    fun convertUrduArabicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Extracts exact integer paisa from a currency string like "PKR 12,500.50" or "PKR 500.".
     * Never consumes a trailing sentence period as a decimal point.
     */
    fun extractFirstAmountPaisa(normalized: String): Long? {
        val match = AMOUNT_REGEX.find(normalized) ?: return null
        return matchToPaisa(match)
    }

    fun extractAllAmountsPaisa(normalized: String): List<Long> =
        AMOUNT_REGEX.findAll(normalized).mapNotNull(::matchToPaisa).toList()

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

    fun computeRawHash(sender: String, normalizedBody: String, receivedAtEpochMs: Long): String {
        val minuteBucket = receivedAtEpochMs / 60_000L
        val key = "${sender.trim().uppercase()}|$normalizedBody|$minuteBucket"
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

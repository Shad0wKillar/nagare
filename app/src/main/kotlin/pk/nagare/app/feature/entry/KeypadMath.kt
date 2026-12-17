package pk.nagare.app.feature.entry

import pk.nagare.core.model.Money

/**
 * Exact integer-paisa inline expression evaluator for Nagare's custom keypad.
 * Supports digits, "00", ".", "+", and "-" (e.g., "850+400.50" -> 125_050L paisa).
 * Never uses Float or Double.
 */
object KeypadMath {

    private const val MAX_EXPR_LENGTH = 36

    data class Evaluation(
        val expression: String,
        val paisa: Long?,
        val hasOperator: Boolean,
        val isError: Boolean = false,
    )

    fun appendToken(current: String, token: String): String {
        if (current.length >= MAX_EXPR_LENGTH) return current
        return when (token) {
            "+" , "-" -> {
                if (current.isEmpty()) return current
                val last = current.last()
                when {
                    last == '+' || last == '-' -> current.dropLast(1) + token
                    last == '.' -> current.dropLast(1) + token
                    else -> current + token
                }
            }
            "." -> {
                val activeTerm = currentTerm(current)
                when {
                    activeTerm.contains('.') -> current
                    activeTerm.isEmpty() -> "${current}0."
                    else -> "$current."
                }
            }
            "00" -> {
                val activeTerm = currentTerm(current)
                when {
                    activeTerm.isEmpty() || activeTerm == "0" -> if (activeTerm.isEmpty()) "${current}0" else current
                    activeTerm.contains('.') -> {
                        val afterDot = activeTerm.substringAfter('.')
                        when (afterDot.length) {
                            0 -> "${current}00"
                            1 -> "${current}0"
                            else -> current
                        }
                    }
                    else -> "${current}00"
                }
            }
            else -> {
                // Single digit 0-9
                val activeTerm = currentTerm(current)
                if (activeTerm.contains('.')) {
                    val afterDot = activeTerm.substringAfter('.')
                    if (afterDot.length >= 2) return current
                }
                if (activeTerm == "0" && token == "0") return current
                if (activeTerm == "0" && token != ".") {
                    return current.dropLast(1) + token
                }
                current + token
            }
        }
    }

    fun backspace(current: String): String = if (current.isNotEmpty()) current.dropLast(1) else ""

    fun evaluate(expr: String): Evaluation {
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) return Evaluation(expression = "", paisa = 0L, hasOperator = false)

        val cleaned = trimmed.trimEnd('+', '-', '.')
        val hasTrailingOp = trimmed.endsWith('+') || trimmed.endsWith('-')
        if (cleaned.isEmpty()) return Evaluation(expression = trimmed, paisa = 0L, hasOperator = hasTrailingOp)

        val hasOperator = hasTrailingOp || cleaned.indexOfAny(charArrayOf('+', '-'), startIndex = 1) >= 0

        var total = 0L
        var sign = 1L
        var i = 0
        try {
            while (i < cleaned.length) {
                var j = i
                while (j < cleaned.length && cleaned[j] != '+' && cleaned[j] != '-') {
                    j++
                }
                val token = cleaned.substring(i, j).trimEnd('.')
                if (token.isNotEmpty()) {
                    val termPaisa = Money.parseDecimal(token).amountPaisa
                    val delta = Math.multiplyExact(sign, termPaisa)
                    total = Math.addExact(total, delta)
                }
                if (j < cleaned.length) {
                    sign = if (cleaned[j] == '+') 1L else -1L
                }
                i = j + 1
            }
            if (total < 0L || total > Money.MAX_TRANSACTION_PAISA) {
                return Evaluation(expression = trimmed, paisa = null, hasOperator = hasOperator, isError = true)
            }
            return Evaluation(expression = trimmed, paisa = total, hasOperator = hasOperator)
        } catch (_: Exception) {
            return Evaluation(expression = trimmed, paisa = null, hasOperator = hasOperator, isError = true)
        }
    }

    /**
     * Formats the live display string faithfully while typing decimals (no phantom ".40" or hidden ".0"):
     * "" -> "Rs. 0", "0." -> "Rs. 0.", "0.0" -> "Rs. 0.0", "0.4" -> "Rs. 0.4", "0.47" -> "Rs. 0.47".
     * For arithmetic expressions (e.g. "850+400.50"), displays the formatted evaluated total.
     */
    fun formatLiveDisplay(
        expr: String,
        groupingStyle: pk.nagare.core.model.NumberGroupingStyle,
    ): String {
        val eval = evaluate(expr)
        if (eval.isError || eval.paisa == null) return "Invalid"
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) return "${pk.nagare.core.model.MoneyFormatter.PKR_PREFIX}0"
        if (!eval.hasOperator) {
            val dotIdx = trimmed.indexOf('.')
            if (dotIdx >= 0) {
                val wholeStr = trimmed.substring(0, dotIdx).ifEmpty { "0" }
                val fracStr = trimmed.substring(dotIdx + 1)
                val wholePaisa = (wholeStr.toLongOrNull() ?: 0L) * 100L
                val wholeFormatted = pk.nagare.core.model.MoneyFormatter.format(
                    amountPaisa = wholePaisa,
                    showPlusForPositive = false,
                    showZeroDecimals = false,
                    groupingStyle = groupingStyle,
                    currencyCode = Money.DEFAULT_CURRENCY,
                )
                return "$wholeFormatted.$fracStr"
            }
        }
        return pk.nagare.core.model.MoneyFormatter.format(
            amountPaisa = eval.paisa,
            showPlusForPositive = false,
            showZeroDecimals = false,
            groupingStyle = groupingStyle,
            currencyCode = Money.DEFAULT_CURRENCY,
        )
    }

    private fun currentTerm(expr: String): String {
        val idx = expr.lastIndexOfAny(charArrayOf('+', '-'))
        return if (idx == -1) expr else expr.substring(idx + 1)
    }
}

package pk.nagare.core.sms

object SmsNoiseFilter {
    // Hard vetoes: ALWAYS reject even if an amount/verb is present
    private val OTP_REGEX = Regex(
        """(?i)\b(OTP|one[- ]time|verification code|MPIN|passcode|CVV|do not share your|new device registration|Your PIN is)\b""",
    )
    private val FAILED_REGEX = Regex(
        """(?i)\b(declined|failed|unsuccessful|insufficient (?:balance|funds)|could not be processed|is not correct|unable to)\b""",
    )
    private val LOGIN_REGEX = Regex(
        """(?i)\b(logged in|new login|login alert|password (?:changed|reset))\b""",
    )
    private val SERVICE_NOTICE_REGEX = Regex(
        """(?i)(will be unavailable|system upgrade|Schedule of Bank Charges|in case of any complaint|log your complaint|sending them via Mobile App Notifications|charges will be revised|ap ka balance PKR [\d,.]+ se kam hai)""",
    )

    // Strong executed transaction signal (protects "Salary bonus credited", "Discount Mart", "Bill paid... Due date")
    private val EXECUTED_TXN_VERB_REGEX = Regex(
        """(?i)\b(has been debited|debited|credited|charged at|sent to|successfully sent|received from|reversed into|withdrawn|cash withdrawal|paid at|paid to|spent PKR|transferred to|bill payment of PKR [\d,.]+ to .+ successful|mobile load to|موصول|بھیج دیے|منتقل ہو|mosool|bheja)\b""",
    )

    // Soft vetoes: only reject when NO strong executed transaction verb is present
    private val BILL_DUE_REMINDER_REGEX = Regex(
        """(?i)\b(payment of PKR [\d,.]+ is due|is due\b|please pay against consumer id)\b""",
    )
    private val PROMO_AND_LOAN_REGEX = Regex(
        """(?i)(ReadyCash|Readyload|loan hasil kar|cash loan|loan limit|Mubarak ho|Jazz Advance|SIMOSA|SuperPower|StormFiber|Jazztune|dial \*?\d+\*|milaen|\bapply now\b|\bwin PKR\b|offer dobara|bundle activate|enjoy free vouchers|sign-up to \d+Mbps)""",
    )
    private val BALANCE_ONLY_REGEX = Regex(
        """(?i)\b(your (?:current |available )?balance is|remaining balance is)\b""",
    )

    fun rejectReason(sender: String, normalizedBody: String): String? {
        if (OTP_REGEX.containsMatchIn(normalizedBody)) return "OTP / Security code"
        if (FAILED_REGEX.containsMatchIn(normalizedBody)) return "Failed / Declined alert"
        if (LOGIN_REGEX.containsMatchIn(normalizedBody)) return "Login / Security notice"
        if (SERVICE_NOTICE_REGEX.containsMatchIn(normalizedBody)) return "Bank / Telco service notice"

        val hasStrongTxn = EXECUTED_TXN_VERB_REGEX.containsMatchIn(normalizedBody) &&
            SmsNormalizer.extractFirstAmountPaisa(normalizedBody) != null

        if (!hasStrongTxn) {
            if (BILL_DUE_REMINDER_REGEX.containsMatchIn(normalizedBody)) return "Bill due reminder (not paid yet)"
            if (PROMO_AND_LOAN_REGEX.containsMatchIn(normalizedBody)) return "Promotional / Loan marketing"
            if (BALANCE_ONLY_REGEX.containsMatchIn(normalizedBody)) return "Balance inquiry only"
            val upperSender = sender.trim().uppercase()
            if (upperSender in TELCO_PROMO_SENDERS) {
                return "Telco promotional sender ($sender)"
            }
        }
        return null
    }

    private val TELCO_PROMO_SENDERS = setOf(
        "JAZZ", "JAZZ 5G", "JAZZ OFFER", "JAZZ LAHORE", "JAZZ X ROX", "JAZZ4G",
        "SIMOSA APP", "8156", "14250", "99960",
    )
}

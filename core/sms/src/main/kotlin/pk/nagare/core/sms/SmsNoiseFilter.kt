package pk.nagare.core.sms

object SmsNoiseFilter {
    private val OTP_REGEX = Regex(
        """(?i)\b(OTP|one[- ]time|verification code|MPIN|passcode|CVV|do not share your|new device registration|Your PIN is)\b""",
    )
    private val FAILED_REGEX = Regex(
        """(?i)\b(declined|failed|unsuccessful|insufficient (?:balance|funds)|could not be processed|is not correct|unable to)\b""",
    )
    private val LOGIN_REGEX = Regex(
        """(?i)\b(logged in|new login|login alert|password (?:changed|reset))\b""",
    )
    private val BILL_DUE_REMINDER_REGEX = Regex(
        """(?i)\b(payment of PKR [\d,.]+ is due|is due\b|please pay against consumer id|due date)\b""",
    )
    private val PROMO_AND_LOAN_REGEX = Regex(
        """(?i)(ReadyCash|Readyload|loan hasil kar|cash loan|loan limit|Mubarak ho|Jazz Advance|SIMOSA|SuperPower|StormFiber|Jazztune|dial \*?\d+\*|milaen|k liay|discount|bonus|apply now|win PKR|offer dobara|bundle activate|enjoy free vouchers|sign-up to \d+Mbps)""",
    )
    private val SERVICE_NOTICE_REGEX = Regex(
        """(?i)(will be unavailable|system upgrade|Schedule of Bank Charges|in case of any complaint|log your complaint|sending them via Mobile App Notifications|charges will be revised|ap ka balance PKR [\d,.]+ se kam hai)""",
    )
    private val TXN_VERB_REGEX = Regex(
        """(?i)(debited|credited|charged at|sent to|successfully sent|received from|reversed into|withdrawn|cash withdrawal|paid at|paid to|payment of PKR|spent PKR|transferred|bill payment|mobile load|purchased|موصول|بھیج|منتقل|ادا|جمع|mosool|bheja)""",
    )
    private val BALANCE_ONLY_REGEX = Regex(
        """(?i)\b(your (?:current |available )?balance is|remaining balance is)\b""",
    )

    fun rejectReason(sender: String, normalizedBody: String): String? {
        if (OTP_REGEX.containsMatchIn(normalizedBody)) return "OTP / Security code"
        if (FAILED_REGEX.containsMatchIn(normalizedBody)) return "Failed / Declined alert"
        if (LOGIN_REGEX.containsMatchIn(normalizedBody)) return "Login / Security notice"
        if (SERVICE_NOTICE_REGEX.containsMatchIn(normalizedBody)) return "Bank / Telco service notice"
        if (BILL_DUE_REMINDER_REGEX.containsMatchIn(normalizedBody)) return "Bill due reminder (not paid yet)"
        if (PROMO_AND_LOAN_REGEX.containsMatchIn(normalizedBody)) return "Promotional / Loan marketing"
        if (BALANCE_ONLY_REGEX.containsMatchIn(normalizedBody) && !TXN_VERB_REGEX.containsMatchIn(normalizedBody)) {
            return "Balance inquiry only"
        }
        // Reject known telco marketing senders outright
        val upperSender = sender.trim().uppercase()
        if (upperSender in TELCO_PROMO_SENDERS) {
            return "Telco promotional sender ($sender)"
        }
        return null
    }

    private val TELCO_PROMO_SENDERS = setOf(
        "JAZZ", "JAZZ 5G", "JAZZ OFFER", "JAZZ LAHORE", "JAZZ X ROX", "JAZZ4G",
        "SIMOSA APP", "UFONE", "ZONG", "TELENOR", "8156", "14250", "99960",
    )
}

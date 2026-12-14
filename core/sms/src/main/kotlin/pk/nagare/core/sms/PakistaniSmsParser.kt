package pk.nagare.core.sms

import pk.nagare.core.model.TransactionType

/**
 * Pure-Kotlin Pakistani financial SMS & Push Notification parser.
 * Covers real-world Meezan Bank (8079), JazzCash (8558), EasyPaisa (3737), HBL, UBL,
 * Alfalah, MCB, ABL, SCB, Faysal, SadaPay, NayaPay, Urdu/Roman-Urdu, ATM, Fees, & Custom Rules.
 */
object PakistaniSmsParser {

    private val FEE_REGEX = Regex("""(?i)\bFee[:\s]+PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?""")
    private val BALANCE_REGEX = Regex("""(?i)\b(?:New\s+Bal(?:ance)?|Av(?:ai)?l\.?\s*Bal(?:ance)?|Remaining\s+Bal(?:ance)?|Bal(?:ance)?)[:\s]+PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?""")
    private val TID_REGEX = Regex("""(?i)\b(?:TID|Trx\s*ID|Ref(?:\s*No)?|RRN|STAN)[:#\s]+([A-Za-z0-9]{5,24})\b""")
    private val LAST4_REGEX = Regex("""(?i)(?:A/C|AC#|Account|Card|ending(?:\s+in)?|xxx|\*{2,})[:#\s-]*[xX*]*?(\d{4})\b""")
    private val FX_REGEX = Regex("""(?i)\b(USD|EUR|GBP|AED|SAR|CAD|AUD)\s*(\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?)\b""")
    private val ATM_REGEX = Regex("""(?i)\b(ATM|cash\s+withdrawal|CASH\s+WDL|withdrawn\s+at|cash[- ]out)\b""")

    // Specific Pakistani alert patterns (real-world Meezan 8079, JazzCash 8558, EasyPaisa, Banks, Fintechs)
    private val MEEZAN_CHARGED_AT = Regex(
        """(?i)PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))? charged at ([^,]+?)(?:\s+as\s+|\s+from\s+|\s+on\s+)""",
    )
    private val MEEZAN_REVERSED = Regex(
        """(?i)PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))? is reversed into""",
    )
    private val MEEZAN_DEBITED = Regex(
        """(?i)PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))? has been debited\b""",
    )
    private val SENT_TO_REGEX = Regex(
        """(?i)(?:PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s+(?:has been\s+)?(?:successfully\s+)?sent to|sent\s+PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s+to)\s+([^,\n]+?)(?=\s*(?:,|A/C|AC#|of IBAN|from A/C|from your|\bon\s+\d|\.\s+(?:Fee|TID|New|Bal)|$))""",
    )
    private val RECEIVED_FROM_REGEX = Regex(
        """(?i)(?:PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s+received from|received\s+PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s+from)\s+([^,\n]+?)(?=\s*(?:,|A/C|AC#|to A/C|to your|\bon\s+\d|\.\s+(?:Fee|TID|New|Bal)|$))""",
    )
    private val SPENT_OR_PAID_AT_REGEX = Regex(
        """(?i)(?:spent|paid|debited(?:\s+with)?|charged(?:\s+with)?|payment\s+of)\s+(?:(?:USD|EUR|GBP|AED|SAR|CAD|AUD)\s*[\d,.]+\s*/\s*)?PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?(?:\s+(?:at|to)\s+([^.,\n]+?))?(?=\s*(?:using|from|via|\bon\s+\d|\(Till|\.|$))""",
    )
    private val BILL_OR_LOAD_REGEX = Regex(
        """(?i)(?:bill\s+payment(?:\s+of)?\s+PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s+to\s+([^.,\n]+)|PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s+mobile\s+load\s+to\s+(\S+))""",
    )
    private val BANK_CREDIT_REGEX = Regex(
        """(?i)(?:credited\s+with\s+PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?|PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s+(?:has been\s+)?credited|salary\s+of\s+PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?)""",
    )
    private val BANK_DEBIT_GENERIC_REGEX = Regex(
        """(?i)(?:debited\s+(?:with\s+|by\s+)?PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?|PKR (\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s+(?:has been\s+)?(?:debited|withdrawn|deducted|transferred))""",
    )
    private val URDU_CREDIT_REGEX = Regex("""(?i)(موصول|جمع|mosool)""")
    private val URDU_DEBIT_REGEX = Regex("""(?i)(بھیج|منتقل|ادا|لوڈ|bheja|load kar diya)""")

    fun parse(
        input: RawSmsInput,
        customRules: List<CustomRuleSpec> = emptyList(),
    ): SmsParseResult {
        val normalized = SmsNormalizer.normalize(input.body)
        val rawHash = SmsNormalizer.computeRawHash(input.sender, normalized, input.receivedAtEpochMs)

        // 1. Noise / OTP / Promo / Failed filter
        SmsNoiseFilter.rejectReason(input.sender, normalized)?.let { reason ->
            return SmsParseResult.Rejected(normalized, rawHash, reason)
        }

        val provider = resolveProvider(input.sender, input.packageName, normalized)

        // 2. User custom rules run first (bounded input for ReDoS safety)
        if (customRules.isNotEmpty() && normalized.length <= 1000) {
            for (rule in customRules) {
                val matched = tryCustomRule(rule, input.sender, normalized, provider)
                if (matched != null) {
                    return SmsParseResult.Matched(normalized, rawHash, matched)
                }
            }
        }

        // 3. Built-in Pakistani PackV1 rules
        val feePaisa = extractFeePaisa(normalized)
        val balancePaisa = extractBalancePaisa(normalized)
        val tid = TID_REGEX.find(normalized)?.groupValues?.getOrNull(1)
        val last4 = LAST4_REGEX.find(normalized)?.groupValues?.getOrNull(1)
        val fxMatch = FX_REGEX.find(normalized)
        val fxCurrency = fxMatch?.groupValues?.getOrNull(1)?.uppercase()
        val fxAmount = fxMatch?.groupValues?.getOrNull(2)
        val isAtm = ATM_REGEX.containsMatchIn(normalized)

        // Rule A: Meezan internet/POS purchase ("PKR X charged at MERCHANT as internet purchase")
        MEEZAN_CHARGED_AT.find(normalized)?.let { m ->
            val amt = groupsToPaisa(m.groupValues[1], m.groupValues[2])
            if (amt != null && amt > 0L) {
                val merchant = m.groupValues[3].trim()
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.MEEZAN,
                        ruleId = "pk_meezan_charged_at_v1",
                        type = TransactionType.OUTFLOW,
                        amountPaisa = amt,
                        feePaisa = feePaisa,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        merchantOrCounterparty = merchant,
                        externalRefId = tid,
                        suggestedCategoryId = suggestCategory(merchant, normalized, isInflow = false),
                        foreignCurrency = fxCurrency,
                        foreignAmountText = fxAmount,
                        confidence = 0.96,
                    ),
                )
            }
        }

        // Rule B: Reversal / Refund ("PKR X is reversed into your A/C")
        MEEZAN_REVERSED.find(normalized)?.let { m ->
            val amt = groupsToPaisa(m.groupValues[1], m.groupValues[2])
            if (amt != null && amt > 0L) {
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.MEEZAN,
                        ruleId = "pk_reversal_inflow_v1",
                        type = TransactionType.INFLOW,
                        amountPaisa = amt,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        merchantOrCounterparty = "Transaction Reversal",
                        externalRefId = tid,
                        suggestedCategoryId = "cat_other_inc",
                        confidence = 0.95,
                    ),
                )
            }
        }

        // Rule C: Sent to Counterparty (JazzCash IBFT/Raast, Meezan IBFT/Raast, EasyPaisa, NayaPay)
        SENT_TO_REGEX.find(normalized)?.let { m ->
            val amt = groupsToPaisa(m.groupValues[1], m.groupValues[2])
                ?: groupsToPaisa(m.groupValues[3], m.groupValues[4])
            if (amt != null && amt > 0L) {
                val recipient = cleanCounterparty(m.groupValues[5])
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.GENERIC_BANK,
                        ruleId = "pk_sent_to_v1",
                        type = TransactionType.OUTFLOW,
                        amountPaisa = amt,
                        feePaisa = feePaisa,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        merchantOrCounterparty = recipient,
                        externalRefId = tid,
                        suggestedCategoryId = suggestCategory(recipient, normalized, isInflow = false),
                        confidence = 0.95,
                    ),
                )
            }
        }

        // Rule D: Received from Counterparty (JazzCash, Meezan Raast/IBFT, EasyPaisa, SadaPay, NayaPay)
        RECEIVED_FROM_REGEX.find(normalized)?.let { m ->
            val amt = groupsToPaisa(m.groupValues[1], m.groupValues[2])
                ?: groupsToPaisa(m.groupValues[3], m.groupValues[4])
            if (amt != null && amt > 0L) {
                val senderName = cleanCounterparty(m.groupValues[5])
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.GENERIC_BANK,
                        ruleId = "pk_received_from_v1",
                        type = TransactionType.INFLOW,
                        amountPaisa = amt,
                        feePaisa = feePaisa,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        merchantOrCounterparty = senderName,
                        externalRefId = tid,
                        suggestedCategoryId = suggestCategory(senderName, normalized, isInflow = true),
                        confidence = 0.95,
                    ),
                )
            }
        }

        // Rule E: Bill Payment / Mobile Load (JazzCash / EasyPaisa)
        BILL_OR_LOAD_REGEX.find(normalized)?.let { m ->
            val billAmt = groupsToPaisa(m.groupValues[1], m.groupValues[2])
            val loadAmt = groupsToPaisa(m.groupValues[4], m.groupValues[5])
            val amt = billAmt ?: loadAmt
            if (amt != null && amt > 0L) {
                val target = if (billAmt != null) m.groupValues[3].trim() else "Mobile Load (${m.groupValues[6]})"
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.JAZZCASH,
                        ruleId = "pk_bill_or_load_v1",
                        type = TransactionType.OUTFLOW,
                        amountPaisa = amt,
                        feePaisa = feePaisa,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        merchantOrCounterparty = target,
                        externalRefId = tid,
                        suggestedCategoryId = if (billAmt != null) "cat_bills" else "cat_mobile",
                        confidence = 0.94,
                    ),
                )
            }
        }

        // Rule F: Card Spend / Paid At / Merchant QR (SadaPay, HBL, UBL, Alfalah, JazzCash Till)
        SPENT_OR_PAID_AT_REGEX.find(normalized)?.let { m ->
            val amt = groupsToPaisa(m.groupValues[1], m.groupValues[2])
            if (amt != null && amt > 0L) {
                val merchant = m.groupValues[3].trim().takeIf { it.isNotEmpty() }
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.GENERIC_BANK,
                        ruleId = "pk_spent_or_paid_v1",
                        type = if (isAtm) TransactionType.TRANSFER else TransactionType.OUTFLOW,
                        amountPaisa = amt,
                        feePaisa = feePaisa,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        merchantOrCounterparty = if (isAtm) "ATM Withdrawal" else merchant,
                        externalRefId = tid,
                        suggestedCategoryId = if (isAtm) null else suggestCategory(merchant, normalized, isInflow = false),
                        isAtmOrCashOut = isAtm,
                        foreignCurrency = fxCurrency,
                        foreignAmountText = fxAmount,
                        confidence = 0.90,
                    ),
                )
            }
        }

        // Rule G: Meezan / Generic Bank Debit ("PKR X has been debited at ...")
        (MEEZAN_DEBITED.find(normalized) ?: BANK_DEBIT_GENERIC_REGEX.find(normalized))?.let { m ->
            val amt = groupsToPaisa(m.groupValues[1], m.groupValues[2])
                ?: m.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() }?.let {
                    groupsToPaisa(it, m.groupValues.getOrElse(4) { "" })
                }
            if (amt != null && amt > 0L) {
                val isFeeAlert = isStandaloneBankFee(normalized)
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.GENERIC_BANK,
                        ruleId = if (isAtm) "pk_atm_withdrawal_v1" else "pk_bank_debit_v1",
                        type = if (isAtm) TransactionType.TRANSFER else TransactionType.OUTFLOW,
                        amountPaisa = amt,
                        feePaisa = feePaisa,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        merchantOrCounterparty = when {
                            isAtm -> "ATM Withdrawal"
                            isFeeAlert -> "Bank Charges / WHT"
                            else -> null
                        },
                        externalRefId = tid,
                        suggestedCategoryId = when {
                            isAtm -> null
                            isFeeAlert -> "cat_fees"
                            else -> suggestCategory(null, normalized, isInflow = false)
                        },
                        isAtmOrCashOut = isAtm,
                        foreignCurrency = fxCurrency,
                        foreignAmountText = fxAmount,
                        confidence = 0.88,
                    ),
                )
            }
        }

        // Rule H: Bank Credit / Salary ("A/C XXXX credited with PKR X")
        BANK_CREDIT_REGEX.find(normalized)?.let { m ->
            val amt = groupsToPaisa(m.groupValues[1], m.groupValues[2])
                ?: groupsToPaisa(m.groupValues[3], m.groupValues[4])
                ?: groupsToPaisa(m.groupValues[5], m.groupValues[6])
            if (amt != null && amt > 0L) {
                val isSalary = normalized.contains("salary", ignoreCase = true)
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.GENERIC_BANK,
                        ruleId = "pk_bank_credit_v1",
                        type = TransactionType.INFLOW,
                        amountPaisa = amt,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        merchantOrCounterparty = if (isSalary) "Salary" else null,
                        externalRefId = tid,
                        suggestedCategoryId = if (isSalary) "cat_salary" else "cat_other_inc",
                        confidence = 0.90,
                    ),
                )
            }
        }

        // Rule I: Urdu / Roman-Urdu JazzCash & EasyPaisa alerts
        val firstAmt = SmsNormalizer.extractFirstAmountPaisa(normalized)
        if (firstAmt != null && firstAmt > 0L) {
            if (URDU_CREDIT_REGEX.containsMatchIn(normalized)) {
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.JAZZCASH,
                        ruleId = "pk_urdu_inflow_v1",
                        type = TransactionType.INFLOW,
                        amountPaisa = firstAmt,
                        feePaisa = feePaisa,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        externalRefId = tid,
                        suggestedCategoryId = "cat_other_inc",
                        confidence = 0.82,
                    ),
                )
            }
            if (URDU_DEBIT_REGEX.containsMatchIn(normalized)) {
                return SmsParseResult.Matched(
                    normalized,
                    rawHash,
                    ParsedSmsTransaction(
                        provider = provider ?: ProviderCode.JAZZCASH,
                        ruleId = "pk_urdu_outflow_v1",
                        type = if (isAtm) TransactionType.TRANSFER else TransactionType.OUTFLOW,
                        amountPaisa = firstAmt,
                        feePaisa = feePaisa,
                        reportedBalancePaisa = balancePaisa,
                        accountHintLast4 = last4,
                        externalRefId = tid,
                        suggestedCategoryId = suggestCategory(null, normalized, isInflow = false),
                        isAtmOrCashOut = isAtm,
                        confidence = 0.82,
                    ),
                )
            }
        }

        return SmsParseResult.Unrecognized(normalized, rawHash, provider)
    }

    fun resolveProvider(sender: String, packageName: String?, body: String): ProviderCode? {
        val pkg = packageName?.lowercase().orEmpty()
        when {
            "sadapay" in pkg -> return ProviderCode.SADAPAY
            "nayapay" in pkg -> return ProviderCode.NAYAPAY
            "jazzcash" in pkg || "mobilink" in pkg -> return ProviderCode.JAZZCASH
            "easypaisa" in pkg || "telenor" in pkg -> return ProviderCode.EASYPAISA
            "meezan" in pkg -> return ProviderCode.MEEZAN
            "hbl" in pkg -> return ProviderCode.HBL
            "ubl" in pkg -> return ProviderCode.UBL
            "alfalah" in pkg -> return ProviderCode.ALFALAH
        }
        val s = sender.trim().uppercase()
        return when {
            s == "8079" || "MEEZAN" in s -> ProviderCode.MEEZAN
            s == "8558" || "JAZZCASH" in s -> ProviderCode.JAZZCASH
            s == "3737" || "EASYPAISA" in s -> ProviderCode.EASYPAISA
            s == "4250" || "HBL" in s -> ProviderCode.HBL
            "UBL" in s || s == "8257" -> ProviderCode.UBL
            "ALFALAH" in s || "BAFL" in s -> ProviderCode.ALFALAH
            "MCB" in s -> ProviderCode.MCB
            "ABL" in s || "ALLIED" in s -> ProviderCode.ABL
            "SCB" in s || "STANDARD" in s -> ProviderCode.SCB
            "FAYSAL" in s -> ProviderCode.FAYSAL
            "SADAPAY" in s -> ProviderCode.SADAPAY
            "NAYAPAY" in s -> ProviderCode.NAYAPAY
            body.contains("JazzCash", ignoreCase = true) -> ProviderCode.JAZZCASH
            body.contains("EasyPaisa", ignoreCase = true) -> ProviderCode.EASYPAISA
            body.contains("SadaPay", ignoreCase = true) -> ProviderCode.SADAPAY
            body.contains("NayaPay", ignoreCase = true) -> ProviderCode.NAYAPAY
            body.contains("Meezan", ignoreCase = true) -> ProviderCode.MEEZAN
            else -> null
        }
    }

    private fun tryCustomRule(
        rule: CustomRuleSpec,
        sender: String,
        normalizedBody: String,
        detectedProvider: ProviderCode?,
    ): ParsedSmsTransaction? {
        if (rule.senderPattern.isNotBlank()) {
            val senderOk = runCatching {
                Regex(rule.senderPattern, RegexOption.IGNORE_CASE).containsMatchIn(sender)
            }.getOrDefault(false)
            if (!senderOk) return null
        }
        val regex = runCatching { Regex(rule.bodyRegex, RegexOption.IGNORE_CASE) }.getOrNull() ?: return null
        val match = regex.find(normalizedBody) ?: return null
        val amtToken = runCatching { match.groups["amount"]?.value }.getOrNull()
            ?: match.groupValues.getOrNull(1)
        val amountPaisa = amtToken?.let { SmsNormalizer.parseNumberTokenToPaisa(it) }
            ?: SmsNormalizer.extractFirstAmountPaisa(normalizedBody)
            ?: return null
        if (amountPaisa <= 0L) return null

        val provider = runCatching { ProviderCode.valueOf(rule.providerCode) }.getOrNull()
            ?: detectedProvider ?: ProviderCode.GENERIC_BANK
        return ParsedSmsTransaction(
            provider = provider,
            ruleId = "custom:${rule.id}",
            type = rule.transactionType,
            amountPaisa = amountPaisa,
            feePaisa = extractFeePaisa(normalizedBody),
            reportedBalancePaisa = extractBalancePaisa(normalizedBody),
            accountHintLast4 = LAST4_REGEX.find(normalizedBody)?.groupValues?.getOrNull(1),
            merchantOrCounterparty = runCatching { match.groups["merchant"]?.value?.trim() }.getOrNull()
                ?: rule.defaultNote,
            externalRefId = TID_REGEX.find(normalizedBody)?.groupValues?.getOrNull(1),
            suggestedCategoryId = rule.defaultCategoryId,
            confidence = 0.98,
            customDefaultAccountId = rule.defaultAccountId,
            customDefaultNote = rule.defaultNote,
        )
    }

    private fun extractFeePaisa(normalized: String): Long {
        val m = FEE_REGEX.find(normalized) ?: return 0L
        return groupsToPaisa(m.groupValues[1], m.groupValues[2]) ?: 0L
    }

    private fun extractBalancePaisa(normalized: String): Long? {
        val m = BALANCE_REGEX.find(normalized) ?: return null
        return groupsToPaisa(m.groupValues[1], m.groupValues[2])
    }

    private fun groupsToPaisa(whole: String, frac: String): Long? {
        if (whole.isBlank()) return null
        val cleanWhole = whole.replace(",", "")
        val token = if (frac.isNotBlank()) "$cleanWhole.$frac" else cleanWhole
        return SmsNormalizer.parseNumberTokenToPaisa(token)
    }

    private fun cleanCounterparty(raw: String): String =
        raw.replace(Regex("""\b(?:JAZZ-?xxx\w+|JAZZCASH-?xxx\w+|PK\d{2}[A-Z0-9*]+)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd('-', ',', ':')

    private fun isStandaloneBankFee(normalized: String): Boolean =
        Regex("""(?i)\b(withholding tax|WHT|FED|service charges|SMS alert charges|annual fee|debit card fee)\b""")
            .containsMatchIn(normalized)

    private fun suggestCategory(merchant: String?, body: String, isInflow: Boolean): String? {
        val text = "${merchant.orEmpty()} $body".lowercase()
        if (isInflow) {
            return when {
                "salary" in text -> "cat_salary"
                else -> "cat_other_inc"
            }
        }
        return when {
            listOf("foodpanda", "kfc", "mcdonald", "cheezious", "pizza", "cafe", "coffee", "restaurant", "chai", "bakery").any { it in text } -> "cat_food"
            listOf("imtiaz", "alfatah", "carrefour", "metro", "mart", "grocery", "superstore", "naheed").any { it in text } -> "cat_groceries"
            listOf("pso", "shell", "attock", "total parco", "fuel", "petrol", "indrive", "yango", "uber", "careem").any { it in text } -> "cat_fuel"
            listOf("k-electric", "lesco", "iesco", "wapda", "sngpl", "ssgc", "ptcl", "nayatel", "bill").any { it in text } -> "cat_bills"
            listOf("openai", "chatgpt", "google one", "netflix", "spotify", "mobile load", "load", "easyload", "oracle").any { it in text } -> "cat_mobile"
            listOf("daraz", "amazon", "aliexpress", "outfitters", "khaadi").any { it in text } -> "cat_shopping"
            listOf("pharmacy", "chughtai", "hospital", "clinic", "dvago", "shifa").any { it in text } -> "cat_health"
            isStandaloneBankFee(body) -> "cat_fees"
            else -> null
        }
    }
}

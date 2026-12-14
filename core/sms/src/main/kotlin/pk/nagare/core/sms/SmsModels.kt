package pk.nagare.core.sms

import pk.nagare.core.model.CaptureSource
import pk.nagare.core.model.TransactionType

enum class ProviderCode(val displayName: String) {
    MEEZAN("Meezan Bank"),
    JAZZCASH("JazzCash"),
    EASYPAISA("Easypaisa"),
    HBL("HBL"),
    UBL("UBL"),
    ALFALAH("Bank Alfalah"),
    MCB("MCB"),
    ABL("Allied Bank"),
    SCB("Standard Chartered"),
    FAYSAL("Faysal Bank"),
    SADAPAY("SadaPay"),
    NAYAPAY("NayaPay"),
    GENERIC_BANK("Bank / Wallet"),
}

data class RawSmsInput(
    val sender: String,
    val body: String,
    val receivedAtEpochMs: Long,
    val source: CaptureSource = CaptureSource.SMS,
    val packageName: String? = null,
)

data class CustomRuleSpec(
    val id: String,
    val name: String,
    val providerCode: String,
    val senderPattern: String,
    val bodyRegex: String,
    val transactionType: TransactionType,
    val defaultAccountId: String? = null,
    val defaultCategoryId: String? = null,
    val defaultNote: String? = null,
)

data class ParsedSmsTransaction(
    val provider: ProviderCode,
    val ruleId: String,
    val type: TransactionType,
    val amountPaisa: Long,
    val feePaisa: Long = 0L,
    val reportedBalancePaisa: Long? = null,
    val accountHintLast4: String? = null,
    val merchantOrCounterparty: String? = null,
    val externalRefId: String? = null,
    val suggestedCategoryId: String? = null,
    val isAtmOrCashOut: Boolean = false,
    val foreignCurrency: String? = null,
    val foreignAmountText: String? = null,
    val confidence: Double = 0.9,
    val customDefaultAccountId: String? = null,
    val customDefaultNote: String? = null,
)

sealed interface SmsParseResult {
    data class Matched(
        val normalizedBody: String,
        val rawHash: String,
        val transaction: ParsedSmsTransaction,
    ) : SmsParseResult

    data class Rejected(
        val normalizedBody: String,
        val rawHash: String,
        val reason: String,
    ) : SmsParseResult

    data class Unrecognized(
        val normalizedBody: String,
        val rawHash: String,
        val providerHint: ProviderCode?,
    ) : SmsParseResult
}

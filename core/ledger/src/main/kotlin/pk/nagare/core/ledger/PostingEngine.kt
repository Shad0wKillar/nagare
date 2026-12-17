package pk.nagare.core.ledger

import pk.nagare.core.model.BookClass
import pk.nagare.core.model.FeeTreatment
import pk.nagare.core.model.Money
import pk.nagare.core.model.PostingComponent

/**
 * Single balanced accounting leg.
 * Convention: positive signedPaisa = Debit; negative signedPaisa = Credit.
 */
data class PostingLine(
    val lineOrdinal: Int,
    val ledgerAccountId: String,
    val signedPaisa: Long,
    val currencyCode: String = Money.DEFAULT_CURRENCY,
    val component: PostingComponent,
    val categoryId: String? = null,
) {
    init {
        require(signedPaisa != 0L) { "Zero-valued posting line is forbidden" }
        require(signedPaisa != Long.MIN_VALUE) { "Long.MIN_VALUE is forbidden" }
    }
}

data class SystemLedgerIds(
    val incomeLedgerId: String,
    val expenseLedgerId: String,
    val feesExpenseLedgerId: String,
    val openingEquityLedgerId: String,
    val adjustmentEquityLedgerId: String,
)

/**
 * Pure deterministic double-entry posting engine.
 * Every generated journal is guaranteed to sum to 0 within EVERY currency.
 */
object PostingEngine {

    fun forInflow(
        destAccountLedgerId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        feeTreatment: FeeTreatment = FeeTreatment.NONE,
        categoryId: String?,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, feePaisa)
        if (feePaisa > 0L) {
            require(feeTreatment != FeeTreatment.NONE) {
                "Positive inflow fee ($feePaisa) requires an explicit FeeTreatment (WITHHELD_FROM_DESTINATION or ADDED_TO_SOURCE)"
            }
        }
        val lines = mutableListOf<PostingLine>()
        when {
            feePaisa > 0L && feeTreatment == FeeTreatment.WITHHELD_FROM_DESTINATION -> {
                require(amountPaisa > feePaisa) {
                    "Withheld fee ($feePaisa) must be strictly less than gross inflow ($amountPaisa)"
                }
                val netDest = Math.subtractExact(amountPaisa, feePaisa)
                lines += PostingLine(0, destAccountLedgerId, netDest, currencyCode, PostingComponent.PRINCIPAL)
                lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
                lines += PostingLine(2, system.incomeLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId)
            }
            feePaisa > 0L && feeTreatment == FeeTreatment.ADDED_TO_SOURCE -> {
                lines += PostingLine(0, destAccountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
                lines += PostingLine(1, system.incomeLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId)
                lines += PostingLine(2, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
                lines += PostingLine(3, destAccountLedgerId, -feePaisa, currencyCode, PostingComponent.FEE)
            }
            else -> {
                lines += PostingLine(0, destAccountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
                lines += PostingLine(1, system.incomeLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId)
            }
        }
        return verifyBalanced(lines)
    }

    fun forOutflow(
        sourceAccountLedgerId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        categoryId: String?,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, feePaisa)
        val totalOut = Math.addExact(amountPaisa, feePaisa)
        Money(totalOut, currencyCode)
        val lines = mutableListOf<PostingLine>()
        lines += PostingLine(0, system.expenseLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId)
        if (feePaisa > 0L) {
            lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
            lines += PostingLine(2, sourceAccountLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
        } else {
            lines += PostingLine(1, sourceAccountLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
        }
        return verifyBalanced(lines)
    }

    fun forTransfer(
        sourceAccountLedgerId: String,
        destAccountLedgerId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        feeTreatment: FeeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        require(sourceAccountLedgerId != destAccountLedgerId) {
            "Transfer source and destination accounts must differ"
        }
        validatePrincipalAndFee(amountPaisa, feePaisa)
        if (feePaisa > 0L) {
            require(feeTreatment != FeeTreatment.NONE) {
                "Positive transfer fee requires explicit FeeTreatment"
            }
        }
        val lines = mutableListOf<PostingLine>()
        when {
            feePaisa == 0L -> {
                lines += PostingLine(0, destAccountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
                lines += PostingLine(1, sourceAccountLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            }
            feeTreatment == FeeTreatment.WITHHELD_FROM_DESTINATION -> {
                require(amountPaisa > feePaisa) {
                    "Withheld transfer fee ($feePaisa) must be less than principal ($amountPaisa)"
                }
                val netDest = Math.subtractExact(amountPaisa, feePaisa)
                lines += PostingLine(0, destAccountLedgerId, netDest, currencyCode, PostingComponent.PRINCIPAL)
                lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
                lines += PostingLine(2, sourceAccountLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            }
            else -> {
                val totalSource = Math.addExact(amountPaisa, feePaisa)
                Money(totalSource, currencyCode)
                lines += PostingLine(0, destAccountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
                lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
                lines += PostingLine(2, sourceAccountLedgerId, -totalSource, currencyCode, PostingComponent.PRINCIPAL)
            }
        }
        return verifyBalanced(lines)
    }

    fun forIouGiven(
        sourceAccountLedgerId: String,
        personReceivableLedgerId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, feePaisa)
        val totalSource = Math.addExact(amountPaisa, feePaisa)
        Money(totalSource, currencyCode)
        val lines = mutableListOf<PostingLine>()
        lines += PostingLine(0, personReceivableLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
        if (feePaisa > 0L) {
            lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
            lines += PostingLine(2, sourceAccountLedgerId, -totalSource, currencyCode, PostingComponent.PRINCIPAL)
        } else {
            lines += PostingLine(1, sourceAccountLedgerId, -totalSource, currencyCode, PostingComponent.PRINCIPAL)
        }
        return verifyBalanced(lines)
    }

    fun forIouReceived(
        destAccountLedgerId: String,
        personPayableLedgerId: String,
        amountPaisa: Long,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, 0L)
        return verifyBalanced(
            listOf(
                PostingLine(0, destAccountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
                PostingLine(1, personPayableLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
            ),
        )
    }

    fun forIouSettlement(
        accountLedgerId: String,
        personLedgerId: String,
        amountPaisa: Long,
        receivingRepayment: Boolean,
        feePaisa: Long = 0L,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, feePaisa)
        if (receivingRepayment) {
            require(feePaisa == 0L) { "Incoming IOU repayment cannot carry an outgoing fee" }
        }
        val lines = mutableListOf<PostingLine>()
        if (receivingRepayment) {
            lines += PostingLine(0, accountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            lines += PostingLine(1, personLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
        } else {
            val totalOut = Math.addExact(amountPaisa, feePaisa)
            Money(totalOut, currencyCode)
            lines += PostingLine(0, personLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            if (feePaisa > 0L) {
                lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
                lines += PostingLine(2, accountLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
            } else {
                lines += PostingLine(1, accountLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
            }
        }
        return verifyBalanced(lines)
    }

    fun forExpenseFundedByPerson(
        personPayableLedgerId: String,
        amountPaisa: Long,
        categoryId: String?,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, 0L)
        return verifyBalanced(
            listOf(
                PostingLine(0, system.expenseLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId),
                PostingLine(1, personPayableLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
            ),
        )
    }

    fun forReceivableSettledByExpense(
        personReceivableLedgerId: String,
        amountPaisa: Long,
        categoryId: String?,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, 0L)
        return verifyBalanced(
            listOf(
                PostingLine(0, system.expenseLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId),
                PostingLine(1, personReceivableLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
            ),
        )
    }

    /**
     * Single-journal opposing debt offset: reduces both what you owe (payable) and what they owe you (receivable)
     * by [amountPaisa] without touching any wallet, income, or expense ledger.
     */
    fun forOpposingIouOffset(
        personPayableLedgerId: String,
        personReceivableLedgerId: String,
        amountPaisa: Long,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        require(personPayableLedgerId != personReceivableLedgerId) {
            "Payable and receivable ledgers must differ"
        }
        validatePrincipalAndFee(amountPaisa, 0L)
        return verifyBalanced(
            listOf(
                PostingLine(0, personPayableLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
                PostingLine(1, personReceivableLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
            ),
        )
    }

    /**
     * Advance contribution received from Family / Landlord / Renters into a wallet for a specific bill cycle.
     * Credits the bill cycle's internal clearing ledger (NOT income, NOT personal payable).
     */
    fun forBillAdvance(
        destWalletLedgerId: String,
        cycleClearingLedgerId: String,
        amountPaisa: Long,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, 0L)
        return verifyBalanced(
            listOf(
                PostingLine(0, destWalletLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
                PostingLine(1, cycleClearingLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
            ),
        )
    }

    /**
     * Refunding surplus bill money held in a cycle's clearing ledger back out of a wallet.
     */
    fun forBillAdvanceRefund(
        sourceWalletLedgerId: String,
        cycleClearingLedgerId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, feePaisa)
        val totalOut = Math.addExact(amountPaisa, feePaisa)
        Money(totalOut, currencyCode)
        val lines = mutableListOf<PostingLine>()
        lines += PostingLine(0, cycleClearingLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
        if (feePaisa > 0L) {
            lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
            lines += PostingLine(2, sourceWalletLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
        } else {
            lines += PostingLine(1, sourceWalletLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
        }
        return verifyBalanced(lines)
    }

    /**
     * Paying a shared/funded bill provider from a wallet: debits the cycle's clearing ledger,
     * credits the wallet, and books any payment fee to bank fees expense.
     */
    fun forBillProviderPayment(
        sourceWalletLedgerId: String,
        cycleClearingLedgerId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, feePaisa)
        val totalOut = Math.addExact(amountPaisa, feePaisa)
        Money(totalOut, currencyCode)
        val lines = mutableListOf<PostingLine>()
        lines += PostingLine(0, cycleClearingLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
        if (feePaisa > 0L) {
            lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE, FEE_CATEGORY_ID)
            lines += PostingLine(2, sourceWalletLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
        } else {
            lines += PostingLine(1, sourceWalletLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
        }
        return verifyBalanced(lines)
    }

    /**
     * Recognizing the user's personal share of a shared/funded bill from the cycle's clearing ledger.
     */
    fun forBillExpenseRecognition(
        cycleClearingLedgerId: String,
        amountPaisa: Long,
        categoryId: String?,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, 0L)
        return verifyBalanced(
            listOf(
                PostingLine(0, system.expenseLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId),
                PostingLine(1, cycleClearingLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
            ),
        )
    }

    /**
     * Recognizing an unpaid contributor share on a paid bill as a receivable from that person.
     */
    fun forBillShareReceivable(
        cycleClearingLedgerId: String,
        personReceivableLedgerId: String,
        amountPaisa: Long,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        validatePrincipalAndFee(amountPaisa, 0L)
        return verifyBalanced(
            listOf(
                PostingLine(0, personReceivableLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
                PostingLine(1, cycleClearingLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL),
            ),
        )
    }

    fun forOpeningBalance(
        accountLedgerId: String,
        bookClass: BookClass,
        openingAmountPaisa: Long,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        require(openingAmountPaisa != 0L) { "Zero opening balance needs no journal" }
        Money(openingAmountPaisa, currencyCode)
        val signedAccountDelta = when (bookClass) {
            BookClass.ASSET -> openingAmountPaisa
            BookClass.LIABILITY -> -openingAmountPaisa
            else -> error("Opening balance only valid for ASSET or LIABILITY accounts")
        }
        return verifyBalanced(
            listOf(
                PostingLine(0, accountLedgerId, signedAccountDelta, currencyCode, PostingComponent.OPENING),
                PostingLine(1, system.openingEquityLedgerId, -signedAccountDelta, currencyCode, PostingComponent.OPENING),
            ),
        )
    }

    fun forBalanceAdjustment(
        accountLedgerId: String,
        signedAccountDeltaPaisa: Long,
        system: SystemLedgerIds,
        currencyCode: String = Money.DEFAULT_CURRENCY,
    ): List<PostingLine> {
        require(signedAccountDeltaPaisa != 0L) { "Adjustment delta must be non-zero" }
        Money(signedAccountDeltaPaisa, currencyCode)
        return verifyBalanced(
            listOf(
                PostingLine(0, accountLedgerId, signedAccountDeltaPaisa, currencyCode, PostingComponent.ADJUSTMENT),
                PostingLine(1, system.adjustmentEquityLedgerId, -signedAccountDeltaPaisa, currencyCode, PostingComponent.ADJUSTMENT),
            ),
        )
    }

    fun verifyBalanced(lines: List<PostingLine>): List<PostingLine> {
        require(lines.size >= 2) { "A journal must have at least 2 posting lines" }
        val sumsByCurrency = mutableMapOf<String, Long>()
        for (line in lines) {
            val prev = sumsByCurrency[line.currencyCode] ?: 0L
            sumsByCurrency[line.currencyCode] = Math.addExact(prev, line.signedPaisa)
        }
        for ((currency, sum) in sumsByCurrency) {
            check(sum == 0L) { "Unbalanced journal for currency $currency! Sum=$sum paisa across $lines" }
        }
        return lines
    }

    private fun validatePrincipalAndFee(amountPaisa: Long, feePaisa: Long) {
        require(amountPaisa > 0L) { "Principal amount must be positive: $amountPaisa" }
        require(feePaisa >= 0L) { "Fee must be non-negative: $feePaisa" }
        Money(amountPaisa)
        if (feePaisa > 0L) Money(feePaisa)
    }

    const val FEE_CATEGORY_ID: String = "cat_fees"
}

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
 * Every generated journal is guaranteed to sum to 0 within its currency.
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
        val lines = mutableListOf<PostingLine>()
        if (feePaisa > 0L && feeTreatment == FeeTreatment.WITHHELD_FROM_DESTINATION) {
            require(amountPaisa > feePaisa) {
                "Withheld fee ($feePaisa) must be strictly less than gross inflow ($amountPaisa)"
            }
            val netDest = Math.subtractExact(amountPaisa, feePaisa)
            lines += PostingLine(0, destAccountLedgerId, netDest, currencyCode, PostingComponent.PRINCIPAL)
            lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE)
            lines += PostingLine(2, system.incomeLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId)
        } else if (feePaisa > 0L && feeTreatment == FeeTreatment.ADDED_TO_SOURCE) {
            // Destination receives full principal, fee charged separately to destination
            lines += PostingLine(0, destAccountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            lines += PostingLine(1, system.incomeLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId)
            lines += PostingLine(2, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE)
            lines += PostingLine(3, destAccountLedgerId, -feePaisa, currencyCode, PostingComponent.FEE)
        } else {
            lines += PostingLine(0, destAccountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            lines += PostingLine(1, system.incomeLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId)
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
        Money(totalOut, currencyCode) // bounds check
        val lines = mutableListOf<PostingLine>()
        lines += PostingLine(0, system.expenseLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL, categoryId)
        if (feePaisa > 0L) {
            lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE)
            lines += PostingLine(2, sourceAccountLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
        } else {
            lines += PostingLine(1, sourceAccountLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
        }
        return verifyBalanced(lines)
    }

    /**
     * Covers Bank -> JazzCash, ATM Bank -> Cash, Wallet -> Bank, and Credit Card bill payment.
     * Principal is 100% neutral on income/expense; only an explicit fee counts as spending.
     */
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
                lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE)
                lines += PostingLine(2, sourceAccountLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            }
            else -> {
                val totalSource = Math.addExact(amountPaisa, feePaisa)
                Money(totalSource, currencyCode)
                lines += PostingLine(0, destAccountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
                lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE)
                lines += PostingLine(2, sourceAccountLedgerId, -totalSource, currencyCode, PostingComponent.PRINCIPAL)
            }
        }
        return verifyBalanced(lines)
    }

    /**
     * You lent money to (or paid on behalf of) a person: Debit Person Receivable, Credit Account.
     * Principal is NOT an expense; optional transfer fee is booked to fees expense.
     */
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
            lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE)
            lines += PostingLine(2, sourceAccountLedgerId, -totalSource, currencyCode, PostingComponent.PRINCIPAL)
        } else {
            lines += PostingLine(1, sourceAccountLedgerId, -totalSource, currencyCode, PostingComponent.PRINCIPAL)
        }
        return verifyBalanced(lines)
    }

    /**
     * You borrowed money from a person: Debit Account, Credit Person Payable.
     * Principal is NOT income.
     */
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

    /**
     * Settlement of an open IOU:
     * - [receivingRepayment] = true: person pays you back -> Debit Account, Credit Person Receivable.
     * - [receivingRepayment] = false: you pay person back -> Debit Person Payable, Debit Fee (optional), Credit Account.
     */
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
        val lines = mutableListOf<PostingLine>()
        if (receivingRepayment) {
            lines += PostingLine(0, accountLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            lines += PostingLine(1, personLedgerId, -amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
        } else {
            val totalOut = Math.addExact(amountPaisa, feePaisa)
            Money(totalOut, currencyCode)
            lines += PostingLine(0, personLedgerId, amountPaisa, currencyCode, PostingComponent.PRINCIPAL)
            if (feePaisa > 0L) {
                lines += PostingLine(1, system.feesExpenseLedgerId, feePaisa, currencyCode, PostingComponent.FEE)
                lines += PostingLine(2, accountLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
            } else {
                lines += PostingLine(1, accountLedgerId, -totalOut, currencyCode, PostingComponent.PRINCIPAL)
            }
        }
        return verifyBalanced(lines)
    }

    /**
     * Opening balance journal for a new account.
     * For ASSET: positive opening -> Debit Asset, Credit Opening Equity.
     * For LIABILITY (e.g., credit card debt): positive owed -> Debit Opening Equity, Credit Liability.
     */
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

    /**
     * Balance reconciliation adjustment (signedAccountDelta > 0 increases account, < 0 decreases account).
     */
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
        var sum = 0L
        for (line in lines) {
            sum = Math.addExact(sum, line.signedPaisa)
        }
        check(sum == 0L) { "Unbalanced journal detected! Sum=$sum paisa across $lines" }
        return lines
    }

    private fun validatePrincipalAndFee(amountPaisa: Long, feePaisa: Long) {
        require(amountPaisa > 0L) { "Principal amount must be positive: $amountPaisa" }
        require(feePaisa >= 0L) { "Fee must be non-negative: $feePaisa" }
        Money(amountPaisa)
        if (feePaisa > 0L) Money(feePaisa)
    }
}

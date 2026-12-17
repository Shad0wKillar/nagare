package pk.nagare.core.ledger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import pk.nagare.core.model.BookClass
import pk.nagare.core.model.FeeTreatment

class PostingEngineTest {

    private val system = SystemLedgerIds(
        incomeLedgerId = "sys_income",
        expenseLedgerId = "sys_expense",
        feesExpenseLedgerId = "sys_fees",
        openingEquityLedgerId = "sys_opening",
        adjustmentEquityLedgerId = "sys_adjust",
    )

    @Test
    fun atmWithdrawalAndCashSpendScenarioMatchesExactPaisa() {
        // Starting with Bank PKR 10,000, withdraw PKR 1,000 with PKR 20 fee, then spend PKR 250 cash.
        // Expected: Bank = 8,980, Cash = 750, Net Worth = 9,730, Total Spending = 270 (250 + 20 fee).
        val allPostings = mutableListOf<PostingLine>()
        allPostings += PostingEngine.forOpeningBalance("bank", BookClass.ASSET, 1_000_000L, system)
        allPostings += PostingEngine.forTransfer("bank", "cash", 100_000L, feePaisa = 2_000L, system = system)
        allPostings += PostingEngine.forOutflow("cash", 25_000L, feePaisa = 0L, categoryId = "cat_food", system = system)

        assertEquals(0L, allPostings.sumOf { it.signedPaisa })
        val bankBal = allPostings.filter { it.ledgerAccountId == "bank" }.sumOf { it.signedPaisa }
        val cashBal = allPostings.filter { it.ledgerAccountId == "cash" }.sumOf { it.signedPaisa }
        val spending = allPostings
            .filter { it.ledgerAccountId == system.expenseLedgerId || it.ledgerAccountId == system.feesExpenseLedgerId }
            .sumOf { it.signedPaisa }

        assertEquals(898_000L, bankBal)
        assertEquals(75_000L, cashBal)
        assertEquals(973_000L, bankBal + cashBal)
        assertEquals(27_000L, spending)
    }

    @Test
    fun creditCardPurchaseAndPaymentCountsExpenseOnce() {
        val all = mutableListOf<PostingLine>()
        all += PostingEngine.forOpeningBalance("bank", BookClass.ASSET, 500_000L, system)
        all += PostingEngine.forOutflow("card", 120_000L, feePaisa = 0L, categoryId = "cat_shop", system = system)
        all += PostingEngine.forTransfer("bank", "card", 120_000L, feePaisa = 0L, system = system)

        assertEquals(0L, all.sumOf { it.signedPaisa })
        assertEquals(380_000L, all.filter { it.ledgerAccountId == "bank" }.sumOf { it.signedPaisa })
        assertEquals(0L, all.filter { it.ledgerAccountId == "card" }.sumOf { it.signedPaisa })
        assertEquals(120_000L, all.filter { it.ledgerAccountId == system.expenseLedgerId }.sumOf { it.signedPaisa })
    }

    @Test
    fun iouGivenAndPartialSettlementPreservesNetWorthAndZeroSpending() {
        val all = mutableListOf<PostingLine>()
        all += PostingEngine.forOpeningBalance("jazzcash", BookClass.ASSET, 500_000L, system)
        all += PostingEngine.forIouGiven("jazzcash", "person_ali_rec", 150_000L, feePaisa = 0L, system = system)
        all += PostingEngine.forIouSettlement("cash", "person_ali_rec", 100_000L, receivingRepayment = true, system = system)

        assertEquals(0L, all.sumOf { it.signedPaisa })
        assertEquals(350_000L, all.filter { it.ledgerAccountId == "jazzcash" }.sumOf { it.signedPaisa })
        assertEquals(100_000L, all.filter { it.ledgerAccountId == "cash" }.sumOf { it.signedPaisa })
        assertEquals(50_000L, all.filter { it.ledgerAccountId == "person_ali_rec" }.sumOf { it.signedPaisa })
        assertEquals(0L, all.filter { it.ledgerAccountId == system.expenseLedgerId }.sumOf { it.signedPaisa })
        assertEquals(0L, all.filter { it.ledgerAccountId == system.incomeLedgerId }.sumOf { it.signedPaisa })
    }

    @Test
    fun withheldFeeInflowPostsNetDestinationAndGrossIncome() {
        val lines = PostingEngine.forInflow(
            destAccountLedgerId = "bank",
            amountPaisa = 100_000L,
            feePaisa = 2_500L,
            feeTreatment = FeeTreatment.WITHHELD_FROM_DESTINATION,
            categoryId = "cat_freelance",
            system = system,
        )
        assertEquals(0L, lines.sumOf { it.signedPaisa })
        assertEquals(97_500L, lines.first { it.ledgerAccountId == "bank" }.signedPaisa)
        assertEquals(2_500L, lines.first { it.ledgerAccountId == system.feesExpenseLedgerId }.signedPaisa)
        assertEquals(-100_000L, lines.first { it.ledgerAccountId == system.incomeLedgerId }.signedPaisa)
    }

    @Test
    fun transferToSameAccountAndZeroAmountsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            PostingEngine.forTransfer("bank", "bank", 10_000L, system = system)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PostingEngine.forOutflow("cash", 0L, categoryId = null, system = system)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PostingEngine.forOutflow("cash", -500L, categoryId = null, system = system)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PostingEngine.forInflow("bank", 100_000L, feePaisa = 2_000L, feeTreatment = FeeTreatment.NONE, categoryId = null, system = system)
        }
        assertThrows(IllegalStateException::class.java) {
            PostingEngine.verifyBalanced(
                listOf(
                    PostingLine(0, "a", 10_000L, "PKR", pk.nagare.core.model.PostingComponent.PRINCIPAL),
                    PostingLine(1, "b", -10_000L, "USD", pk.nagare.core.model.PostingComponent.PRINCIPAL),
                ),
            )
        }
    }

    @Test
    fun sharedElectricityBillWithLandlordAdvanceAndRenterReimbursementBalancesZeroClearing() {
        // Electricity bill = Rs. 10,000. My share = Rs. 4,000. Landlord gives Rs. 3,000 advance.
        // Renters owe Rs. 3,000 and reimburse Cash later.
        val all = mutableListOf<PostingLine>()
        all += PostingEngine.forOpeningBalance("bank", BookClass.ASSET, 2_000_000L, system)
        all += PostingEngine.forBillAdvance("bank", "elec_dec_clearing", 300_000L)
        all += PostingEngine.forBillProviderPayment("bank", "elec_dec_clearing", 1_000_000L, feePaisa = 0L, system = system)
        all += PostingEngine.forBillExpenseRecognition("elec_dec_clearing", 400_000L, "cat_bills", system)
        all += PostingEngine.forBillShareReceivable("elec_dec_clearing", "renters_rec", 300_000L)
        all += PostingEngine.forIouSettlement("cash", "renters_rec", 300_000L, receivingRepayment = true, system = system)

        assertEquals(0L, all.sumOf { it.signedPaisa })
        // Clearing finishes at exact 0
        assertEquals(0L, all.filter { it.ledgerAccountId == "elec_dec_clearing" }.sumOf { it.signedPaisa })
        // Only personal share (Rs. 4,000) hits expense; zero fake income
        assertEquals(400_000L, all.filter { it.ledgerAccountId == system.expenseLedgerId }.sumOf { it.signedPaisa })
        assertEquals(0L, all.filter { it.ledgerAccountId == system.incomeLedgerId }.sumOf { it.signedPaisa })
        // Net liquid cash movement = -Rs. 4,000 (started 20,000 -> bank 13,000 + cash 3,000 = 16,000)
        val bankBal = all.filter { it.ledgerAccountId == "bank" }.sumOf { it.signedPaisa }
        val cashBal = all.filter { it.ledgerAccountId == "cash" }.sumOf { it.signedPaisa }
        assertEquals(1_300_000L, bankBal)
        assertEquals(300_000L, cashBal)
        assertEquals(0L, all.filter { it.ledgerAccountId == "renters_rec" }.sumOf { it.signedPaisa })
    }

    @Test
    fun nonCashExpenseIouAndOpposingOffsetStayBalanced() {
        val all = mutableListOf<PostingLine>()
        // Ali pays Rs. 3,000 groceries for me -> my expense +3,000, Ali payable -3,000
        all += PostingEngine.forExpenseFundedByPerson("ali_pay", 300_000L, "cat_groceries", system)
        // I lend Ali Rs. 5,000 from cash -> Ali receivable +5,000, cash -5,000
        all += PostingEngine.forIouGiven("cash", "ali_rec", 500_000L, 0L, system)
        // Offset Rs. 3,000 opposing balances -> Ali payable 0, Ali receivable +2,000
        all += PostingEngine.forOpposingIouOffset("ali_pay", "ali_rec", 300_000L)
        // Ali pays my Rs. 2,000 internet bill to settle remaining receivable
        all += PostingEngine.forReceivableSettledByExpense("ali_rec", 200_000L, "cat_mobile", system)

        assertEquals(0L, all.sumOf { it.signedPaisa })
        assertEquals(0L, all.filter { it.ledgerAccountId == "ali_pay" }.sumOf { it.signedPaisa })
        assertEquals(0L, all.filter { it.ledgerAccountId == "ali_rec" }.sumOf { it.signedPaisa })
        assertEquals(500_000L, all.filter { it.ledgerAccountId == system.expenseLedgerId }.sumOf { it.signedPaisa })
    }
}

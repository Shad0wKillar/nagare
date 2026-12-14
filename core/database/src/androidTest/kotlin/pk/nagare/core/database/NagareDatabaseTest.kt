package pk.nagare.core.database

import android.database.sqlite.SQLiteConstraintException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pk.nagare.core.database.entity.PostingEntity
import pk.nagare.core.database.entity.TransactionEntity
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.model.AccountKind
import pk.nagare.core.model.BookClass
import pk.nagare.core.model.LedgerState

@RunWith(AndroidJUnit4::class)
class NagareDatabaseTest {

    private lateinit var db: NagareDatabase
    private lateinit var repo: NagareLedgerRepository

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = NagareDatabase.createInMemory(context)
        repo = NagareLedgerRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun atmWithdrawalAndCashSpendReconcilesExactlyOnRealSqlite() = runTest {
        repo.ensureSeeded()
        val bankId = repo.createAccount("Meezan Bank", AccountKind.BANK, openingBalancePaisa = 1_000_000L)
        val accounts = repo.observeAccountsWithBalances().first()
        val cashId = accounts.first { it.kind == AccountKind.CASH.name }.id

        val t0 = 1_765_700_000_000L
        // Withdraw Rs. 1,000 from Meezan -> Cash with Rs. 20 ATM fee
        repo.recordTransfer(
            fromAccountId = bankId,
            toAccountId = cashId,
            amountPaisa = 100_000L,
            feePaisa = 2_000L,
            note = "ATM withdrawal",
            occurredAtEpochMs = t0 + 1_000L,
        )
        // Spend Rs. 250 from Cash
        repo.recordOutflow(
            accountId = cashId,
            amountPaisa = 25_000L,
            categoryId = "cat_food",
            note = "Chai & paratha",
            occurredAtEpochMs = t0 + 2_000L,
        )

        val updatedAccounts = repo.observeAccountsWithBalances().first()
        val bankBal = updatedAccounts.first { it.id == bankId }.balancePaisa
        val cashBal = updatedAccounts.first { it.id == cashId }.balancePaisa
        val liquidTotal = repo.observeTotalLiquidPaisa().first()
        val periodTotals = repo.observePeriodFlowTotals(t0, t0 + 10_000L).first()

        assertEquals(898_000L, bankBal)
        assertEquals(75_000L, cashBal)
        assertEquals(973_000L, liquidTotal)
        assertEquals(0L, periodTotals.inflowPaisa)
        assertEquals(27_000L, periodTotals.outflowPaisa) // 250 food + 20 fee, NOT 1,000 ATM principal!
        assertEquals(100_000L, periodTotals.transferVolumePaisa)
    }

    @Test
    fun duplicateCommandIdIsIdempotentAndOutboxRecordsMutations() = runTest {
        repo.ensureSeeded()
        val cashId = repo.observeAccountsWithBalances().first().first { it.kind == AccountKind.CASH.name }.id
        val id1 = repo.recordInflow(cashId, 500_000L, categoryId = "cat_salary", commandId = "cmd-dup-1")
        val id2 = repo.recordInflow(cashId, 500_000L, categoryId = "cat_salary", commandId = "cmd-dup-1")

        assertEquals(id1, id2)
        assertEquals(500_000L, repo.observeTotalLiquidPaisa().first())
        val outboxCount = db.syncOutboxDao().observePendingCount().first()
        assertEquals(1, outboxCount)
    }

    @Test
    fun softDeleteAndUndoRestoreReconcilesBalances() = runTest {
        repo.ensureSeeded()
        val cashId = repo.observeAccountsWithBalances().first().first { it.kind == AccountKind.CASH.name }.id
        repo.recordInflow(cashId, 200_000L, categoryId = "cat_salary")
        val spendId = repo.recordOutflow(cashId, 50_000L, categoryId = "cat_food", note = "Lunch")
        assertEquals(150_000L, repo.observeTotalLiquidPaisa().first())

        repo.softDeleteTransaction(spendId)
        assertEquals(200_000L, repo.observeTotalLiquidPaisa().first())

        repo.restoreTransaction(spendId)
        assertEquals(150_000L, repo.observeTotalLiquidPaisa().first())
    }

    @Test
    fun iouPartialSettlementAndOverSettlementRejection() = runTest {
        repo.ensureSeeded()
        val jazzId = repo.observeAccountsWithBalances().first().first { it.kind == AccountKind.JAZZCASH.name }.id
        val cashId = repo.observeAccountsWithBalances().first().first { it.kind == AccountKind.CASH.name }.id
        repo.recordInflow(jazzId, 500_000L, categoryId = "cat_salary")

        val aliId = repo.getOrCreatePerson("Ali")
        repo.recordIou(jazzId, aliId, 150_000L, theyOweMe = true, note = "Dinner split")
        repo.recordIouSettlement(cashId, aliId, 100_000L, receivingRepayment = true)

        val people = repo.observePeopleBalances().first()
        assertEquals(50_000L, people.first { it.id == aliId }.netPaisa)

        // Attempting to settle more than remaining Rs. 500 must fail cleanly
        try {
            repo.recordIouSettlement(cashId, aliId, 60_000L, receivingRepayment = true)
            fail("Expected over-settlement rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("exceeds open IOU principal"))
        }
    }

    @Test
    fun sqliteTriggerBlocksUnbalancedPosting() = runTest {
        repo.ensureSeeded()
        val cash = repo.observeAccountsWithBalances().first().first { it.kind == AccountKind.CASH.name }
        val now = System.currentTimeMillis()
        val badDraft = TransactionEntity(
            id = "bad_txn_1",
            type = "OUTFLOW",
            entryKind = "BUSINESS",
            ledgerState = LedgerState.DRAFT.name,
            accountId = cash.id,
            amountPaisa = 10_000L,
            commandId = "bad_cmd_1",
            occurredAtEpochMs = now,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            originDeviceId = "test",
        )
        db.transactionDao().insertTransaction(badDraft)
        db.transactionDao().insertPostings(
            listOf(
                PostingEntity("bad_txn_1", 0, cash.ledgerAccountId, -10_000L, "PKR", "PRINCIPAL", null, now),
                PostingEntity("bad_txn_1", 1, "sys_expense_root", 9_000L, "PKR", "PRINCIPAL", null, now),
            ),
        )

        try {
            db.transactionDao().updateTransaction(badDraft.copy(ledgerState = LedgerState.POSTED.name))
            fail("Expected SQLite trigger to abort unbalanced POST")
        } catch (e: SQLiteConstraintException) {
            assertTrue(e.message.orEmpty().contains("unbalanced", ignoreCase = true))
        }
    }

    @Test
    fun recategorizationSyncsCategoryBreakdownAndReconcileIsIdempotent() = runTest {
        repo.ensureSeeded()
        val cashId = repo.observeAccountsWithBalances().first().first { it.kind == AccountKind.CASH.name }.id
        val t0 = 1_765_700_000_000L
        val txnId = repo.recordOutflow(cashId, 45_000L, categoryId = "cat_food", note = "Snacks", occurredAtEpochMs = t0 + 1000L)

        val before = repo.observeCategoryBreakdown(BookClass.EXPENSE, t0, t0 + 10_000L).first()
        assertEquals("cat_food", before.single().categoryId)

        // Recategorize inline to Groceries -> category breakdown MUST update immediately!
        repo.updateTransactionNote(txnId, note = "Grocery snacks", categoryId = "cat_groceries", updateCategory = true)
        val after = repo.observeCategoryBreakdown(BookClass.EXPENSE, t0, t0 + 10_000L).first()
        assertEquals("cat_groceries", after.single().categoryId)

        // Reconciliation idempotency check
        val rec1 = repo.reconcileAccountBalance(cashId, targetBalancePaisa = 100_000L, commandId = "rec-cmd-1")
        val rec2 = repo.reconcileAccountBalance(cashId, targetBalancePaisa = 100_000L, commandId = "rec-cmd-1")
        assertEquals(rec1, rec2)
        assertEquals(100_000L, repo.observeTotalLiquidPaisa().first())
    }
}

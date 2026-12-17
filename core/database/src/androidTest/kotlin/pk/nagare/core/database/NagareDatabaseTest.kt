package pk.nagare.core.database

import android.database.sqlite.SQLiteConstraintException
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pk.nagare.core.database.entity.PostingEntity
import pk.nagare.core.database.entity.TransactionEntity
import pk.nagare.core.database.repository.InitialAccountSetupItem
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.model.AccountKind
import pk.nagare.core.model.BillAmountMode
import pk.nagare.core.model.BillKind
import pk.nagare.core.model.BookClass
import pk.nagare.core.model.LedgerState
import pk.nagare.core.model.Money
import pk.nagare.core.model.RecurrenceUnit

@RunWith(AndroidJUnit4::class)
class NagareDatabaseTest {

    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        NagareDatabase::class.java,
    )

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

    @Test
    fun decimalOpeningBalanceAndCustomProviderAccount() = runTest {
        repo.ensureSeeded()
        val opening47 = Money.parseUserInput("0.47").amountPaisa
        assertEquals(47L, opening47)

        val nayaId = repo.createAccount(
            name = "NayaPay",
            kind = AccountKind.MOBILE_WALLET,
            openingBalancePaisa = opening47,
            providerLabel = "NayaPay",
            institutionCode = "NAYAPAY",
        )
        val created = repo.observeAccountsWithBalances().first().first { it.id == nayaId }
        assertEquals(47L, created.balancePaisa)
        assertEquals("NayaPay", created.providerLabel)
        assertEquals(47L, repo.observeTotalLiquidPaisa().first())

        repo.editOpeningBalance(nayaId, Money.parseUserInput("100.47").amountPaisa)
        assertEquals(10_047L, repo.observeTotalLiquidPaisa().first())
    }

    @Test
    fun variableSharedElectricityBillTracksPersonalShareWithZeroFakeIncome() = runTest {
        repo.ensureSeeded()
        val cashId = repo.observeAccountsWithBalances().first().first { it.kind == AccountKind.CASH.name }.id
        repo.editOpeningBalance(cashId, 2_000_000L) // Rs. 20,000 starting cash

        val t0 = System.currentTimeMillis() - 60_000L
        val todayDay = java.time.LocalDate.now(pk.nagare.core.model.KarachiCalendar.ZONE).toEpochDay()
        val billId = repo.saveBill(
            name = "LESCO Electricity",
            billKind = BillKind.ELECTRICITY,
            amountMode = BillAmountMode.VARIABLE,
            categoryId = "cat_bills",
            defaultAccountId = cashId,
            intervalUnit = RecurrenceUnit.MONTH,
            intervalCount = 1,
            firstDueEpochDay = todayDay,
            isSharedFunded = true,
            defaultContributorsCsv = "Family, Renters",
        )
        val cycle = repo.observeBillCycles(billId = billId).first().first()
        assertEquals(null, cycle.amountPaisa)

        // Enter actual monthly bill Rs. 15,000
        repo.enterBillAmount(cycle.cycleId, 1_500_000L)
        // Family gives Rs. 5,000, Renters give Rs. 4,000 into Cash
        repo.recordBillContribution(cycle.cycleId, "Family", false, cashId, 500_000L)
        repo.recordBillContribution(cycle.cycleId, "Renters", false, cashId, 400_000L)
        // Pay Rs. 15,000 bill from Cash
        repo.payBillCycle(cycle.cycleId, cashId, 1_500_000L)

        val updatedCycle = repo.observeBillCycles(cycleId = cycle.cycleId).first().single()
        assertEquals(600_000L, updatedCycle.personalSharePaisa)
        assertEquals(0L, updatedCycle.remainingToPayPaisa)
        assertEquals(0L, updatedCycle.clearingBalancePaisa)
        assertEquals(1_400_000L, repo.observeTotalLiquidPaisa().first()) // 20k + 5k + 4k - 15k = 14k

        val totals = repo.observePeriodFlowTotals(t0, System.currentTimeMillis() + 60_000L).first()
        assertEquals(0L, totals.inflowPaisa) // Zero fake income from Family/Renters!
        assertEquals(600_000L, totals.outflowPaisa) // Only personal Rs. 6,000 share!
    }

    @Test
    fun installmentIouAndOpposingDebtOffset() = runTest {
        repo.ensureSeeded()
        val cashId = repo.observeAccountsWithBalances().first().first { it.kind == AccountKind.CASH.name }.id
        repo.editOpeningBalance(cashId, 2_000_000L)
        val aliId = repo.getOrCreatePerson("Ali")
        val todayDay = java.time.LocalDate.now(pk.nagare.core.model.KarachiCalendar.ZONE).toEpochDay()

        val iouId = repo.recordIouWithPlan(
            accountId = cashId,
            personId = aliId,
            amountPaisa = 900_000L, // Rs. 9,000 in 3 installments of Rs. 3,000
            theyOweMe = true,
            note = "Phone installments",
            installmentCount = 3,
            intervalUnit = RecurrenceUnit.MONTH,
            intervalCount = 1,
            firstDueEpochDay = todayDay,
        )
        // Ali pays Rs. 4,000 (covers #1 fully + Rs. 1,000 toward #2)
        repo.recordIouSettlementTargeted(
            accountId = cashId,
            personId = aliId,
            amountPaisa = 400_000L,
            receivingRepayment = true,
            targetOriginTransactionId = iouId,
        )
        // Ali pays our Rs. 2,000 groceries bill (non-cash payable)
        repo.recordIouWithPlan(
            accountId = null,
            personId = aliId,
            amountPaisa = 200_000L,
            theyOweMe = false,
            nonCashExpense = true,
            categoryId = "cat_groceries",
            note = "Ali paid groceries",
        )
        // Offset opposing Rs. 2,000 balances
        repo.offsetOpposingIous(aliId, 200_000L)

        val aliBal = repo.observePeopleBalances().first().first { it.id == aliId }
        assertEquals(300_000L, aliBal.receivablePaisa) // 9k - 4k - 2k = 3k
        assertEquals(0L, aliBal.payablePaisa)
    }

    @Test
    fun migration1To2PreservesV1DataAndPassesRoomSchemaValidation() {
        val dbName = "nagare_migration_1_2_test.db"
        val now = 1_765_700_000_000L
        migrationHelper.createDatabase(dbName, 1).apply {
            execSQL(
                """
                INSERT INTO ledger_accounts (id, name, bookClass, currencyCode, systemRole, createdAtEpochMs, updatedAtEpochMs, revision, originDeviceId)
                VALUES
                  ('la_cash', 'Cash', 'ASSET', 'PKR', NULL, $now, $now, 1, 'test'),
                  ('sys_opening_equity', 'Opening Equity', 'EQUITY', 'PKR', 'OPENING_EQUITY', $now, $now, 1, 'test')
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO accounts (id, ledgerAccountId, name, kind, currencyCode, openingBalancePaisa, openingBalanceAsOfEpochMs, colorToken, iconToken, sortOrder, isArchived, createdAtEpochMs, updatedAtEpochMs, revision, originDeviceId)
                VALUES ('acct_cash', 'la_cash', 'Cash', 'CASH', 'PKR', 12345, $now, 'cyan', 'wallet', 0, 0, $now, $now, 1, 'test')
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO transactions (id, type, entryKind, ledgerState, accountId, amountPaisa, feePaisa, feeTreatment, currencyCode, needsNote, isSandbox, source, occurredAtEpochMs, timeZoneIdAtEntry, commandId, createdAtEpochMs, updatedAtEpochMs, revision, originDeviceId)
                VALUES ('tx_open', 'OPENING', 'OPENING', 'POSTED', 'acct_cash', 12345, 0, 'NONE', 'PKR', 0, 0, 'MANUAL', $now, 'Asia/Karachi', 'cmd_open_1', $now, $now, 1, 'test')
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO postings (transactionId, lineOrdinal, ledgerAccountId, signedPaisa, currencyCode, component, occurredAtEpochMs)
                VALUES
                  ('tx_open', 0, 'la_cash', 12345, 'PKR', 'OPENING', $now),
                  ('tx_open', 1, 'sys_opening_equity', -12345, 'PKR', 'OPENING', $now)
                """.trimIndent(),
            )
            close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(dbName, 2, true, NagareMigrations.MIGRATION_1_2)
        migrated.query("SELECT amountPaisa, accountId FROM transactions WHERE id = 'tx_open'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(12345L, c.getLong(0))
            assertEquals("acct_cash", c.getString(1))
        }
        migrated.query("SELECT COUNT(*) FROM bills").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        migrated.close()
    }

    @Test
    fun applyInitialSetupSetsBalancesCreatesWalletsWithoutFlowDistortionAndIsIdempotent() = runTest {
        repo.ensureSeeded()
        assertFalse(repo.observeHasAnyLedgerActivity().first())

        val seeded = repo.observeAccountsWithBalances(false).first()
        val cash = seeded.first { it.kind == AccountKind.CASH.name }
        val jazz = seeded.first { it.kind == AccountKind.JAZZCASH.name }
        val bank = seeded.first { it.kind == AccountKind.BANK.name }

        val items = listOf(
            InitialAccountSetupItem(
                existingAccountId = cash.id,
                name = "Cash",
                kind = AccountKind.CASH,
                uiBalancePaisa = 500_000L, // Rs. 5,000.00
            ),
            InitialAccountSetupItem(
                existingAccountId = jazz.id,
                name = "JazzCash",
                kind = AccountKind.JAZZCASH,
                archive = true, // user removed JazzCash
            ),
            InitialAccountSetupItem(
                existingAccountId = bank.id,
                name = "Meezan Bank",
                kind = AccountKind.BANK,
                uiBalancePaisa = 0L,
            ),
            InitialAccountSetupItem(
                existingAccountId = null,
                name = "NayaPay",
                kind = AccountKind.MOBILE_WALLET,
                providerLabel = "NayaPay",
                institutionCode = "NAYAPAY",
                colorToken = "amber",
                uiBalancePaisa = 47L, // Rs. 0.47
            ),
            InitialAccountSetupItem(
                existingAccountId = null,
                name = "Visa Card",
                kind = AccountKind.CARD,
                colorToken = "violet",
                uiBalancePaisa = -150_000L, // Owes Rs. 1,500.00
            ),
        )

        repo.applyInitialSetup(items)
        assertTrue(repo.observeHasAnyLedgerActivity().first())

        val after = repo.observeAccountsWithBalances(false).first()
        assertEquals(4, after.size) // Cash, Meezan Bank, NayaPay, Visa Card (JazzCash archived)
        assertEquals(500_000L, after.first { it.id == cash.id }.balancePaisa)
        assertEquals("Meezan Bank", after.first { it.id == bank.id }.name)
        assertEquals(0L, after.first { it.id == bank.id }.balancePaisa)
        assertEquals(47L, after.first { it.name == "NayaPay" }.balancePaisa)
        assertEquals(-150_000L, after.first { it.name == "Visa Card" }.balancePaisa)

        // Starting balances must NEVER inflate Money In / Money Out
        val flow = repo.observePeriodFlowTotals(0L, Long.MAX_VALUE, null).first()
        assertEquals(0L, flow.inflowPaisa)
        assertEquals(0L, flow.outflowPaisa)

        // Calling applyInitialSetup again must be a safe no-op (no duplicate NayaPay / no overwrite)
        repo.applyInitialSetup(items)
        val afterRetry = repo.observeAccountsWithBalances(false).first()
        assertEquals(4, afterRetry.size)
        assertEquals(500_000L, afterRetry.first { it.id == cash.id }.balancePaisa)
    }

    @Test
    fun updateAccountWithBalanceAtomicallyRoutesFreshAccountToOpeningAndActiveToReconcile() = runTest {
        repo.ensureSeeded()
        val cash = repo.observeAccountsWithBalances(false).first().first { it.kind == AccountKind.CASH.name }

        // 1. Fresh account (0 non-opening txns): saving Balance now = Rs. 5,000 updates OPENING cleanly
        repo.updateAccountWithBalance(
            accountId = cash.id,
            name = "Cash",
            kind = AccountKind.CASH,
            providerLabel = null,
            institutionCode = null,
            maskedIdentifier = null,
            colorToken = "emerald",
            targetCurrentBalancePaisa = 500_000L,
            newOpeningBalancePaisa = null,
        )
        val afterOpening = repo.observeAccountsWithBalances(false).first().first { it.id == cash.id }
        assertEquals(500_000L, afterOpening.openingBalancePaisa)
        assertEquals(500_000L, afterOpening.balancePaisa)
        assertEquals(0, repo.observeNonOpeningTransactionCountForAccount(cash.id).first())

        // 2. Record a real Rs. 1,040 expense -> balance becomes Rs. 3,960
        val catId = repo.observeActiveCategories().first().first().id
        repo.recordOutflow(
            accountId = cash.id,
            amountPaisa = 104_000L,
            categoryId = catId,
            note = "Karachi Hot n Spicy",
        )
        assertEquals(1, repo.observeNonOpeningTransactionCountForAccount(cash.id).first())

        // 3. Human is off by +Rs. 500 -> updates Balance now to Rs. 4,460 (records ADJUSTMENT, keeps opening 5,000)
        repo.updateAccountWithBalance(
            accountId = cash.id,
            name = "Cash",
            kind = AccountKind.CASH,
            providerLabel = null,
            institutionCode = null,
            maskedIdentifier = null,
            colorToken = "emerald",
            targetCurrentBalancePaisa = 446_000L,
            newOpeningBalancePaisa = null,
        )
        val afterAdjust = repo.observeAccountsWithBalances(false).first().first { it.id == cash.id }
        assertEquals(500_000L, afterAdjust.openingBalancePaisa)
        assertEquals(446_000L, afterAdjust.balancePaisa)
    }
}

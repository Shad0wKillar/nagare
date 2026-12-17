package pk.nagare.core.database.repository

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pk.nagare.core.database.NagareDatabase
import pk.nagare.core.database.dao.AccountLedgerEntryRow
import pk.nagare.core.database.dao.AccountWithBalanceRow
import pk.nagare.core.database.dao.BillCycleSummaryRow
import pk.nagare.core.database.dao.BillShareDetailRow
import pk.nagare.core.database.dao.CategoryTotalRow
import pk.nagare.core.database.dao.FlowBucketRow
import pk.nagare.core.database.dao.MerchantTotalRow
import pk.nagare.core.database.dao.OpenIouRow
import pk.nagare.core.database.dao.PeriodFlowTotalsRow
import pk.nagare.core.database.dao.PersonBalanceRow
import pk.nagare.core.database.dao.PersonPeriodSummaryRow
import pk.nagare.core.database.dao.TransactionSummaryRow
import pk.nagare.core.database.entity.AccountBalanceObservationEntity
import pk.nagare.core.database.entity.AccountEntity
import pk.nagare.core.database.entity.BillCycleEntity
import pk.nagare.core.database.entity.BillEntity
import pk.nagare.core.database.entity.BillJournalLinkEntity
import pk.nagare.core.database.entity.BillShareEntity
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.entity.IouAllocationEntity
import pk.nagare.core.database.entity.IouInstallmentEntity
import pk.nagare.core.database.entity.IouPlanEntity
import pk.nagare.core.database.entity.LedgerAccountEntity
import pk.nagare.core.database.entity.PersonEntity
import pk.nagare.core.database.entity.PersonNoteEntity
import pk.nagare.core.database.entity.PostingEntity
import pk.nagare.core.database.entity.SyncOutboxEntity
import pk.nagare.core.database.entity.TransactionEntity
import pk.nagare.core.database.entity.TransactionRevisionEntity
import pk.nagare.core.ledger.PostingEngine
import pk.nagare.core.ledger.PostingLine
import pk.nagare.core.ledger.SystemLedgerIds
import pk.nagare.core.model.AccountKind
import pk.nagare.core.model.BalanceKind
import pk.nagare.core.model.BillAmountMode
import pk.nagare.core.model.BillJournalRole
import pk.nagare.core.model.BillKind
import pk.nagare.core.model.BookClass
import pk.nagare.core.model.CategoryKind
import pk.nagare.core.model.Clock
import pk.nagare.core.model.EntryKind
import pk.nagare.core.model.FeeTreatment
import pk.nagare.core.model.IdGenerator
import pk.nagare.core.model.InstallmentScheduleCalculator
import pk.nagare.core.model.IouScheduleKind
import pk.nagare.core.model.KarachiCalendar
import pk.nagare.core.model.LedgerState
import pk.nagare.core.model.Money
import pk.nagare.core.model.RecurrenceUnit
import pk.nagare.core.model.SyncOutboxState
import pk.nagare.core.model.SystemClock
import pk.nagare.core.model.SystemLedgerRole
import pk.nagare.core.model.TransactionSource
import pk.nagare.core.model.TransactionType
import pk.nagare.core.model.UlidGenerator
import java.time.LocalDate

@Serializable
private data class OutboxPostingDto(
    val lineOrdinal: Int,
    val ledgerAccountId: String,
    val signedPaisa: String,
    val currencyCode: String,
    val component: String,
    val categoryId: String?,
)

@Serializable
private data class OutboxTransactionSnapshot(
    val id: String,
    val type: String?,
    val entryKind: String,
    val accountId: String?,
    val counterAccountId: String?,
    val amountPaisa: String,
    val feePaisa: String,
    val feeTreatment: String,
    val currencyCode: String,
    val categoryId: String?,
    val personId: String?,
    val merchant: String?,
    val note: String?,
    val needsNote: Boolean,
    val occurredAtEpochMs: Long,
    val deletedAtEpochMs: Long?,
    val revision: Long,
    val postings: List<OutboxPostingDto>,
)

/**
 * Single atomic command & query boundary for Nagare's double-entry ledger.
 */
data class InitialAccountSetupItem(
    val existingAccountId: String?,
    val name: String,
    val kind: AccountKind,
    val providerLabel: String? = null,
    val institutionCode: String? = null,
    val colorToken: String = "cyan",
    val iconToken: String = "wallet",
    val uiBalancePaisa: Long = 0L,
    val archive: Boolean = false,
)

class NagareLedgerRepository(
    private val db: NagareDatabase,
    private val clock: Clock = SystemClock,
    private val idGenerator: IdGenerator = UlidGenerator(clock),
    private val deviceId: String = "local-android",
) {
    private val json = Json { encodeDefaults = true }

    fun observeAccountsWithBalances(includeArchived: Boolean = false): Flow<List<AccountWithBalanceRow>> =
        db.accountDao().observeAccountsWithBalances(includeArchived).distinctUntilChanged()

    fun observeTotalLiquidPaisa(includeArchived: Boolean = false): Flow<Long> =
        db.accountDao().observeTotalLiquidPaisa(includeArchived).distinctUntilChanged()

    fun observeActiveCategories(): Flow<List<CategoryEntity>> =
        db.categoryDao().observeActiveCategories().distinctUntilChanged()

    fun observeActivePeople(): Flow<List<PersonEntity>> =
        db.personDao().observeActivePeople().distinctUntilChanged()

    fun observePeopleBalances(): Flow<List<PersonBalanceRow>> =
        db.personDao().observePeopleBalances().distinctUntilChanged()

    fun observeOpenIousWithRemaining(personId: String): Flow<List<OpenIouRow>> =
        db.transactionDao().observeOpenIousWithRemaining(personId).distinctUntilChanged()

    fun observeNeedsNoteCount(): Flow<Int> =
        db.transactionDao().observeNeedsNoteCount().distinctUntilChanged()

    fun observeLatestNeedsNoteTransaction(): Flow<TransactionSummaryRow?> =
        db.transactionDao().observeLatestNeedsNoteTransaction().distinctUntilChanged()

    fun observeAccountBalanceBefore(ledgerAccountId: String, beforeEpochMs: Long): Flow<Long> =
        db.accountDao().observeAccountBalanceBefore(ledgerAccountId, beforeEpochMs).distinctUntilChanged()

    fun observeAccountLedgerEntries(
        ledgerAccountId: String,
        startEpochMs: Long? = null,
        endExclusiveEpochMs: Long? = null,
    ): Flow<List<AccountLedgerEntryRow>> =
        db.transactionDao().observeAccountLedgerEntries(ledgerAccountId, startEpochMs, endExclusiveEpochMs)
            .distinctUntilChanged()

    fun observeTransactionSummaryById(transactionId: String): Flow<TransactionSummaryRow?> =
        db.transactionDao().observeTransactionSummaryById(transactionId).distinctUntilChanged()

    fun observeTransactions(
        accountId: String? = null,
        type: String? = null,
        categoryId: String? = null,
        personId: String? = null,
        needsNoteOnly: Boolean = false,
        includeAdjustments: Boolean = false,
        includeInternalAllocations: Boolean = false,
        startEpochMs: Long? = null,
        endExclusiveEpochMs: Long? = null,
        searchQuery: String? = null,
        limit: Int = 500,
    ): Flow<List<TransactionSummaryRow>> = db.transactionDao().observeTransactions(
        accountId = accountId,
        type = type,
        categoryId = categoryId,
        personId = personId,
        needsNoteOnly = needsNoteOnly,
        includeAdjustments = includeAdjustments,
        includeInternalAllocations = includeInternalAllocations,
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        escapedSearchQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }?.let(::escapeLike),
        limit = limit,
    ).distinctUntilChanged()

    fun observePersonNotes(personId: String): Flow<List<PersonNoteEntity>> =
        db.personNoteDao().observeNotesForPerson(personId).distinctUntilChanged()

    fun observeInstallmentsForPerson(personId: String): Flow<List<IouInstallmentEntity>> =
        db.iouPlanDao().observeInstallmentsForPerson(personId).distinctUntilChanged()

    fun observePlansForPerson(personId: String): Flow<List<IouPlanEntity>> =
        db.iouPlanDao().observePlansForPerson(personId).distinctUntilChanged()

    fun observePlanByOrigin(originTransactionId: String): Flow<IouPlanEntity?> =
        db.iouPlanDao().observePlanByOrigin(originTransactionId).distinctUntilChanged()

    fun observeInstallmentsForOrigin(originTransactionId: String): Flow<List<IouInstallmentEntity>> =
        db.iouPlanDao().observeInstallmentsForOrigin(originTransactionId).distinctUntilChanged()

    fun observeBills(includeArchived: Boolean = false): Flow<List<BillEntity>> =
        db.billDao().observeBills(includeArchived).distinctUntilChanged()

    fun observeBillCycles(
        billId: String? = null,
        cycleId: String? = null,
        startEpochDay: Long? = null,
        endExclusiveEpochDay: Long? = null,
        includeArchived: Boolean = false,
    ): Flow<List<BillCycleSummaryRow>> = db.billDao().observeBillCycleSummaries(
        billId = billId,
        cycleId = cycleId,
        startEpochDay = startEpochDay,
        endExclusiveEpochDay = endExclusiveEpochDay,
        includeArchived = includeArchived,
    ).distinctUntilChanged()

    fun observeBillShares(cycleId: String): Flow<List<BillShareDetailRow>> =
        db.billDao().observeBillShares(cycleId).distinctUntilChanged()

    fun observePeriodFlowTotals(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
    ): Flow<PeriodFlowTotalsRow> = db.transactionDao().observePeriodFlowTotals(
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        accountId = accountId,
    ).distinctUntilChanged()

    fun observeDailyFlowBuckets(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
    ): Flow<List<FlowBucketRow>> = db.transactionDao().observeDailyFlowBuckets(
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        accountId = accountId,
    ).distinctUntilChanged()

    fun observeMonthlyFlowBuckets(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
    ): Flow<List<FlowBucketRow>> = db.transactionDao().observeMonthlyFlowBuckets(
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        accountId = accountId,
    ).distinctUntilChanged()

    fun observeCategoryBreakdown(
        bookClass: BookClass,
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
    ): Flow<List<CategoryTotalRow>> = db.transactionDao().observeCategoryBreakdown(
        bookClass = bookClass.name,
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        accountId = accountId,
    ).distinctUntilChanged()

    fun observeTopMerchants(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
        limit: Int = 5,
    ): Flow<List<MerchantTotalRow>> = db.transactionDao().observeTopMerchants(
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        accountId = accountId,
        limit = limit,
    ).distinctUntilChanged()

    fun observeTopPeople(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
        limit: Int = 5,
    ): Flow<List<PersonPeriodSummaryRow>> = db.transactionDao().observeTopPeople(
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        accountId = accountId,
        limit = limit,
    ).distinctUntilChanged()

    suspend fun findTransactionById(id: String): TransactionEntity? = db.transactionDao().findById(id)

    suspend fun findTransactionByExternalRef(scope: String, refId: String): TransactionEntity? =
        db.transactionDao().findByExternalRef(scope, refId)

    suspend fun ensureSeeded() {
        db.withTransaction {
            val now = clock.nowEpochMs()
            ensureSystemLedgerIds(now)

            if (db.categoryDao().countActive() == 0) {
                val starterCategories = listOf(
                    CategoryEntity("cat_food", "Food & Dining", null, CategoryKind.EXPENSE.name, "coral", "restaurant", 1, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_groceries", "Groceries", null, CategoryKind.EXPENSE.name, "emerald", "shopping_cart", 2, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_fuel", "Fuel & Ride", null, CategoryKind.EXPENSE.name, "amber", "local_gas_station", 3, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_bills", "Bills & Utilities", null, CategoryKind.EXPENSE.name, "indigo", "bolt", 4, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_mobile", "Mobile & Internet", null, CategoryKind.EXPENSE.name, "cyan", "phone_android", 5, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_shopping", "Shopping", null, CategoryKind.EXPENSE.name, "violet", "shopping_bag", 6, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_health", "Health", null, CategoryKind.EXPENSE.name, "teal", "medical_services", 7, false, now, now, null, 1L, deviceId),
                    CategoryEntity(PostingEngine.FEE_CATEGORY_ID, "Bank Fees & Tax", null, CategoryKind.EXPENSE.name, "amber", "receipt", 8, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_other_exp", "Other Expense", null, CategoryKind.EXPENSE.name, "slate", "category", 9, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_salary", "Salary", null, CategoryKind.INCOME.name, "emerald", "payments", 10, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_freelance", "Freelance & Work", null, CategoryKind.INCOME.name, "cyan", "work", 11, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_other_inc", "Other Inflow", null, CategoryKind.INCOME.name, "teal", "savings", 12, false, now, now, null, 1L, deviceId),
                )
                db.categoryDao().insertAll(starterCategories)
            }

            if (db.accountDao().countAllNotDeleted() == 0) {
                createAccountInternal(
                    name = "Cash",
                    kind = AccountKind.CASH,
                    openingBalancePaisa = 0L,
                    colorToken = "emerald",
                    iconToken = "payments",
                    sortOrder = 0,
                    now = now,
                )
                createAccountInternal(
                    name = "JazzCash",
                    kind = AccountKind.JAZZCASH,
                    openingBalancePaisa = 0L,
                    institutionCode = "JAZZCASH",
                    colorToken = "coral",
                    iconToken = "phone_android",
                    sortOrder = 1,
                    now = now,
                )
                createAccountInternal(
                    name = "Bank Account",
                    kind = AccountKind.BANK,
                    openingBalancePaisa = 0L,
                    colorToken = "cyan",
                    iconToken = "account_balance",
                    sortOrder = 2,
                    now = now,
                )
            }
        }
    }

    suspend fun createAccount(
        name: String,
        kind: AccountKind,
        openingBalancePaisa: Long = 0L,
        providerLabel: String? = null,
        institutionCode: String? = null,
        maskedIdentifier: String? = null,
        colorToken: String = "cyan",
        iconToken: String = "wallet",
    ): String = db.withTransaction {
        require(name.isNotBlank()) { "Account name cannot be blank" }
        val now = clock.nowEpochMs()
        val sortOrder = db.accountDao().countAllNotDeleted()
        val cleanedProvider = providerLabel?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
        val resolvedInstitution = institutionCode?.trim()?.takeIf { it.isNotEmpty() } ?: when (kind) {
            AccountKind.JAZZCASH -> "JAZZCASH"
            AccountKind.EASYPAISA -> "EASYPAISA"
            else -> null
        }
        createAccountInternal(
            name = name.trim(),
            kind = kind,
            providerLabel = cleanedProvider,
            openingBalancePaisa = openingBalancePaisa,
            institutionCode = resolvedInstitution,
            maskedIdentifier = maskedIdentifier?.trim()?.takeIf { it.isNotEmpty() },
            colorToken = colorToken,
            iconToken = iconToken,
            sortOrder = sortOrder,
            now = now,
        )
    }

    suspend fun updateAccount(
        accountId: String,
        name: String,
        kind: AccountKind? = null,
        providerLabel: String? = null,
        updateProviderLabel: Boolean = false,
        institutionCode: String? = null,
        updateInstitutionCode: Boolean = false,
        maskedIdentifier: String? = null,
        colorToken: String? = null,
    ) = db.withTransaction {
        require(name.isNotBlank()) { "Account name cannot be blank" }
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val ledgerAccount = requireNotNull(db.ledgerAccountDao().findById(account.ledgerAccountId))
        val now = clock.nowEpochMs()
        val trimmedName = name.trim()

        val nextKind = kind?.name ?: account.kind
        val nextBookClass = if (nextKind == AccountKind.CARD.name) BookClass.LIABILITY.name else BookClass.ASSET.name
        if (nextBookClass != ledgerAccount.bookClass) {
            val txnCount = db.transactionDao().countTransactionsForAccount(account.id)
            require(txnCount == 0) {
                "Cannot switch between Card and Wallet/Bank once entries exist on this account"
            }
        }

        val nextProviderLabel = if (updateProviderLabel) {
            providerLabel?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
        } else {
            account.providerLabel
        }
        val nextInstitutionCode = if (updateInstitutionCode) {
            institutionCode?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            account.institutionCode
        }

        db.ledgerAccountDao().update(
            ledgerAccount.copy(
                name = trimmedName,
                bookClass = nextBookClass,
                updatedAtEpochMs = now,
                revision = ledgerAccount.revision + 1L,
            ),
        )
        db.accountDao().update(
            account.copy(
                name = trimmedName,
                kind = nextKind,
                providerLabel = nextProviderLabel,
                institutionCode = nextInstitutionCode,
                maskedIdentifier = maskedIdentifier?.trim()?.takeIf { it.isNotEmpty() },
                colorToken = colorToken ?: account.colorToken,
                updatedAtEpochMs = now,
                revision = account.revision + 1L,
            ),
        )
    }

    /**
     * Atomically updates an account's metadata AND optionally updates its starting balance
     * or records a current-balance adjustment inside a single Room transaction.
     */
    suspend fun updateAccountWithBalance(
        accountId: String,
        name: String,
        kind: AccountKind,
        providerLabel: String?,
        institutionCode: String?,
        maskedIdentifier: String?,
        colorToken: String,
        targetCurrentBalancePaisa: Long?,
        newOpeningBalancePaisa: Long?,
    ) = db.withTransaction {
        updateAccount(
            accountId = accountId,
            name = name,
            kind = kind,
            providerLabel = providerLabel,
            updateProviderLabel = true,
            institutionCode = institutionCode,
            updateInstitutionCode = true,
            maskedIdentifier = maskedIdentifier,
            colorToken = colorToken,
        )
        if (newOpeningBalancePaisa != null) {
            editOpeningBalance(accountId, newOpeningBalancePaisa)
        } else if (targetCurrentBalancePaisa != null) {
            // Decide opening-vs-reconcile atomically inside the same DB transaction so
            // concurrent SMS/background entries never cause an opening edit to mis-set balance.
            val nonOpeningCount = db.transactionDao().countNonOpeningTransactionsForAccount(accountId)
            if (nonOpeningCount == 0) {
                val repoOpening = if (kind == AccountKind.CARD) {
                    -targetCurrentBalancePaisa
                } else {
                    targetCurrentBalancePaisa
                }
                editOpeningBalance(accountId, repoOpening)
            } else {
                reconcileAccountBalance(accountId, targetCurrentBalancePaisa, note = "Balance adjusted")
            }
        }
    }

    fun observeHasAnyLedgerActivity(): Flow<Boolean> =
        db.transactionDao().observeHasAnyLedgerActivity()

    fun observeNonOpeningTransactionCountForAccount(accountId: String): Flow<Int> =
        db.transactionDao().observeNonOpeningTransactionCountForAccount(accountId)

    /**
     * Atomically applies first-time wallet & starting-balance setup in a single DB transaction.
     * Re-checks ledger activity inside the transaction so retries or late background captures
     * can never duplicate optional accounts or overwrite existing financial history.
     */
    suspend fun applyInitialSetup(items: List<InitialAccountSetupItem>) = db.withTransaction {
        require(items.isNotEmpty()) { "Add at least one account" }
        val nonArchived = items.filter { !it.archive }
        require(nonArchived.isNotEmpty()) { "Keep at least one active account" }
        nonArchived.forEach { item ->
            require(item.name.isNotBlank()) { "Account name cannot be blank" }
        }
        // Idempotency / safety guard: if ledger activity already exists, never overwrite or duplicate.
        if (db.transactionDao().hasAnyLedgerActivity()) {
            return@withTransaction
        }

        val now = clock.nowEpochMs()
        ensureSystemLedgerIds(now)
        var nextSort = db.accountDao().countAllNotDeleted()

        for (item in items) {
            val trimmedName = item.name.trim()
            if (item.existingAccountId != null) {
                val account = db.accountDao().findById(item.existingAccountId) ?: continue
                if (item.archive) {
                    editOpeningBalance(account.id, 0L, asOfEpochMs = now)
                    db.accountDao().update(
                        account.copy(
                            isArchived = true,
                            updatedAtEpochMs = now,
                            revision = account.revision + 1L,
                        ),
                    )
                } else {
                    if (trimmedName != account.name) {
                        updateAccount(accountId = account.id, name = trimmedName)
                    }
                    val resolvedKind = runCatching { AccountKind.valueOf(account.kind) }
                        .getOrDefault(AccountKind.OTHER)
                    val repoOpening = if (resolvedKind == AccountKind.CARD) {
                        -item.uiBalancePaisa
                    } else {
                        item.uiBalancePaisa
                    }
                    editOpeningBalance(account.id, repoOpening, asOfEpochMs = now)
                }
            } else if (!item.archive) {
                val repoOpening = if (item.kind == AccountKind.CARD) {
                    -item.uiBalancePaisa
                } else {
                    item.uiBalancePaisa
                }
                val resolvedInstitution = item.institutionCode?.trim()?.takeIf { it.isNotEmpty() }
                    ?: when (item.kind) {
                        AccountKind.JAZZCASH -> "JAZZCASH"
                        AccountKind.EASYPAISA -> "EASYPAISA"
                        else -> null
                    }
                createAccountInternal(
                    name = trimmedName,
                    kind = item.kind,
                    openingBalancePaisa = repoOpening,
                    providerLabel = item.providerLabel,
                    institutionCode = resolvedInstitution,
                    maskedIdentifier = null,
                    colorToken = item.colorToken,
                    iconToken = item.iconToken,
                    sortOrder = nextSort++,
                    now = now,
                )
            }
        }
    }

    /**
     * Atomically creates, updates, or clears an account's starting (OPENING) balance journal
     * while keeping AccountEntity.openingBalancePaisa & openingTransactionId 100% in sync.
     */
    suspend fun editOpeningBalance(
        accountId: String,
        newOpeningPaisa: Long,
        asOfEpochMs: Long? = null,
    ) = db.withTransaction {
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val ledgerAccount = requireNotNull(db.ledgerAccountDao().findById(account.ledgerAccountId))
        val bookClass = BookClass.valueOf(ledgerAccount.bookClass)
        val now = clock.nowEpochMs()
        val effectiveAsOf = asOfEpochMs ?: account.openingBalanceAsOfEpochMs
        val system = ensureSystemLedgerIds(now)

        val existingOpening = account.openingTransactionId?.let { db.transactionDao().findById(it) }
            ?.takeIf { it.deletedAtEpochMs == null && it.entryKind == EntryKind.OPENING.name }

        if (newOpeningPaisa == 0L) {
            if (existingOpening != null) {
                val deleted = existingOpening.copy(
                    deletedAtEpochMs = now,
                    updatedAtEpochMs = now,
                    revision = existingOpening.revision + 1L,
                )
                db.transactionDao().updateTransaction(deleted)
                recordRevisionAndOutbox(deleted, action = "SOFT_DELETE", actorSource = TransactionSource.MANUAL.name, now = now)
            }
            db.accountDao().update(
                account.copy(
                    openingBalancePaisa = 0L,
                    openingBalanceAsOfEpochMs = effectiveAsOf,
                    openingTransactionId = null,
                    updatedAtEpochMs = now,
                    revision = account.revision + 1L,
                ),
            )
            return@withTransaction
        }

        val postings = PostingEngine.forOpeningBalance(
            accountLedgerId = account.ledgerAccountId,
            bookClass = bookClass,
            openingAmountPaisa = newOpeningPaisa,
            system = system,
            currencyCode = account.currencyCode,
        )

        if (existingOpening != null) {
            val draft = existingOpening.copy(
                ledgerState = LedgerState.DRAFT.name,
                amountPaisa = kotlin.math.abs(newOpeningPaisa),
                occurredAtEpochMs = effectiveAsOf,
                note = existingOpening.note ?: "Starting balance for ${account.name}",
                updatedAtEpochMs = now,
                revision = existingOpening.revision + 1L,
            )
            db.transactionDao().updateTransaction(draft)
            db.transactionDao().deletePostingsForTransaction(existingOpening.id)
            db.transactionDao().insertPostings(
                postings.map { line ->
                    PostingEntity(
                        transactionId = existingOpening.id,
                        lineOrdinal = line.lineOrdinal,
                        ledgerAccountId = line.ledgerAccountId,
                        signedPaisa = line.signedPaisa,
                        currencyCode = line.currencyCode,
                        component = line.component.name,
                        categoryId = line.categoryId,
                        occurredAtEpochMs = effectiveAsOf,
                    )
                },
            )
            val reposted = draft.copy(ledgerState = LedgerState.POSTED.name)
            db.transactionDao().updateTransaction(reposted)
            recordRevisionAndOutbox(reposted, action = "UPDATE_FULL", actorSource = TransactionSource.MANUAL.name, now = now)
            db.accountDao().update(
                account.copy(
                    openingBalancePaisa = newOpeningPaisa,
                    openingBalanceAsOfEpochMs = effectiveAsOf,
                    updatedAtEpochMs = now,
                    revision = account.revision + 1L,
                ),
            )
        } else {
            val newTxnId = persistPostedJournal(
                type = null,
                entryKind = EntryKind.OPENING,
                accountId = account.id,
                counterAccountId = null,
                amountPaisa = kotlin.math.abs(newOpeningPaisa),
                feePaisa = 0L,
                feeTreatment = FeeTreatment.NONE,
                currencyCode = account.currencyCode,
                categoryId = null,
                personId = null,
                personName = null,
                merchant = null,
                note = "Starting balance for ${account.name}",
                needsNote = false,
                source = TransactionSource.MANUAL,
                rawMessageId = null,
                externalRefScope = null,
                externalRefId = null,
                occurredAtEpochMs = effectiveAsOf,
                commandId = idGenerator.nextId(),
                isSandbox = false,
                postings = postings,
                now = now,
            )
            db.accountDao().update(
                account.copy(
                    openingBalancePaisa = newOpeningPaisa,
                    openingBalanceAsOfEpochMs = effectiveAsOf,
                    openingTransactionId = newTxnId,
                    updatedAtEpochMs = now,
                    revision = account.revision + 1L,
                ),
            )
        }
    }

    suspend fun updatePerson(
        personId: String,
        displayName: String,
        phone: String? = null,
        notes: String? = null,
    ) = db.withTransaction {
        val cleaned = displayName.trim()
        require(cleaned.isNotEmpty()) { "Name cannot be empty" }
        val person = requireNotNull(db.personDao().findById(personId)) { "Person not found" }
        val now = clock.nowEpochMs()
        db.personDao().update(
            person.copy(
                displayName = cleaned,
                normalizedPhone = phone?.trim()?.takeIf { it.isNotEmpty() },
                notes = notes?.trim()?.takeIf { it.isNotEmpty() },
                updatedAtEpochMs = now,
                revision = person.revision + 1L,
            ),
        )
        db.ledgerAccountDao().findById(person.receivableLedgerAccountId)?.let { la ->
            db.ledgerAccountDao().update(la.copy(name = "$cleaned (Receivable)", updatedAtEpochMs = now, revision = la.revision + 1L))
        }
        db.ledgerAccountDao().findById(person.payableLedgerAccountId)?.let { la ->
            db.ledgerAccountDao().update(la.copy(name = "$cleaned (Payable)", updatedAtEpochMs = now, revision = la.revision + 1L))
        }
    }

    suspend fun addPersonNote(
        personId: String,
        body: String,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        transactionId: String? = null,
    ): String = db.withTransaction {
        val cleaned = body.trim()
        require(cleaned.isNotEmpty()) { "Note cannot be empty" }
        requireNotNull(db.personDao().findById(personId)) { "Person not found" }
        val now = clock.nowEpochMs()
        val id = idGenerator.nextId()
        db.personNoteDao().insert(
            PersonNoteEntity(
                id = id,
                personId = personId,
                body = cleaned,
                occurredAtEpochMs = occurredAtEpochMs,
                transactionId = transactionId,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
                originDeviceId = deviceId,
            ),
        )
        id
    }

    suspend fun deletePersonNote(noteId: String) = db.withTransaction {
        val existing = db.personNoteDao().findById(noteId) ?: return@withTransaction
        val now = clock.nowEpochMs()
        db.personNoteDao().update(
            existing.copy(deletedAtEpochMs = now, updatedAtEpochMs = now, revision = existing.revision + 1L),
        )
    }

    suspend fun setAccountArchived(accountId: String, archived: Boolean) = db.withTransaction {
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val now = clock.nowEpochMs()
        db.accountDao().update(
            account.copy(isArchived = archived, updatedAtEpochMs = now, revision = account.revision + 1L),
        )
    }

    suspend fun getOrCreatePerson(displayName: String, phone: String? = null): String = db.withTransaction {
        val cleaned = displayName.trim()
        require(cleaned.isNotEmpty()) { "Person name cannot be empty" }
        val existing = db.personDao().findByNameIgnoreCase(cleaned)
        if (existing != null) return@withTransaction existing.id

        val now = clock.nowEpochMs()
        val personId = idGenerator.nextId()
        val recLedgerId = idGenerator.nextId()
        val payLedgerId = idGenerator.nextId()

        db.ledgerAccountDao().insert(
            LedgerAccountEntity(
                id = recLedgerId,
                name = "$cleaned (Receivable)",
                bookClass = BookClass.ASSET.name,
                currencyCode = Money.DEFAULT_CURRENCY,
                personId = personId,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
                originDeviceId = deviceId,
            ),
        )
        db.ledgerAccountDao().insert(
            LedgerAccountEntity(
                id = payLedgerId,
                name = "$cleaned (Payable)",
                bookClass = BookClass.LIABILITY.name,
                currencyCode = Money.DEFAULT_CURRENCY,
                personId = personId,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
                originDeviceId = deviceId,
            ),
        )
        db.personDao().insert(
            PersonEntity(
                id = personId,
                displayName = cleaned,
                normalizedPhone = phone?.trim()?.takeIf { it.isNotEmpty() },
                receivableLedgerAccountId = recLedgerId,
                payableLedgerAccountId = payLedgerId,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
                originDeviceId = deviceId,
            ),
        )
        personId
    }

    suspend fun recordOutflow(
        accountId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        categoryId: String? = null,
        personId: String? = null,
        merchant: String? = null,
        note: String? = null,
        needsNote: Boolean = false,
        source: TransactionSource = TransactionSource.MANUAL,
        rawMessageId: String? = null,
        externalRefScope: String? = null,
        externalRefId: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
        isSandbox: Boolean = false,
    ): String = db.withTransaction {
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }
        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val person = personId?.let { db.personDao().findById(it) }

        val postings = PostingEngine.forOutflow(
            sourceAccountLedgerId = account.ledgerAccountId,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            categoryId = categoryId,
            system = system,
            currencyCode = account.currencyCode,
        )

        persistPostedJournal(
            type = TransactionType.OUTFLOW,
            entryKind = EntryKind.BUSINESS,
            accountId = account.id,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
            currencyCode = account.currencyCode,
            categoryId = categoryId,
            personId = person?.id,
            personName = person?.displayName,
            merchant = merchant?.trim()?.takeIf { it.isNotEmpty() },
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            needsNote = needsNote,
            source = source,
            rawMessageId = rawMessageId,
            externalRefScope = externalRefScope,
            externalRefId = externalRefId,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = isSandbox,
            postings = postings,
            now = now,
        )
    }

    suspend fun recordInflow(
        accountId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        feeTreatment: FeeTreatment = if (feePaisa > 0L) FeeTreatment.WITHHELD_FROM_DESTINATION else FeeTreatment.NONE,
        categoryId: String? = null,
        personId: String? = null,
        merchant: String? = null,
        note: String? = null,
        needsNote: Boolean = false,
        source: TransactionSource = TransactionSource.MANUAL,
        rawMessageId: String? = null,
        externalRefScope: String? = null,
        externalRefId: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
        isSandbox: Boolean = false,
    ): String = db.withTransaction {
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }
        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val person = personId?.let { db.personDao().findById(it) }

        val postings = PostingEngine.forInflow(
            destAccountLedgerId = account.ledgerAccountId,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = feeTreatment,
            categoryId = categoryId,
            system = system,
            currencyCode = account.currencyCode,
        )

        persistPostedJournal(
            type = TransactionType.INFLOW,
            entryKind = EntryKind.BUSINESS,
            accountId = account.id,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = feeTreatment,
            currencyCode = account.currencyCode,
            categoryId = categoryId,
            personId = person?.id,
            personName = person?.displayName,
            merchant = merchant?.trim()?.takeIf { it.isNotEmpty() },
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            needsNote = needsNote,
            source = source,
            rawMessageId = rawMessageId,
            externalRefScope = externalRefScope,
            externalRefId = externalRefId,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = isSandbox,
            postings = postings,
            now = now,
        )
    }

    suspend fun recordTransfer(
        fromAccountId: String,
        toAccountId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        feeTreatment: FeeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
        note: String? = null,
        needsNote: Boolean = false,
        source: TransactionSource = TransactionSource.MANUAL,
        rawMessageId: String? = null,
        externalRefScope: String? = null,
        externalRefId: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
        isSandbox: Boolean = false,
    ): String = db.withTransaction {
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }
        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val fromAccount = requireNotNull(db.accountDao().findById(fromAccountId)) { "Source account not found: $fromAccountId" }
        val toAccount = requireNotNull(db.accountDao().findById(toAccountId)) { "Destination account not found: $toAccountId" }
        require(fromAccount.currencyCode == toAccount.currencyCode) { "Cross-currency transfer not supported in Phase 1" }

        val postings = PostingEngine.forTransfer(
            sourceAccountLedgerId = fromAccount.ledgerAccountId,
            destAccountLedgerId = toAccount.ledgerAccountId,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = feeTreatment,
            system = system,
            currencyCode = fromAccount.currencyCode,
        )

        persistPostedJournal(
            type = TransactionType.TRANSFER,
            entryKind = EntryKind.BUSINESS,
            accountId = fromAccount.id,
            counterAccountId = toAccount.id,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = feeTreatment,
            currencyCode = fromAccount.currencyCode,
            categoryId = null,
            personId = null,
            personName = null,
            merchant = null,
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            needsNote = needsNote,
            source = source,
            rawMessageId = rawMessageId,
            externalRefScope = externalRefScope,
            externalRefId = externalRefId,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = isSandbox,
            postings = postings,
            now = now,
        )
    }

    suspend fun recordIou(
        accountId: String,
        personId: String,
        amountPaisa: Long,
        theyOweMe: Boolean,
        feePaisa: Long = 0L,
        note: String? = null,
        source: TransactionSource = TransactionSource.MANUAL,
        rawMessageId: String? = null,
        externalRefScope: String? = null,
        externalRefId: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }
        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val person = requireNotNull(db.personDao().findById(personId)) { "Person not found: $personId" }

        val postings = if (theyOweMe) {
            PostingEngine.forIouGiven(
                sourceAccountLedgerId = account.ledgerAccountId,
                personReceivableLedgerId = person.receivableLedgerAccountId,
                amountPaisa = amountPaisa,
                feePaisa = feePaisa,
                system = system,
                currencyCode = account.currencyCode,
            )
        } else {
            require(feePaisa == 0L) { "Borrowed IOU cannot carry an outgoing fee" }
            PostingEngine.forIouReceived(
                destAccountLedgerId = account.ledgerAccountId,
                personPayableLedgerId = person.payableLedgerAccountId,
                amountPaisa = amountPaisa,
                currencyCode = account.currencyCode,
            )
        }

        persistPostedJournal(
            type = if (theyOweMe) TransactionType.IOU_GIVEN else TransactionType.IOU_RECEIVED,
            entryKind = EntryKind.BUSINESS,
            accountId = account.id,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = if (theyOweMe) feePaisa else 0L,
            feeTreatment = if (theyOweMe && feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
            currencyCode = account.currencyCode,
            categoryId = null,
            personId = person.id,
            personName = person.displayName,
            merchant = null,
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            needsNote = false,
            source = source,
            rawMessageId = rawMessageId,
            externalRefScope = externalRefScope,
            externalRefId = externalRefId,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = false,
            postings = postings,
            now = now,
        )
    }

    suspend fun recordIouSettlement(
        accountId: String,
        personId: String,
        amountPaisa: Long,
        receivingRepayment: Boolean,
        feePaisa: Long = 0L,
        note: String? = null,
        source: TransactionSource = TransactionSource.MANUAL,
        rawMessageId: String? = null,
        externalRefScope: String? = null,
        externalRefId: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
        require(amountPaisa > 0L) { "Settlement amount must be positive: $amountPaisa" }
        require(feePaisa >= 0L) { "Fee must be non-negative: $feePaisa" }
        if (receivingRepayment) {
            require(feePaisa == 0L) { "Incoming IOU repayment cannot carry an outgoing fee" }
        }
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }

        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val person = requireNotNull(db.personDao().findById(personId)) { "Person not found: $personId" }

        val originType = if (receivingRepayment) TransactionType.IOU_GIVEN.name else TransactionType.IOU_RECEIVED.name
        val origins = db.transactionDao().findOpenIousForPerson(person.id, originType)
        val allocations = mutableListOf<Pair<String, Long>>()
        var remaining = amountPaisa
        for (origin in origins) {
            if (remaining <= 0L) break
            val alreadySettled = db.transactionDao().getAllocatedIouPrincipalPaisa(origin.id)
            val openPrincipal = origin.amountPaisa - alreadySettled
            if (openPrincipal > 0L) {
                val allocate = minOf(remaining, openPrincipal)
                allocations += origin.id to allocate
                remaining -= allocate
            }
        }
        require(remaining == 0L) {
            "Settlement amount ($amountPaisa paisa) exceeds open IOU principal for ${person.displayName}"
        }

        val personLedgerId = if (receivingRepayment) person.receivableLedgerAccountId else person.payableLedgerAccountId
        val postings = PostingEngine.forIouSettlement(
            accountLedgerId = account.ledgerAccountId,
            personLedgerId = personLedgerId,
            amountPaisa = amountPaisa,
            receivingRepayment = receivingRepayment,
            feePaisa = feePaisa,
            system = system,
            currencyCode = account.currencyCode,
        )

        val settlementId = persistPostedJournal(
            type = TransactionType.IOU_SETTLEMENT,
            entryKind = EntryKind.BUSINESS,
            accountId = account.id,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = if (!receivingRepayment && feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
            currencyCode = account.currencyCode,
            categoryId = null,
            personId = person.id,
            personName = person.displayName,
            merchant = null,
            note = note?.trim()?.takeIf { it.isNotEmpty() } ?: "Settlement with ${person.displayName}",
            needsNote = false,
            source = source,
            rawMessageId = rawMessageId,
            externalRefScope = externalRefScope,
            externalRefId = externalRefId,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = false,
            postings = postings,
            allocations = allocations,
            now = now,
        )
        settlementId
    }

    /**
     * Records a lend/borrow entry with optional installment plan AND optional non-cash funding
     * (e.g., "They paid my groceries/bill -> I owe them", which logs the expense without touching any wallet).
     */
    suspend fun recordIouWithPlan(
        accountId: String?,
        personId: String,
        amountPaisa: Long,
        theyOweMe: Boolean,
        nonCashExpense: Boolean = false,
        categoryId: String? = null,
        feePaisa: Long = 0L,
        note: String? = null,
        installmentCount: Int? = null,
        intervalUnit: RecurrenceUnit = RecurrenceUnit.MONTH,
        intervalCount: Int = 1,
        firstDueEpochDay: Long? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }
        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val person = requireNotNull(db.personDao().findById(personId)) { "Person not found: $personId" }

        val resolvedAccountId: String?
        val currencyCode: String
        val postings: List<PostingLine>
        val effectiveFee: Long
        val effectiveCategory: String?

        if (nonCashExpense && !theyOweMe) {
            // Someone paid my bill/expense directly -> Dr Expense / Cr Person Payable (no wallet touched)
            resolvedAccountId = null
            currencyCode = Money.DEFAULT_CURRENCY
            effectiveFee = 0L
            effectiveCategory = categoryId
            postings = PostingEngine.forExpenseFundedByPerson(
                personPayableLedgerId = person.payableLedgerAccountId,
                amountPaisa = amountPaisa,
                categoryId = categoryId,
                system = system,
                currencyCode = currencyCode,
            )
        } else {
            val acctId = requireNotNull(accountId) { "Choose an account" }
            val account = requireNotNull(db.accountDao().findById(acctId)) { "Account not found: $acctId" }
            resolvedAccountId = account.id
            currencyCode = account.currencyCode
            effectiveCategory = null
            if (theyOweMe) {
                effectiveFee = feePaisa
                postings = PostingEngine.forIouGiven(
                    sourceAccountLedgerId = account.ledgerAccountId,
                    personReceivableLedgerId = person.receivableLedgerAccountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    system = system,
                    currencyCode = currencyCode,
                )
            } else {
                require(feePaisa == 0L) { "Borrowed entry cannot carry an outgoing fee" }
                effectiveFee = 0L
                postings = PostingEngine.forIouReceived(
                    destAccountLedgerId = account.ledgerAccountId,
                    personPayableLedgerId = person.payableLedgerAccountId,
                    amountPaisa = amountPaisa,
                    currencyCode = currencyCode,
                )
            }
        }

        val originId = persistPostedJournal(
            type = if (theyOweMe) TransactionType.IOU_GIVEN else TransactionType.IOU_RECEIVED,
            entryKind = EntryKind.BUSINESS,
            accountId = resolvedAccountId,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = effectiveFee,
            feeTreatment = if (effectiveFee > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
            currencyCode = currencyCode,
            categoryId = effectiveCategory,
            personId = person.id,
            personName = person.displayName,
            merchant = null,
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            needsNote = false,
            source = TransactionSource.MANUAL,
            rawMessageId = null,
            externalRefScope = null,
            externalRefId = null,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = false,
            postings = postings,
            now = now,
        )

        if (installmentCount != null && installmentCount >= 2) {
            val startDue = firstDueEpochDay?.let { LocalDate.ofEpochDay(it) }
                ?: KarachiCalendar.localDate(occurredAtEpochMs).plusMonths(1)
            val planned = InstallmentScheduleCalculator.generateRegularSchedule(
                totalPrincipalPaisa = amountPaisa,
                installmentCount = installmentCount,
                firstDueDate = startDue,
                intervalUnit = intervalUnit,
                intervalCount = intervalCount,
                anchorDayOfMonth = startDue.dayOfMonth,
            )
            db.iouPlanDao().upsertPlan(
                IouPlanEntity(
                    originTransactionId = originId,
                    scheduleKind = IouScheduleKind.REGULAR.name,
                    firstDueEpochDay = startDue.toEpochDay(),
                    intervalUnit = intervalUnit.name,
                    intervalCount = intervalCount,
                    anchorDayOfMonth = startDue.dayOfMonth,
                    notes = note?.trim()?.takeIf { it.isNotEmpty() },
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now,
                    originDeviceId = deviceId,
                ),
            )
            db.iouPlanDao().deleteInstallmentsForOrigin(originId)
            db.iouPlanDao().insertInstallments(
                planned.map {
                    IouInstallmentEntity(
                        originTransactionId = originId,
                        installmentNo = it.installmentNo,
                        dueEpochDay = it.dueEpochDay,
                        principalPaisa = it.principalPaisa,
                        notes = it.notes,
                    )
                },
            )
        }
        originId
    }

    /**
     * Flexible IOU repayment supporting:
     * - Targeting a specific open IOU / installment plan (strictly capped at its remaining principal) OR oldest-due-first
     * - Receiving/paying via ANY account OR offsetting a receivable with an expense/bill they paid for you
     */
    suspend fun recordIouSettlementTargeted(
        accountId: String?,
        personId: String,
        amountPaisa: Long,
        receivingRepayment: Boolean,
        targetOriginTransactionId: String? = null,
        offsetWithExpense: Boolean = false,
        categoryId: String? = null,
        feePaisa: Long = 0L,
        note: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
        require(amountPaisa > 0L) { "Payment amount must be positive" }
        require(feePaisa >= 0L) { "Fee cannot be negative" }
        if (receivingRepayment) {
            require(feePaisa == 0L) { "Incoming repayment cannot carry an outgoing fee" }
        }
        if (offsetWithExpense) {
            require(receivingRepayment) { "Expense offset applies when they pay a bill/expense for you" }
            require(feePaisa == 0L) { "Non-cash offset cannot carry a fee" }
        }
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }

        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val person = requireNotNull(db.personDao().findById(personId)) { "Person not found: $personId" }
        val originType = if (receivingRepayment) TransactionType.IOU_GIVEN.name else TransactionType.IOU_RECEIVED.name

        val allocations = mutableListOf<Pair<String, Long>>()
        if (targetOriginTransactionId != null) {
            val origin = requireNotNull(db.transactionDao().findById(targetOriginTransactionId)) {
                "Selected entry not found"
            }
            require(origin.deletedAtEpochMs == null && origin.ledgerState == LedgerState.POSTED.name) {
                "Selected entry is no longer active"
            }
            require(origin.personId == person.id && origin.type == originType) {
                "Selected entry does not match this person and direction"
            }
            val alreadySettled = db.transactionDao().getAllocatedIouPrincipalPaisa(origin.id)
            val openPrincipal = origin.amountPaisa - alreadySettled
            require(amountPaisa <= openPrincipal) {
                "Payment exceeds remaining balance on this entry"
            }
            allocations += origin.id to amountPaisa
        } else {
            val origins = db.transactionDao().findOpenIousForPerson(person.id, originType)
            var remaining = amountPaisa
            for (origin in origins) {
                if (remaining <= 0L) break
                val alreadySettled = db.transactionDao().getAllocatedIouPrincipalPaisa(origin.id)
                val openPrincipal = origin.amountPaisa - alreadySettled
                if (openPrincipal > 0L) {
                    val allocate = minOf(remaining, openPrincipal)
                    allocations += origin.id to allocate
                    remaining -= allocate
                }
            }
            require(remaining == 0L) {
                "Payment amount exceeds open balance with ${person.displayName}"
            }
        }

        val resolvedAccountId: String?
        val currencyCode: String
        val postings: List<PostingLine>
        val effectiveCategory: String?

        if (offsetWithExpense) {
            resolvedAccountId = null
            currencyCode = Money.DEFAULT_CURRENCY
            effectiveCategory = categoryId
            postings = PostingEngine.forReceivableSettledByExpense(
                personReceivableLedgerId = person.receivableLedgerAccountId,
                amountPaisa = amountPaisa,
                categoryId = categoryId,
                system = system,
                currencyCode = currencyCode,
            )
        } else {
            val acctId = requireNotNull(accountId) { "Choose an account" }
            val account = requireNotNull(db.accountDao().findById(acctId)) { "Account not found: $acctId" }
            resolvedAccountId = account.id
            currencyCode = account.currencyCode
            effectiveCategory = null
            val personLedgerId = if (receivingRepayment) person.receivableLedgerAccountId else person.payableLedgerAccountId
            postings = PostingEngine.forIouSettlement(
                accountLedgerId = account.ledgerAccountId,
                personLedgerId = personLedgerId,
                amountPaisa = amountPaisa,
                receivingRepayment = receivingRepayment,
                feePaisa = feePaisa,
                system = system,
                currencyCode = currencyCode,
            )
        }

        persistPostedJournal(
            type = TransactionType.IOU_SETTLEMENT,
            entryKind = EntryKind.BUSINESS,
            accountId = resolvedAccountId,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = if (!receivingRepayment && feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
            currencyCode = currencyCode,
            categoryId = effectiveCategory,
            personId = person.id,
            personName = person.displayName,
            merchant = null,
            note = note?.trim()?.takeIf { it.isNotEmpty() } ?: "Payment with ${person.displayName}",
            needsNote = false,
            source = TransactionSource.MANUAL,
            rawMessageId = null,
            externalRefScope = null,
            externalRefId = null,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = false,
            postings = postings,
            allocations = allocations,
            now = now,
        )
    }

    /**
     * Explicit single-journal opposing debt offset ("Cancel each other out").
     * Reduces both receivable and payable with [personId] by [amountPaisa] without touching any wallet.
     */
    suspend fun offsetOpposingIous(
        personId: String,
        amountPaisa: Long,
        note: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
        require(amountPaisa > 0L) { "Offset amount must be positive" }
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }
        val now = clock.nowEpochMs()
        val person = requireNotNull(db.personDao().findById(personId)) { "Person not found: $personId" }

        val allocations = mutableListOf<Pair<String, Long>>()
        for (originType in listOf(TransactionType.IOU_GIVEN.name, TransactionType.IOU_RECEIVED.name)) {
            val origins = db.transactionDao().findOpenIousForPerson(person.id, originType)
            var remaining = amountPaisa
            for (origin in origins) {
                if (remaining <= 0L) break
                val settled = db.transactionDao().getAllocatedIouPrincipalPaisa(origin.id)
                val open = origin.amountPaisa - settled
                if (open > 0L) {
                    val alloc = minOf(remaining, open)
                    allocations += origin.id to alloc
                    remaining -= alloc
                }
            }
            require(remaining == 0L) {
                "Offset amount exceeds available opposing balances with ${person.displayName}"
            }
        }

        val postings = PostingEngine.forOpposingIouOffset(
            personPayableLedgerId = person.payableLedgerAccountId,
            personReceivableLedgerId = person.receivableLedgerAccountId,
            amountPaisa = amountPaisa,
            currencyCode = Money.DEFAULT_CURRENCY,
        )

        persistPostedJournal(
            type = TransactionType.IOU_SETTLEMENT,
            entryKind = EntryKind.BUSINESS,
            accountId = null,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = 0L,
            feeTreatment = FeeTreatment.NONE,
            currencyCode = Money.DEFAULT_CURRENCY,
            categoryId = null,
            personId = person.id,
            personName = person.displayName,
            merchant = null,
            note = note?.trim()?.takeIf { it.isNotEmpty() } ?: "Balanced out with ${person.displayName}",
            needsNote = false,
            source = TransactionSource.MANUAL,
            rawMessageId = null,
            externalRefScope = null,
            externalRefId = null,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = false,
            postings = postings,
            allocations = allocations,
            now = now,
        )
    }

    /**
     * Atomically updates note and/or category on a posted transaction.
     * When category changes, transitions POSTED -> DRAFT -> updates principal posting category -> POSTED
     * inside one transaction so Insights charts and Ledger stay 100% in sync.
     */
    suspend fun updateTransactionNote(
        transactionId: String,
        note: String?,
        categoryId: String? = null,
        updateCategory: Boolean = categoryId != null,
        clearNeedsNote: Boolean = true,
    ) = db.withTransaction {
        val existing = requireNotNull(db.transactionDao().findById(transactionId)) {
            "Transaction not found: $transactionId"
        }
        val now = clock.nowEpochMs()
        val resolvedCategoryId = if (updateCategory) categoryId else existing.categoryId
        val categoryChanged = resolvedCategoryId != existing.categoryId

        val updated = existing.copy(
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            categoryId = resolvedCategoryId,
            needsNote = if (clearNeedsNote) false else existing.needsNote,
            updatedAtEpochMs = now,
            revision = existing.revision + 1L,
        )

        if (categoryChanged) {
            // Briefly transition to DRAFT inside the same atomic transaction so SQLite immutability trigger allows updating posting category
            db.transactionDao().updateTransaction(updated.copy(ledgerState = LedgerState.DRAFT.name))
            db.transactionDao().updatePrincipalPostingCategory(transactionId, resolvedCategoryId)
            db.transactionDao().updateTransaction(updated.copy(ledgerState = LedgerState.POSTED.name))
        } else {
            db.transactionDao().updateTransaction(updated)
        }
        recordRevisionAndOutbox(updated, action = "UPDATE_NOTE", actorSource = TransactionSource.MANUAL.name, now = now)
    }

    /**
     * Atomically edits an existing transaction's financial & metadata fields through
     * POSTED -> DRAFT -> regenerate postings/allocations -> POSTED, preserving double-entry
     * invariants, SMS metadata, and IOU/installment/bill safety rules.
     */
    suspend fun editTransaction(
        transactionId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        accountId: String? = null,
        counterAccountId: String? = null,
        categoryId: String? = null,
        note: String? = null,
        occurredAtEpochMs: Long? = null,
    ) = db.withTransaction {
        val existing = requireNotNull(db.transactionDao().findById(transactionId)) {
            "Entry not found"
        }
        require(existing.deletedAtEpochMs == null) { "Cannot edit a deleted entry" }

        val now = clock.nowEpochMs()
        val newOccurredAt = occurredAtEpochMs ?: existing.occurredAtEpochMs
        val newNote = note?.trim()?.takeIf { it.isNotEmpty() }

        // 1. Bill-linked rows allow note/date edits only; financial changes go through Bill sheet
        val billLink = db.billDao().findLinkByTransactionId(existing.id)
        if (billLink != null) {
            require(
                amountPaisa == existing.amountPaisa &&
                    feePaisa == existing.feePaisa &&
                    (accountId == null || accountId == existing.accountId),
            ) {
                "Edit bill amounts or contributions from the Bills tab"
            }
            if (newOccurredAt == existing.occurredAtEpochMs && (categoryId == null || categoryId == existing.categoryId)) {
                updateTransactionNote(existing.id, newNote, existing.categoryId, updateCategory = false, clearNeedsNote = true)
                return@withTransaction
            }
            val currentPostings = db.transactionDao().findPostingsForTransaction(existing.id)
            val draft = existing.copy(
                ledgerState = LedgerState.DRAFT.name,
                note = newNote,
                needsNote = false,
                occurredAtEpochMs = newOccurredAt,
                updatedAtEpochMs = now,
                revision = existing.revision + 1L,
            )
            db.transactionDao().updateTransaction(draft)
            db.transactionDao().deletePostingsForTransaction(existing.id)
            db.transactionDao().insertPostings(currentPostings.map { it.copy(occurredAtEpochMs = newOccurredAt) })
            val reposted = draft.copy(ledgerState = LedgerState.POSTED.name)
            db.transactionDao().updateTransaction(reposted)
            recordRevisionAndOutbox(reposted, action = "UPDATE_FULL", actorSource = TransactionSource.MANUAL.name, now = now)
            return@withTransaction
        }

        // 2. Opening balance routes through editOpeningBalance (accounting for BookClass.LIABILITY sign!)
        if (existing.entryKind == EntryKind.OPENING.name) {
            val acctId = requireNotNull(existing.accountId) { "Account missing on starting balance" }
            val existingPostings = db.transactionDao().findPostingsForTransaction(existing.id)
            val acct = requireNotNull(db.accountDao().findById(acctId))
            val ledgerAcct = requireNotNull(db.ledgerAccountDao().findById(acct.ledgerAccountId))
            val currentSigned = existingPostings.firstOrNull { it.ledgerAccountId == acct.ledgerAccountId }?.signedPaisa ?: 0L
            val currentOpening = if (ledgerAcct.bookClass == BookClass.LIABILITY.name) -currentSigned else currentSigned
            val sign = if (currentOpening < 0L) -1L else 1L
            editOpeningBalance(acctId, sign * kotlin.math.abs(amountPaisa), newOccurredAt)
            if (newNote != existing.note) {
                db.accountDao().findById(acctId)?.openingTransactionId?.let { openingId ->
                    updateTransactionNote(openingId, newNote, null, updateCategory = false, clearNeedsNote = true)
                }
            }
            return@withTransaction
        }

        // 3. Balance adjustment preserves sign direction unless note/date only
        if (existing.entryKind == EntryKind.ADJUSTMENT.name) {
            require(amountPaisa > 0L) { "Adjustment amount must be positive" }
            val acctId = requireNotNull(existing.accountId)
            val acct = requireNotNull(db.accountDao().findById(acctId))
            val existingPostings = db.transactionDao().findPostingsForTransaction(existing.id)
            val currentSigned = existingPostings.firstOrNull { it.ledgerAccountId == acct.ledgerAccountId }?.signedPaisa ?: 1L
            val signedDelta = if (currentSigned < 0L) -amountPaisa else amountPaisa
            val system = ensureSystemLedgerIds(now)
            val newPostings = PostingEngine.forBalanceAdjustment(
                accountLedgerId = acct.ledgerAccountId,
                signedAccountDeltaPaisa = signedDelta,
                system = system,
                currencyCode = existing.currencyCode,
            )
            val draft = existing.copy(
                ledgerState = LedgerState.DRAFT.name,
                amountPaisa = amountPaisa,
                note = newNote,
                needsNote = false,
                occurredAtEpochMs = newOccurredAt,
                updatedAtEpochMs = now,
                revision = existing.revision + 1L,
            )
            db.transactionDao().updateTransaction(draft)
            db.transactionDao().deletePostingsForTransaction(existing.id)
            insertPostingEntities(existing.id, newPostings, newOccurredAt)
            val reposted = draft.copy(ledgerState = LedgerState.POSTED.name)
            db.transactionDao().updateTransaction(reposted)
            recordRevisionAndOutbox(reposted, action = "UPDATE_FULL", actorSource = TransactionSource.MANUAL.name, now = now)
            return@withTransaction
        }

        // 4. Business transactions
        require(amountPaisa > 0L) { "Amount must be greater than zero" }
        require(feePaisa >= 0L) { "Fee cannot be negative" }
        val txnType = requireNotNull(existing.type?.let { TransactionType.valueOf(it) }) {
            "Unsupported entry type"
        }
        val system = ensureSystemLedgerIds(now)
        val resolvedAccountId = accountId ?: existing.accountId
        val resolvedCounterId = counterAccountId ?: existing.counterAccountId
        val resolvedCategoryId = categoryId ?: existing.categoryId

        val newFeeTreatment: FeeTreatment
        val newPostings: List<PostingLine>
        var newAllocations: List<Pair<String, Long>>? = null

        when (txnType) {
            TransactionType.OUTFLOW -> {
                val acct = requireNotNull(resolvedAccountId?.let { db.accountDao().findById(it) }) { "Select an account" }
                newFeeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE
                newPostings = PostingEngine.forOutflow(
                    sourceAccountLedgerId = acct.ledgerAccountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    categoryId = resolvedCategoryId,
                    system = system,
                    currencyCode = acct.currencyCode,
                )
            }
            TransactionType.INFLOW -> {
                val acct = requireNotNull(resolvedAccountId?.let { db.accountDao().findById(it) }) { "Select an account" }
                newFeeTreatment = if (feePaisa > 0L) {
                    val prev = runCatching { FeeTreatment.valueOf(existing.feeTreatment) }.getOrDefault(FeeTreatment.WITHHELD_FROM_DESTINATION)
                    if (prev == FeeTreatment.NONE) FeeTreatment.WITHHELD_FROM_DESTINATION else prev
                } else {
                    FeeTreatment.NONE
                }
                if (newFeeTreatment == FeeTreatment.WITHHELD_FROM_DESTINATION) {
                    require(feePaisa < amountPaisa) { "Fee must be smaller than the amount received" }
                }
                newPostings = PostingEngine.forInflow(
                    destAccountLedgerId = acct.ledgerAccountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    feeTreatment = newFeeTreatment,
                    categoryId = resolvedCategoryId,
                    system = system,
                    currencyCode = acct.currencyCode,
                )
            }
            TransactionType.TRANSFER -> {
                val fromAcct = requireNotNull(resolvedAccountId?.let { db.accountDao().findById(it) }) { "Select source account" }
                val toAcct = requireNotNull(resolvedCounterId?.let { db.accountDao().findById(it) }) { "Select destination account" }
                require(fromAcct.id != toAcct.id) { "Choose two different accounts" }
                require(fromAcct.currencyCode == toAcct.currencyCode) { "Transfer accounts must use the same currency" }
                newFeeTreatment = if (feePaisa > 0L) {
                    val prev = runCatching { FeeTreatment.valueOf(existing.feeTreatment) }.getOrDefault(FeeTreatment.ADDED_TO_SOURCE)
                    if (prev == FeeTreatment.NONE) FeeTreatment.ADDED_TO_SOURCE else prev
                } else {
                    FeeTreatment.NONE
                }
                if (newFeeTreatment == FeeTreatment.WITHHELD_FROM_DESTINATION) {
                    require(feePaisa < amountPaisa) { "Fee must be smaller than the transfer amount" }
                }
                newPostings = PostingEngine.forTransfer(
                    sourceAccountLedgerId = fromAcct.ledgerAccountId,
                    destAccountLedgerId = toAcct.ledgerAccountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    feeTreatment = newFeeTreatment,
                    system = system,
                    currencyCode = fromAcct.currencyCode,
                )
            }
            TransactionType.IOU_GIVEN, TransactionType.IOU_RECEIVED -> {
                val alreadySettled = db.transactionDao().getAllocatedIouPrincipalPaisa(existing.id)
                require(amountPaisa >= alreadySettled) {
                    "Amount cannot be lower than what has already been paid back"
                }
                val person = requireNotNull(existing.personId?.let { db.personDao().findById(it) }) { "Person not found" }
                if (existing.accountId == null && txnType == TransactionType.IOU_RECEIVED) {
                    require(feePaisa == 0L) { "Non-cash entry cannot carry a fee" }
                    newFeeTreatment = FeeTreatment.NONE
                    newPostings = PostingEngine.forExpenseFundedByPerson(
                        personPayableLedgerId = person.payableLedgerAccountId,
                        amountPaisa = amountPaisa,
                        categoryId = resolvedCategoryId,
                        system = system,
                        currencyCode = existing.currencyCode,
                    )
                } else {
                    val acct = requireNotNull(resolvedAccountId?.let { db.accountDao().findById(it) }) { "Select an account" }
                    if (txnType == TransactionType.IOU_GIVEN) {
                        newFeeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE
                        newPostings = PostingEngine.forIouGiven(
                            sourceAccountLedgerId = acct.ledgerAccountId,
                            personReceivableLedgerId = person.receivableLedgerAccountId,
                            amountPaisa = amountPaisa,
                            feePaisa = feePaisa,
                            system = system,
                            currencyCode = acct.currencyCode,
                        )
                    } else {
                        require(feePaisa == 0L) { "Borrowed entry cannot carry an outgoing fee" }
                        newFeeTreatment = FeeTreatment.NONE
                        newPostings = PostingEngine.forIouReceived(
                            destAccountLedgerId = acct.ledgerAccountId,
                            personPayableLedgerId = person.payableLedgerAccountId,
                            amountPaisa = amountPaisa,
                            currencyCode = acct.currencyCode,
                        )
                    }
                }
                // Keep regular installment plan schedule in sync if principal changed
                if (amountPaisa != existing.amountPaisa) {
                    val plan = db.iouPlanDao().findPlanByOrigin(existing.id)
                    if (plan != null) {
                        val existingInst = db.iouPlanDao().findInstallmentsForOrigin(existing.id)
                        require(plan.scheduleKind == IouScheduleKind.REGULAR.name && existingInst.size >= 2) {
                            "Update the custom installment schedule from the person's page first"
                        }
                        val unit = runCatching { RecurrenceUnit.valueOf(plan.intervalUnit ?: "MONTH") }.getOrDefault(RecurrenceUnit.MONTH)
                        val regenerated = InstallmentScheduleCalculator.generateRegularSchedule(
                            totalPrincipalPaisa = amountPaisa,
                            installmentCount = existingInst.size,
                            firstDueDate = LocalDate.ofEpochDay(plan.firstDueEpochDay),
                            intervalUnit = unit,
                            intervalCount = plan.intervalCount ?: 1,
                            anchorDayOfMonth = plan.anchorDayOfMonth ?: LocalDate.ofEpochDay(plan.firstDueEpochDay).dayOfMonth,
                        )
                        db.iouPlanDao().deleteInstallmentsForOrigin(existing.id)
                        db.iouPlanDao().insertInstallments(
                            regenerated.map {
                                IouInstallmentEntity(
                                    originTransactionId = existing.id,
                                    installmentNo = it.installmentNo,
                                    dueEpochDay = it.dueEpochDay,
                                    principalPaisa = it.principalPaisa,
                                    notes = it.notes,
                                )
                            },
                        )
                    }
                }
            }
            TransactionType.IOU_SETTLEMENT -> {
                val person = requireNotNull(existing.personId?.let { db.personDao().findById(it) }) { "Person not found" }
                val existingPostings = db.transactionDao().findPostingsForTransaction(existing.id)
                val existingAllocs = db.transactionDao().findIouAllocationsForSettlement(existing.id)
                val touchesReceivable = existingPostings.any { it.ledgerAccountId == person.receivableLedgerAccountId }
                val touchesPayable = existingPostings.any { it.ledgerAccountId == person.payableLedgerAccountId }

                if (touchesReceivable && touchesPayable) {
                    // Opposing debt offset — keep amount immutable or re-validate both sides
                    require(amountPaisa == existing.amountPaisa && feePaisa == 0L) {
                        "Delete and recreate this offset to change its amount"
                    }
                    newFeeTreatment = FeeTreatment.NONE
                    newPostings = PostingEngine.forOpposingIouOffset(
                        personPayableLedgerId = person.payableLedgerAccountId,
                        personReceivableLedgerId = person.receivableLedgerAccountId,
                        amountPaisa = amountPaisa,
                        currencyCode = existing.currencyCode,
                    )
                    newAllocations = existingAllocs.map { it.originTransactionId to it.allocatedPrincipalPaisa }
                } else {
                    val receivingRepayment = touchesReceivable
                    val originType = if (receivingRepayment) TransactionType.IOU_GIVEN.name else TransactionType.IOU_RECEIVED.name
                    if (existing.accountId == null) {
                        require(feePaisa == 0L) { "Non-cash payment cannot carry a fee" }
                        newFeeTreatment = FeeTreatment.NONE
                        newPostings = PostingEngine.forReceivableSettledByExpense(
                            personReceivableLedgerId = person.receivableLedgerAccountId,
                            amountPaisa = amountPaisa,
                            categoryId = resolvedCategoryId,
                            system = system,
                            currencyCode = existing.currencyCode,
                        )
                    } else {
                        val acct = requireNotNull(resolvedAccountId?.let { db.accountDao().findById(it) }) { "Select an account" }
                        if (receivingRepayment) require(feePaisa == 0L) { "Incoming repayment cannot carry an outgoing fee" }
                        newFeeTreatment = if (!receivingRepayment && feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE
                        val personLedgerId = if (receivingRepayment) person.receivableLedgerAccountId else person.payableLedgerAccountId
                        newPostings = PostingEngine.forIouSettlement(
                            accountLedgerId = acct.ledgerAccountId,
                            personLedgerId = personLedgerId,
                            amountPaisa = amountPaisa,
                            receivingRepayment = receivingRepayment,
                            feePaisa = feePaisa,
                            system = system,
                            currencyCode = acct.currencyCode,
                        )
                    }
                    // Re-allocate preserving originally targeted origins first, then spilling FIFO
                    val selfByOrigin = existingAllocs.associate { it.originTransactionId to it.allocatedPrincipalPaisa }
                    val allOrigins = db.transactionDao().findOpenIousForPerson(person.id, originType)
                    val orderedOrigins = buildList {
                        val byId = allOrigins.associateBy { it.id }
                        for (alloc in existingAllocs) {
                            byId[alloc.originTransactionId]?.let { add(it) }
                        }
                        for (o in allOrigins) {
                            if (o.id !in selfByOrigin) add(o)
                        }
                    }
                    val computed = mutableListOf<Pair<String, Long>>()
                    var remaining = amountPaisa
                    for (origin in orderedOrigins) {
                        if (remaining <= 0L) break
                        val totalSettled = db.transactionDao().getAllocatedIouPrincipalPaisa(origin.id)
                        val settledExcludingSelf = totalSettled - (selfByOrigin[origin.id] ?: 0L)
                        val open = origin.amountPaisa - settledExcludingSelf
                        if (open > 0L) {
                            val alloc = minOf(remaining, open)
                            computed += origin.id to alloc
                            remaining -= alloc
                        }
                    }
                    require(remaining == 0L) { "Payment amount exceeds open balance with ${person.displayName}" }
                    newAllocations = computed
                }
            }
            else -> error("Edit bill entries from the Bills tab")
        }

        val finalAccountId = if (existing.accountId == null) null else resolvedAccountId
        val draft = existing.copy(
            ledgerState = LedgerState.DRAFT.name,
            accountId = finalAccountId,
            counterAccountId = if (txnType == TransactionType.TRANSFER) resolvedCounterId else null,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = newFeeTreatment.name,
            categoryId = if (txnType == TransactionType.OUTFLOW || txnType == TransactionType.INFLOW || existing.accountId == null) resolvedCategoryId else null,
            note = newNote,
            needsNote = false,
            occurredAtEpochMs = newOccurredAt,
            updatedAtEpochMs = now,
            revision = existing.revision + 1L,
        )
        db.transactionDao().updateTransaction(draft)
        db.transactionDao().deletePostingsForTransaction(existing.id)
        if (newAllocations != null) {
            db.transactionDao().deleteIouAllocationsForSettlement(existing.id)
        }
        insertPostingEntities(existing.id, newPostings, newOccurredAt)
        if (newAllocations != null) {
            for ((originId, allocated) in newAllocations) {
                db.transactionDao().insertIouAllocation(
                    IouAllocationEntity(
                        settlementTransactionId = existing.id,
                        originTransactionId = originId,
                        allocatedPrincipalPaisa = allocated,
                    ),
                )
            }
        }
        val reposted = draft.copy(ledgerState = LedgerState.POSTED.name)
        db.transactionDao().updateTransaction(reposted)
        recordRevisionAndOutbox(reposted, action = "UPDATE_FULL", actorSource = TransactionSource.MANUAL.name, now = now)
    }

    suspend fun softDeleteTransaction(transactionId: String) = db.withTransaction {
        val existing = requireNotNull(db.transactionDao().findById(transactionId)) {
            "Transaction not found: $transactionId"
        }
        if (existing.deletedAtEpochMs != null) return@withTransaction

        val now = clock.nowEpochMs()

        // Guard bill-linked entries with atomic group deletion
        val billLink = db.billDao().findLinkByTransactionId(existing.id)
        if (billLink != null) {
            if (billLink.role == BillJournalRole.DIRECT_EXTERNAL_SETTLEMENT.name) {
                error("Manage externally paid bills from the Bills tab")
            }
            if (billLink.role == BillJournalRole.ADVANCE.name) {
                val paid = db.billDao().sumActiveLinkedAmountByRole(billLink.cycleId, BillJournalRole.PROVIDER_PAYMENT.name)
                require(paid == 0L) {
                    "Undo the bill payment first before removing this contribution"
                }
                if (billLink.shareId != null) {
                    val shareAdv = db.billDao().sumActiveShareAmountByRole(billLink.shareId, BillJournalRole.ADVANCE.name)
                    val shareRef = db.billDao().sumActiveShareAmountByRole(billLink.shareId, BillJournalRole.ADVANCE_REFUND.name)
                    require(shareAdv - existing.amountPaisa >= shareRef) {
                        "Undo the refund first before removing this contribution"
                    }
                }
            }
            val groupLinks = db.billDao().findLinksByGroupId(billLink.operationGroupId)
            for (gl in groupLinks) {
                val txn = db.transactionDao().findById(gl.transactionId) ?: continue
                if (txn.deletedAtEpochMs != null) continue
                if (txn.type == TransactionType.IOU_GIVEN.name || txn.type == TransactionType.IOU_RECEIVED.name) {
                    val settled = db.transactionDao().getAllocatedIouPrincipalPaisa(txn.id)
                    require(settled == 0L) {
                        "Remove contributor repayments on this bill before deleting the payment"
                    }
                }
            }
            for (gl in groupLinks) {
                val txn = db.transactionDao().findById(gl.transactionId) ?: continue
                if (txn.deletedAtEpochMs == null) {
                    val updated = txn.copy(deletedAtEpochMs = now, updatedAtEpochMs = now, revision = txn.revision + 1L)
                    db.transactionDao().updateTransaction(updated)
                    recordRevisionAndOutbox(updated, action = "SOFT_DELETE", actorSource = TransactionSource.MANUAL.name, now = now)
                }
            }
            return@withTransaction
        }

        if (existing.type == TransactionType.IOU_GIVEN.name || existing.type == TransactionType.IOU_RECEIVED.name) {
            val settled = db.transactionDao().getAllocatedIouPrincipalPaisa(existing.id)
            require(settled == 0L) {
                "Cannot delete an entry that already has repayments recorded"
            }
        }

        val updated = existing.copy(
            deletedAtEpochMs = now,
            updatedAtEpochMs = now,
            revision = existing.revision + 1L,
        )
        db.transactionDao().updateTransaction(updated)
        recordRevisionAndOutbox(updated, action = "SOFT_DELETE", actorSource = TransactionSource.MANUAL.name, now = now)

        // Sync AccountEntity when deleting its OPENING transaction
        if (existing.entryKind == EntryKind.OPENING.name && existing.accountId != null) {
            db.accountDao().findById(existing.accountId)?.let { acct ->
                if (acct.openingTransactionId == existing.id) {
                    db.accountDao().update(
                        acct.copy(
                            openingBalancePaisa = 0L,
                            openingTransactionId = null,
                            updatedAtEpochMs = now,
                            revision = acct.revision + 1L,
                        ),
                    )
                }
            }
        }
    }

    suspend fun restoreTransaction(transactionId: String) = db.withTransaction {
        val existing = requireNotNull(db.transactionDao().findById(transactionId)) {
            "Transaction not found: $transactionId"
        }
        if (existing.deletedAtEpochMs == null) return@withTransaction

        val now = clock.nowEpochMs()

        val billLink = db.billDao().findLinkByTransactionId(existing.id)
        if (billLink != null) {
            val groupLinks = db.billDao().findLinksByGroupId(billLink.operationGroupId)
            // Validate capacity before restoring any settlement, payment, or refund in the group
            val providerSumByCycle = mutableMapOf<String, Long>()
            for (gl in groupLinks) {
                val txn = db.transactionDao().findById(gl.transactionId) ?: continue
                if (txn.deletedAtEpochMs == null) continue
                if (txn.type == TransactionType.IOU_SETTLEMENT.name) {
                    validateSettlementRestoreCapacity(txn.id)
                }
                if (gl.role == BillJournalRole.PROVIDER_PAYMENT.name) {
                    providerSumByCycle[gl.cycleId] = Math.addExact(providerSumByCycle[gl.cycleId] ?: 0L, txn.amountPaisa)
                }
                if (gl.role == BillJournalRole.ADVANCE_REFUND.name) {
                    val cycle = requireNotNull(db.billDao().findCycleById(gl.cycleId))
                    val clearingBal = db.billDao().getClearingBalancePaisa(cycle.clearingLedgerAccountId)
                    require(txn.amountPaisa <= maxOf(0L, -clearingBal)) {
                        "Cannot restore refund because the surplus is no longer held"
                    }
                }
            }
            for ((cid, restoredPay) in providerSumByCycle) {
                val cycle = requireNotNull(db.billDao().findCycleById(cid))
                val activeWalletPaid = db.billDao().sumActiveLinkedAmountByRole(cid, BillJournalRole.PROVIDER_PAYMENT.name)
                val cap = cycle.amountPaisa ?: Long.MAX_VALUE
                require(Math.addExact(Math.addExact(activeWalletPaid, cycle.externalDirectPaidPaisa), restoredPay) <= cap) {
                    "Cannot restore payment because this bill was already paid again"
                }
            }
            for (gl in groupLinks) {
                val txn = db.transactionDao().findById(gl.transactionId) ?: continue
                if (txn.deletedAtEpochMs != null) {
                    val updated = txn.copy(deletedAtEpochMs = null, updatedAtEpochMs = now, revision = txn.revision + 1L)
                    db.transactionDao().updateTransaction(updated)
                    recordRevisionAndOutbox(updated, action = "RESTORE", actorSource = TransactionSource.MANUAL.name, now = now)
                }
            }
            return@withTransaction
        }

        if (existing.entryKind == EntryKind.OPENING.name && existing.accountId != null) {
            val acct = requireNotNull(db.accountDao().findById(existing.accountId))
            require(acct.openingTransactionId == null || acct.openingTransactionId == existing.id) {
                "This account already has a newer starting balance"
            }
        }

        if (existing.type == TransactionType.IOU_SETTLEMENT.name) {
            validateSettlementRestoreCapacity(existing.id)
        }
        val updated = existing.copy(
            deletedAtEpochMs = null,
            updatedAtEpochMs = now,
            revision = existing.revision + 1L,
        )
        db.transactionDao().updateTransaction(updated)
        recordRevisionAndOutbox(updated, action = "RESTORE", actorSource = TransactionSource.MANUAL.name, now = now)

        if (existing.entryKind == EntryKind.OPENING.name && existing.accountId != null) {
            db.accountDao().findById(existing.accountId)?.let { acct ->
                val ledgerAcct = requireNotNull(db.ledgerAccountDao().findById(acct.ledgerAccountId))
                val postings = db.transactionDao().findPostingsForTransaction(existing.id)
                val acctSigned = postings.firstOrNull { it.ledgerAccountId == acct.ledgerAccountId }?.signedPaisa ?: 0L
                val restoredOpening = if (ledgerAcct.bookClass == BookClass.LIABILITY.name) -acctSigned else acctSigned
                db.accountDao().update(
                    acct.copy(
                        openingBalancePaisa = restoredOpening,
                        openingTransactionId = existing.id,
                        updatedAtEpochMs = now,
                        revision = acct.revision + 1L,
                    ),
                )
            }
        }
    }

    private suspend fun validateSettlementRestoreCapacity(settlementId: String) {
        val allocations = db.transactionDao().findIouAllocationsForSettlement(settlementId)
        for (alloc in allocations) {
            val origin = requireNotNull(db.transactionDao().findById(alloc.originTransactionId))
            require(origin.deletedAtEpochMs == null) {
                "Cannot restore repayment whose original lend/borrow entry is deleted"
            }
            val currentlySettled = db.transactionDao().getAllocatedIouPrincipalPaisa(origin.id)
            require(currentlySettled + alloc.allocatedPrincipalPaisa <= origin.amountPaisa) {
                "Restoring repayment would exceed the original amount"
            }
        }
    }

    // ==================== VARIABLE & SHARED / FUNDED BILLS ====================

    suspend fun saveBill(
        billId: String? = null,
        name: String,
        billKind: BillKind,
        amountMode: BillAmountMode,
        fixedAmountPaisa: Long? = null,
        estimatedAmountPaisa: Long? = null,
        categoryId: String = "cat_bills",
        defaultAccountId: String? = null,
        intervalUnit: RecurrenceUnit = RecurrenceUnit.MONTH,
        intervalCount: Int = 1,
        firstDueEpochDay: Long,
        anchorDayOfMonth: Int? = null,
        reminderDaysBefore: Int = 5,
        isSharedFunded: Boolean = false,
        defaultContributorsCsv: String? = null,
        providerLabel: String? = null,
        notes: String? = null,
    ): String = db.withTransaction {
        val cleanedName = name.trim()
        require(cleanedName.isNotEmpty()) { "Bill name cannot be empty" }
        require(intervalCount > 0) { "Repeat interval must be positive" }
        if (amountMode == BillAmountMode.FIXED) {
            require(fixedAmountPaisa != null && fixedAmountPaisa > 0L) {
                "Enter a positive amount for a fixed bill"
            }
        }
        val now = clock.nowEpochMs()
        val resolvedCategory = db.categoryDao().findById(categoryId)?.id ?: "cat_bills"
        val resolvedAnchor = anchorDayOfMonth ?: LocalDate.ofEpochDay(firstDueEpochDay).dayOfMonth
        val cleanedContributors = defaultContributorsCsv?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?.joinToString(",")
            ?.takeIf { it.isNotEmpty() }

        val targetId: String
        if (billId != null) {
            val existing = requireNotNull(db.billDao().findBillById(billId)) { "Bill not found" }
            targetId = existing.id
            db.billDao().updateBill(
                existing.copy(
                    name = cleanedName,
                    billKind = billKind.name,
                    providerLabel = providerLabel?.trim()?.takeIf { it.isNotEmpty() },
                    categoryId = resolvedCategory,
                    defaultAccountId = defaultAccountId,
                    amountMode = amountMode.name,
                    fixedAmountPaisa = if (amountMode == BillAmountMode.FIXED) fixedAmountPaisa else null,
                    estimatedAmountPaisa = if (amountMode == BillAmountMode.VARIABLE) estimatedAmountPaisa?.takeIf { it > 0L } else null,
                    intervalUnit = intervalUnit.name,
                    intervalCount = intervalCount,
                    firstDueEpochDay = firstDueEpochDay,
                    anchorDayOfMonth = resolvedAnchor,
                    reminderDaysBefore = reminderDaysBefore.coerceIn(0, 30),
                    isSharedFunded = isSharedFunded,
                    defaultContributorsCsv = if (isSharedFunded) cleanedContributors else null,
                    notes = notes?.trim()?.takeIf { it.isNotEmpty() },
                    updatedAtEpochMs = now,
                    revision = existing.revision + 1L,
                ),
            )
            // Update untouched future unpaid cycles with new fixed amount if applicable
            val cycles = db.billDao().findCyclesForBill(existing.id)
            for (c in cycles) {
                val paid = db.billDao().sumActiveLinkedAmountByRole(c.id, BillJournalRole.PROVIDER_PAYMENT.name)
                if (paid == 0L && c.externalDirectPaidPaisa == 0L && c.skippedAtEpochMs == null) {
                    val updatedAmt = if (amountMode == BillAmountMode.FIXED) fixedAmountPaisa else c.amountPaisa
                    db.billDao().updateCycle(
                        c.copy(
                            amountMode = amountMode.name,
                            amountPaisa = updatedAmt,
                            categoryId = resolvedCategory,
                            updatedAtEpochMs = now,
                            revision = c.revision + 1L,
                        ),
                    )
                }
            }
        } else {
            targetId = idGenerator.nextId()
            db.billDao().insertBill(
                BillEntity(
                    id = targetId,
                    name = cleanedName,
                    billKind = billKind.name,
                    providerLabel = providerLabel?.trim()?.takeIf { it.isNotEmpty() },
                    categoryId = resolvedCategory,
                    defaultAccountId = defaultAccountId,
                    currencyCode = Money.DEFAULT_CURRENCY,
                    amountMode = amountMode.name,
                    fixedAmountPaisa = if (amountMode == BillAmountMode.FIXED) fixedAmountPaisa else null,
                    estimatedAmountPaisa = if (amountMode == BillAmountMode.VARIABLE) estimatedAmountPaisa?.takeIf { it > 0L } else null,
                    intervalUnit = intervalUnit.name,
                    intervalCount = intervalCount,
                    firstDueEpochDay = firstDueEpochDay,
                    anchorDayOfMonth = resolvedAnchor,
                    reminderDaysBefore = reminderDaysBefore.coerceIn(0, 30),
                    isSharedFunded = isSharedFunded,
                    defaultContributorsCsv = if (isSharedFunded) cleanedContributors else null,
                    notes = notes?.trim()?.takeIf { it.isNotEmpty() },
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now,
                    originDeviceId = deviceId,
                ),
            )
        }

        val today = KarachiCalendar.localDate(now)
        ensureBillCyclesInternal(today.toEpochDay(), today.plusDays(45).toEpochDay(), now)
        targetId
    }

    suspend fun setBillArchived(billId: String, archived: Boolean) = db.withTransaction {
        val bill = requireNotNull(db.billDao().findBillById(billId)) { "Bill not found" }
        val now = clock.nowEpochMs()
        db.billDao().updateBill(
            bill.copy(isArchived = archived, updatedAtEpochMs = now, revision = bill.revision + 1L),
        )
    }

    suspend fun ensureBillCycles(
        todayEpochDay: Long = KarachiCalendar.localDate(clock.nowEpochMs()).toEpochDay(),
        horizonDays: Long = 45L,
    ) = db.withTransaction {
        ensureBillCyclesInternal(todayEpochDay, todayEpochDay + horizonDays, clock.nowEpochMs())
    }

    private suspend fun ensureBillCyclesInternal(
        todayEpochDay: Long,
        throughEpochDay: Long,
        now: Long,
    ) {
        val activeBills = db.billDao().findActiveBills()
        for (bill in activeBills) {
            val unit = runCatching { RecurrenceUnit.valueOf(bill.intervalUnit) }.getOrDefault(RecurrenceUnit.MONTH)
            val firstDue = LocalDate.ofEpochDay(bill.firstDueEpochDay)
            val anchorDay = bill.anchorDayOfMonth ?: firstDue.dayOfMonth
            val endCap = bill.endEpochDay?.let { minOf(it, throughEpochDay) } ?: throughEpochDay
            var idx = 0
            // Safety guard: cap at 120 occurrences per call
            while (idx < 120) {
                val occDate = InstallmentScheduleCalculator.computeOccurrenceDate(
                    firstDueDate = firstDue,
                    occurrenceIndex = idx,
                    intervalUnit = unit,
                    intervalCount = bill.intervalCount.coerceAtLeast(1),
                    anchorDayOfMonth = anchorDay,
                )
                val occDay = occDate.toEpochDay()
                if (occDay > endCap) break
                // Only generate cycles within 60 days prior to today (or from firstDue if recent) through horizon
                if (occDay >= minOf(todayEpochDay - 60L, bill.firstDueEpochDay)) {
                    val existing = db.billDao().findCycleByBillAndSchedule(bill.id, occDay)
                    if (existing == null) {
                        val nextOcc = InstallmentScheduleCalculator.computeOccurrenceDate(
                            firstDueDate = firstDue,
                            occurrenceIndex = idx + 1,
                            intervalUnit = unit,
                            intervalCount = bill.intervalCount.coerceAtLeast(1),
                            anchorDayOfMonth = anchorDay,
                        )
                        val clearingLedgerId = idGenerator.nextId()
                        db.ledgerAccountDao().insert(
                            LedgerAccountEntity(
                                id = clearingLedgerId,
                                name = "${bill.name} (${occDate}) Clearing",
                                bookClass = BookClass.ASSET.name,
                                currencyCode = bill.currencyCode,
                                createdAtEpochMs = now,
                                updatedAtEpochMs = now,
                                originDeviceId = deviceId,
                            ),
                        )
                        val cycleId = idGenerator.nextId()
                        db.billDao().insertCycle(
                            BillCycleEntity(
                                id = cycleId,
                                billId = bill.id,
                                scheduledDueEpochDay = occDay,
                                dueEpochDay = occDay,
                                periodStartEpochDay = occDay,
                                periodEndExclusiveEpochDay = nextOcc.toEpochDay(),
                                amountMode = bill.amountMode,
                                amountPaisa = if (bill.amountMode == BillAmountMode.FIXED.name) bill.fixedAmountPaisa else null,
                                externalDirectPaidPaisa = 0L,
                                currencyCode = bill.currencyCode,
                                categoryId = bill.categoryId,
                                clearingLedgerAccountId = clearingLedgerId,
                                createdAtEpochMs = now,
                                updatedAtEpochMs = now,
                                originDeviceId = deviceId,
                            ),
                        )
                    }
                }
                idx++
            }
        }
    }

    suspend fun enterBillAmount(
        cycleId: String,
        amountPaisa: Long,
        note: String? = null,
    ) = db.withTransaction {
        require(amountPaisa > 0L) { "Bill amount must be greater than zero" }
        val cycle = requireNotNull(db.billDao().findCycleById(cycleId)) { "Bill cycle not found" }
        require(cycle.skippedAtEpochMs == null) { "Restore this skipped bill before entering an amount" }
        val alreadyWalletPaid = db.billDao().sumActiveLinkedAmountByRole(cycle.id, BillJournalRole.PROVIDER_PAYMENT.name)
        val alreadyPaid = Math.addExact(alreadyWalletPaid, cycle.externalDirectPaidPaisa)
        require(amountPaisa >= alreadyPaid) {
            "Bill amount cannot be less than what was already paid"
        }
        val now = clock.nowEpochMs()
        // Cap any previously auto-sized shares down so sum(expectedPaisa) never exceeds the actual bill
        val activeShares = db.billDao().findActiveSharesForCycle(cycle.id)
        val recognizedExpense = db.billDao().sumActiveExpensePrincipalForCycle(cycle.id)
        var remainingBudget = maxOf(0L, amountPaisa - cycle.externalDirectPaidPaisa - recognizedExpense)
        for (share in activeShares) {
            val capped = minOf(share.expectedPaisa, remainingBudget)
            remainingBudget -= capped
            if (capped != share.expectedPaisa) {
                db.billDao().updateShare(
                    share.copy(expectedPaisa = capped, updatedAtEpochMs = now, revision = share.revision + 1L),
                )
            }
        }
        db.billDao().updateCycle(
            cycle.copy(
                amountPaisa = amountPaisa,
                notes = note?.trim()?.takeIf { it.isNotEmpty() } ?: cycle.notes,
                updatedAtEpochMs = now,
                revision = cycle.revision + 1L,
            ),
        )
    }

    suspend fun upsertBillShare(
        cycleId: String,
        personId: String,
        expectedPaisa: Long,
        notes: String? = null,
    ): String = db.withTransaction {
        require(expectedPaisa > 0L) { "Share amount must be greater than zero" }
        val cycle = requireNotNull(db.billDao().findCycleById(cycleId)) { "Bill cycle not found" }
        require(cycle.skippedAtEpochMs == null) { "Restore this skipped bill first" }
        requireNotNull(db.personDao().findById(personId)) { "Person not found" }
        val now = clock.nowEpochMs()

        val existing = db.billDao().findShareByCycleAndPerson(cycle.id, personId)
        val otherSharesSum = db.billDao().findActiveSharesForCycle(cycle.id)
            .filter { it.personId != personId }
            .fold(0L) { acc, s -> Math.addExact(acc, s.expectedPaisa) }
        val newSharesTotal = Math.addExact(otherSharesSum, expectedPaisa)
        cycle.amountPaisa?.let { amt ->
            require(newSharesTotal <= amt - cycle.externalDirectPaidPaisa) {
                "Contributor shares cannot exceed the total bill amount"
            }
            val alreadyRecognizedExpense = db.billDao().sumActiveExpensePrincipalForCycle(cycle.id)
            val newPersonalShare = maxOf(0L, amt - newSharesTotal - cycle.externalDirectPaidPaisa)
            require(newPersonalShare >= alreadyRecognizedExpense) {
                "Undo existing bill payments before reducing your share below what was already recorded"
            }
        }

        if (existing != null) {
            db.billDao().updateShare(
                existing.copy(
                    expectedPaisa = expectedPaisa,
                    notes = notes?.trim()?.takeIf { it.isNotEmpty() } ?: existing.notes,
                    deletedAtEpochMs = null,
                    updatedAtEpochMs = now,
                    revision = existing.revision + 1L,
                ),
            )
            existing.id
        } else {
            val id = idGenerator.nextId()
            db.billDao().insertShare(
                BillShareEntity(
                    id = id,
                    cycleId = cycle.id,
                    personId = personId,
                    expectedPaisa = expectedPaisa,
                    notes = notes?.trim()?.takeIf { it.isNotEmpty() },
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now,
                    originDeviceId = deviceId,
                ),
            )
            id
        }
    }

    suspend fun removeBillShare(shareId: String) = db.withTransaction {
        val share = db.billDao().findShareById(shareId) ?: return@withTransaction
        val adv = db.billDao().sumActiveShareAmountByRole(share.id, BillJournalRole.ADVANCE.name)
        val ref = db.billDao().sumActiveShareAmountByRole(share.id, BillJournalRole.ADVANCE_REFUND.name)
        val rec = db.billDao().sumActiveShareAmountByRole(share.id, BillJournalRole.SHARE_RECEIVABLE.name)
        require(adv - ref == 0L && rec == 0L) {
            "Remove or refund recorded payments for this contributor first"
        }
        val now = clock.nowEpochMs()
        db.billDao().updateShare(
            share.copy(deletedAtEpochMs = now, updatedAtEpochMs = now, revision = share.revision + 1L),
        )
    }

    /**
     * Records money given to you by Family / Landlord / Renters toward a bill cycle.
     * - Before bill payment: records an ADVANCE (Dr Wallet / Cr CycleClearing; zero fake income, zero personal debt!).
     * - After bill payment (when a SHARE_RECEIVABLE exists): records a REIMBURSEMENT settling that receivable!
     */
    suspend fun recordBillContribution(
        cycleId: String,
        personNameOrId: String,
        isExistingPersonId: Boolean,
        accountId: String,
        amountPaisa: Long,
        note: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
        require(amountPaisa > 0L) { "Contribution amount must be positive" }
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }

        val now = clock.nowEpochMs()
        val cycle = requireNotNull(db.billDao().findCycleById(cycleId)) { "Bill cycle not found" }
        require(cycle.skippedAtEpochMs == null) { "Restore this skipped bill before recording contributions" }
        val bill = requireNotNull(db.billDao().findBillById(cycle.billId)) { "Bill not found" }
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found" }
        val personId = if (isExistingPersonId) personNameOrId else getOrCreatePerson(personNameOrId)
        val person = requireNotNull(db.personDao().findById(personId)) { "Person not found" }

        // Ensure share exists & caps expectedPaisa against remaining bill budget (accounting for recognized personal expense)
        val existingShare = db.billDao().findShareByCycleAndPerson(cycle.id, person.id)
        val otherSharesSum = db.billDao().findActiveSharesForCycle(cycle.id)
            .filter { it.personId != person.id }
            .fold(0L) { acc, s -> Math.addExact(acc, s.expectedPaisa) }
        val recognizedExpense = db.billDao().sumActiveExpensePrincipalForCycle(cycle.id)
        val maxShareCap = cycle.amountPaisa?.let {
            maxOf(0L, it - cycle.externalDirectPaidPaisa - recognizedExpense - otherSharesSum)
        }

        val shareId: String
        if (existingShare == null) {
            val resolvedExpected = maxShareCap?.let { minOf(amountPaisa, it) } ?: amountPaisa
            shareId = idGenerator.nextId()
            db.billDao().insertShare(
                BillShareEntity(
                    id = shareId,
                    cycleId = cycle.id,
                    personId = person.id,
                    expectedPaisa = resolvedExpected,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now,
                    originDeviceId = deviceId,
                ),
            )
        } else {
            shareId = existingShare.id
            val prevNetAdv = db.billDao().sumActiveShareAmountByRole(shareId, BillJournalRole.ADVANCE.name) -
                db.billDao().sumActiveShareAmountByRole(shareId, BillJournalRole.ADVANCE_REFUND.name)
            val prevReimb = db.billDao().sumActiveShareAmountByRole(shareId, BillJournalRole.REIMBURSEMENT.name)
            val activePriorExpected = if (existingShare.deletedAtEpochMs == null) existingShare.expectedPaisa else 0L
            val desiredExpected = maxOf(activePriorExpected, prevNetAdv + prevReimb + amountPaisa)
            val cappedExpected = maxShareCap?.let { minOf(desiredExpected, maxOf(activePriorExpected, it)) } ?: desiredExpected
            db.billDao().updateShare(
                existingShare.copy(
                    expectedPaisa = cappedExpected,
                    deletedAtEpochMs = null,
                    updatedAtEpochMs = now,
                    revision = existingShare.revision + 1L,
                ),
            )
        }

        // Check if this person already has an open SHARE_RECEIVABLE on this cycle (post-payment reimbursement)
        val linksForCycle = db.billDao().findLinksForCycle(cycle.id)
        val openReceivableOrigins = mutableListOf<Pair<String, Long>>()
        var remainingForReimb = amountPaisa
        for (l in linksForCycle) {
            if (l.role == BillJournalRole.SHARE_RECEIVABLE.name && l.shareId == shareId && remainingForReimb > 0L) {
                val origin = db.transactionDao().findById(l.transactionId) ?: continue
                if (origin.deletedAtEpochMs != null || origin.ledgerState != LedgerState.POSTED.name) continue
                val settled = db.transactionDao().getAllocatedIouPrincipalPaisa(origin.id)
                val open = origin.amountPaisa - settled
                if (open > 0L) {
                    val alloc = minOf(remainingForReimb, open)
                    openReceivableOrigins += origin.id to alloc
                    remainingForReimb -= alloc
                }
            }
        }

        val groupId = idGenerator.nextId()
        val resolvedNote = note?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${person.displayName} contribution for ${bill.name}"

        if (openReceivableOrigins.isNotEmpty()) {
            require(remainingForReimb == 0L) {
                "Amount is larger than what ${person.displayName} still owes on this bill"
            }
            // Reimbursing an already-paid bill's share receivable
            val system = ensureSystemLedgerIds(now)
            val postings = PostingEngine.forIouSettlement(
                accountLedgerId = account.ledgerAccountId,
                personLedgerId = person.receivableLedgerAccountId,
                amountPaisa = amountPaisa,
                receivingRepayment = true,
                feePaisa = 0L,
                system = system,
                currencyCode = account.currencyCode,
            )
            persistPostedJournal(
                type = TransactionType.IOU_SETTLEMENT,
                entryKind = EntryKind.BUSINESS,
                accountId = account.id,
                counterAccountId = null,
                amountPaisa = amountPaisa,
                feePaisa = 0L,
                feeTreatment = FeeTreatment.NONE,
                currencyCode = account.currencyCode,
                categoryId = null,
                personId = person.id,
                personName = person.displayName,
                merchant = bill.name,
                note = resolvedNote,
                needsNote = false,
                source = TransactionSource.MANUAL,
                rawMessageId = null,
                externalRefScope = null,
                externalRefId = null,
                occurredAtEpochMs = occurredAtEpochMs,
                commandId = commandId,
                isSandbox = false,
                postings = postings,
                allocations = openReceivableOrigins,
                billLink = BillJournalLinkEntity(
                    transactionId = "", // Filled inside persistPostedJournal
                    cycleId = cycle.id,
                    shareId = shareId,
                    role = BillJournalRole.REIMBURSEMENT.name,
                    operationGroupId = groupId,
                    createdAtEpochMs = now,
                ),
                now = now,
            )
        } else {
            val walletPaid = db.billDao().sumActiveLinkedAmountByRole(cycle.id, BillJournalRole.PROVIDER_PAYMENT.name)
            if (cycle.amountPaisa != null) {
                require(walletPaid + cycle.externalDirectPaidPaisa < cycle.amountPaisa) {
                    "This bill is already fully paid"
                }
            }
            // Advance contribution held in cycle clearing ledger (zero income, zero personal payable!)
            val postings = PostingEngine.forBillAdvance(
                destWalletLedgerId = account.ledgerAccountId,
                cycleClearingLedgerId = cycle.clearingLedgerAccountId,
                amountPaisa = amountPaisa,
                currencyCode = account.currencyCode,
            )
            persistPostedJournal(
                type = TransactionType.BILL_ADVANCE,
                entryKind = EntryKind.BUSINESS,
                accountId = account.id,
                counterAccountId = null,
                amountPaisa = amountPaisa,
                feePaisa = 0L,
                feeTreatment = FeeTreatment.NONE,
                currencyCode = account.currencyCode,
                categoryId = null,
                personId = person.id,
                personName = person.displayName,
                merchant = bill.name,
                note = resolvedNote,
                needsNote = false,
                source = TransactionSource.MANUAL,
                rawMessageId = null,
                externalRefScope = null,
                externalRefId = null,
                occurredAtEpochMs = occurredAtEpochMs,
                commandId = commandId,
                isSandbox = false,
                postings = postings,
                billLink = BillJournalLinkEntity(
                    transactionId = "",
                    cycleId = cycle.id,
                    shareId = shareId,
                    role = BillJournalRole.ADVANCE.name,
                    operationGroupId = groupId,
                    createdAtEpochMs = now,
                ),
                now = now,
            )
        }
    }

    suspend fun refundBillSurplus(
        cycleId: String,
        personId: String?,
        accountId: String,
        amountPaisa: Long,
        feePaisa: Long = 0L,
        note: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
        require(amountPaisa > 0L) { "Refund amount must be positive" }
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }

        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val cycle = requireNotNull(db.billDao().findCycleById(cycleId)) { "Bill cycle not found" }
        val bill = requireNotNull(db.billDao().findBillById(cycle.billId)) { "Bill not found" }
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found" }
        val person = personId?.let { db.personDao().findById(it) }
        val share = person?.let { db.billDao().findShareByCycleAndPerson(cycle.id, it.id) }

        val cycleAmt = requireNotNull(cycle.amountPaisa) { "Enter the bill amount and pay the bill before returning extra money" }
        val alreadyWalletPaid = db.billDao().sumActiveLinkedAmountByRole(cycle.id, BillJournalRole.PROVIDER_PAYMENT.name)
        val totalPaid = Math.addExact(alreadyWalletPaid, cycle.externalDirectPaidPaisa)
        require(totalPaid >= cycleAmt) {
            "Pay the bill first before returning leftover money"
        }

        val clearingBal = db.billDao().getClearingBalancePaisa(cycle.clearingLedgerAccountId)
        val availableSurplus = maxOf(0L, -clearingBal)
        require(amountPaisa <= availableSurplus) {
            "Refund amount exceeds surplus held on this bill"
        }
        val activeShares = db.billDao().findActiveSharesForCycle(cycle.id)
        if (activeShares.isNotEmpty()) {
            val targetShare = requireNotNull(share) { "Choose which contributor you are refunding" }
            val shareAdv = db.billDao().sumActiveShareAmountByRole(targetShare.id, BillJournalRole.ADVANCE.name)
            val shareRef = db.billDao().sumActiveShareAmountByRole(targetShare.id, BillJournalRole.ADVANCE_REFUND.name)
            require(amountPaisa <= maxOf(0L, shareAdv - shareRef)) {
                "Refund exceeds this contributor's unspent advance"
            }
        }

        val postings = PostingEngine.forBillAdvanceRefund(
            sourceWalletLedgerId = account.ledgerAccountId,
            cycleClearingLedgerId = cycle.clearingLedgerAccountId,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            system = system,
            currencyCode = account.currencyCode,
        )
        val groupId = idGenerator.nextId()
        persistPostedJournal(
            type = TransactionType.BILL_ADVANCE,
            entryKind = EntryKind.BUSINESS,
            accountId = account.id,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
            currencyCode = account.currencyCode,
            categoryId = null,
            personId = person?.id,
            personName = person?.displayName,
            merchant = bill.name,
            note = note?.trim()?.takeIf { it.isNotEmpty() } ?: "Returned extra bill money (${bill.name})",
            needsNote = false,
            source = TransactionSource.MANUAL,
            rawMessageId = null,
            externalRefScope = null,
            externalRefId = null,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = false,
            postings = postings,
            billLink = BillJournalLinkEntity(
                transactionId = "",
                cycleId = cycle.id,
                shareId = share?.id,
                role = BillJournalRole.ADVANCE_REFUND.name,
                operationGroupId = groupId,
                createdAtEpochMs = now,
            ),
            now = now,
        )
    }

    /**
     * Pays a bill cycle (full or partial).
     * - 100% personal bill with no shares/advances: posts ONE clean BILL_PAYMENT directly (Dr Expense / Cr Wallet).
     * - Shared/funded bill: atomically posts PROVIDER_PAYMENT (Dr Clearing / Cr Wallet), recognizes user's
     *   personal share (BILL_EXPENSE, EntryKind.BILL_ALLOCATION), and upon reaching full payment records any
     *   unpaid contributor shares as SHARE_RECEIVABLE (IOU_GIVEN, EntryKind.BILL_ALLOCATION) so Clearing balances!
     */
    suspend fun payBillCycle(
        cycleId: String,
        accountId: String,
        payAmountPaisa: Long,
        feePaisa: Long = 0L,
        note: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
        require(payAmountPaisa > 0L) { "Payment amount must be greater than zero" }
        require(feePaisa >= 0L) { "Fee cannot be negative" }
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }

        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val cycle = requireNotNull(db.billDao().findCycleById(cycleId)) { "Bill cycle not found" }
        require(cycle.skippedAtEpochMs == null) { "Restore this skipped bill before paying it" }
        val bill = requireNotNull(db.billDao().findBillById(cycle.billId)) { "Bill not found" }
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found" }

        // If variable bill didn't have amount entered yet, paying sets it cleanly
        val actualBillAmount = cycle.amountPaisa ?: payAmountPaisa
        if (cycle.amountPaisa == null) {
            db.billDao().updateCycle(
                cycle.copy(amountPaisa = actualBillAmount, updatedAtEpochMs = now, revision = cycle.revision + 1L),
            )
        }

        val priorWalletPaid = db.billDao().sumActiveLinkedAmountByRole(cycle.id, BillJournalRole.PROVIDER_PAYMENT.name)
        val remainingBill = Math.subtractExact(actualBillAmount, Math.addExact(priorWalletPaid, cycle.externalDirectPaidPaisa))
        require(payAmountPaisa <= remainingBill) {
            "Payment exceeds remaining unpaid amount on this bill"
        }

        val activeShares = db.billDao().findActiveSharesForCycle(cycle.id)
        val totalAdvances = db.billDao().sumActiveLinkedAmountByRole(cycle.id, BillJournalRole.ADVANCE.name)
        val totalRefunds = db.billDao().sumActiveLinkedAmountByRole(cycle.id, BillJournalRole.ADVANCE_REFUND.name)
        val netAdvances = maxOf(0L, totalAdvances - totalRefunds)
        val hasSharedMechanics = activeShares.isNotEmpty() || netAdvances > 0L || cycle.externalDirectPaidPaisa > 0L

        val groupId = idGenerator.nextId()
        val resolvedNote = note?.trim()?.takeIf { it.isNotEmpty() } ?: bill.name

        if (!hasSharedMechanics) {
            // 100% personal bill -> single clean outflow-style BILL_PAYMENT (Dr Expense / Cr Wallet)
            val postings = PostingEngine.forOutflow(
                sourceAccountLedgerId = account.ledgerAccountId,
                amountPaisa = payAmountPaisa,
                feePaisa = feePaisa,
                categoryId = cycle.categoryId,
                system = system,
                currencyCode = account.currencyCode,
            )
            return@withTransaction persistPostedJournal(
                type = TransactionType.BILL_PAYMENT,
                entryKind = EntryKind.BUSINESS,
                accountId = account.id,
                counterAccountId = null,
                amountPaisa = payAmountPaisa,
                feePaisa = feePaisa,
                feeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
                currencyCode = account.currencyCode,
                categoryId = cycle.categoryId,
                personId = null,
                personName = null,
                merchant = bill.name,
                note = resolvedNote,
                needsNote = false,
                source = TransactionSource.MANUAL,
                rawMessageId = null,
                externalRefScope = null,
                externalRefId = null,
                occurredAtEpochMs = occurredAtEpochMs,
                commandId = commandId,
                isSandbox = false,
                postings = postings,
                billLink = BillJournalLinkEntity(
                    transactionId = "",
                    cycleId = cycle.id,
                    shareId = null,
                    role = BillJournalRole.PROVIDER_PAYMENT.name,
                    operationGroupId = groupId,
                    createdAtEpochMs = now,
                ),
                now = now,
            )
        }

        // Shared / funded bill -> Dr Clearing / Cr Wallet + internal allocation legs in same groupId
        val providerPostings = PostingEngine.forBillProviderPayment(
            sourceWalletLedgerId = account.ledgerAccountId,
            cycleClearingLedgerId = cycle.clearingLedgerAccountId,
            amountPaisa = payAmountPaisa,
            feePaisa = feePaisa,
            system = system,
            currencyCode = account.currencyCode,
        )
        val providerTxnId = persistPostedJournal(
            type = TransactionType.BILL_PAYMENT,
            entryKind = EntryKind.BUSINESS,
            accountId = account.id,
            counterAccountId = null,
            amountPaisa = payAmountPaisa,
            feePaisa = feePaisa,
            feeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
            currencyCode = account.currencyCode,
            categoryId = cycle.categoryId,
            personId = null,
            personName = null,
            merchant = bill.name,
            note = resolvedNote,
            needsNote = false,
            source = TransactionSource.MANUAL,
            rawMessageId = null,
            externalRefScope = null,
            externalRefId = null,
            occurredAtEpochMs = occurredAtEpochMs,
            commandId = commandId,
            isSandbox = false,
            postings = providerPostings,
            billLink = BillJournalLinkEntity(
                transactionId = "",
                cycleId = cycle.id,
                shareId = null,
                role = BillJournalRole.PROVIDER_PAYMENT.name,
                operationGroupId = groupId,
                createdAtEpochMs = now,
            ),
            now = now,
        )

        // Advance-first personal share recognition (handles partial payments & personal->shared transitions without double-counting)
        val expectedSharesTotal = activeShares.fold(0L) { acc, s -> Math.addExact(acc, s.expectedPaisa) }
        val externalCovered = maxOf(expectedSharesTotal, netAdvances)
        val totalPersonalShare = maxOf(0L, actualBillAmount - externalCovered - cycle.externalDirectPaidPaisa)
        val alreadyRecognizedExpense = db.billDao().sumActiveExpensePrincipalForCycle(cycle.id)
        val newWalletPaid = Math.addExact(priorWalletPaid, payAmountPaisa)
        val walletPaidBeyondAdvances = maxOf(0L, newWalletPaid - netAdvances)
        val targetPersonalExpense = minOf(totalPersonalShare, walletPaidBeyondAdvances)
        val recognizePersonalNow = maxOf(0L, targetPersonalExpense - alreadyRecognizedExpense)

        if (recognizePersonalNow > 0L) {
            val expPostings = PostingEngine.forBillExpenseRecognition(
                cycleClearingLedgerId = cycle.clearingLedgerAccountId,
                amountPaisa = recognizePersonalNow,
                categoryId = cycle.categoryId,
                system = system,
                currencyCode = cycle.currencyCode,
            )
            persistPostedJournal(
                type = TransactionType.BILL_EXPENSE,
                entryKind = EntryKind.BILL_ALLOCATION,
                accountId = null,
                counterAccountId = null,
                amountPaisa = recognizePersonalNow,
                feePaisa = 0L,
                feeTreatment = FeeTreatment.NONE,
                currencyCode = cycle.currencyCode,
                categoryId = cycle.categoryId,
                personId = null,
                personName = null,
                merchant = bill.name,
                note = "Your share of ${bill.name}",
                needsNote = false,
                source = TransactionSource.MANUAL,
                rawMessageId = null,
                externalRefScope = null,
                externalRefId = null,
                relatedTransactionId = providerTxnId,
                occurredAtEpochMs = occurredAtEpochMs,
                commandId = "$commandId/personal",
                isSandbox = false,
                postings = expPostings,
                billLink = BillJournalLinkEntity(
                    transactionId = "",
                    cycleId = cycle.id,
                    shareId = null,
                    role = BillJournalRole.PERSONAL_EXPENSE.name,
                    operationGroupId = groupId,
                    createdAtEpochMs = now,
                ),
                now = now,
            )
        }

        // Once the full bill is paid, recognize any remaining unpaid contributor shares as receivables
        val newTotalPaid = priorWalletPaid + payAmountPaisa + cycle.externalDirectPaidPaisa
        if (newTotalPaid >= actualBillAmount) {
            for (share in activeShares) {
                val shareAdv = db.billDao().sumActiveShareAmountByRole(share.id, BillJournalRole.ADVANCE.name)
                val shareRef = db.billDao().sumActiveShareAmountByRole(share.id, BillJournalRole.ADVANCE_REFUND.name)
                val shareAlreadyRec = db.billDao().sumActiveShareAmountByRole(share.id, BillJournalRole.SHARE_RECEIVABLE.name)
                val unpaidShare = maxOf(0L, share.expectedPaisa - maxOf(0L, shareAdv - shareRef) - shareAlreadyRec)
                if (unpaidShare > 0L) {
                    val person = db.personDao().findById(share.personId) ?: continue
                    val recPostings = PostingEngine.forBillShareReceivable(
                        cycleClearingLedgerId = cycle.clearingLedgerAccountId,
                        personReceivableLedgerId = person.receivableLedgerAccountId,
                        amountPaisa = unpaidShare,
                        currencyCode = cycle.currencyCode,
                    )
                    persistPostedJournal(
                        type = TransactionType.IOU_GIVEN,
                        entryKind = EntryKind.BILL_ALLOCATION,
                        accountId = null,
                        counterAccountId = null,
                        amountPaisa = unpaidShare,
                        feePaisa = 0L,
                        feeTreatment = FeeTreatment.NONE,
                        currencyCode = cycle.currencyCode,
                        categoryId = null,
                        personId = person.id,
                        personName = person.displayName,
                        merchant = bill.name,
                        note = "${person.displayName}'s share of ${bill.name}",
                        needsNote = false,
                        source = TransactionSource.MANUAL,
                        rawMessageId = null,
                        externalRefScope = null,
                        externalRefId = null,
                        relatedTransactionId = providerTxnId,
                        occurredAtEpochMs = occurredAtEpochMs,
                        commandId = "$commandId/share/${share.id}",
                        isSandbox = false,
                        postings = recPostings,
                        billLink = BillJournalLinkEntity(
                            transactionId = "",
                            cycleId = cycle.id,
                            shareId = share.id,
                            role = BillJournalRole.SHARE_RECEIVABLE.name,
                            operationGroupId = groupId,
                            createdAtEpochMs = now,
                        ),
                        now = now,
                    )
                }
            }
        }
        providerTxnId
    }

    /**
     * Marks a bill cycle as paid directly by someone else (e.g. Landlord/Family paid utility directly).
     * Zero fake wallet debits. If [userSharePaisa] > 0 and [payerPersonId] != null, records a clean
     * non-cash IOU_RECEIVED (Dr Expense / Cr PayerPayable) so your share is tracked honestly.
     */
    suspend fun markBillExternallySettled(
        cycleId: String,
        payerNameOrId: String? = null,
        isExistingPersonId: Boolean = false,
        userSharePaisa: Long = 0L,
        note: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ) = db.withTransaction {
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction }
        val now = clock.nowEpochMs()
        val cycle = requireNotNull(db.billDao().findCycleById(cycleId)) { "Bill cycle not found" }
        require(cycle.skippedAtEpochMs == null) { "Restore this skipped bill first" }
        val bill = requireNotNull(db.billDao().findBillById(cycle.billId)) { "Bill not found" }
        val actualAmt = requireNotNull(cycle.amountPaisa) { "Enter the bill amount first" }
        val walletPaid = db.billDao().sumActiveLinkedAmountByRole(cycle.id, BillJournalRole.PROVIDER_PAYMENT.name)
        require(walletPaid == 0L) { "Cannot mark externally paid after wallet payments were already recorded" }
        val externalToRecord = maxOf(0L, actualAmt - walletPaid - cycle.externalDirectPaidPaisa)
        if (externalToRecord == 0L) return@withTransaction
        if (userSharePaisa > 0L) {
            require(!payerNameOrId.isNullOrBlank()) { "Choose who paid the bill to record your share" }
        }

        db.billDao().updateCycle(
            cycle.copy(
                externalDirectPaidPaisa = cycle.externalDirectPaidPaisa + externalToRecord,
                notes = note?.trim()?.takeIf { it.isNotEmpty() } ?: cycle.notes,
                updatedAtEpochMs = now,
                revision = cycle.revision + 1L,
            ),
        )

        if (userSharePaisa > 0L && !payerNameOrId.isNullOrBlank()) {
            require(userSharePaisa <= externalToRecord) { "Your share cannot exceed the external payment" }
            val personId = if (isExistingPersonId) payerNameOrId else getOrCreatePerson(payerNameOrId)
            val person = requireNotNull(db.personDao().findById(personId))
            val system = ensureSystemLedgerIds(now)
            val postings = PostingEngine.forExpenseFundedByPerson(
                personPayableLedgerId = person.payableLedgerAccountId,
                amountPaisa = userSharePaisa,
                categoryId = cycle.categoryId,
                system = system,
                currencyCode = cycle.currencyCode,
            )
            persistPostedJournal(
                type = TransactionType.IOU_RECEIVED,
                entryKind = EntryKind.BUSINESS,
                accountId = null,
                counterAccountId = null,
                amountPaisa = userSharePaisa,
                feePaisa = 0L,
                feeTreatment = FeeTreatment.NONE,
                currencyCode = cycle.currencyCode,
                categoryId = cycle.categoryId,
                personId = person.id,
                personName = person.displayName,
                merchant = bill.name,
                note = note?.trim()?.takeIf { it.isNotEmpty() } ?: "${person.displayName} paid ${bill.name} (your share)",
                needsNote = false,
                source = TransactionSource.MANUAL,
                rawMessageId = null,
                externalRefScope = null,
                externalRefId = null,
                occurredAtEpochMs = occurredAtEpochMs,
                commandId = commandId,
                isSandbox = false,
                postings = postings,
                billLink = BillJournalLinkEntity(
                    transactionId = "",
                    cycleId = cycle.id,
                    shareId = null,
                    role = BillJournalRole.DIRECT_EXTERNAL_SETTLEMENT.name,
                    operationGroupId = idGenerator.nextId(),
                    createdAtEpochMs = now,
                ),
                now = now,
            )
        }
    }

    suspend fun skipBillCycle(cycleId: String, skipped: Boolean) = db.withTransaction {
        val cycle = requireNotNull(db.billDao().findCycleById(cycleId)) { "Bill cycle not found" }
        if (skipped) {
            val paid = db.billDao().sumActiveLinkedAmountByRole(cycle.id, BillJournalRole.PROVIDER_PAYMENT.name)
            val clearingBal = db.billDao().getClearingBalancePaisa(cycle.clearingLedgerAccountId)
            require(paid == 0L && cycle.externalDirectPaidPaisa == 0L && clearingBal == 0L) {
                "Refund or undo recorded money on this bill before skipping it"
            }
        }
        val now = clock.nowEpochMs()
        db.billDao().updateCycle(
            cycle.copy(
                skippedAtEpochMs = if (skipped) now else null,
                updatedAtEpochMs = now,
                revision = cycle.revision + 1L,
            ),
        )
    }

    private suspend fun insertPostingEntities(
        transactionId: String,
        postings: List<PostingLine>,
        occurredAtEpochMs: Long,
    ) {
        db.transactionDao().insertPostings(
            postings.map { line ->
                PostingEntity(
                    transactionId = transactionId,
                    lineOrdinal = line.lineOrdinal,
                    ledgerAccountId = line.ledgerAccountId,
                    signedPaisa = line.signedPaisa,
                    currencyCode = line.currencyCode,
                    component = line.component.name,
                    categoryId = line.categoryId,
                    occurredAtEpochMs = occurredAtEpochMs,
                )
            },
        )
    }

    suspend fun recordBankBalanceObservation(
        accountId: String,
        reportedBalancePaisa: Long,
        effectiveAtEpochMs: Long,
        balanceKind: BalanceKind = BalanceKind.AVAILABLE,
        rawEventId: String? = null,
        source: String = "SMS",
    ) = db.withTransaction {
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val now = clock.nowEpochMs()
        db.accountDao().insertBalanceObservation(
            AccountBalanceObservationEntity(
                id = idGenerator.nextId(),
                accountId = account.id,
                reportedBalancePaisa = reportedBalancePaisa,
                balanceKind = balanceKind.name,
                effectiveAtEpochMs = effectiveAtEpochMs,
                capturedAtEpochMs = now,
                rawEventId = rawEventId,
                source = source,
            ),
        )
        val latestTime = account.lastBankReportedBalanceAtEpochMs ?: Long.MIN_VALUE
        if (effectiveAtEpochMs >= latestTime) {
            db.accountDao().update(
                account.copy(
                    lastBankReportedBalancePaisa = reportedBalancePaisa,
                    lastBankReportedBalanceAtEpochMs = effectiveAtEpochMs,
                    lastBankReportCapturedAtEpochMs = now,
                    lastBankReportedBalanceKind = balanceKind.name,
                    lastBankReportRawEventId = rawEventId,
                    updatedAtEpochMs = now,
                    revision = account.revision + 1L,
                ),
            )
        }
    }

    suspend fun reconcileAccountBalance(
        accountId: String,
        targetBalancePaisa: Long,
        note: String = "Balance reconciliation adjustment",
        commandId: String = idGenerator.nextId(),
    ): String? = db.withTransaction {
        // Check idempotency BEFORE computing delta
        db.transactionDao().findByCommandId(commandId)?.let { return@withTransaction it.id }

        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val current = db.accountDao().getAccountBalancePaisa(accountId)
        val delta = Math.subtractExact(targetBalancePaisa, current)
        if (delta == 0L) return@withTransaction null

        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val postings = PostingEngine.forBalanceAdjustment(
            accountLedgerId = account.ledgerAccountId,
            signedAccountDeltaPaisa = delta,
            system = system,
            currencyCode = account.currencyCode,
        )
        persistPostedJournal(
            type = null,
            entryKind = EntryKind.ADJUSTMENT,
            accountId = account.id,
            counterAccountId = null,
            amountPaisa = kotlin.math.abs(delta),
            feePaisa = 0L,
            feeTreatment = FeeTreatment.NONE,
            currencyCode = account.currencyCode,
            categoryId = null,
            personId = null,
            personName = null,
            merchant = null,
            note = note,
            needsNote = false,
            source = TransactionSource.MANUAL,
            rawMessageId = null,
            externalRefScope = null,
            externalRefId = null,
            occurredAtEpochMs = now,
            commandId = commandId,
            isSandbox = false,
            postings = postings,
            now = now,
        )
    }

    private suspend fun createAccountInternal(
        name: String,
        kind: AccountKind,
        openingBalancePaisa: Long,
        providerLabel: String? = null,
        institutionCode: String? = null,
        maskedIdentifier: String? = null,
        colorToken: String,
        iconToken: String,
        sortOrder: Int,
        now: Long,
    ): String {
        val system = ensureSystemLedgerIds(now)
        val bookClass = if (kind == AccountKind.CARD) BookClass.LIABILITY else BookClass.ASSET
        val ledgerAccountId = idGenerator.nextId()
        val accountId = idGenerator.nextId()

        db.ledgerAccountDao().insert(
            LedgerAccountEntity(
                id = ledgerAccountId,
                name = name,
                bookClass = bookClass.name,
                currencyCode = Money.DEFAULT_CURRENCY,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
                originDeviceId = deviceId,
            ),
        )

        db.accountDao().insert(
            AccountEntity(
                id = accountId,
                ledgerAccountId = ledgerAccountId,
                name = name,
                kind = kind.name,
                providerLabel = providerLabel,
                currencyCode = Money.DEFAULT_CURRENCY,
                openingBalancePaisa = openingBalancePaisa,
                openingBalanceAsOfEpochMs = now,
                openingTransactionId = null,
                institutionCode = institutionCode,
                maskedIdentifier = maskedIdentifier,
                colorToken = colorToken,
                iconToken = iconToken,
                sortOrder = sortOrder,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
                originDeviceId = deviceId,
            ),
        )

        if (openingBalancePaisa != 0L) {
            val postings = PostingEngine.forOpeningBalance(
                accountLedgerId = ledgerAccountId,
                bookClass = bookClass,
                openingAmountPaisa = openingBalancePaisa,
                system = system,
                currencyCode = Money.DEFAULT_CURRENCY,
            )
            val openingTxnId = persistPostedJournal(
                type = null,
                entryKind = EntryKind.OPENING,
                accountId = accountId,
                counterAccountId = null,
                amountPaisa = kotlin.math.abs(openingBalancePaisa),
                feePaisa = 0L,
                feeTreatment = FeeTreatment.NONE,
                currencyCode = Money.DEFAULT_CURRENCY,
                categoryId = null,
                personId = null,
                personName = null,
                merchant = null,
                note = "Starting balance for $name",
                needsNote = false,
                source = TransactionSource.MANUAL,
                rawMessageId = null,
                externalRefScope = null,
                externalRefId = null,
                occurredAtEpochMs = now,
                commandId = idGenerator.nextId(),
                isSandbox = false,
                postings = postings,
                now = now,
            )
            val createdAccount = requireNotNull(db.accountDao().findById(accountId))
            db.accountDao().update(createdAccount.copy(openingTransactionId = openingTxnId))
        }
        return accountId
    }

    private suspend fun ensureSystemLedgerIds(now: Long): SystemLedgerIds {
        suspend fun ensure(role: SystemLedgerRole, name: String, bookClass: BookClass): String {
            db.ledgerAccountDao().findBySystemRole(role.name)?.let { return it.id }
            val id = "sys_${role.name.lowercase()}"
            db.ledgerAccountDao().insert(
                LedgerAccountEntity(
                    id = id,
                    name = name,
                    bookClass = bookClass.name,
                    currencyCode = Money.DEFAULT_CURRENCY,
                    systemRole = role.name,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now,
                    originDeviceId = deviceId,
                ),
            )
            return id
        }
        return SystemLedgerIds(
            incomeLedgerId = ensure(SystemLedgerRole.INCOME_ROOT, "Income", BookClass.INCOME),
            expenseLedgerId = ensure(SystemLedgerRole.EXPENSE_ROOT, "Expenses", BookClass.EXPENSE),
            feesExpenseLedgerId = ensure(SystemLedgerRole.FEES_EXPENSE, "Bank Fees & Charges", BookClass.EXPENSE),
            openingEquityLedgerId = ensure(SystemLedgerRole.OPENING_EQUITY, "Opening Balances Equity", BookClass.EQUITY),
            adjustmentEquityLedgerId = ensure(SystemLedgerRole.ADJUSTMENT_EQUITY, "Balance Adjustments", BookClass.EQUITY),
        )
    }

    private suspend fun persistPostedJournal(
        type: TransactionType?,
        entryKind: EntryKind,
        accountId: String?,
        counterAccountId: String?,
        amountPaisa: Long,
        feePaisa: Long,
        feeTreatment: FeeTreatment,
        currencyCode: String,
        categoryId: String?,
        personId: String?,
        personName: String?,
        merchant: String?,
        note: String?,
        needsNote: Boolean,
        source: TransactionSource,
        rawMessageId: String?,
        externalRefScope: String?,
        externalRefId: String?,
        occurredAtEpochMs: Long,
        commandId: String,
        isSandbox: Boolean,
        postings: List<PostingLine>,
        now: Long,
        relatedTransactionId: String? = null,
        allocations: List<Pair<String, Long>> = emptyList(),
        billLink: BillJournalLinkEntity? = null,
    ): String {
        val txnId = idGenerator.nextId()
        val draft = TransactionEntity(
            id = txnId,
            type = type?.name,
            entryKind = entryKind.name,
            ledgerState = LedgerState.DRAFT.name,
            accountId = accountId,
            counterAccountId = counterAccountId,
            amountPaisa = amountPaisa,
            feePaisa = feePaisa,
            feeTreatment = feeTreatment.name,
            currencyCode = currencyCode,
            categoryId = categoryId,
            personId = personId,
            personName = personName,
            merchant = merchant,
            note = note,
            needsNote = needsNote,
            isSandbox = isSandbox,
            source = source.name,
            rawMessageId = rawMessageId,
            externalRefScope = externalRefScope,
            externalRefId = externalRefId,
            occurredAtEpochMs = occurredAtEpochMs,
            relatedTransactionId = relatedTransactionId,
            commandId = commandId,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            originDeviceId = deviceId,
        )
        db.transactionDao().insertTransaction(draft)

        insertPostingEntities(txnId, postings, occurredAtEpochMs)

        // Insert IOU allocations and bill links while transaction is DRAFT so v2 triggers pass cleanly
        for ((originId, allocated) in allocations) {
            db.transactionDao().insertIouAllocation(
                IouAllocationEntity(
                    settlementTransactionId = txnId,
                    originTransactionId = originId,
                    allocatedPrincipalPaisa = allocated,
                ),
            )
        }
        if (billLink != null) {
            db.billDao().insertJournalLink(billLink.copy(transactionId = txnId))
        }

        val posted = draft.copy(ledgerState = LedgerState.POSTED.name)
        db.transactionDao().updateTransaction(posted)

        if (!isSandbox) {
            recordRevisionAndOutbox(posted, action = "CREATE", actorSource = source.name, now = now)
        }
        return txnId
    }

    private suspend fun recordRevisionAndOutbox(
        txn: TransactionEntity,
        action: String,
        actorSource: String,
        now: Long,
    ) {
        val postings = db.transactionDao().findPostingsForTransaction(txn.id).map { p ->
            OutboxPostingDto(
                lineOrdinal = p.lineOrdinal,
                ledgerAccountId = p.ledgerAccountId,
                signedPaisa = p.signedPaisa.toString(),
                currencyCode = p.currencyCode,
                component = p.component,
                categoryId = p.categoryId,
            )
        }
        val payload = json.encodeToString(
            OutboxTransactionSnapshot(
                id = txn.id,
                type = txn.type,
                entryKind = txn.entryKind,
                accountId = txn.accountId,
                counterAccountId = txn.counterAccountId,
                amountPaisa = txn.amountPaisa.toString(),
                feePaisa = txn.feePaisa.toString(),
                feeTreatment = txn.feeTreatment,
                currencyCode = txn.currencyCode,
                categoryId = txn.categoryId,
                personId = txn.personId,
                merchant = txn.merchant,
                note = txn.note,
                needsNote = txn.needsNote,
                occurredAtEpochMs = txn.occurredAtEpochMs,
                deletedAtEpochMs = txn.deletedAtEpochMs,
                revision = txn.revision,
                postings = postings,
            ),
        )
        db.transactionDao().insertRevision(
            TransactionRevisionEntity(
                id = idGenerator.nextId(),
                transactionId = txn.id,
                revision = txn.revision,
                action = action,
                actorSource = actorSource,
                snapshotJson = payload,
                createdAtEpochMs = now,
            ),
        )
        db.syncOutboxDao().insert(
            SyncOutboxEntity(
                mutationId = idGenerator.nextId(),
                aggregateType = "TRANSACTION",
                aggregateId = txn.id,
                aggregateRevision = txn.revision,
                operation = action,
                payloadJson = payload,
                state = SyncOutboxState.WAITING_FOR_GATEWAY.name,
                originDeviceId = deviceId,
                createdAtEpochMs = now,
            ),
        )
    }

    private fun escapeLike(raw: String): String =
        raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}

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
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.entity.IouAllocationEntity
import pk.nagare.core.database.entity.LedgerAccountEntity
import pk.nagare.core.database.entity.PersonEntity
import pk.nagare.core.database.entity.PostingEntity
import pk.nagare.core.database.entity.SyncOutboxEntity
import pk.nagare.core.database.entity.TransactionEntity
import pk.nagare.core.database.entity.TransactionRevisionEntity
import pk.nagare.core.ledger.PostingEngine
import pk.nagare.core.ledger.PostingLine
import pk.nagare.core.ledger.SystemLedgerIds
import pk.nagare.core.model.AccountKind
import pk.nagare.core.model.BalanceKind
import pk.nagare.core.model.BookClass
import pk.nagare.core.model.CategoryKind
import pk.nagare.core.model.Clock
import pk.nagare.core.model.EntryKind
import pk.nagare.core.model.FeeTreatment
import pk.nagare.core.model.IdGenerator
import pk.nagare.core.model.LedgerState
import pk.nagare.core.model.Money
import pk.nagare.core.model.SyncOutboxState
import pk.nagare.core.model.SystemClock
import pk.nagare.core.model.SystemLedgerRole
import pk.nagare.core.model.TransactionSource
import pk.nagare.core.model.TransactionType
import pk.nagare.core.model.UlidGenerator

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
    val accountId: String,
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

    fun observeTransactions(
        accountId: String? = null,
        type: String? = null,
        categoryId: String? = null,
        personId: String? = null,
        needsNoteOnly: Boolean = false,
        includeAdjustments: Boolean = false,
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
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        escapedSearchQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }?.let(::escapeLike),
        limit = limit,
    ).distinctUntilChanged()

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
        institutionCode: String? = null,
        maskedIdentifier: String? = null,
        colorToken: String = "cyan",
        iconToken: String = "wallet",
    ): String = db.withTransaction {
        require(name.isNotBlank()) { "Account name cannot be blank" }
        val now = clock.nowEpochMs()
        val sortOrder = db.accountDao().countAllNotDeleted()
        createAccountInternal(
            name = name.trim(),
            kind = kind,
            openingBalancePaisa = openingBalancePaisa,
            institutionCode = institutionCode?.trim()?.takeIf { it.isNotEmpty() },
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
        institutionCode: String? = null,
        maskedIdentifier: String? = null,
        colorToken: String? = null,
    ) = db.withTransaction {
        require(name.isNotBlank()) { "Account name cannot be blank" }
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
        val ledgerAccount = requireNotNull(db.ledgerAccountDao().findById(account.ledgerAccountId))
        val now = clock.nowEpochMs()
        val trimmedName = name.trim()
        db.ledgerAccountDao().update(
            ledgerAccount.copy(name = trimmedName, updatedAtEpochMs = now, revision = ledgerAccount.revision + 1L),
        )
        db.accountDao().update(
            account.copy(
                name = trimmedName,
                institutionCode = institutionCode?.trim()?.takeIf { it.isNotEmpty() },
                maskedIdentifier = maskedIdentifier?.trim()?.takeIf { it.isNotEmpty() },
                colorToken = colorToken ?: account.colorToken,
                updatedAtEpochMs = now,
                revision = account.revision + 1L,
            ),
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
            now = now,
        )

        for ((originId, allocated) in allocations) {
            db.transactionDao().insertIouAllocation(
                IouAllocationEntity(
                    settlementTransactionId = settlementId,
                    originTransactionId = originId,
                    allocatedPrincipalPaisa = allocated,
                ),
            )
        }
        settlementId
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

    suspend fun softDeleteTransaction(transactionId: String) = db.withTransaction {
        val existing = requireNotNull(db.transactionDao().findById(transactionId)) {
            "Transaction not found: $transactionId"
        }
        if (existing.deletedAtEpochMs != null) return@withTransaction
        if (existing.type == TransactionType.IOU_GIVEN.name || existing.type == TransactionType.IOU_RECEIVED.name) {
            val settled = db.transactionDao().getAllocatedIouPrincipalPaisa(existing.id)
            require(settled == 0L) {
                "Cannot delete an IOU that already has active settlements ($settled paisa settled)"
            }
        }
        val now = clock.nowEpochMs()
        val updated = existing.copy(
            deletedAtEpochMs = now,
            updatedAtEpochMs = now,
            revision = existing.revision + 1L,
        )
        db.transactionDao().updateTransaction(updated)
        recordRevisionAndOutbox(updated, action = "SOFT_DELETE", actorSource = TransactionSource.MANUAL.name, now = now)
    }

    suspend fun restoreTransaction(transactionId: String) = db.withTransaction {
        val existing = requireNotNull(db.transactionDao().findById(transactionId)) {
            "Transaction not found: $transactionId"
        }
        if (existing.deletedAtEpochMs == null) return@withTransaction
        if (existing.type == TransactionType.IOU_SETTLEMENT.name) {
            val allocations = db.transactionDao().findIouAllocationsForSettlement(existing.id)
            for (alloc in allocations) {
                val origin = requireNotNull(db.transactionDao().findById(alloc.originTransactionId))
                require(origin.deletedAtEpochMs == null) {
                    "Cannot restore settlement whose originating IOU is deleted"
                }
                val currentlySettled = db.transactionDao().getAllocatedIouPrincipalPaisa(origin.id)
                require(currentlySettled + alloc.allocatedPrincipalPaisa <= origin.amountPaisa) {
                    "Restoring settlement would over-settle originating IOU"
                }
            }
        }
        val now = clock.nowEpochMs()
        val updated = existing.copy(
            deletedAtEpochMs = null,
            updatedAtEpochMs = now,
            revision = existing.revision + 1L,
        )
        db.transactionDao().updateTransaction(updated)
        recordRevisionAndOutbox(updated, action = "RESTORE", actorSource = TransactionSource.MANUAL.name, now = now)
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
                note = "Opening balance for $name",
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
        accountId: String,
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
            commandId = commandId,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            originDeviceId = deviceId,
        )
        db.transactionDao().insertTransaction(draft)

        db.transactionDao().insertPostings(
            postings.map { line ->
                PostingEntity(
                    transactionId = txnId,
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

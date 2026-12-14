package pk.nagare.core.database.repository

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pk.nagare.core.database.NagareDatabase
import pk.nagare.core.database.dao.AccountWithBalanceRow
import pk.nagare.core.database.dao.CategoryTotalRow
import pk.nagare.core.database.dao.PeriodFlowTotalsRow
import pk.nagare.core.database.dao.PersonBalanceRow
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
private data class OutboxTransactionSnapshot(
    val id: String,
    val type: String?,
    val entryKind: String,
    val accountId: String,
    val counterAccountId: String?,
    val amountPaisa: String, // decimal string to stay JS-safe for future Cloudflare Workers
    val feePaisa: String,
    val currencyCode: String,
    val categoryId: String?,
    val personId: String?,
    val merchant: String?,
    val note: String?,
    val needsNote: Boolean,
    val occurredAtEpochMs: Long,
    val deletedAtEpochMs: Long?,
    val revision: Long,
)

/**
 * Single atomic command & query boundary for Nagare's double-entry ledger.
 * Every financial write executes inside one Room transaction: validates invariants,
 * generates balanced postings, appends audit revision, and enqueues a SyncOutbox entry.
 */
class NagareLedgerRepository(
    private val db: NagareDatabase,
    private val clock: Clock = SystemClock,
    private val idGenerator: IdGenerator = UlidGenerator(clock),
    private val deviceId: String = "local-android",
) {
    private val json = Json { encodeDefaults = true }

    fun observeAccountsWithBalances(includeArchived: Boolean = false): Flow<List<AccountWithBalanceRow>> =
        db.accountDao().observeAccountsWithBalances(includeArchived)

    fun observeTotalLiquidPaisa(): Flow<Long> = db.accountDao().observeTotalLiquidPaisa()

    fun observeActiveCategories(): Flow<List<CategoryEntity>> = db.categoryDao().observeActiveCategories()

    fun observeActivePeople(): Flow<List<PersonEntity>> = db.personDao().observeActivePeople()

    fun observePeopleBalances(): Flow<List<PersonBalanceRow>> = db.personDao().observePeopleBalances()

    fun observeNeedsNoteCount(): Flow<Int> = db.transactionDao().observeNeedsNoteCount()

    fun observeTransactions(
        accountId: String? = null,
        type: String? = null,
        categoryId: String? = null,
        personId: String? = null,
        needsNoteOnly: Boolean = false,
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
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        searchQuery = searchQuery,
        limit = limit,
    )

    fun observePeriodFlowTotals(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
    ): Flow<PeriodFlowTotalsRow> = db.transactionDao().observePeriodFlowTotals(
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        accountId = accountId,
    )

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
    )

    /**
     * Idempotently ensures system ledger roots, starter categories, and starter Pakistani accounts exist.
     */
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
                    CategoryEntity("cat_fees", "Bank Fees & Tax", null, CategoryKind.EXPENSE.name, "amber", "receipt", 8, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_other_exp", "Other Expense", null, CategoryKind.EXPENSE.name, "slate", "category", 9, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_salary", "Salary", null, CategoryKind.INCOME.name, "emerald", "payments", 10, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_freelance", "Freelance & Work", null, CategoryKind.INCOME.name, "cyan", "work", 11, false, now, now, null, 1L, deviceId),
                    CategoryEntity("cat_other_inc", "Other Inflow", null, CategoryKind.INCOME.name, "teal", "savings", 12, false, now, now, null, 1L, deviceId),
                )
                db.categoryDao().insertAll(starterCategories)
            }

            if (db.accountDao().countActive() == 0) {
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
        val sortOrder = db.accountDao().countActive()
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
        feeTreatment: FeeTreatment = FeeTreatment.NONE,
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
            feeTreatment = if (feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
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
    }

    /**
     * Settles open IOU principal FIFO against originating IOUs, enforcing that
     * settlements never exceed outstanding principal.
     */
    suspend fun recordIouSettlement(
        accountId: String,
        personId: String,
        amountPaisa: Long,
        receivingRepayment: Boolean,
        feePaisa: Long = 0L,
        note: String? = null,
        occurredAtEpochMs: Long = clock.nowEpochMs(),
        commandId: String = idGenerator.nextId(),
    ): String = db.withTransaction {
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
            feePaisa = if (receivingRepayment) 0L else feePaisa,
            system = system,
            currencyCode = account.currencyCode,
        )

        val settlementId = persistPostedJournal(
            type = TransactionType.IOU_SETTLEMENT,
            entryKind = EntryKind.BUSINESS,
            accountId = account.id,
            counterAccountId = null,
            amountPaisa = amountPaisa,
            feePaisa = if (receivingRepayment) 0L else feePaisa,
            feeTreatment = if (!receivingRepayment && feePaisa > 0L) FeeTreatment.ADDED_TO_SOURCE else FeeTreatment.NONE,
            currencyCode = account.currencyCode,
            categoryId = null,
            personId = person.id,
            personName = person.displayName,
            merchant = null,
            note = note?.trim()?.takeIf { it.isNotEmpty() } ?: "Settlement with ${person.displayName}",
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
     * Updates note/category metadata without touching balances or postings.
     */
    suspend fun updateTransactionNote(
        transactionId: String,
        note: String?,
        categoryId: String? = null,
        clearNeedsNote: Boolean = true,
    ) = db.withTransaction {
        val existing = requireNotNull(db.transactionDao().findById(transactionId)) {
            "Transaction not found: $transactionId"
        }
        val now = clock.nowEpochMs()
        val updated = existing.copy(
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            categoryId = categoryId ?: existing.categoryId,
            needsNote = if (clearNeedsNote) false else existing.needsNote,
            updatedAtEpochMs = now,
            revision = existing.revision + 1L,
        )
        db.transactionDao().updateTransaction(updated)
        recordRevisionAndOutbox(updated, action = "UPDATE_NOTE", actorSource = TransactionSource.MANUAL.name, now = now)
    }

    /**
     * Soft-deletes a transaction while preserving balanced postings & audit history (supports 4s Undo).
     */
    suspend fun softDeleteTransaction(transactionId: String) = db.withTransaction {
        val existing = requireNotNull(db.transactionDao().findById(transactionId)) {
            "Transaction not found: $transactionId"
        }
        if (existing.deletedAtEpochMs != null) return@withTransaction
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
        val now = clock.nowEpochMs()
        val updated = existing.copy(
            deletedAtEpochMs = null,
            updatedAtEpochMs = now,
            revision = existing.revision + 1L,
        )
        db.transactionDao().updateTransaction(updated)
        recordRevisionAndOutbox(updated, action = "RESTORE", actorSource = TransactionSource.MANUAL.name, now = now)
    }

    /**
     * Records a bank-reported balance from SMS and caches the newest observation on the account.
     */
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
        // Delayed/out-of-order SMS must not overwrite a newer balance report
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

    /**
     * Reconciles an account to a target balance by posting a balanced ADJUSTMENT journal.
     */
    suspend fun reconcileAccountBalance(
        accountId: String,
        targetBalancePaisa: Long,
        note: String = "Balance reconciliation adjustment",
        commandId: String = idGenerator.nextId(),
    ): String? = db.withTransaction {
        val current = db.accountDao().getAccountBalancePaisa(accountId)
        val delta = Math.subtractExact(targetBalancePaisa, current)
        if (delta == 0L) return@withTransaction null

        val now = clock.nowEpochMs()
        val system = ensureSystemLedgerIds(now)
        val account = requireNotNull(db.accountDao().findById(accountId)) { "Account not found: $accountId" }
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

        var openingTxnId: String? = null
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
            openingTxnId = persistPostedJournal(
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
        // 1. Insert DRAFT header (enforced by SQLite trigger)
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

        // 2. Insert balanced posting lines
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

        // 3. Transition DRAFT -> POSTED (verified by SQLite balance trigger!)
        val posted = draft.copy(ledgerState = LedgerState.POSTED.name)
        db.transactionDao().updateTransaction(posted)

        // 4. Append audit revision & persistent SyncOutbox mutation in same transaction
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
        val payload = json.encodeToString(
            OutboxTransactionSnapshot(
                id = txn.id,
                type = txn.type,
                entryKind = txn.entryKind,
                accountId = txn.accountId,
                counterAccountId = txn.counterAccountId,
                amountPaisa = txn.amountPaisa.toString(),
                feePaisa = txn.feePaisa.toString(),
                currencyCode = txn.currencyCode,
                categoryId = txn.categoryId,
                personId = txn.personId,
                merchant = txn.merchant,
                note = txn.note,
                needsNote = txn.needsNote,
                occurredAtEpochMs = txn.occurredAtEpochMs,
                deletedAtEpochMs = txn.deletedAtEpochMs,
                revision = txn.revision,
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
}

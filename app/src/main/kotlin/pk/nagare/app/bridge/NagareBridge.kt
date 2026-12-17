package pk.nagare.app.bridge

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.IOException
import pk.nagare.app.app.AppContainer
import pk.nagare.app.data.CloudBackupConfig
import pk.nagare.app.data.ThemeMode
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.feature.ledger.CsvExporter
import pk.nagare.app.feature.settings.BackupManager
import pk.nagare.app.feature.settings.BackupPreview
import pk.nagare.app.feature.settings.NagareBackupSnapshot
import pk.nagare.app.platform.capture.CaptureOutcome
import pk.nagare.app.platform.cloud.CloudBackupMetadata
import pk.nagare.app.platform.cloud.CloudBackupRunOutcome
import pk.nagare.app.platform.cloud.CloudConnectionProbeResult
import pk.nagare.app.platform.cloud.CloudHttpResult
import pk.nagare.app.platform.cloud.CloudRestoreFetchOutcome
import pk.nagare.app.platform.cloud.CloudUsageResponse
import pk.nagare.app.platform.sms.BackfillScanSummary
import pk.nagare.app.platform.sms.SmsInboxBackfillScanner
import pk.nagare.core.sync.NagareBackupCrypto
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
import pk.nagare.core.database.entity.BillEntity
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.entity.IouInstallmentEntity
import pk.nagare.core.database.entity.IouPlanEntity
import pk.nagare.core.database.entity.PersonEntity
import pk.nagare.core.database.entity.PersonNoteEntity
import pk.nagare.core.database.entity.SmsRuleEntity
import pk.nagare.core.database.repository.InitialAccountSetupItem
import pk.nagare.core.model.AccountKind
import pk.nagare.core.model.BillAmountMode
import pk.nagare.core.model.BillKind
import pk.nagare.core.model.BookClass
import pk.nagare.core.model.CaptureSource
import pk.nagare.core.model.FeeTreatment
import pk.nagare.core.model.NumberGroupingStyle
import pk.nagare.core.model.RecurrenceUnit
import pk.nagare.core.model.TransactionSource
import pk.nagare.core.model.TransactionType
import pk.nagare.core.model.UlidGenerator
import pk.nagare.core.sms.CustomRuleSpec
import pk.nagare.core.sms.PakistaniSmsParser
import pk.nagare.core.sms.ProviderCode
import pk.nagare.core.sms.RawSmsInput
import pk.nagare.core.sms.SmsParseResult

/**
 * Clean, zero-Compose Java interop facade bridging our tested double-entry Room ledger
 * and Pakistani SMS engine directly to native Java Android Views via LiveData & callbacks.
 */
data class OnboardingUiState(
    val ready: Boolean = false,
    val shouldAutoShowSheet: Boolean = false,
    val showHomePromptCard: Boolean = false,
)

class NagareBridge(private val container: AppContainer) {

    fun interface ResultCallback<T> {
        fun onResult(value: T)
    }

    fun interface ErrorCallback {
        fun onError(message: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val repo get() = container.ledgerRepository
    private val db get() = container.database
    private val scope get() = container.appScope

    private fun <T> runAsync(
        block: suspend () -> T,
        onSuccess: ResultCallback<T>?,
        onError: ErrorCallback?,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val res = block()
                if (onSuccess != null) {
                    mainHandler.post { onSuccess.onResult(res) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e("NagareBridge", "Async ledger/cloud operation failed", t)
                val msg = mapErrorForUser(t)
                if (onError != null) {
                    mainHandler.post { onError.onError(msg) }
                }
            }
        }
    }

    private fun mapErrorForUser(t: Throwable): String {
        val raw = t.message?.trim().orEmpty()
        return when (t) {
            is SQLiteException -> "Couldn't save that change. Please check your entries and try again."
            is SerializationException -> "That backup file isn't readable. Make sure you picked the right file."
            is IOException -> {
                if (raw.contains("ENOSPC", ignoreCase = true) || raw.contains("No space", ignoreCase = true)) {
                    "Your phone storage is full. Free up some space and try again."
                } else {
                    "Couldn't read or save right now. Please try again."
                }
            }
            is IllegalArgumentException, is IllegalStateException -> {
                if (raw.contains("Backup", ignoreCase = true) || raw.contains("snapshot", ignoreCase = true) ||
                    raw.contains("Duplicate ", ignoreCase = true) || raw.contains("dangling", ignoreCase = true) ||
                    raw.contains("posting", ignoreCase = true) || raw.contains("ledgerAccountId", ignoreCase = true) ||
                    raw.contains("unbalanced", ignoreCase = true)
                ) {
                    "This backup couldn't be read. Please choose another backup."
                } else if (raw.isEmpty() || raw.contains("SQL", ignoreCase = true) || raw.contains("schema", ignoreCase = true) ||
                    raw.contains("Check failed", ignoreCase = true)
                ) {
                    "Couldn't complete that action. Please check your entries and try again."
                } else {
                    raw
                }
            }
            else -> "Something went wrong. Please try again."
        }
    }

    // ==================== REACTIVE LIVEDATA OBSERVERS ====================

    fun observePreferences(): LiveData<UserPreferences> =
        container.userPreferencesRepository.preferences.asLiveData()

    fun observeOnboardingState(): LiveData<OnboardingUiState> =
        combine(
            container.isSeeded,
            container.userPreferencesRepository.preferences,
            repo.observeHasAnyLedgerActivity().distinctUntilChanged(),
        ) { seeded, prefs, hasActivity ->
            if (!seeded) {
                OnboardingUiState(ready = false)
            } else if (hasActivity) {
                if (!prefs.onboardingCompleted) {
                    container.appScope.launch(Dispatchers.IO) {
                        runCatching { container.userPreferencesRepository.setOnboardingCompleted(true) }
                    }
                }
                OnboardingUiState(
                    ready = true,
                    shouldAutoShowSheet = false,
                    showHomePromptCard = false,
                )
            } else {
                OnboardingUiState(
                    ready = true,
                    shouldAutoShowSheet = !prefs.onboardingCompleted && !prefs.onboardingAutoPrompted,
                    showHomePromptCard = !prefs.onboardingCompleted,
                )
            }
        }.distinctUntilChanged().asLiveData()

    fun observeNonOpeningTransactionCountForAccount(accountId: String): LiveData<Int> =
        repo.observeNonOpeningTransactionCountForAccount(accountId).distinctUntilChanged().asLiveData()

    fun markOnboardingAutoPrompted() {
        container.appScope.launch(Dispatchers.IO) {
            runCatching { container.userPreferencesRepository.setOnboardingAutoPrompted(true) }
        }
    }

    fun markOnboardingCompleted() {
        container.appScope.launch(Dispatchers.IO) {
            runCatching { container.userPreferencesRepository.setOnboardingCompleted(true) }
        }
    }

    fun applyInitialSetup(
        items: List<InitialAccountSetupItem>,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.applyInitialSetup(items)
                container.userPreferencesRepository.setOnboardingCompleted(true)
            },
            onSuccess,
            onError,
        )
    }

    fun observeCloudBackupConfig(): LiveData<CloudBackupConfig> =
        container.cloudBackupStore.configFlow.asLiveData()

    fun loadInitialPreferences(onSuccess: ResultCallback<UserPreferences>) {
        runAsync({ container.userPreferencesRepository.preferences.first() }, onSuccess, null)
    }

    fun observeTotalLiquidPaisa(): LiveData<Long> =
        repo.observeTotalLiquidPaisa().asLiveData()

    fun observeAccountsWithBalances(): LiveData<List<AccountWithBalanceRow>> =
        repo.observeAccountsWithBalances(false).asLiveData()

    fun observeAccountsWithBalances(includeArchived: Boolean): LiveData<List<AccountWithBalanceRow>> =
        repo.observeAccountsWithBalances(includeArchived).asLiveData()

    fun observeActiveCategories(): LiveData<List<CategoryEntity>> =
        repo.observeActiveCategories().asLiveData()

    fun observeActivePeople(): LiveData<List<PersonEntity>> =
        repo.observeActivePeople().asLiveData()

    fun observePeopleBalances(): LiveData<List<PersonBalanceRow>> =
        repo.observePeopleBalances().asLiveData()

    fun observeOpenIousWithRemaining(personId: String): LiveData<List<OpenIouRow>> =
        repo.observeOpenIousWithRemaining(personId).asLiveData()

    fun observeNeedsNoteCount(): LiveData<Int> =
        repo.observeNeedsNoteCount().asLiveData()

    fun observeLatestNeedsNoteTransaction(): LiveData<TransactionSummaryRow?> =
        repo.observeLatestNeedsNoteTransaction().asLiveData()

    fun observePeriodFlowTotals(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String?,
    ): LiveData<PeriodFlowTotalsRow> =
        repo.observePeriodFlowTotals(startEpochMs, endExclusiveEpochMs, accountId).asLiveData()

    fun observeDailyFlowBuckets(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String?,
    ): LiveData<List<FlowBucketRow>> =
        repo.observeDailyFlowBuckets(startEpochMs, endExclusiveEpochMs, accountId).asLiveData()

    fun observeMonthlyFlowBuckets(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String?,
    ): LiveData<List<FlowBucketRow>> =
        repo.observeMonthlyFlowBuckets(startEpochMs, endExclusiveEpochMs, accountId).asLiveData()

    fun observeCategoryBreakdown(
        bookClass: BookClass,
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String?,
    ): LiveData<List<CategoryTotalRow>> =
        repo.observeCategoryBreakdown(bookClass, startEpochMs, endExclusiveEpochMs, accountId).asLiveData()

    fun observeTopMerchants(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String?,
        limit: Int,
    ): LiveData<List<MerchantTotalRow>> =
        repo.observeTopMerchants(startEpochMs, endExclusiveEpochMs, accountId, limit).asLiveData()

    fun observeTopPeople(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String?,
        limit: Int,
    ): LiveData<List<PersonPeriodSummaryRow>> =
        repo.observeTopPeople(startEpochMs, endExclusiveEpochMs, accountId, limit).asLiveData()

    fun observeTransactionSummaryById(transactionId: String): LiveData<TransactionSummaryRow?> =
        repo.observeTransactionSummaryById(transactionId).asLiveData()

    fun observeTransactions(
        accountId: String?,
        type: String?,
        categoryId: String?,
        personId: String?,
        needsNoteOnly: Boolean,
        startEpochMs: Long?,
        endExclusiveEpochMs: Long?,
        searchQuery: String?,
        limit: Int,
    ): LiveData<List<TransactionSummaryRow>> = observeTransactionsExtended(
        accountId = accountId,
        type = type,
        categoryId = categoryId,
        personId = personId,
        needsNoteOnly = needsNoteOnly,
        includeAdjustments = false,
        includeInternalAllocations = false,
        startEpochMs = startEpochMs,
        endExclusiveEpochMs = endExclusiveEpochMs,
        searchQuery = searchQuery,
        limit = limit,
    )

    fun observeTransactionsExtended(
        accountId: String?,
        type: String?,
        categoryId: String?,
        personId: String?,
        needsNoteOnly: Boolean,
        includeAdjustments: Boolean,
        includeInternalAllocations: Boolean,
        startEpochMs: Long?,
        endExclusiveEpochMs: Long?,
        searchQuery: String?,
        limit: Int,
    ): LiveData<List<TransactionSummaryRow>> =
        repo.observeTransactions(
            accountId = accountId,
            type = type,
            categoryId = categoryId,
            personId = personId,
            needsNoteOnly = needsNoteOnly,
            includeAdjustments = includeAdjustments,
            includeInternalAllocations = includeInternalAllocations,
            startEpochMs = startEpochMs,
            endExclusiveEpochMs = endExclusiveEpochMs,
            searchQuery = searchQuery,
            limit = limit,
        ).asLiveData()

    fun observePersonNotes(personId: String): LiveData<List<PersonNoteEntity>> =
        repo.observePersonNotes(personId).asLiveData()

    fun observeInstallmentsForPerson(personId: String): LiveData<List<IouInstallmentEntity>> =
        repo.observeInstallmentsForPerson(personId).asLiveData()

    fun observePlansForPerson(personId: String): LiveData<List<IouPlanEntity>> =
        repo.observePlansForPerson(personId).asLiveData()

    fun observePlanByOrigin(originTransactionId: String): LiveData<IouPlanEntity?> =
        repo.observePlanByOrigin(originTransactionId).asLiveData()

    fun observeInstallmentsForOrigin(originTransactionId: String): LiveData<List<IouInstallmentEntity>> =
        repo.observeInstallmentsForOrigin(originTransactionId).asLiveData()

    fun observeBills(includeArchived: Boolean): LiveData<List<BillEntity>> =
        repo.observeBills(includeArchived).asLiveData()

    fun observeBillCycles(
        billId: String?,
        cycleId: String?,
        startEpochDay: Long?,
        endExclusiveEpochDay: Long?,
        includeArchived: Boolean,
    ): LiveData<List<BillCycleSummaryRow>> =
        repo.observeBillCycles(billId, cycleId, startEpochDay, endExclusiveEpochDay, includeArchived).asLiveData()

    fun observeBillShares(cycleId: String): LiveData<List<BillShareDetailRow>> =
        repo.observeBillShares(cycleId).asLiveData()

    fun loadRawSmsBody(rawMessageId: String, onSuccess: ResultCallback<String?>) {
        runAsync({ db.captureDao().findById(rawMessageId)?.rawBody }, onSuccess, null)
    }

    fun ensureBillCyclesAsync() {
        runAsync({ repo.ensureBillCycles() }, null, null)
    }

    fun observeAccountBalanceBefore(ledgerAccountId: String, beforeEpochMs: Long): LiveData<Long> =
        repo.observeAccountBalanceBefore(ledgerAccountId, beforeEpochMs).asLiveData()

    fun observeAccountLedgerEntries(
        ledgerAccountId: String,
        startEpochMs: Long?,
        endExclusiveEpochMs: Long?,
    ): LiveData<List<AccountLedgerEntryRow>> =
        repo.observeAccountLedgerEntries(ledgerAccountId, startEpochMs, endExclusiveEpochMs).asLiveData()

    fun observeSmsRules(): LiveData<List<SmsRuleEntity>> =
        db.captureDao().observeSmsRules().asLiveData()

    fun observeSyncOutboxCount(): LiveData<Int> =
        db.syncOutboxDao().observePendingCount().asLiveData()

    // ==================== PREFERENCES MUTATIONS ====================

    fun setThemeMode(mode: ThemeMode) {
        runAsync({ container.userPreferencesRepository.setThemeMode(mode) }, null, null)
    }

    fun setPrivacyOnLaunch(enabled: Boolean) {
        runAsync({ container.userPreferencesRepository.setPrivacyOnLaunch(enabled) }, null, null)
    }

    fun setGroupingStyle(style: NumberGroupingStyle) {
        runAsync({ container.userPreferencesRepository.setGroupingStyle(style) }, null, null)
    }

    fun setShowZeroDecimalsOnSummary(show: Boolean) {
        runAsync({ container.userPreferencesRepository.setShowZeroDecimalsOnSummary(show) }, null, null)
    }

    // ==================== LEDGER COMMANDS ====================

    fun recordOutflow(
        accountId: String,
        amountPaisa: Long,
        feePaisa: Long,
        categoryId: String?,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordOutflow(
                    accountId = accountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    categoryId = categoryId,
                    note = note,
                    source = TransactionSource.MANUAL,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun recordInflow(
        accountId: String,
        amountPaisa: Long,
        feePaisa: Long,
        categoryId: String?,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordInflow(
                    accountId = accountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    feeTreatment = if (feePaisa > 0L) FeeTreatment.WITHHELD_FROM_DESTINATION else FeeTreatment.NONE,
                    categoryId = categoryId,
                    note = note,
                    source = TransactionSource.MANUAL,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun recordTransfer(
        fromAccountId: String,
        toAccountId: String,
        amountPaisa: Long,
        feePaisa: Long,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordTransfer(
                    fromAccountId = fromAccountId,
                    toAccountId = toAccountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    note = note,
                    source = TransactionSource.MANUAL,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun recordIou(
        accountId: String,
        existingPersonId: String?,
        newPersonName: String?,
        lentByMe: Boolean,
        amountPaisa: Long,
        feePaisa: Long,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                val personId = existingPersonId ?: repo.getOrCreatePerson(newPersonName!!.trim())
                repo.recordIou(
                    accountId = accountId,
                    personId = personId,
                    theyOweMe = lentByMe,
                    amountPaisa = amountPaisa,
                    feePaisa = if (lentByMe) feePaisa else 0L,
                    note = note,
                    source = TransactionSource.MANUAL,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun recordIouSettlement(
        accountId: String,
        personId: String,
        receivingRepayment: Boolean,
        amountPaisa: Long,
        feePaisa: Long,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordIouSettlement(
                    accountId = accountId,
                    personId = personId,
                    receivingRepayment = receivingRepayment,
                    amountPaisa = amountPaisa,
                    feePaisa = if (receivingRepayment) 0L else feePaisa,
                    note = note,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun updateTransactionNote(
        transactionId: String,
        note: String?,
        categoryId: String?,
        updateCategory: Boolean,
        clearNeedsNote: Boolean,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.updateTransactionNote(
                    transactionId = transactionId,
                    note = note,
                    categoryId = categoryId,
                    updateCategory = updateCategory,
                    clearNeedsNote = clearNeedsNote,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun softDeleteTransaction(
        transactionId: String,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.softDeleteTransaction(transactionId) }, onSuccess, onError)
    }

    fun restoreTransaction(
        transactionId: String,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.restoreTransaction(transactionId) }, onSuccess, onError)
    }

    fun recordOutflowWithDate(
        accountId: String,
        amountPaisa: Long,
        feePaisa: Long,
        categoryId: String?,
        note: String?,
        occurredAtEpochMs: Long,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordOutflow(
                    accountId = accountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    categoryId = categoryId,
                    note = note,
                    source = TransactionSource.MANUAL,
                    occurredAtEpochMs = occurredAtEpochMs,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun recordInflowWithDate(
        accountId: String,
        amountPaisa: Long,
        feePaisa: Long,
        categoryId: String?,
        note: String?,
        occurredAtEpochMs: Long,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordInflow(
                    accountId = accountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    feeTreatment = if (feePaisa > 0L) FeeTreatment.WITHHELD_FROM_DESTINATION else FeeTreatment.NONE,
                    categoryId = categoryId,
                    note = note,
                    source = TransactionSource.MANUAL,
                    occurredAtEpochMs = occurredAtEpochMs,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun recordTransferWithDate(
        fromAccountId: String,
        toAccountId: String,
        amountPaisa: Long,
        feePaisa: Long,
        note: String?,
        occurredAtEpochMs: Long,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordTransfer(
                    fromAccountId = fromAccountId,
                    toAccountId = toAccountId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    note = note,
                    source = TransactionSource.MANUAL,
                    occurredAtEpochMs = occurredAtEpochMs,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun recordIouWithPlan(
        accountId: String?,
        existingPersonId: String?,
        newPersonName: String?,
        lentByMe: Boolean,
        nonCashExpense: Boolean,
        categoryId: String?,
        amountPaisa: Long,
        feePaisa: Long,
        note: String?,
        installmentCount: Int?,
        intervalUnit: RecurrenceUnit,
        intervalCount: Int,
        firstDueEpochDay: Long?,
        occurredAtEpochMs: Long,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                val personId = existingPersonId ?: repo.getOrCreatePerson(newPersonName!!.trim())
                repo.recordIouWithPlan(
                    accountId = accountId,
                    personId = personId,
                    amountPaisa = amountPaisa,
                    theyOweMe = lentByMe,
                    nonCashExpense = nonCashExpense,
                    categoryId = categoryId,
                    feePaisa = feePaisa,
                    note = note,
                    installmentCount = installmentCount,
                    intervalUnit = intervalUnit,
                    intervalCount = intervalCount,
                    firstDueEpochDay = firstDueEpochDay,
                    occurredAtEpochMs = occurredAtEpochMs,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun recordIouSettlementTargeted(
        accountId: String?,
        personId: String,
        receivingRepayment: Boolean,
        targetOriginTransactionId: String?,
        offsetWithExpense: Boolean,
        categoryId: String?,
        amountPaisa: Long,
        feePaisa: Long,
        note: String?,
        occurredAtEpochMs: Long,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordIouSettlementTargeted(
                    accountId = accountId,
                    personId = personId,
                    amountPaisa = amountPaisa,
                    receivingRepayment = receivingRepayment,
                    targetOriginTransactionId = targetOriginTransactionId,
                    offsetWithExpense = offsetWithExpense,
                    categoryId = categoryId,
                    feePaisa = feePaisa,
                    note = note,
                    occurredAtEpochMs = occurredAtEpochMs,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun offsetOpposingIous(
        personId: String,
        amountPaisa: Long,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            { repo.offsetOpposingIous(personId, amountPaisa, note, commandId = commandId) },
            onSuccess,
            onError,
        )
    }

    fun editTransaction(
        transactionId: String,
        amountPaisa: Long,
        feePaisa: Long,
        accountId: String?,
        counterAccountId: String?,
        categoryId: String?,
        note: String?,
        occurredAtEpochMs: Long,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.editTransaction(
                    transactionId = transactionId,
                    amountPaisa = amountPaisa,
                    feePaisa = feePaisa,
                    accountId = accountId,
                    counterAccountId = counterAccountId,
                    categoryId = categoryId,
                    note = note,
                    occurredAtEpochMs = occurredAtEpochMs,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun updatePerson(
        personId: String,
        displayName: String,
        phone: String?,
        notes: String?,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.updatePerson(personId, displayName, phone, notes) }, onSuccess, onError)
    }

    fun addPersonNote(
        personId: String,
        body: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.addPersonNote(personId, body) }, onSuccess, onError)
    }

    fun deletePersonNote(
        noteId: String,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.deletePersonNote(noteId) }, onSuccess, onError)
    }

    fun createAccount(
        name: String,
        kind: AccountKind,
        openingBalancePaisa: Long,
        institutionCode: String?,
        maskedIdentifier: String?,
        colorToken: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        createAccountFull(name, kind, null, openingBalancePaisa, institutionCode, maskedIdentifier, colorToken, onSuccess, onError)
    }

    fun createAccountFull(
        name: String,
        kind: AccountKind,
        providerLabel: String?,
        openingBalancePaisa: Long,
        institutionCode: String?,
        maskedIdentifier: String?,
        colorToken: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.createAccount(
                    name = name,
                    kind = kind,
                    openingBalancePaisa = openingBalancePaisa,
                    providerLabel = providerLabel,
                    institutionCode = institutionCode,
                    maskedIdentifier = maskedIdentifier,
                    colorToken = colorToken,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun renameAndReconcileAccount(
        accountId: String,
        newName: String,
        maskedIdentifier: String?,
        targetBalancePaisa: Long?,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.updateAccount(
                    accountId = accountId,
                    name = newName,
                    maskedIdentifier = maskedIdentifier,
                )
                if (targetBalancePaisa != null) {
                    repo.reconcileAccountBalance(accountId, targetBalancePaisa, note = "Balance adjusted")
                }
            },
            onSuccess,
            onError,
        )
    }

    fun updateAccountFull(
        accountId: String,
        newName: String,
        kind: AccountKind,
        providerLabel: String?,
        institutionCode: String?,
        maskedIdentifier: String?,
        colorToken: String,
        targetCurrentBalancePaisa: Long?,
        newOpeningBalancePaisa: Long?,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.updateAccountWithBalance(
                    accountId = accountId,
                    name = newName,
                    kind = kind,
                    providerLabel = providerLabel,
                    institutionCode = institutionCode,
                    maskedIdentifier = maskedIdentifier,
                    colorToken = colorToken,
                    targetCurrentBalancePaisa = targetCurrentBalancePaisa,
                    newOpeningBalancePaisa = newOpeningBalancePaisa,
                )
            },
            onSuccess,
            onError,
        )
    }

    // ==================== BILLS COMMANDS ====================

    fun saveBill(
        billId: String?,
        name: String,
        billKind: BillKind,
        amountMode: BillAmountMode,
        fixedAmountPaisa: Long?,
        estimatedAmountPaisa: Long?,
        categoryId: String,
        defaultAccountId: String?,
        intervalUnit: RecurrenceUnit,
        intervalCount: Int,
        firstDueEpochDay: Long,
        anchorDayOfMonth: Int?,
        reminderDaysBefore: Int,
        isSharedFunded: Boolean,
        defaultContributorsCsv: String?,
        notes: String?,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.saveBill(
                    billId = billId,
                    name = name,
                    billKind = billKind,
                    amountMode = amountMode,
                    fixedAmountPaisa = fixedAmountPaisa,
                    estimatedAmountPaisa = estimatedAmountPaisa,
                    categoryId = categoryId,
                    defaultAccountId = defaultAccountId,
                    intervalUnit = intervalUnit,
                    intervalCount = intervalCount,
                    firstDueEpochDay = firstDueEpochDay,
                    anchorDayOfMonth = anchorDayOfMonth,
                    reminderDaysBefore = reminderDaysBefore,
                    isSharedFunded = isSharedFunded,
                    defaultContributorsCsv = defaultContributorsCsv,
                    notes = notes,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun setBillArchived(
        billId: String,
        archived: Boolean,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.setBillArchived(billId, archived) }, onSuccess, onError)
    }

    fun enterBillAmount(
        cycleId: String,
        amountPaisa: Long,
        note: String?,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.enterBillAmount(cycleId, amountPaisa, note) }, onSuccess, onError)
    }

    fun recordBillContribution(
        cycleId: String,
        personNameOrId: String,
        isExistingPersonId: Boolean,
        accountId: String,
        amountPaisa: Long,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.recordBillContribution(
                    cycleId = cycleId,
                    personNameOrId = personNameOrId,
                    isExistingPersonId = isExistingPersonId,
                    accountId = accountId,
                    amountPaisa = amountPaisa,
                    note = note,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun refundBillSurplus(
        cycleId: String,
        personId: String?,
        accountId: String,
        amountPaisa: Long,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.refundBillSurplus(
                    cycleId = cycleId,
                    personId = personId,
                    accountId = accountId,
                    amountPaisa = amountPaisa,
                    note = note,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun payBillCycle(
        cycleId: String,
        accountId: String,
        payAmountPaisa: Long,
        feePaisa: Long,
        note: String?,
        occurredAtEpochMs: Long,
        commandId: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.payBillCycle(
                    cycleId = cycleId,
                    accountId = accountId,
                    payAmountPaisa = payAmountPaisa,
                    feePaisa = feePaisa,
                    note = note,
                    occurredAtEpochMs = occurredAtEpochMs,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun markBillExternallySettled(
        cycleId: String,
        payerNameOrId: String?,
        isExistingPersonId: Boolean,
        userSharePaisa: Long,
        note: String?,
        commandId: String,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                repo.markBillExternallySettled(
                    cycleId = cycleId,
                    payerNameOrId = payerNameOrId,
                    isExistingPersonId = isExistingPersonId,
                    userSharePaisa = userSharePaisa,
                    note = note,
                    commandId = commandId,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun skipBillCycle(
        cycleId: String,
        skipped: Boolean,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.skipBillCycle(cycleId, skipped) }, onSuccess, onError)
    }

    fun setAccountArchived(
        accountId: String,
        archived: Boolean,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.setAccountArchived(accountId, archived) }, onSuccess, onError)
    }

    fun findOrCreatePerson(
        displayName: String,
        phone: String?,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync({ repo.getOrCreatePerson(displayName, phone) }, onSuccess, onError)
    }

    // ==================== CAPTURE, SIMULATOR, RULES & BACKFILL ====================

    fun parseSimulatorSync(
        sender: String,
        body: String,
        rules: List<SmsRuleEntity>,
    ): SmsParseResult {
        val specs = rules.filter { it.enabled }.mapNotNull { r ->
            val t = runCatching { TransactionType.valueOf(r.transactionType) }.getOrNull() ?: return@mapNotNull null
            CustomRuleSpec(r.id, r.name, r.providerCode, r.senderPattern, r.bodyRegex, t, r.defaultAccountId, r.defaultCategoryId, r.defaultNote)
        }
        return PakistaniSmsParser.parse(
            RawSmsInput(sender, body, System.currentTimeMillis(), CaptureSource.SIMULATOR),
            specs,
        )
    }

    fun ingestSimulator(
        sender: String,
        body: String,
        onSuccess: ResultCallback<CaptureOutcome>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                container.captureIngestionService.ingestNow(
                    RawSmsInput(sender, body, System.currentTimeMillis(), CaptureSource.SIMULATOR),
                    allowDuplicateHash = true,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun scanBackfillDryRun(
        context: Context,
        daysBack: Int,
        onSuccess: ResultCallback<BackfillScanSummary>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                val specs = container.captureIngestionService.loadCustomRuleSpecs()
                SmsInboxBackfillScanner.scanDryRun(context, db, daysBack, specs)
            },
            onSuccess,
            onError,
        )
    }

    fun importBackfillSummary(
        summary: BackfillScanSummary,
        onSuccess: ResultCallback<Int>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                var imported = 0
                for (cand in summary.newCandidates) {
                    val res = container.captureIngestionService.ingestNow(cand.input)
                    if (res is CaptureOutcome.Imported) imported++
                }
                imported
            },
            onSuccess,
            onError,
        )
    }

    fun saveCustomSmsRule(
        name: String,
        senderPattern: String,
        bodyRegex: String,
        type: TransactionType,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                val now = System.currentTimeMillis()
                db.captureDao().upsertSmsRule(
                    SmsRuleEntity(
                        id = UlidGenerator().nextId(),
                        name = name,
                        providerCode = ProviderCode.GENERIC_BANK.name,
                        enabled = true,
                        priority = 10,
                        senderPattern = senderPattern,
                        bodyRegex = bodyRegex,
                        transactionType = type.name,
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now,
                    ),
                )
            },
            onSuccess,
            onError,
        )
    }

    fun deleteCustomSmsRule(
        ruleId: String,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync({ db.captureDao().deleteSmsRule(ruleId) }, onSuccess, onError)
    }

    // ==================== EXPORT & BACKUP ====================

    fun exportCsvAndShare(
        context: Context,
        rows: List<TransactionSummaryRow>,
        runningBalances: Map<String, Long>,
        onSuccess: ResultCallback<Int>,
        onError: ErrorCallback,
    ) {
        runAsync(
            { CsvExporter.exportAndShare(context, rows, runningBalances).getOrThrow() },
            onSuccess,
            onError,
        )
    }

    fun exportBackupJson(
        context: Context,
        onSuccess: ResultCallback<Int>,
        onError: ErrorCallback,
    ) {
        runAsync({ BackupManager.exportAndShare(context, db) }, onSuccess, onError)
    }

    fun parseBackupJson(
        context: Context,
        uri: Uri,
        onSuccess: ResultCallback<BackupPreview>,
        onError: ErrorCallback,
    ) {
        runAsync({ BackupManager.parseAndValidateBackup(context, uri) }, onSuccess, onError)
    }

    fun restoreBackupJson(
        context: Context,
        snapshot: NagareBackupSnapshot,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                BackupManager.restoreAtomic(context, db, snapshot, container.cloudBackupStore)
                container.userPreferencesRepository.setOnboardingCompleted(true)
            },
            onSuccess,
            onError,
        )
    }

    // ==================== CLOUD BACKUP (CLOUDFLARE ZERO-KNOWLEDGE) ====================

    fun saveCloudEndpointAndTest(
        workerUrl: String,
        syncToken: String,
        onSuccess: ResultCallback<CloudUsageResponse>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                when (val res = container.cloudBackupCoordinator.verifyAndSaveWorkerEndpoint(workerUrl, syncToken)) {
                    is CloudHttpResult.Success -> res.data
                    is CloudHttpResult.NonRetryableError -> throw IllegalStateException(res.message)
                    is CloudHttpResult.RetryableError -> throw IllegalStateException(res.message)
                }
            },
            onSuccess,
            onError,
        )
    }

    fun saveDirectR2AndVerify(
        endpointOrAccountId: String,
        bucketName: String,
        accessKeyId: String,
        secretAccessKey: String,
        onSuccess: ResultCallback<CloudConnectionProbeResult>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                when (
                    val res = container.cloudBackupCoordinator.verifyAndSaveDirectR2(
                        rawEndpointOrAccountId = endpointOrAccountId,
                        rawBucketName = bucketName,
                        rawAccessKeyId = accessKeyId,
                        rawSecretAccessKey = secretAccessKey,
                    )
                ) {
                    is CloudHttpResult.Success -> res.data
                    is CloudHttpResult.NonRetryableError -> throw IllegalStateException(res.message)
                    is CloudHttpResult.RetryableError -> throw IllegalStateException(res.message)
                }
            },
            onSuccess,
            onError,
        )
    }

    fun getCachedRecoveryKey(
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                when (val res = container.cloudBackupStore.unwrapMasterKey()) {
                    is pk.nagare.app.data.SecretUnwrapResult.Ok -> {
                        val mk = res.value.masterKey
                        try {
                            NagareBackupCrypto.formatRecoveryKey(mk)
                        } finally {
                            mk.fill(0)
                            res.value.wipe()
                        }
                    }
                    is pk.nagare.app.data.SecretUnwrapResult.NotConfigured ->
                        throw IllegalStateException("Set a Sync Passphrase first")
                    is pk.nagare.app.data.SecretUnwrapResult.KeyInvalidated ->
                        throw IllegalStateException(res.reason)
                    is pk.nagare.app.data.SecretUnwrapResult.TransientError ->
                        throw IllegalStateException(res.reason)
                }
            },
            onSuccess,
            onError,
        )
    }

    /**
     * Derives a 256-bit master key via PBKDF2-HMAC-SHA256 (600k iterations off main thread),
     * stores it Keystore-wrapped in DataStore, and returns the formatted 52-char Base32 Recovery Key.
     */
    fun setCloudPassphrase(
        passphrase: String,
        onSuccess: ResultCallback<String>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                val derived = withContext(Dispatchers.Default) {
                    NagareBackupCrypto.deriveMasterKey(
                        passphrase = passphrase,
                        enforceMinLength = true,
                    )
                }
                val mk = derived.masterKey
                try {
                    val recoveryKey = NagareBackupCrypto.formatRecoveryKey(mk)
                    container.cloudBackupStore.saveMasterKey(derived)
                    recoveryKey
                } finally {
                    mk.fill(0)
                    derived.wipe()
                }
            },
            onSuccess,
            onError,
        )
    }

    fun fetchCloudUsage(
        onSuccess: ResultCallback<CloudUsageResponse>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                when (val res = container.cloudBackupCoordinator.testConnectionAndFetchUsage()) {
                    is CloudHttpResult.Success -> res.data
                    is CloudHttpResult.NonRetryableError -> throw IllegalStateException(res.message)
                    is CloudHttpResult.RetryableError -> throw IllegalStateException(res.message)
                }
            },
            onSuccess,
            onError,
        )
    }

    fun setCloudAutoBackup(
        enabled: Boolean,
        wifiOnly: Boolean,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                container.cloudBackupCoordinator.saveAndReconcileAutoBackupSettings(enabled, wifiOnly)
            },
            onSuccess,
            onError,
        )
    }

    fun backupToCloudNow(
        forceUpload: Boolean,
        onSuccess: ResultCallback<CloudBackupRunOutcome>,
        onError: ErrorCallback,
    ) {
        runAsync({ container.cloudBackupCoordinator.backupNow(forceUpload = forceUpload) }, onSuccess, onError)
    }

    fun listCloudBackups(
        onSuccess: ResultCallback<List<CloudBackupMetadata>>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                when (val res = container.cloudBackupCoordinator.listCloudBackups()) {
                    is CloudHttpResult.Success -> res.data
                    is CloudHttpResult.NonRetryableError -> throw IllegalStateException(res.message)
                    is CloudHttpResult.RetryableError -> throw IllegalStateException(res.message)
                }
            },
            onSuccess,
            onError,
        )
    }

    fun downloadAndDecryptCloudBackup(
        backup: CloudBackupMetadata,
        explicitPassphrase: String?,
        explicitRecoveryKey: String?,
        onSuccess: ResultCallback<CloudRestoreFetchOutcome>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                container.cloudBackupCoordinator.downloadAndDecryptBackup(
                    backup = backup,
                    explicitPassphrase = explicitPassphrase,
                    explicitRecoveryKey = explicitRecoveryKey,
                )
            },
            onSuccess,
            onError,
        )
    }

    fun restoreCloudBackupPreview(
        preview: BackupPreview,
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            {
                container.cloudBackupCoordinator.restoreFromPreview(preview)
                container.userPreferencesRepository.setOnboardingCompleted(true)
            },
            onSuccess,
            onError,
        )
    }

    fun clearCloudConfig(
        onSuccess: ResultCallback<Unit>,
        onError: ErrorCallback,
    ) {
        runAsync(
            { container.cloudBackupCoordinator.clearAllCloudConfigAndCancelWork() },
            onSuccess,
            onError,
        )
    }

    companion object {
        @JvmStatic
        fun nextUlid(): String = UlidGenerator().nextId()
    }
}

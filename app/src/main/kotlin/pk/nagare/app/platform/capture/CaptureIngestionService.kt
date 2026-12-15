package pk.nagare.app.platform.capture

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pk.nagare.app.feature.settings.BackupManager
import pk.nagare.core.database.NagareDatabase
import pk.nagare.core.database.dao.AccountWithBalanceRow
import pk.nagare.core.database.entity.CapturedEventTransactionLinkEntity
import pk.nagare.core.database.entity.RawCapturedEventEntity
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.model.AccountKind
import pk.nagare.core.model.BalanceKind
import pk.nagare.core.model.CaptureSource
import pk.nagare.core.model.Clock
import pk.nagare.core.model.IdGenerator
import pk.nagare.core.model.ParseStatus
import pk.nagare.core.model.SystemClock
import pk.nagare.core.model.TransactionSource
import pk.nagare.core.model.TransactionType
import pk.nagare.core.model.UlidGenerator
import pk.nagare.core.sms.CustomRuleSpec
import pk.nagare.core.sms.PakistaniSmsParser
import pk.nagare.core.sms.ParsedSmsTransaction
import pk.nagare.core.sms.ProviderCode
import pk.nagare.core.sms.RawSmsInput
import pk.nagare.core.sms.SmsNormalizer
import pk.nagare.core.sms.SmsParseResult

@Serializable
private data class ParsedEventAuditDto(
    val provider: String,
    val ruleId: String,
    val type: String,
    val amountPaisa: String,
    val feePaisa: String,
    val merchant: String?,
    val externalRefId: String?,
    val reportedBalancePaisa: String?,
)

sealed interface CaptureOutcome {
    data class Imported(
        val transactionId: String,
        val accountName: String,
        val parsed: ParsedSmsTransaction,
    ) : CaptureOutcome

    data class Duplicate(val reason: String) : CaptureOutcome
    data class Rejected(val reason: String) : CaptureOutcome
    data class Unrecognized(val normalizedBody: String) : CaptureOutcome
}

class CaptureIngestionService(
    private val db: NagareDatabase,
    private val ledgerRepo: NagareLedgerRepository,
    private val clock: Clock = SystemClock,
    private val idGenerator: IdGenerator = UlidGenerator(clock),
) {
    private val json = Json { encodeDefaults = true }

    /**
     * Persists a raw event fast (for BroadcastReceiver goAsync) and returns its ID, or null if duplicate hash.
     */
    suspend fun enqueueRawEvent(input: RawSmsInput): String? {
        val normalized = SmsNormalizer.normalize(input.body)
        val rawHash = SmsNormalizer.computeRawHash(input.sender, normalized, input.receivedAtEpochMs)
        val id = idGenerator.nextId()
        val rowId = db.captureDao().insertRawEventIgnore(
            RawCapturedEventEntity(
                id = id,
                source = input.source.name,
                sender = input.sender.trim(),
                packageName = input.packageName,
                originalTimestampEpochMs = input.receivedAtEpochMs,
                capturedAtEpochMs = clock.nowEpochMs(),
                rawBody = input.body.take(1500),
                normalizedBody = normalized.take(1500),
                rawHash = rawHash,
                parseStatus = ParseStatus.RECEIVED.name,
            ),
        )
        return if (rowId == -1L) null else id
    }

    suspend fun processPendingQueue(): Int {
        ledgerRepo.ensureSeeded()
        var imported = 0
        var processedCount = 0
        val maxEventsPerSweep = MAX_BATCHES_PER_SWEEP * 50
        while (processedCount < maxEventsPerSweep) {
            // Coordinate with BackupManager.backupRestoreMutex per event so neither WorkManager nor
            // startup sweep can ever read a pre-restore event and commit it onto a freshly restored DB.
            val outcome = BackupManager.backupRestoreMutex.withLock {
                val now = clock.nowEpochMs()
                val event = db.captureDao().findPendingRawEvents(nowEpochMs = now, limit = 1).firstOrNull()
                    ?: return@withLock null
                val customRules = loadCustomRuleSpecs()
                try {
                    processExistingRawEvent(event, customRules)
                } catch (e: CancellationException) {
                    throw e
                } catch (err: Throwable) {
                    val nextAttempt = event.attemptCount + 1
                    val backoffMs = 60_000L * (1L shl nextAttempt.coerceAtMost(5))
                    runCatching {
                        db.captureDao().updateRawEvent(
                            event.copy(
                                parseStatus = ParseStatus.FAILED.name,
                                rejectReason = (err.message ?: err::class.simpleName ?: "Unknown error").take(240),
                                attemptCount = nextAttempt,
                                nextAttemptAtEpochMs = clock.nowEpochMs() + backoffMs,
                            ),
                        )
                    }
                    CaptureOutcome.Rejected(err.message ?: "Processing error")
                }
            } ?: break
            processedCount++
            if (outcome is CaptureOutcome.Imported) imported++
        }
        return imported
    }

    /**
     * Full end-to-end ingestion (used by Simulator, Backfill Import, and direct Notification/SMS handling).
     */
    suspend fun ingestNow(input: RawSmsInput, allowDuplicateHash: Boolean = false): CaptureOutcome =
        BackupManager.backupRestoreMutex.withLock {
            ledgerRepo.ensureSeeded()
            val customRules = loadCustomRuleSpecs()
            val normalized = SmsNormalizer.normalize(input.body)
            val rawHash = if (allowDuplicateHash) {
                SmsNormalizer.computeRawHash(input.sender, "$normalized#${idGenerator.nextId()}", input.receivedAtEpochMs)
            } else {
                SmsNormalizer.computeRawHash(input.sender, normalized, input.receivedAtEpochMs)
            }
            val eventId = idGenerator.nextId()
            val entity = RawCapturedEventEntity(
                id = eventId,
                source = input.source.name,
                sender = input.sender.trim(),
                packageName = input.packageName,
                originalTimestampEpochMs = input.receivedAtEpochMs,
                capturedAtEpochMs = clock.nowEpochMs(),
                rawBody = input.body.take(1500),
                normalizedBody = normalized.take(1500),
                rawHash = rawHash,
                parseStatus = ParseStatus.RECEIVED.name,
            )
            val inserted = db.captureDao().insertRawEventIgnore(entity)
            if (inserted == -1L) {
                return@withLock CaptureOutcome.Duplicate("Identical message already captured")
            }
            processExistingRawEvent(entity, customRules)
        }

    suspend fun loadCustomRuleSpecs(): List<CustomRuleSpec> =
        db.captureDao().getEnabledSmsRules().mapNotNull { r ->
            val type = runCatching { TransactionType.valueOf(r.transactionType) }.getOrNull() ?: return@mapNotNull null
            CustomRuleSpec(
                id = r.id,
                name = r.name,
                providerCode = r.providerCode,
                senderPattern = r.senderPattern,
                bodyRegex = r.bodyRegex,
                transactionType = type,
                defaultAccountId = r.defaultAccountId,
                defaultCategoryId = r.defaultCategoryId,
                defaultNote = r.defaultNote,
            )
        }

    private suspend fun processExistingRawEvent(
        event: RawCapturedEventEntity,
        customRules: List<CustomRuleSpec>,
    ): CaptureOutcome {
        val input = RawSmsInput(
            sender = event.sender,
            body = event.rawBody,
            receivedAtEpochMs = event.originalTimestampEpochMs,
            source = runCatching { CaptureSource.valueOf(event.source) }.getOrDefault(CaptureSource.SMS),
            packageName = event.packageName,
        )
        val parseResult = PakistaniSmsParser.parse(input, customRules)

        return db.withTransaction {
            when (parseResult) {
                is SmsParseResult.Rejected -> {
                    db.captureDao().updateRawEvent(
                        event.copy(
                            parseStatus = ParseStatus.IGNORED.name,
                            rejectReason = parseResult.reason,
                            attemptCount = event.attemptCount + 1,
                        ),
                    )
                    CaptureOutcome.Rejected(parseResult.reason)
                }
                is SmsParseResult.Unrecognized -> {
                    db.captureDao().updateRawEvent(
                        event.copy(
                            parseStatus = ParseStatus.NEEDS_REVIEW.name,
                            attemptCount = event.attemptCount + 1,
                        ),
                    )
                    CaptureOutcome.Unrecognized(parseResult.normalizedBody)
                }
                is SmsParseResult.Matched -> {
                    val parsed = parseResult.transaction
                    // Scope by provider + transaction type so reversals quoting original debit's TID are not swallowed!
                    val scopeKey = "${parsed.provider.name}:${parsed.type.name}"

                    // 1. Scoped TID / RRN dedup check (atomic inside transaction)
                    if (!parsed.externalRefId.isNullOrBlank()) {
                        val existing = db.transactionDao().findByExternalRef(scopeKey, parsed.externalRefId!!)
                        if (existing != null) {
                            linkCorroboratingAndMarkDuplicate(event, existing.id, parsed, scopeKey)
                            return@withTransaction CaptureOutcome.Duplicate("Duplicate reference TID:${parsed.externalRefId}")
                        }
                    }

                    val accounts = ledgerRepo.observeAccountsWithBalances().first()
                    val matchedAccount = matchAccount(accounts, parsed)
                    if (matchedAccount == null && parsed.provider == ProviderCode.GENERIC_BANK) {
                        db.captureDao().updateRawEvent(
                            event.copy(
                                parseStatus = ParseStatus.NEEDS_REVIEW.name,
                                matchedRuleId = parsed.ruleId,
                                rejectReason = "Could not determine target account",
                                attemptCount = event.attemptCount + 1,
                            ),
                        )
                        return@withTransaction CaptureOutcome.Unrecognized(event.normalizedBody)
                    }
                    val targetAccount = matchedAccount
                        ?: accounts.firstOrNull()
                        ?: error("No active accounts exist")

                    val txnSource = if (event.source == CaptureSource.NOTIFICATION.name) {
                        TransactionSource.NOTIFICATION
                    } else {
                        TransactionSource.SMS
                    }

                    // 2. Cross-source (SMS <-> Notification) fuzzy dedup within +-3 minutes when TID is absent
                    if (parsed.externalRefId.isNullOrBlank() &&
                        (txnSource == TransactionSource.SMS || txnSource == TransactionSource.NOTIFICATION)
                    ) {
                        val crossMatch = db.transactionDao().findRecentOppositeSourceMatch(
                            accountId = targetAccount.id,
                            type = parsed.type.name,
                            amountPaisa = parsed.amountPaisa,
                            excludeSource = txnSource.name,
                            minEpochMs = event.originalTimestampEpochMs - CROSS_SOURCE_DEDUP_WINDOW_MS,
                            maxEpochMs = event.originalTimestampEpochMs + CROSS_SOURCE_DEDUP_WINDOW_MS,
                        )
                        if (crossMatch != null) {
                            linkCorroboratingAndMarkDuplicate(event, crossMatch.id, parsed, scopeKey)
                            // Still record bank balance if present on the corroborating message
                            parsed.reportedBalancePaisa?.let { balPaisa ->
                                ledgerRepo.recordBankBalanceObservation(
                                    accountId = targetAccount.id,
                                    reportedBalancePaisa = balPaisa,
                                    effectiveAtEpochMs = event.originalTimestampEpochMs,
                                    balanceKind = BalanceKind.AVAILABLE,
                                    rawEventId = event.id,
                                    source = event.source,
                                )
                            }
                            return@withTransaction CaptureOutcome.Duplicate("Corroborated existing alert for same amount")
                        }
                    }

                    val cashAccount = accounts.firstOrNull { it.kind == AccountKind.CASH.name }
                    val commandId = "cap_${event.id}"

                    val txnId = when {
                        parsed.type == TransactionType.TRANSFER && cashAccount != null && cashAccount.id != targetAccount.id -> {
                            ledgerRepo.recordTransfer(
                                fromAccountId = targetAccount.id,
                                toAccountId = cashAccount.id,
                                amountPaisa = parsed.amountPaisa,
                                feePaisa = parsed.feePaisa,
                                note = parsed.customDefaultNote ?: "ATM Withdrawal",
                                needsNote = true,
                                source = txnSource,
                                rawMessageId = event.id,
                                externalRefScope = parsed.externalRefId?.let { scopeKey },
                                externalRefId = parsed.externalRefId,
                                occurredAtEpochMs = event.originalTimestampEpochMs,
                                commandId = commandId,
                            )
                        }
                        parsed.type == TransactionType.INFLOW -> {
                            ledgerRepo.recordInflow(
                                accountId = targetAccount.id,
                                amountPaisa = parsed.amountPaisa,
                                feePaisa = parsed.feePaisa,
                                categoryId = parsed.suggestedCategoryId,
                                merchant = parsed.merchantOrCounterparty,
                                note = parsed.customDefaultNote,
                                needsNote = parsed.customDefaultNote == null,
                                source = txnSource,
                                rawMessageId = event.id,
                                externalRefScope = parsed.externalRefId?.let { scopeKey },
                                externalRefId = parsed.externalRefId,
                                occurredAtEpochMs = event.originalTimestampEpochMs,
                                commandId = commandId,
                            )
                        }
                        else -> {
                            ledgerRepo.recordOutflow(
                                accountId = targetAccount.id,
                                amountPaisa = parsed.amountPaisa,
                                feePaisa = parsed.feePaisa,
                                categoryId = parsed.suggestedCategoryId,
                                merchant = parsed.merchantOrCounterparty,
                                note = parsed.customDefaultNote,
                                needsNote = parsed.customDefaultNote == null,
                                source = txnSource,
                                rawMessageId = event.id,
                                externalRefScope = parsed.externalRefId?.let { scopeKey },
                                externalRefId = parsed.externalRefId,
                                occurredAtEpochMs = event.originalTimestampEpochMs,
                                commandId = commandId,
                            )
                        }
                    }

                    db.captureDao().linkEventToTransaction(
                        CapturedEventTransactionLinkEntity(
                            rawEventId = event.id,
                            transactionId = txnId,
                            linkRole = "PRIMARY",
                            linkedAtEpochMs = clock.nowEpochMs(),
                        ),
                    )

                    // Record bank-reported balance for Vault SMS Reconciliation badge
                    parsed.reportedBalancePaisa?.let { balPaisa ->
                        ledgerRepo.recordBankBalanceObservation(
                            accountId = targetAccount.id,
                            reportedBalancePaisa = balPaisa,
                            effectiveAtEpochMs = event.originalTimestampEpochMs,
                            balanceKind = BalanceKind.AVAILABLE,
                            rawEventId = event.id,
                            source = event.source,
                        )
                    }

                    val auditJson = json.encodeToString(
                        ParsedEventAuditDto(
                            provider = parsed.provider.name,
                            ruleId = parsed.ruleId,
                            type = parsed.type.name,
                            amountPaisa = parsed.amountPaisa.toString(),
                            feePaisa = parsed.feePaisa.toString(),
                            merchant = parsed.merchantOrCounterparty,
                            externalRefId = parsed.externalRefId,
                            reportedBalancePaisa = parsed.reportedBalancePaisa?.toString(),
                        ),
                    )
                    db.captureDao().updateRawEvent(
                        event.copy(
                            parseStatus = ParseStatus.PARSED.name,
                            matchedRuleId = parsed.ruleId,
                            confidence = parsed.confidence,
                            parsedJson = auditJson,
                            externalRefScope = parsed.externalRefId?.let { scopeKey },
                            externalRefId = parsed.externalRefId,
                            attemptCount = event.attemptCount + 1,
                        ),
                    )

                    CaptureOutcome.Imported(
                        transactionId = txnId,
                        accountName = targetAccount.name,
                        parsed = parsed,
                    )
                }
            }
        }
    }

    private suspend fun linkCorroboratingAndMarkDuplicate(
        event: RawCapturedEventEntity,
        existingTransactionId: String,
        parsed: ParsedSmsTransaction,
        scopeKey: String,
    ) {
        db.captureDao().linkEventToTransaction(
            CapturedEventTransactionLinkEntity(
                rawEventId = event.id,
                transactionId = existingTransactionId,
                linkRole = "CORROBORATING",
                linkedAtEpochMs = clock.nowEpochMs(),
            ),
        )
        db.captureDao().updateRawEvent(
            event.copy(
                parseStatus = ParseStatus.DUPLICATE.name,
                matchedRuleId = parsed.ruleId,
                externalRefScope = parsed.externalRefId?.let { scopeKey },
                externalRefId = parsed.externalRefId,
                attemptCount = event.attemptCount + 1,
            ),
        )
    }

    companion object {
        private const val MAX_BATCHES_PER_SWEEP = 20
        private const val CROSS_SOURCE_DEDUP_WINDOW_MS = 180_000L // +-3 minutes
    }

    private fun matchAccount(
        accounts: List<AccountWithBalanceRow>,
        parsed: ParsedSmsTransaction,
    ): AccountWithBalanceRow? {
        // 1. Custom rule explicit target account
        parsed.customDefaultAccountId?.let { explicitId ->
            accounts.firstOrNull { it.id == explicitId }?.let { return it }
        }
        // 2. Last-4 account digits match (e.g., 1475)
        parsed.accountHintLast4?.let { last4 ->
            accounts.firstOrNull { it.maskedIdentifier == last4 }?.let { return it }
        }
        // 3. Provider institution code / name match
        val providerName = parsed.provider.name
        accounts.firstOrNull {
            it.institutionCode.equals(providerName, ignoreCase = true) ||
                it.name.contains(parsed.provider.displayName.substringBefore(" "), ignoreCase = true)
        }?.let { return it }

        // 4. Kind fallback
        return when (parsed.provider) {
            ProviderCode.JAZZCASH -> accounts.firstOrNull { it.kind == AccountKind.JAZZCASH.name }
            ProviderCode.EASYPAISA -> accounts.firstOrNull { it.kind == AccountKind.EASYPAISA.name }
            else -> accounts.firstOrNull { it.kind == AccountKind.BANK.name }
        }
    }
}

package pk.nagare.app.platform.capture

import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
        val now = clock.nowEpochMs()
        val pending = db.captureDao().findPendingRawEvents(nowEpochMs = now, limit = 50)
        var imported = 0
        for (event in pending) {
            val outcome = processExistingRawEvent(event)
            if (outcome is CaptureOutcome.Imported) imported++
        }
        return imported
    }

    /**
     * Full end-to-end ingestion (used by Simulator, Backfill Import, and direct Notification/SMS handling).
     */
    suspend fun ingestNow(input: RawSmsInput, allowDuplicateHash: Boolean = false): CaptureOutcome {
        ledgerRepo.ensureSeeded()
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
            return CaptureOutcome.Duplicate("Identical message already captured")
        }
        return processExistingRawEvent(entity)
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

    private suspend fun processExistingRawEvent(event: RawCapturedEventEntity): CaptureOutcome {
        val customRules = loadCustomRuleSpecs()
        val input = RawSmsInput(
            sender = event.sender,
            body = event.rawBody,
            receivedAtEpochMs = event.originalTimestampEpochMs,
            source = runCatching { CaptureSource.valueOf(event.source) }.getOrDefault(CaptureSource.SMS),
            packageName = event.packageName,
        )
        return when (val result = PakistaniSmsParser.parse(input, customRules)) {
            is SmsParseResult.Rejected -> {
                db.captureDao().updateRawEvent(
                    event.copy(
                        parseStatus = ParseStatus.IGNORED.name,
                        rejectReason = result.reason,
                        attemptCount = event.attemptCount + 1,
                    ),
                )
                CaptureOutcome.Rejected(result.reason)
            }
            is SmsParseResult.Unrecognized -> {
                db.captureDao().updateRawEvent(
                    event.copy(
                        parseStatus = ParseStatus.NEEDS_REVIEW.name,
                        attemptCount = event.attemptCount + 1,
                    ),
                )
                CaptureOutcome.Unrecognized(result.normalizedBody)
            }
            is SmsParseResult.Matched -> {
                val parsed = result.transaction
                val scopeKey = parsed.provider.name

                // Scoped TID / RRN dedup check
                if (!parsed.externalRefId.isNullOrBlank()) {
                    val existing = ledgerRepo.findTransactionByExternalRef(scopeKey, parsed.externalRefId!!)
                    if (existing != null) {
                        db.captureDao().linkEventToTransaction(
                            CapturedEventTransactionLinkEntity(
                                rawEventId = event.id,
                                transactionId = existing.id,
                                linkRole = "CORROBORATING",
                                linkedAtEpochMs = clock.nowEpochMs(),
                            ),
                        )
                        db.captureDao().updateRawEvent(
                            event.copy(
                                parseStatus = ParseStatus.DUPLICATE.name,
                                matchedRuleId = parsed.ruleId,
                                externalRefScope = scopeKey,
                                externalRefId = parsed.externalRefId,
                                attemptCount = event.attemptCount + 1,
                            ),
                        )
                        return CaptureOutcome.Duplicate("Duplicate reference TID:${parsed.externalRefId}")
                    }
                }

                val accounts = ledgerRepo.observeAccountsWithBalances().first()
                val targetAccount = matchAccount(accounts, parsed)
                    ?: accounts.firstOrNull()
                    ?: error("No active accounts exist")

                val cashAccount = accounts.firstOrNull { it.kind == AccountKind.CASH.name }
                val txnSource = if (event.source == CaptureSource.NOTIFICATION.name) {
                    TransactionSource.NOTIFICATION
                } else {
                    TransactionSource.SMS
                }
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

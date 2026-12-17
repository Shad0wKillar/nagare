package pk.nagare.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "ledger_accounts",
    indices = [
        Index(value = ["personId"]),
        Index(value = ["systemRole", "currencyCode"], unique = true),
    ],
)
data class LedgerAccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val bookClass: String, // ASSET, LIABILITY, INCOME, EXPENSE, EQUITY
    val currencyCode: String,
    val systemRole: String? = null,
    val personId: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "accounts",
    foreignKeys = [
        ForeignKey(
            entity = LedgerAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["ledgerAccountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["ledgerAccountId"], unique = true),
        Index(value = ["sortOrder"]),
    ],
)
data class AccountEntity(
    @PrimaryKey val id: String,
    val ledgerAccountId: String,
    val name: String,
    val kind: String, // CASH, JAZZCASH, EASYPAISA, BANK, CARD, SAVINGS, MOBILE_WALLET, OTHER
    val providerLabel: String? = null,
    val currencyCode: String,
    val openingBalancePaisa: Long = 0L,
    val openingBalanceAsOfEpochMs: Long,
    val openingTransactionId: String? = null,
    val lastBankReportedBalancePaisa: Long? = null,
    val lastBankReportedBalanceAtEpochMs: Long? = null,
    val lastBankReportCapturedAtEpochMs: Long? = null,
    val lastBankReportedBalanceKind: String? = null,
    val lastBankReportRawEventId: String? = null,
    val institutionCode: String? = null,
    val maskedIdentifier: String? = null,
    val colorToken: String = "cyan",
    val iconToken: String = "wallet",
    val sortOrder: Int = 0,
    val isArchived: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "account_balance_observations",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["accountId", "effectiveAtEpochMs"]),
    ],
)
data class AccountBalanceObservationEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val reportedBalancePaisa: Long,
    val balanceKind: String, // LEDGER, AVAILABLE, UNKNOWN
    val effectiveAtEpochMs: Long,
    val capturedAtEpochMs: Long,
    val rawEventId: String? = null,
    val source: String,
)

@Entity(
    tableName = "categories",
    indices = [
        Index(value = ["kind", "sortOrder"]),
    ],
)
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val parentId: String? = null,
    val kind: String, // EXPENSE, INCOME
    val colorToken: String = "cyan",
    val iconToken: String = "tag",
    val sortOrder: Int = 0,
    val isArchived: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "people",
    indices = [
        Index(value = ["displayName"]),
        Index(value = ["normalizedPhone"]),
    ],
)
data class PersonEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val normalizedPhone: String? = null,
    val notes: String? = null,
    val receivableLedgerAccountId: String,
    val payableLedgerAccountId: String,
    val isArchived: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "transactions",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["counterAccountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["personId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["occurredAtEpochMs", "id"]),
        Index(value = ["accountId", "occurredAtEpochMs", "id"]),
        Index(value = ["counterAccountId", "occurredAtEpochMs", "id"]),
        Index(value = ["categoryId", "occurredAtEpochMs"]),
        Index(value = ["personId", "occurredAtEpochMs"]),
        Index(value = ["needsNote", "occurredAtEpochMs"]),
        Index(value = ["rawMessageId"]),
        Index(value = ["externalRefScope", "externalRefId"]),
        Index(value = ["commandId"], unique = true),
    ],
)
data class TransactionEntity(
    @PrimaryKey val id: String,
    val type: String?, // INFLOW, OUTFLOW, TRANSFER, IOU_GIVEN, IOU_RECEIVED, IOU_SETTLEMENT, BILL_PAYMENT, BILL_EXPENSE, BILL_ADVANCE (null for OPENING/ADJUSTMENT)
    val entryKind: String, // BUSINESS, OPENING, ADJUSTMENT, BILL_ALLOCATION
    val ledgerState: String, // DRAFT, POSTED
    val accountId: String? = null,
    val counterAccountId: String? = null,
    val amountPaisa: Long,
    val feePaisa: Long = 0L,
    val feeTreatment: String = "NONE",
    val currencyCode: String = "PKR",
    val categoryId: String? = null,
    val personId: String? = null,
    val personName: String? = null,
    val merchant: String? = null,
    val note: String? = null,
    val needsNote: Boolean = false,
    val isSandbox: Boolean = false,
    val source: String = "MANUAL", // MANUAL, SMS, NOTIFICATION, VOICE
    val rawMessageId: String? = null,
    val externalRefScope: String? = null,
    val externalRefId: String? = null,
    val externalRefType: String? = null,
    val occurredAtEpochMs: Long,
    val timeZoneIdAtEntry: String = "Asia/Karachi",
    val relatedTransactionId: String? = null,
    val commandId: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "postings",
    primaryKeys = ["transactionId", "lineOrdinal"],
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = LedgerAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["ledgerAccountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["ledgerAccountId", "occurredAtEpochMs", "transactionId", "lineOrdinal"]),
        Index(value = ["categoryId", "occurredAtEpochMs"]),
    ],
)
data class PostingEntity(
    val transactionId: String,
    val lineOrdinal: Int,
    val ledgerAccountId: String,
    val signedPaisa: Long,
    val currencyCode: String = "PKR",
    val component: String, // PRINCIPAL, FEE, OPENING, ADJUSTMENT
    val categoryId: String? = null,
    val occurredAtEpochMs: Long,
)

@Entity(
    tableName = "iou_allocations",
    primaryKeys = ["settlementTransactionId", "originTransactionId"],
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["settlementTransactionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["originTransactionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["originTransactionId"]),
    ],
)
data class IouAllocationEntity(
    val settlementTransactionId: String,
    val originTransactionId: String,
    val allocatedPrincipalPaisa: Long,
)

@Entity(
    tableName = "transaction_revisions",
    indices = [
        Index(value = ["transactionId", "revision"]),
    ],
)
data class TransactionRevisionEntity(
    @PrimaryKey val id: String,
    val transactionId: String,
    val revision: Long,
    val action: String, // CREATE, UPDATE_NOTE, UPDATE_FULL, SOFT_DELETE, RESTORE
    val actorSource: String,
    val snapshotJson: String,
    val createdAtEpochMs: Long,
)

@Entity(
    tableName = "sms_rules",
    indices = [
        Index(value = ["providerCode", "priority"]),
    ],
)
data class SmsRuleEntity(
    @PrimaryKey val id: String,
    val name: String,
    val providerCode: String,
    val enabled: Boolean = true,
    val priority: Int = 100,
    val senderPattern: String,
    val packageName: String? = null,
    val bodyRegex: String,
    val transactionType: String,
    val defaultAccountId: String? = null,
    val defaultCategoryId: String? = null,
    val defaultNote: String? = null,
    val sourceSample: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "raw_captured_events",
    indices = [
        Index(value = ["rawHash"], unique = true),
        Index(value = ["parseStatus", "nextAttemptAtEpochMs"]),
        Index(value = ["capturedAtEpochMs", "id"]),
        Index(value = ["externalRefScope", "externalRefId"]),
    ],
)
data class RawCapturedEventEntity(
    @PrimaryKey val id: String,
    val source: String, // SMS, NOTIFICATION, SIMULATOR, BACKFILL
    val sender: String,
    val packageName: String? = null,
    val originalTimestampEpochMs: Long,
    val capturedAtEpochMs: Long,
    val rawBody: String,
    val normalizedBody: String,
    val rawHash: String,
    val parseStatus: String, // RECEIVED, PARSED, NEEDS_REVIEW, IGNORED, FAILED, DUPLICATE
    val matchedRuleId: String? = null,
    val parserVersion: Int = 1,
    val confidence: Double? = null,
    val rejectReason: String? = null,
    val parsedJson: String? = null,
    val externalRefScope: String? = null,
    val externalRefId: String? = null,
    val attemptCount: Int = 0,
    val nextAttemptAtEpochMs: Long? = null,
)

@Entity(
    tableName = "captured_event_transaction_links",
    primaryKeys = ["rawEventId", "transactionId"],
    foreignKeys = [
        ForeignKey(
            entity = RawCapturedEventEntity::class,
            parentColumns = ["id"],
            childColumns = ["rawEventId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["transactionId"]),
    ],
)
data class CapturedEventTransactionLinkEntity(
    val rawEventId: String,
    val transactionId: String,
    val linkRole: String = "PRIMARY", // PRIMARY, CORROBORATING
    val linkedAtEpochMs: Long,
)

@Entity(
    tableName = "sync_outbox",
    indices = [
        Index(value = ["state", "nextAttemptAtEpochMs"]),
        Index(value = ["aggregateType", "aggregateId", "aggregateRevision"], unique = true),
    ],
)
data class SyncOutboxEntity(
    @PrimaryKey val mutationId: String,
    val aggregateType: String,
    val aggregateId: String,
    val aggregateRevision: Long,
    val baseServerRevision: Long? = null,
    val operation: String,
    val payloadSchemaVersion: Int = 1,
    val payloadJson: String,
    val state: String, // WAITING_FOR_GATEWAY, PENDING, IN_FLIGHT, ACKED, CONFLICT, FAILED_PERMANENT
    val attemptCount: Int = 0,
    val nextAttemptAtEpochMs: Long? = null,
    val lastErrorCode: String? = null,
    val originDeviceId: String,
    val createdAtEpochMs: Long,
)

@Entity(
    tableName = "pending_voice_jobs",
    indices = [
        Index(value = ["state", "nextAttemptAtEpochMs"]),
    ],
)
data class PendingVoiceJobEntity(
    @PrimaryKey val id: String,
    val originDeviceId: String,
    val capturedAtEpochMs: Long,
    val relativeAudioPath: String,
    val mimeType: String,
    val durationMs: Long,
    val byteLength: Long,
    val sha256Checksum: String,
    val schemaVersion: Int = 1,
    val state: String, // CAPTURING, READY, TRANSCRIBING, INTERPRETING, AWAITING_CLARIFICATION, APPLIED, FAILED, CANCELLED
    val transcriptJson: String? = null,
    val structuredIntentJson: String? = null,
    val attemptCount: Int = 0,
    val nextAttemptAtEpochMs: Long? = null,
    val errorCode: String? = null,
    val resultingTransactionId: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "iou_plans",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["originTransactionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
)
data class IouPlanEntity(
    @PrimaryKey val originTransactionId: String,
    val scheduleKind: String, // REGULAR, CUSTOM
    val firstDueEpochDay: Long,
    val intervalUnit: String? = null, // DAY, WEEK, MONTH
    val intervalCount: Int? = null,
    val anchorDayOfMonth: Int? = null,
    val notes: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "iou_installments",
    primaryKeys = ["originTransactionId", "installmentNo"],
    foreignKeys = [
        ForeignKey(
            entity = IouPlanEntity::class,
            parentColumns = ["originTransactionId"],
            childColumns = ["originTransactionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["dueEpochDay"]),
    ],
)
data class IouInstallmentEntity(
    val originTransactionId: String,
    val installmentNo: Int,
    val dueEpochDay: Long,
    val principalPaisa: Long,
    val notes: String? = null,
)

@Entity(
    tableName = "person_notes",
    foreignKeys = [
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["personId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["personId", "occurredAtEpochMs"]),
        Index(value = ["transactionId"]),
    ],
)
data class PersonNoteEntity(
    @PrimaryKey val id: String,
    val personId: String,
    val body: String,
    val occurredAtEpochMs: Long,
    val transactionId: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "bills",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["defaultAccountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["categoryId"]),
        Index(value = ["defaultAccountId"]),
        Index(value = ["isArchived", "firstDueEpochDay"]),
    ],
)
data class BillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val billKind: String, // ELECTRICITY, GAS, INTERNET, RENT, WATER, SCHOOL_FEE, MOBILE, OTHER
    val providerLabel: String? = null,
    val consumerReference: String? = null,
    val categoryId: String,
    val defaultAccountId: String? = null,
    val currencyCode: String = "PKR",
    val amountMode: String, // FIXED, VARIABLE
    val fixedAmountPaisa: Long? = null,
    val estimatedAmountPaisa: Long? = null,
    val intervalUnit: String = "MONTH", // DAY, WEEK, MONTH
    val intervalCount: Int = 1,
    val firstDueEpochDay: Long,
    val anchorDayOfMonth: Int? = null,
    val endEpochDay: Long? = null,
    val reminderDaysBefore: Int = 5,
    val isSharedFunded: Boolean = false,
    val defaultContributorsCsv: String? = null,
    val isArchived: Boolean = false,
    val notes: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "bill_cycles",
    foreignKeys = [
        ForeignKey(
            entity = BillEntity::class,
            parentColumns = ["id"],
            childColumns = ["billId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = LedgerAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["clearingLedgerAccountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["billId", "scheduledDueEpochDay"], unique = true),
        Index(value = ["clearingLedgerAccountId"], unique = true),
        Index(value = ["dueEpochDay"]),
        Index(value = ["categoryId"]),
    ],
)
data class BillCycleEntity(
    @PrimaryKey val id: String,
    val billId: String,
    val scheduledDueEpochDay: Long,
    val dueEpochDay: Long,
    val periodStartEpochDay: Long,
    val periodEndExclusiveEpochDay: Long,
    val amountMode: String, // FIXED, VARIABLE
    val amountPaisa: Long? = null,
    val externalDirectPaidPaisa: Long = 0L,
    val currencyCode: String = "PKR",
    val categoryId: String,
    val clearingLedgerAccountId: String,
    val skippedAtEpochMs: Long? = null,
    val notes: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "bill_shares",
    foreignKeys = [
        ForeignKey(
            entity = BillCycleEntity::class,
            parentColumns = ["id"],
            childColumns = ["cycleId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["personId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["cycleId", "personId"], unique = true),
        Index(value = ["personId"]),
    ],
)
data class BillShareEntity(
    @PrimaryKey val id: String,
    val cycleId: String,
    val personId: String,
    val expectedPaisa: Long,
    val notes: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Entity(
    tableName = "bill_journal_links",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = BillCycleEntity::class,
            parentColumns = ["id"],
            childColumns = ["cycleId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = BillShareEntity::class,
            parentColumns = ["id"],
            childColumns = ["shareId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["cycleId", "role"]),
        Index(value = ["shareId"]),
        Index(value = ["operationGroupId"]),
    ],
)
data class BillJournalLinkEntity(
    @PrimaryKey val transactionId: String,
    val cycleId: String,
    val shareId: String? = null,
    val role: String, // ADVANCE, ADVANCE_REFUND, SHARE_RECEIVABLE, REIMBURSEMENT, PERSONAL_EXPENSE, PROVIDER_PAYMENT, DIRECT_EXTERNAL_SETTLEMENT
    val operationGroupId: String,
    val createdAtEpochMs: Long,
)

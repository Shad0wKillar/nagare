package pk.nagare.app.feature.settings

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pk.nagare.app.data.CloudBackupStore
import pk.nagare.app.platform.NagareWorkNames
import pk.nagare.core.database.NagareDatabase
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
import pk.nagare.core.database.entity.SmsRuleEntity
import pk.nagare.core.database.entity.TransactionEntity
import pk.nagare.core.model.AccountKind
import pk.nagare.core.model.BillAmountMode
import pk.nagare.core.model.BillJournalRole
import pk.nagare.core.model.BillKind
import pk.nagare.core.model.BookClass
import pk.nagare.core.model.CategoryKind
import pk.nagare.core.model.EntryKind
import pk.nagare.core.model.FeeTreatment
import pk.nagare.core.model.IouScheduleKind
import pk.nagare.core.model.LedgerState
import pk.nagare.core.model.RecurrenceUnit
import pk.nagare.core.model.SystemLedgerRole
import pk.nagare.core.model.TransactionSource
import pk.nagare.core.model.TransactionType
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable
data class BackupLedgerAccountDto(
    val id: String,
    val name: String,
    val bookClass: String,
    val currencyCode: String,
    val systemRole: String? = null,
    val personId: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Serializable
data class BackupAccountDto(
    val id: String,
    val ledgerAccountId: String,
    val name: String,
    val kind: String,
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

@Serializable
data class BackupCategoryDto(
    val id: String,
    val name: String,
    val parentId: String? = null,
    val kind: String,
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

@Serializable
data class BackupPersonDto(
    val id: String,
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

@Serializable
data class BackupTransactionDto(
    val id: String,
    val type: String? = null,
    val entryKind: String,
    val ledgerState: String,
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
    val source: String = "MANUAL",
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

@Serializable
data class BackupPostingDto(
    val transactionId: String,
    val lineOrdinal: Int,
    val ledgerAccountId: String,
    val signedPaisa: Long,
    val currencyCode: String = "PKR",
    val component: String,
    val categoryId: String? = null,
    val occurredAtEpochMs: Long,
)

@Serializable
data class BackupIouAllocationDto(
    val settlementTransactionId: String,
    val originTransactionId: String,
    val allocatedPrincipalPaisa: Long,
)

@Serializable
data class BackupSmsRuleDto(
    val id: String,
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

@Serializable
data class BackupIouPlanDto(
    val originTransactionId: String,
    val scheduleKind: String,
    val firstDueEpochDay: Long,
    val intervalUnit: String? = null,
    val intervalCount: Int? = null,
    val anchorDayOfMonth: Int? = null,
    val notes: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val revision: Long = 1L,
    val originDeviceId: String,
)

@Serializable
data class BackupIouInstallmentDto(
    val originTransactionId: String,
    val installmentNo: Int,
    val dueEpochDay: Long,
    val principalPaisa: Long,
    val notes: String? = null,
)

@Serializable
data class BackupPersonNoteDto(
    val id: String,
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

@Serializable
data class BackupBillDto(
    val id: String,
    val name: String,
    val billKind: String,
    val providerLabel: String? = null,
    val consumerReference: String? = null,
    val categoryId: String,
    val defaultAccountId: String? = null,
    val currencyCode: String = "PKR",
    val amountMode: String,
    val fixedAmountPaisa: Long? = null,
    val estimatedAmountPaisa: Long? = null,
    val intervalUnit: String = "MONTH",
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

@Serializable
data class BackupBillCycleDto(
    val id: String,
    val billId: String,
    val scheduledDueEpochDay: Long,
    val dueEpochDay: Long,
    val periodStartEpochDay: Long,
    val periodEndExclusiveEpochDay: Long,
    val amountMode: String,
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

@Serializable
data class BackupBillShareDto(
    val id: String,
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

@Serializable
data class BackupBillJournalLinkDto(
    val transactionId: String,
    val cycleId: String,
    val shareId: String? = null,
    val role: String,
    val operationGroupId: String,
    val createdAtEpochMs: Long,
)

@Serializable
data class NagareBackupSnapshot(
    val format: String = "nagare_backup",
    val schemaVersion: Int = 1,
    val exportedAtEpochMs: Long,
    val ledgerAccounts: List<BackupLedgerAccountDto>,
    val accounts: List<BackupAccountDto>,
    val categories: List<BackupCategoryDto>,
    val people: List<BackupPersonDto>,
    val transactions: List<BackupTransactionDto>,
    val postings: List<BackupPostingDto>,
    val iouAllocations: List<BackupIouAllocationDto>,
    val smsRules: List<BackupSmsRuleDto>,
    val iouPlans: List<BackupIouPlanDto> = emptyList(),
    val iouInstallments: List<BackupIouInstallmentDto> = emptyList(),
    val personNotes: List<BackupPersonNoteDto> = emptyList(),
    val bills: List<BackupBillDto> = emptyList(),
    val billCycles: List<BackupBillCycleDto> = emptyList(),
    val billShares: List<BackupBillShareDto> = emptyList(),
    val billJournalLinks: List<BackupBillJournalLinkDto> = emptyList(),
)

data class BackupPreview(
    val snapshot: NagareBackupSnapshot,
    val activeAccountCount: Int,
    val activeTransactionCount: Int,
    val peopleCount: Int,
    val customRuleCount: Int,
)

/**
 * Local offline-first JSON backup & restore preserving exact double-entry postings,
 * IOU allocations, accounts, categories, people, and custom SMS rules.
 */
object BackupManager {
    const val MAX_BACKUP_BYTES = 25 * 1024 * 1024 // 25 MB hard cap
    val backupRestoreMutex = Mutex()

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val compactJson = Json {
        prettyPrint = false
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val fileStampFmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
        .withZone(ZoneId.of("Asia/Karachi"))

    /**
     * Captures a consistent, deterministically ordered database snapshot.
     * Caller MUST already hold [backupRestoreMutex] (use [createSnapshot] for standalone calls).
     */
    suspend fun createSnapshotLocked(
        db: NagareDatabase,
        exportedAtEpochMs: Long = System.currentTimeMillis(),
    ): NagareBackupSnapshot = withContext(Dispatchers.IO) {
        val dao = db.backupDao()
        db.withTransaction {
            NagareBackupSnapshot(
                schemaVersion = 2,
                exportedAtEpochMs = exportedAtEpochMs,
                ledgerAccounts = dao.getAllLedgerAccounts().map { it.toDto() },
                accounts = dao.getAllAccounts().map { it.toDto() },
                categories = dao.getAllCategories().map { it.toDto() },
                people = dao.getAllPeople().map { it.toDto() },
                transactions = dao.getAllTransactions().map { it.toDto() },
                postings = dao.getAllPostings().map { it.toDto() },
                iouAllocations = dao.getAllIouAllocations().map { it.toDto() },
                smsRules = dao.getAllSmsRules().map { it.toDto() },
                iouPlans = dao.getAllIouPlans().map { it.toDto() },
                iouInstallments = dao.getAllIouInstallments().map { it.toDto() },
                personNotes = dao.getAllPersonNotes().map { it.toDto() },
                bills = dao.getAllBills().map { it.toDto() },
                billCycles = dao.getAllBillCycles().map { it.toDto() },
                billShares = dao.getAllBillShares().map { it.toDto() },
                billJournalLinks = dao.getAllBillJournalLinks().map { it.toDto() },
            )
        }
    }

    suspend fun createSnapshot(
        db: NagareDatabase,
        exportedAtEpochMs: Long = System.currentTimeMillis(),
    ): NagareBackupSnapshot = backupRestoreMutex.withLock {
        createSnapshotLocked(db, exportedAtEpochMs)
    }

    /**
     * Compact JSON bytes for cloud encryption, enforcing the 25 MiB uncompressed cap before upload.
     */
    fun encodeCloudSnapshotBytes(snapshot: NagareBackupSnapshot): ByteArray {
        val bytes = compactJson.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BACKUP_BYTES) {
            "Snapshot exceeds 25 MB uncompressed backup limit"
        }
        return bytes
    }

    /**
     * Deterministic canonical JSON bytes (with `exportedAtEpochMs = 0L`) for zero-knowledge
     * HMAC deduplication so identical ledger state produces an identical fingerprint.
     */
    fun encodeCanonicalSnapshotBytes(snapshot: NagareBackupSnapshot): ByteArray =
        compactJson.encodeToString(snapshot.copy(exportedAtEpochMs = 0L)).toByteArray(Charsets.UTF_8)

    fun parseAndValidateSnapshotBytes(rawBytes: ByteArray): BackupPreview {
        require(rawBytes.size <= MAX_BACKUP_BYTES) { "Backup file exceeds 25 MB limit" }
        val snapshot = prettyJson.decodeFromString<NagareBackupSnapshot>(rawBytes.toString(Charsets.UTF_8))
        validateSnapshot(snapshot)
        return BackupPreview(
            snapshot = snapshot,
            activeAccountCount = snapshot.accounts.count { it.deletedAtEpochMs == null && !it.isArchived },
            activeTransactionCount = snapshot.transactions.count { it.deletedAtEpochMs == null && !it.isSandbox },
            peopleCount = snapshot.people.count { it.deletedAtEpochMs == null && !it.isArchived },
            customRuleCount = snapshot.smsRules.size,
        )
    }

    suspend fun exportAndShare(context: Context, db: NagareDatabase): Int {
        val (file, txnCount) = withContext(Dispatchers.IO) {
            // Hold shared lock ONLY while reading consistent DB snapshot (released before file/share I/O)
            val snapshot = createSnapshot(db)
            val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val stamp = fileStampFmt.format(Instant.ofEpochMilli(snapshot.exportedAtEpochMs))
            val tmpFile = File(exportsDir, "nagare_backup_$stamp.tmp")
            val outFile = File(exportsDir, "nagare_backup_$stamp.json")

            // Atomic write: write to .tmp then rename before cleaning up old backups
            tmpFile.writeText(prettyJson.encodeToString(snapshot), Charsets.UTF_8)
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
            exportsDir.listFiles { f ->
                f.name.startsWith("nagare_backup_") && f.name != outFile.name
            }?.forEach { runCatching { it.delete() } }

            outFile to snapshot.transactions.count { it.deletedAtEpochMs == null && !it.isSandbox }
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Nagare Local Backup")
            clipData = ClipData.newRawUri("Nagare Backup JSON", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Save or Share Nagare Backup").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
        return txnCount
    }

    suspend fun parseAndValidateBackup(context: Context, uri: Uri): BackupPreview = withContext(Dispatchers.IO) {
        // Bounded streaming read prevents OOM on huge/malicious files before deserializing
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                require(total <= MAX_BACKUP_BYTES) { "Backup file exceeds 25 MB limit" }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: error("Could not read selected file")

        parseAndValidateSnapshotBytes(rawBytes)
    }

    internal fun validateSnapshot(snapshot: NagareBackupSnapshot) {
        require(snapshot.format == "nagare_backup") { "Unrecognized backup format" }
        require(snapshot.schemaVersion in 1..2) { "Unsupported backup schema version ${snapshot.schemaVersion}" }
        require(snapshot.ledgerAccounts.isNotEmpty() && snapshot.accounts.isNotEmpty()) {
            "Backup contains no accounts"
        }

        // 1. Validate unique IDs & enums on ledger accounts + required system roles
        val ledgerById = HashMap<String, BackupLedgerAccountDto>(snapshot.ledgerAccounts.size)
        val systemRoles = HashMap<SystemLedgerRole, BookClass>()
        for (la in snapshot.ledgerAccounts) {
            require(la.id.isNotBlank() && ledgerById.put(la.id, la) == null) { "Duplicate ledger account ID ${la.id}" }
            val bookClass = runCatching { BookClass.valueOf(la.bookClass) }.getOrNull()
                ?: error("Invalid bookClass ${la.bookClass}")
            la.systemRole?.let { roleStr ->
                val role = runCatching { SystemLedgerRole.valueOf(roleStr) }.getOrNull()
                    ?: error("Invalid systemRole $roleStr")
                val expectedBook = when (role) {
                    SystemLedgerRole.INCOME_ROOT -> BookClass.INCOME
                    SystemLedgerRole.EXPENSE_ROOT, SystemLedgerRole.FEES_EXPENSE -> BookClass.EXPENSE
                    SystemLedgerRole.OPENING_EQUITY, SystemLedgerRole.ADJUSTMENT_EQUITY -> BookClass.EQUITY
                }
                require(bookClass == expectedBook) { "System ledger $role must be $expectedBook, found $bookClass" }
                systemRoles[role] = bookClass
            }
        }
        for (requiredRole in SystemLedgerRole.entries) {
            require(requiredRole in systemRoles) { "Backup is missing required system ledger $requiredRole" }
        }

        // 2. Validate categories
        val categoryIds = HashSet<String>(snapshot.categories.size)
        for (c in snapshot.categories) {
            require(c.id.isNotBlank() && categoryIds.add(c.id)) { "Duplicate category ID ${c.id}" }
            require(runCatching { CategoryKind.valueOf(c.kind) }.isSuccess) { "Invalid category kind ${c.kind}" }
        }
        for (c in snapshot.categories) {
            c.parentId?.let { require(it in categoryIds) { "Category ${c.id} references missing parent $it" } }
        }

        // 3. Validate people
        val personIds = HashSet<String>(snapshot.people.size)
        for (p in snapshot.people) {
            require(p.id.isNotBlank() && personIds.add(p.id)) { "Duplicate person ID ${p.id}" }
            require(p.receivableLedgerAccountId in ledgerById) { "Person ${p.id} missing receivable ledger" }
            require(p.payableLedgerAccountId in ledgerById) { "Person ${p.id} missing payable ledger" }
        }

        // 4. Validate accounts
        val accountById = HashMap<String, BackupAccountDto>(snapshot.accounts.size)
        for (a in snapshot.accounts) {
            require(a.id.isNotBlank() && accountById.put(a.id, a) == null) { "Duplicate account ID ${a.id}" }
            require(runCatching { AccountKind.valueOf(a.kind) }.isSuccess) { "Invalid account kind ${a.kind}" }
            val la = ledgerById[a.ledgerAccountId] ?: error("Account ${a.id} missing ledgerAccountId")
            require(la.currencyCode == a.currencyCode) { "Account ${a.id} currency mismatch with ledger" }
        }

        // 5. Validate transactions
        val txnById = HashMap<String, BackupTransactionDto>(snapshot.transactions.size)
        val commandIds = HashSet<String>(snapshot.transactions.size)
        for (t in snapshot.transactions) {
            require(t.id.isNotBlank() && txnById.put(t.id, t) == null) { "Duplicate transaction ID ${t.id}" }
            require(t.commandId.isNotBlank() && commandIds.add(t.commandId)) { "Duplicate commandId ${t.commandId}" }
            val state = runCatching { LedgerState.valueOf(t.ledgerState) }.getOrNull()
                ?: error("Invalid ledgerState ${t.ledgerState}")
            require(state == LedgerState.POSTED || state == LedgerState.DRAFT) { "Unsupported ledgerState $state" }
            val entryKind = runCatching { EntryKind.valueOf(t.entryKind) }.getOrNull()
                ?: error("Invalid entryKind ${t.entryKind}")
            t.type?.let { require(runCatching { TransactionType.valueOf(it) }.isSuccess) { "Invalid type $it" } }
            require(runCatching { FeeTreatment.valueOf(t.feeTreatment) }.isSuccess) { "Invalid feeTreatment ${t.feeTreatment}" }
            require(runCatching { TransactionSource.valueOf(t.source) }.isSuccess) { "Invalid source ${t.source}" }
            if (entryKind == EntryKind.BUSINESS || entryKind == EntryKind.BILL_ALLOCATION) {
                require(t.amountPaisa > 0L && t.feePaisa >= 0L) { "Business transaction ${t.id} has invalid amounts" }
            }
            if (snapshot.schemaVersion == 1) {
                require(!t.accountId.isNullOrBlank()) { "v1 transaction ${t.id} requires accountId" }
            }
            if (t.accountId != null) {
                val acct = accountById[t.accountId] ?: error("Transaction ${t.id} references missing account ${t.accountId}")
                require(acct.currencyCode == t.currencyCode) { "Transaction ${t.id} currency differs from account" }
            } else {
                require(
                    t.type == TransactionType.BILL_EXPENSE.name ||
                        t.type == TransactionType.IOU_GIVEN.name ||
                        t.type == TransactionType.IOU_RECEIVED.name ||
                        t.type == TransactionType.IOU_SETTLEMENT.name,
                ) { "Transaction ${t.id} cannot omit accountId for type ${t.type}" }
            }
            t.counterAccountId?.let { cid ->
                val cAcct = accountById[cid] ?: error("Transaction ${t.id} references missing counterAccount $cid")
                require(cAcct.currencyCode == t.currencyCode) { "Transaction ${t.id} counterAccount currency mismatch" }
            }
            t.categoryId?.let { require(it in categoryIds) { "Transaction ${t.id} references missing category $it" } }
            t.personId?.let { require(it in personIds) { "Transaction ${t.id} references missing person $it" } }
        }

        // 6. Validate postings (FKs, uniqueness, non-zero, currency consistency, zero-sum for POSTED)
        val postingsByTxn = HashMap<String, MutableList<BackupPostingDto>>()
        val seenPostingKeys = HashSet<Pair<String, Int>>(snapshot.postings.size)
        for (p in snapshot.postings) {
            require(seenPostingKeys.add(p.transactionId to p.lineOrdinal)) {
                "Duplicate posting (${p.transactionId}, ${p.lineOrdinal})"
            }
            require(p.signedPaisa != 0L) { "Zero-valued posting on transaction ${p.transactionId}" }
            val parentTxn = txnById[p.transactionId] ?: error("Posting references missing transaction ${p.transactionId}")
            val ledgerAcct = ledgerById[p.ledgerAccountId] ?: error("Posting references missing ledger ${p.ledgerAccountId}")
            require(p.currencyCode == parentTxn.currencyCode && p.currencyCode == ledgerAcct.currencyCode) {
                "Currency mismatch on posting for transaction ${p.transactionId}"
            }
            p.categoryId?.let { require(it in categoryIds) { "Posting references missing category $it" } }
            postingsByTxn.getOrPut(p.transactionId) { mutableListOf() }.add(p)
        }
        for (t in snapshot.transactions) {
            if (t.ledgerState == LedgerState.POSTED.name) {
                val lines = postingsByTxn[t.id].orEmpty()
                require(lines.size >= 2) { "Posted transaction ${t.id} has fewer than 2 postings" }
                val sum = lines.fold(0L) { acc, line -> Math.addExact(acc, line.signedPaisa) }
                require(sum == 0L) { "Posted transaction ${t.id} is unbalanced (sum=$sum)" }
            }
        }

        // 7. Validate IOU allocations (positive, valid types, matching person, within origin & per-direction settlement capacity)
        val allocatedByOrigin = HashMap<String, Long>()
        val allocatedBySettlementAndDirection = HashMap<Pair<String, String>, Long>()
        val seenAllocPairs = HashSet<Pair<String, String>>(snapshot.iouAllocations.size)
        for (alloc in snapshot.iouAllocations) {
            require(seenAllocPairs.add(alloc.settlementTransactionId to alloc.originTransactionId)) {
                "Duplicate IOU allocation pair"
            }
            require(alloc.allocatedPrincipalPaisa > 0L) { "IOU allocation must be positive" }
            val settlement = txnById[alloc.settlementTransactionId] ?: error("IOU allocation missing settlement txn")
            val origin = txnById[alloc.originTransactionId] ?: error("IOU allocation missing origin txn")
            require(settlement.type == TransactionType.IOU_SETTLEMENT.name) { "Allocation settlement is not IOU_SETTLEMENT" }
            require(origin.type == TransactionType.IOU_GIVEN.name || origin.type == TransactionType.IOU_RECEIVED.name) {
                "Allocation origin is not an IOU"
            }
            require(settlement.personId != null && settlement.personId == origin.personId) {
                "IOU allocation person mismatch"
            }
            require(settlement.currencyCode == origin.currencyCode) { "IOU allocation currency mismatch" }

            // Only count active posted allocations against caps
            if (settlement.ledgerState == LedgerState.POSTED.name && settlement.deletedAtEpochMs == null) {
                val newOriginTotal = Math.addExact(allocatedByOrigin[origin.id] ?: 0L, alloc.allocatedPrincipalPaisa)
                require(newOriginTotal <= origin.amountPaisa) { "IOU origin ${origin.id} is over-allocated" }
                allocatedByOrigin[origin.id] = newOriginTotal

                val settleKey = settlement.id to (origin.type ?: "")
                val newSettleTotal = Math.addExact(allocatedBySettlementAndDirection[settleKey] ?: 0L, alloc.allocatedPrincipalPaisa)
                require(newSettleTotal <= settlement.amountPaisa) { "IOU settlement ${settlement.id} exceeds principal" }
                allocatedBySettlementAndDirection[settleKey] = newSettleTotal
            }
        }

        // 8. Validate custom SMS rules
        val ruleIds = HashSet<String>(snapshot.smsRules.size)
        for (r in snapshot.smsRules) {
            require(r.id.isNotBlank() && ruleIds.add(r.id)) { "Duplicate SMS rule ID ${r.id}" }
            require(runCatching { Regex(r.bodyRegex) }.isSuccess) { "Invalid bodyRegex in rule ${r.name}" }
            if (r.senderPattern.isNotBlank()) {
                require(runCatching { Regex(r.senderPattern) }.isSuccess) { "Invalid senderPattern in rule ${r.name}" }
            }
        }

        // 9. Validate v2 tables (IOU plans, installments, person notes, bills, cycles, shares, journal links)
        val planIds = HashSet<String>(snapshot.iouPlans.size)
        for (p in snapshot.iouPlans) {
            require(planIds.add(p.originTransactionId)) { "Duplicate IOU plan ${p.originTransactionId}" }
            require(p.originTransactionId in txnById) { "IOU plan missing origin transaction" }
            require(runCatching { IouScheduleKind.valueOf(p.scheduleKind) }.isSuccess) { "Invalid scheduleKind ${p.scheduleKind}" }
        }
        val seenInst = HashSet<Pair<String, Int>>(snapshot.iouInstallments.size)
        for (inst in snapshot.iouInstallments) {
            require(seenInst.add(inst.originTransactionId to inst.installmentNo)) { "Duplicate installment row" }
            require(inst.originTransactionId in planIds) { "Installment missing parent plan" }
            require(inst.installmentNo > 0 && inst.principalPaisa > 0L) { "Invalid installment values" }
        }
        val noteIds = HashSet<String>(snapshot.personNotes.size)
        for (n in snapshot.personNotes) {
            require(n.id.isNotBlank() && noteIds.add(n.id)) { "Duplicate person note ID" }
            require(n.personId in personIds) { "Person note references missing person" }
            n.transactionId?.let { require(it in txnById) { "Person note references missing transaction" } }
        }
        val billIds = HashSet<String>(snapshot.bills.size)
        for (b in snapshot.bills) {
            require(b.id.isNotBlank() && billIds.add(b.id)) { "Duplicate bill ID ${b.id}" }
            require(runCatching { BillKind.valueOf(b.billKind) }.isSuccess) { "Invalid billKind ${b.billKind}" }
            require(runCatching { BillAmountMode.valueOf(b.amountMode) }.isSuccess) { "Invalid amountMode ${b.amountMode}" }
            require(runCatching { RecurrenceUnit.valueOf(b.intervalUnit) }.isSuccess) { "Invalid intervalUnit ${b.intervalUnit}" }
            require(b.categoryId in categoryIds) { "Bill ${b.id} missing category" }
            b.defaultAccountId?.let { require(it in accountById) { "Bill ${b.id} missing defaultAccount" } }
        }
        val cycleIds = HashSet<String>(snapshot.billCycles.size)
        for (c in snapshot.billCycles) {
            require(c.id.isNotBlank() && cycleIds.add(c.id)) { "Duplicate bill cycle ID ${c.id}" }
            require(c.billId in billIds) { "Bill cycle missing parent bill" }
            require(c.categoryId in categoryIds) { "Bill cycle missing category" }
            require(c.clearingLedgerAccountId in ledgerById) { "Bill cycle missing clearing ledger" }
        }
        val shareIds = HashSet<String>(snapshot.billShares.size)
        for (s in snapshot.billShares) {
            require(s.id.isNotBlank() && shareIds.add(s.id)) { "Duplicate bill share ID ${s.id}" }
            require(s.cycleId in cycleIds) { "Bill share missing parent cycle" }
            require(s.personId in personIds) { "Bill share missing person" }
            require(s.expectedPaisa >= 0L) { "Bill share expectedPaisa must be non-negative" }
        }
        val linkTxnIds = HashSet<String>(snapshot.billJournalLinks.size)
        for (l in snapshot.billJournalLinks) {
            require(linkTxnIds.add(l.transactionId)) { "Duplicate bill journal link" }
            require(l.transactionId in txnById) { "Bill journal link missing transaction" }
            require(l.cycleId in cycleIds) { "Bill journal link missing cycle" }
            l.shareId?.let { require(it in shareIds) { "Bill journal link missing share" } }
            require(runCatching { BillJournalRole.valueOf(l.role) }.isSuccess) { "Invalid bill journal role ${l.role}" }
        }
    }

    suspend fun restoreAtomic(
        context: Context,
        db: NagareDatabase,
        snapshot: NagareBackupSnapshot,
        cloudBackupStore: CloudBackupStore? = null,
    ) = withContext(Dispatchers.IO) {
        backupRestoreMutex.withLock {
            validateSnapshot(snapshot)
            // Cancel pending capture & cloud upload workers so they cannot race the atomic wipe & restore
            runCatching {
                val wm = WorkManager.getInstance(context)
                wm.cancelUniqueWork(NagareWorkNames.CAPTURE_PROCESS)
                wm.cancelUniqueWork(NagareWorkNames.CLOUD_BACKUP_ONETIME)
            }

            val store = cloudBackupStore ?: CloudBackupStore(context.applicationContext)
            // Advance durable restoreGeneration & clear dedup HMAC BEFORE wiping DB (cancellation-safe!),
            // so even a mid-restore process death can never allow a pre-restore upload to poison post-restore state.
            withContext(NonCancellable) {
                store.onRestoreCompleted()
            }

            val dao = db.backupDao()
            db.withTransaction {
                // 1. Demote existing transactions to DRAFT so immutability triggers allow clean wipe
                dao.demoteAllTransactionsToDraft()
                dao.clearBillJournalLinks()
                dao.clearBillShares()
                dao.clearBillCycles()
                dao.clearBills()
                dao.clearIouInstallments()
                dao.clearIouPlans()
                dao.clearPersonNotes()
                dao.clearIouAllocations()
                dao.clearCapturedEventLinks()
                dao.clearRawCapturedEvents()
                dao.clearTransactionRevisions()
                dao.clearPostings()
                dao.clearTransactions()
                dao.clearBalanceObservations()
                dao.clearAccounts()
                dao.clearPeople()
                dao.clearCategories()
                dao.clearLedgerAccounts()
                dao.clearSmsRules()
                dao.clearSyncOutbox()

                // 2. Insert parent tables in FK-safe order (null out device-local raw event IDs)
                dao.insertLedgerAccounts(snapshot.ledgerAccounts.map { it.toEntity() })
                dao.insertCategories(snapshot.categories.map { it.toEntity() })
                dao.insertPeople(snapshot.people.map { it.toEntity() })
                dao.insertAccounts(snapshot.accounts.map { it.toEntity().copy(lastBankReportRawEventId = null) })
                dao.insertSmsRules(snapshot.smsRules.map { it.toEntity() })

                // 3. Insert transactions as DRAFT first, then postings, plans, bills, links, and allocations BEFORE posting!
                val draftTxns = snapshot.transactions.map {
                    it.toEntity().copy(ledgerState = LedgerState.DRAFT.name, rawMessageId = null)
                }
                dao.insertTransactions(draftTxns)
                dao.insertPostings(snapshot.postings.map { it.toEntity() })
                dao.insertBills(snapshot.bills.map { it.toEntity() })
                dao.insertBillCycles(snapshot.billCycles.map { it.toEntity() })
                dao.insertBillShares(snapshot.billShares.map { it.toEntity() })
                dao.insertBillJournalLinks(snapshot.billJournalLinks.map { it.toEntity() })
                dao.insertIouPlans(snapshot.iouPlans.map { it.toEntity() })
                dao.insertIouInstallments(snapshot.iouInstallments.map { it.toEntity() })
                dao.insertPersonNotes(snapshot.personNotes.map { it.toEntity() })
                dao.insertIouAllocations(snapshot.iouAllocations.map { it.toEntity() })

                // 4. Post non-settlement transactions first, then settlements
                for (txn in snapshot.transactions) {
                    if (txn.ledgerState == LedgerState.POSTED.name && txn.type != TransactionType.IOU_SETTLEMENT.name) {
                        dao.markTransactionPosted(txn.id)
                    }
                }
                for (txn in snapshot.transactions) {
                    if (txn.ledgerState == LedgerState.POSTED.name && txn.type == TransactionType.IOU_SETTLEMENT.name) {
                        dao.markTransactionPosted(txn.id)
                    }
                }
            }

            // Advance generation again after commit (mandatory & cancellation-safe) to fence any post-start race
            withContext(NonCancellable) {
                store.onRestoreCompleted()
            }
        }
    }

    private fun LedgerAccountEntity.toDto() = BackupLedgerAccountDto(
        id, name, bookClass, currencyCode, systemRole, personId, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun BackupLedgerAccountDto.toEntity() = LedgerAccountEntity(
        id, name, bookClass, currencyCode, systemRole, personId, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun AccountEntity.toDto() = BackupAccountDto(
        id = id,
        ledgerAccountId = ledgerAccountId,
        name = name,
        kind = kind,
        providerLabel = providerLabel,
        currencyCode = currencyCode,
        openingBalancePaisa = openingBalancePaisa,
        openingBalanceAsOfEpochMs = openingBalanceAsOfEpochMs,
        openingTransactionId = openingTransactionId,
        lastBankReportedBalancePaisa = lastBankReportedBalancePaisa,
        lastBankReportedBalanceAtEpochMs = lastBankReportedBalanceAtEpochMs,
        lastBankReportCapturedAtEpochMs = lastBankReportCapturedAtEpochMs,
        lastBankReportedBalanceKind = lastBankReportedBalanceKind,
        lastBankReportRawEventId = lastBankReportRawEventId,
        institutionCode = institutionCode,
        maskedIdentifier = maskedIdentifier,
        colorToken = colorToken,
        iconToken = iconToken,
        sortOrder = sortOrder,
        isArchived = isArchived,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs,
        revision = revision,
        originDeviceId = originDeviceId,
    )

    private fun BackupAccountDto.toEntity() = AccountEntity(
        id = id,
        ledgerAccountId = ledgerAccountId,
        name = name,
        kind = kind,
        providerLabel = providerLabel,
        currencyCode = currencyCode,
        openingBalancePaisa = openingBalancePaisa,
        openingBalanceAsOfEpochMs = openingBalanceAsOfEpochMs,
        openingTransactionId = openingTransactionId,
        lastBankReportedBalancePaisa = lastBankReportedBalancePaisa,
        lastBankReportedBalanceAtEpochMs = lastBankReportedBalanceAtEpochMs,
        lastBankReportCapturedAtEpochMs = lastBankReportCapturedAtEpochMs,
        lastBankReportedBalanceKind = lastBankReportedBalanceKind,
        lastBankReportRawEventId = lastBankReportRawEventId,
        institutionCode = institutionCode,
        maskedIdentifier = maskedIdentifier,
        colorToken = colorToken,
        iconToken = iconToken,
        sortOrder = sortOrder,
        isArchived = isArchived,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs,
        revision = revision,
        originDeviceId = originDeviceId,
    )

    private fun CategoryEntity.toDto() = BackupCategoryDto(
        id, name, parentId, kind, colorToken, iconToken, sortOrder, isArchived, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun BackupCategoryDto.toEntity() = CategoryEntity(
        id, name, parentId, kind, colorToken, iconToken, sortOrder, isArchived, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun PersonEntity.toDto() = BackupPersonDto(
        id, displayName, normalizedPhone, notes, receivableLedgerAccountId, payableLedgerAccountId, isArchived, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun BackupPersonDto.toEntity() = PersonEntity(
        id, displayName, normalizedPhone, notes, receivableLedgerAccountId, payableLedgerAccountId, isArchived, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun TransactionEntity.toDto() = BackupTransactionDto(
        id, type, entryKind, ledgerState, accountId, counterAccountId, amountPaisa, feePaisa, feeTreatment, currencyCode,
        categoryId, personId, personName, merchant, note, needsNote, isSandbox, source, rawMessageId,
        externalRefScope, externalRefId, externalRefType, occurredAtEpochMs, timeZoneIdAtEntry, relatedTransactionId,
        commandId, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun BackupTransactionDto.toEntity() = TransactionEntity(
        id, type, entryKind, ledgerState, accountId, counterAccountId, amountPaisa, feePaisa, feeTreatment, currencyCode,
        categoryId, personId, personName, merchant, note, needsNote, isSandbox, source, rawMessageId,
        externalRefScope, externalRefId, externalRefType, occurredAtEpochMs, timeZoneIdAtEntry, relatedTransactionId,
        commandId, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun PostingEntity.toDto() = BackupPostingDto(
        transactionId, lineOrdinal, ledgerAccountId, signedPaisa, currencyCode, component, categoryId, occurredAtEpochMs,
    )

    private fun BackupPostingDto.toEntity() = PostingEntity(
        transactionId, lineOrdinal, ledgerAccountId, signedPaisa, currencyCode, component, categoryId, occurredAtEpochMs,
    )

    private fun IouAllocationEntity.toDto() = BackupIouAllocationDto(
        settlementTransactionId, originTransactionId, allocatedPrincipalPaisa,
    )

    private fun BackupIouAllocationDto.toEntity() = IouAllocationEntity(
        settlementTransactionId, originTransactionId, allocatedPrincipalPaisa,
    )

    private fun SmsRuleEntity.toDto() = BackupSmsRuleDto(
        id, name, providerCode, enabled, priority, senderPattern, packageName, bodyRegex, transactionType,
        defaultAccountId, defaultCategoryId, defaultNote, sourceSample, createdAtEpochMs, updatedAtEpochMs,
    )

    private fun BackupSmsRuleDto.toEntity() = SmsRuleEntity(
        id, name, providerCode, enabled, priority, senderPattern, packageName, bodyRegex, transactionType,
        defaultAccountId, defaultCategoryId, defaultNote, sourceSample, createdAtEpochMs, updatedAtEpochMs,
    )

    private fun IouPlanEntity.toDto() = BackupIouPlanDto(
        originTransactionId = originTransactionId, scheduleKind = scheduleKind, firstDueEpochDay = firstDueEpochDay,
        intervalUnit = intervalUnit, intervalCount = intervalCount, anchorDayOfMonth = anchorDayOfMonth,
        notes = notes, createdAtEpochMs = createdAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs, revision = revision, originDeviceId = originDeviceId,
    )

    private fun BackupIouPlanDto.toEntity() = IouPlanEntity(
        originTransactionId = originTransactionId, scheduleKind = scheduleKind, firstDueEpochDay = firstDueEpochDay,
        intervalUnit = intervalUnit, intervalCount = intervalCount, anchorDayOfMonth = anchorDayOfMonth,
        notes = notes, createdAtEpochMs = createdAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs, revision = revision, originDeviceId = originDeviceId,
    )

    private fun IouInstallmentEntity.toDto() = BackupIouInstallmentDto(
        originTransactionId = originTransactionId, installmentNo = installmentNo, dueEpochDay = dueEpochDay,
        principalPaisa = principalPaisa, notes = notes,
    )

    private fun BackupIouInstallmentDto.toEntity() = IouInstallmentEntity(
        originTransactionId = originTransactionId, installmentNo = installmentNo, dueEpochDay = dueEpochDay,
        principalPaisa = principalPaisa, notes = notes,
    )

    private fun PersonNoteEntity.toDto() = BackupPersonNoteDto(
        id = id, personId = personId, body = body, occurredAtEpochMs = occurredAtEpochMs,
        transactionId = transactionId, createdAtEpochMs = createdAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs, revision = revision, originDeviceId = originDeviceId,
    )

    private fun BackupPersonNoteDto.toEntity() = PersonNoteEntity(
        id = id, personId = personId, body = body, occurredAtEpochMs = occurredAtEpochMs,
        transactionId = transactionId, createdAtEpochMs = createdAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs, revision = revision, originDeviceId = originDeviceId,
    )

    private fun BillEntity.toDto() = BackupBillDto(
        id = id, name = name, billKind = billKind, providerLabel = providerLabel,
        consumerReference = consumerReference, categoryId = categoryId, defaultAccountId = defaultAccountId,
        currencyCode = currencyCode, amountMode = amountMode, fixedAmountPaisa = fixedAmountPaisa,
        estimatedAmountPaisa = estimatedAmountPaisa, intervalUnit = intervalUnit, intervalCount = intervalCount,
        firstDueEpochDay = firstDueEpochDay, anchorDayOfMonth = anchorDayOfMonth, endEpochDay = endEpochDay,
        reminderDaysBefore = reminderDaysBefore, isSharedFunded = isSharedFunded,
        defaultContributorsCsv = defaultContributorsCsv, isArchived = isArchived, notes = notes,
        createdAtEpochMs = createdAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs, revision = revision, originDeviceId = originDeviceId,
    )

    private fun BackupBillDto.toEntity() = BillEntity(
        id = id, name = name, billKind = billKind, providerLabel = providerLabel,
        consumerReference = consumerReference, categoryId = categoryId, defaultAccountId = defaultAccountId,
        currencyCode = currencyCode, amountMode = amountMode, fixedAmountPaisa = fixedAmountPaisa,
        estimatedAmountPaisa = estimatedAmountPaisa, intervalUnit = intervalUnit, intervalCount = intervalCount,
        firstDueEpochDay = firstDueEpochDay, anchorDayOfMonth = anchorDayOfMonth, endEpochDay = endEpochDay,
        reminderDaysBefore = reminderDaysBefore, isSharedFunded = isSharedFunded,
        defaultContributorsCsv = defaultContributorsCsv, isArchived = isArchived, notes = notes,
        createdAtEpochMs = createdAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs, revision = revision, originDeviceId = originDeviceId,
    )

    private fun BillCycleEntity.toDto() = BackupBillCycleDto(
        id = id, billId = billId, scheduledDueEpochDay = scheduledDueEpochDay, dueEpochDay = dueEpochDay,
        periodStartEpochDay = periodStartEpochDay, periodEndExclusiveEpochDay = periodEndExclusiveEpochDay,
        amountMode = amountMode, amountPaisa = amountPaisa, externalDirectPaidPaisa = externalDirectPaidPaisa,
        currencyCode = currencyCode, categoryId = categoryId, clearingLedgerAccountId = clearingLedgerAccountId,
        skippedAtEpochMs = skippedAtEpochMs, notes = notes, createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs, deletedAtEpochMs = deletedAtEpochMs, revision = revision,
        originDeviceId = originDeviceId,
    )

    private fun BackupBillCycleDto.toEntity() = BillCycleEntity(
        id = id, billId = billId, scheduledDueEpochDay = scheduledDueEpochDay, dueEpochDay = dueEpochDay,
        periodStartEpochDay = periodStartEpochDay, periodEndExclusiveEpochDay = periodEndExclusiveEpochDay,
        amountMode = amountMode, amountPaisa = amountPaisa, externalDirectPaidPaisa = externalDirectPaidPaisa,
        currencyCode = currencyCode, categoryId = categoryId, clearingLedgerAccountId = clearingLedgerAccountId,
        skippedAtEpochMs = skippedAtEpochMs, notes = notes, createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs, deletedAtEpochMs = deletedAtEpochMs, revision = revision,
        originDeviceId = originDeviceId,
    )

    private fun BillShareEntity.toDto() = BackupBillShareDto(
        id = id, cycleId = cycleId, personId = personId, expectedPaisa = expectedPaisa, notes = notes,
        createdAtEpochMs = createdAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs, revision = revision, originDeviceId = originDeviceId,
    )

    private fun BackupBillShareDto.toEntity() = BillShareEntity(
        id = id, cycleId = cycleId, personId = personId, expectedPaisa = expectedPaisa, notes = notes,
        createdAtEpochMs = createdAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs, revision = revision, originDeviceId = originDeviceId,
    )

    private fun BillJournalLinkEntity.toDto() = BackupBillJournalLinkDto(
        transactionId = transactionId, cycleId = cycleId, shareId = shareId, role = role,
        operationGroupId = operationGroupId, createdAtEpochMs = createdAtEpochMs,
    )

    private fun BackupBillJournalLinkDto.toEntity() = BillJournalLinkEntity(
        transactionId = transactionId, cycleId = cycleId, shareId = shareId, role = role,
        operationGroupId = operationGroupId, createdAtEpochMs = createdAtEpochMs,
    )
}

package pk.nagare.app.feature.settings

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pk.nagare.core.database.NagareDatabase
import pk.nagare.core.database.entity.AccountEntity
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.entity.IouAllocationEntity
import pk.nagare.core.database.entity.LedgerAccountEntity
import pk.nagare.core.database.entity.PersonEntity
import pk.nagare.core.database.entity.PostingEntity
import pk.nagare.core.database.entity.SmsRuleEntity
import pk.nagare.core.database.entity.TransactionEntity
import pk.nagare.core.model.LedgerState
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
    val accountId: String,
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
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val fileStampFmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
        .withZone(ZoneId.of("Asia/Karachi"))

    suspend fun exportAndShare(context: Context, db: NagareDatabase): Int {
        val (file, txnCount) = withContext(Dispatchers.IO) {
            val dao = db.backupDao()
            val snapshot = db.withTransaction {
                NagareBackupSnapshot(
                    exportedAtEpochMs = System.currentTimeMillis(),
                    ledgerAccounts = dao.getAllLedgerAccounts().map { it.toDto() },
                    accounts = dao.getAllAccounts().map { it.toDto() },
                    categories = dao.getAllCategories().map { it.toDto() },
                    people = dao.getAllPeople().map { it.toDto() },
                    transactions = dao.getAllTransactions().map { it.toDto() },
                    postings = dao.getAllPostings().map { it.toDto() },
                    iouAllocations = dao.getAllIouAllocations().map { it.toDto() },
                    smsRules = dao.getAllSmsRules().map { it.toDto() },
                )
            }
            val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
            exportsDir.listFiles { f -> f.name.startsWith("nagare_backup_") && f.name.endsWith(".json") }
                ?.forEach { runCatching { it.delete() } }

            val stamp = fileStampFmt.format(Instant.ofEpochMilli(snapshot.exportedAtEpochMs))
            val outFile = File(exportsDir, "nagare_backup_$stamp.json")
            outFile.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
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
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
        return txnCount
    }

    suspend fun parseAndValidateBackup(context: Context, uri: Uri): BackupPreview = withContext(Dispatchers.IO) {
        val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
            val bytes = stream.readBytes()
            require(bytes.size <= 25 * 1024 * 1024) { "Backup file exceeds 25 MB limit" }
            bytes.toString(Charsets.UTF_8)
        } ?: error("Could not read selected file")

        val snapshot = json.decodeFromString<NagareBackupSnapshot>(raw)
        require(snapshot.format == "nagare_backup") { "Unrecognized backup format" }
        require(snapshot.schemaVersion == 1) { "Unsupported backup schema version ${snapshot.schemaVersion}" }
        require(snapshot.ledgerAccounts.isNotEmpty() && snapshot.accounts.isNotEmpty()) {
            "Backup contains no accounts"
        }

        // Verify double-entry zero-sum invariant for every POSTED transaction before touching DB
        val postingsByTxn = snapshot.postings.groupBy { it.transactionId }
        for (txn in snapshot.transactions) {
            if (txn.ledgerState == LedgerState.POSTED.name) {
                val lines = postingsByTxn[txn.id].orEmpty()
                require(lines.size >= 2) { "Corrupt backup: posted transaction ${txn.id} has < 2 postings" }
                val byCurrency = lines.groupBy { it.currencyCode }
                for ((curr, currLines) in byCurrency) {
                    val sum = currLines.sumOf { it.signedPaisa }
                    require(sum == 0L) { "Corrupt backup: transaction ${txn.id} is unbalanced in $curr" }
                }
            }
        }

        BackupPreview(
            snapshot = snapshot,
            activeAccountCount = snapshot.accounts.count { it.deletedAtEpochMs == null && !it.isArchived },
            activeTransactionCount = snapshot.transactions.count { it.deletedAtEpochMs == null && !it.isSandbox },
            peopleCount = snapshot.people.count { it.deletedAtEpochMs == null && !it.isArchived },
            customRuleCount = snapshot.smsRules.size,
        )
    }

    suspend fun restoreAtomic(db: NagareDatabase, snapshot: NagareBackupSnapshot) = withContext(Dispatchers.IO) {
        val dao = db.backupDao()
        db.withTransaction {
            // 1. Demote existing transactions to DRAFT so immutability triggers allow clean wipe
            dao.demoteAllTransactionsToDraft()
            dao.clearIouAllocations()
            dao.clearCapturedEventLinks()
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

            // 2. Insert parent tables in FK-safe order
            dao.insertLedgerAccounts(snapshot.ledgerAccounts.map { it.toEntity() })
            dao.insertCategories(snapshot.categories.map { it.toEntity() })
            dao.insertPeople(snapshot.people.map { it.toEntity() })
            dao.insertAccounts(snapshot.accounts.map { it.toEntity() })
            dao.insertSmsRules(snapshot.smsRules.map { it.toEntity() })

            // 3. Insert transactions as DRAFT first, insert postings, then flip POSTED (triggers verify balance!)
            val draftTxns = snapshot.transactions.map { it.toEntity().copy(ledgerState = LedgerState.DRAFT.name) }
            dao.insertTransactions(draftTxns)
            dao.insertPostings(snapshot.postings.map { it.toEntity() })
            for (txn in snapshot.transactions) {
                if (txn.ledgerState == LedgerState.POSTED.name) {
                    dao.markTransactionPosted(txn.id)
                }
            }
            dao.insertIouAllocations(snapshot.iouAllocations.map { it.toEntity() })
        }
    }

    private fun LedgerAccountEntity.toDto() = BackupLedgerAccountDto(
        id, name, bookClass, currencyCode, systemRole, personId, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun BackupLedgerAccountDto.toEntity() = LedgerAccountEntity(
        id, name, bookClass, currencyCode, systemRole, personId, createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun AccountEntity.toDto() = BackupAccountDto(
        id, ledgerAccountId, name, kind, currencyCode, openingBalancePaisa, openingBalanceAsOfEpochMs, openingTransactionId,
        lastBankReportedBalancePaisa, lastBankReportedBalanceAtEpochMs, lastBankReportCapturedAtEpochMs, lastBankReportedBalanceKind,
        lastBankReportRawEventId, institutionCode, maskedIdentifier, colorToken, iconToken, sortOrder, isArchived,
        createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
    )

    private fun BackupAccountDto.toEntity() = AccountEntity(
        id, ledgerAccountId, name, kind, currencyCode, openingBalancePaisa, openingBalanceAsOfEpochMs, openingTransactionId,
        lastBankReportedBalancePaisa, lastBankReportedBalanceAtEpochMs, lastBankReportCapturedAtEpochMs, lastBankReportedBalanceKind,
        lastBankReportRawEventId, institutionCode, maskedIdentifier, colorToken, iconToken, sortOrder, isArchived,
        createdAtEpochMs, updatedAtEpochMs, deletedAtEpochMs, revision, originDeviceId,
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
}

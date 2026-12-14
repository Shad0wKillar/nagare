package pk.nagare.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import pk.nagare.core.database.entity.AccountBalanceObservationEntity
import pk.nagare.core.database.entity.AccountEntity
import pk.nagare.core.database.entity.CapturedEventTransactionLinkEntity
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.entity.IouAllocationEntity
import pk.nagare.core.database.entity.LedgerAccountEntity
import pk.nagare.core.database.entity.PendingVoiceJobEntity
import pk.nagare.core.database.entity.PersonEntity
import pk.nagare.core.database.entity.PostingEntity
import pk.nagare.core.database.entity.RawCapturedEventEntity
import pk.nagare.core.database.entity.SmsRuleEntity
import pk.nagare.core.database.entity.SyncOutboxEntity
import pk.nagare.core.database.entity.TransactionEntity
import pk.nagare.core.database.entity.TransactionRevisionEntity

data class AccountWithBalanceRow(
    val id: String,
    val ledgerAccountId: String,
    val name: String,
    val kind: String,
    val currencyCode: String,
    val bookClass: String,
    val balancePaisa: Long,
    val lastBankReportedBalancePaisa: Long?,
    val lastBankReportedBalanceAtEpochMs: Long?,
    val institutionCode: String?,
    val maskedIdentifier: String?,
    val colorToken: String,
    val iconToken: String,
    val sortOrder: Int,
    val isArchived: Boolean,
)

data class PeriodFlowTotalsRow(
    val inflowPaisa: Long,
    val outflowPaisa: Long,
    val transferVolumePaisa: Long,
)

data class CategoryTotalRow(
    val categoryId: String?,
    val categoryName: String,
    val colorToken: String,
    val iconToken: String,
    val totalPaisa: Long,
    val txnCount: Int,
)

data class PersonBalanceRow(
    val id: String,
    val displayName: String,
    val normalizedPhone: String?,
    val receivablePaisa: Long, // >0 means they owe you
    val payablePaisa: Long,    // >0 means you owe them
    val lastActivityEpochMs: Long?,
) {
    /** Positive = they owe you; Negative = you owe them. */
    val netPaisa: Long get() = receivablePaisa - payablePaisa
}

data class TransactionSummaryRow(
    val id: String,
    val type: String?,
    val entryKind: String,
    val accountId: String,
    val accountName: String,
    val counterAccountId: String?,
    val counterAccountName: String?,
    val amountPaisa: Long,
    val feePaisa: Long,
    val currencyCode: String,
    val categoryId: String?,
    val categoryName: String?,
    val categoryColorToken: String?,
    val categoryIconToken: String?,
    val personId: String?,
    val personName: String?,
    val merchant: String?,
    val note: String?,
    val needsNote: Boolean,
    val source: String,
    val rawMessageId: String?,
    val externalRefId: String?,
    val occurredAtEpochMs: Long,
)

@Dao
interface LedgerAccountDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: LedgerAccountEntity)

    @Query("SELECT * FROM ledger_accounts WHERE systemRole = :role AND currencyCode = :currency AND deletedAtEpochMs IS NULL LIMIT 1")
    suspend fun findBySystemRole(role: String, currency: String = "PKR"): LedgerAccountEntity?

    @Query("SELECT * FROM ledger_accounts WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): LedgerAccountEntity?
}

@Dao
interface AccountDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: AccountEntity)

    @Update
    suspend fun update(entity: AccountEntity)

    @Query("SELECT * FROM accounts WHERE id = :id AND deletedAtEpochMs IS NULL LIMIT 1")
    suspend fun findById(id: String): AccountEntity?

    @Query("SELECT COUNT(*) FROM accounts WHERE deletedAtEpochMs IS NULL")
    suspend fun countActive(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBalanceObservation(entity: AccountBalanceObservationEntity)

    @Query(
        """
        SELECT
            a.id AS id,
            a.ledgerAccountId AS ledgerAccountId,
            a.name AS name,
            a.kind AS kind,
            a.currencyCode AS currencyCode,
            la.bookClass AS bookClass,
            COALESCE((
                SELECT SUM(p.signedPaisa)
                FROM postings p
                INNER JOIN transactions t ON t.id = p.transactionId
                WHERE p.ledgerAccountId = a.ledgerAccountId
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS balancePaisa,
            a.lastBankReportedBalancePaisa AS lastBankReportedBalancePaisa,
            a.lastBankReportedBalanceAtEpochMs AS lastBankReportedBalanceAtEpochMs,
            a.institutionCode AS institutionCode,
            a.maskedIdentifier AS maskedIdentifier,
            a.colorToken AS colorToken,
            a.iconToken AS iconToken,
            a.sortOrder AS sortOrder,
            a.isArchived AS isArchived
        FROM accounts a
        INNER JOIN ledger_accounts la ON la.id = a.ledgerAccountId
        WHERE a.deletedAtEpochMs IS NULL
          AND (:includeArchived = 1 OR a.isArchived = 0)
        ORDER BY a.sortOrder ASC, a.name ASC
        """,
    )
    fun observeAccountsWithBalances(includeArchived: Boolean = false): Flow<List<AccountWithBalanceRow>>

    @Query(
        """
        SELECT COALESCE(SUM(p.signedPaisa), 0)
        FROM postings p
        INNER JOIN transactions t ON t.id = p.transactionId
        INNER JOIN accounts a ON a.ledgerAccountId = p.ledgerAccountId
        WHERE a.id = :accountId
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    suspend fun getAccountBalancePaisa(accountId: String): Long

    @Query(
        """
        SELECT COALESCE(SUM(p.signedPaisa), 0)
        FROM postings p
        INNER JOIN transactions t ON t.id = p.transactionId
        INNER JOIN accounts a ON a.ledgerAccountId = p.ledgerAccountId
        INNER JOIN ledger_accounts la ON la.id = a.ledgerAccountId
        WHERE a.deletedAtEpochMs IS NULL
          AND la.bookClass IN ('ASSET', 'LIABILITY')
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    fun observeTotalLiquidPaisa(): Flow<Long>
}

@Dao
interface CategoryDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: CategoryEntity)

    @Query("SELECT COUNT(*) FROM categories WHERE deletedAtEpochMs IS NULL")
    suspend fun countActive(): Int

    @Query("SELECT * FROM categories WHERE deletedAtEpochMs IS NULL AND isArchived = 0 ORDER BY sortOrder ASC, name ASC")
    fun observeActiveCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): CategoryEntity?
}

@Dao
interface PersonDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: PersonEntity)

    @Query("SELECT * FROM people WHERE id = :id AND deletedAtEpochMs IS NULL LIMIT 1")
    suspend fun findById(id: String): PersonEntity?

    @Query("SELECT * FROM people WHERE LOWER(displayName) = LOWER(:name) AND deletedAtEpochMs IS NULL LIMIT 1")
    suspend fun findByNameIgnoreCase(name: String): PersonEntity?

    @Query("SELECT * FROM people WHERE deletedAtEpochMs IS NULL AND isArchived = 0 ORDER BY displayName ASC")
    fun observeActivePeople(): Flow<List<PersonEntity>>

    @Query(
        """
        SELECT
            pe.id AS id,
            pe.displayName AS displayName,
            pe.normalizedPhone AS normalizedPhone,
            COALESCE((
                SELECT SUM(p.signedPaisa)
                FROM postings p
                INNER JOIN transactions t ON t.id = p.transactionId
                WHERE p.ledgerAccountId = pe.receivableLedgerAccountId
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS receivablePaisa,
            COALESCE((
                SELECT -SUM(p.signedPaisa)
                FROM postings p
                INNER JOIN transactions t ON t.id = p.transactionId
                WHERE p.ledgerAccountId = pe.payableLedgerAccountId
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS payablePaisa,
            (
                SELECT MAX(t.occurredAtEpochMs)
                FROM transactions t
                WHERE t.personId = pe.id
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ) AS lastActivityEpochMs
        FROM people pe
        WHERE pe.deletedAtEpochMs IS NULL AND pe.isArchived = 0
        ORDER BY pe.displayName ASC
        """,
    )
    fun observePeopleBalances(): Flow<List<PersonBalanceRow>>
}

@Dao
interface TransactionDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransaction(entity: TransactionEntity)

    @Update
    suspend fun updateTransaction(entity: TransactionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPostings(entities: List<PostingEntity>)

    @Query("DELETE FROM postings WHERE transactionId = :transactionId")
    suspend fun deletePostingsForTransaction(transactionId: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRevision(entity: TransactionRevisionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertIouAllocation(entity: IouAllocationEntity)

    @Query("SELECT * FROM transactions WHERE commandId = :commandId LIMIT 1")
    suspend fun findByCommandId(commandId: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): TransactionEntity?

    @Query(
        """
        SELECT COALESCE(SUM(ia.allocatedPrincipalPaisa), 0)
        FROM iou_allocations ia
        INNER JOIN transactions s ON s.id = ia.settlementTransactionId
        WHERE ia.originTransactionId = :originTransactionId
          AND s.ledgerState = 'POSTED'
          AND s.deletedAtEpochMs IS NULL
        """,
    )
    suspend fun getAllocatedIouPrincipalPaisa(originTransactionId: String): Long

    @Query(
        """
        SELECT * FROM transactions
        WHERE personId = :personId
          AND type = :type
          AND ledgerState = 'POSTED'
          AND deletedAtEpochMs IS NULL
          AND isSandbox = 0
        ORDER BY occurredAtEpochMs ASC, id ASC
        """,
    )
    suspend fun findOpenIousForPerson(personId: String, type: String): List<TransactionEntity>

    @Query(
        """
        SELECT COUNT(*) FROM transactions
        WHERE needsNote = 1
          AND ledgerState = 'POSTED'
          AND deletedAtEpochMs IS NULL
          AND isSandbox = 0
        """,
    )
    fun observeNeedsNoteCount(): Flow<Int>

    @Query(
        """
        SELECT
            t.id AS id,
            t.type AS type,
            t.entryKind AS entryKind,
            t.accountId AS accountId,
            a.name AS accountName,
            t.counterAccountId AS counterAccountId,
            ca.name AS counterAccountName,
            t.amountPaisa AS amountPaisa,
            t.feePaisa AS feePaisa,
            t.currencyCode AS currencyCode,
            t.categoryId AS categoryId,
            c.name AS categoryName,
            c.colorToken AS categoryColorToken,
            c.iconToken AS categoryIconToken,
            t.personId AS personId,
            COALESCE(pe.displayName, t.personName) AS personName,
            t.merchant AS merchant,
            t.note AS note,
            t.needsNote AS needsNote,
            t.source AS source,
            t.rawMessageId AS rawMessageId,
            t.externalRefId AS externalRefId,
            t.occurredAtEpochMs AS occurredAtEpochMs
        FROM transactions t
        INNER JOIN accounts a ON a.id = t.accountId
        LEFT JOIN accounts ca ON ca.id = t.counterAccountId
        LEFT JOIN categories c ON c.id = t.categoryId
        LEFT JOIN people pe ON pe.id = t.personId
        WHERE t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
          AND t.entryKind = 'BUSINESS'
          AND (:accountId IS NULL OR t.accountId = :accountId OR t.counterAccountId = :accountId)
          AND (:type IS NULL OR t.type = :type)
          AND (:categoryId IS NULL OR t.categoryId = :categoryId)
          AND (:personId IS NULL OR t.personId = :personId)
          AND (:needsNoteOnly = 0 OR t.needsNote = 1)
          AND (:startEpochMs IS NULL OR t.occurredAtEpochMs >= :startEpochMs)
          AND (:endExclusiveEpochMs IS NULL OR t.occurredAtEpochMs < :endExclusiveEpochMs)
          AND (
              :searchQuery IS NULL OR :searchQuery = ''
              OR COALESCE(t.note, '') LIKE '%' || :searchQuery || '%'
              OR COALESCE(t.merchant, '') LIKE '%' || :searchQuery || '%'
              OR COALESCE(pe.displayName, COALESCE(t.personName, '')) LIKE '%' || :searchQuery || '%'
              OR COALESCE(c.name, '') LIKE '%' || :searchQuery || '%'
              OR a.name LIKE '%' || :searchQuery || '%'
          )
        ORDER BY t.occurredAtEpochMs DESC, t.id DESC
        LIMIT :limit
        """,
    )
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
    ): Flow<List<TransactionSummaryRow>>

    /**
     * Exact period income and expense derived strictly from INCOME & EXPENSE ledger postings.
     * Transfers, ATM withdrawals, opening balances, and IOU principal are automatically excluded!
     */
    @Query(
        """
        SELECT
            COALESCE((
                SELECT -SUM(p.signedPaisa)
                FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                INNER JOIN transactions t ON t.id = p.transactionId
                WHERE la.bookClass = 'INCOME'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
                  AND t.occurredAtEpochMs >= :startEpochMs
                  AND t.occurredAtEpochMs < :endExclusiveEpochMs
                  AND (:accountId IS NULL OR t.accountId = :accountId OR t.counterAccountId = :accountId)
            ), 0) AS inflowPaisa,
            COALESCE((
                SELECT SUM(p.signedPaisa)
                FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                INNER JOIN transactions t ON t.id = p.transactionId
                WHERE la.bookClass = 'EXPENSE'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
                  AND t.occurredAtEpochMs >= :startEpochMs
                  AND t.occurredAtEpochMs < :endExclusiveEpochMs
                  AND (:accountId IS NULL OR t.accountId = :accountId OR t.counterAccountId = :accountId)
            ), 0) AS outflowPaisa,
            COALESCE((
                SELECT SUM(t.amountPaisa)
                FROM transactions t
                WHERE t.type = 'TRANSFER'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
                  AND t.occurredAtEpochMs >= :startEpochMs
                  AND t.occurredAtEpochMs < :endExclusiveEpochMs
                  AND (:accountId IS NULL OR t.accountId = :accountId OR t.counterAccountId = :accountId)
            ), 0) AS transferVolumePaisa
        """,
    )
    fun observePeriodFlowTotals(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
    ): Flow<PeriodFlowTotalsRow>

    @Query(
        """
        SELECT
            p.categoryId AS categoryId,
            COALESCE(c.name, CASE WHEN p.component = 'FEE' THEN 'Bank Fees & Tax' ELSE 'Uncategorized' END) AS categoryName,
            COALESCE(c.colorToken, 'amber') AS colorToken,
            COALESCE(c.iconToken, 'tag') AS iconToken,
            SUM(CASE WHEN :bookClass = 'INCOME' THEN -p.signedPaisa ELSE p.signedPaisa END) AS totalPaisa,
            COUNT(DISTINCT p.transactionId) AS txnCount
        FROM postings p
        INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
        INNER JOIN transactions t ON t.id = p.transactionId
        LEFT JOIN categories c ON c.id = p.categoryId
        WHERE la.bookClass = :bookClass
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
          AND t.occurredAtEpochMs >= :startEpochMs
          AND t.occurredAtEpochMs < :endExclusiveEpochMs
          AND (:accountId IS NULL OR t.accountId = :accountId OR t.counterAccountId = :accountId)
        GROUP BY COALESCE(p.categoryId, CASE WHEN p.component = 'FEE' THEN '__fee__' ELSE '__uncat__' END)
        HAVING totalPaisa > 0
        ORDER BY totalPaisa DESC
        """,
    )
    fun observeCategoryBreakdown(
        bookClass: String, // EXPENSE or INCOME
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
    ): Flow<List<CategoryTotalRow>>
}

@Dao
interface CaptureDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRawEventIgnore(entity: RawCapturedEventEntity): Long

    @Update
    suspend fun updateRawEvent(entity: RawCapturedEventEntity)

    @Query("SELECT * FROM raw_captured_events WHERE rawHash = :rawHash LIMIT 1")
    suspend fun findByHash(rawHash: String): RawCapturedEventEntity?

    @Query("SELECT * FROM raw_captured_events WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): RawCapturedEventEntity?

    @Query("SELECT * FROM raw_captured_events WHERE parseStatus IN ('RECEIVED', 'FAILED') ORDER BY capturedAtEpochMs ASC LIMIT :limit")
    suspend fun findPendingRawEvents(limit: Int = 50): List<RawCapturedEventEntity>

    @Query("SELECT * FROM raw_captured_events ORDER BY capturedAtEpochMs DESC LIMIT :limit")
    fun observeRecentRawEvents(limit: Int = 100): Flow<List<RawCapturedEventEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkEventToTransaction(link: CapturedEventTransactionLinkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSmsRule(rule: SmsRuleEntity)

    @Query("DELETE FROM sms_rules WHERE id = :id")
    suspend fun deleteSmsRule(id: String)

    @Query("SELECT * FROM sms_rules ORDER BY priority ASC, name ASC")
    fun observeSmsRules(): Flow<List<SmsRuleEntity>>

    @Query("SELECT * FROM sms_rules WHERE enabled = 1 ORDER BY priority ASC")
    suspend fun getEnabledSmsRules(): List<SmsRuleEntity>
}

@Dao
interface SyncOutboxDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: SyncOutboxEntity)

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE state IN ('WAITING_FOR_GATEWAY', 'PENDING')")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM sync_outbox ORDER BY createdAtEpochMs ASC LIMIT :limit")
    suspend fun findAll(limit: Int = 100): List<SyncOutboxEntity>
}

@Dao
interface VoiceJobDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: PendingVoiceJobEntity)

    @Query("SELECT COUNT(*) FROM pending_voice_jobs WHERE state IN ('READY', 'TRANSCRIBING', 'INTERPRETING')")
    fun observeQueuedCount(): Flow<Int>
}

package pk.nagare.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import pk.nagare.core.database.entity.AccountBalanceObservationEntity
import pk.nagare.core.database.entity.AccountEntity
import pk.nagare.core.database.entity.BillCycleEntity
import pk.nagare.core.database.entity.BillEntity
import pk.nagare.core.database.entity.BillJournalLinkEntity
import pk.nagare.core.database.entity.BillShareEntity
import pk.nagare.core.database.entity.CapturedEventTransactionLinkEntity
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.entity.IouAllocationEntity
import pk.nagare.core.database.entity.IouInstallmentEntity
import pk.nagare.core.database.entity.IouPlanEntity
import pk.nagare.core.database.entity.LedgerAccountEntity
import pk.nagare.core.database.entity.PendingVoiceJobEntity
import pk.nagare.core.database.entity.PersonEntity
import pk.nagare.core.database.entity.PersonNoteEntity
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
    val providerLabel: String?,
    val currencyCode: String,
    val bookClass: String,
    val openingBalancePaisa: Long,
    val balancePaisa: Long,
    val lastBankReportedBalancePaisa: Long?,
    val lastBankReportedBalanceAtEpochMs: Long?,
    val lastBankReportedBalanceKind: String?,
    val institutionCode: String?,
    val maskedIdentifier: String?,
    val colorToken: String,
    val iconToken: String,
    val sortOrder: Int,
    val isArchived: Boolean,
) {
    /** Positive means bank reports MORE than Nagare; negative means bank reports LESS. */
    val driftPaisa: Long? get() = lastBankReportedBalancePaisa?.let { it - balancePaisa }
}

data class PeriodFlowTotalsRow(
    val inflowPaisa: Long,
    val outflowPaisa: Long,
    val transferVolumePaisa: Long,
)

data class FlowBucketRow(
    val bucketKey: String,
    val inflowPaisa: Long,
    val outflowPaisa: Long,
)

data class CategoryTotalRow(
    val bucketKey: String,
    val categoryId: String?,
    val categoryName: String,
    val colorToken: String,
    val iconToken: String,
    val totalPaisa: Long,
    val txnCount: Int,
)

data class MerchantTotalRow(
    val merchantKey: String,
    val displayName: String,
    val totalPaisa: Long,
    val txnCount: Int,
)

data class PersonPeriodSummaryRow(
    val personId: String,
    val displayName: String,
    val totalVolumePaisa: Long,
    val txnCount: Int,
)

data class PersonBalanceRow(
    val id: String,
    val displayName: String,
    val normalizedPhone: String?,
    val notes: String?,
    val receivablePaisa: Long,
    val payablePaisa: Long,
    val heldForBillsPaisa: Long,
    val lastActivityEpochMs: Long?,
) {
    /** Positive = they owe you; Negative = you owe them. */
    val netPaisa: Long get() = receivablePaisa - payablePaisa
}

data class OpenIouRow(
    val originTransactionId: String,
    val type: String,
    val amountPaisa: Long,
    val settledPaisa: Long,
    val remainingPaisa: Long,
    val accountName: String?,
    val note: String?,
    val occurredAtEpochMs: Long,
)

data class TransactionSummaryRow(
    val id: String,
    val type: String?,
    val entryKind: String,
    val accountId: String?,
    val accountName: String?,
    val counterAccountId: String?,
    val counterAccountName: String?,
    val amountPaisa: Long,
    val feePaisa: Long,
    val feeTreatment: String,
    val accountSignedDeltaPaisa: Long, // Signed delta on primary accountId (>0 inflow/repaid, <0 outflow/paid)
    val expensePaisa: Long, // Posting-derived personal expense total (principal + fee)
    val incomePaisa: Long, // Posting-derived personal income total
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
    val relatedTransactionId: String?,
    val occurredAtEpochMs: Long,
    val revision: Long,
    val billCycleId: String?,
    val billName: String?,
    val hasInstallmentPlan: Boolean,
)

data class AccountLedgerEntryRow(
    val transactionId: String,
    val type: String?,
    val entryKind: String,
    val accountSignedDeltaPaisa: Long,
    val occurredAtEpochMs: Long,
)

@Dao
interface LedgerAccountDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: LedgerAccountEntity)

    @Update
    suspend fun update(entity: LedgerAccountEntity)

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
    suspend fun countAllNotDeleted(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBalanceObservation(entity: AccountBalanceObservationEntity)

    @Query(
        """
        SELECT
            a.id AS id,
            a.ledgerAccountId AS ledgerAccountId,
            a.name AS name,
            a.kind AS kind,
            a.providerLabel AS providerLabel,
            a.currencyCode AS currencyCode,
            la.bookClass AS bookClass,
            a.openingBalancePaisa AS openingBalancePaisa,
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
            a.lastBankReportedBalanceKind AS lastBankReportedBalanceKind,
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
        WHERE p.ledgerAccountId = :ledgerAccountId
          AND p.occurredAtEpochMs < :beforeEpochMs
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    fun observeAccountBalanceBefore(ledgerAccountId: String, beforeEpochMs: Long): Flow<Long>

    @Query(
        """
        SELECT COALESCE(SUM(p.signedPaisa), 0)
        FROM postings p
        INNER JOIN transactions t ON t.id = p.transactionId
        INNER JOIN accounts a ON a.ledgerAccountId = p.ledgerAccountId
        INNER JOIN ledger_accounts la ON la.id = a.ledgerAccountId
        WHERE a.deletedAtEpochMs IS NULL
          AND (:includeArchived = 1 OR a.isArchived = 0)
          AND la.bookClass IN ('ASSET', 'LIABILITY')
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    fun observeTotalLiquidPaisa(includeArchived: Boolean = false): Flow<Long>
}

@Dao
interface CategoryDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: CategoryEntity)

    @Update
    suspend fun update(entity: CategoryEntity)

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

    @Update
    suspend fun update(entity: PersonEntity)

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
            pe.notes AS notes,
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
            COALESCE((
                SELECT SUM(
                    MIN(
                        MAX(0, COALESCE((
                            SELECT SUM(CASE WHEN l.role = 'ADVANCE' THEN t.amountPaisa ELSE -t.amountPaisa END)
                            FROM bill_journal_links l
                            INNER JOIN transactions t ON t.id = l.transactionId
                            WHERE l.cycleId = bc.id
                              AND t.personId = pe.id
                              AND l.role IN ('ADVANCE', 'ADVANCE_REFUND')
                              AND t.ledgerState = 'POSTED'
                              AND t.deletedAtEpochMs IS NULL
                              AND t.isSandbox = 0
                        ), 0)),
                        MAX(0, -COALESCE((
                            SELECT SUM(p.signedPaisa)
                            FROM postings p
                            INNER JOIN transactions pt ON pt.id = p.transactionId
                            WHERE p.ledgerAccountId = bc.clearingLedgerAccountId
                              AND pt.ledgerState = 'POSTED'
                              AND pt.deletedAtEpochMs IS NULL
                              AND pt.isSandbox = 0
                        ), 0))
                    )
                )
                FROM bill_cycles bc
                WHERE bc.deletedAtEpochMs IS NULL
                  AND EXISTS (
                      SELECT 1 FROM bill_journal_links l2
                      INNER JOIN transactions t2 ON t2.id = l2.transactionId
                      WHERE l2.cycleId = bc.id
                        AND t2.personId = pe.id
                        AND l2.role = 'ADVANCE'
                        AND t2.ledgerState = 'POSTED'
                        AND t2.deletedAtEpochMs IS NULL
                        AND t2.isSandbox = 0
                  )
            ), 0) AS heldForBillsPaisa,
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

    @Query("SELECT * FROM postings WHERE transactionId = :transactionId ORDER BY lineOrdinal ASC")
    suspend fun findPostingsForTransaction(transactionId: String): List<PostingEntity>

    @Query(
        """
        UPDATE postings
        SET categoryId = :categoryId
        WHERE transactionId = :transactionId
          AND component = 'PRINCIPAL'
          AND ledgerAccountId IN (
              SELECT id FROM ledger_accounts WHERE bookClass IN ('INCOME', 'EXPENSE')
          )
        """,
    )
    suspend fun updatePrincipalPostingCategory(transactionId: String, categoryId: String?)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRevision(entity: TransactionRevisionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertIouAllocation(entity: IouAllocationEntity)

    @Query("DELETE FROM iou_allocations WHERE settlementTransactionId = :settlementId")
    suspend fun deleteIouAllocationsForSettlement(settlementId: String)

    @Query(
        """
        SELECT (
            EXISTS(SELECT 1 FROM transactions WHERE isSandbox = 0)
            OR EXISTS(SELECT 1 FROM people)
            OR EXISTS(SELECT 1 FROM bills)
        )
        """,
    )
    fun observeHasAnyLedgerActivity(): Flow<Boolean>

    @Query(
        """
        SELECT (
            EXISTS(SELECT 1 FROM transactions WHERE isSandbox = 0)
            OR EXISTS(SELECT 1 FROM people)
            OR EXISTS(SELECT 1 FROM bills)
        )
        """,
    )
    suspend fun hasAnyLedgerActivity(): Boolean

    @Query(
        """
        SELECT COUNT(*) FROM transactions
        WHERE (accountId = :accountId OR counterAccountId = :accountId)
          AND entryKind != 'OPENING'
          AND deletedAtEpochMs IS NULL
          AND isSandbox = 0
        """,
    )
    fun observeNonOpeningTransactionCountForAccount(accountId: String): Flow<Int>

    @Query(
        """
        SELECT COUNT(*) FROM transactions
        WHERE (accountId = :accountId OR counterAccountId = :accountId)
          AND entryKind != 'OPENING'
          AND deletedAtEpochMs IS NULL
          AND isSandbox = 0
        """,
    )
    suspend fun countNonOpeningTransactionsForAccount(accountId: String): Int

    @Query("SELECT * FROM iou_allocations WHERE settlementTransactionId = :settlementId")
    suspend fun findIouAllocationsForSettlement(settlementId: String): List<IouAllocationEntity>

    @Query("SELECT * FROM iou_allocations WHERE originTransactionId = :originId")
    suspend fun findIouAllocationsForOrigin(originId: String): List<IouAllocationEntity>

    @Query("SELECT COUNT(*) FROM transactions WHERE accountId = :accountId OR counterAccountId = :accountId")
    suspend fun countTransactionsForAccount(accountId: String): Int

    @Query("SELECT * FROM transactions WHERE commandId = :commandId LIMIT 1")
    suspend fun findByCommandId(commandId: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): TransactionEntity?

    @Query(
        """
        SELECT * FROM transactions
        WHERE externalRefScope = :scope
          AND externalRefId = :refId
          AND deletedAtEpochMs IS NULL
          AND isSandbox = 0
        LIMIT 1
        """,
    )
    suspend fun findByExternalRef(scope: String, refId: String): TransactionEntity?

    @Query(
        """
        SELECT * FROM transactions
        WHERE accountId = :accountId
          AND type = :type
          AND amountPaisa = :amountPaisa
          AND source != :excludeSource
          AND source IN ('SMS', 'NOTIFICATION')
          AND occurredAtEpochMs BETWEEN :minEpochMs AND :maxEpochMs
          AND ledgerState = 'POSTED'
          AND deletedAtEpochMs IS NULL
          AND isSandbox = 0
        ORDER BY occurredAtEpochMs DESC
        LIMIT 1
        """,
    )
    suspend fun findRecentOppositeSourceMatch(
        accountId: String,
        type: String,
        amountPaisa: Long,
        excludeSource: String,
        minEpochMs: Long,
        maxEpochMs: Long,
    ): TransactionEntity?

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
        SELECT
            t.id AS originTransactionId,
            COALESCE(t.type, '') AS type,
            t.amountPaisa AS amountPaisa,
            COALESCE(SUM(CASE WHEN s.id IS NOT NULL THEN ia.allocatedPrincipalPaisa ELSE 0 END), 0) AS settledPaisa,
            t.amountPaisa - COALESCE(SUM(CASE WHEN s.id IS NOT NULL THEN ia.allocatedPrincipalPaisa ELSE 0 END), 0) AS remainingPaisa,
            a.name AS accountName,
            t.note AS note,
            t.occurredAtEpochMs AS occurredAtEpochMs
        FROM transactions t
        LEFT JOIN accounts a ON a.id = t.accountId
        LEFT JOIN iou_allocations ia ON ia.originTransactionId = t.id
        LEFT JOIN transactions s ON s.id = ia.settlementTransactionId AND s.ledgerState = 'POSTED' AND s.deletedAtEpochMs IS NULL AND s.isSandbox = 0
        WHERE t.personId = :personId
          AND t.type IN ('IOU_GIVEN', 'IOU_RECEIVED')
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        GROUP BY t.id
        HAVING remainingPaisa > 0
        ORDER BY t.occurredAtEpochMs ASC, t.id ASC
        """,
    )
    fun observeOpenIousWithRemaining(personId: String): Flow<List<OpenIouRow>>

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
            t.feeTreatment AS feeTreatment,
            COALESCE((
                SELECT SUM(p.signedPaisa) FROM postings p
                WHERE p.transactionId = t.id AND p.ledgerAccountId = a.ledgerAccountId
            ), 0) AS accountSignedDeltaPaisa,
            COALESCE((
                SELECT SUM(p.signedPaisa) FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                WHERE p.transactionId = t.id AND la.bookClass = 'EXPENSE'
            ), 0) AS expensePaisa,
            COALESCE((
                SELECT SUM(-p.signedPaisa) FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                WHERE p.transactionId = t.id AND la.bookClass = 'INCOME'
            ), 0) AS incomePaisa,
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
            t.relatedTransactionId AS relatedTransactionId,
            t.occurredAtEpochMs AS occurredAtEpochMs,
            t.revision AS revision,
            bjl.cycleId AS billCycleId,
            b.name AS billName,
            CASE WHEN EXISTS (
                SELECT 1 FROM iou_plans ip
                WHERE ip.originTransactionId = t.id AND ip.deletedAtEpochMs IS NULL
            ) THEN 1 ELSE 0 END AS hasInstallmentPlan
        FROM transactions t
        LEFT JOIN accounts a ON a.id = t.accountId
        LEFT JOIN accounts ca ON ca.id = t.counterAccountId
        LEFT JOIN categories c ON c.id = t.categoryId
        LEFT JOIN people pe ON pe.id = t.personId
        LEFT JOIN bill_journal_links bjl ON bjl.transactionId = t.id
        LEFT JOIN bill_cycles bc ON bc.id = bjl.cycleId
        LEFT JOIN bills b ON b.id = bc.billId
        WHERE t.id = :transactionId
          AND t.deletedAtEpochMs IS NULL
        LIMIT 1
        """,
    )
    fun observeTransactionSummaryById(transactionId: String): Flow<TransactionSummaryRow?>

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
            t.feeTreatment AS feeTreatment,
            COALESCE((
                SELECT SUM(p.signedPaisa) FROM postings p
                WHERE p.transactionId = t.id AND p.ledgerAccountId = a.ledgerAccountId
            ), 0) AS accountSignedDeltaPaisa,
            COALESCE((
                SELECT SUM(p.signedPaisa) FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                WHERE p.transactionId = t.id AND la.bookClass = 'EXPENSE'
            ), 0) AS expensePaisa,
            COALESCE((
                SELECT SUM(-p.signedPaisa) FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                WHERE p.transactionId = t.id AND la.bookClass = 'INCOME'
            ), 0) AS incomePaisa,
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
            t.relatedTransactionId AS relatedTransactionId,
            t.occurredAtEpochMs AS occurredAtEpochMs,
            t.revision AS revision,
            bjl.cycleId AS billCycleId,
            b.name AS billName,
            CASE WHEN EXISTS (
                SELECT 1 FROM iou_plans ip
                WHERE ip.originTransactionId = t.id AND ip.deletedAtEpochMs IS NULL
            ) THEN 1 ELSE 0 END AS hasInstallmentPlan
        FROM transactions t
        LEFT JOIN accounts a ON a.id = t.accountId
        LEFT JOIN accounts ca ON ca.id = t.counterAccountId
        LEFT JOIN categories c ON c.id = t.categoryId
        LEFT JOIN people pe ON pe.id = t.personId
        LEFT JOIN bill_journal_links bjl ON bjl.transactionId = t.id
        LEFT JOIN bill_cycles bc ON bc.id = bjl.cycleId
        LEFT JOIN bills b ON b.id = bc.billId
        WHERE t.needsNote = 1
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        ORDER BY t.occurredAtEpochMs DESC, t.id DESC
        LIMIT 1
        """,
    )
    fun observeLatestNeedsNoteTransaction(): Flow<TransactionSummaryRow?>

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
            t.feeTreatment AS feeTreatment,
            COALESCE((
                SELECT SUM(p.signedPaisa) FROM postings p
                WHERE p.transactionId = t.id AND p.ledgerAccountId = a.ledgerAccountId
            ), 0) AS accountSignedDeltaPaisa,
            COALESCE((
                SELECT SUM(p.signedPaisa) FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                WHERE p.transactionId = t.id AND la.bookClass = 'EXPENSE'
            ), 0) AS expensePaisa,
            COALESCE((
                SELECT SUM(-p.signedPaisa) FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                WHERE p.transactionId = t.id AND la.bookClass = 'INCOME'
            ), 0) AS incomePaisa,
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
            t.relatedTransactionId AS relatedTransactionId,
            t.occurredAtEpochMs AS occurredAtEpochMs,
            t.revision AS revision,
            bjl.cycleId AS billCycleId,
            b.name AS billName,
            CASE WHEN EXISTS (
                SELECT 1 FROM iou_plans ip
                WHERE ip.originTransactionId = t.id AND ip.deletedAtEpochMs IS NULL
            ) THEN 1 ELSE 0 END AS hasInstallmentPlan
        FROM transactions t
        LEFT JOIN accounts a ON a.id = t.accountId
        LEFT JOIN accounts ca ON ca.id = t.counterAccountId
        LEFT JOIN categories c ON c.id = t.categoryId
        LEFT JOIN people pe ON pe.id = t.personId
        LEFT JOIN bill_journal_links bjl ON bjl.transactionId = t.id
        LEFT JOIN bill_cycles bc ON bc.id = bjl.cycleId
        LEFT JOIN bills b ON b.id = bc.billId
        WHERE t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
          AND (
              (:includeAdjustments = 1 AND :includeInternalAllocations = 1)
              OR (:includeAdjustments = 1 AND t.entryKind IN ('BUSINESS', 'OPENING', 'ADJUSTMENT'))
              OR (:includeInternalAllocations = 1 AND t.entryKind IN ('BUSINESS', 'BILL_ALLOCATION'))
              OR t.entryKind = 'BUSINESS'
          )
          AND (
              :accountId IS NULL
              OR t.accountId = :accountId
              OR t.counterAccountId = :accountId
              OR (
                  :includeInternalAllocations = 1
                  AND t.relatedTransactionId IS NOT NULL
                  AND EXISTS (
                      SELECT 1 FROM transactions rt
                      WHERE rt.id = t.relatedTransactionId AND rt.accountId = :accountId
                  )
              )
          )
          AND (:type IS NULL
               OR (:type = 'IOU_ALL' AND t.type IN ('IOU_GIVEN', 'IOU_RECEIVED', 'IOU_SETTLEMENT'))
               OR (:type = 'BILLS_ALL' AND t.type IN ('BILL_PAYMENT', 'BILL_EXPENSE', 'BILL_ADVANCE'))
               OR (:type = 'OPENING_ADJ' AND t.entryKind IN ('OPENING', 'ADJUSTMENT'))
               OR t.type = :type)
          AND (
              :categoryId IS NULL
              OR t.categoryId = :categoryId
              OR EXISTS (
                  SELECT 1 FROM postings pc
                  WHERE pc.transactionId = t.id AND pc.categoryId = :categoryId
              )
          )
          AND (:personId IS NULL OR t.personId = :personId)
          AND (:needsNoteOnly = 0 OR t.needsNote = 1)
          AND (:startEpochMs IS NULL OR t.occurredAtEpochMs >= :startEpochMs)
          AND (:endExclusiveEpochMs IS NULL OR t.occurredAtEpochMs < :endExclusiveEpochMs)
          AND (
              :escapedSearchQuery IS NULL OR :escapedSearchQuery = ''
              OR COALESCE(t.note, '') LIKE '%' || :escapedSearchQuery || '%' ESCAPE '\'
              OR COALESCE(t.merchant, '') LIKE '%' || :escapedSearchQuery || '%' ESCAPE '\'
              OR COALESCE(pe.displayName, COALESCE(t.personName, '')) LIKE '%' || :escapedSearchQuery || '%' ESCAPE '\'
              OR COALESCE(c.name, '') LIKE '%' || :escapedSearchQuery || '%' ESCAPE '\'
              OR COALESCE(a.name, '') LIKE '%' || :escapedSearchQuery || '%' ESCAPE '\'
              OR COALESCE(ca.name, '') LIKE '%' || :escapedSearchQuery || '%' ESCAPE '\'
              OR COALESCE(t.externalRefId, '') LIKE '%' || :escapedSearchQuery || '%' ESCAPE '\'
              OR COALESCE(b.name, '') LIKE '%' || :escapedSearchQuery || '%' ESCAPE '\'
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
        includeAdjustments: Boolean = false,
        includeInternalAllocations: Boolean = false,
        startEpochMs: Long? = null,
        endExclusiveEpochMs: Long? = null,
        escapedSearchQuery: String? = null,
        limit: Int = 500,
    ): Flow<List<TransactionSummaryRow>>

    @Query(
        """
        SELECT
            t.id AS transactionId,
            t.type AS type,
            t.entryKind AS entryKind,
            SUM(p.signedPaisa) AS accountSignedDeltaPaisa,
            t.occurredAtEpochMs AS occurredAtEpochMs
        FROM postings p
        INNER JOIN transactions t ON t.id = p.transactionId
        WHERE p.ledgerAccountId = :ledgerAccountId
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
          AND (:startEpochMs IS NULL OR p.occurredAtEpochMs >= :startEpochMs)
          AND (:endExclusiveEpochMs IS NULL OR p.occurredAtEpochMs < :endExclusiveEpochMs)
        GROUP BY t.id
        ORDER BY t.occurredAtEpochMs ASC, t.id ASC
        """,
    )
    fun observeAccountLedgerEntries(
        ledgerAccountId: String,
        startEpochMs: Long? = null,
        endExclusiveEpochMs: Long? = null,
    ): Flow<List<AccountLedgerEntryRow>>

    /**
     * Single-pass period cashflow totals over postings, properly attributing transfer fees
     * ONLY to the paying account (ADDED_TO_SOURCE -> accountId, WITHHELD -> counterAccountId).
     */
    @Query(
        """
        SELECT
            COALESCE((
                SELECT SUM(CASE WHEN la.bookClass = 'INCOME' THEN -p.signedPaisa ELSE 0 END)
                FROM postings p
                INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
                INNER JOIN transactions t ON t.id = p.transactionId
                WHERE la.bookClass = 'INCOME'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
                  AND p.occurredAtEpochMs >= :startEpochMs
                  AND p.occurredAtEpochMs < :endExclusiveEpochMs
                  AND (:accountId IS NULL OR t.accountId = :accountId)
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
                  AND p.occurredAtEpochMs >= :startEpochMs
                  AND p.occurredAtEpochMs < :endExclusiveEpochMs
                  AND (
                      :accountId IS NULL
                      OR (p.component != 'FEE' AND (t.accountId = :accountId OR (t.accountId IS NULL AND t.relatedTransactionId IS NOT NULL AND EXISTS (SELECT 1 FROM transactions rt WHERE rt.id = t.relatedTransactionId AND rt.accountId = :accountId))))
                      OR (p.component = 'FEE' AND t.feeTreatment != 'WITHHELD_FROM_DESTINATION' AND t.accountId = :accountId)
                      OR (p.component = 'FEE' AND t.feeTreatment = 'WITHHELD_FROM_DESTINATION' AND COALESCE(t.counterAccountId, t.accountId) = :accountId)
                  )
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
            CAST((p.occurredAtEpochMs + :tzOffsetMs) / 86400000 AS TEXT) AS bucketKey,
            COALESCE(SUM(CASE WHEN la.bookClass = 'INCOME' THEN -p.signedPaisa ELSE 0 END), 0) AS inflowPaisa,
            COALESCE(SUM(CASE WHEN la.bookClass = 'EXPENSE' THEN p.signedPaisa ELSE 0 END), 0) AS outflowPaisa
        FROM postings p
        INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
        INNER JOIN transactions t ON t.id = p.transactionId
        WHERE la.bookClass IN ('INCOME', 'EXPENSE')
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
          AND p.occurredAtEpochMs >= :startEpochMs
          AND p.occurredAtEpochMs < :endExclusiveEpochMs
          AND (
              :accountId IS NULL
              OR (p.component != 'FEE' AND (t.accountId = :accountId OR (t.accountId IS NULL AND t.relatedTransactionId IS NOT NULL AND EXISTS (SELECT 1 FROM transactions rt WHERE rt.id = t.relatedTransactionId AND rt.accountId = :accountId))))
              OR (p.component = 'FEE' AND t.feeTreatment != 'WITHHELD_FROM_DESTINATION' AND t.accountId = :accountId)
              OR (p.component = 'FEE' AND t.feeTreatment = 'WITHHELD_FROM_DESTINATION' AND COALESCE(t.counterAccountId, t.accountId) = :accountId)
          )
        GROUP BY bucketKey
        ORDER BY bucketKey ASC
        """,
    )
    fun observeDailyFlowBuckets(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        tzOffsetMs: Long = 18_000_000L, // Asia/Karachi UTC+5
        accountId: String? = null,
    ): Flow<List<FlowBucketRow>>

    @Query(
        """
        SELECT
            strftime('%Y-%m', (p.occurredAtEpochMs + :tzOffsetMs) / 1000, 'unixepoch') AS bucketKey,
            COALESCE(SUM(CASE WHEN la.bookClass = 'INCOME' THEN -p.signedPaisa ELSE 0 END), 0) AS inflowPaisa,
            COALESCE(SUM(CASE WHEN la.bookClass = 'EXPENSE' THEN p.signedPaisa ELSE 0 END), 0) AS outflowPaisa
        FROM postings p
        INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
        INNER JOIN transactions t ON t.id = p.transactionId
        WHERE la.bookClass IN ('INCOME', 'EXPENSE')
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
          AND p.occurredAtEpochMs >= :startEpochMs
          AND p.occurredAtEpochMs < :endExclusiveEpochMs
          AND (
              :accountId IS NULL
              OR (p.component != 'FEE' AND (t.accountId = :accountId OR (t.accountId IS NULL AND t.relatedTransactionId IS NOT NULL AND EXISTS (SELECT 1 FROM transactions rt WHERE rt.id = t.relatedTransactionId AND rt.accountId = :accountId))))
              OR (p.component = 'FEE' AND t.feeTreatment != 'WITHHELD_FROM_DESTINATION' AND t.accountId = :accountId)
              OR (p.component = 'FEE' AND t.feeTreatment = 'WITHHELD_FROM_DESTINATION' AND COALESCE(t.counterAccountId, t.accountId) = :accountId)
          )
        GROUP BY bucketKey
        ORDER BY bucketKey ASC
        """,
    )
    fun observeMonthlyFlowBuckets(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        tzOffsetMs: Long = 18_000_000L,
        accountId: String? = null,
    ): Flow<List<FlowBucketRow>>

    @Query(
        """
        SELECT
            COALESCE(p.categoryId, '__uncat__') AS bucketKey,
            p.categoryId AS categoryId,
            COALESCE(c.name, 'Uncategorized') AS categoryName,
            COALESCE(c.colorToken, 'slate') AS colorToken,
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
          AND p.occurredAtEpochMs >= :startEpochMs
          AND p.occurredAtEpochMs < :endExclusiveEpochMs
          AND (
              :accountId IS NULL
              OR (p.component != 'FEE' AND (t.accountId = :accountId OR (t.accountId IS NULL AND t.relatedTransactionId IS NOT NULL AND EXISTS (SELECT 1 FROM transactions rt WHERE rt.id = t.relatedTransactionId AND rt.accountId = :accountId))))
              OR (p.component = 'FEE' AND t.feeTreatment != 'WITHHELD_FROM_DESTINATION' AND t.accountId = :accountId)
              OR (p.component = 'FEE' AND t.feeTreatment = 'WITHHELD_FROM_DESTINATION' AND COALESCE(t.counterAccountId, t.accountId) = :accountId)
          )
        GROUP BY bucketKey
        HAVING totalPaisa > 0
        ORDER BY totalPaisa DESC
        """,
    )
    fun observeCategoryBreakdown(
        bookClass: String,
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
    ): Flow<List<CategoryTotalRow>>

    @Query(
        """
        SELECT
            LOWER(TRIM(COALESCE(NULLIF(t.merchant, ''), NULLIF(t.note, '')))) AS merchantKey,
            MAX(TRIM(COALESCE(NULLIF(t.merchant, ''), NULLIF(t.note, '')))) AS displayName,
            SUM(p.signedPaisa) AS totalPaisa,
            COUNT(DISTINCT t.id) AS txnCount
        FROM postings p
        INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
        INNER JOIN transactions t ON t.id = p.transactionId
        WHERE la.bookClass = 'EXPENSE'
          AND p.component = 'PRINCIPAL'
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
          AND p.occurredAtEpochMs >= :startEpochMs
          AND p.occurredAtEpochMs < :endExclusiveEpochMs
          AND (:accountId IS NULL OR t.accountId = :accountId OR (t.accountId IS NULL AND t.relatedTransactionId IS NOT NULL AND EXISTS (SELECT 1 FROM transactions rt WHERE rt.id = t.relatedTransactionId AND rt.accountId = :accountId)))
          AND TRIM(COALESCE(NULLIF(t.merchant, ''), NULLIF(t.note, ''))) != ''
        GROUP BY merchantKey
        HAVING totalPaisa > 0
        ORDER BY totalPaisa DESC
        LIMIT :limit
        """,
    )
    fun observeTopMerchants(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
        limit: Int = 5,
    ): Flow<List<MerchantTotalRow>>

    @Query(
        """
        SELECT
            t.personId AS personId,
            COALESCE(pe.displayName, t.personName, 'Unknown') AS displayName,
            SUM(t.amountPaisa) AS totalVolumePaisa,
            COUNT(t.id) AS txnCount
        FROM transactions t
        LEFT JOIN people pe ON pe.id = t.personId
        WHERE t.personId IS NOT NULL
          AND t.entryKind != 'BILL_ALLOCATION'
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
          AND t.occurredAtEpochMs >= :startEpochMs
          AND t.occurredAtEpochMs < :endExclusiveEpochMs
          AND (:accountId IS NULL OR t.accountId = :accountId)
        GROUP BY t.personId
        ORDER BY totalVolumePaisa DESC
        LIMIT :limit
        """,
    )
    fun observeTopPeople(
        startEpochMs: Long,
        endExclusiveEpochMs: Long,
        accountId: String? = null,
        limit: Int = 5,
    ): Flow<List<PersonPeriodSummaryRow>>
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

    @Query(
        """
        SELECT * FROM raw_captured_events
        WHERE parseStatus IN ('RECEIVED', 'FAILED')
          AND attemptCount < 5
          AND (nextAttemptAtEpochMs IS NULL OR nextAttemptAtEpochMs <= :nowEpochMs)
        ORDER BY capturedAtEpochMs ASC
        LIMIT :limit
        """,
    )
    suspend fun findPendingRawEvents(nowEpochMs: Long, limit: Int = 50): List<RawCapturedEventEntity>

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

@Dao
interface BackupDao {
    @Query("SELECT * FROM ledger_accounts ORDER BY id ASC")
    suspend fun getAllLedgerAccounts(): List<LedgerAccountEntity>

    @Query("SELECT * FROM accounts ORDER BY id ASC")
    suspend fun getAllAccounts(): List<AccountEntity>

    @Query("SELECT * FROM categories ORDER BY id ASC")
    suspend fun getAllCategories(): List<CategoryEntity>

    @Query("SELECT * FROM people ORDER BY id ASC")
    suspend fun getAllPeople(): List<PersonEntity>

    @Query("SELECT * FROM transactions ORDER BY id ASC")
    suspend fun getAllTransactions(): List<TransactionEntity>

    @Query("SELECT * FROM postings ORDER BY transactionId ASC, lineOrdinal ASC")
    suspend fun getAllPostings(): List<PostingEntity>

    @Query("SELECT * FROM iou_allocations ORDER BY settlementTransactionId ASC, originTransactionId ASC")
    suspend fun getAllIouAllocations(): List<IouAllocationEntity>

    @Query("SELECT * FROM sms_rules ORDER BY id ASC")
    suspend fun getAllSmsRules(): List<SmsRuleEntity>

    @Query("SELECT * FROM iou_plans ORDER BY originTransactionId ASC")
    suspend fun getAllIouPlans(): List<IouPlanEntity>

    @Query("SELECT * FROM iou_installments ORDER BY originTransactionId ASC, installmentNo ASC")
    suspend fun getAllIouInstallments(): List<IouInstallmentEntity>

    @Query("SELECT * FROM person_notes ORDER BY id ASC")
    suspend fun getAllPersonNotes(): List<PersonNoteEntity>

    @Query("SELECT * FROM bills ORDER BY id ASC")
    suspend fun getAllBills(): List<BillEntity>

    @Query("SELECT * FROM bill_cycles ORDER BY billId ASC, scheduledDueEpochDay ASC, id ASC")
    suspend fun getAllBillCycles(): List<BillCycleEntity>

    @Query("SELECT * FROM bill_shares ORDER BY cycleId ASC, personId ASC, id ASC")
    suspend fun getAllBillShares(): List<BillShareEntity>

    @Query("SELECT * FROM bill_journal_links ORDER BY transactionId ASC")
    suspend fun getAllBillJournalLinks(): List<BillJournalLinkEntity>

    @Query("UPDATE transactions SET ledgerState = 'DRAFT'")
    suspend fun demoteAllTransactionsToDraft()

    @Query("DELETE FROM bill_journal_links")
    suspend fun clearBillJournalLinks()

    @Query("DELETE FROM bill_shares")
    suspend fun clearBillShares()

    @Query("DELETE FROM bill_cycles")
    suspend fun clearBillCycles()

    @Query("DELETE FROM bills")
    suspend fun clearBills()

    @Query("DELETE FROM iou_installments")
    suspend fun clearIouInstallments()

    @Query("DELETE FROM iou_plans")
    suspend fun clearIouPlans()

    @Query("DELETE FROM person_notes")
    suspend fun clearPersonNotes()

    @Query("DELETE FROM iou_allocations")
    suspend fun clearIouAllocations()

    @Query("DELETE FROM captured_event_transaction_links")
    suspend fun clearCapturedEventLinks()

    @Query("DELETE FROM raw_captured_events")
    suspend fun clearRawCapturedEvents()

    @Query("DELETE FROM transaction_revisions")
    suspend fun clearTransactionRevisions()

    @Query("DELETE FROM postings")
    suspend fun clearPostings()

    @Query("DELETE FROM transactions")
    suspend fun clearTransactions()

    @Query("DELETE FROM account_balance_observations")
    suspend fun clearBalanceObservations()

    @Query("DELETE FROM accounts")
    suspend fun clearAccounts()

    @Query("DELETE FROM people")
    suspend fun clearPeople()

    @Query("DELETE FROM categories")
    suspend fun clearCategories()

    @Query("DELETE FROM ledger_accounts")
    suspend fun clearLedgerAccounts()

    @Query("DELETE FROM sms_rules")
    suspend fun clearSmsRules()

    @Query("DELETE FROM sync_outbox")
    suspend fun clearSyncOutbox()

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLedgerAccounts(entities: List<LedgerAccountEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategories(entities: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPeople(entities: List<PersonEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAccounts(entities: List<AccountEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSmsRules(entities: List<SmsRuleEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransactions(entities: List<TransactionEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPostings(entities: List<PostingEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertIouAllocations(entities: List<IouAllocationEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertIouPlans(entities: List<IouPlanEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertIouInstallments(entities: List<IouInstallmentEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPersonNotes(entities: List<PersonNoteEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBills(entities: List<BillEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBillCycles(entities: List<BillCycleEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBillShares(entities: List<BillShareEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBillJournalLinks(entities: List<BillJournalLinkEntity>)

    @Query("UPDATE transactions SET ledgerState = 'POSTED' WHERE id = :id")
    suspend fun markTransactionPosted(id: String)
}

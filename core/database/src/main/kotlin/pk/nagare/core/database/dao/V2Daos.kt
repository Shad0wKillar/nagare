package pk.nagare.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import pk.nagare.core.database.entity.BillCycleEntity
import pk.nagare.core.database.entity.BillEntity
import pk.nagare.core.database.entity.BillJournalLinkEntity
import pk.nagare.core.database.entity.BillShareEntity
import pk.nagare.core.database.entity.IouInstallmentEntity
import pk.nagare.core.database.entity.IouPlanEntity
import pk.nagare.core.database.entity.PersonNoteEntity

data class BillCycleSummaryRow(
    val cycleId: String,
    val billId: String,
    val billName: String,
    val billKind: String,
    val billArchived: Boolean,
    val providerLabel: String?,
    val categoryId: String,
    val categoryName: String?,
    val defaultAccountId: String?,
    val defaultAccountName: String?,
    val isSharedFunded: Boolean,
    val defaultContributorsCsv: String?,
    val amountMode: String,
    val estimatedAmountPaisa: Long?,
    val fixedAmountPaisa: Long?,
    val amountPaisa: Long?,
    val externalDirectPaidPaisa: Long,
    val externalUserSharePaisa: Long,
    val dueEpochDay: Long,
    val scheduledDueEpochDay: Long,
    val periodStartEpochDay: Long,
    val periodEndExclusiveEpochDay: Long,
    val reminderDaysBefore: Int,
    val clearingLedgerAccountId: String,
    val skippedAtEpochMs: Long?,
    val notes: String?,
    val walletPaidPaisa: Long,
    val advancesReceivedPaisa: Long,
    val advancesRefundedPaisa: Long,
    val reimbursementsReceivedPaisa: Long,
    val expectedSharesTotalPaisa: Long,
    val clearingBalancePaisa: Long,
    val paidAtEpochMs: Long?,
) {
    val isSkipped: Boolean get() = skippedAtEpochMs != null
    val totalPaidPaisa: Long get() = walletPaidPaisa + externalDirectPaidPaisa
    val netAdvancesPaisa: Long get() = maxOf(0L, advancesReceivedPaisa - advancesRefundedPaisa)
    val totalContributionsReceivedPaisa: Long get() = netAdvancesPaisa + reimbursementsReceivedPaisa
    val personalSharePaisa: Long
        get() = amountPaisa?.let { amt ->
            val fundedOrExpected = maxOf(expectedSharesTotalPaisa, totalContributionsReceivedPaisa)
            val externalCoveredByOthers = maxOf(0L, externalDirectPaidPaisa - externalUserSharePaisa)
            maxOf(0L, amt - fundedOrExpected - externalCoveredByOthers)
        } ?: 0L
    val remainingToPayPaisa: Long
        get() = amountPaisa?.let { maxOf(0L, it - totalPaidPaisa) } ?: 0L
    val surplusPaisa: Long
        get() = if (amountPaisa != null && remainingToPayPaisa == 0L) {
            maxOf(0L, -clearingBalancePaisa)
        } else {
            0L
        }
}

data class BillShareDetailRow(
    val shareId: String,
    val cycleId: String,
    val personId: String,
    val personName: String,
    val expectedPaisa: Long,
    val notes: String?,
    val advancesReceivedPaisa: Long,
    val advancesRefundedPaisa: Long,
    val reimbursementsReceivedPaisa: Long,
    val shareReceivablePaisa: Long,
) {
    val netAdvancePaisa: Long get() = maxOf(0L, advancesReceivedPaisa - advancesRefundedPaisa)
    val totalContributedPaisa: Long get() = netAdvancePaisa + reimbursementsReceivedPaisa
    val remainingExpectedPaisa: Long get() = maxOf(0L, expectedPaisa - totalContributedPaisa)
}

@Dao
interface IouPlanDao {
    @Upsert
    suspend fun upsertPlan(plan: IouPlanEntity)

    @Update
    suspend fun updatePlan(plan: IouPlanEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertInstallments(items: List<IouInstallmentEntity>)

    @Query("DELETE FROM iou_installments WHERE originTransactionId = :originTransactionId")
    suspend fun deleteInstallmentsForOrigin(originTransactionId: String)

    @Query("SELECT * FROM iou_plans WHERE originTransactionId = :originTransactionId AND deletedAtEpochMs IS NULL LIMIT 1")
    suspend fun findPlanByOrigin(originTransactionId: String): IouPlanEntity?

    @Query("SELECT * FROM iou_plans WHERE originTransactionId = :originTransactionId AND deletedAtEpochMs IS NULL LIMIT 1")
    fun observePlanByOrigin(originTransactionId: String): Flow<IouPlanEntity?>

    @Query("SELECT * FROM iou_installments WHERE originTransactionId = :originTransactionId ORDER BY installmentNo ASC")
    suspend fun findInstallmentsForOrigin(originTransactionId: String): List<IouInstallmentEntity>

    @Query("SELECT * FROM iou_installments WHERE originTransactionId = :originTransactionId ORDER BY installmentNo ASC")
    fun observeInstallmentsForOrigin(originTransactionId: String): Flow<List<IouInstallmentEntity>>

    @Query(
        """
        SELECT i.*
        FROM iou_installments i
        INNER JOIN iou_plans p ON p.originTransactionId = i.originTransactionId
        INNER JOIN transactions t ON t.id = p.originTransactionId
        WHERE t.personId = :personId
          AND p.deletedAtEpochMs IS NULL
          AND t.deletedAtEpochMs IS NULL
          AND t.ledgerState = 'POSTED'
          AND t.isSandbox = 0
        ORDER BY i.originTransactionId ASC, i.installmentNo ASC
        """,
    )
    fun observeInstallmentsForPerson(personId: String): Flow<List<IouInstallmentEntity>>

    @Query(
        """
        SELECT p.*
        FROM iou_plans p
        INNER JOIN transactions t ON t.id = p.originTransactionId
        WHERE t.personId = :personId
          AND p.deletedAtEpochMs IS NULL
          AND t.deletedAtEpochMs IS NULL
          AND t.ledgerState = 'POSTED'
          AND t.isSandbox = 0
        """,
    )
    fun observePlansForPerson(personId: String): Flow<List<IouPlanEntity>>
}

@Dao
interface PersonNoteDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(note: PersonNoteEntity)

    @Update
    suspend fun update(note: PersonNoteEntity)

    @Query("SELECT * FROM person_notes WHERE id = :id AND deletedAtEpochMs IS NULL LIMIT 1")
    suspend fun findById(id: String): PersonNoteEntity?

    @Query(
        """
        SELECT * FROM person_notes
        WHERE personId = :personId AND deletedAtEpochMs IS NULL
        ORDER BY occurredAtEpochMs DESC, id DESC
        """,
    )
    fun observeNotesForPerson(personId: String): Flow<List<PersonNoteEntity>>
}

@Dao
interface BillDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBill(bill: BillEntity)

    @Update
    suspend fun updateBill(bill: BillEntity)

    @Query("SELECT * FROM bills WHERE id = :id AND deletedAtEpochMs IS NULL LIMIT 1")
    suspend fun findBillById(id: String): BillEntity?

    @Query("SELECT * FROM bills WHERE deletedAtEpochMs IS NULL AND isArchived = 0 ORDER BY name ASC")
    suspend fun findActiveBills(): List<BillEntity>

    @Query("SELECT * FROM bills WHERE deletedAtEpochMs IS NULL AND (:includeArchived = 1 OR isArchived = 0) ORDER BY isArchived ASC, name ASC")
    fun observeBills(includeArchived: Boolean = false): Flow<List<BillEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCycle(cycle: BillCycleEntity)

    @Update
    suspend fun updateCycle(cycle: BillCycleEntity)

    @Query("SELECT * FROM bill_cycles WHERE id = :id AND deletedAtEpochMs IS NULL LIMIT 1")
    suspend fun findCycleById(id: String): BillCycleEntity?

    @Query("SELECT * FROM bill_cycles WHERE billId = :billId AND scheduledDueEpochDay = :scheduledDueEpochDay LIMIT 1")
    suspend fun findCycleByBillAndSchedule(billId: String, scheduledDueEpochDay: Long): BillCycleEntity?

    @Query("SELECT * FROM bill_cycles WHERE billId = :billId AND deletedAtEpochMs IS NULL ORDER BY dueEpochDay DESC")
    suspend fun findCyclesForBill(billId: String): List<BillCycleEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertShare(share: BillShareEntity)

    @Update
    suspend fun updateShare(share: BillShareEntity)

    @Query("SELECT * FROM bill_shares WHERE id = :id LIMIT 1")
    suspend fun findShareById(id: String): BillShareEntity?

    @Query("SELECT * FROM bill_shares WHERE cycleId = :cycleId AND personId = :personId LIMIT 1")
    suspend fun findShareByCycleAndPerson(cycleId: String, personId: String): BillShareEntity?

    @Query("SELECT * FROM bill_shares WHERE cycleId = :cycleId AND deletedAtEpochMs IS NULL ORDER BY id ASC")
    suspend fun findActiveSharesForCycle(cycleId: String): List<BillShareEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertJournalLink(link: BillJournalLinkEntity)

    @Query("SELECT * FROM bill_journal_links WHERE transactionId = :transactionId LIMIT 1")
    suspend fun findLinkByTransactionId(transactionId: String): BillJournalLinkEntity?

    @Query("SELECT * FROM bill_journal_links WHERE operationGroupId = :groupId")
    suspend fun findLinksByGroupId(groupId: String): List<BillJournalLinkEntity>

    @Query("SELECT * FROM bill_journal_links WHERE cycleId = :cycleId ORDER BY createdAtEpochMs ASC")
    suspend fun findLinksForCycle(cycleId: String): List<BillJournalLinkEntity>

    @Query(
        """
        SELECT COALESCE(SUM(t.amountPaisa), 0)
        FROM bill_journal_links bjl
        INNER JOIN transactions t ON t.id = bjl.transactionId
        WHERE bjl.cycleId = :cycleId
          AND bjl.role = :role
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    suspend fun sumActiveLinkedAmountByRole(cycleId: String, role: String): Long

    @Query(
        """
        SELECT COALESCE(SUM(t.amountPaisa), 0)
        FROM bill_journal_links bjl
        INNER JOIN transactions t ON t.id = bjl.transactionId
        WHERE bjl.shareId = :shareId
          AND bjl.role = :role
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    suspend fun sumActiveShareAmountByRole(shareId: String, role: String): Long

    @Query(
        """
        SELECT COALESCE(SUM(p.signedPaisa), 0)
        FROM postings p
        INNER JOIN ledger_accounts la ON la.id = p.ledgerAccountId
        INNER JOIN transactions t ON t.id = p.transactionId
        INNER JOIN bill_journal_links l ON l.transactionId = t.id
        WHERE l.cycleId = :cycleId
          AND la.bookClass = 'EXPENSE'
          AND p.component = 'PRINCIPAL'
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    suspend fun sumActiveExpensePrincipalForCycle(cycleId: String): Long

    @Query(
        """
        SELECT COALESCE(SUM(p.signedPaisa), 0)
        FROM postings p
        INNER JOIN transactions t ON t.id = p.transactionId
        WHERE p.ledgerAccountId = :clearingLedgerAccountId
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    suspend fun getClearingBalancePaisa(clearingLedgerAccountId: String): Long

    @Query(
        """
        SELECT
            bc.id AS cycleId,
            b.id AS billId,
            b.name AS billName,
            b.billKind AS billKind,
            b.isArchived AS billArchived,
            b.providerLabel AS providerLabel,
            bc.categoryId AS categoryId,
            c.name AS categoryName,
            b.defaultAccountId AS defaultAccountId,
            da.name AS defaultAccountName,
            b.isSharedFunded AS isSharedFunded,
            b.defaultContributorsCsv AS defaultContributorsCsv,
            bc.amountMode AS amountMode,
            b.estimatedAmountPaisa AS estimatedAmountPaisa,
            b.fixedAmountPaisa AS fixedAmountPaisa,
            bc.amountPaisa AS amountPaisa,
            bc.externalDirectPaidPaisa AS externalDirectPaidPaisa,
            COALESCE((
                SELECT SUM(t.amountPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions t ON t.id = l.transactionId
                WHERE l.cycleId = bc.id
                  AND l.role = 'DIRECT_EXTERNAL_SETTLEMENT'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS externalUserSharePaisa,
            bc.dueEpochDay AS dueEpochDay,
            bc.scheduledDueEpochDay AS scheduledDueEpochDay,
            bc.periodStartEpochDay AS periodStartEpochDay,
            bc.periodEndExclusiveEpochDay AS periodEndExclusiveEpochDay,
            b.reminderDaysBefore AS reminderDaysBefore,
            bc.clearingLedgerAccountId AS clearingLedgerAccountId,
            bc.skippedAtEpochMs AS skippedAtEpochMs,
            bc.notes AS notes,
            COALESCE((
                SELECT SUM(t.amountPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions t ON t.id = l.transactionId
                WHERE l.cycleId = bc.id
                  AND l.role = 'PROVIDER_PAYMENT'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS walletPaidPaisa,
            COALESCE((
                SELECT SUM(t.amountPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions t ON t.id = l.transactionId
                WHERE l.cycleId = bc.id
                  AND l.role = 'ADVANCE'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS advancesReceivedPaisa,
            COALESCE((
                SELECT SUM(t.amountPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions t ON t.id = l.transactionId
                WHERE l.cycleId = bc.id
                  AND l.role = 'ADVANCE_REFUND'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS advancesRefundedPaisa,
            COALESCE((
                SELECT SUM(ia.allocatedPrincipalPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions o ON o.id = l.transactionId
                INNER JOIN iou_allocations ia ON ia.originTransactionId = o.id
                INNER JOIN transactions s ON s.id = ia.settlementTransactionId
                WHERE l.cycleId = bc.id
                  AND l.role = 'SHARE_RECEIVABLE'
                  AND o.ledgerState = 'POSTED'
                  AND o.deletedAtEpochMs IS NULL
                  AND o.isSandbox = 0
                  AND s.ledgerState = 'POSTED'
                  AND s.deletedAtEpochMs IS NULL
                  AND s.isSandbox = 0
            ), 0) AS reimbursementsReceivedPaisa,
            COALESCE((
                SELECT SUM(bs.expectedPaisa)
                FROM bill_shares bs
                WHERE bs.cycleId = bc.id
                  AND bs.deletedAtEpochMs IS NULL
            ), 0) AS expectedSharesTotalPaisa,
            COALESCE((
                SELECT SUM(p.signedPaisa)
                FROM postings p
                INNER JOIN transactions t ON t.id = p.transactionId
                WHERE p.ledgerAccountId = bc.clearingLedgerAccountId
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS clearingBalancePaisa,
            (
                SELECT MAX(t.occurredAtEpochMs)
                FROM bill_journal_links l
                INNER JOIN transactions t ON t.id = l.transactionId
                WHERE l.cycleId = bc.id
                  AND l.role IN ('PROVIDER_PAYMENT', 'DIRECT_EXTERNAL_SETTLEMENT')
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ) AS paidAtEpochMs
        FROM bill_cycles bc
        INNER JOIN bills b ON b.id = bc.billId
        LEFT JOIN categories c ON c.id = bc.categoryId
        LEFT JOIN accounts da ON da.id = b.defaultAccountId
        WHERE bc.deletedAtEpochMs IS NULL
          AND b.deletedAtEpochMs IS NULL
          AND (:includeArchived = 1 OR b.isArchived = 0)
          AND (:billId IS NULL OR bc.billId = :billId)
          AND (:cycleId IS NULL OR bc.id = :cycleId)
          AND (:startEpochDay IS NULL OR bc.dueEpochDay >= :startEpochDay)
          AND (:endExclusiveEpochDay IS NULL OR bc.dueEpochDay < :endExclusiveEpochDay)
        ORDER BY bc.dueEpochDay ASC, b.name ASC
        """,
    )
    fun observeBillCycleSummaries(
        billId: String? = null,
        cycleId: String? = null,
        startEpochDay: Long? = null,
        endExclusiveEpochDay: Long? = null,
        includeArchived: Boolean = false,
    ): Flow<List<BillCycleSummaryRow>>

    @Query(
        """
        SELECT
            bs.id AS shareId,
            bs.cycleId AS cycleId,
            bs.personId AS personId,
            pe.displayName AS personName,
            bs.expectedPaisa AS expectedPaisa,
            bs.notes AS notes,
            COALESCE((
                SELECT SUM(t.amountPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions t ON t.id = l.transactionId
                WHERE l.shareId = bs.id
                  AND l.role = 'ADVANCE'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS advancesReceivedPaisa,
            COALESCE((
                SELECT SUM(t.amountPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions t ON t.id = l.transactionId
                WHERE l.shareId = bs.id
                  AND l.role = 'ADVANCE_REFUND'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS advancesRefundedPaisa,
            COALESCE((
                SELECT SUM(ia.allocatedPrincipalPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions o ON o.id = l.transactionId
                INNER JOIN iou_allocations ia ON ia.originTransactionId = o.id
                INNER JOIN transactions s ON s.id = ia.settlementTransactionId
                WHERE l.shareId = bs.id
                  AND l.role = 'SHARE_RECEIVABLE'
                  AND o.ledgerState = 'POSTED'
                  AND o.deletedAtEpochMs IS NULL
                  AND o.isSandbox = 0
                  AND s.ledgerState = 'POSTED'
                  AND s.deletedAtEpochMs IS NULL
                  AND s.isSandbox = 0
            ), 0) AS reimbursementsReceivedPaisa,
            COALESCE((
                SELECT SUM(t.amountPaisa)
                FROM bill_journal_links l
                INNER JOIN transactions t ON t.id = l.transactionId
                WHERE l.shareId = bs.id
                  AND l.role = 'SHARE_RECEIVABLE'
                  AND t.ledgerState = 'POSTED'
                  AND t.deletedAtEpochMs IS NULL
                  AND t.isSandbox = 0
            ), 0) AS shareReceivablePaisa
        FROM bill_shares bs
        INNER JOIN people pe ON pe.id = bs.personId
        WHERE bs.cycleId = :cycleId
          AND bs.deletedAtEpochMs IS NULL
        ORDER BY pe.displayName ASC
        """,
    )
    fun observeBillShares(cycleId: String): Flow<List<BillShareDetailRow>>

    @Query(
        """
        SELECT DISTINCT t.id
        FROM bill_journal_links l
        INNER JOIN transactions t ON t.id = l.transactionId
        WHERE l.cycleId = :cycleId
          AND t.ledgerState = 'POSTED'
          AND t.deletedAtEpochMs IS NULL
          AND t.isSandbox = 0
        """,
    )
    suspend fun findActiveTransactionIdsForCycle(cycleId: String): List<String>
}

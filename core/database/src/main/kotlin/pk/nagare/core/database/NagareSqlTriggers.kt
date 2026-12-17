package pk.nagare.core.database

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Narrowly scoped SQLite triggers & partial unique indexes enforcing double-entry,
 * IOU allocation, bill link, and capture deduplication invariants that Room annotations
 * cannot express directly.
 */
object NagareSqlTriggers {

    fun dropForMigration(db: SupportSQLiteDatabase) {
        val triggers = listOf(
            "trg_posting_nonzero_insert",
            "trg_posting_nonzero_update",
            "trg_txn_business_positive_insert",
            "trg_txn_business_positive_update",
            "trg_txn_no_direct_posted_insert",
            "trg_txn_balanced_before_post_update",
            "trg_posting_immutable_while_posted_insert",
            "trg_posting_immutable_while_posted_update",
            "trg_posting_immutable_while_posted_delete",
            "trg_v2_posted_header_immutable",
            "trg_v2_allocation_insert",
            "trg_v2_allocation_no_update",
            "trg_v2_allocation_delete_draft_only",
            "trg_v2_bill_link_insert",
        )
        for (t in triggers) {
            db.execSQL("DROP TRIGGER IF EXISTS $t;")
        }
        db.execSQL("DROP INDEX IF EXISTS idx_txn_unique_active_external_ref;")
    }

    fun install(db: SupportSQLiteDatabase) {
        installPartialIndexes(db)
        installTriggersOnly(db)
    }

    fun installPartialIndexes(db: SupportSQLiteDatabase) {
        // 0. Partial unique index preventing duplicate active transactions for the same scoped external ref (TID/RRN)
        // Installed in onCreate/onOpen (AFTER Room's onValidateSchema) so migrations never trip TableInfo index checks.
        db.execSQL(
            """
            CREATE UNIQUE INDEX IF NOT EXISTS idx_txn_unique_active_external_ref
            ON transactions (externalRefScope, externalRefId)
            WHERE externalRefId IS NOT NULL AND deletedAtEpochMs IS NULL AND isSandbox = 0;
            """.trimIndent(),
        )
    }

    fun installTriggersOnly(db: SupportSQLiteDatabase) {

        // 1. Forbid zero-valued postings
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_posting_nonzero_insert
            BEFORE INSERT ON postings
            WHEN NEW.signedPaisa = 0
            BEGIN
                SELECT RAISE(ABORT, 'Zero-valued posting is forbidden');
            END;
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_posting_nonzero_update
            BEFORE UPDATE ON postings
            WHEN NEW.signedPaisa = 0
            BEGIN
                SELECT RAISE(ABORT, 'Zero-valued posting is forbidden');
            END;
            """.trimIndent(),
        )

        // 2. Business & bill-allocation transactions must have positive principal and non-negative fee
        db.execSQL("DROP TRIGGER IF EXISTS trg_txn_business_positive_insert;")
        db.execSQL(
            """
            CREATE TRIGGER trg_txn_business_positive_insert
            BEFORE INSERT ON transactions
            WHEN NEW.entryKind IN ('BUSINESS', 'BILL_ALLOCATION') AND (NEW.amountPaisa <= 0 OR NEW.feePaisa < 0)
            BEGIN
                SELECT RAISE(ABORT, 'Transaction must have positive amountPaisa and non-negative feePaisa');
            END;
            """.trimIndent(),
        )
        db.execSQL("DROP TRIGGER IF EXISTS trg_txn_business_positive_update;")
        db.execSQL(
            """
            CREATE TRIGGER trg_txn_business_positive_update
            BEFORE UPDATE ON transactions
            WHEN NEW.entryKind IN ('BUSINESS', 'BILL_ALLOCATION') AND (NEW.amountPaisa <= 0 OR NEW.feePaisa < 0)
            BEGIN
                SELECT RAISE(ABORT, 'Transaction must have positive amountPaisa and non-negative feePaisa');
            END;
            """.trimIndent(),
        )

        // 3. Cannot insert a transaction directly as POSTED (must insert as DRAFT, add balanced postings, then flip to POSTED)
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_txn_no_direct_posted_insert
            BEFORE INSERT ON transactions
            WHEN NEW.ledgerState = 'POSTED'
            BEGIN
                SELECT RAISE(ABORT, 'Transactions must be inserted as DRAFT before posting');
            END;
            """.trimIndent(),
        )

        // 4. Transitioning to POSTED requires >= 2 postings AND per-currency balance = 0
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_txn_balanced_before_post_update
            BEFORE UPDATE OF ledgerState ON transactions
            WHEN NEW.ledgerState = 'POSTED' AND (
                (SELECT COUNT(*) FROM postings WHERE transactionId = NEW.id) < 2
                OR EXISTS (
                    SELECT 1 FROM postings
                    WHERE transactionId = NEW.id
                    GROUP BY currencyCode
                    HAVING SUM(signedPaisa) != 0
                )
            )
            BEGIN
                SELECT RAISE(ABORT, 'Cannot POST unbalanced journal');
            END;
            """.trimIndent(),
        )

        // 5. Postings cannot be inserted, updated, or deleted while parent is POSTED
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_posting_immutable_while_posted_insert
            BEFORE INSERT ON postings
            WHEN (SELECT ledgerState FROM transactions WHERE id = NEW.transactionId) = 'POSTED'
            BEGIN
                SELECT RAISE(ABORT, 'Cannot insert postings on a POSTED transaction');
            END;
            """.trimIndent(),
        )
        db.execSQL("DROP TRIGGER IF EXISTS trg_posting_immutable_while_posted_update;")
        db.execSQL(
            """
            CREATE TRIGGER trg_posting_immutable_while_posted_update
            BEFORE UPDATE ON postings
            WHEN (SELECT ledgerState FROM transactions WHERE id = OLD.transactionId) = 'POSTED'
              OR (SELECT ledgerState FROM transactions WHERE id = NEW.transactionId) = 'POSTED'
            BEGIN
                SELECT RAISE(ABORT, 'Cannot update postings on a POSTED transaction');
            END;
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_posting_immutable_while_posted_delete
            BEFORE DELETE ON postings
            WHEN (SELECT ledgerState FROM transactions WHERE id = OLD.transactionId) = 'POSTED'
            BEGIN
                SELECT RAISE(ABORT, 'Cannot delete postings on a POSTED transaction');
            END;
            """.trimIndent(),
        )

        // 6. Financial headers cannot mutate while staying POSTED (must transition via DRAFT).
        // Metadata-only updates (note, needsNote, deletedAtEpochMs, updatedAtEpochMs, revision) are allowed.
        db.execSQL("DROP TRIGGER IF EXISTS trg_v2_posted_header_immutable;")
        db.execSQL(
            """
            CREATE TRIGGER trg_v2_posted_header_immutable
            BEFORE UPDATE ON transactions
            WHEN OLD.ledgerState = 'POSTED'
             AND NEW.ledgerState = 'POSTED'
             AND (
                OLD.type IS NOT NEW.type
                OR OLD.entryKind IS NOT NEW.entryKind
                OR OLD.accountId IS NOT NEW.accountId
                OR OLD.counterAccountId IS NOT NEW.counterAccountId
                OR OLD.amountPaisa IS NOT NEW.amountPaisa
                OR OLD.feePaisa IS NOT NEW.feePaisa
                OR OLD.feeTreatment IS NOT NEW.feeTreatment
                OR OLD.currencyCode IS NOT NEW.currencyCode
                OR OLD.personId IS NOT NEW.personId
                OR OLD.categoryId IS NOT NEW.categoryId
                OR OLD.occurredAtEpochMs IS NOT NEW.occurredAtEpochMs
                OR OLD.isSandbox IS NOT NEW.isSandbox
             )
            BEGIN
                SELECT RAISE(ABORT, 'Rebuild journal through DRAFT to edit financial fields');
            END;
            """.trimIndent(),
        )

        // 7. IOU allocation integrity: positive amount, matching person/currency/sandbox, draft settlement
        db.execSQL("DROP TRIGGER IF EXISTS trg_v2_allocation_insert;")
        db.execSQL(
            """
            CREATE TRIGGER trg_v2_allocation_insert
            BEFORE INSERT ON iou_allocations
            WHEN NEW.allocatedPrincipalPaisa <= 0
             OR NOT EXISTS (
                SELECT 1
                FROM transactions s
                JOIN transactions o ON o.id = NEW.originTransactionId
                WHERE s.id = NEW.settlementTransactionId
                  AND s.ledgerState = 'DRAFT'
                  AND s.type = 'IOU_SETTLEMENT'
                  AND o.type IN ('IOU_GIVEN', 'IOU_RECEIVED')
                  AND s.personId IS NOT NULL
                  AND s.personId = o.personId
                  AND s.currencyCode = o.currencyCode
                  AND s.isSandbox = o.isSandbox
             )
            BEGIN
                SELECT RAISE(ABORT, 'Invalid IOU allocation');
            END;
            """.trimIndent(),
        )

        db.execSQL("DROP TRIGGER IF EXISTS trg_v2_allocation_no_update;")
        db.execSQL(
            """
            CREATE TRIGGER trg_v2_allocation_no_update
            BEFORE UPDATE ON iou_allocations
            BEGIN
                SELECT RAISE(ABORT, 'IOU allocations are immutable; replace during DRAFT');
            END;
            """.trimIndent(),
        )

        db.execSQL("DROP TRIGGER IF EXISTS trg_v2_allocation_delete_draft_only;")
        db.execSQL(
            """
            CREATE TRIGGER trg_v2_allocation_delete_draft_only
            BEFORE DELETE ON iou_allocations
            WHEN (SELECT ledgerState FROM transactions WHERE id = OLD.settlementTransactionId) = 'POSTED'
            BEGIN
                SELECT RAISE(ABORT, 'Cannot delete allocations of a POSTED settlement');
            END;
            """.trimIndent(),
        )

        // 8. Bill journal link share/participant integrity
        db.execSQL("DROP TRIGGER IF EXISTS trg_v2_bill_link_insert;")
        db.execSQL(
            """
            CREATE TRIGGER trg_v2_bill_link_insert
            BEFORE INSERT ON bill_journal_links
            WHEN NEW.shareId IS NOT NULL
             AND NOT EXISTS (
                SELECT 1
                FROM bill_shares s
                JOIN transactions t ON t.id = NEW.transactionId
                WHERE s.id = NEW.shareId
                  AND s.cycleId = NEW.cycleId
                  AND (t.personId IS NULL OR s.personId = t.personId)
             )
            BEGIN
                SELECT RAISE(ABORT, 'Bill journal link participant mismatch');
            END;
            """.trimIndent(),
        )
    }
}

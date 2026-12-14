package pk.nagare.core.database

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Narrowly scoped SQLite triggers & partial unique indexes enforcing double-entry
 * and capture deduplication invariants that Room annotations cannot express.
 */
object NagareSqlTriggers {

    fun install(db: SupportSQLiteDatabase) {
        // 0. Partial unique index preventing duplicate active transactions for the same scoped external ref (TID/RRN)
        db.execSQL(
            """
            CREATE UNIQUE INDEX IF NOT EXISTS idx_txn_unique_active_external_ref
            ON transactions (externalRefScope, externalRefId)
            WHERE externalRefId IS NOT NULL AND deletedAtEpochMs IS NULL AND isSandbox = 0;
            """.trimIndent(),
        )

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

        // 2. Business transactions must have positive principal and non-negative fee
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_txn_business_positive_insert
            BEFORE INSERT ON transactions
            WHEN NEW.entryKind = 'BUSINESS' AND (NEW.amountPaisa <= 0 OR NEW.feePaisa < 0)
            BEGIN
                SELECT RAISE(ABORT, 'Business transaction must have positive amountPaisa and non-negative feePaisa');
            END;
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_txn_business_positive_update
            BEFORE UPDATE ON transactions
            WHEN NEW.entryKind = 'BUSINESS' AND (NEW.amountPaisa <= 0 OR NEW.feePaisa < 0)
            BEGIN
                SELECT RAISE(ABORT, 'Business transaction must have positive amountPaisa and non-negative feePaisa');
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

        // 5. Postings cannot be inserted, updated (checking BOTH OLD & NEW parent!), or deleted while parent is POSTED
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
            CREATE TRIGGER IF NOT EXISTS trg_posting_immutable_while_posted_update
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
    }
}

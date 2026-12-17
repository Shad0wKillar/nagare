package pk.nagare.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object NagareMigrations {

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // 1. Drop runtime triggers before rebuilding tables & restoring existing POSTED rows
            NagareSqlTriggers.dropForMigration(db)

            // 2. Add providerLabel to accounts
            db.execSQL("ALTER TABLE `accounts` ADD COLUMN `providerLabel` TEXT")

            // 3. Preserve child tables referencing transactions before rebuilding transactions with nullable accountId
            db.execSQL("CREATE TEMP TABLE `mig_postings` AS SELECT * FROM `postings`")
            db.execSQL("CREATE TEMP TABLE `mig_allocations` AS SELECT * FROM `iou_allocations`")
            db.execSQL("CREATE TEMP TABLE `mig_capture_links` AS SELECT * FROM `captured_event_transaction_links`")

            db.execSQL("DROP TABLE `captured_event_transaction_links`")
            db.execSQL("DROP TABLE `iou_allocations`")
            db.execSQL("DROP TABLE `postings`")

            // 4. Rebuild transactions table with nullable accountId
            db.execSQL(
                """
                CREATE TABLE `transactions_v2` (
                    `id` TEXT NOT NULL,
                    `type` TEXT,
                    `entryKind` TEXT NOT NULL,
                    `ledgerState` TEXT NOT NULL,
                    `accountId` TEXT,
                    `counterAccountId` TEXT,
                    `amountPaisa` INTEGER NOT NULL,
                    `feePaisa` INTEGER NOT NULL,
                    `feeTreatment` TEXT NOT NULL,
                    `currencyCode` TEXT NOT NULL,
                    `categoryId` TEXT,
                    `personId` TEXT,
                    `personName` TEXT,
                    `merchant` TEXT,
                    `note` TEXT,
                    `needsNote` INTEGER NOT NULL,
                    `isSandbox` INTEGER NOT NULL,
                    `source` TEXT NOT NULL,
                    `rawMessageId` TEXT,
                    `externalRefScope` TEXT,
                    `externalRefId` TEXT,
                    `externalRefType` TEXT,
                    `occurredAtEpochMs` INTEGER NOT NULL,
                    `timeZoneIdAtEntry` TEXT NOT NULL,
                    `relatedTransactionId` TEXT,
                    `commandId` TEXT NOT NULL,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    `deletedAtEpochMs` INTEGER,
                    `revision` INTEGER NOT NULL,
                    `originDeviceId` TEXT NOT NULL,
                    PRIMARY KEY(`id`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`counterAccountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`categoryId`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`personId`) REFERENCES `people`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                INSERT INTO `transactions_v2` (
                    `id`, `type`, `entryKind`, `ledgerState`, `accountId`, `counterAccountId`,
                    `amountPaisa`, `feePaisa`, `feeTreatment`, `currencyCode`, `categoryId`,
                    `personId`, `personName`, `merchant`, `note`, `needsNote`, `isSandbox`,
                    `source`, `rawMessageId`, `externalRefScope`, `externalRefId`, `externalRefType`,
                    `occurredAtEpochMs`, `timeZoneIdAtEntry`, `relatedTransactionId`, `commandId`,
                    `createdAtEpochMs`, `updatedAtEpochMs`, `deletedAtEpochMs`, `revision`, `originDeviceId`
                )
                SELECT
                    `id`, `type`, `entryKind`, `ledgerState`, `accountId`, `counterAccountId`,
                    `amountPaisa`, `feePaisa`, `feeTreatment`, `currencyCode`, `categoryId`,
                    `personId`, `personName`, `merchant`, `note`, `needsNote`, `isSandbox`,
                    `source`, `rawMessageId`, `externalRefScope`, `externalRefId`, `externalRefType`,
                    `occurredAtEpochMs`, `timeZoneIdAtEntry`, `relatedTransactionId`, `commandId`,
                    `createdAtEpochMs`, `updatedAtEpochMs`, `deletedAtEpochMs`, `revision`, `originDeviceId`
                FROM `transactions`
                """.trimIndent(),
            )
            db.execSQL("DROP TABLE `transactions`")
            db.execSQL("ALTER TABLE `transactions_v2` RENAME TO `transactions`")

            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_occurredAtEpochMs_id` ON `transactions` (`occurredAtEpochMs`, `id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_accountId_occurredAtEpochMs_id` ON `transactions` (`accountId`, `occurredAtEpochMs`, `id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_counterAccountId_occurredAtEpochMs_id` ON `transactions` (`counterAccountId`, `occurredAtEpochMs`, `id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_categoryId_occurredAtEpochMs` ON `transactions` (`categoryId`, `occurredAtEpochMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_personId_occurredAtEpochMs` ON `transactions` (`personId`, `occurredAtEpochMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_needsNote_occurredAtEpochMs` ON `transactions` (`needsNote`, `occurredAtEpochMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_rawMessageId` ON `transactions` (`rawMessageId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_externalRefScope_externalRefId` ON `transactions` (`externalRefScope`, `externalRefId`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_transactions_commandId` ON `transactions` (`commandId`)")

            // 5. Recreate child tables with exact Room DDL and restore data
            db.execSQL(
                """
                CREATE TABLE `postings` (
                    `transactionId` TEXT NOT NULL,
                    `lineOrdinal` INTEGER NOT NULL,
                    `ledgerAccountId` TEXT NOT NULL,
                    `signedPaisa` INTEGER NOT NULL,
                    `currencyCode` TEXT NOT NULL,
                    `component` TEXT NOT NULL,
                    `categoryId` TEXT,
                    `occurredAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`transactionId`, `lineOrdinal`),
                    FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`ledgerAccountId`) REFERENCES `ledger_accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_postings_ledgerAccountId_occurredAtEpochMs_transactionId_lineOrdinal` ON `postings` (`ledgerAccountId`, `occurredAtEpochMs`, `transactionId`, `lineOrdinal`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_postings_categoryId_occurredAtEpochMs` ON `postings` (`categoryId`, `occurredAtEpochMs`)")

            db.execSQL(
                """
                CREATE TABLE `iou_allocations` (
                    `settlementTransactionId` TEXT NOT NULL,
                    `originTransactionId` TEXT NOT NULL,
                    `allocatedPrincipalPaisa` INTEGER NOT NULL,
                    PRIMARY KEY(`settlementTransactionId`, `originTransactionId`),
                    FOREIGN KEY(`settlementTransactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`originTransactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_iou_allocations_originTransactionId` ON `iou_allocations` (`originTransactionId`)")

            db.execSQL(
                """
                CREATE TABLE `captured_event_transaction_links` (
                    `rawEventId` TEXT NOT NULL,
                    `transactionId` TEXT NOT NULL,
                    `linkRole` TEXT NOT NULL,
                    `linkedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`rawEventId`, `transactionId`),
                    FOREIGN KEY(`rawEventId`) REFERENCES `raw_captured_events`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_captured_event_transaction_links_transactionId` ON `captured_event_transaction_links` (`transactionId`)")

            db.execSQL("INSERT INTO `postings` SELECT * FROM `mig_postings`")
            db.execSQL("INSERT INTO `iou_allocations` SELECT * FROM `mig_allocations`")
            db.execSQL("INSERT INTO `captured_event_transaction_links` SELECT * FROM `mig_capture_links`")

            db.execSQL("DROP TABLE `mig_postings`")
            db.execSQL("DROP TABLE `mig_allocations`")
            db.execSQL("DROP TABLE `mig_capture_links`")

            // 6. Create 7 new v2 tables
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `iou_plans` (
                    `originTransactionId` TEXT NOT NULL,
                    `scheduleKind` TEXT NOT NULL,
                    `firstDueEpochDay` INTEGER NOT NULL,
                    `intervalUnit` TEXT,
                    `intervalCount` INTEGER,
                    `anchorDayOfMonth` INTEGER,
                    `notes` TEXT,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    `deletedAtEpochMs` INTEGER,
                    `revision` INTEGER NOT NULL,
                    `originDeviceId` TEXT NOT NULL,
                    PRIMARY KEY(`originTransactionId`),
                    FOREIGN KEY(`originTransactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `iou_installments` (
                    `originTransactionId` TEXT NOT NULL,
                    `installmentNo` INTEGER NOT NULL,
                    `dueEpochDay` INTEGER NOT NULL,
                    `principalPaisa` INTEGER NOT NULL,
                    `notes` TEXT,
                    PRIMARY KEY(`originTransactionId`, `installmentNo`),
                    FOREIGN KEY(`originTransactionId`) REFERENCES `iou_plans`(`originTransactionId`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_iou_installments_dueEpochDay` ON `iou_installments` (`dueEpochDay`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `person_notes` (
                    `id` TEXT NOT NULL,
                    `personId` TEXT NOT NULL,
                    `body` TEXT NOT NULL,
                    `occurredAtEpochMs` INTEGER NOT NULL,
                    `transactionId` TEXT,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    `deletedAtEpochMs` INTEGER,
                    `revision` INTEGER NOT NULL,
                    `originDeviceId` TEXT NOT NULL,
                    PRIMARY KEY(`id`),
                    FOREIGN KEY(`personId`) REFERENCES `people`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_person_notes_personId_occurredAtEpochMs` ON `person_notes` (`personId`, `occurredAtEpochMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_person_notes_transactionId` ON `person_notes` (`transactionId`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `bills` (
                    `id` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `billKind` TEXT NOT NULL,
                    `providerLabel` TEXT,
                    `consumerReference` TEXT,
                    `categoryId` TEXT NOT NULL,
                    `defaultAccountId` TEXT,
                    `currencyCode` TEXT NOT NULL,
                    `amountMode` TEXT NOT NULL,
                    `fixedAmountPaisa` INTEGER,
                    `estimatedAmountPaisa` INTEGER,
                    `intervalUnit` TEXT NOT NULL,
                    `intervalCount` INTEGER NOT NULL,
                    `firstDueEpochDay` INTEGER NOT NULL,
                    `anchorDayOfMonth` INTEGER,
                    `endEpochDay` INTEGER,
                    `reminderDaysBefore` INTEGER NOT NULL,
                    `isSharedFunded` INTEGER NOT NULL,
                    `defaultContributorsCsv` TEXT,
                    `isArchived` INTEGER NOT NULL,
                    `notes` TEXT,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    `deletedAtEpochMs` INTEGER,
                    `revision` INTEGER NOT NULL,
                    `originDeviceId` TEXT NOT NULL,
                    PRIMARY KEY(`id`),
                    FOREIGN KEY(`categoryId`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`defaultAccountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bills_categoryId` ON `bills` (`categoryId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bills_defaultAccountId` ON `bills` (`defaultAccountId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bills_isArchived_firstDueEpochDay` ON `bills` (`isArchived`, `firstDueEpochDay`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `bill_cycles` (
                    `id` TEXT NOT NULL,
                    `billId` TEXT NOT NULL,
                    `scheduledDueEpochDay` INTEGER NOT NULL,
                    `dueEpochDay` INTEGER NOT NULL,
                    `periodStartEpochDay` INTEGER NOT NULL,
                    `periodEndExclusiveEpochDay` INTEGER NOT NULL,
                    `amountMode` TEXT NOT NULL,
                    `amountPaisa` INTEGER,
                    `externalDirectPaidPaisa` INTEGER NOT NULL,
                    `currencyCode` TEXT NOT NULL,
                    `categoryId` TEXT NOT NULL,
                    `clearingLedgerAccountId` TEXT NOT NULL,
                    `skippedAtEpochMs` INTEGER,
                    `notes` TEXT,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    `deletedAtEpochMs` INTEGER,
                    `revision` INTEGER NOT NULL,
                    `originDeviceId` TEXT NOT NULL,
                    PRIMARY KEY(`id`),
                    FOREIGN KEY(`billId`) REFERENCES `bills`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`categoryId`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`clearingLedgerAccountId`) REFERENCES `ledger_accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bill_cycles_billId_scheduledDueEpochDay` ON `bill_cycles` (`billId`, `scheduledDueEpochDay`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bill_cycles_clearingLedgerAccountId` ON `bill_cycles` (`clearingLedgerAccountId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bill_cycles_dueEpochDay` ON `bill_cycles` (`dueEpochDay`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bill_cycles_categoryId` ON `bill_cycles` (`categoryId`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `bill_shares` (
                    `id` TEXT NOT NULL,
                    `cycleId` TEXT NOT NULL,
                    `personId` TEXT NOT NULL,
                    `expectedPaisa` INTEGER NOT NULL,
                    `notes` TEXT,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    `deletedAtEpochMs` INTEGER,
                    `revision` INTEGER NOT NULL,
                    `originDeviceId` TEXT NOT NULL,
                    PRIMARY KEY(`id`),
                    FOREIGN KEY(`cycleId`) REFERENCES `bill_cycles`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`personId`) REFERENCES `people`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bill_shares_cycleId_personId` ON `bill_shares` (`cycleId`, `personId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bill_shares_personId` ON `bill_shares` (`personId`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `bill_journal_links` (
                    `transactionId` TEXT NOT NULL,
                    `cycleId` TEXT NOT NULL,
                    `shareId` TEXT,
                    `role` TEXT NOT NULL,
                    `operationGroupId` TEXT NOT NULL,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`transactionId`),
                    FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`cycleId`) REFERENCES `bill_cycles`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`shareId`) REFERENCES `bill_shares`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bill_journal_links_cycleId_role` ON `bill_journal_links` (`cycleId`, `role`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bill_journal_links_shareId` ON `bill_journal_links` (`shareId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bill_journal_links_operationGroupId` ON `bill_journal_links` (`operationGroupId`)")

            // 7. Reinstall v2 triggers (partial index installed in onOpen after Room's onValidateSchema)
            NagareSqlTriggers.installTriggersOnly(db)
            db.query("PRAGMA foreign_key_check").use { cursor ->
                check(!cursor.moveToFirst()) { "Foreign key violation detected after v1->v2 migration" }
            }
        }
    }
}

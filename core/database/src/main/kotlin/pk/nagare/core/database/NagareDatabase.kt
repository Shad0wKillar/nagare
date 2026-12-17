package pk.nagare.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import pk.nagare.core.database.dao.AccountDao
import pk.nagare.core.database.dao.BackupDao
import pk.nagare.core.database.dao.BillDao
import pk.nagare.core.database.dao.CaptureDao
import pk.nagare.core.database.dao.CategoryDao
import pk.nagare.core.database.dao.IouPlanDao
import pk.nagare.core.database.dao.LedgerAccountDao
import pk.nagare.core.database.dao.PersonDao
import pk.nagare.core.database.dao.PersonNoteDao
import pk.nagare.core.database.dao.SyncOutboxDao
import pk.nagare.core.database.dao.TransactionDao
import pk.nagare.core.database.dao.VoiceJobDao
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

@Database(
    entities = [
        LedgerAccountEntity::class,
        AccountEntity::class,
        AccountBalanceObservationEntity::class,
        CategoryEntity::class,
        PersonEntity::class,
        TransactionEntity::class,
        PostingEntity::class,
        IouAllocationEntity::class,
        TransactionRevisionEntity::class,
        SmsRuleEntity::class,
        RawCapturedEventEntity::class,
        CapturedEventTransactionLinkEntity::class,
        SyncOutboxEntity::class,
        PendingVoiceJobEntity::class,
        IouPlanEntity::class,
        IouInstallmentEntity::class,
        PersonNoteEntity::class,
        BillEntity::class,
        BillCycleEntity::class,
        BillShareEntity::class,
        BillJournalLinkEntity::class,
    ],
    version = DatabaseModuleInfo.DB_VERSION,
    exportSchema = true,
)
abstract class NagareDatabase : RoomDatabase() {
    abstract fun ledgerAccountDao(): LedgerAccountDao
    abstract fun accountDao(): AccountDao
    abstract fun categoryDao(): CategoryDao
    abstract fun personDao(): PersonDao
    abstract fun transactionDao(): TransactionDao
    abstract fun captureDao(): CaptureDao
    abstract fun syncOutboxDao(): SyncOutboxDao
    abstract fun voiceJobDao(): VoiceJobDao
    abstract fun backupDao(): BackupDao
    abstract fun iouPlanDao(): IouPlanDao
    abstract fun personNoteDao(): PersonNoteDao
    abstract fun billDao(): BillDao

    companion object {
        private val TriggerCallback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                NagareSqlTriggers.install(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                // Re-ensure triggers exist (idempotent)
                NagareSqlTriggers.install(db)
            }
        }

        fun create(context: Context): NagareDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                NagareDatabase::class.java,
                DatabaseModuleInfo.DB_NAME,
            )
                .addMigrations(NagareMigrations.MIGRATION_1_2)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(TriggerCallback)
                .build()

        fun createInMemory(context: Context): NagareDatabase =
            Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                NagareDatabase::class.java,
            )
                .addCallback(TriggerCallback)
                .allowMainThreadQueries()
                .build()
    }
}

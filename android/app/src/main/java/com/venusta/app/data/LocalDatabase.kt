package com.venusta.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "app_snapshot")
data class AppSnapshot(
    @PrimaryKey val id: Int = 1,
    val financeStateJson: String,
    val syncStateJson: String,
    val financeStateCiphertext: String? = null,
    val syncStateCiphertext: String? = null
)

@Dao
interface SnapshotDao {
    @Query("SELECT * FROM app_snapshot WHERE id = 1")
    fun load(): AppSnapshot?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun save(snapshot: AppSnapshot)

    /** Removes the old single block after its records were moved into rows. */
    @Query("DELETE FROM app_snapshot")
    fun delete()
}

/** One encrypted record of a FinanceState list. Rows of one list share listKey; position orders them (ascending). */
@Entity(tableName = "ledger_records", indices = [Index("listKey")])
data class LedgerRecordRow(
    @PrimaryKey val recordKey: String,
    val listKey: String,
    val position: Long,
    val ciphertext: String
)

/** FinanceState without its record lists (profile, theme, panels, privacy, schemaVersion). */
@Entity(tableName = "ledger_settings")
data class LedgerSettingsRow(@PrimaryKey val id: Int = 1, val ciphertext: String)

/** One encrypted pending operation, held operation, or entityVersions entry. */
@Entity(tableName = "sync_records", indices = [Index("listKey")])
data class SyncRecordRow(
    @PrimaryKey val recordKey: String,
    val listKey: String,
    val position: Long,
    val ciphertext: String
)

/** LocalSyncState without pending, held and entityVersions. */
@Entity(tableName = "sync_settings")
data class SyncSettingsRow(@PrimaryKey val id: Int = 1, val ciphertext: String)

/** One earlier version of a ledger record (M-08): the encrypted RecordChange, kept when an edit or delete replaced it. */
@Entity(tableName = "record_history", indices = [Index("recordKey")])
data class RecordHistoryRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recordKey: String,
    val changedAtMillis: Long,
    val ciphertext: String
)

data class RecordPosition(val recordKey: String, val position: Long)
data class RecordCiphertext(val recordKey: String, val ciphertext: String)

/** Plain row access for LedgerStore. Callers pass at most 500 keys per IN list (SQLite's 999-variable limit on old phones). */
@Dao
interface LedgerRowsDao {
    @Query("SELECT * FROM ledger_settings WHERE id = 1") fun ledgerSettings(): LedgerSettingsRow?
    @Upsert fun upsertLedgerSettings(row: LedgerSettingsRow)
    @Query("DELETE FROM ledger_settings") fun clearLedgerSettings(): Int
    @Query("SELECT * FROM ledger_records ORDER BY listKey, position") fun allLedgerRecords(): List<LedgerRecordRow>
    @Query("SELECT recordKey, position FROM ledger_records WHERE listKey = :listKey") fun ledgerPositions(listKey: String): List<RecordPosition>
    @Query("SELECT recordKey, ciphertext FROM ledger_records WHERE recordKey IN (:keys) AND substr(ciphertext, 1, 4) = 'lv1:'")
    fun ledgerFileMarkers(keys: List<String>): List<RecordCiphertext>
    @Upsert fun upsertLedgerRecords(rows: List<LedgerRecordRow>)
    @Query("DELETE FROM ledger_records WHERE recordKey IN (:keys)") fun deleteLedgerRecords(keys: List<String>): Int
    @Query("DELETE FROM ledger_records") fun clearLedgerRecords(): Int
    @Query("SELECT COUNT(*) FROM ledger_records") fun countLedgerRecords(): Int

    @Query("SELECT * FROM sync_settings WHERE id = 1") fun syncSettings(): SyncSettingsRow?
    @Upsert fun upsertSyncSettings(row: SyncSettingsRow)
    @Query("DELETE FROM sync_settings") fun clearSyncSettings(): Int
    @Query("SELECT * FROM sync_records ORDER BY listKey, position") fun allSyncRecords(): List<SyncRecordRow>
    @Query("SELECT recordKey, position FROM sync_records WHERE listKey = :listKey") fun syncPositions(listKey: String): List<RecordPosition>
    @Query("SELECT recordKey, ciphertext FROM sync_records WHERE recordKey IN (:keys) AND substr(ciphertext, 1, 4) = 'lv1:'")
    fun syncFileMarkers(keys: List<String>): List<RecordCiphertext>
    @Upsert fun upsertSyncRecords(rows: List<SyncRecordRow>)
    @Query("DELETE FROM sync_records WHERE recordKey IN (:keys)") fun deleteSyncRecords(keys: List<String>): Int
    @Query("DELETE FROM sync_records") fun clearSyncRecords(): Int
    @Query("SELECT COUNT(*) FROM sync_records") fun countSyncRecords(): Int

    @Insert fun insertHistory(rows: List<RecordHistoryRow>)
    @Query("SELECT * FROM record_history WHERE recordKey = :recordKey ORDER BY changedAtMillis DESC, id DESC") fun history(recordKey: String): List<RecordHistoryRow>
    @Query("DELETE FROM record_history") fun clearHistory(): Int
}

@Database(
    entities = [
        AppSnapshot::class,
        AssistantConversationEntity::class,
        AssistantMessageEntity::class,
        LedgerRecordRow::class,
        LedgerSettingsRow::class,
        SyncRecordRow::class,
        SyncSettingsRow::class,
        RecordHistoryRow::class
    ],
    version = 11,
    exportSchema = true
)
abstract class FinanceDatabase : RoomDatabase() {
    abstract fun snapshots(): SnapshotDao
    abstract fun assistant(): AssistantDao
    abstract fun ledgerRows(): LedgerRowsDao

    companion object {
        @Volatile private var instance: FinanceDatabase? = null
        fun get(context: Context): FinanceDatabase = instance ?: synchronized(this) {
            instance ?: open(context, "venusta.db").also { instance = it }
        }

        internal fun open(context: Context, name: String): FinanceDatabase =
            Room.databaseBuilder(context.applicationContext, FinanceDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                .build()

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_snapshot ADD COLUMN financeStateCiphertext TEXT")
                db.execSQL("ALTER TABLE app_snapshot ADD COLUMN syncStateCiphertext TEXT")
            }
        }

        /** A saved-entry message keeps a link to its record, so it can show as a card after a restart. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE assistant_messages ADD COLUMN savedRecord TEXT")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE assistant_messages ADD COLUMN undoCiphertext TEXT")
            }
        }

        /** One encrypted row per record. app_snapshot stays until LedgerStore.moveFromSnapshot has verified the move. */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `ledger_records` (`recordKey` TEXT NOT NULL, `listKey` TEXT NOT NULL, `position` INTEGER NOT NULL, `ciphertext` TEXT NOT NULL, PRIMARY KEY(`recordKey`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ledger_records_listKey` ON `ledger_records` (`listKey`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `ledger_settings` (`id` INTEGER NOT NULL, `ciphertext` TEXT NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `sync_records` (`recordKey` TEXT NOT NULL, `listKey` TEXT NOT NULL, `position` INTEGER NOT NULL, `ciphertext` TEXT NOT NULL, PRIMARY KEY(`recordKey`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_records_listKey` ON `sync_records` (`listKey`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `sync_settings` (`id` INTEGER NOT NULL, `ciphertext` TEXT NOT NULL, PRIMARY KEY(`id`))")
            }
        }

        /** Monthly totals per ledger account. Version 9 drops them again. */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `ledger_totals` (`totalsKey` TEXT NOT NULL, `ciphertext` TEXT NOT NULL, PRIMARY KEY(`totalsKey`))")
            }
        }

        /** Earlier versions of edited and deleted records (M-08). Starts empty. */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `record_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `recordKey` TEXT NOT NULL, `changedAtMillis` INTEGER NOT NULL, `ciphertext` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_record_history_recordKey` ON `record_history` (`recordKey`)")
            }
        }

        /**
         * Drops tables that the app never read: the assistant's old confirmations and receipts, an unused journal, and
         * monthly totals. Every figure is calculated from the records.
         */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                listOf("assistant_pending_confirmations", "assistant_action_receipts", "journal_entries", "journal_postings", "ledger_totals")
                    .forEach { db.execSQL("DROP TABLE IF EXISTS `$it`") }
            }
        }

        /** Removes the exchange rates of totals in one currency. An entry between two currencies keeps its own two amounts. */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM ledger_records WHERE listKey = 'exchange_rate'")
            }
        }

        /** A chat message can hold a chart. */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE assistant_messages ADD COLUMN chartCiphertext TEXT")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS assistant_conversations (id TEXT NOT NULL, titleCiphertext TEXT NOT NULL, createdAtMillis INTEGER NOT NULL, updatedAtMillis INTEGER NOT NULL, closedAtMillis INTEGER, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assistant_conversations_updatedAtMillis ON assistant_conversations(updatedAtMillis)")
                db.execSQL("CREATE TABLE IF NOT EXISTS assistant_messages (id TEXT NOT NULL, conversationId TEXT NOT NULL, role TEXT NOT NULL, contentCiphertext TEXT NOT NULL, deliveryState TEXT NOT NULL, requestId TEXT, createdAtMillis INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assistant_messages_conversationId_createdAtMillis ON assistant_messages(conversationId, createdAtMillis)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_assistant_messages_requestId ON assistant_messages(requestId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS assistant_pending_confirmations (id TEXT NOT NULL, conversationId TEXT NOT NULL, commandId TEXT NOT NULL, toolName TEXT NOT NULL, argumentsCiphertext TEXT NOT NULL, previewCiphertext TEXT NOT NULL, expiresAtMillis INTEGER NOT NULL, state TEXT NOT NULL, createdAtMillis INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_assistant_pending_confirmations_commandId ON assistant_pending_confirmations(commandId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assistant_pending_confirmations_conversationId_state ON assistant_pending_confirmations(conversationId, state)")
                db.execSQL("CREATE TABLE IF NOT EXISTS assistant_action_receipts (commandId TEXT NOT NULL, conversationId TEXT NOT NULL, toolName TEXT NOT NULL, argumentsHash TEXT NOT NULL, previewCiphertext TEXT NOT NULL, state TEXT NOT NULL, resultCiphertext TEXT NOT NULL, affectedEntityIds TEXT NOT NULL, reversalCommandId TEXT, createdAtMillis INTEGER NOT NULL, updatedAtMillis INTEGER NOT NULL, PRIMARY KEY(commandId))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assistant_action_receipts_conversationId_createdAtMillis ON assistant_action_receipts(conversationId, createdAtMillis)")
                db.execSQL("CREATE TABLE IF NOT EXISTS journal_entries (id TEXT NOT NULL, commandId TEXT NOT NULL, descriptionCiphertext TEXT NOT NULL, epochDay INTEGER NOT NULL, createdAtMillis INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_journal_entries_commandId ON journal_entries(commandId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS journal_postings (id TEXT NOT NULL, journalEntryId TEXT NOT NULL, accountRef TEXT NOT NULL, direction TEXT NOT NULL, amountMinor INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_journal_postings_journalEntryId ON journal_postings(journalEntryId)")
            }
        }
    }
}

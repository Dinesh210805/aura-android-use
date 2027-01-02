package com.aura.aura_ui.agentcore

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** The agent's tables on the phone: `agentcore.db` in the app's private storage. Not `AuraDatabase`. */
@Database(
    entities = [ThreadRow::class, ItemRow::class, ItemFts::class, MemoryRow::class, JobRow::class, DigestRow::class],
    version = 5,
    exportSchema = false,
)
abstract class AgentCoreDatabase : RoomDatabase() {
    abstract fun dao(): AgentDao

    companion object {
        @Volatile
        private var instance: AgentCoreDatabase? = null

        fun get(context: Context): AgentCoreDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AgentCoreDatabase::class.java, "agentcore.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build().also { instance = it }
        }

        /** Memory source, pin and staging; thread summaries; run digests for the idle review. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'SAID'")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `pinned` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `staged` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `threads` ADD COLUMN `summary` TEXT")
                db.execSQL(DIGESTS_SQL)
            }
        }

        /** Heartbeats: the chat a job reports to and when it gives up ([JobRow]). */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `jobs` ADD COLUMN `threadId` TEXT")
                db.execSQL("ALTER TABLE `jobs` ADD COLUMN `untilMs` INTEGER")
            }
        }

        /** Edit and regenerate: how to take back a thread's last turn ([ThreadRow.undo]). */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `threads` ADD COLUMN `undo` TEXT")
            }
        }

        /** Who named a chat, pins and spoken chats. A chat left as "New chat" is named from its first message. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `threads` ADD COLUMN `titleBy` TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL("ALTER TABLE `threads` ADD COLUMN `pinned` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `threads` ADD COLUMN `voice` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE threads SET titleBy = 'MODEL' WHERE title != ?", arrayOf(ThreadStore.DEFAULT_TITLE))
                val names = mutableMapOf<String, String>()
                db.query("SELECT threadId, text FROM items WHERE kind = 'USER' AND threadId IN (SELECT id FROM threads WHERE titleBy = 'NONE') ORDER BY atMs, rowid").use { rows ->
                    while (rows.moveToNext()) ThreadStore.nameFrom(rows.getString(1))?.let { names.putIfAbsent(rows.getString(0), it) }
                }
                names.forEach { (id, name) -> db.execSQL("UPDATE threads SET title = ?, titleBy = 'REQUEST' WHERE id = ?", arrayOf(name, id)) }
            }
        }

        internal const val DIGESTS_SQL = "CREATE TABLE IF NOT EXISTS `digests` (`rowid` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`threadId` TEXT NOT NULL, `atMs` INTEGER NOT NULL, `request` TEXT NOT NULL, `ledger` TEXT NOT NULL, " +
            "`outcome` TEXT NOT NULL, `tainted` INTEGER NOT NULL, `actions` INTEGER NOT NULL, `skill` TEXT, " +
            "`trace` TEXT NOT NULL, `reviewed` INTEGER NOT NULL DEFAULT 0)"
    }
}

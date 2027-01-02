package com.aura.desktop

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.aura.aura_ui.agentcore.AgentDao
import com.aura.aura_ui.agentcore.DigestRow
import com.aura.aura_ui.agentcore.ItemFts
import com.aura.aura_ui.agentcore.ItemRow
import com.aura.aura_ui.agentcore.JobRow
import com.aura.aura_ui.agentcore.MemoryRow
import com.aura.aura_ui.agentcore.ThreadRow
import java.io.File
import kotlinx.coroutines.Dispatchers

/**
 * The agent's tables on the PC: `aura.db` in the data folder.
 * - Change together: `AgentCoreDatabase` in `:app` lists the same tables. A changed column needs a
 *   migration here as well as there.
 */
@Database(
    entities = [ThreadRow::class, ItemRow::class, ItemFts::class, MemoryRow::class, JobRow::class, DigestRow::class],
    version = 1,
    exportSchema = false,
)
abstract class DesktopDatabase : RoomDatabase() {
    abstract fun dao(): AgentDao

    companion object {
        fun open(folder: File): DesktopDatabase =
            Room.databaseBuilder<DesktopDatabase>(File(folder, "aura.db").absolutePath)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
    }
}

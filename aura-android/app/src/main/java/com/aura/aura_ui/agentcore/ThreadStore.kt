package com.aura.aura_ui.agentcore

import android.content.Context
import ai.koog.prompt.message.Message
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Update
import androidx.room.Upsert
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Chat threads on disk: what the user sees (items) and what the model sees (context), kept apart.
 *
 * - Contract: `items` is the visible transcript and is never rewritten. `threads.contextJson` is
 *   the model's working history for the thread and is replaced whole after every turn, already
 *   evicted and compacted. The two diverge on purpose: compaction must never delete what the
 *   user can scroll back to.
 * - Reads/Writes: Room database `agentcore.db` in the app's private storage. Nothing here touches
 *   `AuraDatabase`.
 * - Fails: a context that no longer decodes (after a Koog upgrade changes its message format) is
 *   treated as empty, so the thread stays readable and the model simply starts fresh.
 * - Change together: a schema change needs a version bump and a `Migration`.
 */
@Entity(tableName = "threads")
data class ThreadRow(
    @PrimaryKey val id: String,
    val title: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    /** Koog messages, JSON. Null until the first turn ends. */
    val contextJson: String? = null,
    /** Comma-separated [Origin] names of untrusted content the context holds. */
    val taint: String = "",
    /** 3 to 5 lines on what the thread was about, written when it goes idle; null until then. */
    val summary: String? = null,
    /**
     * How to take back the last turn ([Undo], JSON), or null when it cannot be: it changed something
     * (a send, a tap, a saved memory), so running it again would do that twice.
     */
    val undo: String? = null,
    /** A [TitleBy] name: who gave the chat its title. */
    @ColumnInfo(defaultValue = "NONE") val titleBy: String = TitleBy.NONE.name,
    /** Kept at the top of the chat list by the user. */
    @ColumnInfo(defaultValue = "0") val pinned: Boolean = false,
    /** Started by a spoken task. */
    @ColumnInfo(defaultValue = "0") val voice: Boolean = false,
)

/** Who named a chat. A name only ever moves down this list, so the user's own is never replaced. */
enum class TitleBy {
    /** [ThreadStore.DEFAULT_TITLE]: nothing was asked yet. */
    NONE,

    /** The start of the user's first message ([ThreadStore.nameFrom]). */
    REQUEST,

    /** The FAST model, or the app itself for a digest or a scheduled task. */
    MODEL,
    USER,
}

/** One chat as the chat list shows it. */
data class ThreadHead(
    val id: String,
    val title: String,
    val updatedAtMs: Long,
    /** Its last turn can be taken back ([ThreadRow.undo]). */
    val canUndo: Boolean,
    val pinned: Boolean = false,
    val voice: Boolean = false,
    /** It has an [ItemKind.RUN] item. A chat from before those has none, so nothing is said about how it ended. */
    val hasRun: Boolean = false,
    /** How its last task ended, a [TurnEnd] name; null when it did not end, or [hasRun] is false. */
    val lastEnd: String? = null,
)

/** A chat a search found; [words] is where, when it was not by name. */
data class ChatHit(val chat: ThreadHead, val words: String?)

/** The thread as it was before its last turn, and the user message that started that turn. */
@kotlinx.serialization.Serializable
data class Undo(val contextJson: String?, val taint: String, val fromItem: Long)

@Entity(tableName = "items", indices = [Index("threadId", "atMs")])
data class ItemRow(
    @PrimaryKey(autoGenerate = true) val rowid: Long = 0,
    val threadId: String,
    val atMs: Long,
    /** An [ItemKind] name. */
    val kind: String,
    val text: String,
    /** Tool name, for [ItemKind.TOOL] rows; how the task ended, for [ItemKind.RUN] rows. */
    val tool: String? = null,
    val ok: Boolean? = null,
    /** JSON list of [Attachment], for [ItemKind.USER] rows that have any. */
    val attachmentsJson: String? = null,
)

/** Full-text index over [ItemRow.text]; Room keeps it in step with `items`. */
@Fts4(contentEntity = ItemRow::class)
@Entity(tableName = "items_fts")
data class ItemFts(val text: String)

/** Where a memory came from. */
enum class MemorySource { SAID, LEARNED, IMPORTED }

/**
 * What one finished run did, kept for the idle review ([Learning]).
 * - Why a table: the review runs later, often after the process died, and the context drops the
 *   ledger on save. [tainted] is recorded here because the review must stage what a tainted run taught.
 */
@Entity(tableName = "digests")
data class DigestRow(
    @PrimaryKey(autoGenerate = true) val rowid: Long = 0,
    val threadId: String,
    val atMs: Long,
    val request: String,
    /** The run ledger's text, or blank for a short run. */
    val ledger: String,
    /** The final answer, or why the run stopped. */
    val outcome: String,
    val tainted: Boolean,
    /** Phone actions taken (taps, typing, scrolls...). */
    val actions: Int,
    /** The skill the run read with `skill_view`, if any. */
    val skill: String?,
    /** One line per phone action: tool and target label, for a skill's `steps:`. */
    val trace: String,
    @ColumnInfo(defaultValue = "0") val reviewed: Boolean = false,
)

@Entity(tableName = "memories")
data class MemoryRow(
    @PrimaryKey(autoGenerate = true) val rowid: Long = 0,
    /** A [MemoryKind] name. */
    val kind: String,
    val text: String,
    val createdAtMs: Long,
    /** Label of the app this memory is about, or null when it is not about one app. */
    val app: String? = null,
    /** That app's version name when the memory was saved. */
    val appVersion: String? = null,
    /** A [MemorySource] name: who the fact came from, shown on the memory screen. */
    @ColumnInfo(defaultValue = "SAID") val source: String = MemorySource.SAID.name,
    /** Pinned entries are kept when the user clears learned memories. */
    @ColumnInfo(defaultValue = "0") val pinned: Boolean = false,
    /** Proposed by a review of a run that read untrusted content: waits for the user, never in the prompt. */
    @ColumnInfo(defaultValue = "0") val staged: Boolean = false,
)

@Dao
interface AgentDao {
    @Upsert
    suspend fun upsertThread(row: ThreadRow)

    /** The chat list. Each chat's working history is left out: it is large, and this runs after every step. */
    @Query(
        "SELECT id, title, updatedAtMs, undo IS NOT NULL AS canUndo, pinned, voice, " +
            "EXISTS (SELECT 1 FROM items WHERE threadId = threads.id AND kind = 'RUN') AS hasRun, " +
            "(SELECT tool FROM items WHERE threadId = threads.id AND kind = 'RUN' ORDER BY atMs DESC, rowid DESC LIMIT 1) AS lastEnd " +
            "FROM threads ORDER BY pinned DESC, updatedAtMs DESC",
    )
    fun threads(): Flow<List<ThreadHead>>

    @Query("SELECT * FROM threads WHERE id = :id")
    suspend fun thread(id: String): ThreadRow?

    @Query("DELETE FROM threads WHERE id = :id")
    suspend fun deleteThread(id: String)

    @Query("DELETE FROM items WHERE threadId = :threadId")
    suspend fun deleteItems(threadId: String)

    @Insert
    suspend fun insertItem(row: ItemRow): Long

    /** Also moves the mark after everything in the chat so far, so what comes later is not taken for part of the run. */
    @Query(
        "UPDATE items SET tool = :end, atMs = MAX(:atMs, (SELECT MAX(atMs) + 1 FROM items WHERE threadId = :threadId)) " +
            "WHERE threadId = :threadId AND kind = 'RUN' AND text = :runId",
    )
    suspend fun setRunEnd(threadId: String, runId: String, end: String, atMs: Long)

    @Query("SELECT * FROM items WHERE threadId = :threadId ORDER BY atMs, rowid")
    fun items(threadId: String): Flow<List<ItemRow>>

    @Query(
        "SELECT items.* FROM items JOIN items_fts ON items.rowid = items_fts.rowid " +
            "WHERE items_fts MATCH :query AND items.kind IN ('USER', 'ASSISTANT') " +
            "ORDER BY items.atMs DESC LIMIT :limit",
    )
    suspend fun search(query: String, limit: Int): List<ItemRow>

    @Query("SELECT * FROM items WHERE threadId = :threadId AND kind IN ('USER', 'ASSISTANT') ORDER BY atMs DESC, rowid DESC LIMIT :limit")
    suspend fun recentMessages(threadId: String, limit: Int): List<ItemRow>

    /** Names the chat only when its name is still one [from] gave. */
    @Query("UPDATE threads SET title = :title, titleBy = :by WHERE id = :id AND titleBy = :from")
    suspend fun replaceTitle(id: String, title: String, by: String, from: String)

    @Query("UPDATE threads SET title = :title, titleBy = 'USER' WHERE id = :id")
    suspend fun setUserTitle(id: String, title: String)

    @Query("UPDATE threads SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("SELECT text FROM items WHERE threadId = :threadId AND kind = 'USER' AND text != '' ORDER BY atMs, rowid LIMIT 1")
    suspend fun firstRequest(threadId: String): String?

    @Query("UPDATE threads SET contextJson = :contextJson, taint = :taint, updatedAtMs = :atMs WHERE id = :id")
    suspend fun setContext(id: String, contextJson: String, taint: String, atMs: Long)

    @Query("UPDATE threads SET summary = :summary WHERE id = :id")
    suspend fun setSummary(id: String, summary: String)

    @Query("SELECT * FROM items WHERE rowid = :id")
    suspend fun item(id: Long): ItemRow?

    @Query(
        "SELECT * FROM items WHERE threadId = :threadId AND kind IN ('USER', 'ASSISTANT') AND atMs BETWEEN :fromMs AND :toMs " +
            "ORDER BY atMs, rowid",
    )
    suspend fun itemsBetween(threadId: String, fromMs: Long, toMs: Long): List<ItemRow>

    @Query("UPDATE threads SET undo = :undo WHERE id = :id")
    suspend fun setUndo(id: String, undo: String?)

    @Query("UPDATE threads SET contextJson = :contextJson, taint = :taint, undo = NULL WHERE id = :id")
    suspend fun restore(id: String, contextJson: String?, taint: String)

    @Query("DELETE FROM items WHERE threadId = :threadId AND rowid >= :fromItem")
    suspend fun deleteItemsFrom(threadId: String, fromItem: Long)

    @Query("SELECT attachmentsJson FROM items WHERE threadId = :threadId AND attachmentsJson IS NOT NULL ORDER BY atMs, rowid")
    suspend fun attachmentRows(threadId: String): List<String>

    @Insert
    suspend fun insertMemory(row: MemoryRow): Long

    @Query("SELECT * FROM memories ORDER BY createdAtMs")
    suspend fun memories(): List<MemoryRow>

    @Query("DELETE FROM memories WHERE rowid = :id")
    suspend fun deleteMemory(id: Long): Int

    @Update
    suspend fun updateMemory(row: MemoryRow)

    @Insert
    suspend fun insertDigest(row: DigestRow): Long

    @Query("SELECT * FROM digests WHERE reviewed = 0 ORDER BY atMs LIMIT :limit")
    suspend fun unreviewedDigests(limit: Int): List<DigestRow>

    @Query("UPDATE digests SET reviewed = 1 WHERE rowid = :id")
    suspend fun markReviewed(id: Long)

    @Query("DELETE FROM digests WHERE threadId = :threadId")
    suspend fun deleteDigests(threadId: String)

    @Query("DELETE FROM digests WHERE atMs < :beforeMs")
    suspend fun pruneDigests(beforeMs: Long)

    @Insert
    suspend fun insertJob(row: JobRow): Long

    @Update
    suspend fun updateJob(row: JobRow)

    @Query("SELECT * FROM jobs ORDER BY rowid")
    suspend fun jobs(): List<JobRow>

    @Query("DELETE FROM jobs WHERE rowid = :id")
    suspend fun deleteJob(id: Long): Int
}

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

/** Encodes the model's working history. Pure, so the format is covered by a JVM test. */
object ContextCodec {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Message.serializer())

    fun encode(messages: List<Message>): String = json.encodeToString(serializer, messages)

    /** Fails: returns an empty list for null, blank or undecodable input. */
    fun decode(stored: String?): List<Message> =
        stored?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
            ?: emptyList()

    fun encodeTaint(origins: Set<Origin>): String = origins.joinToString(",") { it.name }

    fun decodeTaint(stored: String): Set<Origin> =
        stored.split(',').mapNotNull { name -> Origin.entries.firstOrNull { it.name == name } }.toSet()
}

/** What [ThreadStore.loadContext] returns. */
class StoredContext(val messages: List<Message>, val taint: Set<Origin>)

/**
 * Chats: Room for threads, items and context; one file per chat for its screen history.
 * - Writes: `files/agentcore/screens/<threadId>.json` ([saveScreens]), left out of cloud backup by
 *   `backup_rules.xml` and `data_extraction_rules.xml`; [delete] removes it with the chat.
 */
class ThreadStore(
    private val dao: AgentDao,
    private val screensDir: File,
    private val now: () -> Long = System::currentTimeMillis,
) {

    fun threads(): Flow<List<ThreadHead>> = dao.threads()

    fun items(threadId: String): Flow<List<ItemRow>> = dao.items(threadId)

    /** A new chat. Without a [title] its first message names it ([append]). */
    suspend fun create(title: String? = null, voice: Boolean = false): ThreadRow {
        val time = now()
        val by = if (title == null) TitleBy.NONE else TitleBy.MODEL
        return ThreadRow(UUID.randomUUID().toString(), title ?: DEFAULT_TITLE, time, time, titleBy = by.name, voice = voice).also { dao.upsertThread(it) }
    }

    suspend fun thread(threadId: String): ThreadRow? = dao.thread(threadId)

    /** The user's own name for the chat; nothing replaces it. Blank changes nothing. */
    suspend fun rename(threadId: String, title: String) {
        title.trim().takeIf(String::isNotEmpty)?.let { dao.setUserTitle(threadId, it.take(MAX_TITLE)) }
    }

    suspend fun pin(threadId: String, pinned: Boolean) = dao.setPinned(threadId, pinned)

    /** The chats whose name holds [query], or where every word of it, or its start, was said; one entry per chat, in list order. */
    suspend fun find(query: String): List<ChatHit> {
        val wanted = query.trim()
        if (wanted.isEmpty()) return emptyList()
        val said = search(wanted, MAX_HITS, prefix = true).groupBy { it.threadId }
        return dao.threads().first().mapNotNull { chat ->
            when {
                chat.title.contains(wanted, ignoreCase = true) -> ChatHit(chat, null)
                else -> said[chat.id]?.let { ChatHit(chat, excerpt(it.first().text, wanted)) }
            }
        }
    }

    /** A better name than the start of the request. Does nothing when the chat got one already. */
    suspend fun improveName(threadId: String, title: String) =
        dao.replaceTitle(threadId, title.take(MAX_TITLE), TitleBy.MODEL.name, from = TitleBy.REQUEST.name)

    /** The message a chat is named after, or null when it has its final name. */
    suspend fun toName(threadId: String): String? =
        if (dao.thread(threadId)?.titleBy == TitleBy.REQUEST.name) dao.firstRequest(threadId) else null

    suspend fun delete(threadId: String) {
        dao.deleteDigests(threadId)
        dao.deleteItems(threadId)
        dao.deleteThread(threadId)
        withContext(Dispatchers.IO) { screensFile(threadId)?.delete() }
    }

    /** The chat's saved screen history ([ScreenHistory.encode]), or null when there is none. */
    suspend fun loadScreens(threadId: String): String? = withContext(Dispatchers.IO) {
        screensFile(threadId)?.takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }
    }

    /**
     * Replace the chat's screen history.
     * - Fails: open; a failed write keeps the previous file. Written to a temporary file and
     *   renamed, so a crash mid-write never leaves half a file.
     */
    suspend fun saveScreens(threadId: String, encoded: String) = withContext(Dispatchers.IO) {
        val file = screensFile(threadId) ?: return@withContext
        runCatching {
            screensDir.mkdirs()
            val tmp = File(screensDir, "${file.name}.tmp")
            tmp.writeText(encoded)
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    /** Null for an id that is not a plain thread id, so no id can name a path outside [screensDir]. */
    private fun screensFile(threadId: String): File? =
        threadId.takeIf { SAFE_ID.matches(it) }?.let { File(screensDir, "$it.json") }

    /** Empty the visible transcript and keep the model's context. */
    suspend fun clearItems(threadId: String) = dao.deleteItems(threadId)

    /** Adds one item to the chat. The first message from the user also names it. */
    suspend fun append(
        threadId: String,
        kind: ItemKind,
        text: String,
        tool: String? = null,
        ok: Boolean? = null,
        attachments: List<Attachment> = emptyList(),
    ): Long {
        val attachmentsJson = attachments.takeIf { it.isNotEmpty() }
            ?.let { Json.encodeToString(ListSerializer(Attachment.serializer()), it) }
        if (kind == ItemKind.USER) {
            (nameFrom(text) ?: attachments.firstOrNull()?.displayName?.take(MAX_TITLE))
                ?.let { dao.replaceTitle(threadId, it, TitleBy.REQUEST.name, from = TitleBy.NONE.name) }
        }
        return dao.insertItem(
            ItemRow(
                threadId = threadId,
                atMs = now(),
                kind = kind.name,
                text = text,
                tool = tool,
                ok = ok,
                attachmentsJson = attachmentsJson,
            ),
        )
    }

    /** Marks in the chat that run [runId] starts here ([ItemKind.RUN]). */
    suspend fun startRun(threadId: String, runId: String) {
        append(threadId, ItemKind.RUN, runId)
    }

    /** Run [runId] ended here. A run that goes on elsewhere ([TurnEnd.HANDED_OFF]) is ended again there. */
    suspend fun endRun(threadId: String, runId: String, end: TurnEnd) = dao.setRunEnd(threadId, runId, end.name, now())

    suspend fun loadContext(threadId: String): StoredContext {
        val row = dao.thread(threadId)
        return StoredContext(ContextCodec.decode(row?.contextJson), ContextCodec.decodeTaint(row?.taint.orEmpty()))
    }

    /** Replace the thread's model history. [messages] must already be [ContextAssembler.forStorage]. */
    suspend fun saveContext(threadId: String, messages: List<Message>, taint: Set<Origin>) =
        dao.setContext(threadId, ContextCodec.encode(messages), ContextCodec.encodeTaint(taint), now())

    /**
     * Search what was said in every thread.
     * - Contract: [query] is plain words. Each word is quoted, so nothing the model writes can be
     *   read as full-text-search syntax. With [prefix] the start of a word is enough.
     */
    suspend fun search(query: String, limit: Int = 5, prefix: Boolean = false): List<ItemRow> {
        val terms = query.split(Regex("\\s+")).map { it.replace("\"", "") }.filter { it.length > 1 }
        if (terms.isEmpty()) return emptyList()
        return dao.search(terms.joinToString(" ") { if (prefix) "\"$it*\"" else "\"$it\"" }, limit)
    }

    /** The chat's newest [limit] messages from the user, oldest first. */
    suspend fun userTexts(threadId: String, limit: Int = 60): List<String> =
        dao.recentMessages(threadId, limit).reversed().filter { it.kind == ItemKind.USER.name }.map { it.text }

    /** The last thing the user asked in the chat and the last thing AURA said. */
    suspend fun lastExchange(threadId: String): Pair<String?, String?> {
        val rows = dao.recentMessages(threadId, LAST_FEW)
        return rows.firstOrNull { it.kind == ItemKind.USER.name }?.text to rows.firstOrNull { it.kind == ItemKind.ASSISTANT.name }?.text
    }

    /** The last [limit] user and assistant messages of a thread, oldest first, as "user: ..." lines. */
    suspend fun recentTranscript(threadId: String, limit: Int = 40): String =
        dao.recentMessages(threadId, limit).reversed().joinToString("\n") { row ->
            (if (row.kind == ItemKind.USER.name) "user: " else "assistant: ") + row.text.take(1_000)
        }

    suspend fun setSummary(threadId: String, summary: String) = dao.setSummary(threadId, summary)

    suspend fun setUndo(threadId: String, undo: Undo?) = dao.setUndo(threadId, undo?.let { Json.encodeToString(Undo.serializer(), it) })

    /**
     * Take back the last turn: its context and taint as they were, and its messages gone from the
     * chat. Returns what the user had sent (text and files), or null when it cannot be taken back.
     */
    suspend fun undo(threadId: String): Pair<String, List<Attachment>>? {
        val row = dao.thread(threadId) ?: return null
        val undo = row.undo?.let { runCatching { Json.decodeFromString(Undo.serializer(), it) }.getOrNull() } ?: return null
        val asked = dao.item(undo.fromItem)?.takeIf { it.threadId == threadId } ?: return null
        val files = asked.attachmentsJson?.let { runCatching { Json.decodeFromString(ListSerializer(Attachment.serializer()), it) }.getOrNull() }.orEmpty()
        dao.deleteItemsFrom(threadId, undo.fromItem)
        dao.restore(threadId, undo.contextJson, undo.taint)
        return asked.text to files
    }

    /** Every file attached in [threadId], oldest first. A row that does not parse is skipped. */
    suspend fun attachments(threadId: String): List<Attachment> = dao.attachmentRows(threadId).flatMap { json ->
        runCatching { kotlinx.serialization.json.Json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Attachment.serializer()), json) }
            .getOrDefault(emptyList())
    }

    /** The user and assistant messages within [AROUND_MS] of item [id] in its thread, oldest first, at most [AROUND_MAX]. */
    suspend fun around(id: Long): List<ItemRow> {
        val hit = dao.item(id) ?: return emptyList()
        val rows = dao.itemsBetween(hit.threadId, hit.atMs - AROUND_MS, hit.atMs + AROUND_MS)
        val at = rows.indexOfFirst { it.rowid == id }.coerceAtLeast(0)
        return rows.drop((at - AROUND_MAX / 2).coerceAtLeast(0)).take(AROUND_MAX)
    }

    companion object {
        private const val AROUND_MS = 6 * 60 * 60 * 1000L
        private const val AROUND_MAX = 8
        private const val LAST_FEW = 12
        const val DEFAULT_TITLE = "New chat"
        private const val MAX_TITLE = 60

        /** Messages a chat search looks through, newest first. */
        private const val MAX_HITS = 300
        private const val EXCERPT_BEFORE = 24
        private const val EXCERPT_CHARS = 90

        /** The part of [text] around the first word of [query], on one line. */
        internal fun excerpt(text: String, query: String): String {
            val line = text.replace(Regex("\\s+"), " ").trim()
            val at = line.indexOf(query.trim().substringBefore(' '), ignoreCase = true).coerceAtLeast(0)
            val from = if (at <= EXCERPT_BEFORE) 0 else line.indexOf(' ', at - EXCERPT_BEFORE) + 1
            val part = line.drop(from).take(EXCERPT_CHARS)
            return (if (from > 0) "…" else "") + part + if (from + part.length < line.length) "…" else ""
        }

        /** A `/goal` or `/btw` in front of a message is an instruction to the app, not what the chat is about. */
        private val COMMAND = Regex("^/\\w+\\s+")

        /** A chat's name from the user's message: its first line, cut at a word. Null when there are no words. */
        fun nameFrom(text: String): String? {
            val line = text.lineSequence().map { it.trim().replace(COMMAND, "") }.firstOrNull(String::isNotEmpty)?.replace(Regex("\\s+"), " ") ?: return null
            if (line.length <= MAX_TITLE) return line
            val cut = line.take(MAX_TITLE - 1)
            return cut.substringBeforeLast(' ', cut).trimEnd(' ', ',', '.', ';', ':') + "…"
        }

        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}

package com.aura.desktop

import com.aura.aura_ui.AuraLog
import com.aura.aura_ui.KeyValueStore
import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Turns a file's bytes into something only this user account can read, and back. */
interface Cipher {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** Windows' own encryption, tied to the signed-in Windows account (DPAPI). */
object WindowsCipher : Cipher {
    override fun seal(plain: ByteArray): ByteArray = Crypt32Util.cryptProtectData(plain)
    override fun open(sealed: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(sealed)

    val isAvailable: Boolean = System.getProperty("os.name").startsWith("Windows")
}

/**
 * Settings in one small JSON file, or an encrypted one when it has a [cipher].
 *
 * - Contract: several open AURAs may share the file. A save locks it, reads it again and changes only the keys it was
 *   given; a read sees what another AURA saved. The file is replaced in one move, so a crash leaves the old
 *   one. [fixed] values win over saved ones and are never written: keys that come from the environment. A
 *   value whose name [isSecret] is kept in memory only when there is no [cipher].
 * - Fails: a file that cannot be decoded (another Windows account, damaged) is set aside as `<name>.bad` and the
 *   values already read stay, so nothing is overwritten unread. A file that cannot be read or saved
 *   at the moment changes nothing: what could not be saved stays in memory and goes out with the next save.
 * - Reads/Writes: [file], and `<name>.lock` beside it, which stays empty.
 */
class FileStore(
    private val file: File,
    private val cipher: Cipher? = null,
    private val fixed: Map<String, String> = emptyMap(),
    private val isSecret: (String) -> Boolean = { false },
) : KeyValueStore {
    /** What [file] held when [stamp] was taken. */
    private class Saved(val values: Map<String, JsonElement>, val stamp: Pair<Long, Long>?)

    @Volatile
    private var saved: Saved = Saved(emptyMap(), null)

    /** Changes that are not in the file, over what it says; null for a removed key. */
    @Volatile
    private var unsaved: Map<String, JsonElement?> = emptyMap()

    private fun stamp(): Pair<Long, Long>? =
        runCatching { Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).let { it.lastModifiedTime().to(TimeUnit.NANOSECONDS) to it.size() } }.getOrNull()

    /**
     * Reads the file again. Throws [IOException] when it is there and cannot be read now.
     * - Why `Files` and not `File.readBytes`: that one keeps Windows from replacing the file while it is read.
     */
    private fun load(): Saved {
        // No file: a new one, or one just set aside. What this program knows is then the best there is.
        val stamp = stamp() ?: return Saved(saved.values, null)
        val bytes = Files.readAllBytes(file.toPath())
        val values = runCatching { Json.parseToJsonElement((cipher?.open(bytes) ?: bytes).decodeToString()) as JsonObject }.getOrElse {
            AuraLog.w(TAG, "${file.name} cannot be read; set aside", it)
            Files.move(file.toPath(), File(file.path + ".bad").toPath(), StandardCopyOption.REPLACE_EXISTING)
            return Saved(saved.values, null)
        }
        return Saved(values, stamp)
    }

    private val values: Map<String, JsonElement>
        get() {
            val now = stamp()
            if (now != null && now != saved.stamp) {
                synchronized(this) {
                    runCatching { saved = load() }.onFailure { AuraLog.w(TAG, "${file.name} cannot be read now", it) }
                }
            }
            return saved.values.changedBy(unsaved)
        }

    private fun Map<String, JsonElement>.changedBy(changes: Map<String, JsonElement?>): Map<String, JsonElement> {
        if (changes.isEmpty()) return this
        val next = toMutableMap()
        changes.forEach { (key, value) -> if (value == null) next.remove(key) else next[key] = value }
        return next
    }

    /** Saves [changes] over what the file holds now, or over nothing when [clear]. False when they are only in memory. */
    private fun save(changes: Map<String, JsonElement?>, clear: Boolean): Boolean = synchronized(this) {
        val waiting = if (clear) changes else unsaved + changes
        runCatching {
            locked {
                saved = load()
                val next = (if (clear) emptyMap() else saved.values).changedBy(waiting)
                val plain = JsonObject(next.filterKeys { cipher != null || !isSecret(it) })
                write(plain.toString().encodeToByteArray())
                saved = Saved(plain, stamp())
            }
            unsaved = if (cipher == null) waiting.filterKeys(isSecret) else emptyMap()
        }.onFailure {
            unsaved = waiting
            AuraLog.e(TAG, "could not save ${file.name}", it)
        }.isSuccess
    }

    private fun write(plain: ByteArray) {
        val part = File(file.path + ".part")
        part.writeBytes(cipher?.seal(plain) ?: plain)
        // Windows refuses to replace a file in the moment another program (a virus scanner, another AURA) has it open.
        repeat(MOVE_TRIES - 1) {
            if (runCatching { move(part) }.isSuccess) return
            Thread.sleep(MOVE_WAIT_MS)
        }
        move(part)
    }

    private fun move(part: File) = Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)

    /** One save at a time: [saving] among the stores of this program, the lock file among programs. */
    private fun locked(body: () -> Unit) = synchronized(saving) {
        file.absoluteFile.parentFile.mkdirs()
        FileChannel.open(File(file.path + ".lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { body() }
        }
    }

    private fun primitive(key: String): JsonPrimitive? = fixed[key]?.let(::JsonPrimitive) ?: values[key] as? JsonPrimitive

    override fun getString(key: String, default: String?): String? = primitive(key)?.takeIf { it.isString }?.contentOrNull ?: default
    override fun getInt(key: String, default: Int): Int = primitive(key)?.takeIf { !it.isString }?.intOrNull ?: default
    override fun getLong(key: String, default: Long): Long = primitive(key)?.takeIf { !it.isString }?.longOrNull ?: default
    override fun getBoolean(key: String, default: Boolean): Boolean = primitive(key)?.takeIf { !it.isString }?.booleanOrNull ?: default
    override fun getStringSet(key: String, default: Set<String>?): Set<String>? =
        (values[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: default

    override fun contains(key: String): Boolean = key in fixed || key in values
    override fun keys(): Set<String> = fixed.keys + values.keys
    override fun edit(): KeyValueStore.Editor = Edit()

    private inner class Edit : KeyValueStore.Editor {
        private val changes = LinkedHashMap<String, JsonElement?>()
        private var clear = false

        private fun put(key: String, value: JsonElement?) = apply { changes[key] = value }

        override fun putString(key: String, value: String?) = put(key, value?.let(::JsonPrimitive))
        override fun putInt(key: String, value: Int) = put(key, JsonPrimitive(value))
        override fun putLong(key: String, value: Long) = put(key, JsonPrimitive(value))
        override fun putBoolean(key: String, value: Boolean) = put(key, JsonPrimitive(value))
        override fun putStringSet(key: String, value: Set<String>?) = put(key, value?.let { set -> JsonArray(set.map(::JsonPrimitive)) })
        override fun remove(key: String) = put(key, null)
        override fun clear() = apply { clear = true }
        override fun apply() { commit() }

        override fun commit(): Boolean = save(changes.toMap(), clear)
    }

    private companion object {
        const val TAG = "FileStore"
        const val MOVE_TRIES = 10
        const val MOVE_WAIT_MS = 20L

        /** A program may not lock one file twice, so its own stores wait here first. */
        val saving = Any()
    }
}

/**
 * Marks which chats have a task running, so one the program died in can be offered again: one small file per chat.
 * - Contract: a mark left by another AURA that is still open is not offered; this program's own are,
 *   which is right at launch, before any task starts.
 * - Why not in `settings.json`: a mark is written and removed with every task, and each belongs to one program.
 * - Fails: a mark that cannot be written or read only means the offer is missing.
 */
class RunningMarks(private val dir: File) {
    fun mark(threadId: String, request: String?) {
        val file = File(dir, threadId)
        runCatching {
            if (request == null) file.delete() else { dir.mkdirs(); file.writeText("${ProcessHandle.current().pid()}\n$request") }
        }.onFailure { AuraLog.w("RunningMarks", "could not mark a task", it) }
    }

    /** The chat and request of one task left unfinished, or null. */
    fun left(): Pair<String, String>? = dir.listFiles().orEmpty().firstNotNullOfOrNull { file ->
        val text = runCatching { file.readText() }.getOrNull() ?: return@firstNotNullOfOrNull null
        val owner = text.substringBefore('\n').toLongOrNull() ?: return@firstNotNullOfOrNull null
        val openElsewhere = owner != ProcessHandle.current().pid() && ProcessHandle.of(owner).isPresent
        if (openElsewhere) null else file.name to text.substringAfter('\n')
    }
}

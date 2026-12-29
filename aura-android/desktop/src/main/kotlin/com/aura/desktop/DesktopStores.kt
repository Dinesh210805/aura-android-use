package com.aura.desktop

import com.aura.aura_ui.AuraLog
import com.aura.aura_ui.KeyValueStore
import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
 * - Contract: a save replaces the file in one move, so a crash leaves the old file. [fixed] values
 *   win over saved ones and are never written: keys that come from the environment. A value whose
 *   name [isSecret] is kept in memory only when there is no [cipher].
 * - Fails: a file that cannot be read (another Windows account, damaged) is set aside as `<name>.bad`
 *   and the store starts empty, so it is never overwritten.
 */
class FileStore(
    private val file: File,
    private val cipher: Cipher? = null,
    private val fixed: Map<String, String> = emptyMap(),
    private val isSecret: (String) -> Boolean = { false },
) : KeyValueStore {
    // ponytail: read once, so a second running AURA does not see this one's changes until it restarts.
    @Volatile
    private var values: Map<String, JsonElement> = load()

    private fun load(): Map<String, JsonElement> {
        if (!file.exists()) return emptyMap()
        return runCatching {
            val bytes = file.readBytes()
            Json.parseToJsonElement((cipher?.open(bytes) ?: bytes).decodeToString()) as JsonObject
        }.getOrElse {
            AuraLog.w(TAG, "${file.name} cannot be read; set aside", it)
            Files.move(file.toPath(), File(file.path + ".bad").toPath(), StandardCopyOption.REPLACE_EXISTING)
            emptyMap()
        }
    }

    private fun save(next: Map<String, JsonElement>): Boolean = runCatching {
        val kept = if (cipher == null) next.filterKeys { !isSecret(it) } else next
        val plain = JsonObject(kept).toString().encodeToByteArray()
        file.absoluteFile.parentFile.mkdirs()
        val part = File(file.path + ".part")
        part.writeBytes(cipher?.seal(plain) ?: plain)
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }.onFailure { AuraLog.e(TAG, "could not save ${file.name}", it) }.isSuccess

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

        override fun commit(): Boolean = synchronized(this@FileStore) {
            val next = (if (clear) emptyMap() else values).toMutableMap()
            changes.forEach { (key, value) -> if (value == null) next.remove(key) else next[key] = value }
            values = next
            save(next)
        }
    }

    private companion object {
        const val TAG = "FileStore"
    }
}

/**
 * Marks which chats have a task running, so one the program died in can be offered again: one small file per chat.
 * - Contract: a mark left by another AURA that is still open is not offered; this program's own are,
 *   which is right at launch, before any task starts.
 * - Why not in `settings.json`: two open AURAs each save the whole file, and a finished task would come back.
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

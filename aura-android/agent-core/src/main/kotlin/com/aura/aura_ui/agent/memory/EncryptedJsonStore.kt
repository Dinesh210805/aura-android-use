package com.aura.aura_ui.agent.memory

import com.aura.aura_ui.AuraLog
import com.aura.aura_ui.KeyValueStore
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Generic key->List<T> JSON store over EncryptedSharedPreferences (AES-256 at rest, Keystore master
 * key). V-3 decided this over SQLCipher/Room (not on classpath; shared AuraDatabase stays untouched).
 * Resilient init copied from McpSecretStore: a Keystore failure falls back to MODE_PRIVATE so memory
 * never crashes the agent. All reads are fail-soft (corrupt/absent JSON -> empty list).
 *
 * ## B2/M8 — encrypt-or-warn
 *
 * The Keystore fallback used to be **silent** (only a `Log.w`), so on a ROM with a broken keystore
 * user memories were written to plaintext with no signal. Now:
 *  - [isEncrypted] reports whether the at-rest cipher is actually active, so callers/UI can warn.
 *  - [failClosedWhenUnencrypted] makes writes **refuse** to persist plaintext (fail-closed). Stores
 *    holding user-derived PII (`aura_memory`, `aura_learnings`) opt in; durability-critical stores
 *    that carry less sensitive data (the run ledger) stay warn-only so they keep working.
 */
class EncryptedJsonStore(
    private val prefs: KeyValueStore,
    /** True when the at-rest AES cipher is active; false when we fell back to plaintext prefs. */
    val isEncrypted: Boolean,
    private val failClosedWhenUnencrypted: Boolean,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun <T> read(key: String, serializer: KSerializer<T>): List<T> =
        prefs.getString(key, null)?.let {
            runCatching { json.decodeFromString(ListSerializer(serializer), it) }.getOrNull()
        } ?: emptyList()

    fun <T> write(key: String, list: List<T>, serializer: KSerializer<T>) {
        if (!persistAllowed(key)) return
        prefs.edit().putString(key, json.encodeToString(ListSerializer(serializer), list)).apply()
    }

    /**
     * Synchronous (`commit`) variant for data that must survive an imminent process death — e.g. the
     * run ledger, whose whole point is to persist across a force-stop, where async `apply()` may not
     * flush. Call off the main thread (blocking disk I/O).
     */
    fun <T> writeBlocking(key: String, list: List<T>, serializer: KSerializer<T>) {
        if (!persistAllowed(key)) return
        prefs.edit().putString(key, json.encodeToString(ListSerializer(serializer), list)).commit()
    }

    /** Test/diagnostic hook: write a raw string under a key (used to inject corrupt JSON). */
    fun writeRaw(key: String, raw: String) {
        if (!persistAllowed(key)) return
        prefs.edit().putString(key, raw).apply()
    }

    fun keys(): Set<String> = prefs.keys()
    fun clearAll() = prefs.edit().clear().apply()

    /**
     * Whether a write may proceed. Fail-closed stores refuse to write plaintext when the cipher is
     * unavailable — better to lose an untrusted-ROM memory than persist PII in the clear.
     */
    private fun persistAllowed(key: String): Boolean {
        if (isEncrypted || !failClosedWhenUnencrypted) return true
        AuraLog.w(TAG, "refusing plaintext write to '$key' — keystore unavailable, store is fail-closed")
        return false
    }

    companion object {
        private const val TAG = "EncryptedJsonStore"
    }
}

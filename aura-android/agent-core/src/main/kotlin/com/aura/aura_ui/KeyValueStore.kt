package com.aura.aura_ui

/**
 * Small settings on disk, by key. The method names are those of Android's `SharedPreferences`.
 *
 * - Contract: safe on any thread. An edit is applied whole or not at all, and a read after
 *   [Editor.apply] sees it. A value of another type than asked for reads as the default.
 * - Why an interface: Android keeps these in `SharedPreferences` (`AndroidStores.kt` in `:app`),
 *   the desktop in a file (`DesktopStores.kt` in `:desktop`).
 */
interface KeyValueStore {
    fun getString(key: String, default: String?): String?
    fun getInt(key: String, default: Int): Int
    fun getLong(key: String, default: Long): Long
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getStringSet(key: String, default: Set<String>?): Set<String>?
    fun contains(key: String): Boolean
    fun keys(): Set<String>
    fun edit(): Editor

    interface Editor {
        /** A null [value] removes the key. */
        fun putString(key: String, value: String?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun putStringSet(key: String, value: Set<String>?): Editor
        fun remove(key: String): Editor
        fun clear(): Editor

        /** Saves, without waiting for the disk where the platform allows it. */
        fun apply()

        /** Saves and waits for the disk; false when that failed. */
        fun commit(): Boolean
    }
}

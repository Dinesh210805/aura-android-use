package com.aura.aura_ui

import android.content.SharedPreferences

/** This prefs file as a [KeyValueStore], for the shared agent code in `:agent-core`. */
fun SharedPreferences.asStore(): KeyValueStore = PrefsStore(this)

private class PrefsStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun getString(key: String, default: String?) = prefs.getString(key, default)
    override fun getInt(key: String, default: Int) = prefs.getInt(key, default)
    override fun getLong(key: String, default: Long) = prefs.getLong(key, default)
    override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
    override fun getStringSet(key: String, default: Set<String>?): Set<String>? = prefs.getStringSet(key, default)
    override fun contains(key: String) = prefs.contains(key)
    override fun keys(): Set<String> = prefs.all.keys
    override fun edit(): KeyValueStore.Editor = PrefsEditor(prefs.edit())
}

private class PrefsEditor(private val editor: SharedPreferences.Editor) : KeyValueStore.Editor {
    override fun putString(key: String, value: String?) = also { editor.putString(key, value) }
    override fun putInt(key: String, value: Int) = also { editor.putInt(key, value) }
    override fun putLong(key: String, value: Long) = also { editor.putLong(key, value) }
    override fun putBoolean(key: String, value: Boolean) = also { editor.putBoolean(key, value) }
    override fun putStringSet(key: String, value: Set<String>?) = also { editor.putStringSet(key, value) }
    override fun remove(key: String) = also { editor.remove(key) }
    override fun clear() = also { editor.clear() }
    override fun apply() = editor.apply()
    override fun commit() = editor.commit()
}

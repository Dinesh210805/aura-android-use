package com.aura.aura_ui.agent.memory

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.aura.aura_ui.asStore

private const val TAG = "EncryptedStore"

/**
 * The prefs file [name], encrypted with a Keystore key, and whether that worked.
 * - Fails: with a broken Keystore the file is opened in plain text and the flag is false. The
 *   stores built on it then refuse to write secrets.
 */
internal fun encryptedPrefs(context: Context, name: String): Pair<SharedPreferences, Boolean> = runCatching {
    val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
    EncryptedSharedPreferences.create(
        context, name, key,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )
}.fold(
    onSuccess = { it to true },
    onFailure = {
        Log.w(TAG, "EncryptedSharedPreferences unavailable for '$name', plain fallback", it)
        context.getSharedPreferences(name, Context.MODE_PRIVATE) to false
    },
)

/** The store kept in the encrypted prefs file [storeName]. */
@Suppress("ktlint:standard:function-naming")
fun EncryptedJsonStore(context: Context, storeName: String, failClosedWhenUnencrypted: Boolean = false): EncryptedJsonStore {
    val (prefs, encrypted) = encryptedPrefs(context, storeName)
    return EncryptedJsonStore(prefs.asStore(), encrypted, failClosedWhenUnencrypted)
}

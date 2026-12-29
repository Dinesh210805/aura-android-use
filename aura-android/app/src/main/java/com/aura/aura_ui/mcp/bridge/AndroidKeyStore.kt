package com.aura.aura_ui.mcp.bridge

import android.content.Context
import com.aura.aura_ui.agent.memory.encryptedPrefs
import com.aura.aura_ui.asStore

/** The phone's provider keys and model choices, in the encrypted prefs file [ProviderKeyStore.PREFS_NAME]. */
@Suppress("ktlint:standard:function-naming")
fun ProviderKeyStore(context: Context): ProviderKeyStore {
    val (prefs, encrypted) = encryptedPrefs(context, ProviderKeyStore.PREFS_NAME)
    return ProviderKeyStore(prefs.asStore(), encrypted)
}

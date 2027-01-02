package com.aura.aura_ui.agentcore

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.aura.aura_ui.notifications.AuraNotificationListenerService
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * What the user lets AURA do before the phone is unlocked.
 *
 * - Contract: [on] covers only what shows nothing private and reaches nobody. [calls] and [notifications] are off until
 *   the user turns them on. [mayCall] and [mayRead] also need Android's permission, which can be taken back at any time.
 * - Reads/Writes: prefs file [PREFS].
 * - Fails: closed. Saved people that cannot be read count as none.
 * - Change together: `LockedUseScreen`, where they are set; [LockedTools], which asks at every request.
 */
class LockedUse(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var on: Boolean
        get() = prefs.getBoolean(KEY_ON, true)
        set(value) = prefs.edit().putBoolean(KEY_ON, value).apply()

    var calls: Boolean
        get() = prefs.getBoolean(KEY_CALLS, false)
        set(value) = prefs.edit().putBoolean(KEY_CALLS, value).apply()

    var notifications: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATIONS, false)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFICATIONS, value).apply()

    /** The people AURA may call. */
    var contacts: List<LockedContact>
        get() = prefs.getString(KEY_CONTACTS, null)?.let { runCatching { Json.decodeFromString(PEOPLE, it) }.getOrNull() }.orEmpty()
        set(value) = prefs.edit().putString(KEY_CONTACTS, Json.encodeToString(PEOPLE, value)).apply()

    /** Adds [person]. Another number under the same name replaces the first: AURA is told only the name. */
    fun add(person: LockedContact) {
        contacts = contacts.filterNot { it.name.equals(person.name, ignoreCase = true) } + person
    }

    fun canPlaceCalls(): Boolean = ContextCompat.checkSelfPermission(app, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    fun canReadNotifications(): Boolean = AuraNotificationListenerService.isAccessGranted(app)

    val mayCall: Boolean get() = calls && canPlaceCalls()
    val mayRead: Boolean get() = notifications && canReadNotifications()

    private companion object {
        const val PREFS = "agentcore_locked"
        const val KEY_ON = "on"
        const val KEY_CALLS = "calls"
        const val KEY_NOTIFICATIONS = "notifications"
        const val KEY_CONTACTS = "contacts"
        val PEOPLE = ListSerializer(LockedContact.serializer())
    }
}

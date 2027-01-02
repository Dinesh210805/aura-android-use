package com.aura.aura_ui.presentation.screens.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.agentcore.AgentCore
import com.aura.aura_ui.agentcore.LockedContact
import com.aura.aura_ui.agentcore.LockedUse
import com.aura.aura_ui.presentation.components.AuraDivider
import com.aura.aura_ui.presentation.components.AuraPage
import com.aura.aura_ui.presentation.components.AuraRow
import com.aura.aura_ui.presentation.components.AuraSection
import com.aura.aura_ui.presentation.components.AuraToggleRow

private val INSET = 52.dp

/**
 * What AURA does before the phone is unlocked, and for whom it may call.
 * - Contract: a switch is on only when Android's permission for it is granted too. A person is picked in Android's own
 *   contact picker, which hands over that one number, so no Contacts permission is needed.
 * - Reads/Writes: [LockedUse].
 */
@Composable
fun LockedUseScreen() {
    val context = LocalContext.current
    val use = remember { AgentCore.get(context).lockedUse }
    var on by remember { mutableStateOf(use.on) }
    var calls by remember { mutableStateOf(use.mayCall) }
    var reads by remember { mutableStateOf(use.mayRead) }
    var people by remember { mutableStateOf(use.contacts) }

    val askToCall = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        use.calls = granted
        calls = granted
    }
    val askToRead = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        use.notifications = use.canReadNotifications()
        reads = use.mayRead
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let { context.pickedPerson(it) }?.let {
            use.add(it)
            people = use.contacts
        }
    }

    AuraPage("On the lock screen") {
        AuraSection(footer = "Say \"Hey AURA\" on the locked phone. AURA knows a phrase, not your voice: anybody near the phone can use what is on here. Everything else asks for the unlock first.") {
            AuraToggleRow(
                "Use AURA while locked", on,
                {
                    use.on = it
                    on = it
                },
                icon = Icons.Outlined.FlashlightOn,
                subtitle = "Torch, volume, music, alarms, timers and questions",
            )
        }
        if (!on) return@AuraPage
        AuraSection(title = "Calls", footer = "AURA calls only the people on this list, by the name shown here.".takeIf { calls }) {
            AuraToggleRow(
                "Make calls", calls,
                { wanted ->
                    if (wanted && !use.canPlaceCalls()) {
                        askToCall.launch(Manifest.permission.CALL_PHONE)
                    } else {
                        use.calls = wanted
                        calls = wanted
                    }
                },
                icon = Icons.Outlined.Call,
                subtitle = "Without an unlock, to people you pick",
            )
            if (calls) {
                people.forEach { person ->
                    AuraDivider(INSET)
                    AuraRow(person.name, icon = Icons.Outlined.Person, subtitle = person.number, trailing = {
                        IconButton(onClick = {
                            use.contacts = people - person
                            people = use.contacts
                        }) { Icon(Icons.Rounded.Close, contentDescription = "Remove ${person.name}") }
                    })
                }
                AuraDivider(INSET)
                AuraRow("Add a person", icon = Icons.Outlined.PersonAdd, onClick = {
                    runCatching { pick.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) }
                })
            }
        }
        AuraSection(title = "Notifications", footer = "Login codes and long numbers are left out, and so are banking apps.") {
            AuraToggleRow(
                "Read notifications aloud", reads,
                { wanted ->
                    if (wanted && !use.canReadNotifications()) {
                        runCatching { askToRead.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    } else {
                        use.notifications = wanted
                        reads = wanted
                    }
                },
                icon = Icons.Outlined.NotificationsActive,
                subtitle = "Anybody near the phone can hear them",
            )
        }
    }
}

/** Fails: null when the picked row has no name or number, or can no longer be read. */
private fun Context.pickedPerson(row: Uri): LockedContact? = runCatching {
    contentResolver.query(row, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use {
        if (!it.moveToFirst()) return@use null
        val name = it.getString(0)?.trim().orEmpty()
        val number = it.getString(1)?.trim().orEmpty()
        LockedContact(name, number).takeIf { name.isNotEmpty() && number.isNotEmpty() }
    }
}.getOrNull()

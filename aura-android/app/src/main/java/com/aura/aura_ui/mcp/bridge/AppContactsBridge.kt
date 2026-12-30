package com.aura.aura_ui.mcp.bridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.aura.aura_ui.contacts.ContactMatch
import com.aura.aura_ui.contacts.ContactResolver
import com.aura.aura_ui.contacts.ContactSyncService
import com.aura.aura_ui.contacts.ResolveResult
import com.aura.mcp.bridge.ContactCandidate
import com.aura.mcp.bridge.ContactResolution
import com.aura.mcp.bridge.ContactsBridge
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `:app` binding for [ContactsBridge] — wires the MCP `resolve_contact` tool to
 * the 5-stage fuzzy [ContactResolver] (exact → prefix → Levenshtein → phonetic
 * → token-sort, built for STT input, with learned STT aliases).
 *
 * The resolver and sync service are Hilt singletons (they need the Room DAOs),
 * but this bridge is constructed by hand next to the other App*Bridge wirings —
 * so it reaches them through an [EntryPoint], the same pattern
 * `AuraOverlayService` uses.
 *
 * Sync strategy: the Room mirror of device contacts is refreshed once per
 * process on first resolve (idempotent upsert). The previously-built
 * ContentObserver re-sync path only arms after `syncWithPermissionCheck`, which
 * nothing calls yet — one sync per process is fresh enough for name→number.
 *
 * All failures degrade to `none`/`permission_denied` — never an exception into
 * the tool layer.
 */
class AppContactsBridge(context: Context) : ContactsBridge {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ContactsEntryPoint {
        fun contactResolver(): ContactResolver
        fun contactSyncService(): ContactSyncService
    }

    private val appContext = context.applicationContext
    private val entryPoint by lazy {
        EntryPointAccessors.fromApplication(appContext, ContactsEntryPoint::class.java)
    }
    private val syncedThisProcess = AtomicBoolean(false)

    override suspend fun resolveContact(name: String): ContactResolution {
        if (!mayRead()) {
            return ContactResolution(ContactResolution.STATUS_PERMISSION_DENIED, emptyList())
        }

        return runCatching {
            if (syncedThisProcess.compareAndSet(false, true)) {
                runCatching { entryPoint.contactSyncService().syncContacts(appContext) }
                    .onFailure {
                        syncedThisProcess.set(false) // retry on the next resolve
                        Log.w(TAG, "contact sync failed, resolving against stale mirror: ${it.message}")
                    }
            }
            val found = ContactResolutionMapper.map(entryPoint.contactResolver().resolve(name))
            found.copy(candidates = found.candidates.map { it.copy(phoneNumber = international(it.phoneNumber)) })
        }.getOrElse {
            Log.w(TAG, "resolveContact failed: ${it.message}")
            ContactResolution(ContactResolution.STATUS_NONE, emptyList())
        }
    }

    override suspend fun resolveNumber(number: String): ContactResolution {
        val full = international(number)
        if (!mayRead()) return ContactResolution(ContactResolution.STATUS_PERMISSION_DENIED, emptyList(), full)
        val found = runCatching { savedAs(number, full) }.getOrElse {
            Log.w(TAG, "number lookup failed: ${it.javaClass.simpleName}")
            emptyList()
        }
        // Several names for one number are one person saved twice, so there is nothing to choose.
        val status = if (found.isEmpty()) ContactResolution.STATUS_NONE else ContactResolution.STATUS_AUTO
        return ContactResolution(status, found, full)
    }

    /** Android's own caller-ID match, so a number saved without its country code is found too. */
    private fun savedAs(number: String, full: String): List<ContactCandidate> {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        val columns = arrayOf(ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.DISPLAY_NAME)
        return appContext.contentResolver.query(uri, columns, null, null, null)?.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(ContactCandidate(rows.getString(0).orEmpty(), rows.getString(1).orEmpty(), full, score = 1f))
                }
            }
        }.orEmpty().filter { it.displayName.isNotBlank() }.distinctBy { it.displayName }.take(MAX_NAMES)
    }

    /** [number] with its country code, taken from the SIM, then the network, then the phone's language. */
    private fun international(number: String): String {
        val phone = appContext.getSystemService(TelephonyManager::class.java)
        val region = listOf(phone?.simCountryIso, phone?.networkCountryIso, Locale.getDefault().country)
            .firstOrNull { !it.isNullOrBlank() }?.uppercase(Locale.ROOT) ?: return number
        return PhoneNumberUtils.formatNumberToE164(number, region) ?: number
    }

    private fun mayRead(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "AppContactsBridge"
        const val MAX_NAMES = 4
    }
}

/**
 * Pure [ResolveResult] → [ContactResolution] mapping — JVM-tested in
 * `ContactResolutionMapperTest`, no Android dependencies.
 */
internal object ContactResolutionMapper {

    fun map(result: ResolveResult): ContactResolution = when (result) {
        is ResolveResult.AutoResolve ->
            ContactResolution(ContactResolution.STATUS_AUTO, listOf(result.match.toCandidate()))
        is ResolveResult.Disambiguate ->
            ContactResolution(ContactResolution.STATUS_DISAMBIGUATE, result.candidates.map { it.toCandidate() })
        ResolveResult.ManualEntry ->
            ContactResolution(ContactResolution.STATUS_NONE, emptyList())
    }

    private fun ContactMatch.toCandidate() = ContactCandidate(
        contactId = contactId,
        displayName = displayName,
        phoneNumber = phoneNumber,
        score = score,
    )
}

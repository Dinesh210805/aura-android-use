package com.aura.aura_ui.ime

import android.annotation.SuppressLint
import android.content.ComponentName
import android.os.Build
import android.provider.Settings
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.aura.aura_ui.accessibility.AccessibilityNodeSearcher
import com.aura.aura_ui.accessibility.AuraAccessibilityService
import com.aura.aura_ui.services.ControlLockStore
import com.aura.aura_ui.services.RemoteRun
import com.aura.aura_ui.utils.AgentLogger
import com.aura.mcp.bridge.TextField
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Brings AURA's keyboard up for text work and gives the person's back afterwards.
 *
 * - Contract: up from the first [field] until [close]: the end of the run, Pause, any tool that is not text work, or
 *   [IDLE_MS] without text work. One session per accessibility service.
 * - Fails: every way out of [field] without a field has already given the person's keyboard back.
 * - Needs Android 11, the first version that lets an accessibility service switch keyboards.
 */
@SuppressLint("NewApi") // Everything that switches is behind [available].
internal class KeyboardSession(private val service: AuraAccessibilityService, private val scope: CoroutineScope) {

    private val lock = Mutex()
    private var target: Pair<Int, Int>? = null
    private var idle: Job? = null

    private val ownId = ComponentName(service, AuraKeyboardService::class.java).flattenToString()

    /** Whether the person turned AURA's keyboard on in the system settings. */
    fun enabled(): Boolean = runCatching {
        service.getSystemService(InputMethodManager::class.java).enabledInputMethodList.any { it.id == ownId || ComponentName.unflattenFromString(it.id) == ComponentName.unflattenFromString(ownId) }
    }.getOrDefault(false)

    fun available(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && enabled()

    /** Closes the keyboard when the run ends or the person pauses it. */
    fun follow() {
        scope.launch {
            combine(ControlLockStore.shared.localRunning, RemoteRun.shared.active, ControlLockStore.shared.pausedByHuman) { local, remote, paused ->
                (local || remote) to paused
            }.distinctUntilChanged().collect { (running, paused) -> if (paused || !running) close(forPerson = true) }
        }
    }

    /** The field at ([x], [y]), or the focused one without a point; null when no field took the focus. */
    suspend fun field(x: Int?, y: Int?): TextField? = lock.withLock {
        if (!available()) return null
        val point = if (x != null && y != null) x to y else null
        if (AuraKeyboardService.inSession) {
            // The next field is tapped with the keyboard up, as a person does. One under the keyboard means the app did
            // not make room for it, so it stays where it is when the keyboard goes.
            if (point == null || AuraKeyboardService.instance?.covers(point.first, point.second) != true) {
                if (point != null && !focus(point.first, point.second)) return null.also { shut(forPerson = false) }
                bound()?.let { target = point ?: target; return it }
            }
            shut(forPerson = false)
        }
        // Hidden first: focusing a field would flash the person's keyboard up.
        service.dismissKeyboard()
        if (point != null && !focus(point.first, point.second)) return null
        if (!switchIn()) return null.also { shut(forPerson = false) }
        service.restoreKeyboard()
        val field = waitForField() ?: return null.also { shut(forPerson = false) }
        withContext(Dispatchers.Main) { AuraKeyboardService.instance?.requestShowSelf(InputMethodManager.SHOW_FORCED) }
        withTimeoutOrNull(SHOW_MS) { AuraKeyboardService.shown.first { it } }
        target = point
        renew()
        return field
    }

    /** Runs [read] while AURA's keyboard is the active one, which Android asks of whoever reads the clipboard. */
    suspend fun <T> whileActive(read: () -> T): T = lock.withLock {
        if (AuraKeyboardService.inSession || !available()) return read()
        try {
            switchIn()
            read()
        } finally {
            shut(forPerson = false)
        }
    }

    /** @param forPerson the person is taking over, so their keyboard may come up by itself again. */
    suspend fun close(forPerson: Boolean = false) = lock.withLock { if (AuraKeyboardService.inSession) shut(forPerson) }

    private suspend fun switchIn(): Boolean {
        AuraKeyboardService.saveUserIme(service, activeIme())
        AuraKeyboardService.inSession = true
        val asked = withContext(Dispatchers.Main) { runCatching { service.softKeyboardController.switchToInputMethod(ownId) }.getOrDefault(false) }
        if (!asked) return false
        return withTimeoutOrNull(SWITCH_MS) {
            while (AuraKeyboardService.instance == null || !activeIme().isOwn()) delay(POLL_MS)
            true
        } == true
    }

    private suspend fun shut(forPerson: Boolean) {
        idle?.cancel()
        target = null
        val wasShown = AuraKeyboardService.shown.value
        // Before the switch, or the person's keyboard would pop up in the middle of AURA's work.
        if (!forPerson) service.dismissKeyboard()
        AuraKeyboardService.inSession = false
        val back = AuraKeyboardService.userIme(service)
        withContext(Dispatchers.Main) {
            val switched = back != null && runCatching { service.softKeyboardController.switchToInputMethod(back) }.getOrDefault(false)
            if (!switched) AuraKeyboardService.instance?.leave()
        }
        if (forPerson) service.restoreKeyboard()
        AgentLogger.Auto.i("AuraKeyboard closed", mapOf("forPerson" to forPerson.toString()))
        if (wasShown) {
            withTimeoutOrNull(SHOW_MS) { AuraKeyboardService.shown.first { !it } }
            delay(SETTLE_MS)
        }
    }

    private suspend fun waitForField(): ImeTextField? {
        withTimeoutOrNull(FIELD_MS) { while (AuraKeyboardService.instance?.boundField() == null) delay(POLL_MS) }
        // Games and terminals say their field is not text; they still take it.
        return bound()
    }

    private fun bound(): ImeTextField? {
        val keyboard = AuraKeyboardService.instance ?: return null
        val field: EditorInfo = keyboard.boundField() ?: keyboard.boundField(anyKind = true) ?: return null
        renew()
        return ImeTextField(keyboard, field)
    }

    /**
     * Taps the field unless it has the focus: a tap would move the cursor.
     * - Contract: false when another field kept the focus, because the keyboard would then write into that one. A field
     *   that never says it is focused (seen on a OnePlus search page) passes.
     */
    private suspend fun focus(x: Int, y: Int): Boolean {
        val node = service.rootInActiveWindow?.let { AccessibilityNodeSearcher.findEditableNodeAtPoint(it, x, y) }
        if (node?.isFocused == true) return true
        val held = service.rootInActiveWindow?.let(AccessibilityNodeSearcher::findFocusedEditableNode)
        // A field that never says it is focused, asked for again: it has it.
        if (AuraKeyboardService.inSession && held == null && x to y == target) return true
        service.tapAwait(x, y)
        delay(FOCUS_MS)
        if (node == null) return true
        val focused = service.rootInActiveWindow?.let(AccessibilityNodeSearcher::findFocusedEditableNode)
        return focused == null || focused == node
    }

    private fun renew() {
        idle?.cancel()
        idle = scope.launch {
            delay(IDLE_MS)
            // Not as a child of [idle]: closing cancels it.
            scope.launch { close(forPerson = true) }
        }
    }

    private fun activeIme(): String? = Settings.Secure.getString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)

    private fun String?.isOwn() = this != null && startsWith(service.packageName + "/")

    private companion object {
        const val IDLE_MS = 15_000L
        const val SWITCH_MS = 1_500L
        const val FIELD_MS = 1_500L
        const val SHOW_MS = 800L
        const val SETTLE_MS = 250L
        const val FOCUS_MS = 200L
        const val POLL_MS = 40L
    }
}

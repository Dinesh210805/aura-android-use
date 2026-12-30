package com.aura.aura_ui.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.aura.aura_ui.services.ControlLockStore
import com.aura.aura_ui.utils.AgentLogger
import com.aura.mcp.server.SensitivePolicy
import com.aura.mcp.text.TextAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * AURA's own keyboard: the person watches it type, and AURA edits text through it.
 *
 * - Contract: it belongs to the agent, not to the person. [KeyboardSession] switches to it for text work and back.
 *   Its keys do nothing; Pause, Mic and End work.
 * - Fails: started with no session open (AURA crashed, the phone restarted, the person picked it by hand), it
 *   switches back to the person's keyboard at once, so nobody is left with keys that do nothing.
 * - Reads/Writes: preferences file `aura_keyboard`: the person's keyboard to go back to.
 * - Why a keyboard at all: apps built with React Native, Flutter or a canvas show accessibility no text field, and
 *   Android lets only the active keyboard and the app in front read the clipboard.
 */
class AuraKeyboardService : InputMethodService() {

    private var view: AuraKeyboardView? = null
    private var scope: CoroutineScope? = null
    private val clips by lazy { getSystemService(ClipboardManager::class.java) }
    private val onClip = ClipboardManager.OnPrimaryClipChangedListener { view?.showClip(clipLine()) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        clips.addPrimaryClipChangedListener(onClip)
        scope = MainScope().also { it.launch { KeyboardControls.mic.collect { look -> view?.showMic(look) } } }
    }

    override fun onDestroy() {
        clips.removePrimaryClipChangedListener(onClip)
        scope?.cancel()
        _shown.value = false
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onCreateInputView(): View = AuraKeyboardView(this).also {
        view = it
        it.showMic(KeyboardControls.mic.value)
        it.showClip(clipLine())
    }

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return inSession
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        // AURA never types into its own app: a field there means the person wants to write.
        if (!inSession || attribute?.packageName == packageName) leave()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        _shown.value = true
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        _shown.value = false
    }

    /** The field of another app that is bound now, or null. [anyKind] also takes one that says it is not text. */
    fun boundField(anyKind: Boolean = false): EditorInfo? = currentInputEditorInfo?.takeIf {
        currentInputStarted && currentInputConnection != null && it.packageName != packageName &&
            (anyKind || it.inputType != InputType.TYPE_NULL)
    }

    /** Lights the key for [piece]; null lets go. */
    fun press(piece: String?) { view?.post { view?.press(piece) } }

    fun showEdit(action: TextAction?) { view?.post { view?.showEdit(action) } }

    /** Does what this field's action key does (Search, Go, Send), or presses Enter where it has none. */
    fun pressAction(): Boolean {
        if (boundField(anyKind = true) == null) return false
        ControlLockStore.shared.noteDispatch(com.aura.aura_ui.services.SelfActionWindow.ActionKind.TYPE)
        press("\n")
        view?.postDelayed({ view?.press(null) }, KEY_SHOWN_MS)
        if (!sendDefaultEditorAction(true)) sendDownUpKeyEvents(android.view.KeyEvent.KEYCODE_ENTER)
        return true
    }

    /** Whether the touch at ([x], [y]) landed on this keyboard. */
    fun covers(x: Int, y: Int): Boolean {
        val shown = view?.takeIf { _shown.value && it.isShown } ?: return false
        val at = IntArray(2).also(shown::getLocationOnScreen)
        return Rect(at[0], at[1], at[0] + shown.width, at[1] + shown.height).contains(x, y)
    }

    /** What the clipboard line says. Never the text of a secret. */
    private fun clipLine(): String? {
        val text = runCatching { clips.primaryClip }.getOrNull()?.let { clip ->
            if (clip.isSensitive()) return "Copied: hidden"
            clip.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        }?.takeIf(String::isNotBlank) ?: return null
        if (SensitivePolicy.screenText(text) is SensitivePolicy.Decision.Block) return "Copied: hidden"
        return "Copied: “${text.trim().replace(Regex("\\s+"), " ").take(MAX_CLIP_LINE)}”"
    }

    /** Goes back to the person's keyboard, or asks which one when AURA does not know it. */
    @Suppress("DEPRECATION")
    fun leave() {
        val back = userIme(this)
        AgentLogger.Auto.i("AuraKeyboard: back to the user's keyboard", mapOf("known" to (back != null).toString()))
        val left = when {
            back == null -> false
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> runCatching { switchInputMethod(back) }.isSuccess
            else -> runCatching {
                getSystemService(InputMethodManager::class.java).setInputMethod(window?.window?.attributes?.token, back)
            }.isSuccess
        }
        if (left) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && runCatching { switchToPreviousInputMethod() }.getOrDefault(false)) return
        getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }

    companion object {
        @Volatile
        var instance: AuraKeyboardService? = null
            private set

        /** True while [KeyboardSession] is using this keyboard. */
        @Volatile
        var inSession = false

        private val _shown = MutableStateFlow(false)

        /** Whether the keyboard is on the screen. */
        val shown: StateFlow<Boolean> = _shown.asStateFlow()

        private const val PREFS = "aura_keyboard"
        private const val KEY_USER_IME = "user_ime"
        private const val MAX_CLIP_LINE = 120
        private const val KEY_SHOWN_MS = 150L

        fun userIme(context: Context): String? = context.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_USER_IME, null)

        /** Remembers the person's keyboard; one of AURA's own is never kept, or there would be nothing to go back to. */
        fun saveUserIme(context: Context, id: String?) {
            if (id.isNullOrBlank() || id.startsWith(context.packageName + "/")) return
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_USER_IME, id).commit()
        }
    }
}

/**
 * True for a clip its source marked sensitive (password managers, codes).
 * - Why the raw key: `ClipDescription.EXTRA_IS_SENSITIVE` is API 33, but apps set this key on older versions too.
 */
internal fun ClipData.isSensitive(): Boolean = description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true

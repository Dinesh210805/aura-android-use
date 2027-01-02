package com.aura.aura_ui.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.telecom.TelecomManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.aura.aura_ui.agentcore.LockedContact
import com.aura.aura_ui.agentcore.LockedReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One conversation on the locked phone: [VoiceLoop] hears and speaks, `LockedAgent` answers.
 *
 * - Contract: main thread only. [onEnd] is called exactly once, unless [end] was called first; the microphone and the
 *   voice are closed by then. Its argument is the request to run after an unlock, in the words that were heard and never in
 *   words a model wrote, or null. Nobody speaking for [FIRST_MS], then for the loop's follow-up window, ends it; so does [MAX_MS].
 *   Gemini Live is never used: a call reaches the whole agent.
 * - A call is placed after "Calling …" was said in full and the voice is closed, so AURA is not heard in it. Talking
 *   over that, or [end], stops it.
 * - Change together: `UnlockPromptActivity`, its owner.
 */
class LockedTalk(
    private val scope: CoroutineScope,
    loop: (VoiceLoop.Brain) -> VoiceLoop,
    private val answer: suspend (heard: String) -> LockedReply,
    /** Keeps the exchange for the owner. Runs on [Dispatchers.IO]. */
    private val note: suspend (heard: String, said: String) -> Unit,
    /** Starts the call; false when Android refused it. */
    private val place: (LockedContact) -> Boolean,
    private val onEnd: (afterUnlock: String?) -> Unit,
) {
    /** What the screen shows. [calling] is who is about to be called. */
    data class Look(val heard: String = "", val said: String = "", val calling: String? = null)

    private val _look = MutableStateFlow(Look())
    val look: StateFlow<Look> = _look.asStateFlow()

    private val loop = loop(VoiceLoop.Brain(::heard))
    val phase: StateFlow<VoiceLoop.Phase> = this.loop.phase
    val level: StateFlow<Float> = this.loop.level
    val hearing: StateFlow<String> = this.loop.hearing

    /** True when this phone could not listen at all, such as without a speech model. */
    val deaf: Boolean get() = _look.value.heard.isEmpty() && loop.trouble.value != null

    private var thinking: Job? = null
    private var watching: Job? = null
    private var calling: LockedContact? = null
    private var unlockFor: String? = null
    private var over = false

    fun start() {
        loop.start(greet = false, windowMs = FIRST_MS)
        watching = scope.launch {
            launch {
                delay(MAX_MS)
                finish()
            }
            launch { loop.trouble.collect { why -> why?.let { t -> _look.update { it.copy(said = t) } } } }
            loop.phase.collect { phase ->
                when (phase) {
                    // The person talked over "Calling …", so they did not want it.
                    VoiceLoop.Phase.LISTENING -> dropCall()
                    VoiceLoop.Phase.IDLE, VoiceLoop.Phase.OFF -> finish()
                    else -> Unit
                }
            }
        }
    }

    private fun heard(words: String) {
        thinking?.cancel()
        dropCall()
        _look.value = Look(heard = words)
        thinking = scope.launch {
            val reply = withContext(Dispatchers.IO) { answer(words) }
            val said = when (reply) {
                is LockedReply.Say -> reply.text
                is LockedReply.Call -> "Calling ${reply.contact.name}."
                LockedReply.Unlock -> "Unlock to do that."
            }
            calling = (reply as? LockedReply.Call)?.contact
            unlockFor = words.takeIf { reply == LockedReply.Unlock }
            _look.value = Look(words, said, calling?.name)
            // Saved also when this closes the next moment.
            scope.launch(Dispatchers.IO + NonCancellable) { runCatching { note(words, said) }.onFailure { Log.w(TAG, "exchange not saved: ${it.message}") } }
            loop.reply(said, if (reply is LockedReply.Say) VoiceLoop.After.FOLLOW_UP else VoiceLoop.After.CLOSE)
        }
    }

    private fun dropCall() {
        if (calling == null) return
        calling = null
        _look.update { it.copy(calling = null) }
    }

    private fun finish() {
        if (over) return
        val person = calling
        end()
        if (person != null && !place(person)) Log.w(TAG, "Android refused the call")
        onEnd(unlockFor)
    }

    /** Stops everything now: nothing is said, called or reported any more. */
    fun end() {
        over = true
        thinking?.cancel()
        watching?.cancel()
        calling = null
        loop.end()
    }

    companion object {
        private const val TAG = "LockedTalk"
        private const val FIRST_MS = 10_000L

        /** A television can keep a conversation going; the screen must go dark again. */
        private const val MAX_MS = 5 * 60_000L

        /** Calls [person] through Android's phone app, which shows over the lock screen. */
        @SuppressLint("MissingPermission") // checked on the first line
        fun call(context: Context, person: LockedContact): Boolean {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return false
            return runCatching { context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", person.number, null), null) }.isSuccess
        }
    }
}

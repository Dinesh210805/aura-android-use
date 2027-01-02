package com.aura.aura_ui.services

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aura.aura_ui.agent.hitl.AskUserBroker
import com.aura.aura_ui.agentcore.AgentCore
import com.aura.aura_ui.overlay.AuraOverlayService
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.voice.ListeningModeController
import com.aura.aura_ui.voice.LockedTalk
import com.aura.aura_ui.voice.VoiceLoop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The one screen of AURA that shows over the lock. After the wake word on a locked phone it either asks for the unlock
 * ("Unlock to talk to AURA") or, with [EXTRA_TALK], holds the conversation that needs none ([LockedTalk]).
 *
 * - Contract, asking: this activity only asks. Opening the overlay after the unlock is owned by
 *   `WakeWordListeningService.awaitUnlockThenListen`, which waits for ACTION_USER_PRESENT.
 * - Contract, talking: nothing of the user's is shown, only what was just heard and the answer. A request that needs the
 *   unlock stays on screen and runs when the phone is unlocked within [UNLOCK_PROMPT_MS]; it is forgotten when the screen
 *   goes off or this closes. The wake word is off meanwhile, and on again however this ends.
 * - Why the prompt does not open the overlay itself: requestDismissKeyguard can report
 *   "cancelled" at once when the lock state is changing (screen just locked or turning off),
 *   and an unlock done a moment later would then open nothing. Talking polls the lock instead, because its request must
 *   not outlive this screen.
 * - Why it is not a page of MainActivity: `showWhenLocked` covers a whole activity, so there it
 *   would show the chats, the settings and the pairing PIN over the lock screen. Never add such a page here either.
 * - Change together: `WakeWordListeningService.launchUnlockActivity`, which starts it, and the
 *   manifest entry, which lets it show over the lock screen in a task of its own.
 */
class UnlockPromptActivity : ComponentActivity() {
    private var closeJob: Job? = null
    private var talk: LockedTalk? = null

    /** What to do after the unlock, shown while AURA waits for it. */
    private val request = mutableStateOf<String?>(null)
    private val shown = mutableStateOf<LockedTalk?>(null)

    /** True while this screen keeps the wake word off. */
    private var holdsWakeWord = false

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (holdsWakeWord) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) { // the manifest attributes need API 27
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent {
            val now = shown.value
            if (now != null) LockedTalkView(now, onClose = ::finish) else UnlockPrompt(request.value, onUnlock = ::requestUnlock)
        }
        open(intent)
    }

    /** A second wake word while this is up: start again with what it asks for. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    /** Stops here and not in [onDestroy], which can come seconds later: a cancelled call must not be placed in between. */
    override fun finish() {
        closeJob?.cancel()
        talk?.end()
        super.finish()
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        talk?.end()
        giveWakeWordBack()
        super.onDestroy()
    }

    private fun open(intent: Intent) {
        talk?.end()
        shown.value = null
        request.value = null
        if (intent.getBooleanExtra(EXTRA_TALK, false)) startTalking() else ask()
    }

    private fun startTalking() {
        holdsWakeWord = true
        talking = true
        // OFF, not ACTIVE: in ACTIVE the service would open this again and its watchdog would start the wake word mid-talk.
        ListeningModeController.getInstance(this).transitionToOff()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val core = AgentCore.get(this)
        // A pause left from a task that is over would refuse every phone tool.
        core.releaseIdlePause()
        val agent = core.lockedAgent()
        var chat: String? = null
        val saving = Mutex()
        // Not the immediate dispatcher: VoiceLoop's callbacks must run after the call they come from, as in the overlay.
        val main = lifecycleScope + Dispatchers.Main
        lateinit var started: LockedTalk
        started = LockedTalk(
            scope = main,
            loop = { brain -> VoiceLoop(applicationContext, main, host = null, brain = brain) },
            answer = agent::reply,
            note = { heard, said -> saving.withLock { chat = core.noteLocked(chat, heard, said) } },
            place = { LockedTalk.call(this, it) },
            onEnd = { afterUnlock ->
                if (afterUnlock != null || started.deaf) askToUnlock(afterUnlock) else finish()
            },
        )
        talk = started
        shown.value = started
        started.start()
        closeJob?.cancel()
        closeJob = lifecycleScope.launch {
            val keyguard = getSystemService(KeyguardManager::class.java)
            while (keyguard.isKeyguardLocked) delay(LOCK_POLL_MS)
            handOver(null)
        }
    }

    /** The talk is over and [request] needs the unlock; with null the overlay just listens after it. */
    internal fun askToUnlock(request: String?) {
        talk?.end()
        shown.value = null
        this.request.value = request
        requestUnlock()
        closeJob?.cancel()
        closeJob = lifecycleScope.launch {
            val keyguard = getSystemService(KeyguardManager::class.java)
            val unlocked = withTimeoutOrNull(UNLOCK_PROMPT_MS) {
                while (keyguard.isKeyguardLocked) delay(LOCK_POLL_MS)
            } != null
            if (unlocked) handOver(request) else finish()
        }
    }

    /**
     * The phone is unlocked: the overlay goes on with [request], or listens.
     * - Why a request is dropped while a task runs or a question waits: it would be taken as the answer. Both can have
     *   begun since the talk did.
     */
    private fun handOver(request: String?) {
        talk?.end()
        // Before the overlay takes the microphone, which turns the wake word off again by itself.
        giveWakeWordBack()
        AuraOverlayService.showAndListen(this, source = "wake_word", request = request.takeUnless { ControlLockStore.shared.localRunning.value || AskUserBroker.shared.pending.value != null })
        finish()
    }

    private fun giveWakeWordBack() {
        if (!holdsWakeWord) return
        holdsWakeWord = false
        talking = false
        ListeningModeController.getInstance(this).transitionToPassive()
    }

    private fun ask() {
        requestUnlock()
        closeJob?.cancel()
        closeJob = lifecycleScope.launch {
            val keyguard = getSystemService(KeyguardManager::class.java)
            withTimeoutOrNull(UNLOCK_PROMPT_MS) {
                while (keyguard.isKeyguardLocked) delay(LOCK_POLL_MS)
            }
            finish()
        }
    }

    private fun requestUnlock() {
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, null)
    }

    companion object {
        /** True to talk without an unlock; else the screen only asks for it. */
        const val EXTRA_TALK = "talk"

        /** True while a talk keeps the wake word off, so the service does not turn it on in the middle. */
        @Volatile
        internal var talking = false
            private set

        /** Matches the service's wait for the unlock; see `WakeWordListeningService.UNLOCK_WAIT_MS`. */
        private const val UNLOCK_PROMPT_MS = 30_000L
        private const val LOCK_POLL_MS = 300L
    }
}

@Composable
private fun UnlockPrompt(request: String?, onUnlock: () -> Unit) {
    AuraUITheme(darkTheme = true) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background.copy(alpha = 0.9f),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = if (request == null) "Unlock to talk to AURA" else "Unlock to do that",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = if (request == null) "AURA heard you. Unlock your phone and it will start listening." else "\u201C$request\u201D",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(24.dp))
                Button(onClick = onUnlock) { Text("Unlock") }
            }
        }
    }
}

package com.aura.aura_ui.services

import android.app.KeyguardManager
import android.content.Intent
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.aura.aura_ui.ui.theme.AuraUITheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Wake word heard on a locked phone: shows "Unlock to talk to AURA" over the lock screen and raises
 * the unlock prompt (PIN, pattern or fingerprint).
 *
 * - Contract: this activity only asks. Opening the overlay after the unlock is owned by
 *   `WakeWordListeningService.awaitUnlockThenListen`, which waits for ACTION_USER_PRESENT.
 * - Why the prompt does not open the overlay itself: requestDismissKeyguard can report
 *   "cancelled" at once when the lock state is changing (screen just locked or turning off),
 *   and an unlock done a moment later would then open nothing.
 * - Why it is not a page of MainActivity: `showWhenLocked` covers a whole activity, so there it
 *   would show the chats, the settings and the pairing PIN over the lock screen.
 * - Stays up until the phone is unlocked or [UNLOCK_PROMPT_MS] passes, so it can be read.
 * - Change together: `WakeWordListeningService.launchUnlockActivity`, which starts it, and the
 *   manifest entry, which lets it show over the lock screen in a task of its own.
 */
class UnlockPromptActivity : ComponentActivity() {
    private var closeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) { // the manifest attributes need API 27
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        setContent { UnlockPrompt(onUnlock = ::requestUnlock) }
        ask()
    }

    /** A second wake word while the prompt is up: ask again and restart the wait. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        ask()
    }

    private fun ask() {
        requestUnlock()
        closeJob?.cancel()
        closeJob = lifecycleScope.launch {
            val keyguard = getSystemService(KeyguardManager::class.java)
            withTimeoutOrNull(UNLOCK_PROMPT_MS) {
                while (keyguard.isKeyguardLocked) delay(300)
            }
            finish()
        }
    }

    private fun requestUnlock() {
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, null)
    }

    private companion object {
        /** Matches the service's wait for the unlock; see `WakeWordListeningService.UNLOCK_WAIT_MS`. */
        const val UNLOCK_PROMPT_MS = 30_000L
    }
}

@Composable
private fun UnlockPrompt(onUnlock: () -> Unit) {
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
                    text = "Unlock to talk to AURA",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "AURA heard you. Unlock your phone and it will start listening.",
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

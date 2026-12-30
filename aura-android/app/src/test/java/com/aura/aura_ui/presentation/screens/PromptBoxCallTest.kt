package com.aura.aura_ui.presentation.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.voice.live.AnswerResult
import com.aura.aura_ui.voice.live.CallHost
import com.aura.aura_ui.voice.live.CallTask
import com.aura.aura_ui.voice.live.FakeCallAudio
import com.aura.aura_ui.voice.live.FakeLive
import com.aura.aura_ui.voice.live.LiveCall
import com.aura.aura_ui.voice.live.LiveModel
import com.aura.aura_ui.voice.live.MicMode
import com.aura.aura_ui.voice.live.TaskAction
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The prompt box during a real call, with Google and the sound faked. Its picture goes to `app/build/pages/`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h300dp-xhdpi")
class PromptBoxCallTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val google = FakeLive()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var state by mutableStateOf(VoiceAssistantState())
    private val did = mutableListOf<String>()

    private object Nobody : CallHost {
        override fun task(): CallTask? = null
        override suspend fun start(request: String) = true
        override suspend fun change(change: String) = false
        override suspend fun control(action: TaskAction) = true
        override suspend fun answer(answer: String) = AnswerResult.NO_QUESTION
        override suspend fun abilities() = ""
        override suspend fun ask(question: String): String? = null
    }

    @After fun close() {
        scope.cancel()
        google.close()
    }

    @Test fun `the call bar takes the place of the prompt box, and gives it back for typing`() {
        val line = google.line()
        val call = LiveCall(LiveCall.Config("k", LiveModel.GEMINI_4_LIVE, "Achird", MicMode.ALWAYS_OPEN, "phone"), FakeCallAudio(), Nobody, scope, google.url)
        call.start(greet = false)
        state = VoiceAssistantState(call = call)
        // The ribbon never rests, so time is moved by hand.
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AuraUITheme(darkTheme = false) {
                Box(Modifier.fillMaxSize().background(Color(0xFFB9C6D3)), Alignment.BottomCenter) {
                    VoiceAssistantOverlay(state, VoiceAssistantCallbacks(onCallEnd = { did += "end" }, onInputActivate = { did += "type"; state = state.copy(inputActive = true) }, onInputDeactivate = { state = state.copy(inputActive = false) }))
                }
            }
        }
        waitFor { call.state.value.phase.name == "OPEN" }
        line.heard("Set an alarm for six")
        waitFor { call.state.value.byPerson }
        rule.mainClock.advanceTimeBy(1_500)
        rule.onNodeWithContentDescription("Close chat").assertDoesNotExist()
        save("call-bar")
        rule.onNodeWithContentDescription("End call").performClick()
        rule.onNodeWithText("Set an alarm for six").performClick()
        assertEquals(listOf("end", "type"), did)
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Close chat").assertExists()
        rule.onNodeWithContentDescription("End call").assertDoesNotExist()
    }

    private fun waitFor(check: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!check()) { check(System.nanoTime() < end) { "never happened" }; Thread.sleep(10) }
    }

    private fun save(name: String) {
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/pages/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

package com.aura.aura_ui.services

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.os.Looper
import com.aura.aura_ui.FakeKeystore
import com.aura.aura_ui.overlay.AuraOverlayService
import com.aura.aura_ui.voice.ListeningMode
import com.aura.aura_ui.voice.ListeningModeController
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/** The screen over the lock: when it asks for the unlock, and when a request that needed one still runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnlockPromptActivityTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val keyguard get() = shadowOf(app.getSystemService(KeyguardManager::class.java))
    private val modes get() = ListeningModeController.getInstance(app)

    @Before fun lock() {
        FakeKeystore.install()
        ShadowSettings.setCanDrawOverlays(true)
        keyguard.setKeyguardLocked(true)
        modes.transitionToPassive()
        pass(1)
        while (shadowOf(app).nextStartedService != null) Unit
    }

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun open(talk: Boolean): ActivityController<UnlockPromptActivity> =
        Robolectric.buildActivity(UnlockPromptActivity::class.java, Intent(app, UnlockPromptActivity::class.java).putExtra(UnlockPromptActivity.EXTRA_TALK, talk)).create().start().resume()

    private fun started() = shadowOf(app).nextStartedService

    /** A talk that heard something the locked phone may not do. */
    private fun waiting() = open(talk = true).also { it.get().askToUnlock("message Ravi") }

    @Test fun `a talk turns the wake word off and keeps the screen on`() {
        val screen = open(talk = true)
        assertEquals(ListeningMode.OFF, modes.currentMode.value)
        screen.pause().stop().destroy()
        assertEquals(ListeningMode.PASSIVE, modes.currentMode.value)
    }

    @Test fun `the plain prompt leaves the wake word and the overlay to the service`() {
        open(talk = false)
        assertEquals(ListeningMode.PASSIVE, modes.currentMode.value)
        keyguard.setKeyguardLocked(false)
        pass(1)
        assertNull(started())
    }

    @Test fun `after the unlock the overlay runs the words that were heard`() {
        val screen = waiting()
        pass(5)
        assertNull("still locked", started())
        keyguard.setKeyguardLocked(false)
        pass(1)
        val service = started()
        assertEquals(AuraOverlayService::class.java.name, service.component!!.className)
        assertTrue(service.extras!!.keySet().any { service.extras!!.getString(it) == "message Ravi" })
        assertTrue(screen.get().isFinishing)
        assertEquals(ListeningMode.PASSIVE, modes.currentMode.value)
    }

    @Test fun `an unlock that comes too late runs nothing`() {
        val screen = waiting()
        pass(31)
        assertTrue(screen.get().isFinishing)
        keyguard.setKeyguardLocked(false)
        pass(5)
        assertNull(started())
    }

    @Test fun `a dark screen forgets the request`() {
        val screen = waiting()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        pass(1)
        assertTrue(screen.get().isFinishing)
        screen.pause().stop().destroy()
        keyguard.setKeyguardLocked(false)
        pass(5)
        assertNull(started())
        assertEquals(ListeningMode.PASSIVE, modes.currentMode.value)
    }

    @Test fun `closing it forgets the request at once`() {
        waiting().get().finish()
        keyguard.setKeyguardLocked(false)
        pass(5)
        assertNull(started())
    }

    @Test fun `a request does not become the answer to a task that began meanwhile`() {
        waiting()
        ControlLockStore.shared.noteLocalRunStarted()
        try {
            keyguard.setKeyguardLocked(false)
            pass(1)
            val service = started()
            assertFalse(service.extras!!.keySet().any { service.extras!!.getString(it) == "message Ravi" })
        } finally {
            ControlLockStore.shared.noteLocalRunFinished()
        }
    }

    @Test fun `unlocking in the middle of a talk opens the overlay with no request`() {
        val screen = waiting()
        screen.get().askToUnlock(null)
        keyguard.setKeyguardLocked(false)
        pass(1)
        val service = started()
        assertFalse(service.extras!!.keySet().any { service.extras!!.getString(it) != null })
    }
}

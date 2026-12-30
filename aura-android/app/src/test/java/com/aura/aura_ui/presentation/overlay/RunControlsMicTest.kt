package com.aura.aura_ui.presentation.overlay

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import com.aura.aura_ui.voice.live.MicLook
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

/** The mic beside Pause: there only in a call, and it tells a hold from a tap. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RunControlsMicTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val did = mutableListOf<String>()
    private val controls = PausePillOverlay(app, { did += "press" }, { did += if (it) "cancelled" else "release" }, { did += "tap" })

    private fun buttons(): List<View> {
        val windows = Shadow.extract<ShadowWindowManagerImpl>(app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).views
        val row = windows.single() as LinearLayout
        return (0 until row.childCount).map(row::getChildAt)
    }

    private val mic get() = buttons()[1]

    private fun touch(action: Int) = mic.dispatchTouchEvent(MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, 5f, 5f, 0))

    private fun show() {
        ShadowSettings.setCanDrawOverlays(true)
        controls.render(localRunActive = true, paused = false)
    }

    @Test fun `no mic outside a call, and one when the call was there first or comes later`() {
        show()
        assertEquals(View.GONE, mic.visibility)
        controls.setMic(MicLook.OPEN)
        assertEquals(View.VISIBLE, mic.visibility)
        controls.render(localRunActive = false, paused = false)
        controls.render(localRunActive = true, paused = false)
        assertEquals(View.VISIBLE, mic.visibility)
        controls.setMic(null)
        assertEquals(View.GONE, mic.visibility)
    }

    @Test fun `down and up, a finger the system took, and a screen reader's click`() {
        controls.setMic(MicLook.HOLD_TO_TALK)
        show()
        assertEquals("off, hold to talk", mic.stateDescription)
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_CANCEL)
        mic.performClick()
        assertEquals(listOf("press", "release", "press", "cancelled", "tap"), did)
    }
}

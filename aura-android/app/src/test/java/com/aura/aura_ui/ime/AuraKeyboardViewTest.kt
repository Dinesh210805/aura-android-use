package com.aura.aura_ui.ime

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.aura.aura_ui.services.ControlLockStore
import com.aura.aura_ui.voice.live.MicLook
import com.aura.mcp.text.TextAction
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Pause, Mic and End can always be reached; everything else on the keyboard is only to watch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class AuraKeyboardViewTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val did = mutableListOf<String>()
    private val view = AuraKeyboardView(app).apply {
        measure(View.MeasureSpec.makeMeasureSpec(1233, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun all(v: View = view): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun named(name: String) = all().single { it.contentDescription == name }
    private fun texts() = all().filterIsInstance<TextView>().map { it.text.toString() }
    private fun touch(v: View, action: Int, x: Float = 5f, y: Float = 5f) = v.dispatchTouchEvent(MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, x, y, 0))

    @After fun reset() {
        ControlLockStore.shared.resume()
        KeyboardControls.onMicPress = {}
        KeyboardControls.onMicRelease = {}
        KeyboardControls.onEnd = {}
    }

    @Test fun `Pause is always there, Mic and End only in a call`() {
        assertEquals(View.VISIBLE, named("Pause").visibility)
        assertEquals(View.GONE, named("End call").visibility)
        view.showMic(MicLook.OPEN)
        assertEquals(View.VISIBLE, named("Microphone").visibility)
        assertEquals(View.VISIBLE, named("End call").visibility)
        view.showMic(null)
        assertEquals(View.GONE, named("Microphone").visibility)
    }

    @Test fun `each button does what the floating one does`() {
        KeyboardControls.onMicPress = { did += "press" }
        KeyboardControls.onMicRelease = { did += if (it) "cancelled" else "release" }
        KeyboardControls.onEnd = { did += "end" }
        view.showMic(MicLook.OPEN)
        touch(named("Microphone"), MotionEvent.ACTION_DOWN)
        touch(named("Microphone"), MotionEvent.ACTION_UP)
        named("End call").performClick()
        assertEquals(listOf("press", "release", "end"), did)
        ControlLockStore.shared.noteLocalRunStarted()
        ControlLockStore.shared.noteScreenDriven()
        named("Pause").performClick()
        assertTrue(ControlLockStore.shared.isPausedByHuman)
        ControlLockStore.shared.noteLocalRunFinished()
    }

    @Test fun `a finger on the keys does nothing and goes no further`() {
        assertTrue("the touch is taken", touch(view, MotionEvent.ACTION_DOWN, 600f, view.height - 100f))
        assertNull(view.pressedKey)
        assertFalse(ControlLockStore.shared.isPausedByHuman)
    }

    @Test fun `keys and edits light up, and the clipboard is shown`() {
        view.press("F")
        assertEquals("F", view.pressedKey)
        view.press(null)
        assertNull(view.pressedKey)
        view.showEdit(TextAction.COPY)
        assertNotNull(all().filterIsInstance<TextView>().single { it.text == "Copy" }.background)
        view.showClip("Copied: “milk”")
        assertTrue("Copied: “milk”" in texts())
    }

    /** Writes pictures of both looks to `build/keyboard/`, to look at without a phone. */
    @Test fun `it draws`() {
        listOf("notnight", "night").forEach { mode ->
            RuntimeEnvironment.setQualifiers("+$mode")
            val v = AuraKeyboardView(app)
            v.showMic(MicLook.OPEN)
            v.showClip("Copied: “Meet on Friday, bring the keys”")
            v.showEdit(TextAction.COPY)
            v.press("g")
            v.measure(View.MeasureSpec.makeMeasureSpec(1233, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            val picture = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
            assertTrue(v.height > 0)
            File("build/keyboard").apply { mkdirs() }.resolve("$mode.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

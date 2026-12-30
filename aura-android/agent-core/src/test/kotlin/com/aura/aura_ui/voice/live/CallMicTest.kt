package com.aura.aura_ui.voice.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallMicTest {
    private val open = CallMic(MicMode.ALWAYS_OPEN)
    private val between = CallMic(MicMode.BETWEEN_TASKS)
    private val push = CallMic(MicMode.PUSH_TO_TALK)

    @Test fun `a tap mutes, and another opens`() {
        assertEquals(MicLook.MUTED, open.press(0).release(50).look)
        assertTrue(open.tap().tap().isOpen)
    }

    @Test fun `always open stays open while AURA works`() = assertTrue(open.working(true).isOpen)

    @Test fun `media mutes until it ends, and a tap wins over it for that song only`() {
        val muted = open.media(true)
        assertEquals(MicLook.MUTED_FOR_MEDIA, muted.look)
        assertTrue(muted.media(false).isOpen)
        assertTrue(muted.tap().isOpen)
        assertEquals(MicLook.MUTED_FOR_MEDIA, muted.tap().media(false).media(true).look)
        assertEquals(MicLook.MUTED, muted.tap().tap().look)
    }

    @Test fun `between tasks mutes for the work, but not for a question`() {
        val working = between.working(true)
        assertEquals(MicLook.MUTED_FOR_WORK, working.look)
        assertTrue(working.question(true).isOpen)
        assertFalse(working.question(true).question(false).isOpen)
        assertTrue(working.tap().isOpen)
        assertTrue(working.working(false).isOpen)
    }

    @Test fun `what the person closed stays closed when AURA's reason ends`() =
        assertEquals(MicLook.MUTED, open.tap().media(true).media(false).look)

    @Test fun `holding talks only while held`() {
        assertEquals(MicLook.HOLD_TO_TALK, push.look)
        assertTrue(push.press(0).isOpen)
        assertFalse(push.press(0).release(900).isOpen)
    }

    @Test fun `a short press in push to talk stays open until the next one`() {
        val latched = push.press(0).release(120)
        assertTrue(latched.isOpen)
        assertFalse(latched.press(1_000).release(1_100).isOpen)
        assertTrue(push.tap().isOpen)
    }

    @Test fun `a touch the system took away is not a tap`() {
        assertFalse(push.press(0).release(50, cancelled = true).isOpen)
        assertTrue(open.press(0).release(50, cancelled = true).isOpen)
    }

    @Test fun `typing closes it, and a new mode starts fresh`() {
        assertFalse(open.typing(true).isOpen)
        assertTrue(open.typing(true).typing(false).isOpen)
        assertTrue(open.tap().mode(MicMode.BETWEEN_TASKS).isOpen)
        assertFalse(open.working(true).mode(MicMode.BETWEEN_TASKS).isOpen)
    }
}

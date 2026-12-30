package com.aura.aura_ui.services

import com.aura.aura_ui.services.ComputerNotice.Action
import com.aura.aura_ui.services.ComputerNotice.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputerNoticeTest {

    private val pc = listOf("OFFICE-PC")
    private val none = emptyList<String>()

    @Test fun `a connected computer is named and offers Disconnect and Open`() {
        val notice = ComputerNotice()
        assertEquals(Shown.Connected("Connected to OFFICE-PC"), notice.observe(pc, serverStopped = false, nowMs = 0))
        assertEquals(listOf(Action.DISCONNECT, Action.OPEN), notice.actions(runActive = false))
    }

    @Test fun `two computers name the first and count the rest`() {
        val notice = ComputerNotice()
        assertEquals(
            Shown.Connected("Connected to OFFICE-PC +1"),
            notice.observe(listOf("OFFICE-PC", "LAB"), serverStopped = false, nowMs = 0),
        )
    }

    @Test fun `a running computer task adds Stop task`() {
        assertEquals(
            listOf(Action.STOP_TASK, Action.DISCONNECT, Action.OPEN),
            ComputerNotice().actions(runActive = true),
        )
    }

    @Test fun `a short drop shows nothing and the notice stays quiet when the computer is back`() {
        val notice = ComputerNotice()
        notice.observe(pc, serverStopped = false, nowMs = 0)
        assertEquals(Shown.Normal, notice.observe(none, serverStopped = false, nowMs = 10_000))
        assertEquals(3_000L, notice.waitMs(10_000))
        assertEquals(Shown.Connected("Connected to OFFICE-PC"), notice.observe(pc, serverStopped = false, nowMs = 12_000))
        assertNull(notice.waitMs(12_000))
        assertEquals(Shown.Connected("Connected to OFFICE-PC"), notice.observe(pc, serverStopped = false, nowMs = 60_000))
    }

    @Test fun `a real drop says Disconnected once, after the grace`() {
        val notice = ComputerNotice()
        notice.observe(pc, serverStopped = false, nowMs = 0)
        assertEquals(Shown.Normal, notice.observe(none, serverStopped = false, nowMs = 10_000))
        assertEquals(Shown.Normal, notice.observe(none, serverStopped = false, nowMs = 12_999))
        assertEquals(
            Shown.Gone("Disconnected from OFFICE-PC", offerStart = false),
            notice.observe(none, serverStopped = false, nowMs = 13_000),
        )
        assertNull(notice.waitMs(13_000))
        assertEquals(Shown.Normal, notice.observe(none, serverStopped = false, nowMs = 20_000))
    }

    @Test fun `a user disconnect that stops the server offers Start server`() {
        val notice = ComputerNotice()
        notice.observe(pc, serverStopped = false, nowMs = 0)
        notice.observe(none, serverStopped = true, nowMs = 10_000)
        val gone = notice.observe(none, serverStopped = true, nowMs = 13_000) as Shown.Gone
        assertTrue(gone.offerStart)
    }

    @Test fun `a link that closes at once, as a pairing check does, is never announced`() {
        val notice = ComputerNotice()
        notice.observe(pc, serverStopped = false, nowMs = 0)
        assertEquals(Shown.Normal, notice.observe(none, serverStopped = false, nowMs = 500))
        assertNull(notice.waitMs(500))
        assertEquals(Shown.Normal, notice.observe(none, serverStopped = false, nowMs = 10_000))
    }

    @Test fun `a running task that ends goes back to the plain connected line`() {
        val notice = ComputerNotice()
        notice.observe(pc, serverStopped = false, nowMs = 0)
        assertEquals(Shown.Connected("Connected to OFFICE-PC"), notice.observe(pc, serverStopped = false, nowMs = 1_000))
        assertEquals(listOf(Action.DISCONNECT, Action.OPEN), notice.actions(runActive = false))
    }

    @Test fun `no false Disconnected message at start, with no computer ever seen`() {
        val notice = ComputerNotice()
        assertEquals(Shown.Normal, notice.observe(none, serverStopped = true, nowMs = 0))
        assertNull(notice.waitMs(0))
        assertEquals(Shown.Normal, notice.observe(none, serverStopped = true, nowMs = 10_000))
        assertNull(notice.stopping())
    }

    @Test fun `stopping the service announces a linked computer at once`() {
        val notice = ComputerNotice()
        notice.observe(pc, serverStopped = false, nowMs = 0)
        assertEquals(Shown.Gone("Disconnected from OFFICE-PC", offerStart = true), notice.stopping())
        assertNull(notice.stopping())
    }

    @Test fun `a long or odd host name is cut and stripped to plain text`() {
        assertEquals("a computer", ComputerNotice.label("  \u202E\n\t "))
        assertEquals("A B", ComputerNotice.label("A\u0000\u200B\n  B"))
        val long = ComputerNotice.label("X".repeat(100))
        assertTrue(long.length <= ComputerNotice.MAX_LABEL)
        assertTrue(long.endsWith("…"))
        assertEquals("😀".repeat(31) + "…", ComputerNotice.label("😀".repeat(40)))
    }

    @Test fun `the host name falls back to the agent label, then to a fixed word`() {
        assertEquals("OFFICE-PC", ComputerNotice.nameOf(host = "OFFICE-PC", agentLabel = "Chrome"))
        assertEquals("Chrome", ComputerNotice.nameOf(host = "  ", agentLabel = "Chrome"))
        assertEquals("a computer", ComputerNotice.nameOf(host = null, agentLabel = ""))
    }
}

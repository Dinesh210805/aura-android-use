package com.aura.aura_ui.voice.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LiveProblemTest {
    @Test fun `each way a link closes is told apart`() {
        assertEquals(LiveProblem.IDLE, LiveProblem.of(1008, "Session closed due to client inactivity.", null))
        assertEquals(LiveProblem.QUOTA, LiveProblem.of(1011, "You exceeded your current quota, please check your plan", null))
        assertEquals(LiveProblem.QUOTA, LiveProblem.of(null, null, 429))
        assertEquals(LiveProblem.KEY, LiveProblem.of(1007, "API key not valid. Please pass a valid API key.", null))
        assertEquals(LiveProblem.KEY, LiveProblem.of(null, null, 403))
        assertEquals(LiveProblem.REFUSED, LiveProblem.of(1007, "Request contains an invalid argument.", null))
        assertEquals(LiveProblem.LOST, LiveProblem.of(null, null, null))
        assertEquals(LiveProblem.LOST, LiveProblem.of(1011, "Internal error encountered.", null))
    }

    @Test fun `what ends a call says what to do`() =
        listOf(LiveProblem.QUOTA, LiveProblem.KEY, LiveProblem.REFUSED, LiveProblem.LOST).forEach { assertNotNull(it.message) }
}

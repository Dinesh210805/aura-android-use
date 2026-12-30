package com.aura.aura_ui.agentcore

import com.aura.mcp.tools.SystemIntentPlanner
import org.junit.Assert.assertEquals
import org.junit.Test

class SilentIntentsTest {
    @Test
    fun `the agent and the phone server agree on which actions show nothing`() {
        assertEquals(SystemIntentPlanner.SILENT_ACTIONS, PhoneTools.SILENT_INTENTS)
    }
}

package com.aura.aura_ui.agentcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostPromptTest {
    private fun prompt(host: Host) = SystemPrompt.build(null, "", host = host)

    @Test
    fun `without a phone the routes name no phone tool`() {
        val computer = prompt(Host.COMPUTER)
        listOf("system_intent", "launch_app", "open_deeplink", "resolve_contact", "find_files", "lives on the user's Android phone")
            .forEach { assertFalse(it, it in computer) }
        assertTrue("connected through the AURA bridge" in computer)
    }

    @Test
    fun `with a phone the routes are the phone's`() {
        val routes = { host: Host -> prompt(host).substringAfter("<routes>").substringBefore("</routes>") }
        assertEquals(routes(Host.PHONE), routes(Host.COMPUTER_WITH_PHONE))
        assertTrue("you cannot control the computer" in prompt(Host.COMPUTER_WITH_PHONE))
    }

    @Test
    fun `everything but the opening and the routes is shared`() {
        fun shared(host: Host) = prompt(host).replace(host.opening, "").let { it.substringBefore("<routes>") + it.substringAfter("</routes>") }
        assertEquals(shared(Host.PHONE), shared(Host.COMPUTER))
    }
}

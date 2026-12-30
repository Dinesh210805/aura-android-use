package com.aura.mcp.tools

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ContactToolsTest {
    @Test
    fun `a number is told from a name`() {
        listOf("9876543210", "+91 98765 43210", "(415) 555-2671", "98765-43210").forEach { assertTrue(looksLikeNumber(it), it) }
        listOf("Mom", "Agent 007", "Ravi 2", "", "+-()").forEach { assertFalse(looksLikeNumber(it), it) }
    }
}

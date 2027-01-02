package com.aura.aura_ui.agent.llm

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgumentsTest {
    private fun reply(args: String) =
        """{"id":"1","choices":[{"index":0,"message":{"role":"assistant","tool_calls":[{"id":"c1","type":"function","function":{"name":"tap","arguments":${JsonPrimitive(args)}}}]}}]}"""

    @Test
    fun `good arguments are left alone, to the letter`() {
        for (args in listOf("{}", """{"som_id": 1}""", """ {"a":{"b":[1]}} """)) assertEquals(args, ToolArguments.readable(args))
        assertNull(ToolArguments.repaired(reply("""{"som_id": 1}""")))
    }

    @Test
    fun `bad arguments are marked, and never look like a call without arguments`() {
        for (args in listOf("{not json", "[]", "5", "null", """{"a":1}{"a":1}""")) assertTrue(args, ToolArguments.UNREADABLE in ToolArguments.readable(args))
        assertTrue(ToolArguments.UNREADABLE in ToolArguments.repaired(reply("{not json"))!!)
        assertEquals("{}", ToolArguments.readable(""))
    }

    @Test
    fun `a reply of another shape passes`() {
        for (body in listOf("", "<html>", "[]", """{"tool_calls":5}""", """{"choices":"tool_calls"}""", """{"choices":[{"message":{"tool_calls":[7,{"function":3}]}}]}""")) {
            assertNull(body, ToolArguments.repaired(body))
        }
    }
}

package com.aura.aura_ui.mcp.bridge.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageScriptTest {
    @Test
    fun `only an action that needs a value puts it in the page's script`() {
        fun script(action: String) = PageScript.act("#a", action, "14 Lake View Road")
        listOf("type", "select").forEach { assertTrue(it, "14 Lake View Road" in script(it)) }
        listOf("click", "submit").forEach { assertFalse(it, "14 Lake View Road" in script(it)) }
    }
}

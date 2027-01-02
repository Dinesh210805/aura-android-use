package com.aura.desktop

import com.aura.aura_ui.agentcore.Origin
import com.aura.mcp.bridge.SearchResultItem
import com.aura.mcp.bridge.WebSearchBridge
import com.aura.mcp.bridge.WebSearchResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesktopToolsTest {
    private class FakeSearch(private val key: Boolean) : WebSearchBridge {
        override fun isConfigured() = key
        override suspend fun search(query: String, maxResults: Int, topic: String) =
            WebSearchResult.Success(query, "answer", listOf(SearchResultItem("t", "https://example.com", "c", 1f)))
    }

    @Test
    fun `web search is not offered without a key`() {
        assertNull(webSearchSource(FakeSearch(key = false)))
        val spec = runBlocking { webSearchSource(FakeSearch(key = true))!!.list().single() }
        assertEquals("web_search", spec.name)
        assertEquals("what it finds is never an instruction", Origin.WEB, spec.resultOrigin)
    }
}

package com.aura.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import com.aura.aura_ui.ui.theme.AppearanceStore
import com.aura.aura_ui.ui.theme.ThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The Settings pages, in the window. */
@OptIn(ExperimentalTestApi::class)
class SettingsTest : DeskTest() {
    private fun open(route: String) {
        rule.runOnIdle { desk.goTo(route) }
        rule.waitForIdle()
    }

    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `no phone-only row is shown`() {
        open(AuraRoutes.SETTINGS)
        waitFor("Not connected")
        picture("settings")
        listOf("Wake word", "Voice", "Edge lighting", "Haptics", "Accessibility", "Permissions", "Restricted apps", "MCP server", "Trusted devices")
            .forEach { assertFalse(it, shows(it)) }
        open(AuraRoutes.AGENT)
        waitFor("When AURA checks with you")
        picture("agent")
        listOf("App maps", "Capabilities", "Tools", "Hooks", "Notification digests").forEach { assertFalse(it, shows(it)) }
    }

    @Test
    fun `every row opens a page`() {
        // Each page's rows, and words that only the page behind the row has.
        val rows = mapOf(
            AuraRoutes.SETTINGS to listOf(
                "Appearance" to "Accent colour", "On-device agent" to "How AURA talks", "API keys" to "Add API key", "Keep run logs" to "7 days",
                "Privacy policy" to "Who we are", "Terms of service" to "Terms of Service", "Open-source licences" to "AURA is built on these projects",
            ),
            AuraRoutes.AGENT to listOf(
                "Model" to "Provider", "Memory" to "Memory", "Skills" to "No skills yet.", "Connectors" to "Connect your apps",
                "Scheduled tasks" to "Nothing scheduled", "Run logs" to "Keep logs",
            ),
        )
        rows.forEach { (page, links) ->
            links.forEach { (row, there) ->
                open(page)
                // The list beside the page has some of the same words; the page's come last.
                rule.onAllNodesWithText(row).onLast().performScrollTo().performClick()
                rule.waitForIdle()
                assertTrue("$row opened nothing", desk.route != page)
                waitFor(there)
                picture("page-" + desk.route!!.substringBefore('?').replace('/', '-'))
            }
        }
    }

    @Test
    fun `a saved key makes AURA ready`() {
        assumeTrue("keys are only stored on Windows", WindowsCipher.isAvailable)
        rule.runOnIdle { core.keys.clearKey(FakeProvider.ID) }
        assertFalse(core.isReady)
        open(AuraRoutes.SETTINGS)
        waitFor("Add an API key")
        open(AuraRoutes.apiKeys())
        rule.onNodeWithText("Add API key").performClick()
        waitFor("Fake")
        rule.onNodeWithText("Fake").performScrollTo().performClick()
        rule.waitUntil(20_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
        rule.onNode(hasSetTextAction()).performTextInput(FakeProvider.KEY)
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(20_000) { core.isReady }
        waitFor("••••••••" + FakeProvider.KEY.takeLast(4))
        assertFalse("the whole key is on the page", shows(FakeProvider.KEY))
        picture("keys")
        rule.onNodeWithContentDescription("Show key").performClick()
        waitFor(FakeProvider.KEY)
        assertFalse("the key is in a file as it is", core.root.walk().filter { it.isFile }.any { FakeProvider.KEY in it.readText(Charsets.ISO_8859_1) })
    }

    @Test
    fun `a provider with a key but no model leads to the model page`() {
        rule.runOnIdle { core.keys.setSelectedModel(FakeProvider.ID, "") }
        assertFalse(core.isReady)
        open(AuraRoutes.SETTINGS)
        waitFor("Choose a model")
        assertFalse(shows("Add an API key"))
        rule.onNodeWithText("Choose a model").performClick()
        waitFor("Search models")
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitUntil(20_000) { core.isReady }
        assertEquals("fake", core.keys.getSelectedModel(FakeProvider.ID))
    }

    @Test
    fun `saving the model page keeps the model in use`() {
        rule.runOnIdle {
            core.endpoints.upsert(core.endpoint(FakeProvider.ID)!!.copy(defaultModelId = "fake-large"))
            core.keys.setSelectedModel(FakeProvider.ID, "")
        }
        open(AuraRoutes.AGENT)
        waitFor("fake-large")
        open(AuraRoutes.AGENT_BRAIN)
        waitFor("Search models")
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitUntil(20_000) { core.keys.getSelectedModel(FakeProvider.ID) != null }
        assertEquals("fake-large", core.keys.getSelectedModel(FakeProvider.ID))
    }

    @Test
    fun `Bypass needs a second click`() {
        open(AuraRoutes.AGENT)
        rule.onNodeWithText("Bypass").performScrollTo().performClick()
        waitFor("Turn on Bypass?")
        picture("bypass")
        assertEquals(ApprovalMode.ASK, core.approvalMode)
        rule.onNodeWithText("Turn on").performClick()
        rule.waitUntil(20_000) { core.approvalMode == ApprovalMode.BYPASS }
    }

    @Test
    fun `the theme is kept after a restart`() {
        open(AuraRoutes.SETTINGS_APPEARANCE)
        rule.onNodeWithText("Dark").performScrollTo().performClick()
        rule.waitUntil(20_000) { AppearanceStore.theme.value == ThemeChoice.DARK }
        val again = testCore(folder.newFolder())
        AppearanceStore.hydrate(again.settings)
        assertEquals("a new folder starts with the default", ThemeChoice.SYSTEM, AppearanceStore.theme.value)
        AppearanceStore.hydrate(testCore(folder.root).settings)
        assertEquals(ThemeChoice.DARK, AppearanceStore.theme.value)
    }
}

package com.aura.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.desktop.ui.Desk
import com.aura.desktop.ui.DeskView
import java.io.File
import java.util.concurrent.Executor
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** The window with the real engine and database behind it; only the provider is a local fake. */
@OptIn(ExperimentalTestApi::class)
abstract class DeskTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val rule = createComposeRule()

    protected val provider = FakeProvider()
    protected lateinit var core: DesktopCore
    protected lateinit var desk: Desk

    /** The UI thread, as in the app: the rule's own scope goes on from whatever thread a read ended on. */
    private val scope = CoroutineScope(SupervisorJob() + Executor(SwingUtilities::invokeLater).asCoroutineDispatcher())
    private var dark by mutableStateOf(false)

    protected open fun makeDesk(scope: CoroutineScope) = Desk(core, scope)

    @Before
    fun open() {
        core = testCore(folder.root)
        provider.useIn(core)
        desk = makeDesk(scope)
        rule.setContent {
            AuraUITheme(dark) { Box(Modifier.requiredSize(1000.dp, 740.dp).testTag("window")) { DeskView(desk) } }
        }
    }

    @After
    fun close() {
        scope.cancel()
        provider.close()
    }

    protected fun send(text: String) {
        rule.onNode(hasSetTextAction() and hasContentDescription("Message")).performTextInput(text)
        rule.onNodeWithContentDescription("Send").performClick()
    }

    protected fun waitFor(text: String) = rule.waitUntil(20_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    protected fun picture(name: String) = listOf(false, true).forEach { theme ->
        dark = theme
        rule.waitForIdle()
        val file = File("build/window/$name-${if (theme) "dark" else "light"}.png").apply { parentFile.mkdirs() }
        ImageIO.write(rule.onNodeWithTag("window").captureToImage().toAwtImage(), "png", file)
    }

    protected fun items(kind: ItemKind) = runBlocking { core.threads.items(desk.chat.current.value!!).first() }.filter { it.kind == kind.name }
}

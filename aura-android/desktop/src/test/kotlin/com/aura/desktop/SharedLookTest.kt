package com.aura.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.presentation.components.AuraMark
import com.aura.aura_ui.presentation.components.AuraPage
import com.aura.aura_ui.presentation.components.AuraRow
import com.aura.aura_ui.presentation.components.AuraSection
import com.aura.aura_ui.presentation.components.AuraToggleRow
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.ui.theme.StyleChoice
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The phone's building blocks, from `shared-ui/`, drawn on the PC. */
class SharedLookTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `a section with rows and a switch is drawn, light and dark`() {
        var dark by mutableStateOf(false)
        var style by mutableStateOf(StyleChoice.CLASSIC)
        var on by mutableStateOf(false)
        rule.setContent {
            AuraUITheme(dark, style) {
                Box(Modifier.requiredSize(500.dp, 420.dp).testTag("page")) {
                    AuraPage("Memory", subtitle = "What AURA knows", onBack = {}, actions = { AuraMark() }) {
                        AuraSection(title = "Knowledge", footer = "Used in later chats.") {
                            AuraRow("Memory", icon = Icons.Outlined.Memory, value = "3", onClick = {})
                            AuraToggleRow("Learn from tasks", on, { on = it })
                        }
                    }
                }
            }
        }
        rule.onNodeWithText("Learn from tasks").performClick()
        rule.runOnIdle { assertTrue(on) }
        fun corner(name: String): Float {
            val image = rule.onNodeWithTag("page").captureToImage()
            ImageIO.write(image.toAwtImage(), "png", File("build/window/$name.png").apply { parentFile.mkdirs() })
            return image.toPixelMap()[2, image.height - 3].let { (it.red + it.green + it.blue) / 3 }
        }
        assertTrue(corner("look-light") > 0.9f)
        dark = true
        assertTrue(corner("look-dark") < 0.1f)
        style = StyleChoice.SKY
        corner("look-sky")
    }
}

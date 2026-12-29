package com.aura.desktop.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The phone's Classic look, for the window.
 * - Change together: `ui/theme/AuraTheme.kt` in `:app`, whose colour and type values these are. That
 *   file needs Android and cannot be shared.
 */
class AuraColors(
    val isDark: Boolean,
    val canvas: Color,
    /** Cards, menus and the composer. */
    val surface: Color,
    /** Fills inside a card, the user's own messages, and controls that are off. */
    val well: Color,
    val hairline: Color,
    val label: Color,
    val secondary: Color,
    /** Values and hints. Never for a sentence the user must read. */
    val tertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val danger: Color,
    val warning: Color,
)

private val Light = AuraColors(
    isDark = false,
    canvas = Color(0xFFF9F9F9),
    surface = Color.White,
    well = Color(0xFFF0F0F0),
    hairline = Color(0xFFE3E3E3),
    label = Color(0xFF0D0D0D),
    secondary = Color(0xFF5D5D5D),
    tertiary = Color(0xFF8F8F8F),
    accent = Color(0xFF0D1117),
    onAccent = Color.White,
    danger = Color(0xFFDC2626),
    warning = Color(0xFFD97706),
)

private val Dark = AuraColors(
    isDark = true,
    canvas = Color.Black,
    surface = Color(0xFF1C1C1C),
    well = Color(0xFF2A2A2A),
    hairline = Color(0xFF333333),
    label = Color.White,
    secondary = Color(0xFFC2C2C2),
    tertiary = Color(0xFF8E8E8E),
    accent = Color.White,
    onAccent = Color.Black,
    danger = Color(0xFFFF6961),
    warning = Color(0xFFFFB340),
)

val LocalAura = staticCompositionLocalOf { Light }

/** Instrument Sans is one variable file; each weight picks its axis value. */
private val Sans = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map {
        Font("font/instrument_sans.ttf", weight = it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)
private val Serif = FontFamily(Font("font/instrument_serif.ttf"))

object AuraType {
    val hero = TextStyle(fontFamily = Serif, fontSize = 40.sp, lineHeight = 44.sp, letterSpacing = (-0.4).sp)
    val largeTitle = TextStyle(fontFamily = Serif, fontSize = 38.sp, lineHeight = 42.sp, letterSpacing = (-0.3).sp)
    val headline = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = (-0.1).sp)
    val body = TextStyle(fontFamily = Sans, fontSize = 16.sp, lineHeight = 24.sp)
    val callout = TextStyle(fontFamily = Sans, fontSize = 15.sp, lineHeight = 21.sp)
    val footnote = TextStyle(fontFamily = Sans, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.05.sp)
    val caption = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.1.sp)
    val code = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
}

object AuraShape {
    val Card = RoundedCornerShape(26.dp)
    val Inner = RoundedCornerShape(14.dp)
    val Bubble = RoundedCornerShape(22.dp)
    val Composer = RoundedCornerShape(28.dp)
    val Pill = RoundedCornerShape(percent = 50)
}

@Composable
fun AuraTheme(dark: Boolean, content: @Composable () -> Unit) {
    val aura = if (dark) Dark else Light
    val base = if (dark) darkColorScheme() else lightColorScheme()
    // Material draws the menus, the switches and the ripples.
    val scheme = base.copy(primary = aura.accent, onPrimary = aura.onAccent, surface = aura.surface, onSurface = aura.label, surfaceContainer = aura.surface)
    MaterialTheme(scheme) {
        CompositionLocalProvider(
            LocalAura provides aura,
            LocalContentColor provides aura.label,
            LocalTextSelectionColors provides TextSelectionColors(aura.label, aura.label.copy(alpha = 0.18f)),
            content = content,
        )
    }
}

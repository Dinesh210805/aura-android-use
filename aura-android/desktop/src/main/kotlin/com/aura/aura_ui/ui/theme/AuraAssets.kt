package com.aura.aura_ui.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import org.jetbrains.skia.Image

// What the shared look needs from the PC. The fonts and the mark are the phone's own files, copied in by
// `processResources`.
// Change together: `AuraAssets.kt` in :app declares the same names.

/** Instrument Sans: every piece of UI text. One variable file; each weight picks its axis value. */
val AuraBodyFamily = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold).map {
        Font("font/instrument_sans.ttf", weight = it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight.coerceIn(400, 700))))
    },
)

/** Instrument Serif: the greeting and page titles. One weight only. */
val AuraSerifFamily = FontFamily(Font("font/instrument_serif.ttf"))

private val mark by lazy { Image.makeFromEncoded(AuraColors::class.java.getResourceAsStream("/aura_mark.png")!!.readBytes()).toComposeImageBitmap() }

/** The AURA mark, to be tinted. */
@Composable
fun auraMarkPainter(): Painter = BitmapPainter(mark)

/** Whether Windows shows animations in its windows. */
fun animationsOn(): Boolean = java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("win.animations.on") != false

/** A window has no status bar to colour. */
@Composable
fun SystemBars(colors: AuraColors, dark: Boolean) = Unit

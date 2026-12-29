package com.aura.aura_ui.ui.theme

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.core.view.WindowCompat
import com.aura.aura_ui.R

// What the shared look needs from the phone: its fonts, the mark, and the system bars.
// Change together: `AuraAssets.kt` in :desktop declares the same names.

// Fonts ship in res/font (SIL Open Font License), so text never waits on a download or falls
// back to the system face. Instrument Sans is variable (weight 400-700); each weight picks its
// axis value, clamped to what the file has.
@OptIn(ExperimentalTextApi::class)
private fun sans(weight: FontWeight) = Font(
    R.font.instrument_sans,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight.coerceIn(400, 700))),
)

/** Instrument Sans: every piece of UI text. */
val AuraBodyFamily = FontFamily(
    sans(FontWeight.Normal),
    sans(FontWeight.Medium),
    sans(FontWeight.SemiBold),
    sans(FontWeight.Bold),
    sans(FontWeight.ExtraBold),
)

/** Instrument Serif: the greeting and page titles, the app's editorial voice. One weight only. */
val AuraSerifFamily = FontFamily(Font(R.font.instrument_serif, FontWeight.Normal))

/** The AURA mark, to be tinted. */
@Composable
fun auraMarkPainter(): Painter = painterResource(R.drawable.aura_mark)

/** False when the user turned animations off in the phone's settings. */
fun animationsOn(): Boolean = android.animation.ValueAnimator.areAnimatorsEnabled()

/** Colours the hosting Activity's status and navigation bar icons. The overlay has no Activity window. */
@Composable
fun SystemBars(colors: AuraColors, dark: Boolean) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        val activity = view.context as? Activity
        if (activity != null) {
            SideEffect {
                runCatching {
                    val controller = WindowCompat.getInsetsController(activity.window, view)
                    // On the sky, the status bar sits on the sky's top and the nav bar on its pale
                    // bottom, so their icons follow the sky rather than the mode.
                    controller.isAppearanceLightStatusBars = colors.sky?.darkText ?: !dark
                    controller.isAppearanceLightNavigationBars = colors.sky != null || !dark
                }
            }
        }
    }
}

/**
 * Whether the overlay is dark: the user's Light, Dark or System choice. Readable outside Compose,
 * for the overlay windows a service builds from plain views.
 */
fun overlayIsDark(context: Context): Boolean = when (AppearanceStore.theme.value) {
    ThemeChoice.LIGHT -> false
    ThemeChoice.DARK -> true
    ThemeChoice.SYSTEM -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

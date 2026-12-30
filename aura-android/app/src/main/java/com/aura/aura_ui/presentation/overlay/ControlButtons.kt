package com.aura.aura_ui.presentation.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.aura.aura_ui.R
import com.aura.aura_ui.presentation.components.micState
import com.aura.aura_ui.voice.live.MicLook

/** The round Pause, Mic, Cancel and End buttons, shared by the floating run controls and AURA's keyboard. */
internal object ControlButtons {
    val INK: Int = Color.parseColor("#E6101010")

    /** Mono's blood red, for what ends something: a run or a call. */
    val BLOOD: Int = Color.parseColor("#E6A31621")

    fun round(context: Context, icon: Int, label: String, fill: Int, sizeDp: Int, onClick: () -> Unit): ImageView {
        fun dp(value: Number) = (value.toFloat() * context.resources.displayMetrics.density).toInt()
        return ImageView(context).apply {
            setImageResource(icon)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = label
            (sizeDp * GLYPH_INSET).let { setPadding(dp(it), dp(it), dp(it), dp(it)) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { marginStart = dp(GAP_DP); marginEnd = dp(GAP_DP) }
            setOnClickListener { onClick() }
        }
    }

    // The mic's touches are not clicks: a hold matters too. A screen reader still clicks it.
    @SuppressLint("ClickableViewAccessibility")
    fun mic(context: Context, sizeDp: Int, onPress: () -> Unit, onRelease: (cancelled: Boolean) -> Unit, onTap: () -> Unit): ImageView =
        round(context, R.drawable.ic_mic, "Microphone", INK, sizeDp, onTap).apply {
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onPress() }
                    MotionEvent.ACTION_UP -> onRelease(false)
                    MotionEvent.ACTION_CANCEL -> onRelease(true)
                }
                true
            }
        }

    /** Draws a [mic] button in the state [look]. */
    fun showMic(button: ImageView, look: MicLook) {
        val density = button.resources.displayMetrics.density
        val open = look == MicLook.OPEN
        button.setImageResource(if (open || look == MicLook.HOLD_TO_TALK) R.drawable.ic_mic else R.drawable.ic_mic_off)
        button.imageAlpha = if (open) 255 else 150
        (button.background as GradientDrawable).setStroke(((if (open) 2 else 1) * density).toInt(), Color.parseColor(if (open) "#F2FFFFFF" else "#33FFFFFF"))
        val (says, does) = micState(look)
        ViewCompat.setStateDescription(button, says)
        ViewCompat.replaceAccessibilityAction(button, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK, does, null)
    }

    private const val GLYPH_INSET = 0.28f
    private const val GAP_DP = 8
}

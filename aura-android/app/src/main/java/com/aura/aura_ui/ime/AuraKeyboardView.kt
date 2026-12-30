package com.aura.aura_ui.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.aura.aura_ui.R
import com.aura.aura_ui.presentation.overlay.ControlButtons
import com.aura.aura_ui.services.ControlLockStore
import com.aura.aura_ui.ui.theme.AuraColors
import com.aura.aura_ui.ui.theme.overlayColors
import com.aura.aura_ui.ui.theme.overlayIsDark
import com.aura.aura_ui.voice.live.MicLook
import com.aura.mcp.text.TextAction

/**
 * AURA's keyboard as the person sees it: Pause, Mic and End, the clipboard, the edits, and the keys.
 *
 * - Contract: it shows what AURA does and types nothing. Only the round buttons answer a finger; [onTouchEvent]
 *   swallows the rest, so a stray touch reaches neither the app behind nor the run.
 * - Plain views, not Compose: a keyboard window has no lifecycle owner for a `ComposeView`.
 */
internal class AuraKeyboardView(context: Context) : LinearLayout(context) {

    private val aura = overlayColors(overlayIsDark(context))
    private val mic: ImageView
    private val end: ImageView
    private val clip = text(13f, aura.secondary.toArgb())
    private val edits: Map<String, TextView>
    private val keys = KeysView(context, aura)

    init {
        orientation = VERTICAL
        // White keys need a darker page than the app has.
        setBackgroundColor((if (aura.isDark) aura.canvas else aura.hairline).toArgb())
        // One picture to a screen reader, except the buttons: thirty keys that do nothing are noise.
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO

        val pause = ControlButtons.round(context, R.drawable.ic_pause, "Pause", ControlButtons.INK, BUTTON_DP) { ControlLockStore.shared.pause() }
        mic = ControlButtons.mic(context, BUTTON_DP, { KeyboardControls.onMicPress() }, { KeyboardControls.onMicRelease(it) }, { KeyboardControls.onMicTap() })
        end = ControlButtons.round(context, R.drawable.ic_call_end, "End call", ControlButtons.BLOOD, BUTTON_DP) { KeyboardControls.onEnd() }
        addView(row(pause, View(context).apply { layoutParams = LayoutParams(0, 1, 1f) }, mic, end).apply { setPadding(dp(4), dp(8), dp(4), dp(4)) })

        clip.setPadding(dp(14), dp(4), dp(14), dp(4))
        addView(clip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        edits = EDITS.associateWith { name ->
            text(13f, aura.secondary.toArgb()).apply {
                text = name
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, dp(32), 1f)
            }
        }
        addView(row(*edits.values.toTypedArray()))
        addView(keys, LayoutParams(LayoutParams.MATCH_PARENT, dp(KEYS_DP)))

        // Android 15 draws the keyboard behind the navigation bar.
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            view.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()).bottom)
            insets
        }
        showMic(null)
        showClip(null)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean = true

    /** Mic and End, for the call with this mic; null outside a call. */
    fun showMic(look: MicLook?) {
        val visible = if (look == null) View.GONE else View.VISIBLE
        mic.visibility = visible
        end.visibility = visible
        look?.let { ControlButtons.showMic(mic, it) }
    }

    /** The clipboard line; null when there is nothing AURA may read. */
    fun showClip(line: String?) {
        clip.text = line ?: "Nothing copied"
    }

    /** Lights the edit AURA is making; null puts all out. */
    fun showEdit(action: TextAction?) {
        val lit = when (action) {
            TextAction.SELECT -> "Select"
            TextAction.COPY -> "Copy"
            TextAction.CUT -> "Cut"
            TextAction.PASTE -> "Paste"
            TextAction.UNDO -> "Undo"
            else -> null
        }
        edits.forEach { (name, view) ->
            val on = name == lit
            view.setTextColor((if (on) aura.onAccent else aura.secondary).toArgb())
            view.background = if (on) android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(aura.accent.toArgb()) } else null
        }
    }

    /** Lights the key that makes [piece]; empty is the delete key, null lets go. */
    fun press(piece: String?) = keys.press(piece)

    internal val pressedKey: String? get() = keys.pressed

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun text(sizeSp: Float, colour: Int) = TextView(context).apply {
        textSize = sizeSp
        setTextColor(colour)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun row(vararg views: View) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach(::addView)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    private companion object {
        const val BUTTON_DP = 48
        const val KEYS_DP = 192
        val EDITS = listOf("Select", "Copy", "Cut", "Paste", "Undo")
    }
}

/** The key rows, drawn in one view so a press repaints without laying out. */
private class KeysView(context: Context, private val aura: AuraColors) : View(context) {
    var pressed: String? = null
        private set
    private var layer = KeyLayer.LETTERS
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val box = RectF()

    fun press(piece: String?) {
        val key = piece?.let { KeyMap.keyFor(it, layer) }
        key?.let { layer = it.first }
        pressed = key?.second
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val rows = KeyMap.rows(layer)
        val height = height.toFloat() / rows.size
        val unit = width / 10f
        rows.forEachIndexed { r, row ->
            val weights = row.map { weight(it, row) }
            var x = (width - weights.sum() * unit) / 2
            row.forEachIndexed { i, label ->
                val wide = weights[i] * unit
                draw(canvas, label, x, r * height, wide, height)
                x += wide
            }
        }
    }

    /** Key widths in tenths of the row. The keys that are not letters share what the letters leave. */
    private fun weight(label: String, row: List<String>): Float = when {
        KeyMap.SPACE in row -> when (label) { KeyMap.SPACE -> 5f; ",", "." -> 1f; else -> 1.5f }
        KeyMap.DELETE in row && (label == KeyMap.DELETE || label == row.first()) -> (10f - (row.size - 2)) / 2
        else -> 1f
    }

    private fun draw(canvas: Canvas, label: String, x: Float, y: Float, wide: Float, high: Float) {
        val lit = label == pressed
        val gap = 2.5f * density
        // A lit key grows, the way a pressed key pops up under a finger.
        val grow = if (lit) 3f * density else 0f
        box.set(x + gap - grow, y + gap - grow, x + wide - gap + grow, y + high - gap + grow)
        fill.color = (if (lit) aura.accent else if (label.length > 1 && label != KeyMap.SPACE) aura.well else aura.surface).toArgb()
        canvas.drawRoundRect(box, 7 * density, 7 * density, fill)
        ink.color = (if (lit) aura.onAccent else aura.label).toArgb()
        ink.textSize = (if (label.length > 1) 14f else 20f) * resources.displayMetrics.scaledDensity
        canvas.drawText(label, box.centerX(), box.centerY() - (ink.ascent() + ink.descent()) / 2, ink)
    }
}

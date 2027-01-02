package com.aura.aura_ui.agentcore

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.aura_ui.ui.theme.LocalAura

/** Draws [frame] at the full width given, with the phone's aspect ratio. */
@Composable
fun ScreenPictureView(frame: ScreenPicture.Frame, modifier: Modifier = Modifier) {
    val aura = LocalAura.current
    val measurer = rememberTextMeasurer()
    val label = remember(aura) { TextStyle(fontSize = LABEL_SIZE, color = aura.label) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val scale = constraints.maxWidth.toFloat() / frame.width
        val heightDp = with(androidx.compose.ui.platform.LocalDensity.current) { (frame.height * scale).toDp() }
        Canvas(Modifier.fillMaxWidth().height(heightDp)) {
            drawRect(aura.well)
            val stroke = Stroke(width = 1.dp.toPx())
            frame.boxes.forEach { b ->
                val topLeft = Offset(b.x1 * scale, b.y1 * scale)
                val size = Size((b.x2 - b.x1) * scale, (b.y2 - b.y1) * scale)
                val colour = if (b.tappable) aura.accent else aura.tertiary
                if (b.tappable) drawRect(colour.copy(alpha = 0.08f), topLeft, size)
                drawRect(colour.copy(alpha = 0.7f), topLeft, size, style = stroke)
                val pad = 2.dp.toPx()
                if (b.label.isNotBlank() && size.width > 4 * pad && size.height > LABEL_MIN_HEIGHT.toPx()) {
                    clipRect(topLeft.x, topLeft.y, topLeft.x + size.width, topLeft.y + size.height) {
                        val layout = measurer.measure(
                            b.label,
                            label,
                            overflow = TextOverflow.Ellipsis,
                            maxLines = 2,
                            constraints = Constraints(maxWidth = (size.width - 2 * pad).toInt().coerceAtLeast(1)),
                        )
                        drawText(layout, topLeft = topLeft + Offset(pad, pad))
                    }
                }
            }
        }
    }
}

private val LABEL_SIZE = 8.sp

/** A box shorter than this gets no label; its outline still shows. */
private val LABEL_MIN_HEIGHT = 10.dp

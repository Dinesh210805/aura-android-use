package com.aura.aura_ui.agentcore

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura

// Small pieces the chat and the agent's pages share.

/** A text field as a table row: the label as placeholder. */
@Composable
internal fun Field(value: String, onChange: (String) -> Unit, label: String, secret: Boolean = false) {
    val aura = LocalAura.current
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 14.dp)) {
        if (value.isEmpty()) Text(label, style = AuraType.body, color = aura.tertiary)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = AuraType.body.copy(color = aura.label),
            cursorBrush = SolidColor(aura.label),
            singleLine = true,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        )
    }
}

@Composable
internal fun SearchField(query: String, hint: String = "Search apps", onChange: (String) -> Unit) {
    val aura = LocalAura.current
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(AuraShape.Pill).background(aura.well).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = aura.tertiary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(hint, style = AuraType.body, color = aura.tertiary)
            BasicTextField(query, onChange, Modifier.fillMaxWidth().semantics { contentDescription = hint }, textStyle = AuraType.body.copy(color = aura.label), cursorBrush = SolidColor(aura.label), singleLine = true)
        }
    }
}

/** A delete confirmation in the app's type. */
@Composable
internal fun ConfirmDelete(title: String, message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val aura = LocalAura.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = aura.surfaceStrong,
        title = { Text(title, style = AuraType.title, color = aura.label) },
        text = { Text(message, style = AuraType.callout, color = aura.secondary) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete", style = AuraType.headline, color = aura.danger) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", style = AuraType.headline, color = aura.label) } },
    )
}

/** A click with the mouse's right button, which does what a long press does on a touch screen. */
internal fun Modifier.onRightClick(action: () -> Unit): Modifier = composed {
    val latest by rememberUpdatedState(action)
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    latest()
                }
            }
        }
    }
}

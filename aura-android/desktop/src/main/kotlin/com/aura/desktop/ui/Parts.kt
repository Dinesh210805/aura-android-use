package com.aura.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura

// The small pieces the Settings page is made of.

/** A text button: [filled] for the one that goes ahead, [tint] for the one to stand out. */
@Composable
fun PillButton(label: String, modifier: Modifier = Modifier, filled: Boolean = false, tint: Color? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val aura = LocalAura.current
    val fill = if (filled) aura.accent else aura.well
    Box(
        modifier.clip(AuraShape.Pill).background(if (enabled) fill else aura.well).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 40.dp).padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = AuraType.callout.copy(fontWeight = FontWeight.Medium), color = tint ?: if (!enabled) aura.tertiary else if (filled) aura.onAccent else aura.label)
    }
}

@Composable
fun IconAction(icon: ImageVector, label: String, tint: Color = LocalAura.current.secondary, onClick: () -> Unit) {
    Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
    }
}

/** A one-line text box. [label] is its hint and its name for a screen reader. */
@Composable
fun Field(value: String, onValue: (String) -> Unit, label: String, modifier: Modifier = Modifier, secret: Boolean = false) {
    val aura = LocalAura.current
    BasicTextField(
        value,
        onValue,
        modifier.semantics { contentDescription = label },
        textStyle = AuraType.callout.copy(color = aura.label),
        cursorBrush = SolidColor(aura.label),
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { text ->
            Box(Modifier.clip(AuraShape.Inner).background(aura.well).heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 9.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(label, style = AuraType.callout, color = aura.tertiary, maxLines = 1)
                text()
            }
        },
    )
}

/** A card on the page. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val aura = LocalAura.current
    Column(
        modifier.fillMaxWidth().clip(AuraShape.Card).background(aura.surface).border(1.dp, aura.hairline, AuraShape.Card).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
fun Hairline() = Box(Modifier.fillMaxWidth().height(1.dp).background(LocalAura.current.hairline))

@Composable
fun MenuItem(label: String, onClick: () -> Unit) = DropdownMenuItem({ Text(label, style = AuraType.callout) }, onClick)

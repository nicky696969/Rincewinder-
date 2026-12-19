package com.nicky.rincewinder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.nicky.rincewinder.core.FileRecord

/** Filtr / volba jako cedule: hranatý obrys, vybraný = sodíková výplň. */
@Composable
internal fun Chip(text: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.background(if (on) Palette.Sodium else Color.Transparent)
            .border(1.dp, if (on) Palette.Ink else Palette.Line)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Text(
            text.uppercase(),
            color = if (!enabled) Palette.Mute else if (on) Palette.OnSodium else Palette.Text,
            fontSize = 11.sp, letterSpacing = 0.1.em, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/** Hvězdy hodnocení pro dlaždici a řádek: −1 = odmítnuto. */
internal fun starsText(rating: Int): String = when {
    rating < 0 -> "✕"
    rating == 0 -> ""
    else -> "★".repeat(rating)
}

internal fun labelColor(label: String?): Color = when (label?.lowercase()) {
    // barvy štítků jsou data (Lightroom), ne tokeny UI: drží si skutečný odstín v obou paletách
    "red" -> Color(0xFFFF4D3D)
    "yellow" -> Color(0xFFFFD400)
    "green" -> Color(0xFF4CD964)
    "blue" -> Color(0xFF4DA3FF)
    "purple" -> Color(0xFFB993FF)
    else -> Palette.Mute
}

internal fun labelName(label: String): String = when (label.lowercase()) {
    "red" -> "červený"; "yellow" -> "žlutý"; "green" -> "zelený"; "blue" -> "modrý"; "purple" -> "fialový"; else -> label
}

/** Malý odznak metadat v rohu dlaždice / v řádku: hvězdy a barevná tečka štítku. */
@Composable
internal fun MetaBadge(rec: FileRecord, modifier: Modifier = Modifier) {
    val s = starsText(rec.rating)
    if (s.isEmpty() && rec.label == null) return
    Row(modifier.background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 5.dp, vertical = 1.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (s.isNotEmpty()) Text(s, color = if (rec.rating < 0) Palette.Red else Palette.SodiumLight, fontSize = 11.sp)
        if (rec.label != null) Text("●", color = labelColor(rec.label), fontSize = 11.sp)
    }
}

/** Dialog s jedním textovým polem (přejmenování, název složky, vzor). Prázdné nebo neplatné → tlačítko vypnuté. */
@Composable
internal fun TextPromptDialog(
    title: String, initial: String, confirm: String, hint: String? = null,
    validate: (String) -> String? = { null }, onDismiss: () -> Unit, onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    val err = if (text.isBlank()) "" else validate(text)
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Palette.Flat, shape = Chamfer,
        title = { Text(title, fontWeight = FontWeight.Light) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(text, { text = it }, singleLine = true)
                hint?.let { Text(it, color = Palette.Mute, fontSize = 11.sp) }
                if (!err.isNullOrEmpty()) Text(err, color = Palette.Red, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text.trim()) }, enabled = text.isNotBlank() && err == null) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zrušit", color = Palette.ColdText) } },
    )
}

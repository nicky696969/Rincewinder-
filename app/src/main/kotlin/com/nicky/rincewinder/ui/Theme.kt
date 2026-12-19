package com.nicky.rincewinder.ui

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Identita STRAYLIGHT (rozhodnutí Nickyho 9. 12. 2026, tokeny z artefaktu „STRAYLIGHT“ — Design System):
 * matná černá, fosforový jantar pro text a aktivní prvky, tlumený azur pro spojení a metadata,
 * 1px linky, nic zaoblené, monospace. Dvě palety: NOC (výchozí) a DAY:HI-CON (bez jantaru, bílá + ledový azur).
 *
 * Staré názvy z „Dvě světla · beton“ zůstávají jako aliasy, aby zbytek UI nebylo nutné přepisovat.
 */
object Palette {
    /** DAY:HI-CON místo NOC; přepíná Nastavení, ukládá Prefs. Čte se jako Compose stav → změna překreslí UI. */
    var day by mutableStateOf(false)

    // --- tokeny STRAYLIGHT ---
    val Ground: Color get() = Color(0xFF000000)
    val Panel: Color get() = if (day) Color(0xFF000000) else Color(0xFF0D0E10)
    val Ink: Color get() = if (day) Color(0xFFFFFFFF) else Color(0xFFFFB000)
    val InkDim: Color get() = if (day) Color(0xFFBDBDBD) else Color(0xFFB37B00)
    val Line: Color get() = if (day) Color(0xFFFFFFFF) else Color(0xFF7A5400)
    val Signal: Color get() = if (day) Color(0xFF00E5FF) else Color(0xFFFFB000)
    val Link: Color get() = if (day) Color(0xFF00E5FF) else Color(0xFF6FA8B4)
    val Alert: Color get() = if (day) Color(0xFFFF3B30) else Color(0xFFFF4D3D)
    val Zebra: Color get() = if (day) Color(0xFF00E5FF) else Color(0xFFFF4D3D)

    // --- aliasy pro stávající obrazovky ---
    val LedWhite get() = Ink
    val LedBlue get() = Link
    val ColdText get() = Ink
    val ColdLabel get() = InkDim
    val Teal get() = Link
    val SodiumLight get() = Ink
    val Sodium get() = Ink
    val SodiumDeep get() = Line
    val WarmLabel get() = InkDim
    val OnSodium get() = Ground
    val Red get() = Alert
    val Concrete get() = Panel
    val ConcreteDark get() = Ground
    val Flat get() = Panel
    val FlatBorder get() = Line
    val Text get() = Ink
    val Mute get() = InkDim
    val MuteWarm get() = InkDim
    val Orange get() = Ink
    val Bg get() = Ground
    val Card get() = Panel
    val Divider get() = Line
    val Ok get() = Link
    val Warn get() = Ink
    val Err get() = Alert

    /** Dřív gradient „modrá hodina → sodík“; STRAYLIGHT má čistou matnou černou. */
    val Sky: Brush get() = SolidColor(Ground)
}

/** Nic není zaoblené: přístroj, ne spotřební aplikace (token radius-0). */
private val Square = CutCornerShape(0.dp)

private fun mono(base: Typography): Typography {
    fun TextStyle.m() = copy(fontFamily = FontFamily.Monospace)
    return Typography(
        displayLarge = base.displayLarge.m(), displayMedium = base.displayMedium.m(), displaySmall = base.displaySmall.m(),
        headlineLarge = base.headlineLarge.m(), headlineMedium = base.headlineMedium.m(), headlineSmall = base.headlineSmall.m(),
        titleLarge = base.titleLarge.m(), titleMedium = base.titleMedium.m(), titleSmall = base.titleSmall.m(),
        bodyLarge = base.bodyLarge.m(), bodyMedium = base.bodyMedium.m(), bodySmall = base.bodySmall.m(),
        labelLarge = base.labelLarge.m(), labelMedium = base.labelMedium.m(), labelSmall = base.labelSmall.m(),
    )
}

private val MonoTypography = mono(Typography())

@Composable
fun RincewinderTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = Palette.Ink, onPrimary = Palette.Ground,
        secondary = Palette.Link, onSecondary = Palette.Ground,
        tertiary = Palette.Link,
        background = Palette.Ground, onBackground = Palette.Ink,
        surface = Palette.Panel, onSurface = Palette.Ink,
        surfaceVariant = Palette.Panel, onSurfaceVariant = Palette.InkDim,
        surfaceContainer = Palette.Panel, surfaceContainerHigh = Palette.Panel, surfaceContainerHighest = Palette.Panel,
        surfaceContainerLow = Palette.Ground, surfaceContainerLowest = Palette.Ground,
        outline = Palette.Line, outlineVariant = Palette.Line,
        error = Palette.Alert, onError = Palette.Ground,
    )
    MaterialTheme(
        colorScheme = scheme,
        typography = MonoTypography,
        shapes = Shapes(extraSmall = Square, small = Square, medium = Square, large = Square, extraLarge = Square),
        content = content,
    )
}

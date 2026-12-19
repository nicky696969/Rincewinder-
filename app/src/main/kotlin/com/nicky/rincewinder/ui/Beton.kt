package com.nicky.rincewinder.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.random.Random

/*
 * Stavební prvky v jazyce STRAYLIGHT (9. 12. 2026): matná černá, 1px linky v barvě Line, nic zaoblené,
 * monospace, jantar (Ink) pro text a aktivní prvky, azur (Link) pro spojení a metadata.
 * Jména funkcí zůstala z „Dvě světla · beton“, aby obrazovky nebylo nutné přepisovat.
 */

/** Dřív zkosený roh; STRAYLIGHT nemá zaoblení ani zkosení (token radius-0). */
val Chamfer = CutCornerShape(0.dp)

/** Panel s 1px linkou. [ties] = ořezové rohy (motiv hledáčku) místo spínacích otvorů bednění. */
fun Modifier.concrete(lit: Boolean = true, ties: Boolean = false): Modifier = drawWithCache {
    val hair = 1.dp.toPx()
    val arm = 10.dp.toPx()
    onDrawBehind {
        drawRect(Palette.Panel)
        drawRect(Palette.Line, style = androidx.compose.ui.graphics.drawscope.Stroke(hair))
        if (ties) {
            val c = Palette.Ink
            val w = size.width; val h = size.height; val i = 4.dp.toPx()
            drawLine(c, Offset(i, i), Offset(i + arm, i), hair); drawLine(c, Offset(i, i), Offset(i, i + arm), hair)
            drawLine(c, Offset(w - i, h - i), Offset(w - i - arm, h - i), hair); drawLine(c, Offset(w - i, h - i), Offset(w - i, h - i - arm), hair)
        }
    }
}

/** Dřív filmové zrno; STRAYLIGHT má čisté matné plochy. */
fun Modifier.grain(): Modifier = this

/** Karta: panel s linkou, vlevo velké číslo (počet, úroveň). */
@Composable
fun BetonCard(level: String, levelColor: Color, ties: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().concrete(ties = ties).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        LevelNumber(level, levelColor)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp), content = content)
    }
}

/** Sekce: panel s 1px linkou a štítkem nahoře. */
@Composable
fun Section(title: String, dim: Boolean = false, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Palette.Panel).border(1.dp, Palette.Line).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Label(title, if (dim) Palette.InkDim else Palette.Link)
        content()
    }
}

/** Štítek: token label (600 11/14, prostrkání 1,5 px), verzálky. */
@Composable
fun Label(text: String, color: Color = Palette.InkDim) {
    Text(text.uppercase(), color = color, fontSize = 11.sp, letterSpacing = 0.14.em, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
}

/** Velké číslo: token display (800, monospace). */
@Composable
fun LevelNumber(text: String, color: Color, size: TextUnit = 32.sp, modifier: Modifier = Modifier) {
    Text(text, modifier, color = color, fontSize = size, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace, lineHeight = size)
}

/** Telemetrie: zhasnuté „888“ za rozsvícenými číslicemi, bez záře. */
@Composable
fun LedNumber(text: String, color: Color = Palette.Ink, size: TextUnit = 34.sp, modifier: Modifier = Modifier) {
    val style = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = size, lineHeight = size)
    Box(modifier) {
        Text(text.map { if (it.isDigit()) '8' else it }.joinToString(""), style = style, color = color.copy(alpha = if (Palette.day) 0f else 0.08f))
        Text(text, style = style, color = color)
    }
}

/** Dělicí 1px linka. */
@Composable
fun LedStrip(modifier: Modifier = Modifier, alpha: Float = 1f) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Palette.Line.copy(alpha = alpha)))
}

/** Spára mezi bloky: 1px linka s mezerou. */
@Composable
fun Joint(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 2.dp).height(1.dp).background(Palette.Line))
}

/** Kontrolka stavu: čtverec 8 dp (azur = spojeno, jantar = čeká, červená = nic). */
@Composable
fun Lamp(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(16.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(8.dp).background(color))
    }
}

/** Postup po segmentech: hotovo = jantar, právě běží = azur, zbytek prázdný rámeček. Nad 24 souborů se slučují. */
@Composable
fun ColumnProgress(done: Int, total: Int, active: Boolean, modifier: Modifier = Modifier, height: Dp = 30.dp) {
    val cols = total.coerceIn(1, 24)
    val per = ceil(total.coerceAtLeast(1) / cols.toFloat())
    val lit = (done / per).toInt()
    Row(modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(cols) { i ->
            val state = when { i < lit -> 2; i == lit && active -> 1; else -> 0 }
            Box(
                Modifier.weight(1f).fillMaxHeight().drawBehind {
                    when (state) {
                        2 -> drawRect(Palette.Ink)
                        1 -> drawRect(Palette.Link)
                        else -> drawRect(Palette.Line, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                    }
                },
            )
        }
    }
}

/** Hlavní akce: plná jantarová deska, černý text, ostré hrany. */
@Composable
fun CantileverButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = Palette.Ink,
    onColor: Color = Palette.Ground,
    under: Color = Palette.Line,
) {
    Box(
        modifier.fillMaxWidth().padding(bottom = 8.dp).height(56.dp)
            .background(if (enabled) color else Palette.Panel)
            .border(1.dp, if (enabled) color else Palette.Line)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (enabled) onColor else Palette.InkDim, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.18.em, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
    }
}

/** Vedlejší akce: 1px obrys, bez výplně. */
@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Palette.Ink) {
    Box(
        modifier.fillMaxWidth().height(48.dp).border(1.dp, if (enabled) color else Palette.Line).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (enabled) color else Palette.InkDim, letterSpacing = 0.1.em, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}

/** Fotka v rámečku: černý podklad a 1px linka přes okraj obsahu. */
fun Modifier.recessed(): Modifier = background(Palette.Ground).drawWithContent {
    drawContent()
    drawRect(Palette.Line, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
}

/** Ztmavení horního okraje fotky pod popisky; v DAY:HI-CON žádné poloprůhlednosti. */
fun Modifier.innerShade(): Modifier = drawWithContent {
    drawContent()
    if (!Palette.day) drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.6f), 0.28f to Color.Transparent, 1f to Color.Transparent))
}

/** Výběr: čtverec 22 dp, vybraný = plný jantar s ✓. */
@Composable
fun SelectDot(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.size(22.dp)
            .background(if (selected) Palette.Ink else Palette.Ground)
            .border(1.dp, Palette.Ink),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Text("✓", color = Palette.Ground, fontWeight = FontWeight.Black, fontSize = 13.sp)
    }
}

/** Telemetrická lišta těla nad všemi kartami: stav linku, baterie, karta, Wi‑Fi. Bez Agenta jen stav spojení. */
@Composable
fun StatusStrip(body: com.nicky.rincewinder.body.BodyState, modifier: Modifier = Modifier) {
    val st = body.status
    val (lamp, word) = when {
        st != null -> Palette.Link to "LINK"
        body.searching -> Palette.Ink to "SCAN"
        body.link == com.nicky.rincewinder.core.BodyLink.NIC_NEODPOVIDA -> Palette.Alert to "SPÍ"
        else -> Palette.Ink to "BEZ AGENTA"
    }
    Row(
        modifier.fillMaxWidth().background(Palette.Panel).border(1.dp, Palette.Line).padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Lamp(lamp)
        StripCell("A7 II", word)
        StripCell("BAT", st?.batteryPct?.let { "$it %" } ?: "—")
        StripCell("KARTA", st?.cardFree?.let { Format.bytes(it) } ?: "—")
        StripCell("WI‑FI", st?.wifiDbm?.let { "$it dBm" } ?: "—")
    }
}

@Composable
private fun StripCell(label: String, value: String) {
    Column {
        Text(label, color = Palette.Link, fontSize = 9.sp, letterSpacing = 0.14.em, fontFamily = FontFamily.Monospace)
        Text(value, color = Palette.Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}

/** Potvrzení všeho nevratného: podržení 1,5 s, výplň roste zleva. Puštění dřív akci zruší. */
@Composable
fun HoldButton(text: String, onConfirmed: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Palette.Red) {
    var holding by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var fired by remember { mutableStateOf(false) }
    LaunchedEffect(holding) {
        if (holding) {
            val start = System.currentTimeMillis()
            while (holding && progress < 1f) { progress = (System.currentTimeMillis() - start) / 1500f; delay(30) }
            if (holding && progress >= 1f && !fired) { fired = true; onConfirmed() }
        } else if (!fired) progress = 0f
    }
    Box(
        modifier.fillMaxWidth().height(56.dp).background(Palette.Ground)
            .drawBehind { drawRect(color, size = Size(size.width * progress.coerceIn(0f, 1f), size.height)) }
            .border(1.dp, if (enabled) color.copy(alpha = 0.6f) else Palette.Line)
            .pointerInput(enabled) { if (enabled) detectTapGestures(onPress = { holding = true; tryAwaitRelease(); holding = false }) },
        contentAlignment = Alignment.Center,
    ) {
        Text("$text · PODRŽ 1,5 s", color = if (enabled) Palette.Ink else Palette.InkDim, letterSpacing = 0.14.em, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

package com.nicky.rincewinder.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nicky.rincewinder.core.FileRecord
import com.nicky.rincewinder.core.Lens
import com.nicky.rincewinder.core.Optic
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * OPTIC v telefonu: čelo objektivu (varianta B z 9. 12.: čísla clon na kroužku a lamely). Ťuk na číslo vybere clonu,
 * lamely se zavřou na odpovídající otvor (průměr ∝ 1/f). Nahoře značka zvolené clony jako na kroužku.
 */
@Composable
fun ApertureFace(lens: Lens, f: Double?, onPick: (Double) -> Unit, modifier: Modifier = Modifier) {
    val stops = remember(lens) { Optic.stops(lens) }
    val measurer = rememberTextMeasurer()
    val opening by animateFloatAsState(Optic.opening(f ?: lens.fMax, lens.fMax).toFloat(), tween(260), label = "iris")
    val ink = Palette.Ink; val dim = Palette.InkDim; val line = Palette.Line; val ground = Palette.Ground; val panel = Palette.Panel
    // čísla na oblouku −220° … +40° (dole mezera jako na skutečném kroužku), 0° = nahoře
    val span = 260.0
    fun angleOf(i: Int) = if (stops.size == 1) 0.0 else -130.0 + span * i / (stops.size - 1)
    Canvas(
        modifier.fillMaxWidth().aspectRatio(1f).pointerInput(stops) {
            detectTapGestures { p ->
                val c = Offset(size.width / 2f, size.height / 2f)
                val r = minOf(size.width, size.height) / 2f
                val d = hypot(p.x - c.x, p.y - c.y)
                if (d < r * 0.66f || d > r * 1.02f) return@detectTapGestures
                val a = Math.toDegrees(atan2((p.x - c.x).toDouble(), -(p.y - c.y).toDouble()))
                val best = stops.indices.minByOrNull { abs(angleOf(it) - a) } ?: return@detectTapGestures
                if (abs(angleOf(best) - a) < 16) onPick(stops[best])
            }
        },
    ) {
        val c = center
        val r = size.minDimension / 2f
        val hair = 1.dp.toPx()
        // tubus, závit filtru, clonový kroužek
        drawCircle(panel, r)
        drawCircle(line, r - hair, style = Stroke(hair))
        drawCircle(line, r * 0.92f, style = Stroke(hair))
        drawCircle(line, r * 0.68f, style = Stroke(hair))
        // ryska nahoře (index)
        val tri = Path().apply { moveTo(c.x, c.y - r * 0.94f); lineTo(c.x - 6.dp.toPx(), c.y - r * 0.99f); lineTo(c.x + 6.dp.toPx(), c.y - r * 0.99f); close() }
        drawPath(tri, ink)
        // čísla clon
        stops.forEachIndexed { i, s ->
            val a = Math.toRadians(angleOf(i))
            val rr = r * 0.80f
            val pos = Offset(c.x + (rr * sin(a)).toFloat(), c.y - (rr * cos(a)).toFloat())
            val sel = f != null && abs(s - f) < 0.01
            val txt = measurer.measure(Optic.format(s), TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal))
            val tl = Offset(pos.x - txt.size.width / 2f, pos.y - txt.size.height / 2f)
            if (sel) {
                val pad = 4.dp.toPx()
                drawRect(ink, Offset(tl.x - pad, tl.y - pad / 2), Size(txt.size.width + 2 * pad, txt.size.height + pad))
            }
            drawText(txt, color = if (sel) ground else dim, topLeft = tl)
        }
        // lamely: 8 lamel, otvor = pravidelný osmiúhelník, hrany lamel vedené až k okraji clony
        val ri = r * 0.62f
        val ro = (ri * opening).coerceAtLeast(2.dp.toPx())
        val n = 8
        val rot = (1f - opening) * 0.6f
        val pts = List(n) { k -> val t = 2 * PI * k / n + rot; Offset(c.x + (ro * cos(t)).toFloat(), c.y + (ro * sin(t)).toFloat()) }
        drawCircle(line, ri, style = Stroke(hair))
        for (k in 0 until n) {
            val p0 = pts[k]; val p1 = pts[(k + 1) % n]
            val dx = p1.x - p0.x; val dy = p1.y - p0.y
            val len = hypot(dx, dy).coerceAtLeast(0.001f)
            // prodloužení hrany otvoru za vrchol p1 až k okraji clony
            var t = 0f
            while (t < ri * 2) { val q = Offset(p1.x + dx / len * t, p1.y + dy / len * t); if (hypot(q.x - c.x, q.y - c.y) >= ri) break; t += hair * 2 }
            drawLine(dim, p1, Offset(p1.x + dx / len * t, p1.y + dy / len * t), hair)
        }
        val hole = Path().apply { moveTo(pts[0].x, pts[0].y); for (k in 1 until n) lineTo(pts[k].x, pts[k].y); close() }
        drawPath(hole, ground)
        drawPath(hole, ink, style = Stroke(hair))
    }
}

/** Dialog „Sklo a clona“ pro vybrané snímky: zapíše značku do záznamů a XMP sidecaru (rw:LensCode, rw:FNumber). */
@Composable
fun OpticDialog(vm: AppViewModel, recs: List<FileRecord>, onClose: () -> Unit) {
    val lenses = remember { vm.prefs.lenses }
    val sameLens = recs.map { it.lensCode }.distinct().singleOrNull()
    val sameF = recs.map { it.fNumber }.distinct().singleOrNull()
    var code by remember { mutableStateOf(sameLens ?: vm.prefs.lastLens?.takeIf { c -> lenses.any { it.code == c } }) }
    val startLens = lenses.firstOrNull { it.code == code }
    // výchozí clona jen z rozsahu zvoleného skla (revize 19. 12.)
    var f by remember { mutableStateOf(sameF ?: vm.prefs.lastF?.takeIf { lf -> startLens == null || (lf >= startLens.fMax - 0.01 && lf <= startLens.fMin + 0.01) }) }
    val lens = lenses.firstOrNull { it.code == code }
    AlertDialog(
        onDismissRequest = onClose, containerColor = Palette.Panel, shape = Chamfer,
        title = { Text("OPTIC · ${Format.plural(recs.size, "snímek", "snímky", "snímků")}", fontWeight = FontWeight.Light) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("Sklo")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    lenses.forEach { l -> Chip(l.code, code == l.code) { code = l.code; f?.let { cur -> if (cur < l.fMax - 0.01 || cur > l.fMin + 0.01) f = null } } }
                    Chip("bez skla", code == null) { code = null }
                }
                lens?.let { Text("${it.name} · f/${Optic.format(it.fMax)}–${Optic.format(it.fMin)}", color = Palette.InkDim, fontSize = 12.sp) }
                if (lenses.size <= 1) Text("Další skla přidáš v Nastavení → OPTIC (i vložením seznamu z registru).", color = Palette.Mute, fontSize = 11.sp)
                Label("Clona")
                val face = lens ?: Lens("—", "obecná řada", 1.4, 22.0)
                ApertureFace(face, f, { f = it }, Modifier.heightIn(max = 300.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Optic.stops(face).forEach { s -> Chip("f/${Optic.format(s)}", f != null && abs(s - f!!) < 0.01) { f = s } }
                    Chip("neurčeno", f == null) { f = null }
                }
                Text(Optic.tag(code, f), color = Palette.Ink, fontFamily = FontFamily.Monospace, fontSize = 15.sp)
                Text("Zapíše se jako značka do XMP vedle kopie (rw:LensCode, rw:FNumber). RAW se nemění; plné EXIF pole dělá EXIF Lens Tagger.", color = Palette.Mute, fontSize = 11.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val c = code; val ff = f
                if (c != null) vm.prefs.lastLens = c
                if (ff != null) vm.prefs.lastF = ff
                vm.applyOptic(recs, c, ff)
                onClose()
            }) { Text("Zapsat") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Zrušit", color = Palette.InkDim) } },
    )
}

/** Nastavení → OPTIC: seznam skel, přidání, odebrání, vložení seznamu (CSV z registru) ze schránky nebo souboru. */
@Composable
fun LensesSection(vm: AppViewModel) {
    val ctx = LocalContext.current
    var ver by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var pasting by remember { mutableStateOf<String?>(null) }
    @Suppress("UNUSED_EXPRESSION") ver
    val lenses = vm.prefs.lenses
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pasting = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() ?: ""
    }
    Section("OPTIC · skla") {
        Text("Skla pro značku k sérii (kód z registru, největší a nejmenší clona). Stačí 15–20 nejpoužívanějších.", color = Palette.Mute, fontSize = 11.sp)
        lenses.forEach { l ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${l.code}  ${l.name}  f/${Optic.format(l.fMax)}–${Optic.format(l.fMin)}", color = Palette.Ink, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Chip("✕") { vm.prefs.lenses = lenses.filter { it.code != l.code }; ver++ }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("přidat sklo") { adding = true }
            Chip("vložit seznam") { pasting = "" }
            Chip("ze souboru") { pick.launch(arrayOf("text/*", "application/csv", "application/octet-stream")) }
        }
    }
    if (adding) AddLensDialog({ adding = false }) { l -> vm.prefs.lenses = lenses.filter { it.code != l.code } + l; ver++; adding = false }
    pasting?.let { initial ->
        var text by remember(initial) { mutableStateOf(initial) }
        val parsed = Optic.parse(text)
        AlertDialog(
            onDismissRequest = { pasting = null }, containerColor = Palette.Panel, shape = Chamfer,
            title = { Text("Vložit seznam skel", fontWeight = FontWeight.Light) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Řádek = KÓD;název;fmax;fmin (oddělovač ; , nebo tabulátor). Hlavička se přeskočí. Stejný kód se přepíše.", color = Palette.Mute, fontSize = 11.sp)
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp))
                    Text("rozpoznáno ${parsed.lenses.size}" + if (parsed.errors.isNotEmpty()) " · chyby ${parsed.errors.size}" else "", color = Palette.Ink, fontSize = 12.sp)
                    parsed.errors.take(4).forEach { Text(it, color = Palette.Alert, fontSize = 11.sp) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val byCode = LinkedHashMap<String, Lens>(); lenses.forEach { byCode[it.code] = it }; parsed.lenses.forEach { byCode[it.code] = it }
                    vm.prefs.lenses = byCode.values.toList(); ver++; pasting = null
                }, enabled = parsed.lenses.isNotEmpty()) { Text("Přidat ${parsed.lenses.size}") }
            },
            dismissButton = { TextButton(onClick = { pasting = null }) { Text("Zrušit", color = Palette.InkDim) } },
        )
    }
}

@Composable
private fun AddLensDialog(onDismiss: () -> Unit, onAdd: (Lens) -> Unit) {
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var fMax by remember { mutableStateOf("") }
    var fMin by remember { mutableStateOf("16") }
    val parsed = Optic.parse("${code.trim()};${name.trim()};${fMax.trim()};${fMin.trim()}")
    val lens = parsed.lenses.singleOrNull()
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Palette.Panel, shape = Chamfer,
        title = { Text("Přidat sklo", fontWeight = FontWeight.Light) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(code, { code = it.uppercase() }, singleLine = true, label = { Text("Kód (např. TAK50)") })
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Název") })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(fMax, { fMax = it }, Modifier.weight(1f), singleLine = true, label = { Text("největší f") })
                    OutlinedTextField(fMin, { fMin = it }, Modifier.weight(1f), singleLine = true, label = { Text("nejmenší f") })
                }
                parsed.errors.firstOrNull()?.takeIf { code.isNotBlank() && fMax.isNotBlank() }?.let { Text(it.substringAfter(": "), color = Palette.Alert, fontSize = 11.sp) }
            }
        },
        confirmButton = { TextButton(onClick = { lens?.let(onAdd) }, enabled = lens != null) { Text("Přidat") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zrušit", color = Palette.InkDim) } },
    )
}

package com.nicky.rincewinder.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nicky.rincewinder.core.FileRecord
import com.nicky.rincewinder.core.FileState
import com.nicky.rincewinder.core.Optic
import com.nicky.rincewinder.core.PreviewAnalysis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/** Rozbor jednoho náhledu: překryvy jako bitmapy stejné velikosti, histogram, procenta ořezu, těžiště ostrosti. */
private class Analysis(
    val edges: Bitmap,
    val clip: Bitmap,
    val hist: IntArray,
    val hiPct: Double,
    val loPct: Double,
    val sharp: Pair<Double, Double>?,
)

private fun analyze(bmp: Bitmap, signal: Int, zebra: Int, low: Int): Analysis {
    val w = bmp.width; val h = bmp.height
    val px = IntArray(w * h)
    bmp.getPixels(px, 0, w, 0, 0, w, h)
    val (mask, _) = PreviewAnalysis.edgeMask(px, w, h)
    val clip = PreviewAnalysis.clipMask(px)
    val stats = PreviewAnalysis.clipStats(clip)
    val e = IntArray(w * h) { if (mask[it]) signal else 0 }
    // zebra: přepal šikmé pruhy jednou barvou, slitá černá pruhy opačným směrem druhou
    val z = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        when (clip[i].toInt()) {
            1 -> if (((x + y) / 6) % 2 == 0) zebra else 0
            2 -> if (((x - y + 60000) / 6) % 2 == 0) low else 0
            else -> 0
        }
    }
    return Analysis(
        Bitmap.createBitmap(e, w, h, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(z, w, h, Bitmap.Config.ARGB_8888),
        PreviewAnalysis.histogram(px), stats.highFraction * 100, stats.lowFraction * 100,
        PreviewAnalysis.sharpestPoint(mask, w, h),
    )
}

/**
 * Prohlížeč na celou obrazovku (PLAYBACK // DECK FS v telefonu): listování snímky, štípnutí a dvojklep = zoom,
 * 1:1 skočí na nejostřejší místo, překryvy OSTROST (hrany) a PŘEPALY (zebra PRV) z vloženého JPEG, histogram,
 * rychlé hodnocení a OPTIC. Data jsou z náhledu v ARW, ne z RAW (viz [PreviewAnalysis]).
 */
@Composable
fun Viewer(vm: AppViewModel, list: List<FileRecord>, start: FileRecord, onEdit: (FileRecord) -> Unit, onOptic: (FileRecord) -> Unit, onClose: () -> Unit) {
    val records by vm.records.collectAsState()
    val startIndex = list.indexOfFirst { it.key == start.key }.coerceAtLeast(0)
    val pager = rememberPagerState(startIndex) { list.size }
    var showEdges by remember { mutableStateOf(false) }
    var showClip by remember { mutableStateOf(false) }
    var showHist by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    // 1:1 jako (stránka, pořadí stisku): po přelistování se jiná stránka sama nepřiblíží (revize 19. 12.)
    var oneToOne by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val scope = rememberCoroutineScope()

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Palette.Ground)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { "${list[it].key.name}|${list[it].key.size}|${list[it].key.mtime}" }) { page ->
                val rec = records.firstOrNull { it.key == list[page].key } ?: list[page]
                ViewerPage(vm, rec, showEdges, showClip, oneToOne?.takeIf { it.first == page }?.second ?: 0, onZoom = { if (page == pager.currentPage) zoomed = it })
            }
            val rec = records.firstOrNull { it.key == list.getOrNull(pager.currentPage)?.key } ?: list.getOrNull(pager.currentPage) ?: start

            // horní lišta: název, pořadí, zavřít
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().background(Palette.Panel.copy(alpha = if (Palette.day) 1f else 0.8f)).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(rec.key.name, color = Palette.Ink, fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("${pager.currentPage + 1}/${list.size} · ${Format.dateTime(rec.key.mtime)} · ${Format.bytes(rec.key.size)}", color = Palette.InkDim, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                Text("✕", Modifier.clickable(onClick = onClose).padding(10.dp), color = Palette.Ink, fontSize = 20.sp)
            }

            // spodní panel: překryvy, histogram, stav, hodnocení, akce
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                    .background(Palette.Panel.copy(alpha = if (Palette.day) 1f else 0.85f)).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val bmp = vm.thumbs.cached(rec.key, rec.orientation)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("OSTROST", showEdges) { showEdges = !showEdges }
                    Chip("PŘEPALY", showClip) { showClip = !showClip }
                    Chip("HISTOGRAM", showHist) { showHist = !showHist }
                    Chip("1:1") { oneToOne = pager.currentPage to ((oneToOne?.second ?: 0) + 1) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(Format.stateName(rec.state), color = if (rec.state == FileState.OVERENO) Palette.Link else Palette.InkDim, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        Text(Optic.tag(rec.lensCode, rec.fNumber), color = Palette.Ink, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable { onOptic(rec) })
                    }
                    // rychlé hodnocení: ✕ odmítnout, 1–5 hvězd; znovu stejné = zrušit
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("✕", Modifier.clickable { scope.launch { vm.setMeta(listOf(rec)) { it.copy(rating = if (it.rating == -1) 0 else -1) } } }.padding(6.dp),
                            color = if (rec.rating == -1) Palette.Alert else Palette.InkDim, fontSize = 18.sp)
                        (1..5).forEach { n ->
                            Text(if (rec.rating >= n) "★" else "☆", Modifier.clickable { scope.launch { vm.setMeta(listOf(rec)) { it.copy(rating = if (it.rating == n) 0 else n) } } }.padding(4.dp),
                                color = if (rec.rating >= n) Palette.Ink else Palette.InkDim, fontSize = 20.sp)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GhostButton("ÚPRAVY", { onEdit(rec) }, Modifier.weight(1f))
                    GhostButton("OPTIC", { onOptic(rec) }, Modifier.weight(1f))
                    when {
                        rec.state == FileState.STAZENO -> GhostButton("OVĚŘIT MD5", { scope.launch { vm.verifyMd5(rec) } }, Modifier.weight(1f), color = Palette.Link)
                        rec.isNew -> GhostButton("STÁHNOUT", { vm.downloadSelected(listOf(rec.key)) }, Modifier.weight(1f), enabled = vm.body.value.status != null, color = Palette.Link)
                        else -> {}
                    }
                }
                if (showHist && bmp != null) HistogramStrip(vm, rec, bmp)
            }
        }
    }
}

/** Jedna stránka: velký náhled se zoomem a překryvy. */
@Composable
private fun ViewerPage(vm: AppViewModel, rec: FileRecord, showEdges: Boolean, showClip: Boolean, oneToOneTick: Int, onZoom: (Boolean) -> Unit) {
    val signal = Palette.Signal; val zebra = Palette.Zebra; val low = Palette.Link
    val big by produceState<Bitmap?>(vm.thumbs.cached(rec.key, rec.orientation), rec.key, rec.orientation) {
        if (rec.key.name.endsWith(".ARW", ignoreCase = true)) vm.client()?.let { c -> vm.thumbs.full(rec.key, rec.cardPath, c, rec.orientation)?.let { value = it } }
    }
    val analysis by produceState<Analysis?>(null, big, signal, zebra) {
        val b = big ?: return@produceState
        value = withContext(Dispatchers.Default) { runCatching { analyze(b, signal.toArgbInt(), zebra.toArgbInt(), low.toArgbInt()) }.getOrNull() }
    }
    var scale by remember(rec.key) { mutableFloatStateOf(1f) }
    var offset by remember(rec.key) { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }

    fun clamp(o: Offset, s: Float): Offset {
        val mx = (s - 1f) * box.width / 2f; val my = (s - 1f) * box.height / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
    fun setZoom(s: Float, o: Offset) { scale = s.coerceIn(1f, 8f); offset = if (scale <= 1.01f) Offset.Zero else clamp(o, scale); onZoom(scale > 1.01f) }

    // 1:1 = pixel náhledu na pixel displeje, vycentrováno na nejostřejší místo
    LaunchedEffect(oneToOneTick) {
        if (oneToOneTick == 0) return@LaunchedEffect
        val b = big ?: return@LaunchedEffect
        if (box.width == 0) return@LaunchedEffect
        val fit = minOf(box.width.toFloat() / b.width, box.height.toFloat() / b.height)
        val s = (1f / fit).coerceAtLeast(1.5f)
        val (px, py) = analysis?.sharp ?: (0.5 to 0.5)
        val dw = b.width * fit; val dh = b.height * fit
        setZoom(s, Offset((-(px - 0.5) * dw * s).toFloat(), (-(py - 0.5) * dh * s).toFloat()))
    }

    Box(
        Modifier.fillMaxSize().onSizeChanged { box = it }
            .pointerInput(rec.key) { detectTapGestures(onDoubleTap = { if (scale > 1.01f) setZoom(1f, Offset.Zero) else setZoom(2.5f, Offset.Zero) }) }
            .pointerInput(rec.key) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent()
                        val fingers = ev.changes.count { it.pressed }
                        if (fingers >= 2 || scale > 1.01f) {
                            setZoom(scale * ev.calculateZoom(), offset + ev.calculatePan())
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val layer = Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
        val b = big
        if (b == null) Text(if (rec.key.name.endsWith(".ARW", true)) "náhled z těla…" else rec.key.name, color = Palette.InkDim, fontFamily = FontFamily.Monospace)
        else {
            Image(b.asImageBitmap(), rec.key.name, layer, contentScale = ContentScale.Fit)
            val a = analysis
            if (a != null && showEdges) Image(a.edges.asImageBitmap(), null, layer, contentScale = ContentScale.Fit)
            if (a != null && showClip) Image(a.clip.asImageBitmap(), null, layer, contentScale = ContentScale.Fit)
        }
    }
}

/** Histogram jasu náhledu, 1px linky; vpravo podíl přepalu (PRV) a slité černé. */
@Composable
private fun HistogramStrip(vm: AppViewModel, rec: FileRecord, bmp: Bitmap) {
    val stats by produceState<Triple<IntArray, Double, Double>?>(null, rec.key, bmp) {
        value = withContext(Dispatchers.Default) {
            val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val c = PreviewAnalysis.clipStats(PreviewAnalysis.clipMask(px))
            Triple(PreviewAnalysis.histogram(px), c.highFraction * 100, c.lowFraction * 100)
        }
    }
    val s = stats ?: return
    val ink = Palette.Ink; val line = Palette.Line; val alert = Palette.Zebra
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.weight(1f).height(44.dp).border(1.dp, line)) {
            val h = s.first
            val mx = sqrt((h.maxOrNull() ?: 1).toDouble()).coerceAtLeast(1.0)
            val bw = size.width / 256f
            for (i in 0 until 256) {
                val v = (sqrt(h[i].toDouble()) / mx * size.height).toFloat()
                drawLine(if (i >= PreviewAnalysis.CLIP_HI || i <= PreviewAnalysis.CLIP_LO) alert else ink, Offset(i * bw, size.height), Offset(i * bw, size.height - v), bw.coerceAtLeast(1f))
            }
        }
        Column {
            Text("PRV ZEBRA", color = Palette.Link, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            Text("▲ %.1f %%".format(s.second), color = if (s.second > 0.5) Palette.Alert else Palette.Ink, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            Text("▼ %.1f %%".format(s.third), color = Palette.InkDim, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

private fun Color.toArgbInt(): Int {
    val a = (alpha * 255).toInt(); val r = (red * 255).toInt(); val g = (green * 255).toInt(); val b = (blue * 255).toInt()
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

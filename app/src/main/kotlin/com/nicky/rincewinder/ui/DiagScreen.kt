package com.nicky.rincewinder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nicky.rincewinder.core.BodyLink
import com.nicky.rincewinder.core.History
import com.nicky.rincewinder.core.HistoryKind
import com.nicky.rincewinder.core.LinkProbe
import com.nicky.rincewinder.core.retryWhileBusy
import com.nicky.rincewinder.data.SafLocalFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Diagnostika jako stálý nástroj (přání Nickyho 14. 11.): stav těla, přehled spojení Pixel ↔ A7 II s měřením odezvy,
 * historie akcí a chyb, logy z karty, logcat těla a balík diagnostiky do jednoho ZIP. Z těla se jen čte.
 */
@Composable
fun DiagScreen(vm: AppViewModel, modifier: Modifier) {
    val body by vm.body.collectAsState()
    val history by vm.history.recent.collectAsState()
    val st = body.status
    val raw = st?.raw ?: emptyMap()
    val scope = rememberCoroutineScope()
    var probe by remember { mutableStateOf<LinkProbe.Summary?>(null) }
    var probing by remember { mutableStateOf(false) }
    var onlyErrors by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    val adb = body.link == BodyLink.VSE_OK || body.link == BodyLink.AGENT_NEBEZI || body.link == BodyLink.AGENT_CHYBI
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Header()
        Text("Diagnostika", color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.Light)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Baterie těla", "${st?.batteryPct ?: "—"} %", "${raw["batteryMv"]?.let { "${(it as Number).toInt() / 1000f} V" } ?: "—"} · ${raw["batteryC"] ?: "—"} °C", Palette.Ink, Modifier.weight(1f))
            Tile("Karta", st?.cardFree?.let { Format.bytes(it) } ?: "—", "volných z ${st?.cardTotal?.let { Format.bytes(it) } ?: "—"}", Palette.Ink, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Wi‑Fi", "${st?.wifiDbm ?: "—"} dBm", "${raw["wifiLinkMbps"] ?: "—"} Mb/s · ${body.host ?: ""}", Palette.Link, Modifier.weight(1f))
            Tile("Tweak / Agent", "${(raw["tweakVersion"] as? String)?.substringAfterLast(' ') ?: "—"} / ${st?.agentVersion ?: "—"}",
                "ADB ${if (adb) "✓" else "✗"} · HTTP ${if (st != null) "✓" else "✗"}", Palette.Link, Modifier.weight(1f))
        }

        Section("SIMSTIM · spojení Pixel ↔ A7 II") {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                KV("stav", body.link.name.replace('_', ' '))
                KV("adresa", body.host ?: "—")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                KV("MAC", vm.prefs.bodyMac ?: "—")
                KV("klíč z QR", if (vm.prefs.agentKey != null) "ano" else "ne")
                KV("rychlost", if (vm.prefs.lastMbps > 0) Format.mbps(vm.prefs.lastMbps) else "neměřeno")
            }
            probe?.let { p ->
                Text(
                    if (p.okCount == 0) "Agent neodpověděl ani jednou z ${p.n}."
                    else "Odezva ${p.okCount}/${p.n}: min ${p.minMs} · medián ${p.medianMs} · max ${p.maxMs} ms",
                    color = if (p.okCount < p.n) Palette.Alert else Palette.Ink, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                )
            }
            GhostButton(if (probing) "Měřím…" else "Změřit odezvu (10× ping)", {
                probing = true
                scope.launch { probe = vm.probeLink(10); probing = false }
            }, enabled = !probing && st != null, color = Palette.Link)
            Text("Odezva nad ~200 ms nebo výpadky znamenají slabý signál nebo úsporný režim Wi‑Fi těla.", color = Palette.Mute, fontSize = 11.sp)
        }

        Section("Historie akcí a chyb") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("vše", !onlyErrors) { onlyErrors = false }
                Chip("jen chyby (${history.count { it.kind == HistoryKind.CHYBA }})", onlyErrors) { onlyErrors = true }
            }
            val shown = history.filter { !onlyErrors || it.kind == HistoryKind.CHYBA }.take(80)
            if (shown.isEmpty()) Text("Zatím nic.", color = Palette.Mute, fontSize = 12.sp)
            shown.forEach { e ->
                Text(
                    History.format(e), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    color = when (e.kind) { HistoryKind.CHYBA -> Palette.Alert; HistoryKind.SPOJENI, HistoryKind.PRENOS -> Palette.Link; else -> Palette.Ink },
                )
            }
            if (history.isNotEmpty()) HoldButton("Vymazat historii", { vm.history.clear() })
        }

        Section("Balík diagnostiky") {
            Text("Jeden ZIP do složky přenosu na Pixelu: verze a nastavení appky (bez klíče z QR), historie, stav těla, odezva, logcat těla, RINCEAGT.LOG. Z těla se jen čte.", color = Palette.Mute, fontSize = 12.sp)
            GhostButton(if (busy == "zip") "Sbírám…" else "Uložit balík diagnostiky (ZIP)", {
                busy = "zip"; scope.launch { vm.saveDiagBundle(); busy = null }
            }, enabled = busy == null)
            GhostButton(if (busy == "logcat") "Stahuju…" else "Uložit logcat těla", {
                busy = "logcat"; scope.launch { vm.saveBodyLogcat(); busy = null }
            }, enabled = busy == null && adb, color = Palette.Link)
            if (!adb) Text("Logcat jde jen přes ADB: v Tweaku Developer → ADB.", color = Palette.Mute, fontSize = 11.sp)
        }

        Section("Logy z karty") {
            Text("Uloží se do složky přenosu na Pixelu.", color = Palette.Mute, fontSize = 12.sp)
            listOf("RINCEAGT.LOG", "TRAPFOC.LOG", "SHARP.CSV").forEach { name ->
                GhostButton("↓ $name", {
                    scope.launch {
                        val c = vm.client() ?: return@launch vm.say("Agent neběží")
                        val tree = vm.prefs.treeUri ?: return@launch vm.say("Není vybraná složka")
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val l = SafLocalFiles(vm.getApplication<android.app.Application>(), android.net.Uri.parse(tree))
                                // jméno s časem: druhé stažení téhož dne nesmí skončit na „cíl už existuje“
                                val stamp = java.text.SimpleDateFormat("HHmmss", java.util.Locale.ROOT).format(java.util.Date())
                                val target = name.substringBeforeLast('.') + "_" + stamp + "." + name.substringAfterLast('.')
                                val p = l.partPath(target)
                                l.delete(p)
                                retryWhileBusy { c.openFile(name) }.use { fs -> l.appendFrom(p, fs.input) }
                                l.finish(p, l.targetPath(target))
                                target
                            }.onSuccess { vm.say("$name staženo jako $it") }.onFailure { vm.say("$name: ${it.message}") }
                        }
                    }
                }, enabled = st != null, color = Palette.Link)
            }
        }
        if (body.link == BodyLink.AGENT_OK_ADB_VYPNUTE) Section("ADB vypnuté") { Text("Pro logcat zapni v Tweaku Developer → ADB.", color = Palette.Text) }
    }
}

@Composable
private fun KV(k: String, v: String) {
    Column {
        Text(k.uppercase(), color = Palette.Link, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
        Text(v, color = Palette.Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun Tile(title: String, big: String, sub: String, accent: Color, modifier: Modifier) {
    Column(modifier.background(Palette.Panel).border(1.dp, Palette.Line).padding(12.dp)) {
        Label(title, accent)
        Text(big, color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.Light, fontFamily = FontFamily.Monospace)
        Text(sub, color = Palette.Mute, fontSize = 11.sp)
    }
}

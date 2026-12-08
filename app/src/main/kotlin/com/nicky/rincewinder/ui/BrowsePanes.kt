package com.nicky.rincewinder.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nicky.rincewinder.core.BrowseItem
import com.nicky.rincewinder.core.FileState
import com.nicky.rincewinder.core.LocalEntry
import com.nicky.rincewinder.core.NamePattern
import com.nicky.rincewinder.core.SortKey
import kotlinx.coroutines.launch

/**
 * Karta: procházení stromu karty jen pro čtení (`GET /ls`), jakékoli soubory. Na kartě se tu nic nemění;
 * soubor jde zařadit do fronty a stáhnout stejným ověřovaným přenosem jako ARW.
 */
@Composable
fun CardPane(vm: AppViewModel, modifier: Modifier) {
    val body by vm.body.collectAsState()
    val transfer by vm.transfer.collectAsState()
    var path by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(SortKey.NAZEV) }
    var desc by rememberSaveable { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<BrowseItem?>(null) }
    val scope = rememberCoroutineScope()
    val online = body.status != null
    val listing by produceState<Result<List<BrowseItem>>?>(null, path, sort, desc, tick, online) {
        value = null
        value = if (online) vm.browseCard(path, sort, desc) else Result.failure(java.io.IOException("Tělo není dostupné — připoj ho na kartě Domů"))
    }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip("↑", enabled = path.isNotEmpty()) { path = path.substringBeforeLast('/', "") }
            Chip("↻") { tick++ }
            listOf(SortKey.NAZEV, SortKey.CAS, SortKey.VELIKOST).forEach { k ->
                Chip(k.label + if (k == sort) (if (desc) " ↓" else " ↑") else "", k == sort) { if (k == sort) desc = !desc else { sort = k; desc = false } }
            }
        }
        Text("karta:/$path", color = Palette.SodiumLight, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
        val l = listing
        when {
            l == null -> Text("Načítám…", color = Palette.Mute)
            l.isFailure -> Text(l.exceptionOrNull()?.message ?: "chyba", color = Palette.Red)
            else -> {
                val items = l.getOrThrow()
                if (items.isEmpty()) Text("Prázdná složka", color = Palette.Mute)
                LazyColumn(Modifier.weight(1f)) {
                    items(items, key = { (if (it.entry.isDir) "d" else "f") + it.entry.name }) { it0 ->
                        val e = it0.entry
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (e.isDir) path = if (path.isEmpty()) e.name else "$path/${e.name}" else open = it0
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text((if (e.isDir) "▸ " else "") + e.name, color = if (e.isDir) Palette.ColdText else Palette.Text, fontSize = 14.sp)
                                if (!e.isDir) Text("${Format.dateTime(e.mtime)} · ${Format.bytes(e.size)}", color = Palette.Mute, fontSize = 11.sp)
                            }
                            it0.record?.let { r -> Text(Format.stateName(r.state), color = if (r.state == FileState.OVERENO) Palette.Teal else Palette.Mute, fontSize = 11.sp) }
                        }
                    }
                }
            }
        }
        Text("Jen čtení. Smazat z karty jde jen ověřené snímky na kartě Snímky.", color = Palette.Mute, fontSize = 10.5.sp, modifier = Modifier.padding(vertical = 8.dp))
    }
    open?.let { item ->
        val e = item.entry
        val rec = item.record
        AlertDialog(
            onDismissRequest = { open = null }, containerColor = Palette.Flat, shape = Chamfer,
            title = { Text(e.name, fontWeight = FontWeight.Light) },
            text = {
                Column {
                    Text("${Format.dateTime(e.mtime)} · ${Format.bytes(e.size)}", color = Palette.Text)
                    Text(rec?.let { Format.stateName(it.state) } ?: "appka o souboru zatím neví", color = Palette.Mute)
                }
            },
            confirmButton = {
                val canGet = online && !transfer.running && (rec == null || rec.isNew)
                TextButton(enabled = canGet, onClick = {
                    open = null
                    scope.launch { if (vm.enqueueFromCard(e)) vm.downloadSelected(listOf(e.toKey())) else vm.say("Soubor nejde zařadit") }
                }) { Text(if (rec != null && !rec.isNew) "Už staženo" else "Stáhnout") }
            },
            dismissButton = { TextButton(onClick = { open = null }) { Text("Zavřít", color = Palette.ColdText) } },
        )
    }
}

/**
 * Pixel: procházení složky s RAWy (SAF). Kopie snímků jde přes pravidla (přejmenování drží záznam i sidecar,
 * poslední kopii nejde smazat), ostatní soubory (logy, zálohy APK) se spravují přímo.
 */
@Composable
fun PixelPane(vm: AppViewModel, modifier: Modifier) {
    val records by vm.records.collectAsState()
    val scope = rememberCoroutineScope()
    val root by produceState<String?>(null) { value = vm.localRoot() }
    var stack by remember { mutableStateOf(listOf<Pair<String, String>>()) } // (cesta, název) od kořene
    var tick by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<LocalEntry?>(null) }
    var rename by remember { mutableStateOf<LocalEntry?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var deleteAsk by remember { mutableStateOf<LocalEntry?>(null) }
    var moveRec by remember { mutableStateOf<com.nicky.rincewinder.core.FileRecord?>(null) }
    val cur = stack.lastOrNull()?.first ?: root
    val listing by produceState<Result<List<LocalEntry>>?>(null, cur, tick, records.size) { value = cur?.let { vm.listLocal(it) } }

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("↑", enabled = stack.isNotEmpty()) { stack = stack.dropLast(1) }
            Chip("↻") { tick++ }
            Chip("+ složka", enabled = cur != null) { newFolder = true }
        }
        Text("Pixel:/" + stack.joinToString("/") { it.second }, color = Palette.SodiumLight, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
        val l = listing
        when {
            root == null -> Text("Složka na Pixelu není dostupná (Nastavení nebo onboarding).", color = Palette.Red)
            l == null -> Text("Načítám…", color = Palette.Mute)
            l.isFailure -> Text(l.exceptionOrNull()?.message ?: "chyba", color = Palette.Red)
            else -> {
                val items = l.getOrThrow()
                if (items.isEmpty()) Text("Prázdná složka", color = Palette.Mute)
                LazyColumn(Modifier.weight(1f)) {
                    items(items, key = { it.path }) { e ->
                        val rec = if (e.isDir) null else records.firstOrNull { it.localPath == e.path }
                        Row(
                            Modifier.fillMaxWidth().clickable { if (e.isDir) stack = stack + (e.path to e.name) else open = e }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text((if (e.isDir) "▸ " else "") + e.name, color = if (e.isDir) Palette.ColdText else Palette.Text, fontSize = 14.sp)
                                if (!e.isDir) Text("${Format.dateTime(e.mtime)} · ${Format.bytes(e.size)}", color = Palette.Mute, fontSize = 11.sp)
                            }
                            rec?.let { r -> Text(Format.stateName(r.state), color = if (r.state == FileState.OVERENO) Palette.Teal else Palette.Mute, fontSize = 11.sp) }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    open?.let { e ->
        val rec = records.firstOrNull { it.localPath == e.path }
        AlertDialog(
            onDismissRequest = { open = null }, containerColor = Palette.Flat, shape = Chamfer,
            title = { Text(e.name, fontWeight = FontWeight.Light) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${Format.dateTime(e.mtime)} · ${Format.bytes(e.size)}", color = Palette.Text)
                    Text(rec?.let { Format.stateName(it.state) } ?: "soubor mimo záznamy appky", color = Palette.Mute)
                    GhostButton("Přejmenovat…", { rename = e; open = null })
                    if (rec != null) GhostButton("Přesunout do složky…", { moveRec = rec; open = null })
                    GhostButton("Smazat…", { deleteAsk = e; open = null }, color = Palette.Red)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { open = null }) { Text("Zavřít", color = Palette.ColdText) } },
        )
    }
    rename?.let { e ->
        TextPromptDialog("Přejmenovat", e.name, "Přejmenovat", validate = { NamePattern.validName(it) }, onDismiss = { rename = null }) { n ->
            rename = null; scope.launch { vm.renameLocalFile(e.path, n); tick++ }
        }
    }
    if (newFolder) TextPromptDialog("Nová složka", "", "Vytvořit", validate = { NamePattern.validName(it) }, onDismiss = { newFolder = false }) { n ->
        newFolder = false; scope.launch { vm.mkdirLocal(cur, n).onFailure { vm.say("Složka: ${it.message}") }; tick++ }
    }
    deleteAsk?.let { e ->
        val rec = records.firstOrNull { it.localPath == e.path }
        val lastCopy = rec != null && (rec.state == FileState.SMAZANO_Z_KARTY || rec.state == FileState.NEZNAMY)
        AlertDialog(
            onDismissRequest = { deleteAsk = null }, containerColor = Palette.Flat, shape = Chamfer,
            title = { Text("Smazat ${e.name}?", fontWeight = FontWeight.Light) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        lastCopy -> Text("Jediná kopie snímku (na kartě už není). Nemaže se.", color = Palette.Sodium)
                        rec != null -> Text("Kopie snímku: na kartě zůstává, půjde stáhnout znovu.", color = Palette.Text)
                        else -> Text("Soubor mimo záznamy appky. Nevratné.", color = Palette.Red)
                    }
                    HoldButton("SMAZAT", { deleteAsk = null; scope.launch { vm.deleteLocalFile(e.path); tick++ } }, enabled = !lastCopy)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { deleteAsk = null }) { Text("Zrušit", color = Palette.ColdText) } },
        )
    }
    moveRec?.let { r ->
        FolderPickerDialog(vm, "Přesunout do složky", "Přesunout sem", { d -> moveRec = null; scope.launch { vm.moveTo(listOf(r), d); tick++ } }) { moveRec = null }
    }
}

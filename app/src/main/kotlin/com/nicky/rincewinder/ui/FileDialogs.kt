package com.nicky.rincewinder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nicky.rincewinder.core.FileMeta
import com.nicky.rincewinder.core.FileRecord
import com.nicky.rincewinder.core.ListQuery
import com.nicky.rincewinder.core.LocalEntry
import com.nicky.rincewinder.core.NamePattern
import com.nicky.rincewinder.core.RejectedFilter
import com.nicky.rincewinder.core.RenameItem
import kotlinx.coroutines.launch

/** Přejmenování vybraných kopií podle vzoru: živý náhled, kolize vidět předem, nic se nepřepíše. */
@Composable
fun RenameDialog(vm: AppViewModel, recs: List<FileRecord>, onClose: () -> Unit) {
    var pattern by remember { mutableStateOf("{date}_{time}_{orig}.{ext}") }
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    val err = NamePattern.validate(pattern)
    val preview by produceState<List<RenameItem>>(emptyList(), pattern, recs) {
        value = if (err == null) vm.renamePreview(recs, pattern) else emptyList()
    }
    val ok = preview.count { it.problem == null && !it.unchanged }
    val bad = preview.filter { it.problem != null }
    AlertDialog(
        onDismissRequest = { if (!working) onClose() }, containerColor = Palette.Flat, shape = Chamfer,
        title = { Text("Přejmenovat ${Format.plural(recs.size, "kopii", "kopie", "kopií")}", fontWeight = FontWeight.Light) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("{orig}.{ext}", "{date}_{orig}.{ext}", "{date}_{time}_{orig}.{ext}", "{dir}_{orig}.{ext}", "{n}_{orig}.{ext}").forEach { p ->
                        Chip(p.removeSuffix(".{ext}"), on = pattern == p) { pattern = p }
                    }
                }
                OutlinedTextField(pattern, { pattern = it }, singleLine = true, label = { Text("Vzor") })
                Text("{orig} jméno · {date} datum · {time} čas · {dir} složka na kartě · {n} pořadí · {ext} přípona", color = Palette.Mute, fontSize = 10.5.sp)
                err?.let { Text(it, color = Palette.Red, fontSize = 12.sp) }
                preview.take(4).forEach { Text("${it.oldName} → ${if (it.unchanged) "beze změny" else it.newName}", color = Palette.Text, fontSize = 12.sp) }
                if (preview.size > 4) Text("… a dalších ${preview.size - 4}", color = Palette.Mute, fontSize = 11.sp)
                bad.take(3).forEach { Text("${it.oldName}: ${it.problem} — vynechán", color = Palette.Sodium, fontSize = 12.sp) }
                Text("Sidecar .xmp se přejmenuje spolu s kopií. Existující soubor se nikdy nepřepíše.", color = Palette.Mute, fontSize = 11.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = ok > 0 && !working, onClick = { working = true; scope.launch { vm.renameByPattern(recs, pattern); onClose() } }) { Text(if (working) "Pracuji…" else "Přejmenovat $ok") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !working) { Text("Zrušit", color = Palette.ColdText) } },
    )
}

/** Výběr složky na Pixelu (přesun, kopie): procházení stromu, nová složka. Karta se tu nemění. */
@Composable
fun FolderPickerDialog(vm: AppViewModel, title: String, confirm: String, onPick: (String) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val root by produceState<String?>(null) { value = vm.localRoot() }
    var current by remember { mutableStateOf<String?>(null) }
    var currentName by remember { mutableStateOf("Pictures/Rincewinder") }
    var parents by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var tick by remember { mutableIntStateOf(0) }
    var newFolder by remember { mutableStateOf(false) }
    LaunchedEffect(root) { if (current == null) current = root }
    val listing by produceState<Result<List<LocalEntry>>?>(null, current, tick) {
        value = null
        value = current?.let { vm.listLocal(it) }
    }
    if (newFolder) TextPromptDialog(
        "Nová složka", "", "Vytvořit", validate = { NamePattern.validName(it) }, onDismiss = { newFolder = false },
        onConfirm = { name -> newFolder = false; scope.launch { vm.mkdirLocal(current, name).onFailure { vm.say("Složka: ${it.message}") }; tick++ } },
    )
    AlertDialog(
        onDismissRequest = onClose, containerColor = Palette.Flat, shape = Chamfer,
        title = { Text(title, fontWeight = FontWeight.Light) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(currentName, color = Palette.SodiumLight, fontSize = 13.sp)
                if (parents.isNotEmpty()) TextButton(onClick = {
                    val (p, n) = parents.last(); parents = parents.dropLast(1); current = p; currentName = n
                }) { Text("↑ nahoru") }
                val l = listing
                when {
                    root == null -> Text("Složka na Pixelu není dostupná", color = Palette.Red)
                    l == null -> Text("Načítám…", color = Palette.Mute)
                    l.isFailure -> Text(l.exceptionOrNull()?.message ?: "chyba", color = Palette.Red)
                    else -> {
                        val dirs = l.getOrThrow().filter { it.isDir }
                        if (dirs.isEmpty()) Text("Žádné podsložky", color = Palette.Mute, fontSize = 12.sp)
                        LazyColumn(Modifier.heightIn(max = 260.dp)) {
                            items(dirs, key = { it.path }) { d ->
                                Text("▸ ${d.name}", color = Palette.Text, modifier = Modifier.fillMaxWidth().clickable {
                                    parents = parents + (current!! to currentName); current = d.path; currentName = d.name
                                }.padding(vertical = 10.dp))
                            }
                        }
                    }
                }
                TextButton(onClick = { newFolder = true }, enabled = current != null) { Text("+ nová složka") }
            }
        },
        confirmButton = { TextButton(onClick = { current?.let(onPick) }, enabled = current != null) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Zrušit", color = Palette.ColdText) } },
    )
}

/**
 * Hodnocení, štítek, klíčová slova a otočení vybraných snímků. Zapisuje se do záznamu a do XMP sidecaru vedle kopie
 * (NAME.xmp); RAW se nikdy nemění a cizí .xmp se nepřepíše.
 */
@Composable
fun MetaDialog(vm: AppViewModel, recs: List<FileRecord>, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var addKeyword by remember { mutableStateOf(false) }
    val withCopy = recs.count { it.localPath != null }
    if (addKeyword) TextPromptDialog(
        "Klíčové slovo", "", "Přidat", validate = { if (it.length > 40) "Nejvýš 40 znaků" else null }, onDismiss = { addKeyword = false },
        onConfirm = { kw -> addKeyword = false; scope.launch { vm.setMeta(recs) { it.copy(keywords = (it.keywords + kw).distinct()) } } },
    )
    AlertDialog(
        onDismissRequest = onClose, containerColor = Palette.Flat, shape = Chamfer,
        title = { Text("Úpravy · ${Format.plural(recs.size, "snímek", "snímky", "snímků")}", fontWeight = FontWeight.Light) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("Hodnocení")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("bez") { scope.launch { vm.setMeta(recs) { it.copy(rating = 0) } } }
                    (1..5).forEach { n -> Chip("★$n") { scope.launch { vm.setMeta(recs) { it.copy(rating = n) } } } }
                    Chip("✕ odmítnout") { scope.launch { vm.setMeta(recs) { it.copy(rating = -1) } } }
                }
                Label("Barevný štítek")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("žádný") { scope.launch { vm.setMeta(recs) { it.copy(label = null) } } }
                    FileMeta.LABELS.forEach { l -> Chip(labelName(l)) { scope.launch { vm.setMeta(recs) { it.copy(label = l) } } } }
                }
                Label("Otočení náhledu")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("↶ 90°") { scope.launch { vm.rotate(recs, 270) } }
                    Chip("↷ 90°") { scope.launch { vm.rotate(recs, 90) } }
                    Chip("podle ARW") { scope.launch { vm.setMeta(recs) { it.copy(orientation = 0) } } }
                }
                Label("Klíčová slova")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("+ přidat") { addKeyword = true }
                    Chip("smazat vše") { scope.launch { vm.setMeta(recs) { it.copy(keywords = emptyList()) } } }
                }
                Text(
                    if (withCopy == recs.size) "XMP se zapíše vedle kopie na Pixelu (NAME.xmp). RAW se nemění."
                    else "${recs.size - withCopy} bez kopie na Pixelu: údaje se uloží a do XMP se zapíšou po stažení (Nastavení → Zapsat XMP).",
                    color = Palette.Mute, fontSize = 11.sp,
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Hotovo") } },
    )
}

/** Smazání kopie na Pixelu: jen kopie, ne poslední (karta už soubor nemá); potvrzení podržením. */
@Composable
fun DeleteLocalDialog(vm: AppViewModel, recs: List<FileRecord>, onClose: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    val preview by produceState<Pair<List<FileRecord>, List<Pair<FileRecord, String>>>?>(null, recs) { value = vm.deleteLocalPreview(recs) }
    val ok = preview?.first ?: emptyList()
    val skipped = preview?.second ?: emptyList()
    AlertDialog(
        onDismissRequest = { if (!working) onClose(false) }, containerColor = Palette.Flat, shape = Chamfer,
        title = { Text("Smazat z Pixelu ${Format.plural(ok.size, "kopii", "kopie", "kopií")}?", fontWeight = FontWeight.Light) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (preview == null) Text("Kontroluji…", color = Palette.Mute)
                else {
                    Text("${Format.bytes(ok.sumOf { it.key.size })} · soubory na kartě zůstávají a půjdou stáhnout znovu.", color = Palette.Text)
                    skipped.take(4).forEach { (r, why) -> Text("${Format.shortName(r.key.name)}: $why — vynechán", color = Palette.Sodium, fontSize = 12.sp) }
                    if (skipped.size > 4) Text("… a dalších ${skipped.size - 4} vynecháno", color = Palette.Sodium, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    HoldButton(if (working) "MAŽU…" else "SMAZAT", { working = true; scope.launch { vm.deleteLocal(ok); onClose(true) } }, enabled = ok.isNotEmpty() && !working)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { onClose(false) }, enabled = !working) { Text("Zrušit", color = Palette.ColdText) } },
    )
}

/** Podrobnější filtr: den, hodnocení, odmítnuté, štítek. Stav a řazení jsou přímo na liště. */
@Composable
fun FilterDialog(query: ListQuery, days: List<Pair<String, Int>>, onApply: (ListQuery) -> Unit, onClose: () -> Unit) {
    var q by remember { mutableStateOf(query) }
    var dayMenu by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose, containerColor = Palette.Flat, shape = Chamfer,
        title = { Text("Filtr", fontWeight = FontWeight.Light) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("Den")
                Row {
                    Chip(q.day ?: "všechny dny", on = q.day != null) { dayMenu = true }
                    DropdownMenu(dayMenu, { dayMenu = false }) {
                        DropdownMenuItem(text = { Text("všechny dny") }, onClick = { q = q.copy(day = null); dayMenu = false })
                        days.take(30).forEach { (d, n) -> DropdownMenuItem(text = { Text("$d · $n") }, onClick = { q = q.copy(day = d); dayMenu = false }) }
                    }
                }
                Label("Hodnocení alespoň")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("vše", on = q.minRating == 0) { q = q.copy(minRating = 0) }
                    (1..5).forEach { n -> Chip("★$n", on = q.minRating == n) { q = q.copy(minRating = n) } }
                }
                Label("Odmítnuté")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("vše", on = q.rejected == RejectedFilter.VSE) { q = q.copy(rejected = RejectedFilter.VSE) }
                    Chip("skrýt", on = q.rejected == RejectedFilter.SKRYT) { q = q.copy(rejected = RejectedFilter.SKRYT) }
                    Chip("jen odmítnuté", on = q.rejected == RejectedFilter.JEN) { q = q.copy(rejected = RejectedFilter.JEN) }
                }
                Label("Štítek")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("vše", on = q.label == null) { q = q.copy(label = null) }
                    FileMeta.LABELS.forEach { l -> Chip(labelName(l), on = q.label == l) { q = q.copy(label = l) } }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onApply(q); onClose() }) { Text("Použít") } },
        dismissButton = { TextButton(onClick = { onApply(q.copy(day = null, minRating = 0, rejected = RejectedFilter.VSE, label = null, text = "")); onClose() }) { Text("Vynulovat", color = Palette.ColdText) } },
    )
}

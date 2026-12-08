package com.nicky.rincewinder.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.nicky.rincewinder.core.DayGroup
import com.nicky.rincewinder.core.FileKey
import com.nicky.rincewinder.core.FileListing
import com.nicky.rincewinder.core.FileRecord
import com.nicky.rincewinder.core.FileState
import com.nicky.rincewinder.core.SortKey
import com.nicky.rincewinder.core.StateFilter
import com.nicky.rincewinder.core.ViewMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.TimeZone

private enum class Section(val label: String) { SNIMKY("Snímky"), KARTA("Karta"), PIXEL("Pixel") }

private enum class PhotoDialog { ACTIONS, DELETE_CARD, DELETE_LOCAL, RENAME, META, MOVE, COPY, FILTER }

/** Soubory: Snímky (stav, výběr, úpravy), Karta (procházení jen pro čtení), Pixel (správce kopií). */
@Composable
fun FilesScreen(vm: AppViewModel, modifier: Modifier) {
    var section by rememberSaveable { mutableStateOf(Section.SNIMKY) }
    Column(modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Header()
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Section.entries.forEach { s -> Chip(s.label, section == s) { section = s } }
            }
        }
        when (section) {
            Section.SNIMKY -> PhotosPane(vm, Modifier.weight(1f))
            Section.KARTA -> CardPane(vm, Modifier.weight(1f))
            Section.PIXEL -> PixelPane(vm, Modifier.weight(1f))
        }
    }
}

/** Klíč položky v líných seznamech: musí jít uložit do Bundle, proto řetězec. */
private fun itemKey(r: FileRecord) = "${r.key.name}|${r.key.size}|${r.key.mtime}"

/** Snímky — mřížka 16:9 (Nicky fotí 1920×1080) nebo seznam; filtr, řazení, seskupení po dnech, hromadný výběr a akce. */
@Composable
private fun PhotosPane(vm: AppViewModel, modifier: Modifier) {
    val records by vm.records.collectAsState()
    val body by vm.body.collectAsState()
    val transfer by vm.transfer.collectAsState()
    val query by vm.query.collectAsState()
    val view by vm.view.collectAsState()
    val scope = rememberCoroutineScope()
    val zone = remember { TimeZone.getDefault() }
    var selected by remember { mutableStateOf(setOf<FileKey>()) }
    var preview by remember { mutableStateOf<FileRecord?>(null) }
    var dialog by remember { mutableStateOf<PhotoDialog?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }

    val shown = remember(records, query) { FileListing.query(records, query, zone) }
    val sel = shown.filter { it.key in selected }
    val total = records.filter { it.state != FileState.NEZNAMY }
    LaunchedEffect(shown) { selected = FileListing.clamp(shown, selected) }
    val filterActive = query.day != null || query.minRating > 0 || query.rejected != com.nicky.rincewinder.core.RejectedFilter.VSE || query.label != null

    fun toggle(r: FileRecord) { selected = if (r.key in selected) selected - r.key else selected + r.key }
    val groups: List<DayGroup> = if (view.groupByDay) FileListing.groupByDay(shown, zone) else listOf(DayGroup("", shown))

    @Composable fun tile(rec: FileRecord) {
        val isSel = rec.key in selected
        val bmp by produceState<Bitmap?>(vm.thumbs.cached(rec.key, rec.orientation), rec.key, rec.orientation) {
            if (value == null && rec.key.name.endsWith(".ARW", ignoreCase = true)) value = vm.thumbs.load(rec.key, rec.cardPath, { vm.client() }, rec.orientation)
        }
        Tile(rec, bmp, isSel, transfer.currentName == rec.key.name, onToggle = { toggle(rec) }, onOpen = { preview = rec })
    }

    @Composable fun dayHeader(g: DayGroup) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${g.day} · ${g.items.size}", color = Palette.SodiumLight, fontSize = 12.sp, letterSpacing = 0.08.em)
            Chip("vybrat den") { selected = FileListing.selectDay(shown, selected, g.day, zone) }
        }
    }

    Column(modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("Snímky", color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.Light)
                Spacer(Modifier.padding(start = 8.dp))
                Text("${shown.size} z ${total.size} · ${Format.bytes(total.sumOf { it.key.size })}", color = Palette.Mute, fontSize = 12.sp, modifier = Modifier.padding(bottom = 2.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StateFilter.entries.forEach { f ->
                    val n = if (f == StateFilter.NOVE) records.count { it.isNew } else null
                    Chip(f.label + (n?.let { " $it" } ?: ""), query.state == f) { vm.setQuery(query.copy(state = f)); selected = emptySet() }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box {
                    Chip("⇅ ${query.sort.label} ${if (query.descending) "↓" else "↑"}") { sortMenu = true }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        SortKey.entries.forEach { k ->
                            DropdownMenuItem(
                                text = { Text(k.label + if (k == query.sort) (if (query.descending) "  ↓" else "  ↑") else "") },
                                onClick = {
                                    vm.setQuery(if (k == query.sort) query.copy(descending = !query.descending) else query.copy(sort = k, descending = k == SortKey.CAS || k == SortKey.HODNOCENI || k == SortKey.VELIKOST))
                                    sortMenu = false
                                },
                            )
                        }
                    }
                }
                Chip(if (view.mode == ViewMode.SEZNAM) "☰ seznam" else "▦ mřížka ${view.columns}") {
                    vm.setView(when {
                        view.mode == ViewMode.SEZNAM -> view.copy(mode = ViewMode.MRIZKA, columns = 2)
                        view.columns == 2 -> view.copy(columns = 3)
                        else -> view.copy(mode = ViewMode.SEZNAM)
                    })
                }
                Chip("po dnech", view.groupByDay) { vm.setView(view.copy(groupByDay = !view.groupByDay)) }
                Chip("hledat", query.text.isNotBlank() || searchOpen) { searchOpen = !searchOpen; if (!searchOpen) vm.setQuery(query.copy(text = "")) }
                Chip("filtr" + if (filterActive) " ●" else "", filterActive) { dialog = PhotoDialog.FILTER }
            }
            if (searchOpen) OutlinedTextField(query.text, { vm.setQuery(query.copy(text = it)) }, singleLine = true, label = { Text("Hledat v názvu") }, modifier = Modifier.fillMaxWidth())
            Text("○ na kartě · ◔ stahuje se · ✓ staženo · ✓✓ ověřeno · ! chyba · ★ hodnocení", color = Palette.Mute, fontSize = 10.5.sp)
        }

        if (selected.isNotEmpty()) Row(
            Modifier.fillMaxWidth().background(Palette.Flat).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Vybráno ${sel.size}", color = Palette.SodiumLight, fontSize = 12.sp)
            Chip("vše") { selected = FileListing.selectAll(shown) }
            Chip("opak") { selected = FileListing.invert(shown, selected) }
            Chip("zrušit") { selected = emptySet() }
            Chip("akce ▾", on = true) { dialog = PhotoDialog.ACTIONS }
        }

        Box(Modifier.weight(1f)) {
            if (shown.isEmpty()) Text(
                if (records.isEmpty()) "Zatím nic. Připoj tělo (Domů) a načte se výpis karty." else "Filtru nic neodpovídá.",
                color = Palette.Mute, modifier = Modifier.padding(16.dp),
            )
            else if (view.mode == ViewMode.MRIZKA) LazyVerticalGrid(
                GridCells.Fixed(view.columns), Modifier.fillMaxSize().padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                groups.forEach { g ->
                    if (view.groupByDay) item(key = "h_${g.day}", span = { GridItemSpan(maxLineSpan) }) { dayHeader(g) }
                    items(g.items, key = { itemKey(it) }) { rec -> tile(rec) }
                }
            } else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
                groups.forEach { g ->
                    if (view.groupByDay) item(key = "h_${g.day}") { dayHeader(g) }
                    items(g.items, key = { itemKey(it) }) { rec ->
                        ListRow(rec, rec.key in selected, transfer.currentName == rec.key.name, onToggle = { toggle(rec) }, onOpen = { preview = rec })
                    }
                }
            }
        }

        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (shown.isNotEmpty()) Text("Klepnutí = náhled · podržení nebo kroužek = výběr", color = Palette.Mute, fontSize = 10.5.sp, modifier = Modifier.padding(bottom = 6.dp))
            if (query.state == StateFilter.STAZENE) {
                val n = sel.count { it.isDeletable }
                CantileverButton(
                    "SMAZAT Z KARTY ($n ${Format.word(n, "ověřený", "ověřené", "ověřených")})", { dialog = PhotoDialog.DELETE_CARD },
                    enabled = n > 0 && body.status != null, color = Palette.Red, onColor = Color(0xFF2A0804), under = Color(0xFF5A1A12),
                )
            } else {
                val newSel = sel.filter { it.isNew }
                CantileverButton(
                    "STÁHNOUT VYBRANÉ (${newSel.size} · ${Format.bytes(newSel.sumOf { it.key.size - it.bytesDone })})",
                    { vm.downloadSelected(newSel.map { it.key }); selected = emptySet() },
                    enabled = newSel.isNotEmpty() && body.status != null && !transfer.running,
                )
            }
        }
    }

    preview?.let { p ->
        val live = records.firstOrNull { it.key == p.key } ?: p
        PreviewDialog(vm, live, onEdit = { selected = setOf(live.key); preview = null; dialog = PhotoDialog.META }, onClose = { preview = null })
    }
    val busyLocal = transfer.running
    when (dialog) {
        PhotoDialog.ACTIONS -> AlertDialog(
            onDismissRequest = { dialog = null }, containerColor = Palette.Flat, shape = Chamfer,
            title = { Text("Vybráno ${Format.plural(sel.size, "snímek", "snímky", "snímků")}", fontWeight = FontWeight.Light) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val newSel = sel.filter { it.isNew }
                    GhostButton("Stáhnout nové (${newSel.size})", { vm.downloadSelected(newSel.map { it.key }); selected = emptySet(); dialog = null }, enabled = newSel.isNotEmpty() && body.status != null && !transfer.running)
                    GhostButton("Ověřit MD5 (${sel.count { it.state == FileState.STAZENO }})", { scope.launch { vm.verifySelected(sel) }; dialog = null }, enabled = sel.any { it.state == FileState.STAZENO } && body.status != null)
                    GhostButton("Hodnocení, štítek, otočení…", { dialog = PhotoDialog.META })
                    GhostButton("Přejmenovat podle vzoru…", { dialog = PhotoDialog.RENAME }, enabled = !busyLocal && sel.any { it.localPath != null })
                    GhostButton("Přesunout do složky na Pixelu…", { dialog = PhotoDialog.MOVE }, enabled = !busyLocal && sel.any { it.localPath != null })
                    GhostButton("Kopírovat do složky na Pixelu…", { dialog = PhotoDialog.COPY }, enabled = !busyLocal && sel.any { it.localPath != null })
                    GhostButton("Smazat kopii z Pixelu…", { dialog = PhotoDialog.DELETE_LOCAL }, enabled = !busyLocal && sel.any { it.localPath != null }, color = Palette.Sodium)
                    GhostButton("Smazat z karty (${sel.count { it.isDeletable }} ověřených)…", { dialog = PhotoDialog.DELETE_CARD }, enabled = sel.any { it.isDeletable } && body.status != null && !busyLocal, color = Palette.Red)
                    if (busyLocal) Text("Probíhá přenos: úpravy kopií na Pixelu počkají.", color = Palette.Mute, fontSize = 11.sp)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Zavřít", color = Palette.ColdText) } },
        )
        PhotoDialog.DELETE_CARD -> DeleteDialog(vm, sel, onClose = { ok -> dialog = null; if (ok) selected = emptySet() })
        PhotoDialog.DELETE_LOCAL -> DeleteLocalDialog(vm, sel) { ok -> dialog = null; if (ok) selected = emptySet() }
        PhotoDialog.RENAME -> RenameDialog(vm, sel.filter { it.localPath != null }) { dialog = null }
        PhotoDialog.META -> MetaDialog(vm, sel) { dialog = null }
        PhotoDialog.MOVE -> FolderPickerDialog(vm, "Přesunout do složky", "Přesunout sem", { d -> val s = sel; dialog = null; scope.launch { vm.moveTo(s, d) } }) { dialog = null }
        PhotoDialog.COPY -> FolderPickerDialog(vm, "Kopírovat do složky", "Kopírovat sem", { d -> val s = sel; dialog = null; scope.launch { vm.copyTo(s, d) } }) { dialog = null }
        PhotoDialog.FILTER -> FilterDialog(query, FileListing.days(total, zone), { vm.setQuery(it); selected = emptySet() }) { dialog = null }
        null -> {}
    }
}

@Composable
private fun Tile(rec: FileRecord, bmp: Bitmap?, selected: Boolean, active: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    val dim = rec.state == FileState.SMAZANO_Z_KARTY || rec.rating < 0
    Box(
        Modifier.aspectRatio(16f / 9f)
            .border(if (selected) 3.dp else 0.dp, if (selected) Palette.Sodium else Color.Transparent)
            .recessed().padding(5.dp)
            .pointerInput(rec.key) { detectTapGestures(onTap = { onOpen() }, onLongPress = { onToggle() }) }
            .alpha(if (dim) 0.45f else 1f),
    ) {
        Box(Modifier.fillMaxSize().background(Palette.ConcreteDark).innerShade()) {
            if (bmp != null) {
                // na výšku focené (po otočení) se nevejdou do 16:9 — celé, s tmavými pruhy po stranách
                val portrait = bmp.height > bmp.width
                Image(bmp.asImageBitmap(), rec.key.name, Modifier.fillMaxSize(), contentScale = if (portrait) ContentScale.Fit else ContentScale.Crop)
            } else if (!rec.key.name.endsWith(".ARW", ignoreCase = true)) {
                Text(rec.key.name.substringAfterLast('.').uppercase(), Modifier.align(Alignment.Center), color = Palette.Mute, fontWeight = FontWeight.Bold)
            }
        }
        SelectDot(selected, Modifier.align(Alignment.TopStart).padding(5.dp).clickable(onClick = onToggle))
        val (badge, color) = stateBadge(rec, active)
        if (badge.isNotEmpty()) Text(
            badge, Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 5.dp, vertical = 1.dp),
            color = color, fontWeight = FontWeight.Black, fontSize = 12.sp,
        )
        MetaBadge(rec, Modifier.align(Alignment.BottomEnd).padding(bottom = 22.dp, end = 4.dp))
        Text(
            "${Format.shortName(rec.key.name)} · ${Format.tileTime(rec.key.mtime)}",
            Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 3.dp),
            color = Palette.Text, fontSize = 10.sp, letterSpacing = 0.06.em,
        )
    }
}

private fun stateBadge(rec: FileRecord, active: Boolean): Pair<String, Color> = when (rec.state) {
    FileState.NA_KARTE, FileState.STARE -> "" to Palette.Text
    FileState.STAHUJE_SE -> (if (active) "◔ ${(rec.bytesDone * 100 / maxOf(1, rec.key.size))} %" else "◔") to Palette.SodiumLight
    FileState.STAZENO -> "✓" to Palette.Text
    FileState.OVERENO -> "✓✓" to Palette.Teal
    FileState.SMAZANO_Z_KARTY -> "✓" to Palette.Mute
    FileState.CHYBA, FileState.LOKALNE_CHYBI -> "!" to Palette.Red
    FileState.NEZNAMY -> "?" to Palette.Mute
}

/** Řádek seznamu: kroužek výběru, název, čas · velikost · stav, odznak hodnocení. */
@Composable
private fun ListRow(rec: FileRecord, selected: Boolean, active: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    val (badge, color) = stateBadge(rec, active)
    Row(
        Modifier.fillMaxWidth().background(if (selected) Palette.Sodium.copy(alpha = 0.14f) else Color.Transparent)
            .pointerInput(rec.key) { detectTapGestures(onTap = { onOpen() }, onLongPress = { onToggle() }) }
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectDot(selected, Modifier.clickable(onClick = onToggle))
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(rec.key.name, color = Palette.Text, fontSize = 14.sp)
            Text("${Format.dateTime(rec.key.mtime)} · ${Format.bytes(rec.key.size)} · ${Format.stateName(rec.state)}", color = Palette.Mute, fontSize = 11.sp)
        }
        MetaBadge(rec)
        if (badge.isNotEmpty()) Text(badge, Modifier.padding(start = 8.dp), color = color, fontWeight = FontWeight.Black, fontSize = 13.sp)
    }
}

@Composable
private fun PreviewDialog(vm: AppViewModel, rec: FileRecord, onEdit: () -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val big by produceState<Bitmap?>(vm.thumbs.cached(rec.key, rec.orientation), rec.key, rec.orientation) {
        if (rec.key.name.endsWith(".ARW", ignoreCase = true)) vm.client()?.let { c -> vm.thumbs.full(rec.key, rec.cardPath, c, rec.orientation)?.let { value = it } }
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Palette.Flat, shape = Chamfer,
        title = { Text(rec.key.name, fontWeight = FontWeight.Light) },
        text = {
            Column {
                big?.let { Image(it.asImageBitmap(), rec.key.name, Modifier.fillMaxWidth().recessed().padding(4.dp), contentScale = ContentScale.FillWidth) }
                Spacer(Modifier.height(10.dp))
                Text("${Format.dateTime(rec.key.mtime)} · ${Format.bytes(rec.key.size)}", color = Palette.Text)
                Text(Format.stateName(rec.state), color = if (rec.state == FileState.OVERENO) Palette.Teal else Palette.Mute)
                if (rec.rating != 0 || rec.label != null || rec.keywords.isNotEmpty()) {
                    Text(
                        listOfNotNull(
                            starsText(rec.rating).ifEmpty { null }, rec.label?.let { labelName(it) },
                            rec.keywords.takeIf { it.isNotEmpty() }?.joinToString(", "),
                        ).joinToString(" · "),
                        color = Palette.SodiumLight, fontSize = 12.sp,
                    )
                }
                rec.localPath?.let { Format.folderOf(it)?.let { f -> Text("kopie: $f", color = Palette.Mute, fontSize = 11.sp) } }
                rec.errorReason?.let { Text(it, color = Palette.Red) }
                rec.md5Agent?.let { Text("MD5 $it", fontSize = 10.sp, color = Palette.Mute) }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = onEdit) { Text("Úpravy") }
                when (rec.state) {
                    FileState.STAZENO -> TextButton(onClick = { scope.launch { vm.verifyMd5(rec); onClose() } }) { Text("Ověřit MD5") }
                    FileState.OVERENO -> Text("ověřeno ✓✓", color = Palette.Teal, modifier = Modifier.padding(12.dp))
                    else -> if (rec.isNew) TextButton(onClick = { vm.downloadSelected(listOf(rec.key)); onClose() }) { Text("Stáhnout") }
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Zavřít", color = Palette.ColdText) } },
    )
}

/**
 * Mazání z karty: jen ověřené s lokální kopií; MD5 kopie se před každým `rm` znovu spočítá (R‑01).
 * Potvrzení podržením 1,5 s (červená výplň v betonové spáře); žádné Undo.
 */
@Composable
private fun DeleteDialog(vm: AppViewModel, selected: List<FileRecord>, onClose: (Boolean) -> Unit) {
    var preview by remember { mutableStateOf<Pair<List<FileRecord>, List<Pair<FileRecord, String>>>?>(null) }
    var holding by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var working by remember { mutableStateOf(false) }
    LaunchedEffect(selected) { preview = vm.deletePreview(selected) }
    LaunchedEffect(holding) {
        if (holding) {
            val start = System.currentTimeMillis()
            while (holding && progress < 1f) { progress = (System.currentTimeMillis() - start) / 1500f; delay(30) }
            if (holding && progress >= 1f && !working) {
                working = true
                val out = vm.deleteFromCard(preview?.first ?: emptyList())
                if (out != null) vm.say("${Format.plural(out.deleted.size, "soubor smazán", "soubory smazány", "souborů smazáno")} z karty" +
                    (if (out.changedOnCard.isNotEmpty()) ", ${out.changedOnCard.size} změněno na kartě (nesmazáno)" else "") +
                    (if (out.skipped.isNotEmpty()) ", ${out.skipped.size} vynecháno" else ""))
                onClose(out != null)
            }
        } else progress = 0f
    }
    val ok = preview?.first ?: emptyList()
    val skipped = preview?.second ?: emptyList()
    val folder = ok.firstNotNullOfOrNull { Format.folderOf(it.localPath) }
    AlertDialog(
        onDismissRequest = { if (!working) onClose(false) },
        containerColor = Palette.Flat, shape = Chamfer,
        title = { Text("Smazat z karty ${Format.plural(ok.size, "soubor", "soubory", "souborů")}?", fontWeight = FontWeight.Light) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (preview == null) Text("Kontroluji kopie na Pixelu…", color = Palette.Mute)
                else {
                    Text("${Format.bytes(ok.sumOf { it.key.size })} · ${Format.word(ok.size, "stažen a ověřen", "staženy a ověřeny", "staženo a ověřeno")} podle MD5", color = Palette.Text)
                    folder?.let { Text("kopie na Pixelu: $it", color = Palette.Mute, fontSize = 12.sp) }
                    skipped.take(5).forEach { (r, why) -> Text("${Format.shortName(r.key.name)}: $why — vynechán", color = Palette.Sodium, fontSize = 12.sp) }
                    if (skipped.size > 5) Text("… a dalších ${skipped.size - 5} vynecháno", color = Palette.Sodium, fontSize = 12.sp)
                    Text("Před smazáním se znovu spočítá MD5 kopie. Nevratné, z karty nejde vrátit.", color = Palette.Red, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.fillMaxWidth().height(56.dp).background(Palette.ConcreteDark)
                            .drawBehind { drawRect(Palette.Red, size = Size(size.width * progress.coerceIn(0f, 1f), size.height)) }
                            .border(1.dp, Palette.Red.copy(alpha = 0.6f))
                            .pointerInput(ok) { detectTapGestures(onPress = { holding = true; tryAwaitRelease(); holding = false }) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (working) "MAŽU…" else "PODRŽ 1,5 s", color = Palette.Text, letterSpacing = 0.2.em, fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { onClose(false) }, enabled = !working) { Text("Zrušit", color = Palette.ColdText) } },
    )
}

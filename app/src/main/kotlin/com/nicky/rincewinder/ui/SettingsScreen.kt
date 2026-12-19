package com.nicky.rincewinder.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nicky.rincewinder.core.NamePattern
import com.nicky.rincewinder.core.SettingsRules
import com.nicky.rincewinder.core.SortKey
import com.nicky.rincewinder.core.StateFilter
import com.nicky.rincewinder.core.ViewMode
import kotlinx.coroutines.launch

/** Zápis do těla čeká na výslovné potvrzení; [run] se spustí až po klepnutí. */
private class BodyWrite(val title: String, val detail: String, val run: suspend () -> String)

/**
 * Nastavení z telefonu: stahování, zobrazení souborů, metadata, a (jen s Agentem 0.3+ a klíčem z QR) hodiny a
 * auto power‑off těla. Zápis do těla se nikdy nespustí bez potvrzovacího dialogu.
 */
@Composable
fun SettingsScreen(vm: AppViewModel, modifier: Modifier, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val body by vm.body.collectAsState()
    val view by vm.view.collectAsState()
    val query by vm.query.collectAsState()
    var ver by remember { mutableIntStateOf(0) } // Prefs nejsou Compose stav: po změně se obrazovka překreslí
    var patternDialog by remember { mutableStateOf(false) }
    var write by remember { mutableStateOf<BodyWrite?>(null) }
    val prefs = vm.prefs
    @Suppress("UNUSED_EXPRESSION") ver

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Header()
            Chip("zavřít", onClick = onClose)
        }
        Text("Nastavení", color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.Light)

        Section("Vzhled") {
            Label("Paleta")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("NOC", !Palette.day) { Palette.day = false; prefs.dayHiCon = false }
                Chip("DAY:HI-CON", Palette.day) { Palette.day = true; prefs.dayHiCon = true }
            }
            Text("NOC: jantar na matné černé, šetří oči a noční vidění. DAY:HI-CON: bílá a ledový azur pro přímé slunce.", color = Palette.Mute, fontSize = 11.sp)
        }

        Section("Stahování") {
            Label("Souběžné přenosy")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (1..SettingsRules.MAX_PARALLEL).forEach { n -> Chip("$n", prefs.parallel == n) { prefs.parallel = n; ver++ } }
            }
            Text("2 je změřené nastavení. Víc by karta těla (FuFsys) nemusela unést.", color = Palette.Mute, fontSize = 11.sp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("Sledovat i JPG", color = Palette.Text)
                    Text("JPG nemá náhled z karty, jen název a velikost. ARW se sleduje vždy.", color = Palette.Mute, fontSize = 11.sp)
                }
                Switch(prefs.syncJpg, { prefs.syncJpg = it; ver++; vm.refresh() })
            }
            Label("Jméno kopie na Pixelu")
            Text(prefs.namePattern, color = Palette.SodiumLight)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("změnit vzor") { patternDialog = true }
                Chip("výchozí (jméno z karty)", prefs.namePattern == NamePattern.DEFAULT) { prefs.namePattern = NamePattern.DEFAULT; ver++ }
            }
            Text("Platí pro nově stažené soubory. Při shodě jmen se přidá složka z karty, nic se nepřepíše.", color = Palette.Mute, fontSize = 11.sp)
            Text("Ověření MD5 je vždy zapnuté: bez něj by nešlo mazat z karty.", color = Palette.Mute, fontSize = 11.sp)
        }

        Section("Zobrazení souborů") {
            Label("Výchozí filtr")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StateFilter.entries.forEach { f -> Chip(f.label, prefs.defaultFilter == f) { prefs.defaultFilter = f; vm.setQuery(query.copy(state = f)); ver++ } }
            }
            Label("Řazení")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SortKey.entries.forEach { k -> Chip(k.label, query.sort == k) { vm.setQuery(query.copy(sort = k)) } }
                Chip(if (query.descending) "sestupně ↓" else "vzestupně ↑") { vm.setQuery(query.copy(descending = !query.descending)) }
            }
            Label("Zobrazení")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("mřížka 2", view.mode == ViewMode.MRIZKA && view.columns == 2) { vm.setView(view.copy(mode = ViewMode.MRIZKA, columns = 2)) }
                Chip("mřížka 3", view.mode == ViewMode.MRIZKA && view.columns == 3) { vm.setView(view.copy(mode = ViewMode.MRIZKA, columns = 3)) }
                Chip("mřížka 4", view.mode == ViewMode.MRIZKA && view.columns == 4) { vm.setView(view.copy(mode = ViewMode.MRIZKA, columns = 4)) }
                Chip("seznam", view.mode == ViewMode.SEZNAM) { vm.setView(view.copy(mode = ViewMode.SEZNAM)) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Seskupit po dnech", color = Palette.Text)
                Switch(view.groupByDay, { vm.setView(view.copy(groupByDay = it)) })
            }
        }

        Section("Metadata") {
            Text("Hodnocení, štítky, klíčová slova a otočení se zapisují do XMP vedle kopie (NAME.xmp). RAW se nemění, cizí .xmp se nepřepisuje.", color = Palette.Mute, fontSize = 11.sp)
            GhostButton("Zapsat XMP ke všem kopiím s úpravami", { scope.launch { vm.syncSidecars() } })
        }

        LensesSection(vm)

        val st = body.status
        Section("Tělo (Agent)") {
            val caps = st?.caps.orEmpty()
            when {
                st == null -> Text("Tělo není připojené. Nastavení těla jde jen přes běžícího Agenta.", color = Palette.Mute)
                prefs.agentKey == null -> Text("Chybí klíč z QR (Domů → Skenovat QR z displeje Agenta). Bez něj Agent nic nezapisuje.", color = Palette.Sodium)
                caps.isEmpty() -> Text("Agent ${st.agentVersion ?: "?"} neumí nastavovat tělo (potřebuje 0.3 a novější). Nasazení nové verze Agenta je instalace do těla a dělá se jen na tvůj pokyn.", color = Palette.Mute)
                else -> {
                    if ("settime" in caps) {
                        Label("Hodiny")
                        GhostButton("Nastavit hodiny těla podle telefonu", {
                            write = BodyWrite("Nastavit hodiny těla?", "Zapíše aktuální čas telefonu do těla (Sony API). Tělo si čas samo srovná i po připojení k síti; jde to změnit zpět.") { vm.setBodyClock() }
                        })
                    }
                    if ("autopoweroff" in caps) {
                        Label("Automatické vypnutí")
                        val choices = st.autoPowerOffChoices
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            choices.forEach { v ->
                                Chip(SettingsRules.autoPowerOffLabel(v)) {
                                    write = BodyWrite("Nastavit auto vypnutí na $v?", "Změní čas, po kterém se tělo samo vypne (Sony API, hodnota z nabídky těla). Jednotky Sony API nejsou doložené. Jde to vrátit v menu těla.") { vm.setBodyAutoPowerOff(v) }
                                }
                            }
                        }
                    }
                }
            }
        }

        Section("Složka a systém") {
            Text(Format.folderOf(prefs.treeUri?.let { "$it/document/" + android.net.Uri.parse(it).lastPathSegment.orEmpty() }) ?: (prefs.treeUri?.let { "vybraná" } ?: "nevybraná"), color = Palette.Text, fontSize = 12.sp)
            GhostButton("Nastavení aplikace v Androidu (oprávnění, notifikace)", { openAppSettings(ctx) })
        }
    }

    if (patternDialog) TextPromptDialog(
        "Vzor jména kopie", prefs.namePattern, "Uložit",
        hint = "{orig} {ext} {date} {time} {dir}, např. {date}_{orig}.{ext}",
        validate = { SettingsRules.downloadPatternError(it) }, onDismiss = { patternDialog = false },
    ) { p -> prefs.namePattern = p; ver++; patternDialog = false }

    write?.let { w ->
        AlertDialog(
            onDismissRequest = { write = null }, containerColor = Palette.Flat, shape = Chamfer,
            title = { Text(w.title, fontWeight = FontWeight.Light) },
            text = { Text(w.detail, color = Palette.Text) },
            confirmButton = { TextButton(onClick = { write = null; scope.launch { vm.say(w.run()) } }) { Text("Zapsat do těla") } },
            dismissButton = { TextButton(onClick = { write = null }) { Text("Zrušit", color = Palette.ColdText) } },
        )
    }
}

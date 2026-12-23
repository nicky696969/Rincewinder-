package com.nicky.rincewinder.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nicky.rincewinder.App
import com.nicky.rincewinder.body.AdbOps
import com.nicky.rincewinder.body.ApkStage
import com.nicky.rincewinder.body.GhRelease
import com.nicky.rincewinder.body.StagedApk
import com.nicky.rincewinder.body.BodyState
import com.nicky.rincewinder.core.AgentClient
import com.nicky.rincewinder.core.BodyApp
import com.nicky.rincewinder.core.BodyLink
import com.nicky.rincewinder.core.DeleteFlow
import com.nicky.rincewinder.core.DeleteOutcome
import com.nicky.rincewinder.core.FileKey
import com.nicky.rincewinder.core.FileRecord
import com.nicky.rincewinder.core.BrowseItem
import com.nicky.rincewinder.core.CardBrowser
import com.nicky.rincewinder.core.FileMeta
import com.nicky.rincewinder.core.retryWhileBusy
import com.nicky.rincewinder.core.FirstPairing
import com.nicky.rincewinder.core.ListQuery
import com.nicky.rincewinder.core.LocalEntry
import com.nicky.rincewinder.core.LocalOps
import com.nicky.rincewinder.core.LsEntry
import com.nicky.rincewinder.core.OpOutcome
import com.nicky.rincewinder.core.RenameItem
import com.nicky.rincewinder.core.SortKey
import com.nicky.rincewinder.core.ViewMode
import com.nicky.rincewinder.core.PmParse
import com.nicky.rincewinder.core.QrPairing
import com.nicky.rincewinder.core.lsCard
import com.nicky.rincewinder.core.Reconciler
import com.nicky.rincewinder.data.SafLocalFiles
import com.nicky.rincewinder.sync.SyncService
import com.nicky.rincewinder.sync.TransferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

/** Jeden držák stavu pro všechny obrazovky; vše síťové mimo hlavní vlákno. */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val a = App.of(app)
    val prefs get() = a.prefs
    val store get() = a.store
    val thumbs = Thumbs(app)

    private val _body = MutableStateFlow(BodyState())
    val body: StateFlow<BodyState> get() = _body
    val records: StateFlow<List<FileRecord>> get() = store.records
    val transfer: StateFlow<TransferState> get() = SyncService.state

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> get() = _toast
    fun toastShown() { _toast.value = null }
    /** Hláška pro uživatele; každá jde i do historie akcí a chyb (Diagnostika). */
    fun say(msg: String) { _toast.value = msg; a.history.add(com.nicky.rincewinder.core.History.classify(msg), msg) }
    val history get() = a.history

    /** Volba při prvním spárování čeká na uživatele (UX_WIREFRAMES §10). */
    private val _firstPairingAsk = MutableStateFlow<Pair<Int, Long>?>(null)
    val firstPairingAsk: StateFlow<Pair<Int, Long>?> get() = _firstPairingAsk
    private var pendingLs: List<com.nicky.rincewinder.core.LsEntry>? = null

    fun client(): AgentClient? = _body.value.host?.takeIf { _body.value.status != null }?.let { a.finder.client(it) }

    fun refresh() {
        if (_body.value.searching) return
        _body.value = _body.value.copy(searching = true)
        viewModelScope.launch {
            val s = a.finder.find()
            val before = _body.value
            _body.value = s.copy(searching = false)
            if (before.link != s.link || before.host != s.host)
                a.history.add(com.nicky.rincewinder.core.HistoryKind.SPOJENI, "${s.link.name} ${s.host ?: ""} ${s.status?.agentVersion?.let { "Agent $it" } ?: ""}".trim())
            if (s.status != null) listCard(s.host!!)
        }
    }

    /** Spáruje z QR: uloží host, mac a klíč, pak rovnou zjistí stav. */
    fun pairFromQr(text: String): Boolean {
        val q = QrPairing.parse(text) ?: return false
        prefs.lastIp = q.host
        q.mac?.let { prefs.bodyMac = it }
        q.key?.let { prefs.agentKey = it }
        refresh()
        return true
    }

    fun setManualIp(ip: String) { prefs.lastIp = ip.trim(); refresh() }

    private suspend fun listCard(host: String) {
        val ls = withContext(Dispatchers.IO) { runCatching { a.finder.client(host).lsCard() }.getOrNull() } ?: return
        if (!prefs.firstPairingDone && store.isEmpty()) {
            val arw = ls.filter { it.matches(prefs.fileTypes) }
            pendingLs = ls
            _firstPairingAsk.value = arw.size to arw.sumOf { it.size }
            return
        }
        withContext(Dispatchers.IO) { Reconciler(store, prefs.fileTypes).reconcile(ls, System.currentTimeMillis()) }
    }

    fun answerFirstPairing(choice: FirstPairing) {
        val ls = pendingLs ?: return
        _firstPairingAsk.value = null
        prefs.firstPairingDone = true
        viewModelScope.launch(Dispatchers.IO) {
            val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            Reconciler(store, prefs.fileTypes).reconcile(ls, System.currentTimeMillis(), choice, today)
        }
    }

    fun downloadNew() = SyncService.start(getApplication())
    fun downloadSelected(keys: Collection<FileKey>) = SyncService.start(getApplication(), keys)
    fun pauseTransfer() = SyncService.pause(getApplication())

    /** Jen soubory od dneška (UX_WIREFRAMES §10, velký počet). */
    fun downloadToday() {
        val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
        SyncService.start(getApplication(), store.all().filter { it.isNew && it.key.mtime >= today }.map { it.key })
    }

    private fun localFiles(): SafLocalFiles? = prefs.treeUri?.let { runCatching { SafLocalFiles(getApplication(), android.net.Uri.parse(it)) }.getOrNull() }

    /** Náhled mazání pro dialog: (smazatelné, vynechané s důvodem). */
    suspend fun deletePreview(selected: Collection<FileRecord>): Pair<List<FileRecord>, List<Pair<FileRecord, String>>> =
        withContext(Dispatchers.IO) {
            val c = client() ?: return@withContext emptyList<FileRecord>() to selected.map { it to "tělo nedostupné" }
            val l = localFiles() ?: return@withContext emptyList<FileRecord>() to selected.map { it to "složka nedostupná" }
            DeleteFlow(c, store, l).preview(selected)
        }

    suspend fun deleteFromCard(selected: Collection<FileRecord>): DeleteOutcome? = withContext(Dispatchers.IO) {
        val c = client() ?: return@withContext null
        val l = localFiles() ?: return@withContext null
        runCatching { DeleteFlow(c, store, l).delete(selected) }.getOrElse { e -> say("Mazání selhalo: ${e.message}"); null }
    }

    suspend fun verifyMd5(rec: FileRecord) = withContext(Dispatchers.IO) {
        val c = client() ?: return@withContext
        val l = localFiles() ?: return@withContext
        val path = rec.localPath ?: return@withContext
        runCatching {
            val agentMd5 = retryWhileBusy { c.md5(rec.cardPath) }; val localMd5 = l.md5(path)
            val same = agentMd5 == localMd5
            store.update(rec.key) { it.copy(state = if (same) com.nicky.rincewinder.core.FileState.OVERENO else com.nicky.rincewinder.core.FileState.CHYBA, md5Agent = agentMd5, md5Local = localMd5, errorReason = if (same) null else "MD5 nesedí") }
        }.onFailure { say("Ověření selhalo: ${it.message}") }
    }

    // --- Správce souborů (docs/NAVRH_F6) ---

    /** Zobrazení seznamu snímků; ukládá se do Prefs, aby přežilo restart. */
    data class ViewSettings(val mode: ViewMode, val columns: Int, val groupByDay: Boolean)

    private val _view = MutableStateFlow(ViewSettings(prefs.viewMode, prefs.gridColumns, prefs.groupByDay))
    val view: StateFlow<ViewSettings> get() = _view
    fun setView(v: ViewSettings) {
        prefs.viewMode = v.mode; prefs.gridColumns = v.columns; prefs.groupByDay = v.groupByDay
        _view.value = ViewSettings(prefs.viewMode, prefs.gridColumns, prefs.groupByDay)
    }

    private val _query = MutableStateFlow(prefs.defaultQuery())
    val query: StateFlow<ListQuery> get() = _query
    fun setQuery(q: ListQuery) {
        prefs.sortKey = q.sort; prefs.sortDescending = q.descending
        _query.value = q
    }

    /** Operace nad kopiemi na Pixelu; chyba přístupu ke složce se ohlásí a vrátí null. */
    private suspend fun <T> localOp(label: String, block: (LocalOps, SafLocalFiles) -> T): T? = withContext(Dispatchers.IO) {
        val l = localFiles() ?: run { say("Složka na Pixelu není dostupná — vyber ji znovu"); return@withContext null }
        runCatching { block(LocalOps(store, l), l) }.getOrElse { e -> say("$label selhalo: ${e.message}"); null }
    }

    /** Shrnutí výsledku pro hlášku: „3 hotovo, 1 nešlo: důvod“. */
    fun summarize(label: String, o: OpOutcome): String {
        val parts = ArrayList<String>()
        parts += "$label: ${o.done.size} hotovo"
        if (o.failed.isNotEmpty()) parts += "${o.failed.size} nešlo (${o.failed.first().second}${if (o.failed.size > 1) ", …" else ""})"
        if (o.warnings.isNotEmpty()) parts += o.warnings.first()
        return parts.joinToString(" · ")
    }

    suspend fun renamePreview(recs: List<FileRecord>, pattern: String): List<RenameItem> =
        localOp("Náhled přejmenování") { ops, _ -> ops.previewRename(recs, pattern) } ?: emptyList()

    suspend fun renameByPattern(recs: List<FileRecord>, pattern: String) {
        localOp("Přejmenování") { ops, _ -> ops.renameByPattern(recs, pattern) }?.let { say(summarize("Přejmenováno", it)) }
    }

    suspend fun renameOne(rec: FileRecord, newName: String) {
        localOp("Přejmenování") { ops, _ -> ops.renameOne(rec, newName) }?.let { say(summarize("Přejmenováno", it)) }
    }

    suspend fun moveTo(recs: List<FileRecord>, destDir: String) {
        localOp("Přesun") { ops, _ -> ops.move(recs, destDir) }?.let { say(summarize("Přesunuto", it)) }
    }

    suspend fun copyTo(recs: List<FileRecord>, destDir: String) {
        localOp("Kopírování") { ops, _ -> ops.copy(recs, destDir) }?.let { say(summarize("Zkopírováno", it)) }
    }

    /**
     * Které záznamy jsou TEĎ na kartě (jméno + velikost v jejich složce). Uložený stav může být starý: karta mohla být
     * mezitím naformátovaná ve foťáku (revize 19. 12.). null = tělo nepřipojené, nejde ověřit.
     */
    private suspend fun onCardNow(recs: List<FileRecord>): Set<String>? = withContext(Dispatchers.IO) {
        val c = client() ?: return@withContext null
        runCatching {
            recs.map { it.cardDir }.distinct().flatMap { dir -> c.ls(dir).filter { !it.isDir }.map { "$dir/${it.name}:${it.size}" } }.toSet()
        }.getOrNull()
    }

    suspend fun deleteLocalPreview(recs: List<FileRecord>): Pair<List<FileRecord>, List<Pair<FileRecord, String>>> {
        val (can, skipped) = localOp("Kontrola") { ops, _ -> ops.deletableLocal(recs) } ?: return emptyList<FileRecord>() to recs.map { it to "složka nedostupná" }
        val live = onCardNow(can) ?: return emptyList<FileRecord>() to (skipped + can.map { it to "tělo nepřipojené: nejde ověřit, že kopie na kartě ještě je" })
        val (ok, gone) = can.partition { "${it.cardPath}:${it.key.size}" in live }
        return ok to (skipped + gone.map { it to "na kartě už není, na Pixelu je jediná kopie" })
    }

    suspend fun deleteLocal(recs: List<FileRecord>) {
        // znovu těsně před mazáním: mezi náhledem a podržením se karta mohla změnit
        val live = onCardNow(recs) ?: return say("Mazání kopií zrušeno: tělo nepřipojené, nejde ověřit kartu")
        val ok = recs.filter { "${it.cardPath}:${it.key.size}" in live }
        if (ok.size < recs.size) say("${recs.size - ok.size} vynecháno: na kartě už nejsou")
        localOp("Mazání kopií") { ops, _ -> ops.deleteLocal(ok) }?.let { say(summarize("Smazáno z Pixelu", it)) }
    }

    /** OPTIC: zápis značky skla a clony; běží ve viewModelScope, aby ho zavření dialogu nezrušilo. */
    fun applyOptic(recs: List<FileRecord>, code: String?, f: Double?) {
        viewModelScope.launch { setMeta(recs) { it.copy(lensCode = code, fNumber = f) }; say("OPTIC ${com.nicky.rincewinder.core.Optic.tag(code, f)} → ${recs.size}") }
    }

    suspend fun setMeta(recs: List<FileRecord>, change: (FileRecord) -> FileRecord) {
        localOp("Úprava metadat") { ops, _ -> ops.setMeta(recs, change) }?.let { if (it.failed.isNotEmpty() || it.warnings.isNotEmpty()) say(summarize("Uloženo", it)) }
    }

    /** Otočí náhled (a sidecar) o [step] stupňů; základ je otočení z ARW, které Thumbs zná z hlavičky souboru. */
    suspend fun rotate(recs: List<FileRecord>, step: Int) {
        val base = HashMap<FileKey, Int>()
        for (r in recs) base[r.key] = if (r.orientation != 0) 0 else runCatching { thumbs.arwDegrees(r.key, r.cardPath) { client() } }.getOrDefault(0)
        localOp("Otočení") { ops, _ -> ops.setMeta(recs) { r -> r.copy(orientation = FileMeta.rotated(r, base[r.key] ?: 0, step)) } }
            ?.let { if (it.failed.isNotEmpty() || it.warnings.isNotEmpty()) say(summarize("Otočeno", it)) }
    }

    suspend fun syncSidecars() {
        localOp("Zápis XMP") { ops, _ -> ops.syncSidecars(store.all()) }?.let { say(summarize("XMP zapsáno", it)) }
    }

    /** Ověří MD5 vybraných „staženo, neověřeno“; kopie se porovná s tělem stejně jako u „Ověřit MD5“ v detailu. */
    suspend fun verifySelected(recs: List<FileRecord>) {
        val todo = recs.filter { it.state == com.nicky.rincewinder.core.FileState.STAZENO }
        if (todo.isEmpty()) { say("Nic k ověření (jen „staženo, neověřeno“)"); return }
        for (r in todo) verifyMd5(r)
        say("Ověřeno: ${todo.size}")
    }

    suspend fun localRoot(): String? = withContext(Dispatchers.IO) { localFiles()?.rootPath() }

    suspend fun listLocal(dirPath: String?): Result<List<LocalEntry>> = withContext(Dispatchers.IO) {
        val l = localFiles() ?: return@withContext Result.failure(java.io.IOException("Složka na Pixelu není dostupná"))
        runCatching { l.list(dirPath) }
    }

    suspend fun mkdirLocal(parent: String?, name: String): Result<String> = withContext(Dispatchers.IO) {
        val l = localFiles() ?: return@withContext Result.failure(java.io.IOException("Složka na Pixelu není dostupná"))
        runCatching {
            com.nicky.rincewinder.core.NamePattern.validName(name)?.let { throw java.io.IOException(it) }
            l.mkdir(parent, name)
        }
    }

    /** Záznam, jehož kopie leží na [path] (soubory ve správci Pixelu jsou jen cesty). */
    fun recordForLocal(path: String): FileRecord? = store.all().firstOrNull { it.localPath == path }

    suspend fun renameLocalFile(path: String, newName: String) {
        val rec = recordForLocal(path)
        if (rec != null) return renameOne(rec, newName)
        localOp("Přejmenování") { _, l ->
            com.nicky.rincewinder.core.NamePattern.validName(newName)?.let { throw java.io.IOException(it) }
            l.rename(path, newName)
        }?.let { say("Přejmenováno na $newName") }
    }

    /** Smazání souboru ve správci Pixelu: kopie snímku jde přes pravidla (ne poslední kopie), ostatní soubory přímo. */
    suspend fun deleteLocalFile(path: String) {
        val rec = recordForLocal(path)
        if (rec != null) return deleteLocal(listOf(rec))
        localOp("Mazání") { _, l -> l.delete(path) }?.let { say(if (it) "Smazáno" else "Soubor nejde smazat") }
    }

    suspend fun browseCard(path: String, sort: SortKey, descending: Boolean): Result<List<BrowseItem>> = withContext(Dispatchers.IO) {
        val c = client() ?: return@withContext Result.failure(java.io.IOException("Tělo není dostupné"))
        runCatching { CardBrowser(c, store).list(path, sort, descending) }
    }

    /** Zařadí soubor z procházení karty do fronty; stahuje se stejným ověřovaným přenosem jako ARW. */
    suspend fun enqueueFromCard(entry: LsEntry): Boolean = withContext(Dispatchers.IO) {
        val c = client() ?: return@withContext false
        CardBrowser(c, store).enqueue(entry, System.currentTimeMillis()) != null
    }

    // --- Nastavení těla přes Agenta (jen Agent 0.3+, klíč z QR; vždy po výslovném potvrzení v UI) ---

    suspend fun setBodyClock(): String = withContext(Dispatchers.IO) {
        val c = client() ?: return@withContext "Tělo není dostupné"
        runCatching { c.setClock(System.currentTimeMillis()) }.getOrElse { "Nepovedlo se: ${it.message}" }
    }

    suspend fun setBodyAutoPowerOff(value: Int): String = withContext(Dispatchers.IO) {
        val c = client() ?: return@withContext "Tělo není dostupné"
        runCatching { c.setAutoPowerOff(value) }.getOrElse { "Nepovedlo se: ${it.message}" }
    }

    // --- Apky (ADB) ---
    fun startAgentFromPhone() = bodyOp("Spouštění Agenta") { h ->
        AdbOps.startAgent(h, withUi = _body.value.link == BodyLink.AGENT_NEBEZI)
        kotlinx.coroutines.delay(2500); refresh()
        "Agent spuštěn z telefonu"
    }

    fun installBundledAgent() = bodyOp("Instalace Agenta") { h ->
        val apk = File(getApplication<Application>().cacheDir, "agent.apk")
        try {
            getApplication<Application>().assets.open("agent.apk").use { i -> apk.outputStream().use { i.copyTo(it) } }
            val (ok, txt) = AdbOps.install(h, apk)
            if (!ok) return@bodyOp "Instalace Agenta: $txt"
        } finally {
            apk.delete()
        }
        AdbOps.startAgent(h, true); kotlinx.coroutines.delay(2500); refresh()
        "Agent nainstalován"
    }

    val hasBundledAgent: Boolean by lazy { runCatching { getApplication<Application>().assets.open("agent.apk").close(); true }.getOrDefault(false) }

    /** Aplikace 3. stran v těle s příznakem „běží“; null = ADB neodpovídá. */
    suspend fun bodyApps(): Result<List<Pair<BodyApp, Boolean>>> = withContext(Dispatchers.IO) {
        runCatching { AdbOps.apps(_body.value.host ?: throw java.io.IOException("tělo není připojené")) }
    }

    fun reloadApps() = _appsVersion.update { it + 1 }

    suspend fun apkSize(codePath: String): Long? = withContext(Dispatchers.IO) {
        val h = _body.value.host ?: return@withContext null
        runCatching { AdbOps.apkSize(h, codePath) }.getOrNull()
    }

    /** Po každé změně v těle se zvýší → seznam aplikací se načte znovu. */
    private val _appsVersion = MutableStateFlow(0)
    val appsVersion: StateFlow<Int> get() = _appsVersion

    /** Jedna operace nad tělem najednou; text běžící operace pro UI (null = klid). */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> get() = _busy

    private fun bodyOp(label: String, block: suspend (host: String) -> String?) {
        if (_busy.value != null) { say("Počkej, běží: ${_busy.value}"); return }
        val h = _body.value.host ?: run { say("Tělo není připojené"); return }
        _busy.value = label
        viewModelScope.launch(Dispatchers.IO) {
            try {
                runCatching { block(h) }.onSuccess { it?.let(::say) }.onFailure { say("$label selhalo: ${it.message}") }
            } finally {
                _busy.value = null
                _appsVersion.update { it + 1 }
            }
        }
    }

    fun launchApp(pkg: String) = bodyOp("Spouštění") { h -> AdbOps.launch(h, pkg) }
    fun stopApp(pkg: String) = bodyOp("Ukončování") { h -> AdbOps.forceStop(h, pkg); "Ukončeno" }
    fun clearApp(pkg: String) = bodyOp("Mazání dat") { h -> if (AdbOps.clearData(h, pkg)) "Data aplikace smazána" else "Data se nepodařilo smazat" }
    fun uninstallApp(pkg: String) = bodyOp("Odinstalace") { h ->
        val (ok, txt) = AdbOps.uninstall(h, pkg)
        if (ok) { if (pkg == AdbOps.AGENT_PKG) refresh(); "Odinstalováno" } else "Odinstalace: $txt"
    }

    /** Záloha APK z těla do složky `APK-zalohy` ve stromu SAF. */
    fun backupApp(app: BodyApp) = bodyOp("Záloha APK") { h -> backupApk(h, app) }

    private fun backupApk(host: String, app: BodyApp): String {
        val codePath = app.codePath ?: return "Cesta k APK v těle není známá"
        val uri = prefs.treeUri ?: return "Není vybraná složka v Pixelu"
        val tmp = File(getApplication<Application>().cacheDir, "backup.apk")
        try {
            if (!AdbOps.pullApk(host, codePath, tmp)) return "Tělo APK nevydalo (shell ho nepřečte)"
            val l = SafLocalFiles(getApplication(), android.net.Uri.parse(uri), "APK-zalohy")
            val path = l.targetPath(PmParse.safeApkName("${app.pkg}_${app.versionName ?: "x"}"))
            // appendFrom připisuje na konec: starý soubor musí být prokazatelně pryč
            if (l.exists(path) && !l.delete(path)) return "Starou zálohu nejde přepsat"
            tmp.inputStream().use { l.appendFrom(path, it) }
            if (l.size(path) != tmp.length()) { l.delete(path); return "Záloha se nezapsala celá" }
            return "Záloha uložena: ${l.dirName}/${path.substringAfterLast('#')}"
        } finally {
            tmp.delete()
        }
    }

    /** Soubory, které aplikace v těle píše do kořene karty (názvy 8.3). */
    fun cardFilesOf(pkg: String): List<String> = when (pkg) {
        "com.nicky.focusproject" -> listOf("TRAPFOC.LOG", "SHARP.CSV")
        AdbOps.AGENT_PKG -> listOf("RINCEAGT.LOG")
        AdbOps.TWEAK_PKG -> listOf("TWEAKLOG.TXT")
        else -> emptyList()
    }

    /** Stáhne soubory aplikace z karty přes Agenta do složky `logy`; název dostane časovou značku. */
    fun fetchCardFiles(pkg: String) = bodyOp("Stahování logů") { _ ->
        val c = client() ?: return@bodyOp "Agent neběží, logy z karty nejdou stáhnout"
        val uri = prefs.treeUri ?: return@bodyOp "Není vybraná složka v Pixelu"
        val l = SafLocalFiles(getApplication(), android.net.Uri.parse(uri), "logy")
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.ROOT).format(java.util.Date())
        var n = 0
        val failed = ArrayList<String>()
        for (name in cardFilesOf(pkg)) {
            val path = l.targetPath("${stamp}_$name")
            runCatching {
                if (l.exists(path) && !l.delete(path)) throw java.io.IOException("starý soubor nejde přepsat")
                retryWhileBusy { c.openFile(name) }.use { fs ->
                    val got = l.appendFrom(path, fs.input)
                    // délka musí sedět s tím, co Agent ohlásil; jinak je kopie neúplná
                    if (fs.length >= 0 && got != fs.length) throw java.io.IOException("staženo $got z ${fs.length} B")
                }
            }.onSuccess { n++ }.onFailure { e ->
                l.delete(path) // žádné prázdné ani useknuté soubory
                if (!(e is java.io.IOException && e.message?.contains("HTTP 404") == true)) failed += "$name (${e.message})"
            }
        }
        when {
            failed.isNotEmpty() -> "Staženo $n, selhalo: ${failed.joinToString()}"
            n == 0 -> "Na kartě žádný z těch souborů není"
            else -> "Staženo do ${l.dirName}: ${Format.plural(n, "soubor", "soubory", "souborů")}"
        }
    }

    // --- Instalace APK: soubor / Sdílet / odkaz / GitHub ---
    private val _staged = MutableStateFlow<List<StagedApk>>(emptyList())
    val staged: StateFlow<List<StagedApk>> get() = _staged

    /** Průběh stahování z odkazu: 0..1, -1 = délka neznámá, null = nestahuje se. */
    private val _download = MutableStateFlow<Float?>(null)
    val download: StateFlow<Float?> get() = _download

    /** Požadavek na přepnutí karty (index) z intentu Sdílet / Otevřít v. */
    private val _goToTab = MutableStateFlow<Int?>(null)
    val goToTab: StateFlow<Int?> get() = _goToTab
    fun tabShown() { _goToTab.value = null }

    private fun addStaged(a: StagedApk) = _staged.update { l -> l.filter { it.file != a.file } + a }
    fun dropStaged(a: StagedApk) { a.file.delete(); _staged.update { it - a } }

    /** Odkaz ze Sdílet čeká na potvrzení v dialogu „APK z odkazu“ (nic se nestahuje bez klepnutí). */
    private val _urlOffer = MutableStateFlow<String?>(null)
    val urlOffer: StateFlow<String?> get() = _urlOffer
    fun urlOfferShown() { _urlOffer.value = null }

    /** Jen `content://` (SAF, Sdílet): cizí intent nesmí přes `file://` číst soukromé soubory appky. */
    fun stageUris(all: List<android.net.Uri>) {
        val uris = all.filter { it.scheme == "content" }
        if (uris.isEmpty()) return
        _goToTab.value = Tab.APKY.ordinal
        viewModelScope.launch(Dispatchers.IO) {
            for (u in uris) runCatching { ApkStage.fromUri(getApplication(), u) }
                .onSuccess(::addStaged).onFailure { say("${it.message}") }
        }
    }

    fun stageUrl(url: String) {
        if (_download.value != null) { say("Počkej, jedno stahování už běží"); return }
        _goToTab.value = Tab.APKY.ordinal
        _download.value = -1f
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { ApkStage.fromUrl(getApplication(), url) { _download.value = it } }
                .onSuccess(::addStaged).onFailure { say("Stažení selhalo: ${it.message}") }
            _download.value = null
        }
    }

    /** Sdílet / Otevřít v: APK jako soubor, nebo text s odkazem https. */
    fun handleIntent(intent: android.content.Intent?) {
        intent ?: return
        when (intent.action) {
            android.content.Intent.ACTION_VIEW -> intent.data?.let { stageUris(listOf(it)) }
            android.content.Intent.ACTION_SEND -> {
                val stream = intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
                val text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
                when {
                    stream != null -> stageUris(listOf(stream))
                    text != null -> {
                        val url = PmParse.firstHttpsUrl(text)
                        if (url == null) say("Ve sdíleném textu není odkaz https")
                        else { _urlOffer.value = url; _goToTab.value = Tab.APKY.ordinal }
                    }
                }
            }
            android.content.Intent.ACTION_SEND_MULTIPLE ->
                stageUris(intent.getParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java) ?: emptyList())
        }
    }

    /** Instalace připraveného APK do těla; volitelně nejdřív záloha verze, která v těle je. */
    fun installStaged(a: StagedApk, installed: BodyApp?, backupFirst: Boolean) = bodyOp("Instalace ${a.label}") { h ->
        if (backupFirst && installed != null) {
            val b = backupApk(h, installed)
            if (!b.startsWith("Záloha uložena")) return@bodyOp "Instalace zrušena, záloha se nepovedla: $b"
        }
        val (ok, txt) = AdbOps.install(h, a.file)
        if (!ok) return@bodyOp "Instalace ${a.label}: $txt"
        dropStaged(a)
        if (a.pkg == AdbOps.AGENT_PKG) { AdbOps.startAgent(h, true); kotlinx.coroutines.delay(2500); refresh() }
        "${a.label} ${a.versionName ?: ""} nainstalováno"
    }

    private val _repos = MutableStateFlow(prefs.ghRepos)
    val repos: StateFlow<List<String>> get() = _repos

    fun addRepo(input: String): Boolean {
        val r = PmParse.githubRepo(input) ?: return false
        prefs.ghRepos = prefs.ghRepos + r
        _repos.value = prefs.ghRepos
        return true
    }

    fun removeRepo(repo: String) { prefs.ghRepos = prefs.ghRepos - repo; _repos.value = prefs.ghRepos }

    /** Vydání s APK; chyba se vrací jako text pro řádek repa. */
    suspend fun releases(repo: String): Result<List<GhRelease>> = withContext(Dispatchers.IO) { runCatching { ApkStage.releases(repo) } }

    // --- Diagnostika: spojení, balík, logcat (jen čtení z těla) ---

    /** Odezva Agenta: [n]× `GET /ping`. Výsledek jde i do historie. */
    suspend fun probeLink(n: Int = 10): com.nicky.rincewinder.core.LinkProbe.Summary = withContext(Dispatchers.IO) {
        val c = client()
        val samples = (1..n).map {
            if (c == null) null else {
                val t0 = System.nanoTime()
                runCatching { c.ping() }.map { (System.nanoTime() - t0) / 1_000_000 }.getOrNull()
            }
        }
        com.nicky.rincewinder.core.LinkProbe.summarize(samples).also { s ->
            a.history.add(com.nicky.rincewinder.core.HistoryKind.SPOJENI,
                if (s.okCount == 0) "odezva: Agent neodpověděl (${s.n}×)" else "odezva ${s.okCount}/${s.n}: min ${s.minMs} · medián ${s.medianMs} · max ${s.maxMs} ms")
        }
    }

    private fun stamp() = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date())

    /** Uloží bajty do složky přenosu na Pixelu (přes .part); vrací jméno. */
    private fun saveToFolder(name: String, bytes: ByteArray): String {
        val l = localFiles() ?: throw java.io.IOException("není vybraná složka na Pixelu")
        val p = l.partPath(name)
        l.delete(p)
        l.appendFrom(p, java.io.ByteArrayInputStream(bytes))
        l.finish(p, l.targetPath(name))
        return name
    }

    /** Logcat těla přes ADB (jen čtení) do složky na Pixelu. */
    suspend fun saveBodyLogcat() = withContext(Dispatchers.IO) {
        val h = _body.value.host ?: return@withContext say("Tělo není připojené")
        runCatching { saveToFolder("body_logcat_${stamp()}.txt", AdbOps.logcat(h).toByteArray()) }
            .onSuccess { say("Logcat těla uložen: $it") }.onFailure { say("Logcat selhal: ${it.message}") }
    }

    /**
     * Balík diagnostiky (ZIP) do složky na Pixelu: verze a nastavení appky (bez klíče z QR), historie, stav těla,
     * odezva, souhrn záznamů, logcat těla a RINCEAGT.LOG, pokud jsou dostupné. Nic se do těla nezapisuje.
     */
    suspend fun saveDiagBundle() = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val out = java.io.ByteArrayOutputStream()
        val notes = mutableListOf<String>()
        java.util.zip.ZipOutputStream(out).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            val pi = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
            val b = _body.value
            put("app.txt", buildString {
                appendLine("aplikace ${app.packageName} ${pi?.versionName ?: "?"} (${pi?.longVersionCode ?: "?"})")
                appendLine("Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                appendLine("čas ${java.util.Date()}")
                appendLine("spojení ${b.link} host=${b.host} agentInstalled=${b.agentInstalled} permissionMissing=${b.permissionMissing}")
                appendLine("profil: lastIp=${prefs.lastIp} mac=${prefs.bodyMac} klíč z QR=${if (prefs.agentKey != null) "ano" else "ne"} složka=${if (prefs.treeUri != null) "vybraná" else "ne"}")
                appendLine("nastavení: souběžně=${prefs.parallel} jpg=${prefs.syncJpg} vzor=${prefs.namePattern} paleta=${if (prefs.dayHiCon) "DAY:HI-CON" else "NOC"} poslední rychlost=${prefs.lastMbps} MB/s")
                appendLine("poslední přenos: ${prefs.lastTransferSummary ?: "—"}")
            })
            put("history.tsv", a.history.dump())
            put("status.txt", b.status?.raw?.entries?.joinToString("\n") { "${it.key}=${it.value}" } ?: "Agent neodpověděl")
            put("records.txt", store.all().groupingBy { it.state }.eachCount().entries.joinToString("\n") { "${it.key}: ${it.value}" })
            val probe = probeLink(5)
            put("link.txt", "ping ${probe.okCount}/${probe.n}: min ${probe.minMs} ms, medián ${probe.medianMs} ms, max ${probe.maxMs} ms")
            b.host?.let { h ->
                runCatching { AdbOps.logcat(h) }.onSuccess { put("body_logcat.txt", it) }.onFailure { notes += "logcat: ${it.message}" }
            }
            client()?.let { c ->
                runCatching { retryWhileBusy { c.openFile("RINCEAGT.LOG") }.use { fs -> fs.input.readNBytes(2 * 1024 * 1024) } }
                    .onSuccess { z.putNextEntry(java.util.zip.ZipEntry("RINCEAGT.LOG")); z.write(it); z.closeEntry() }
                    .onFailure { notes += "RINCEAGT.LOG: ${it.message}" }
            }
            if (notes.isNotEmpty()) put("chybi.txt", notes.joinToString("\n"))
        }
        runCatching { saveToFolder("STRAYLIGHT_diag_${stamp()}.zip", out.toByteArray()) }
            .onSuccess { say("Balík diagnostiky uložen: $it" + if (notes.isNotEmpty()) " (bez ${notes.size} částí)" else "") }
            .onFailure { say("Balík diagnostiky selhal: ${it.message}") }
    }
}

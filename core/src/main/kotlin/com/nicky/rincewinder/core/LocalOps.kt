package com.nicky.rincewinder.core

import java.io.IOException
import java.util.TimeZone

/** Výsledek hromadné operace: co proběhlo, co ne (s důvodem) a upozornění, která operaci nezrušila. */
data class OpOutcome(
    val done: List<FileKey> = emptyList(),
    val failed: List<Pair<FileKey, String>> = emptyList(),
    val warnings: List<String> = emptyList(),
)

/** Jedna položka náhledu přejmenování; [problem] != null = přeskočí se. */
data class RenameItem(val rec: FileRecord, val oldName: String, val newName: String, val problem: String?) {
    val unchanged: Boolean get() = problem == null && oldName == newName
}

/**
 * Operace správce souborů nad **kopiemi na Pixelu** (přejmenovat, přesunout, kopírovat, smazat) a úpravy metadat.
 * Pravidla (docs/NAVRH_F6): nikdy se nepřepisuje existující soubor; přesun = kopie + kontrola velikosti a MD5 + až pak
 * smazání zdroje; poslední kopie (soubor už není na kartě) se nemaže; RAW se nikdy nemění.
 * Záznamy se mění až po úspěšné operaci, takže po chybě zůstane původní stav.
 */
class LocalOps(private val store: FileStore, private val fs: LocalFileOps) {

    private fun copyPath(rec: FileRecord): String? = (store.get(rec.key) ?: rec).localPath?.takeIf { fs.exists(it) }

    /** Stavy, ve kterých se s kopií nesmí hýbat (běží stahování nebo ověřování). */
    private fun busy(rec: FileRecord) = (store.get(rec.key) ?: rec).state == FileState.STAHUJE_SE

    // --- přejmenování ---

    /** Náhled přejmenování podle vzoru: nové jméno, kolize ve výběru i na disku. Nic nemění. */
    fun previewRename(recs: List<FileRecord>, pattern: String, zone: TimeZone = TimeZone.getDefault()): List<RenameItem> {
        NamePattern.validate(pattern)?.let { err -> return recs.map { RenameItem(it, it.key.name, it.key.name, err) } }
        val items = recs.mapIndexed { i, r ->
            val path = copyPath(r)
            val old = path?.let { fs.nameOf(it) } ?: r.key.name
            val new = NamePattern.apply(pattern, r, i + 1, zone)
            val problem = when {
                path == null -> "kopie na Pixelu chybí"
                busy(r) -> "právě se stahuje"
                else -> NamePattern.validName(new)
            }
            RenameItem(r, old, new, problem)
        }
        return markCollisions(items)
    }

    private fun markCollisions(items: List<RenameItem>): List<RenameItem> {
        val firstByDirAndName = HashMap<Pair<String, String>, Int>()
        val oldNames = HashMap<String, MutableSet<String>>()
        for (it in items) copyPath(it.rec)?.let { p -> oldNames.getOrPut(fs.parentOf(p)) { HashSet() } += it.oldName.lowercase() }
        return items.mapIndexed { idx, it ->
            if (it.problem != null || it.unchanged) return@mapIndexed it
            val path = copyPath(it.rec)!!
            val dir = fs.parentOf(path)
            val k = dir to it.newName.lowercase()
            val problem = when {
                firstByDirAndName.putIfAbsent(k, idx) != null -> "duplicita ve výběru (${it.newName})"
                fs.exists(fs.siblingPath(path, it.newName)) -> "cíl už existuje (${it.newName})"
                else -> null
            }
            if (problem == null) it else it.copy(problem = problem)
        }
    }

    fun renameByPattern(recs: List<FileRecord>, pattern: String, zone: TimeZone = TimeZone.getDefault()): OpOutcome =
        applyRename(previewRename(recs, pattern, zone))

    /** Přejmenuje jednu kopii na ručně zadané jméno. */
    fun renameOne(rec: FileRecord, newName: String): OpOutcome {
        val path = copyPath(rec) ?: return OpOutcome(failed = listOf(rec.key to "kopie na Pixelu chybí"))
        val bad = NamePattern.validName(newName)
        val old = fs.nameOf(path)
        val problem = bad ?: when {
            busy(rec) -> "právě se stahuje"
            old == newName -> null
            fs.exists(fs.siblingPath(path, newName)) -> "cíl už existuje ($newName)"
            else -> null
        }
        return applyRename(listOf(RenameItem(rec, old, newName, problem)))
    }

    private fun applyRename(items: List<RenameItem>): OpOutcome {
        val done = ArrayList<FileKey>(); val failed = ArrayList<Pair<FileKey, String>>(); val warn = ArrayList<String>()
        store.inBatch {
            for (it in items) {
                if (it.problem != null) { failed += it.rec.key to it.problem; continue }
                if (it.unchanged) continue
                val path = copyPath(it.rec) ?: run { failed += it.rec.key to "kopie na Pixelu chybí"; null } ?: continue
                try {
                    // sidecar musí jít s RAWem; cíl sidecaru se ověří předem, ať se nic nerozdělí
                    val oldSc = Sidecar.pathFor(fs, path)
                    val hasSc = Sidecar.appliesTo(fs.nameOf(path)) && fs.exists(oldSc)
                    val newScName = Sidecar.nameFor(it.newName)
                    if (hasSc && fs.exists(fs.siblingPath(oldSc, newScName))) { failed += it.rec.key to "cíl sidecaru už existuje ($newScName)"; continue }
                    val np = fs.rename(path, it.newName)
                    store.update(it.rec.key) { r -> r.copy(localPath = np) }
                    if (hasSc) runCatching { fs.rename(oldSc, newScName) }.onFailure { e -> warn += "${it.newName}: sidecar nejde přejmenovat (${e.message})" }
                    done += it.rec.key
                } catch (e: IOException) {
                    failed += it.rec.key to (e.message ?: "chyba")
                }
            }
        }
        return OpOutcome(done, failed, warn)
    }

    // --- přesun a kopie ---

    /** Přesune kopie do složky [destDir]. Zdroj se smaže až po shodě velikosti a MD5. */
    fun move(recs: List<FileRecord>, destDir: String): OpOutcome {
        val done = ArrayList<FileKey>(); val failed = ArrayList<Pair<FileKey, String>>(); val warn = ArrayList<String>()
        store.inBatch {
            for (rec in recs) {
                val path = copyPath(rec) ?: run { failed += rec.key to "kopie na Pixelu chybí"; null } ?: continue
                if (busy(rec)) { failed += rec.key to "právě se stahuje"; continue }
                if (fs.parentOf(path) == destDir) { failed += rec.key to "už je v té složce"; continue }
                val name = fs.nameOf(path)
                var copied: String? = null
                try {
                    copied = fs.copyTo(path, destDir)
                    val ok = fs.size(copied) == fs.size(path) && fs.md5(copied) == fs.md5(path)
                    if (!ok) { fs.delete(copied); failed += rec.key to "kopie nesedí s originálem, nic se nepřesunulo"; continue }
                    // sidecar jde s RAWem (kopie bez kontroly MD5, je to pár stovek bajtů)
                    val oldSc = Sidecar.pathFor(fs, path)
                    var scMoved = true
                    if (Sidecar.appliesTo(name) && fs.exists(oldSc)) {
                        scMoved = runCatching { fs.copyTo(oldSc, destDir); fs.delete(oldSc) }.isSuccess
                        if (!scMoved) warn += "$name: sidecar se nepřesunul"
                    }
                    store.update(rec.key) { r -> r.copy(localPath = copied) }
                    if (!fs.delete(path)) warn += "$name: původní soubor se nepodařilo smazat, na Pixelu jsou teď dvě kopie"
                    done += rec.key
                } catch (e: IOException) {
                    copied?.let { c -> if (store.get(rec.key)?.localPath != c) fs.delete(c) }
                    failed += rec.key to (e.message ?: "chyba")
                }
            }
        }
        return OpOutcome(done, failed, warn)
    }

    /** Zkopíruje kopie do složky [destDir]; záznamy se nemění (záznam ukazuje dál na původní kopii). */
    fun copy(recs: List<FileRecord>, destDir: String): OpOutcome {
        val done = ArrayList<FileKey>(); val failed = ArrayList<Pair<FileKey, String>>()
        for (rec in recs) {
            val path = copyPath(rec) ?: run { failed += rec.key to "kopie na Pixelu chybí"; null } ?: continue
            try { fs.copyTo(path, destDir); done += rec.key } catch (e: IOException) { failed += rec.key to (e.message ?: "chyba") }
        }
        return OpOutcome(done, failed)
    }

    // --- smazání kopie na Pixelu ---

    /** Co z výběru jde smazat z Pixelu: nesmí to být poslední kopie. Dialog tím ukáže, co a proč se vynechá. */
    fun deletableLocal(recs: List<FileRecord>): Pair<List<FileRecord>, List<Pair<FileRecord, String>>> {
        val ok = ArrayList<FileRecord>(); val skipped = ArrayList<Pair<FileRecord, String>>()
        for (r in recs) {
            val fresh = store.get(r.key) ?: r
            when {
                copyPath(fresh) == null -> skipped += fresh to "kopie na Pixelu chybí"
                fresh.state == FileState.STAHUJE_SE -> skipped += fresh to "právě se stahuje"
                // na kartě už soubor není (nebo o něm tělo neví): kopie na Pixelu je jediná
                fresh.state == FileState.SMAZANO_Z_KARTY || fresh.state == FileState.NEZNAMY ->
                    skipped += fresh to "jediná kopie (na kartě už soubor není)"
                else -> ok += fresh
            }
        }
        return ok to skipped
    }

    /** Smaže kopie na Pixelu (po potvrzení v UI). Záznam přejde na LOKALNE_CHYBI, takže jde stáhnout znovu. */
    fun deleteLocal(recs: List<FileRecord>): OpOutcome {
        val (ok, skipped) = deletableLocal(recs)
        val done = ArrayList<FileKey>(); val failed = ArrayList<Pair<FileKey, String>>(skipped.map { it.first.key to it.second })
        store.inBatch {
            for (rec in ok) {
                val path = copyPath(rec) ?: continue
                if (!fs.delete(path)) { failed += rec.key to "soubor nejde smazat"; continue }
                store.update(rec.key) { it.copy(state = FileState.LOKALNE_CHYBI, localPath = null, md5Local = null, errorReason = "kopie na Pixelu smazána") }
                done += rec.key
            }
        }
        return OpOutcome(done, failed)
    }

    // --- metadata (sidecar) ---

    /**
     * Změní metadata záznamů a srovná sidecar tam, kde kopie existuje. U souborů bez kopie se údaj jen uloží do
     * záznamu a do sidecaru se dostane při příštím [syncSidecars]. Cizí `.xmp` se nepřepíše (upozornění).
     */
    fun setMeta(recs: List<FileRecord>, change: (FileRecord) -> FileRecord): OpOutcome {
        val done = ArrayList<FileKey>(); val failed = ArrayList<Pair<FileKey, String>>(); val warn = ArrayList<String>()
        store.inBatch {
            for (r in recs) {
                val next = store.update(r.key, change) ?: run { failed += r.key to "záznam zmizel"; null } ?: continue
                done += r.key
                try {
                    if (Sidecar.sync(fs, next) == SidecarResult.ForeignKept) warn += "${next.key.name}: vedle kopie je cizí .xmp, nepřepsáno"
                } catch (e: IOException) {
                    failed += r.key to "sidecar: ${e.message}"
                }
            }
        }
        return OpOutcome(done, failed, warn)
    }

    /** Zapíše sidecary všem záznamům, které mají metadata a kopii. */
    fun syncSidecars(recs: List<FileRecord>): OpOutcome = setMeta(recs.filter { (store.get(it.key) ?: it).hasMeta }) { it }
}

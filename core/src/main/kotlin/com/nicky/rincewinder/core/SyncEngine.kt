package com.nicky.rincewinder.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

sealed class SyncEvent {
    data class Started(val key: FileKey, val from: Long) : SyncEvent()
    data class Progress(val key: FileKey, val bytesDone: Long, val total: Long) : SyncEvent()
    data class Verified(val key: FileKey) : SyncEvent()
    data class Failed(val key: FileKey, val reason: String) : SyncEvent()
    /** Síť nebo tělo vypadlo: fronta se zastavila, [bytesDone] zůstávají, pokračuje se voláním [SyncEngine.run] znovu. */
    data class Paused(val key: FileKey?, val reason: String) : SyncEvent()
    data class Finished(val verified: Int, val failed: Int, val paused: Boolean) : SyncEvent()
}

/**
 * Stažení a ověření souborů z karty přes Agenta (docs/ZADANI_F1.md §5.5).
 * Max [parallel] spojení; MD5 souboru n běží při stahování n+1 (každé stažení+ověření je jedna úloha).
 * I/O chyba = pauza celé fronty (tělo spí / Wi‑Fi pryč), ne CHYBA souboru.
 */
class SyncEngine(
    private val client: AgentClient,
    private val store: FileStore,
    private val local: LocalFiles,
    private val parallel: Int = 2,
    private val verifyMd5: Boolean = true,
    private val onEvent: (SyncEvent) -> Unit = {},
    /** Jméno lokální kopie (vzor z Nastavení); výchozí = jméno na kartě. Kolize se řeší níž, nikdy se nepřepisuje. */
    private val namer: (FileRecord) -> String = { it.key.name },
) {
    private val paused = AtomicBoolean(false)

    /**
     * Stáhne a ověří všechny záznamy, které jsou „nové“ (nebo jen [only]). Při ověřování se bere i STAZENO,
     * aby po výpadku během MD5 nezůstal soubor potichu neověřený (R‑03). Vrací souhrn.
     */
    suspend fun run(only: Collection<FileKey>? = null): SyncEvent.Finished {
        paused.set(false)
        val todo = store.all().filter { (it.isNew || (verifyMd5 && it.state == FileState.STAZENO)) && (only == null || it.key in only) }
        val sem = Semaphore(parallel)
        var verified = 0
        var failed = 0
        coroutineScope {
            todo.map { rec ->
                async(Dispatchers.IO) {
                    if (paused.get()) return@async null
                    sem.withPermit {
                        if (paused.get()) null else processOne(rec)
                    }
                }
            }.awaitAll().forEach { r ->
                when (r) { true -> verified++; false -> failed++; null -> {} }
            }
        }
        val fin = SyncEvent.Finished(verified, failed, paused.get())
        onEvent(fin)
        return fin
    }

    /** Kam se stahuje a zda je hotová kopie už na místě. [adopted] = soubor na cíli nepatří žádnému záznamu (starý stav z verze 1.0). */
    private class Plan(val part: String, val target: String, val haveFull: Boolean, val adopted: Boolean = false)

    private fun claimedByOther(rec: FileRecord, path: String) =
        store.all().any { it.key != rec.key && (it.localPath == path || it.partPath == path) }

    /**
     * Kam patří kopie [rec] (R‑01, R‑02): nejdřív rozdělaný `.part` z minula (i z jiné složky), pak hotová kopie
     * z minula (STAZENO), jinak první volné jméno. Jméno, které drží jiný záznam, nebo soubor jiné velikosti
     * se nikdy nepoužije, takže se cizí kopie nepřepíše.
     */
    private fun plan(rec: FileRecord, avoid: Set<String>): Plan {
        rec.partPath?.let { p ->
            if (p !in avoid && local.exists(p)) return Plan(p, local.siblingPath(p, local.nameOf(p).removeSuffix(".part")), false)
        }
        rec.localPath?.let { p ->
            if (rec.state == FileState.STAZENO && p !in avoid && local.size(p) == rec.key.size)
                return Plan(local.siblingPath(p, local.nameOf(p) + ".part"), p, true)
        }
        val base = namer(rec)
        val stem = base.substringBeforeLast('.', base)
        val ext = base.substring(stem.length)
        val dirTag = rec.cardDir.substringAfterLast('/')
        val candidates = sequence {
            yield(base)
            yield("${dirTag}_$base")
            for (i in 2..99) yield("${dirTag}_${stem}_$i$ext")
        }
        for (name in candidates) {
            val t = local.targetPath(name)
            if (t in avoid || claimedByOther(rec, t)) continue
            val sz = local.size(t)
            val p = local.partPath(name)
            if (sz == null) { if (!claimedByOther(rec, p)) return Plan(p, t, false) else continue }
            if (sz == rec.key.size) return Plan(p, t, true, adopted = rec.localPath != t)
        }
        throw IOException("nenašel jsem volné jméno pro ${rec.key.name}")
    }

    /** true = OVERENO (nebo STAZENO bez ověřování), false = CHYBA, null = pauza. */
    private suspend fun processOne(start: FileRecord): Boolean? = withContext(Dispatchers.IO) {
        var attempt = 0
        var rec = start
        val avoid = HashSet<String>()
        while (true) {
            attempt++
            val path = rec.cardPath
            var pl: Plan? = null
            try {
                val p = plan(rec, avoid).also { pl = it }
                val part = p.part
                val target = p.target
                // 0) hotová kopie už existuje (výpadek přišel až při ověřování) → nestahovat znovu, jen ověřit
                val haveFull = p.haveFull
                // 1) stáhnout (s pokračováním od velikosti .part)
                var done = if (haveFull) rec.key.size else local.size(part) ?: 0L
                if (done > rec.key.size) { local.delete(part); done = 0 }
                rec = store.update(rec.key) {
                    it.copy(state = FileState.STAHUJE_SE, bytesDone = done, errorReason = null, partPath = if (haveFull) null else part)
                } ?: return@withContext false
                onEvent(SyncEvent.Started(rec.key, done))
                if (!haveFull && done < rec.key.size) {
                    val from = done
                    // 503 = plný pruh v Agentovi: počkat a zkusit znovu, není to výpadek ani chyba souboru
                    retryWhileBusy { client.openFile(path, from) }.use { fs ->
                        if (fs.total >= 0 && fs.total != rec.key.size) {
                            fail(rec, "soubor na kartě má jinou velikost (${fs.total})"); return@withContext false
                        }
                        var acc = done
                        local.appendFrom(part, fs.input) { n ->
                            acc += n
                            onEvent(SyncEvent.Progress(rec.key, acc, rec.key.size))
                        }
                        done = acc
                    }
                }
                if (!haveFull) {
                    val got = local.size(part) ?: 0L
                    if (got != rec.key.size) {
                        // stream skončil dřív bez výjimky: považovat za výpadek, ne za CHYBA
                        store.update(rec.key) { it.copy(bytesDone = got) }
                        pause(rec.key, "přenos skončil předčasně ($got z ${rec.key.size} B)")
                        return@withContext null
                    }
                    local.finish(part, target)
                }
                rec = store.update(rec.key) { it.copy(state = FileState.STAZENO, localPath = target, partPath = null, bytesDone = rec.key.size) }!!

                // 2) ověřit
                if (!verifyMd5) return@withContext true
                val md5Local = local.md5(target)
                val md5Agent = retryWhileBusy { client.md5(path) }
                if (md5Local == md5Agent) {
                    store.update(rec.key) { it.copy(state = FileState.OVERENO, md5Local = md5Local, md5Agent = md5Agent) }
                    onEvent(SyncEvent.Verified(rec.key))
                    return@withContext true
                }
                // cizí (nikomu nepatřící) soubor se nemaže, jen se příště nepoužije
                if (p.adopted) avoid += target else local.delete(target)
                if (attempt >= 2) { fail(rec, "MD5 nesedí ani po opakování ($md5Local ≠ $md5Agent)"); return@withContext false }
                store.update(rec.key) { it.copy(state = FileState.NA_KARTE, bytesDone = 0, localPath = null, partPath = null) }
            } catch (e: IOException) {
                // výpadek při ověřování: kopie je celá, držet STAZENO; jinak STAHUJE_SE s offsetem .part
                val cur = pl
                val full = cur != null && local.size(cur.target) == rec.key.size && !local.exists(cur.part)
                store.update(rec.key) {
                    if (full) it.copy(state = FileState.STAZENO, localPath = cur!!.target, partPath = null, bytesDone = rec.key.size)
                    else it.copy(state = FileState.STAHUJE_SE, bytesDone = cur?.let { c -> local.size(c.part) } ?: 0L)
                }
                pause(rec.key, e.message ?: e.toString())
                return@withContext null
            }
        }
        @Suppress("UNREACHABLE_CODE") null
    }
    private fun fail(rec: FileRecord, reason: String) {
        store.update(rec.key) { it.copy(state = FileState.CHYBA, errorReason = reason, bytesDone = 0) }
        onEvent(SyncEvent.Failed(rec.key, reason))
    }

    private fun pause(key: FileKey?, reason: String) {
        if (paused.compareAndSet(false, true)) onEvent(SyncEvent.Paused(key, reason))
    }
}

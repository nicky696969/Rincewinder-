package com.nicky.rincewinder.core

import java.io.IOException

data class DeleteOutcome(val deleted: List<FileKey>, val changedOnCard: List<FileKey>, val skipped: List<Pair<FileRecord, String>>)

/**
 * Mazání z karty (UX_NAVRH, pravidla; ZADANI_F1 §5.6). Volá se až po potvrzení podržením v UI.
 * Maže jen OVERENO s existující lokální kopií, jejíž MD5 se těsně před `rm` znovu spočítá a musí sedět s MD5 z Agenta (R‑01);
 * pro každý soubor token → POST /rm; 409 = soubor se změnil, nemaže se.
 */
class DeleteFlow(
    private val client: AgentClient,
    private val store: FileStore,
    private val local: LocalFiles,
) {
    /** Co by se smazalo: pro dialog (počet, velikost, vynechané s důvodem). Nic nemaže. */
    fun preview(selected: Collection<FileRecord>) = LocalCheck(store, local).deletable(selected)

    @Throws(IOException::class)
    fun delete(selected: Collection<FileRecord>): DeleteOutcome {
        val (ok, skippedPreview) = preview(selected)
        val skipped = ArrayList(skippedPreview)
        val deleted = ArrayList<FileKey>()
        val changed = ArrayList<FileKey>()
        for (rec in ok) {
            val path = rec.cardPath
            // poslední pojistka: kopie na Pixelu musí mít pořád to MD5, které potvrdilo tělo
            val m = runCatching { local.md5(rec.localPath!!) }.getOrNull()
            if (m == null || rec.md5Agent == null || m != rec.md5Agent) {
                store.update(rec.key) { it.copy(state = FileState.LOKALNE_CHYBI, errorReason = "lokální kopie se změnila (MD5)") }
                skipped += rec to "lokální kopie se změnila (MD5)"
                continue
            }
            val token = client.rmToken(path, rec.key.size, rec.key.mtime)
            if (token == null || !client.rm(path, token)) {
                changed += rec.key
                store.update(rec.key) { it.copy(errorReason = "soubor na kartě se změnil, nesmazán") }
                continue
            }
            store.update(rec.key) { it.copy(state = FileState.SMAZANO_Z_KARTY, errorReason = null) }
            deleted += rec.key
        }
        return DeleteOutcome(deleted, changed, skipped)
    }
}

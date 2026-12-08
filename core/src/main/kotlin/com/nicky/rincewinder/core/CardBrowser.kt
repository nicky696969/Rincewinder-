package com.nicky.rincewinder.core

import java.io.IOException

/** Položka ve výpisu karty; [record] = co o souboru ví appka (stav, kopie), jen u souborů. */
data class BrowseItem(val entry: LsEntry, val record: FileRecord?)

/**
 * Procházení karty (jen čtení, `GET /ls`): strom složek s jakýmikoli soubory. Karta se tu nemění; jediný zápis
 * je zařazení souboru do fronty stahování ([enqueue]), které vytvoří záznam jako u ARW (stahuje a ověřuje stejný SyncEngine).
 */
class CardBrowser(private val client: AgentClient, private val store: FileStore) {

    @Throws(IOException::class)
    fun list(path: String, sort: SortKey = SortKey.NAZEV, descending: Boolean = false): List<BrowseItem> {
        val entries = client.ls(path)
        val known = store.all().associateBy { it.key }
        val cmp: Comparator<LsEntry> = when (sort) {
            SortKey.CAS -> compareBy { it.mtime }
            SortKey.VELIKOST -> compareBy { it.size }
            else -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        }
        val ordered = if (descending) cmp.reversed() else cmp
        return entries.sortedWith(compareByDescending<LsEntry> { it.isDir }.thenComparing(ordered))
            .map { BrowseItem(it, if (it.isDir) null else known[it.toKey()]) }
    }

    /** Nadřazená složka; null = už jsme v kořeni. */
    fun parent(path: String): String? = if (path.isEmpty()) null else path.substringBeforeLast('/', "")

    /** Přidá soubor z karty do fronty. Kořen karty nejde (cardPath by nebyl platný). */
    fun enqueue(entry: LsEntry, nowMs: Long): FileRecord? {
        if (entry.isDir || entry.dir.isEmpty()) return null
        val key = entry.toKey()
        store.get(key)?.let { return it }
        val rec = FileRecord(key, FileState.NA_KARTE, lastSeenOnCard = nowMs, firstSeen = nowMs, cardDir = entry.dir)
        store.upsert(rec)
        return rec
    }
}

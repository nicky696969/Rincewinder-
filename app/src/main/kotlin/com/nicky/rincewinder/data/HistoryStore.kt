package com.nicky.rincewinder.data

import com.nicky.rincewinder.core.History
import com.nicky.rincewinder.core.HistoryEntry
import com.nicky.rincewinder.core.HistoryKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Historie akcí a chyb (Diagnostika): řádky TSV v `filesDir/history.tsv`, nejvýš [History.MAX_LINES].
 * Zápis je synchronní a krátký (jeden řádek); ořez se dělá jednou za 200 zápisů.
 */
class HistoryStore(private val file: File) {
    private val _recent = MutableStateFlow<List<HistoryEntry>>(emptyList())
    /** Posledních [SHOWN] událostí, nejnovější první. */
    val recent: StateFlow<List<HistoryEntry>> get() = _recent
    private var writes = 0

    init {
        _recent.value = runCatching { file.readLines() }.getOrDefault(emptyList())
            .takeLast(SHOWN).mapNotNull(History::decode).reversed()
    }

    @Synchronized
    fun add(kind: HistoryKind, text: String, time: Long = System.currentTimeMillis()) {
        val e = HistoryEntry(time, kind, text)
        runCatching { file.appendText(History.encode(e) + "\n") }
        if (++writes % 200 == 0) trim()
        _recent.value = (listOf(e) + _recent.value).take(SHOWN)
    }

    @Synchronized
    fun clear() {
        file.delete()
        _recent.value = emptyList()
    }

    /** Celý soubor pro balík diagnostiky. */
    @Synchronized
    fun dump(): String = runCatching { file.readText() }.getOrDefault("")

    private fun trim() {
        val lines = runCatching { file.readLines() }.getOrNull() ?: return
        if (lines.size <= History.MAX_LINES) return
        val tmp = File(file.path + ".tmp")
        tmp.writeText(History.trim(lines).joinToString("\n", postfix = "\n"))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object { const val SHOWN = 300 }
}

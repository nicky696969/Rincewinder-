package com.nicky.rincewinder.core

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

enum class SortKey(val label: String) { CAS("čas"), NAZEV("název"), VELIKOST("velikost"), STAV("stav"), HODNOCENI("hodnocení") }

/** Filtr podle stavu (UX_NAVRH, pravidla): *Nové*, *Stažené*, *Vše* (bez „jen na Pixelu“). */
enum class StateFilter(val label: String) { NOVE("Nové"), STAZENE("Stažené"), VSE("Vše") }

enum class RejectedFilter { VSE, SKRYT, JEN }

/** Dotaz na seznam souborů: filtr + řazení. Čistá data, ukládají se do nastavení. */
data class ListQuery(
    val sort: SortKey = SortKey.CAS,
    val descending: Boolean = true,
    val state: StateFilter = StateFilter.NOVE,
    /** Hledání v názvu (bez ohledu na velikost písmen, podřetězec). */
    val text: String = "",
    /** Den `yyyy-MM-dd` (podle mtime v časové zóně telefonu); null = všechny. */
    val day: String? = null,
    /** 0 = bez filtru, 1–5 = alespoň tolik hvězd. */
    val minRating: Int = 0,
    val rejected: RejectedFilter = RejectedFilter.VSE,
    val label: String? = null,
)

data class DayGroup(val day: String, val items: List<FileRecord>)

/** Seznam souborů pro správce: filtr, řazení, seskupení po dnech a hromadný výběr. Čisté funkce, bez Androidu. */
object FileListing {

    fun dayKey(ms: Long, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = zone }.format(java.util.Date(ms))

    /** Pořadí stavů pro řazení „podle stavu“: co je potřeba řešit, první. */
    fun stateRank(s: FileState): Int = when (s) {
        FileState.CHYBA -> 0
        FileState.LOKALNE_CHYBI -> 1
        FileState.NA_KARTE -> 2
        FileState.STAHUJE_SE -> 3
        FileState.STAZENO -> 4
        FileState.OVERENO -> 5
        FileState.SMAZANO_Z_KARTY -> 6
        FileState.STARE -> 7
        FileState.NEZNAMY -> 8
    }

    fun matches(r: FileRecord, q: ListQuery, zone: TimeZone = TimeZone.getDefault()): Boolean {
        val stateOk = when (q.state) {
            StateFilter.NOVE -> r.isNew
            StateFilter.STAZENE -> r.isDownloaded
            StateFilter.VSE -> r.state != FileState.NEZNAMY
        }
        if (!stateOk) return false
        if (q.text.isNotBlank() && !r.key.name.contains(q.text.trim(), ignoreCase = true)) return false
        if (q.day != null && dayKey(r.key.mtime, zone) != q.day) return false
        if (q.minRating > 0 && r.rating < q.minRating) return false
        when (q.rejected) {
            RejectedFilter.SKRYT -> if (r.rating < 0) return false
            RejectedFilter.JEN -> if (r.rating >= 0) return false
            RejectedFilter.VSE -> {}
        }
        if (q.label != null && !q.label.equals(r.label, ignoreCase = true)) return false
        return true
    }

    fun query(records: Collection<FileRecord>, q: ListQuery, zone: TimeZone = TimeZone.getDefault()): List<FileRecord> {
        val base: Comparator<FileRecord> = when (q.sort) {
            SortKey.CAS -> compareBy { it.key.mtime }
            SortKey.NAZEV -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.key.name }
            SortKey.VELIKOST -> compareBy { it.key.size }
            SortKey.STAV -> compareBy { stateRank(it.state) }
            SortKey.HODNOCENI -> compareBy { it.rating }
        }
        val ordered = if (q.descending) base.reversed() else base
        // stabilní: při shodě podle názvu, aby se pořadí nemíchalo
        return records.filter { matches(it, q, zone) }.sortedWith(ordered.thenComparing(compareBy(String.CASE_INSENSITIVE_ORDER) { it.key.name }))
    }

    /** Seskupí už seřazený seznam po dnech (pořadí skupin i položek zůstane). */
    fun groupByDay(sorted: List<FileRecord>, zone: TimeZone = TimeZone.getDefault()): List<DayGroup> {
        val out = ArrayList<DayGroup>()
        for (r in sorted) {
            val d = dayKey(r.key.mtime, zone)
            val last = out.lastOrNull()
            if (last != null && last.day == d) out[out.lastIndex] = last.copy(items = last.items + r)
            else out += DayGroup(d, listOf(r))
        }
        return out
    }

    /** Dny, ve kterých je aspoň jeden soubor, od nejnovějšího, s počtem (nabídka filtru podle dne). */
    fun days(records: Collection<FileRecord>, zone: TimeZone = TimeZone.getDefault()): List<Pair<String, Int>> =
        records.groupingBy { dayKey(it.key.mtime, zone) }.eachCount().toList().sortedByDescending { it.first }

    // --- hromadný výběr: pracuje nad aktuálně zobrazeným seznamem, ne nad celým úložištěm ---

    fun selectAll(shown: List<FileRecord>): Set<FileKey> = shown.mapTo(LinkedHashSet()) { it.key }

    fun invert(shown: List<FileRecord>, selected: Set<FileKey>): Set<FileKey> =
        shown.filter { it.key !in selected }.mapTo(LinkedHashSet()) { it.key }

    fun selectDay(shown: List<FileRecord>, selected: Set<FileKey>, day: String, zone: TimeZone = TimeZone.getDefault()): Set<FileKey> =
        selected + shown.filter { dayKey(it.key.mtime, zone) == day }.map { it.key }

    /** Výběr smí obsahovat jen to, co je vidět: po změně filtru se skryté položky z výběru odeberou. */
    fun clamp(shown: List<FileRecord>, selected: Set<FileKey>): Set<FileKey> {
        val keys = shown.mapTo(HashSet()) { it.key }
        return selected.filterTo(LinkedHashSet()) { it in keys }
    }
}

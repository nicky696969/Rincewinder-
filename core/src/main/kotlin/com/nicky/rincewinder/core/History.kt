package com.nicky.rincewinder.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Historie akcí a chyb (modul Diagnostika). Jeden řádek = jedna událost, formát TSV:
 * `čas_ms<TAB>druh<TAB>text`. Ukládá ji app do souboru, který se ořezává na [MAX_LINES].
 */
enum class HistoryKind(val tag: String) {
    AKCE("AKCE"), CHYBA("CHYBA"), SPOJENI("LINK"), PRENOS("SIM:TX"), TELO("TĚLO");

    companion object { fun of(tag: String) = entries.firstOrNull { it.tag == tag || it.name == tag } ?: AKCE }
}

data class HistoryEntry(val time: Long, val kind: HistoryKind, val text: String)

object History {
    const val MAX_LINES = 2000

    private val ERROR_WORDS = listOf("selhal", "chyb", "nejde", "nesedí", "nedostup", "neběží", "není připojen", "error", "failed")

    /** Druh podle textu hlášky: chyby se poznají podle slov, jinak akce. */
    fun classify(text: String): HistoryKind {
        val t = text.lowercase()
        return if (ERROR_WORDS.any { it in t }) HistoryKind.CHYBA else HistoryKind.AKCE
    }

    fun encode(e: HistoryEntry): String =
        "${e.time}\t${e.kind.tag}\t${e.text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')}"

    fun decode(line: String): HistoryEntry? {
        val p = line.split('\t', limit = 3)
        if (p.size < 3) return null
        val t = p[0].toLongOrNull() ?: return null
        return HistoryEntry(t, HistoryKind.of(p[1]), p[2])
    }

    /** Ponechá posledních [max] řádků. */
    fun trim(lines: List<String>, max: Int = MAX_LINES): List<String> = if (lines.size <= max) lines else lines.takeLast(max)

    fun format(e: HistoryEntry, zone: TimeZone = TimeZone.getDefault()): String {
        val f = SimpleDateFormat("d. M. HH:mm:ss", Locale.ROOT).apply { timeZone = zone }
        return "${f.format(Date(e.time))}  [${e.kind.tag}] ${e.text}"
    }
}

/** Měření spojení Pixel ↔ Agent: latence `/ping` v ms. */
object LinkProbe {
    data class Summary(val n: Int, val okCount: Int, val minMs: Long, val medianMs: Long, val maxMs: Long)

    /** [samples]: změřené časy, null = pokus selhal. */
    fun summarize(samples: List<Long?>): Summary {
        val ok = samples.filterNotNull().sorted()
        if (ok.isEmpty()) return Summary(samples.size, 0, -1, -1, -1)
        val med = if (ok.size % 2 == 1) ok[ok.size / 2] else (ok[ok.size / 2 - 1] + ok[ok.size / 2]) / 2
        return Summary(samples.size, ok.size, ok.first(), med, ok.last())
    }
}

package com.nicky.rincewinder.core

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Vzor jména kopie na Pixelu. Značky: `{orig}` jméno z karty bez přípony, `{ext}` přípona, `{date}` `yyyy-MM-dd`,
 * `{time}` `HH-mm-ss`, `{dir}` složka na kartě, `{n}` pořadí ve výběru (3 místa). Chybí‑li přípona, doplní se původní.
 * Nebezpečné znaky se nahradí; prázdné jméno a „.“ / „..“ jsou chyba.
 */
object NamePattern {
    const val DEFAULT = "{orig}.{ext}"
    private val TOKENS = setOf("orig", "ext", "date", "time", "dir", "n")
    private val BAD = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]")

    /** Chyba vzoru česky, nebo null, když je v pořádku. */
    fun validate(pattern: String): String? {
        if (pattern.isBlank()) return "Vzor je prázdný"
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '{') {
                val end = pattern.indexOf('}', i)
                if (end < 0) return "Chybí zavírací }"
                val t = pattern.substring(i + 1, end)
                if (t !in TOKENS) return "Neznámá značka {$t} (platí: ${TOKENS.joinToString { "{$it}" }})"
                i = end
            } else if (c == '}') return "Přebývá }"
            i++
        }
        if (!pattern.contains("{orig}") && !pattern.contains("{n}") && !pattern.contains("{time}"))
            return "Vzor musí obsahovat {orig}, {time} nebo {n}, jinak by se jména opakovala"
        return null
    }

    fun apply(pattern: String, rec: FileRecord, index: Int = 1, zone: TimeZone = TimeZone.getDefault()): String =
        apply(pattern, rec.key.name, rec.key.mtime, rec.cardDir.substringAfterLast('/'), index, zone)

    fun apply(pattern: String, name: String, mtime: Long, dirName: String = "", index: Int = 1, zone: TimeZone = TimeZone.getDefault()): String {
        val stem = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) name.substringAfterLast('.') else ""
        fun fmt(f: String) = SimpleDateFormat(f, Locale.ROOT).apply { timeZone = zone }.format(java.util.Date(mtime))
        var out = pattern
            .replace("{orig}", stem).replace("{ext}", ext)
            .replace("{date}", fmt("yyyy-MM-dd")).replace("{time}", fmt("HH-mm-ss"))
            .replace("{dir}", dirName).replace("{n}", index.toString().padStart(3, '0'))
        out = BAD.replace(out, "_").trim().trim('.').trim()
        if (ext.isNotEmpty() && !out.endsWith(".$ext", ignoreCase = true)) out += ".$ext"
        return out
    }

    /** Jméno je použitelné jako název souboru. */
    fun validName(name: String): String? = when {
        name.isBlank() -> "Jméno je prázdné"
        name == "." || name == ".." -> "Neplatné jméno"
        BAD.containsMatchIn(name) -> "Jméno obsahuje zakázaný znak (\\ / : * ? \" < > |)"
        name.length > 200 -> "Jméno je příliš dlouhé"
        else -> null
    }
}

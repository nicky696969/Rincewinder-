package com.nicky.rincewinder.core

import java.util.Locale

/**
 * OPTIC — sklo a clona k sérii (modul STRAYLIGHT, rozhodnutí Nickyho 8.–9. 12. 2026).
 * Manuální sklo bez kontaktů nechává v EXIF `FNumber` = 0 (Doloženo, TrapFocus), proto se značka
 * skla a clony zapisuje k snímkům ručně. V telefonu jen jako značka do XMP sidecaru (CLAUDE.md:
 * „kód objektivu … do sidecaru. Jen značka.“); plný zápis EXIF dělá EXIF Lens Tagger / lens_core.
 */
data class Lens(
    /** Kód z registru objektivů, např. `TAK50`. */
    val code: String,
    val name: String,
    /** Největší otvor, např. 1.4. */
    val fMax: Double,
    /** Nejmenší otvor, např. 16. */
    val fMin: Double = 16.0,
)

object Optic {
    /** Celé clonové stupně, jak bývají vyryté na kroužku. */
    val FULL_STOPS = doubleArrayOf(1.0, 1.4, 2.0, 2.8, 4.0, 5.6, 8.0, 11.0, 16.0, 22.0, 32.0, 45.0, 64.0)

    private val CODE = Regex("^[A-Z0-9][A-Z0-9_-]{0,15}$")

    fun validCode(code: String) = CODE.matches(code)

    /**
     * Čísla na clonovém kroužku: největší otvor (i mimo řadu, např. 1.8 nebo 3.5) a pak celé stupně
     * až po nejmenší otvor. Stupeň bližší než 10 % k největšímu otvoru se vynechá, aby se čísla nepletla (2 po 1.8 zůstane).
     */
    fun stops(fMax: Double, fMin: Double): List<Double> {
        require(fMax > 0 && fMin >= fMax) { "neplatný rozsah clon" }
        val out = mutableListOf(fMax)
        for (s in FULL_STOPS) if (s > fMax * 1.1 && s <= fMin * 1.001) out += s
        if (out.last() < fMin * 0.999) out += fMin
        return out
    }

    fun stops(lens: Lens) = stops(lens.fMax, lens.fMin)

    /** `1.4`, `2`, `2.8`, `5.6`, `11` — tečka jako na kroužku a v HUDu. */
    fun format(f: Double): String {
        val r = Math.round(f * 10) / 10.0
        return if (r == Math.floor(r)) r.toLong().toString() else String.format(Locale.ROOT, "%.1f", r)
    }

    /** Relativní průměr otvoru 0–1 (průměr ∝ 1/f), pro kresbu lamel. */
    fun opening(f: Double, fMax: Double): Double = (fMax / f).coerceIn(0.0, 1.0)

    /** Zápis do HUDu podle glosáře STRAYLIGHT: `[OPT:TAK50 f/2]`. */
    fun tag(code: String?, f: Double?): String = when {
        code == null && f == null -> "[OPT:—]"
        f == null -> "[OPT:$code]"
        code == null -> "[OPT:f/${format(f)}]"
        else -> "[OPT:$code f/${format(f)}]"
    }

    data class ParseResult(val lenses: List<Lens>, val errors: List<String>)

    /**
     * Seznam skel z textu (CSV export registru nebo ručně): `KÓD;Název;fmax;fmin` (oddělovač `;`, `,` nebo tabulátor,
     * desetinná čárka i tečka, fmin volitelné). Řádek bez čísla na místě fmax je hlavička nebo poznámka a přeskočí se.
     */
    fun parse(text: String): ParseResult {
        val lenses = LinkedHashMap<String, Lens>()
        val errors = mutableListOf<String>()
        text.lineSequence().forEachIndexed { i, raw ->
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val sep = when { ';' in line -> ";"; '\t' in line -> "\t"; else -> "," }
            val cols = splitCsv(line, sep[0]).map { it.trim().trim('"') }
            if (cols.size < 3) { errors += "řádek ${i + 1}: málo sloupců"; return@forEachIndexed }
            // u oddělovače „,“ by desetinná čárka rozdělila číslo (1,4 → 1 a 4): víc než 4 sloupce je chyba
            if (sep == "," && cols.size > 4) { errors += "řádek ${i + 1}: nejednoznačné čárky, použij středník"; return@forEachIndexed }
            val fMax = num(cols[2])
            if (fMax == null) { if (i > 0) errors += "řádek ${i + 1}: chybí největší clona"; return@forEachIndexed }
            val code = cols[0].uppercase()
            if (!validCode(code)) { errors += "řádek ${i + 1}: kód „${cols[0]}“ není platný (A–Z, 0–9, - _)"; return@forEachIndexed }
            val fMin = cols.getOrNull(3)?.let(::num) ?: 16.0
            if (fMax <= 0 || fMin < fMax || fMax > 64) { errors += "řádek ${i + 1}: clony $fMax–$fMin nedávají smysl"; return@forEachIndexed }
            lenses[code] = Lens(code, cols[1].ifBlank { code }, fMax, fMin)
        }
        return ParseResult(lenses.values.toList(), errors)
    }

    fun encode(lenses: List<Lens>): String =
        lenses.joinToString("\n") { "${it.code};${it.name.replace(";", ",")};${format(it.fMax)};${format(it.fMin)}" }

    private fun num(s: String): Double? = s.replace(',', '.').removePrefix("f/").removePrefix("F/").trim().toDoubleOrNull()

    /** CSV s jednoduchými uvozovkami: oddělovač uvnitř "…" nedělí sloupec. */
    private fun splitCsv(line: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var q = false
        for (c in line) {
            when {
                c == '"' -> q = !q
                c == sep && !q -> { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        out += cur.toString()
        return out
    }
}

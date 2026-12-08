package com.nicky.rincewinder.core

enum class ViewMode(val label: String) { MRIZKA("mřížka"), SEZNAM("seznam") }

/**
 * Pravidla pro nastavení z telefonu (hodnoty ukládá `Prefs` v :app). Všechno se tu ořezává na bezpečné meze,
 * takže poškozená nebo ručně změněná hodnota nic nerozbije.
 */
object SettingsRules {
    /** Víc než 2 souběžná stahování nebyla na těle měřena (karta FuFsys vrací EBUSY při mnoha otevřených souborech). */
    const val MAX_PARALLEL = 2
    const val MIN_COLUMNS = 2
    const val MAX_COLUMNS = 3

    fun parallel(v: Int) = v.coerceIn(1, MAX_PARALLEL)
    fun columns(v: Int) = v.coerceIn(MIN_COLUMNS, MAX_COLUMNS)

    /** Přípony ze zaškrtávátka: ARW vždy, JPG volitelně. */
    fun fileTypes(includeJpg: Boolean): Set<String> = if (includeJpg) FileTypes.ARW_JPG else FileTypes.ARW

    /** Vzor jména pro stahování: chyba česky, nebo null. `{n}` jen při hromadném přejmenování (při stahování nemá smysl). */
    fun downloadPatternError(pattern: String): String? =
        NamePattern.validate(pattern) ?: if (pattern.contains("{n}")) "{n} jde jen při hromadném přejmenování" else null

    /** Jméno kopie při stažení podle vzoru; neplatný vzor = původní jméno z karty. */
    fun downloadNamer(pattern: String, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): (FileRecord) -> String =
        if (downloadPatternError(pattern) != null) { rec -> rec.key.name }
        else { rec -> NamePattern.apply(pattern, rec, 1, zone).ifBlank { rec.key.name } }

    /** Hodnota z nabídky Sony API pro popisek: jednotky nejsou doložené, proto se píše surová hodnota a odhad. */
    fun autoPowerOffLabel(value: Int): String = when {
        value >= 60 && value % 60 == 0 -> "$value (patrně s, ${value / 60} min)"
        else -> "$value (patrně s)"
    }
}

package com.nicky.rincewinder.data

import android.content.Context
import androidx.core.content.edit
import com.nicky.rincewinder.core.ListQuery
import com.nicky.rincewinder.core.NamePattern
import com.nicky.rincewinder.core.SettingsRules
import com.nicky.rincewinder.core.SortKey
import com.nicky.rincewinder.core.StateFilter
import com.nicky.rincewinder.core.ViewMode

/** Profil těla a nastavení (UX_NAVRH „Profily těla“): mac, poslední IP, klíč z QR, poslední rychlost, složka SAF. */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("rincewinder", Context.MODE_PRIVATE)

    var onboarded: Boolean
        get() = p.getBoolean("onboarded", false)
        set(v) = p.edit { putBoolean("onboarded", v) }

    /** Strom SAF (`Pictures/Rincewinder`), null = nevybráno. */
    var treeUri: String?
        get() = p.getString("treeUri", null)
        set(v) = p.edit { putString("treeUri", v) }

    var bodyMac: String?
        get() = p.getString("bodyMac", null)
        set(v) = p.edit { putString("bodyMac", v) }

    var lastIp: String?
        get() = p.getString("lastIp", null)
        set(v) = p.edit { putString("lastIp", v) }

    /** Klíč z QR (`&k=`), nutný pro mazání na Agentu se `secured: true`. */
    var agentKey: String?
        get() = p.getString("agentKey", null)
        set(v) = p.edit { putString("agentKey", v) }

    /** Poslední naměřená rychlost pro ETA na Domů; 0 = neměřeno. */
    var lastMbps: Float
        get() = p.getFloat("lastMbps", 0f)
        set(v) = p.edit { putFloat("lastMbps", v) }

    var lastTransferSummary: String?
        get() = p.getString("lastTransfer", null)
        set(v) = p.edit { putString("lastTransfer", v) }

    /** První spárování proběhlo (volba „od dneška / vše / nic“ už byla položena). */
    var firstPairingDone: Boolean
        get() = p.getBoolean("firstPairingDone", false)
        set(v) = p.edit { putBoolean("firstPairingDone", v) }

    /** Sledovaná veřejná GitHub repa (`owner/repo`) pro instalaci APK; výchozí = vlastní repo Rincewinderu. */
    var ghRepos: List<String>
        get() = (p.getString("ghRepos", null) ?: DEFAULT_REPO).lineSequence().filter { it.isNotBlank() }.toList()
        set(v) = p.edit { putString("ghRepos", v.distinct().joinToString("\n")) }

    // --- Nastavení (docs/NAVRH_F6): zobrazení souborů, stahování ---

    var viewMode: ViewMode
        get() = runCatching { ViewMode.valueOf(p.getString("viewMode", null) ?: "") }.getOrDefault(ViewMode.MRIZKA)
        set(v) = p.edit { putString("viewMode", v.name) }

    var gridColumns: Int
        get() = SettingsRules.columns(p.getInt("gridColumns", 2))
        set(v) = p.edit { putInt("gridColumns", SettingsRules.columns(v)) }

    var groupByDay: Boolean
        get() = p.getBoolean("groupByDay", false)
        set(v) = p.edit { putBoolean("groupByDay", v) }

    var sortKey: SortKey
        get() = runCatching { SortKey.valueOf(p.getString("sortKey", null) ?: "") }.getOrDefault(SortKey.CAS)
        set(v) = p.edit { putString("sortKey", v.name) }

    var sortDescending: Boolean
        get() = p.getBoolean("sortDesc", true)
        set(v) = p.edit { putBoolean("sortDesc", v) }

    var defaultFilter: StateFilter
        get() = runCatching { StateFilter.valueOf(p.getString("defaultFilter", null) ?: "") }.getOrDefault(StateFilter.NOVE)
        set(v) = p.edit { putString("defaultFilter", v.name) }

    /** Počet souběžných stahování (1–2). */
    var parallel: Int
        get() = SettingsRules.parallel(p.getInt("parallel", 2))
        set(v) = p.edit { putInt("parallel", SettingsRules.parallel(v)) }

    /** Sledovat vedle ARW i JPG (JPG nemá náhled z karty, jen název a velikost). */
    var syncJpg: Boolean
        get() = p.getBoolean("syncJpg", false)
        set(v) = p.edit { putBoolean("syncJpg", v) }

    val fileTypes: Set<String> get() = SettingsRules.fileTypes(syncJpg)

    /** Vzor jména kopie při stažení; výchozí = jméno z karty. Neplatný uložený vzor se ignoruje. */
    var namePattern: String
        get() = (p.getString("namePattern", null) ?: NamePattern.DEFAULT).takeIf { SettingsRules.downloadPatternError(it) == null } ?: NamePattern.DEFAULT
        set(v) = p.edit { putString("namePattern", v) }

    /** Paleta STRAYLIGHT: false = NOC (jantar na černé, výchozí), true = DAY:HI-CON (bílá a ledový azur, bez průhledností). */
    var dayHiCon: Boolean
        get() = p.getBoolean("dayHiCon", false)
        set(v) = p.edit { putBoolean("dayHiCon", v) }

    /** OPTIC: skla v appce (15–20 nejpoužívanějších, přání Nickyho 8. 12.). Formát `KÓD;název;fmax;fmin` po řádcích. */
    var lenses: List<com.nicky.rincewinder.core.Lens>
        get() = com.nicky.rincewinder.core.Optic.parse(p.getString("lenses", null) ?: DEFAULT_LENSES).lenses
        set(v) = p.edit { putString("lenses", com.nicky.rincewinder.core.Optic.encode(v)) }

    /** OPTIC: naposledy použité sklo a clona (výchozí volba dialogu). */
    var lastLens: String?
        get() = p.getString("lastLens", null)
        set(v) = p.edit { putString("lastLens", v) }

    var lastF: Double?
        get() = p.getString("lastFs", null)?.toDoubleOrNull()?.takeIf { it > 0 }
        set(v) = p.edit { putString("lastFs", v?.let { com.nicky.rincewinder.core.Optic.format(it) }) }

    /** Výchozí dotaz na seznam souborů podle uloženého nastavení. */
    fun defaultQuery() = ListQuery(sort = sortKey, descending = sortDescending, state = defaultFilter)

    companion object {
        const val DEFAULT_REPO = "nicky696969/Rincewinder-"
        /** Jediné sklo jisté z profilu (Super-Takumar 50/1.4); ostatní si Nicky doplní nebo vloží z registru. */
        const val DEFAULT_LENSES = "TAK50;Super-Takumar 50/1.4;1.4;16"
    }
}

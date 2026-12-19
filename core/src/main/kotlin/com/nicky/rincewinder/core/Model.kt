package com.nicky.rincewinder.core

/** Stavy souboru podle docs/UX_NAVRH.md („Datový model stavů souboru“). Názvy jsou úmyslně české, 1:1 s dokumentem. */
enum class FileState {
    NA_KARTE,
    STAHUJE_SE,
    STAZENO,
    OVERENO,
    SMAZANO_Z_KARTY,
    CHYBA,
    STARE,
    LOKALNE_CHYBI,
    NEZNAMY,
}

/** Klíč souboru na kartě. Mezi cestami (Wi‑Fi × OTG) se párují jen [name] + [size]; [mtime] je informativní. */
data class FileKey(val name: String, val size: Long, val mtime: Long) {
    /** Klíč pro párování mezi cestami. */
    val crossPathKey: String get() = "$name:$size"
}

data class FileRecord(
    val key: FileKey,
    val state: FileState,
    val localPath: String? = null,
    val md5Agent: String? = null,
    val md5Local: String? = null,
    val bytesDone: Long = 0,
    val errorReason: String? = null,
    val lastSeenOnCard: Long = 0,
    val firstSeen: Long = 0,
    /** Složka na kartě (např. `DCIM/10361107`). A7 II s datovým formátem složek ukládá do více složek najednou. */
    val cardDir: String = DEFAULT_CARD_DIR,
    /** Rozdělané stahování: cesta k `.part` (může ležet v jiné složce než dnešní, R‑02). null = žádné. */
    val partPath: String? = null,
    /** Hodnocení: −1 odmítnuto, 0 bez hodnocení, 1–5 hvězdy. Zapisuje se do XMP sidecaru vedle kopie. */
    val rating: Int = 0,
    /** Barevný štítek (XMP `xmp:Label`: Red, Yellow, Green, Blue, Purple); null = žádný. */
    val label: String? = null,
    val keywords: List<String> = emptyList(),
    /** Ruční přepsání otočení (hodnota EXIF Orientation: 1, 3, 6, 8); 0 = podle ARW. */
    val orientation: Int = 0,
    /** OPTIC: kód skla z registru (např. `TAK50`); null = neurčeno. */
    val lensCode: String? = null,
    /** OPTIC: clona, při které snímek vznikl; null = neurčeno. */
    val fNumber: Double? = null,
) {
    /** Má záznam něco, co patří do sidecaru? */
    val hasMeta: Boolean get() = rating != 0 || label != null || keywords.isNotEmpty() || orientation != 0 || lensCode != null || fNumber != null

    /** Cesta souboru pro Agenta. */
    val cardPath: String get() = "$cardDir/${key.name}"

    /** Jedna definice „nové“ pro tlačítko, počet na Domů i filtr (UX_NAVRH, pravidla). */
    val isNew: Boolean
        get() = state == FileState.NA_KARTE || state == FileState.CHYBA ||
            state == FileState.STAHUJE_SE || state == FileState.LOKALNE_CHYBI

    /** Filtr *Stažené*. */
    val isDownloaded: Boolean
        get() = state == FileState.STAZENO || state == FileState.OVERENO || state == FileState.SMAZANO_Z_KARTY

    /** Mazat z karty jde jen ověřené; existenci lokální kopie znovu ověří [LocalCheck] těsně před dialogem. */
    val isDeletable: Boolean get() = state == FileState.OVERENO
}

/** Výchozí složka (standardní formát složek Sony); se zapnutým datovým formátem jsou to `DCIM/1nnYMMDD`. */
const val DEFAULT_CARD_DIR = "DCIM/100MSDCF"

/** Souhrn pro Domů: „23 nových ARW · 1,1 GB“. */
data class NewSummary(val count: Int, val bytes: Long)

fun Collection<FileRecord>.newSummary(): NewSummary {
    val new = filter { it.isNew }
    return NewSummary(new.size, new.sumOf { it.key.size - it.bytesDone })
}

/** Prahy z UX_WIREFRAMES §10: nad 50 souborů nebo 2 GB Domů nabídne kabel místo Wi‑Fi. */
object Thresholds {
    const val TOO_MANY_FILES = 50
    const val TOO_MANY_BYTES = 2L * 1024 * 1024 * 1024
    fun tooMuchForWifi(s: NewSummary) = s.count > TOO_MANY_FILES || s.bytes > TOO_MANY_BYTES
}

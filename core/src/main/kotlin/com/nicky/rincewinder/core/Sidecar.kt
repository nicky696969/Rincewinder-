package com.nicky.rincewinder.core

import java.io.ByteArrayInputStream
import java.io.IOException

/** Hodnoty pro úpravy metadat (hodnocení, štítek, otočení). RAW se nikdy nemění, vše jde jen do XMP sidecaru. */
object FileMeta {
    val LABELS = listOf("Red", "Yellow", "Green", "Blue", "Purple")

    /** Hodnota EXIF Orientation pro otočení o [deg] stupňů po směru hodin (0 = beze změny = 1). */
    fun exifForDegrees(deg: Int): Int = when (((deg % 360) + 360) % 360) {
        90 -> 6
        180 -> 3
        270 -> 8
        else -> 1
    }

    /** Efektivní otočení záznamu ve stupních: ruční přepsání má přednost před hodnotou z ARW ([arwDegrees]). */
    fun effectiveDegrees(rec: FileRecord, arwDegrees: Int): Int =
        if (rec.orientation != 0) ArwOrientation.degrees(rec.orientation) else arwDegrees

    /** Nová hodnota orientace po otočení o [step] stupňů z efektivního stavu. */
    fun rotated(rec: FileRecord, arwDegrees: Int, step: Int): Int = exifForDegrees(effectiveDegrees(rec, arwDegrees) + step)
}

sealed interface SidecarResult {
    data class Written(val path: String) : SidecarResult
    data object Removed : SidecarResult
    data object Unchanged : SidecarResult
    /** Vedle kopie leží cizí `.xmp` (Lightroom, ExifTool…): nepřepisuje se. */
    data object ForeignKept : SidecarResult
    data object NoCopy : SidecarResult
}

/**
 * XMP sidecar vedle lokální kopie: `NCK01518.ARW` → `NCK01518.xmp` (Adobe / ExifTool). Zapisují se jen údaje,
 * které appka sama upravuje (hodnocení, štítek, klíčová slova, otočení, OPTIC značka skla a clony); plný EXIF dělá lens_core.
 * Přepisuje se jen vlastní sidecar (značka [MARKER]); cizí se nechá být.
 */
object Sidecar {
    const val MARKER = "rincewinder-sidecar"

    fun nameFor(rawName: String) = rawName.substringBeforeLast('.', rawName) + ".xmp"

    /** Sidecar jen k RAW: JPG nese XMP v sobě a `X.JPG` by sdílel `X.xmp` s `X.ARW` (revize 19. 12.). */
    fun appliesTo(name: String) = FileTypes.ext(name) !in setOf("JPG", "JPEG")

    fun isOurs(bytes: ByteArray?) = bytes != null && String(bytes, Charsets.UTF_8).contains(MARKER)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun render(rec: FileRecord): String {
        val attrs = StringBuilder()
        if (rec.rating != 0) attrs.append(" xmp:Rating=\"${rec.rating.coerceIn(-1, 5)}\"")
        rec.label?.let { attrs.append(" xmp:Label=\"${esc(it)}\"") }
        if (rec.orientation != 0) attrs.append(" tiff:Orientation=\"${rec.orientation}\"")
        // OPTIC: jen značka ve vlastním jmenném prostoru; plný zápis EXIF dělá EXIF Lens Tagger / lens_core
        rec.lensCode?.let { attrs.append(" rw:LensCode=\"${esc(it)}\"") }
        rec.fNumber?.let { attrs.append(" rw:FNumber=\"${Optic.format(it)}\"") }
        val kw = if (rec.keywords.isEmpty()) "" else
            "\n   <dc:subject><rdf:Bag>" + rec.keywords.joinToString("") { "<rdf:li>${esc(it)}</rdf:li>" } + "</rdf:Bag></dc:subject>"
        return """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Rincewinder">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
   xmlns:xmp="http://ns.adobe.com/xap/1.0/"
   xmlns:dc="http://purl.org/dc/elements/1.1/"
   xmlns:tiff="http://ns.adobe.com/tiff/1.0/"
   xmlns:rw="https://github.com/nicky696969/Rincewinder-/ns/1.0/"
   rw:Generator="$MARKER"$attrs>$kw
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>
"""
    }

    /** Cesta sidecaru ke kopii [rawPath]. */
    fun pathFor(fs: LocalFiles, rawPath: String) = fs.siblingPath(rawPath, nameFor(fs.nameOf(rawPath)))

    /** Srovná sidecar s [rec]: zapíše, odstraní (když už není co zapisovat) nebo nechá. */
    @Throws(IOException::class)
    fun sync(fs: LocalFileOps, rec: FileRecord): SidecarResult {
        if (!appliesTo(rec.key.name)) return SidecarResult.Unchanged
        val raw = rec.localPath ?: return SidecarResult.NoCopy
        if (!fs.exists(raw)) return SidecarResult.NoCopy
        val sc = pathFor(fs, raw)
        val existing = fs.readHead(sc)
        if (existing != null && !isOurs(existing)) return SidecarResult.ForeignKept
        if (!rec.hasMeta) {
            return if (existing != null) { fs.delete(sc); SidecarResult.Removed } else SidecarResult.Unchanged
        }
        val bytes = render(rec).toByteArray(Charsets.UTF_8)
        if (existing != null && existing.contentEquals(bytes)) return SidecarResult.Unchanged
        val part = "$sc.part"
        fs.delete(part)
        try {
            fs.appendFrom(part, ByteArrayInputStream(bytes))
            if (existing != null && !fs.delete(sc)) throw IOException("starý sidecar nejde nahradit")
            fs.finish(part, sc)
        } catch (e: IOException) {
            fs.delete(part); throw e
        }
        return SidecarResult.Written(sc)
    }
}

package com.nicky.rincewinder.data

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import androidx.documentfile.provider.DocumentFile
import com.nicky.rincewinder.core.LocalEntry
import com.nicky.rincewinder.core.LocalFileOps
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lokální úložiště přes SAF: strom `Pictures/Rincewinder` (onboarding 1/3), každý přenos podsložka s datem.
 * Cesty = `<uri složky>#<název souboru>`; složka se vždy bere **z cesty**, ne z „dnešní“ ([dateDir] se používá jen
 * pro nové soubory), takže kopii ze včerejška jde najít, ověřit i smazat kdykoli (R‑02).
 * `.part` se připisuje v režimu "wa" (append).
 *
 * Výpis složky se na 5 s pamatuje (`DocumentFile.findFile` ptá poskytovatele na každý soubor zvlášť, hromadné operace by
 * byly kvadratické) a po každé vlastní změně složky se zahodí.
 *
 * Neověřeno na zařízení: `DocumentFile.fromTreeUri` s URI podsložky (náhradní cesta, hlavní je hledání mezi dětmi kořene),
 * `renameTo` a kopie přes `openFileDescriptor`.
 */
class SafLocalFiles(private val ctx: Context, treeUri: Uri, private val dateDir: String = today()) : LocalFileOps {
    private val resolver = ctx.contentResolver
    private val root = DocumentFile.fromTreeUri(ctx, treeUri) ?: throw IOException("strom SAF nedostupný")
    private val dirs = HashMap<String, DocumentFile>()

    private class Listing(val at: Long, val byName: Map<String, DocumentFile>)
    private val listings = HashMap<String, Listing>()

    /** Dnešní složka pro nové soubory; vytvoří se až při prvním použití. */
    private val dir: DocumentFile by lazy {
        (root.findFile(dateDir)?.takeIf { it.isDirectory } ?: root.createDirectory(dateDir)
            ?: throw IOException("nejde vytvořit složku $dateDir")).also { synchronized(this) { dirs[it.uri.toString()] = it } }
    }
    val dirName: String get() = dir.name ?: ""

    /** Cesta = "<uri složky>#<název souboru>"; dokument může ještě neexistovat. */
    override fun targetPath(name: String) = "${dir.uri}#$name"
    override fun partPath(name: String) = "${dir.uri}#$name.part"
    override fun rootPath(): String = root.uri.toString()
    override fun siblingPath(path: String, name: String) = path.substringBeforeLast('#') + "#" + name
    override fun nameOf(path: String): String = path.substringAfterLast('#')
    override fun parentOf(path: String): String = path.substringBeforeLast('#')

    /** Složka podle URI z cesty: kořen, přímé děti kořene, jinak `fromTreeUri` (vnořené složky). */
    @Synchronized
    private fun dirDoc(uri: String): DocumentFile? {
        if (uri.isEmpty()) return null
        dirs[uri]?.let { return it }
        val found = when {
            uri == root.uri.toString() -> root
            else -> children(root.uri.toString(), root).values.firstOrNull { it.isDirectory && it.uri.toString() == uri }
                ?: runCatching { DocumentFile.fromTreeUri(ctx, Uri.parse(uri)) }.getOrNull()?.takeIf { it.isDirectory && it.exists() }
        }
        found?.let { dirs[uri] = it }
        return found
    }

    @Synchronized
    private fun children(uri: String, d: DocumentFile): Map<String, DocumentFile> {
        val now = System.currentTimeMillis()
        listings[uri]?.let { if (now - it.at < LISTING_TTL_MS) return it.byName }
        val m = LinkedHashMap<String, DocumentFile>()
        for (f in d.listFiles()) f.name?.let { m[it] = f }
        listings[uri] = Listing(now, m)
        return m
    }

    /** Složka se změnila (vznik, přejmenování, smazání souboru): výpis se příště načte znovu. */
    @Synchronized
    private fun touched(dirUri: String) { listings.remove(dirUri) }

    private fun child(dirUri: String, d: DocumentFile, name: String): DocumentFile? = children(dirUri, d)[name]

    private fun find(path: String): DocumentFile? {
        val u = parentOf(path)
        val d = dirDoc(u) ?: return null
        return child(u, d, nameOf(path))?.takeIf { it.isFile }
    }

    override fun exists(path: String) = find(path) != null
    override fun size(path: String): Long? = find(path)?.length()

    override fun md5(path: String): String {
        val doc = find(path) ?: throw IOException("chybí $path")
        val md = MessageDigest.getInstance("MD5")
        resolver.openInputStream(doc.uri)?.use { inp ->
            val buf = ByteArray(65536)
            while (true) { val n = inp.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
        } ?: throw IOException("nejde číst $path")
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    override fun appendFrom(path: String, input: InputStream, onProgress: (Long) -> Unit): Long {
        val name = nameOf(path)
        val u = parentOf(path)
        val d = dirDoc(u) ?: throw IOException("složka nedostupná: $path")
        val existing = find(path)
        val doc = existing ?: d.createFile("application/octet-stream", name)?.also { touched(u) } ?: throw IOException("nejde vytvořit $name")
        // SAF někdy vytvoří "name.part" jako "name.part (1)" nebo doplní příponu; ověřit název
        if (doc.name != name) { doc.delete(); touched(u); throw IOException("SAF přejmenoval $name na ${doc.name}") }
        var total = 0L
        val pfd: ParcelFileDescriptor = resolver.openFileDescriptor(doc.uri, "wa") ?: throw IOException("nejde otevřít $name")
        pfd.use { fd ->
            FileOutputStream(fd.fileDescriptor).use { out ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                    onProgress(n.toLong())
                }
                out.fd.sync()
            }
        }
        return total
    }

    override fun finish(partPath: String, finalPath: String) {
        val finalName = nameOf(finalPath)
        val u = parentOf(partPath)
        if (u != parentOf(finalPath)) throw IOException("cíl je v jiné složce než $partPath")
        if (find(finalPath) != null) throw IOException("cíl už existuje, nepřepisuji: $finalName")
        val part = find(partPath) ?: throw IOException("chybí $partPath")
        val ok = part.renameTo(finalName)
        touched(u)
        if (!ok) throw IOException("nejde přejmenovat na $finalName")
    }

    override fun delete(path: String): Boolean {
        val ok = find(path)?.delete() ?: false
        touched(parentOf(path))
        return ok
    }

    override fun freeBytes(): Long = try {
        val sm = ctx.getSystemService(StorageManager::class.java)
        sm.getAllocatableBytes(sm.getUuidForPath(ctx.filesDir))
    } catch (_: Exception) {
        ctx.filesDir.usableSpace
    }

    // --- správce souborů ---

    override fun list(dirPath: String?): List<LocalEntry> {
        val u = dirPath ?: root.uri.toString()
        val d = if (dirPath == null) root else dirDoc(dirPath) ?: throw IOException("složka nedostupná")
        touched(u) // výpis pro člověka je vždy čerstvý
        return children(u, d).values.map { f ->
            val n = f.name ?: ""
            if (f.isDirectory) LocalEntry(f.uri.toString(), n, true, 0, f.lastModified())
            else LocalEntry("$u#$n", n, false, f.length(), f.lastModified())
        }.sortedWith(compareByDescending<LocalEntry> { it.isDir }.thenBy { it.name.lowercase() })
    }

    override fun rename(path: String, newName: String): String {
        val u = parentOf(path)
        val doc = find(path) ?: throw IOException("soubor chybí")
        val d = dirDoc(u) ?: throw IOException("složka nedostupná")
        if (child(u, d, newName) != null) throw IOException("cíl už existuje: $newName")
        val ok = doc.renameTo(newName)
        touched(u)
        if (!ok) throw IOException("nejde přejmenovat na $newName")
        if (child(u, d, newName)?.isFile != true) throw IOException("SAF přejmenoval soubor jinak než na $newName")
        return siblingPath(path, newName)
    }

    override fun copyTo(path: String, destDirPath: String, newName: String?): String {
        val src = find(path) ?: throw IOException("soubor chybí")
        val dd = dirDoc(destDirPath) ?: throw IOException("cílová složka nedostupná")
        val name = newName ?: nameOf(path)
        if (child(destDirPath, dd, name) != null) throw IOException("cíl už existuje: $name")
        val partP = "$destDirPath#$name.part"
        delete(partP)
        try {
            val inp = resolver.openInputStream(src.uri) ?: throw IOException("nejde číst zdroj")
            inp.use { appendFrom(partP, it) }
            val got = size(partP)
            if (got != src.length()) throw IOException("kopie není celá ($got z ${src.length()} B)")
            val part = find(partP) ?: throw IOException("chybí kopie")
            val ok = part.renameTo(name)
            touched(destDirPath)
            if (!ok) throw IOException("nejde dokončit kopii $name")
        } catch (e: IOException) {
            delete(partP); throw e
        }
        return "$destDirPath#$name"
    }

    override fun mkdir(parentDirPath: String?, name: String): String {
        val u = parentDirPath ?: root.uri.toString()
        val parent = if (parentDirPath == null) root else dirDoc(parentDirPath) ?: throw IOException("složka nedostupná")
        child(u, parent, name)?.takeIf { it.isDirectory }?.let { return it.uri.toString() }
        val made = parent.createDirectory(name) ?: throw IOException("složku nejde vytvořit: $name")
        touched(u)
        return made.uri.toString()
    }

    override fun readHead(path: String, max: Int): ByteArray? {
        val doc = find(path) ?: return null
        return resolver.openInputStream(doc.uri)?.use { it.readNBytes(max) }
    }

    companion object {
        private const val LISTING_TTL_MS = 5_000L
        fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
    }
}

package com.nicky.rincewinder.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Lokální úložiště RAWů na Pixelu. Rozhraní, protože v :app je to SAF (DocumentFile), v testech obyčejné soubory.
 * Cesty jsou neprůhledné řetězce pro volajícího; [targetPath]/[partPath] je vytváří.
 * Složka se vždy bere **z cesty** (ne z „dnes“): kopie ze včerejška musí jít najít, ověřit a smazat i dnes (R‑02).
 */
interface LocalFiles {
    fun targetPath(name: String): String
    fun partPath(name: String): String = targetPath(name) + ".part"
    /** Cesta souboru [name] ve stejné složce jako [path] (soubor nemusí existovat). */
    fun siblingPath(path: String, name: String): String
    /** Název souboru z cesty. */
    fun nameOf(path: String): String
    /** Cesta složky, ve které soubor [path] leží (stejný tvar jako [LocalEntry.path] složky). */
    fun parentOf(path: String): String
    fun exists(path: String): Boolean
    fun size(path: String): Long?
    @Throws(IOException::class) fun md5(path: String): String
    /** Připíše data ze streamu na konec souboru (vytvoří ho, když chybí). Vrací počet připsaných bajtů. */
    @Throws(IOException::class) fun appendFrom(path: String, input: InputStream, onProgress: (Long) -> Unit = {}): Long
    /** Přejmenuje `.part` na finální název **ve stejné složce**. Existující cíl se nikdy nepřepisuje (R‑01). */
    @Throws(IOException::class) fun finish(partPath: String, finalPath: String)
    fun delete(path: String): Boolean
    fun freeBytes(): Long
}

/** Položka výpisu složky na Pixelu. [path] u souboru = cesta souboru, u složky = cesta složky pro [LocalFileOps.list]. */
data class LocalEntry(val path: String, val name: String, val isDir: Boolean, val size: Long, val mtime: Long)

/** Operace správce souborů nad kopiemi na Pixelu (přejmenovat, kopírovat, procházet). Přesun a mazání řeší [LocalOps]. */
interface LocalFileOps : LocalFiles {
    /** Cesta kořenové složky stromu (pro `list`, `mkdir`, `move`; u [list] stačí i null). */
    fun rootPath(): String
    /** Obsah složky; null = kořen stromu. Složky první, pak podle názvu. */
    @Throws(IOException::class) fun list(dirPath: String?): List<LocalEntry>
    /** Přejmenuje soubor; vrací novou cestu. Existující cíl = [IOException]. */
    @Throws(IOException::class) fun rename(path: String, newName: String): String
    /** Zkopíruje soubor do složky [destDirPath] pod názvem [newName] (výchozí stejný). Přes `.part`; existující cíl = [IOException]. */
    @Throws(IOException::class) fun copyTo(path: String, destDirPath: String, newName: String? = null): String
    @Throws(IOException::class) fun mkdir(parentDirPath: String?, name: String): String
    /** Nejvýš [max] bajtů ze začátku souboru (sidecar), null = soubor chybí. */
    @Throws(IOException::class) fun readHead(path: String, max: Int = 65536): ByteArray?
}

class JvmLocalFiles(private val root: File) : LocalFileOps {
    init { root.mkdirs() }

    override fun targetPath(name: String) = File(root, name).path
    override fun rootPath(): String = root.path
    override fun siblingPath(path: String, name: String) = File(File(path).parentFile, name).path
    override fun nameOf(path: String): String = File(path).name
    override fun parentOf(path: String): String = File(path).parentFile.path
    override fun exists(path: String) = File(path).isFile
    override fun size(path: String) = File(path).takeIf { it.isFile }?.length()

    override fun md5(path: String): String {
        val md = MessageDigest.getInstance("MD5")
        File(path).inputStream().use { inp ->
            val buf = ByteArray(65536)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    override fun appendFrom(path: String, input: InputStream, onProgress: (Long) -> Unit): Long {
        var total = 0L
        File(path).parentFile?.mkdirs()
        FileOutputStream(File(path), true).use { out ->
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
        return total
    }

    override fun finish(partPath: String, finalPath: String) {
        val f = File(finalPath)
        if (f.parentFile != File(partPath).parentFile) throw IOException("cíl je v jiné složce než $partPath")
        if (f.exists()) throw IOException("cíl už existuje, nepřepisuji: $finalPath")
        if (!File(partPath).renameTo(f)) throw IOException("nejde přejmenovat $partPath")
    }

    override fun delete(path: String) = File(path).delete()
    override fun freeBytes() = root.usableSpace

    override fun list(dirPath: String?): List<LocalEntry> {
        val d = if (dirPath == null) root else File(dirPath)
        val items = d.listFiles() ?: throw IOException("složku nejde číst: $d")
        return items.map { LocalEntry(it.path, it.name, it.isDirectory, if (it.isDirectory) 0 else it.length(), it.lastModified()) }
            .sortedWith(compareByDescending<LocalEntry> { it.isDir }.thenBy { it.name.lowercase() })
    }

    override fun rename(path: String, newName: String): String {
        val src = File(path)
        if (!src.isFile) throw IOException("soubor chybí: $path")
        val dst = File(src.parentFile, newName)
        if (dst.exists()) throw IOException("cíl už existuje: $newName")
        if (!src.renameTo(dst)) throw IOException("nejde přejmenovat na $newName")
        return dst.path
    }

    override fun copyTo(path: String, destDirPath: String, newName: String?): String {
        val src = File(path)
        if (!src.isFile) throw IOException("soubor chybí: $path")
        val dstDir = File(destDirPath)
        if (!dstDir.isDirectory) throw IOException("cílová složka neexistuje: $destDirPath")
        val dst = File(dstDir, newName ?: src.name)
        if (dst.exists()) throw IOException("cíl už existuje: ${dst.name}")
        val part = File(dstDir, dst.name + ".part")
        part.delete()
        try {
            src.inputStream().use { inp -> appendFrom(part.path, inp) }
            if (!part.renameTo(dst)) throw IOException("nejde dokončit kopii ${dst.name}")
        } catch (e: IOException) {
            part.delete(); throw e
        }
        return dst.path
    }

    override fun mkdir(parentDirPath: String?, name: String): String {
        val d = File(if (parentDirPath == null) root else File(parentDirPath), name)
        if (!d.isDirectory && !d.mkdirs()) throw IOException("složku nejde vytvořit: $name")
        return d.path
    }

    override fun readHead(path: String, max: Int): ByteArray? {
        val f = File(path)
        if (!f.isFile) return null
        return f.inputStream().use { it.readNBytes(max) }
    }
}

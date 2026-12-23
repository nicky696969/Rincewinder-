package com.nicky.rincewinder.core

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Přípony souborů, které appka sleduje (Nastavení → Typy souborů). */
object FileTypes {
    val ARW = setOf("ARW")
    val ARW_JPG = setOf("ARW", "JPG", "JPEG")
    fun ext(name: String) = name.substringAfterLast('.', "").uppercase()
    fun matches(name: String, extensions: Set<String>) = ext(name) in extensions
}

/** Řádek z `GET /ls`: `name;size;mtimeMs;d|f`. [dir] = složka, ze které výpis pochází (doplní volající). */
data class LsEntry(val name: String, val size: Long, val mtime: Long, val isDir: Boolean, val dir: String = DEFAULT_CARD_DIR) {
    val isArw: Boolean get() = !isDir && name.endsWith(".ARW", ignoreCase = true)
    fun matches(extensions: Set<String>) = !isDir && FileTypes.matches(name, extensions)
    fun toKey() = FileKey(name, size, mtime)
}

/** Vybraná pole z `GET /status` (kontrakt v docs/ZADANI_F1.md §4). Co Agent nezná, je null. */
data class AgentStatus(
    val agentVersion: String?,
    val mac: String?,
    val ip: String?,
    val cardPresent: Boolean?,
    val cardFree: Long?,
    val cardTotal: Long?,
    val batteryPct: Int?,
    val wifiDbm: Int?,
    val activeClients: Int?,
    val raw: Map<String, Any?>,
) {
    /** Schopnosti zápisu do těla (Agent 0.3+): `settime`, `autopoweroff`. Starší Agent = prázdné. */
    val caps: Set<String> get() = (raw["caps"] as? String).orEmpty().split(',').filter { it.isNotBlank() }.toSet()

    /** Hodnoty auto power‑off z nabídky Sony API (jednotky Sony API; patrně sekundy, Nevím). */
    val autoPowerOffChoices: List<Int> get() = (raw["autoPowerOffSupported"] as? String).orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }
}

/** Otevřený stream souboru z Agenta. [length] = počet bajtů v tomto streamu (od [from] do konce). */
class FileStream(val input: InputStream, val from: Long, val length: Long, val total: Long) : AutoCloseable {
    override fun close() = input.close()
}

/**
 * Výpis všech ARW z karty: projde podsložky `DCIM` (formát složek může být standardní `100MSDCF`
 * i datový `10361107`; doloženo na těle 8. 11. 2026). Prázdná nebo nečitelná podsložka se přeskočí.
 */
@Throws(IOException::class)
fun AgentClient.lsCard(root: String = "DCIM"): List<LsEntry> =
    ls(root).filter { it.isDir }.flatMap { d ->
        try { ls("$root/${d.name}") } catch (e: AgentHttpException) { if (e.code == 404) emptyList() else throw e }
    }

/** Klient Agenta na těle. Rozhraní kvůli testům (falešný klient pro MD5 neshodu apod.). */
interface AgentClient {
    @Throws(IOException::class) fun ping(): String
    @Throws(IOException::class) fun status(): AgentStatus
    @Throws(IOException::class) fun ls(path: String): List<LsEntry>
    @Throws(IOException::class) fun openFile(path: String, from: Long = 0): FileStream
    @Throws(IOException::class) fun md5(path: String): String
    @Throws(IOException::class) fun thumb(path: String, minLongSide: Int = 0): ByteArray
    /** Vydá token pro smazání; null = soubor na kartě se liší (409). Vyžaduje klíč z QR. */
    @Throws(IOException::class) fun rmToken(path: String, size: Long, mtime: Long): String?
    /** Smaže soubor; vrací true = smazáno, false = 409 (token neplatný nebo soubor změněn). */
    @Throws(IOException::class) fun rm(path: String, token: String): Boolean

    /** Nastaví hodiny těla (Agent 0.3+, klíč z QR, `caps` musí obsahovat `settime`). Vrací odpověď Agenta. */
    @Throws(IOException::class) fun setClock(ms: Long): String = throw IOException("Agent tuto funkci nemá")
    /** Nastaví auto power‑off na [value] z nabídky `autoPowerOffSupported` (Agent 0.3+, klíč z QR). */
    @Throws(IOException::class) fun setAutoPowerOff(value: Int): String = throw IOException("Agent tuto funkci nemá")

    /** Nejvýš [length] bajtů od [from] (hlavička ARW pro orientaci). Výchozí verze čte stream a zavře ho. */
    @Throws(IOException::class) fun readRange(path: String, from: Long, length: Int): ByteArray =
        openFile(path, from).use { fs -> fs.input.readUpTo(length) }
}

internal fun java.io.InputStream.readUpTo(length: Int): ByteArray {
    val buf = ByteArray(length)
    var n = 0
    while (n < length) {
        val r = read(buf, n, length - n)
        if (r <= 0) break
        n += r
    }
    return if (n == length) buf else buf.copyOf(n)
}

/** Stavový kód mimo 2xx, který není síťová chyba (403, 404, 409…). */
open class AgentHttpException(val code: Int, message: String) : IOException("HTTP $code: $message")

/**
 * 503 od Agenta 0.3+: zdroj na těle je plný (pruh karty, fronta, vlákna). Není to chyba souboru ani výpadek:
 * počkat [retryAfterMs] a zkusit znovu ([retryWhileBusy]). [what] = pruh z hlavičky X-Busy.
 */
class AgentBusyException(val retryAfterMs: Long, val what: String) : AgentHttpException(503, "Agent zaneprázdněn ($what)")

/** 503 → [AgentBusyException] podle Retry-After (s) a X-Busy; přidá náhodný rozptyl, aby se klienti nesešli znovu naráz. */
internal fun busyFrom(c: HttpURLConnection): AgentBusyException {
    val s = c.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(0L, 30L) ?: 1L
    return AgentBusyException(s * 1000L + (Math.random() * 500).toLong(), c.getHeaderField("X-Busy") ?: "?")
}

/**
 * Opakuje [block], dokud Agent hlásí 503, nejvýš [maxWaits]× s pauzou podle Retry-After. Jiné chyby propustí hned.
 * Volající má mít omezení souběhu (semafor) uvnitř [block], aby se během čekání uvolnilo.
 */
suspend fun <T> retryWhileBusy(maxWaits: Int = 20, block: suspend () -> T): T {
    var waits = 0
    while (true) {
        try {
            return block()
        } catch (e: AgentBusyException) {
            if (++waits > maxWaits) throw e
            kotlinx.coroutines.delay(e.retryAfterMs)
        }
    }
}

/** HTTP klient nad `java.net.HttpURLConnection` (funguje na JVM i na Androidu, bez závislostí). */
class HttpAgentClient(
    host: String,
    port: Int = 8808,
    private val key: String? = null,
    private val connectTimeoutMs: Int = 4_000,
    private val readTimeoutMs: Int = 30_000,
) : AgentClient {
    val base = "http://$host:$port"

    private fun open(path: String, query: String = "", range: Long? = null, post: Boolean = false): HttpURLConnection {
        val c = URL("$base$path$query").openConnection() as HttpURLConnection
        c.connectTimeout = connectTimeoutMs
        c.readTimeout = readTimeoutMs
        c.useCaches = false
        if (post) { c.requestMethod = "POST"; c.doOutput = true; c.setFixedLengthStreamingMode(0) }
        if (range != null && range > 0) c.setRequestProperty("Range", "bytes=$range-")
        return c
    }

    private fun q(path: String) = "?path=" + URLEncoder.encode(path, "UTF-8")
    private fun k() = if (key == null) "" else "&k=" + URLEncoder.encode(key, "UTF-8")

    private fun call(path: String, query: String = "", post: Boolean = false, allow: Set<Int> = emptySet()): Pair<Int, String> {
        val c = open(path, query, post = post)
        try {
            if (post) c.outputStream.close()
            val code = c.responseCode
            if (code == 503) throw busyFrom(c)
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code !in 200..299 && code !in allow) throw AgentHttpException(code, body.trim().ifEmpty { path })
            return code to body
        } finally {
            c.disconnect()
        }
    }

    private fun text(path: String, query: String = ""): String = call(path, query).second

    override fun rmToken(path: String, size: Long, mtime: Long): String? {
        val (code, body) = call("/rm-token", q(path) + "&size=$size&mtime=$mtime" + k(), allow = setOf(409))
        return if (code == 409) null else body.trim()
    }

    override fun rm(path: String, token: String): Boolean {
        val (code, _) = call("/rm", q(path) + "&token=" + URLEncoder.encode(token, "UTF-8") + k(), post = true, allow = setOf(409))
        return code != 409
    }

    override fun setClock(ms: Long): String = call("/settime", "?ms=$ms" + k(), post = true).second.trim()

    override fun setAutoPowerOff(value: Int): String = call("/autopoweroff", "?value=$value" + k(), post = true).second.trim()

    override fun ping() = text("/ping").trim()

    override fun status(): AgentStatus {
        val m = MiniJson.parseObject(text("/status"))
        fun long(k: String) = (m[k] as? Number)?.toLong()
        fun int(k: String) = (m[k] as? Number)?.toInt()
        return AgentStatus(
            agentVersion = m["agentVersion"] as? String,
            mac = m["mac"] as? String,
            ip = m["ip"] as? String,
            cardPresent = m["cardPresent"] as? Boolean,
            cardFree = long("cardFree"),
            cardTotal = long("cardTotal"),
            batteryPct = int("batteryPct"),
            wifiDbm = int("wifiDbm"),
            activeClients = int("activeClients"),
            raw = m,
        )
    }

    override fun ls(path: String): List<LsEntry> =
        text("/ls", q(path)).lineSequence().filter { it.isNotBlank() }.map { line ->
            val p = line.split(';')
            if (p.size < 4) throw IOException("špatný řádek /ls: $line")
            LsEntry(p[0], p[1].toLong(), p[2].toLong(), p[3] == "d", path)
        }.toList()

    override fun openFile(path: String, from: Long): FileStream {
        val c = open("/file", q(path), range = from)
        val code = c.responseCode
        if (code == 503) { val e = busyFrom(c); c.disconnect(); throw e }
        if (code == 416) { c.disconnect(); throw IOException("Range mimo soubor ($from) pro $path") }
        if (code !in 200..299) { c.disconnect(); throw IOException("HTTP $code pro $path") }
        val len = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
        val cr = c.getHeaderField("Content-Range") // bytes a-b/total
        val total = cr?.substringAfter('/')?.toLongOrNull() ?: if (code == 200) len else -1L
        val actualFrom = if (code == 206) cr?.substringAfter(' ')?.substringBefore('-')?.toLongOrNull() ?: from else 0L
        if (from > 0 && actualFrom != from) {
            c.disconnect(); throw IOException("Agent ignoroval Range (od $from, dostal $actualFrom)")
        }
        return FileStream(c.inputStream, actualFrom, len, total)
    }

    override fun md5(path: String) = text("/md5", q(path)).trim().lowercase()

    override fun readRange(path: String, from: Long, length: Int): ByteArray {
        val c = open("/file", q(path))
        c.setRequestProperty("Range", "bytes=$from-${from + length - 1}")
        try {
            val code = c.responseCode
            if (code == 503) throw busyFrom(c)
            if (code !in 200..299) throw AgentHttpException(code, "Range pro $path")
            // 200 = Agent Range ignoroval; čte se jen začátek a spojení se zavře
            return c.inputStream.use { it.readUpTo(length) }
        } finally {
            c.disconnect()
        }
    }

    override fun thumb(path: String, minLongSide: Int): ByteArray {
        val c = open("/thumb", q(path) + "&min=$minLongSide")
        try {
            if (c.responseCode == 503) throw busyFrom(c)
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode} pro thumb $path")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}

/** Nejmenší parser plochého JSON objektu (string, číslo, bool, null). Agent nic víc neposílá. */
object MiniJson {
    fun parseObject(s: String): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        var i = s.indexOf('{') + 1
        fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun readString(): String {
            val sb = StringBuilder()
            i++ // "
            while (i < s.length && s[i] != '"') {
                if (s[i] == '\\') {
                    i++
                    when (s[i]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'u' -> { sb.append(s.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                        else -> sb.append(s[i])
                    }
                } else sb.append(s[i])
                i++
            }
            i++ // "
            return sb.toString()
        }
        while (i < s.length) {
            skipWs()
            if (i >= s.length || s[i] == '}') break
            if (s[i] == ',') { i++; continue }
            val key = readString()
            skipWs(); i++ // :
            skipWs()
            val value: Any? = when {
                s[i] == '"' -> readString()
                s.startsWith("true", i) -> { i += 4; true }
                s.startsWith("false", i) -> { i += 5; false }
                s.startsWith("null", i) -> { i += 4; null }
                else -> {
                    val st = i
                    while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
                    val num = s.substring(st, i)
                    if (num.any { it in ".eE" }) num.toDouble() else num.toLong()
                }
            }
            out[key] = value
        }
        return out
    }
}

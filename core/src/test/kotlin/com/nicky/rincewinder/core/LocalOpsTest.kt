package com.nicky.rincewinder.core

import com.nicky.rincewinder.testing.FakeAgent
import java.io.File
import java.nio.file.Files
import java.util.TimeZone
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class NamePatternTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val mtime = 1_794_045_600_000L // 2026-11-07 10:00:00 UTC

    @Test fun `znacky a pripona`() {
        assertEquals("2026-11-07_10-00-00_NCK01518.ARW", NamePattern.apply("{date}_{time}_{orig}.{ext}", "NCK01518.ARW", mtime, zone = utc))
        assertEquals("10361107_001.ARW", NamePattern.apply("{dir}_{n}", "NCK01518.ARW", mtime, "10361107", 1, utc), "přípona se doplní")
        assertEquals("a_b_NCK01518.arw", NamePattern.apply("a:b_{orig}", "NCK01518.arw", mtime, zone = utc), "zakázaný znak, přípona zůstane malými")
    }

    @Test fun `kontrola vzoru`() {
        assertNull(NamePattern.validate("{date}_{orig}.{ext}"))
        assertNull(NamePattern.validate(NamePattern.DEFAULT))
        assertNotNull(NamePattern.validate(""))
        assertNotNull(NamePattern.validate("{foo}_{orig}"))
        assertNotNull(NamePattern.validate("{orig"))
        assertNotNull(NamePattern.validate("{date}.{ext}"), "bez {orig}/{time}/{n} by se jména opakovala")
        assertNotNull(NamePattern.validName("a/b.ARW"))
        assertNotNull(NamePattern.validName(".."))
        assertNull(NamePattern.validName("ok jméno.ARW"))
    }
}

class LocalOpsTest {
    private lateinit var pixel: File
    private val store = InMemoryFileStore()
    private lateinit var fs: JvmLocalFiles
    private lateinit var ops: LocalOps
    private val utc = TimeZone.getTimeZone("UTC")
    private val mtime = 1_794_045_600_000L

    @BeforeTest fun up() {
        pixel = Files.createTempDirectory("pixel").toFile()
        fs = JvmLocalFiles(pixel)
        ops = LocalOps(store, fs)
    }

    @AfterTest fun down() { pixel.deleteRecursively() }

    private var seed = 0
    private fun rec(name: String, state: FileState = FileState.OVERENO, dir: String = "2026-11-07", mt: Long = mtime): FileRecord {
        val d = File(pixel, dir).apply { mkdirs() }
        val f = File(d, name).apply { writeBytes(Random(++seed).nextBytes(2_000)) }
        val r = FileRecord(FileKey(name, f.length(), mt), state, localPath = f.path, md5Agent = fs.md5(f.path), md5Local = fs.md5(f.path))
        store.upsert(r)
        return r
    }

    @Test fun `prejmenovani podle vzoru - nahled, kolize a aktualizace cesty vcetne sidecaru`() {
        val a = rec("NCK00001.ARW", mt = mtime)
        val b = rec("NCK00002.ARW", mt = mtime + 60_000)
        ops.setMeta(listOf(a)) { it.copy(rating = 3) }
        assertTrue(File(pixel, "2026-11-07/NCK00001.xmp").isFile)
        val prev = ops.previewRename(listOf(a, b), "{date}_{time}_{orig}.{ext}", utc)
        assertEquals(listOf("2026-11-07_10-00-00_NCK00001.ARW", "2026-11-07_10-01-00_NCK00002.ARW"), prev.map { it.newName })
        assertTrue(prev.all { it.problem == null })
        val out = ops.renameByPattern(listOf(a, b), "{date}_{time}_{orig}.{ext}", utc)
        assertEquals(2, out.done.size); assertTrue(out.failed.isEmpty())
        val na = store.get(a.key)!!
        assertEquals("2026-11-07_10-00-00_NCK00001.ARW", File(na.localPath!!).name)
        assertTrue(File(na.localPath!!).isFile)
        assertFalse(File(pixel, "2026-11-07/NCK00001.ARW").exists())
        assertTrue(File(pixel, "2026-11-07/2026-11-07_10-00-00_NCK00001.xmp").isFile, "sidecar šel s RAWem")
        assertFalse(File(pixel, "2026-11-07/NCK00001.xmp").exists())
        // stav a MD5 zůstaly
        assertEquals(FileState.OVERENO, na.state); assertEquals(a.md5Agent, fs.md5(na.localPath!!))
    }

    @Test fun `kolize - duplicita ve vyberu a existujici cil se neprepisuji`() {
        val a = rec("A.ARW", mt = mtime)
        val b = rec("B.ARW", mt = mtime) // stejný čas → stejné jméno při vzoru {date}_{time}
        File(pixel, "2026-11-07/C.ARW").writeText("cizí")
        val c = rec("C2.ARW", mt = mtime)
        val prev = ops.previewRename(listOf(a, b), "{date}_{time}.{ext}", utc)
        assertNull(prev[0].problem)
        assertTrue(prev[1].problem!!.contains("duplicita"))
        val out = ops.renameByPattern(listOf(a, b), "{date}_{time}.{ext}", utc)
        assertEquals(listOf(a.key), out.done)
        assertTrue(File(pixel, "2026-11-07/B.ARW").isFile, "druhý zůstal")
        // jméno, které už na disku je
        val one = ops.renameOne(c, "C.ARW")
        assertEquals(0, one.done.size)
        assertTrue(one.failed.single().second.contains("existuje"))
        assertEquals("cizí", File(pixel, "2026-11-07/C.ARW").readText())
        // neplatné jméno
        assertTrue(ops.renameOne(c, "a/b.ARW").failed.single().second.contains("zakázaný"))
    }

    @Test fun `presun - kopie, kontrola MD5, smazani zdroje, cesta zaznamu a sidecar`() {
        val a = rec("A.ARW")
        ops.setMeta(listOf(a)) { it.copy(label = "Red") }
        val dest = fs.mkdir(null, "vyber")
        val out = ops.move(listOf(a), dest)
        assertEquals(listOf(a.key), out.done)
        val na = store.get(a.key)!!
        assertEquals(File(dest, "A.ARW").path, na.localPath)
        assertEquals(a.md5Agent, fs.md5(na.localPath!!))
        assertFalse(File(pixel, "2026-11-07/A.ARW").exists())
        assertTrue(File(dest, "A.xmp").isFile); assertFalse(File(pixel, "2026-11-07/A.xmp").exists())
        // znovu do téže složky = chyba, do složky, kde už soubor je, taky
        assertTrue(ops.move(listOf(na), dest).failed.single().second.contains("už je"))
        val b = rec("A.ARW", dir = "jina", mt = mtime + 5)
        val clash = ops.move(listOf(b), dest)
        assertTrue(clash.failed.single().second.contains("existuje"))
        assertTrue(File(pixel, "jina/A.ARW").isFile, "při chybě zdroj zůstal")
        assertEquals(File(pixel, "jina/A.ARW").path, store.get(b.key)!!.localPath)
    }

    @Test fun `kopirovani nemeni zaznam`() {
        val a = rec("A.ARW")
        val dest = fs.mkdir(null, "export")
        val out = ops.copy(listOf(a), dest)
        assertEquals(1, out.done.size)
        assertTrue(File(dest, "A.ARW").isFile && File(pixel, "2026-11-07/A.ARW").isFile)
        assertEquals(a.localPath, store.get(a.key)!!.localPath)
        assertEquals(1, ops.copy(listOf(a), dest).failed.size, "podruhé: cíl existuje")
    }

    @Test fun `smazani kopie na Pixelu - ne posledni kopie, jinak LOKALNE_CHYBI`() {
        val ok = rec("OK.ARW", FileState.OVERENO)
        val last = rec("LAST.ARW", FileState.SMAZANO_Z_KARTY, mt = mtime + 1)
        val orphan = rec("ORPH.ARW", FileState.NEZNAMY, mt = mtime + 2)
        val missing = FileRecord(FileKey("NONE.ARW", 1, 1), FileState.OVERENO, localPath = File(pixel, "nope.ARW").path).also { store.upsert(it) }
        val (can, skipped) = ops.deletableLocal(listOf(ok, last, orphan, missing))
        assertEquals(listOf("OK.ARW"), can.map { it.key.name })
        assertEquals(3, skipped.size)
        assertTrue(skipped.any { it.second.contains("jediná kopie") })
        val out = ops.deleteLocal(listOf(ok, last, orphan, missing))
        assertEquals(listOf(ok.key), out.done)
        assertFalse(File(ok.localPath!!).exists())
        assertTrue(File(last.localPath!!).exists() && File(orphan.localPath!!).exists(), "poslední kopie zůstaly")
        val after = store.get(ok.key)!!
        assertEquals(FileState.LOKALNE_CHYBI, after.state); assertNull(after.localPath); assertTrue(after.isNew)
    }

    @Test fun `sidecar - zapis, aktualizace, odstraneni a cizi xmp se neprepise`() {
        val a = rec("A.ARW")
        val sc = File(pixel, "2026-11-07/A.xmp")
        ops.setMeta(listOf(a)) { it.copy(rating = 5, label = "Blue", keywords = listOf("les", "R&D <1>"), orientation = 6) }
        val x = sc.readText()
        assertTrue(x.contains("xmp:Rating=\"5\"") && x.contains("xmp:Label=\"Blue\"") && x.contains("tiff:Orientation=\"6\""))
        assertTrue(x.contains("<rdf:li>les</rdf:li>") && x.contains("R&amp;D &lt;1&gt;"))
        assertTrue(x.contains(Sidecar.MARKER))
        ops.setMeta(listOf(a)) { it.copy(rating = -1) }
        assertTrue(sc.readText().contains("xmp:Rating=\"-1\""))
        // všechno vynulováno → vlastní sidecar zmizí
        ops.setMeta(listOf(a)) { it.copy(rating = 0, label = null, keywords = emptyList(), orientation = 0) }
        assertFalse(sc.exists())
        // cizí sidecar (Lightroom) se nepřepíše
        sc.writeText("<x:xmpmeta>lightroom</x:xmpmeta>")
        val out = ops.setMeta(listOf(a)) { it.copy(rating = 2) }
        assertEquals("<x:xmpmeta>lightroom</x:xmpmeta>", sc.readText())
        assertEquals(1, out.warnings.size)
        assertEquals(2, store.get(a.key)!!.rating, "hodnocení se uložilo do záznamu")
        // RAW se nikdy nezměnil
        assertEquals(a.md5Agent, fs.md5(a.localPath!!))
    }

    @Test fun `metadata bez kopie se ulozi do zaznamu a sidecar se zapise dodatecne`() {
        val r = FileRecord(FileKey("NEW.ARW", 5, 5), FileState.NA_KARTE).also { store.upsert(it) }
        assertEquals(1, ops.setMeta(listOf(r)) { it.copy(rating = 4) }.done.size)
        assertEquals(4, store.get(r.key)!!.rating)
        // později se stáhne
        val f = File(pixel, "NEW.ARW").apply { writeBytes(ByteArray(5)) }
        store.update(r.key) { it.copy(state = FileState.OVERENO, localPath = f.path) }
        ops.syncSidecars(store.all())
        assertTrue(File(pixel, "NEW.xmp").readText().contains("xmp:Rating=\"4\""))
    }

    @Test fun `efektivni otoceni - rucni prepsani ma prednost`() {
        val r = FileRecord(FileKey("A.ARW", 1, 1), FileState.OVERENO)
        assertEquals(6, FileMeta.rotated(r, 0, 90))
        assertEquals(1, FileMeta.rotated(r, 90, 270), "ARW říká 90, otočit o 270 → zpět na 0")
        assertEquals(3, FileMeta.rotated(r.copy(orientation = 6), 0, 90))
        assertEquals(8, FileMeta.rotated(r.copy(orientation = 3), 99, 90))
    }
}

class CardBrowserTest {
    private lateinit var card: File
    private lateinit var agent: FakeAgent
    private val store = InMemoryFileStore()

    @BeforeTest fun up() {
        card = Files.createTempDirectory("card").toFile()
        File(card, "DCIM/10361107").mkdirs(); File(card, "PRIVATE/SONY").mkdirs()
        File(card, "DCIM/10361107/NCK1.ARW").writeBytes(ByteArray(300))
        File(card, "DCIM/10361107/NCK2.JPG").writeBytes(ByteArray(100))
        File(card, "TWEAKLOG.TXT").writeText("x")
        agent = FakeAgent(card)
    }

    @AfterTest fun down() { agent.close(); card.deleteRecursively() }

    private fun client() = HttpAgentClient("127.0.0.1", agent.port, agent.secret)

    @Test fun `strom karty - slozky prvni, razeni, stav znamych souboru a zarazeni do fronty`() {
        val b = CardBrowser(client(), store)
        val root = b.list("")
        assertEquals(listOf("DCIM", "PRIVATE"), root.filter { it.entry.isDir }.map { it.entry.name })
        assertEquals("TWEAKLOG.TXT", root.last().entry.name)
        val files = b.list("DCIM/10361107", SortKey.VELIKOST, descending = true)
        assertEquals(listOf("NCK1.ARW", "NCK2.JPG"), files.map { it.entry.name })
        assertNull(files[0].record)
        Reconciler(store).reconcile(files.map { it.entry }, 1, FirstPairing.VSE)
        assertNotNull(b.list("DCIM/10361107").first { it.entry.name == "NCK1.ARW" }.record)
        // JPG se ARW‑only sledováním neřeší → zařazení z procházení
        assertNull(store.all().find { it.key.name == "NCK2.JPG" })
        val jpg = files.first { it.entry.name == "NCK2.JPG" }.entry
        assertNotNull(b.enqueue(jpg, 5))
        assertNull(b.enqueue(root.first().entry, 5), "složku zařadit nejde")
        assertEquals("DCIM", b.parent("DCIM/10361107")); assertEquals("", b.parent("DCIM")); assertNull(b.parent(""))
        // zařazený JPG stáhne a ověří stejný engine, i když se JPG nesleduje
        val local = JvmLocalFiles(Files.createTempDirectory("px").toFile())
        val fin = runBlocking { SyncEngine(client(), store, local, parallel = 1).run(listOf(jpg.toKey())) }
        assertEquals(1, fin.verified)
        // další výpis karty záznam JPG nezahodí (typ se právě nesleduje)
        Reconciler(store).reconcile(client().lsCard(), 9, FirstPairing.VSE)
        assertEquals(FileState.OVERENO, store.all().single { it.key.name == "NCK2.JPG" }.state)
    }

    @Test fun `sledovani JPG v nastaveni - reconciler bere pripony z nastaveni`() {
        val s = InMemoryFileStore()
        Reconciler(s, FileTypes.ARW_JPG).reconcile(client().lsCard(), 1, FirstPairing.VSE)
        assertEquals(setOf("NCK1.ARW", "NCK2.JPG"), s.all().map { it.key.name }.toSet())
    }
}

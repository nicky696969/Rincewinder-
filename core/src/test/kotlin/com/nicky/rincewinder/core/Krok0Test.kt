package com.nicky.rincewinder.core

import com.nicky.rincewinder.testing.FakeAgent
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Předpoklady nových funkcí: regresní testy ze sond auditu 20. 11. 2026 (P3, P4, P5), viz docs/NAVRH_F6.
 * R‑01: kolize jmen nesmí vést ke ztrátě snímku; MD5 kopie se počítá těsně před `rm`.
 * R‑03: po výpadku při ověřování se soubor ověří příště.
 */
class Krok0Test {
    private lateinit var card: File
    private lateinit var pixel: File
    private lateinit var agent: FakeAgent
    private val store = InMemoryFileStore()
    private lateinit var local: JvmLocalFiles

    @BeforeTest fun up() {
        card = Files.createTempDirectory("card").toFile(); pixel = Files.createTempDirectory("pixel").toFile()
        File(card, "DCIM").mkdirs()
        agent = FakeAgent(card)
        local = JvmLocalFiles(pixel)
    }

    @AfterTest fun down() { agent.close(); card.deleteRecursively(); pixel.deleteRecursively() }

    private fun client() = HttpAgentClient("127.0.0.1", agent.port, agent.secret)

    private fun arw(dir: String, name: String, size: Int, seed: Int, mtime: Long): File {
        File(card, "DCIM/$dir").mkdirs()
        return File(card, "DCIM/$dir/$name").apply { writeBytes(Random(seed).nextBytes(size)); setLastModified(mtime) }
    }

    private fun sync(c: AgentClient = client()) = runBlocking {
        Reconciler(store).reconcile(client().lsCard(), 1, FirstPairing.VSE)
        SyncEngine(c, store, local, parallel = 1).run()
    }

    @Test fun `P4 stejne jmeno i velikost ve dvou slozkach - kazdy snimek ma vlastni kopii a smazani nic neztrati`() {
        val a = arw("10161031", "NCK00001.ARW", 100_000, 1, 1_700_000_000_000)
        val b = arw("10261101", "NCK00001.ARW", 100_000, 2, 1_700_100_000_000)
        val aBytes = a.readBytes(); val bBytes = b.readBytes()
        val fin = sync()
        assertEquals(2, fin.verified)
        val recs = store.all()
        assertEquals(2, recs.map { it.localPath }.toSet().size, "dva záznamy nesmí sdílet jednu kopii")
        for ((bytes, dir) in listOf(aBytes to "10161031", bBytes to "10261101")) {
            val r = recs.single { it.cardDir.endsWith(dir) }
            assertEquals(FileState.OVERENO, r.state)
            assertTrue(File(r.localPath!!).readBytes().contentEquals(bytes), "kopie $dir sedí s kartou")
        }
        val out = DeleteFlow(client(), store, local).delete(store.all())
        assertEquals(2, out.deleted.size)
        // obě kopie jsou pořád na Pixelu
        assertTrue(store.all().all { local.exists(it.localPath!!) })
        assertEquals(setOf(aBytes.toList(), bBytes.toList()),
            store.all().map { File(it.localPath!!).readBytes().toList() }.toSet())
    }

    @Test fun `P5 kopie smazaneho snimku se neprepise jinym souborem stejneho jmena`() {
        val a = arw("10161031", "NCK00001.ARW", 100_000, 1, 1_700_000_000_000)
        val aBytes = a.readBytes()
        sync()
        DeleteFlow(client(), store, local).delete(store.all())
        val aCopy = store.all().single().localPath!!
        assertEquals(FileState.SMAZANO_Z_KARTY, store.all().single().state)
        // později jiný snímek téhož jména, jiná velikost (např. přetočení čísel)
        arw("10261101", "NCK00001.ARW", 90_000, 2, 1_700_100_000_000)
        sync()
        assertTrue(File(aCopy).readBytes().contentEquals(aBytes), "jediná kopie A zůstala beze změny")
        assertEquals(2, store.all().map { it.localPath }.toSet().size)
    }

    @Test fun `pred rm se znovu pocita MD5 kopie - zmenena kopie se nesmaze z karty`() {
        val a = arw("10161031", "NCK00002.ARW", 50_000, 3, 1_700_000_000_000)
        sync()
        val rec = store.all().single()
        // kopii na Pixelu někdo přepsal stejně velkým jiným obsahem
        File(rec.localPath!!).writeBytes(Random(99).nextBytes(50_000))
        // dialog by ještě prošel (stav, existence a velikost sedí)
        assertEquals(1, DeleteFlow(client(), store, local).preview(listOf(rec)).first.size)
        val out = DeleteFlow(client(), store, local).delete(listOf(rec))
        assertEquals(0, out.deleted.size)
        assertTrue(out.skipped.single().second.contains("MD5"))
        assertTrue(a.exists(), "soubor na kartě zůstal")
        assertEquals(FileState.LOKALNE_CHYBI, store.all().single().state)
    }

    @Test fun `kopii sdilenou dvema zaznamy nejde smazat (stara data z verze 1_0)`() {
        arw("10161031", "NCK00003.ARW", 20_000, 4, 1_700_000_000_000)
        arw("10261101", "NCK00004.ARW", 20_000, 5, 1_700_100_000_000)
        sync()
        val all = store.all()
        val shared = all[0].localPath!!
        store.update(all[1].key) { it.copy(localPath = shared) }
        val (ok, skipped) = LocalCheck(store, local).deletable(store.all())
        assertEquals(0, ok.size)
        assertEquals(2, skipped.size)
    }

    @Test fun `finish nikdy neprepise existujici soubor`() {
        val part = File(pixel, "X.ARW.part").apply { writeText("a") }
        val fin = File(pixel, "X.ARW").apply { writeText("b") }
        assertFailsWith<IOException> { local.finish(part.path, fin.path) }
        assertEquals("b", fin.readText())
    }

    @Test fun `P3 vypadek pri MD5 - soubor zustane STAZENO a pristi beh ho overi bez stahovani`() {
        arw("10161031", "NCK00005.ARW", 40_000, 6, 1_700_000_000_000)
        val real = client()
        val dying = object : AgentClient by real {
            override fun md5(path: String): String = throw IOException("tělo zhaslo")
        }
        val first = sync(dying)
        assertTrue(first.paused)
        assertEquals(FileState.STAZENO, store.all().single().state)
        val events = ArrayList<SyncEvent>()
        val second = runBlocking { SyncEngine(client(), store, local, onEvent = { events += it }).run() }
        assertEquals(1, second.verified)
        assertTrue(events.none { it is SyncEvent.Progress }, "nestahuje se znovu")
        assertEquals(FileState.OVERENO, store.all().single().state)
    }

    @Test fun `rozdelany part z jine slozky (pul noci) se dokonci tam, kde je`() {
        val f = arw("10161031", "NCK00006.ARW", 60_000, 7, 1_700_000_000_000)
        Reconciler(store).reconcile(client().lsCard(), 1, FirstPairing.VSE)
        // včerejšek: .part v jiné složce, 25 000 B
        val yday = File(pixel, "2026-11-19").apply { mkdirs() }
        File(yday, "NCK00006.ARW.part").writeBytes(f.readBytes().copyOf(25_000))
        val key = store.all().single().key
        store.update(key) { it.copy(state = FileState.STAHUJE_SE, bytesDone = 25_000, partPath = File(yday, "NCK00006.ARW.part").path) }
        val events = ArrayList<SyncEvent>()
        val fin = runBlocking { SyncEngine(client(), store, local, onEvent = { events += it }).run() }
        assertEquals(1, fin.verified)
        assertEquals(25_000L, events.filterIsInstance<SyncEvent.Started>().single().from, "pokračuje od offsetu")
        val rec = store.all().single()
        assertEquals(File(yday, "NCK00006.ARW").path, rec.localPath)
        assertNotEquals(null, rec.localPath)
        assertTrue(File(rec.localPath!!).readBytes().contentEquals(f.readBytes()))
    }
}

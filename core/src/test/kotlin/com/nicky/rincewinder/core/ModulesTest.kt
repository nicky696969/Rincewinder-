package com.nicky.rincewinder.core

import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Moduly STRAYLIGHT 1.1: rozbor náhledu, OPTIC, historie, měření spojení. */
class ModulesTest {
    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Test fun `jas a histogram`() {
        assertEquals(255, PreviewAnalysis.luma(gray(255)))
        assertEquals(0, PreviewAnalysis.luma(gray(0)))
        val h = PreviewAnalysis.histogram(intArrayOf(gray(0), gray(0), gray(255)))
        assertEquals(2, h[0]); assertEquals(1, h[255]); assertEquals(3, h.sum())
    }

    @Test fun `maska orezu - prepal kterymkoli kanalem, slita cerna jen vsemi`() {
        val red = (0xFF shl 24) or (255 shl 16) or (10 shl 8) or 10
        val nearBlack = (0xFF shl 24) or (2 shl 16) or (2 shl 8) or 9
        val m = PreviewAnalysis.clipMask(intArrayOf(red, gray(255), gray(1), nearBlack, gray(128)))
        assertEquals(listOf<Byte>(1, 1, 2, 0, 0), m.toList())
        val s = PreviewAnalysis.clipStats(m)
        assertEquals(0.4, s.highFraction, 1e-9); assertEquals(0.2, s.lowFraction, 1e-9)
    }

    @Test fun `hrany jen na rozhrani, rovna plocha nesviti`() {
        val w = 40; val h = 20
        val px = IntArray(w * h) { i -> if (i % w < 20) gray(20) else gray(230) }
        val (mask, thr) = PreviewAnalysis.edgeMask(px, w, h, topFraction = 0.2)
        assertTrue(thr >= 96)
        for (y in 1 until h - 1) {
            assertTrue(mask[y * w + 19] || mask[y * w + 20], "rozhraní na řádku $y")
            assertFalse(mask[y * w + 5]); assertFalse(mask[y * w + 35])
        }
        val flat = IntArray(w * h) { gray(128) }
        assertTrue(PreviewAnalysis.edgeMask(flat, w, h).first.none { it }, "bez hran nic")
    }

    @Test fun `tezisko ostrosti ukaze kde jsou hrany`() {
        val w = 64; val h = 64
        // šachovnice jen v pravém dolním kvadrantu
        val px = IntArray(w * h) { i -> val x = i % w; val y = i / w; if (x >= 40 && y >= 40 && ((x / 2 + y / 2) % 2 == 0)) gray(240) else gray(30) }
        val (mask, _) = PreviewAnalysis.edgeMask(px, w, h, topFraction = 0.1)
        val p = assertNotNull(PreviewAnalysis.sharpestPoint(mask, w, h))
        assertTrue(p.first > 0.6 && p.second > 0.6, "těžiště $p")
        assertNull(PreviewAnalysis.sharpestPoint(BooleanArray(w * h), w, h))
    }

    @Test fun `clonova rada podle skla`() {
        assertEquals(listOf(1.4, 2.0, 2.8, 4.0, 5.6, 8.0, 11.0, 16.0), Optic.stops(1.4, 16.0))
        assertEquals(listOf(3.5, 4.0, 5.6, 8.0, 11.0, 16.0, 22.0), Optic.stops(3.5, 22.0))
        assertEquals(listOf(1.8, 2.0, 2.8, 4.0), Optic.stops(1.8, 4.0).take(4))
        assertEquals(listOf(2.8, 4.0, 5.6, 8.0, 11.0, 16.0, 20.0), Optic.stops(2.8, 20.0))
        assertEquals("1.4", Optic.format(1.4)); assertEquals("2", Optic.format(2.0)); assertEquals("11", Optic.format(11.0)); assertEquals("5.6", Optic.format(5.6))
        assertEquals("[OPT:TAK50 f/2]", Optic.tag("TAK50", 2.0))
        assertEquals("[OPT:—]", Optic.tag(null, null))
        assertEquals(1.0, Optic.opening(1.4, 1.4)); assertEquals(0.5, Optic.opening(2.8, 1.4), 1e-9)
    }

    @Test fun `seznam skel z CSV - hlavicka, carka, chyby`() {
        val r = Optic.parse(
            """
            kód;název;fmax;fmin
            TAK50;Super-Takumar 50/1,4;1,4;16
            jup37;"Jupiter-37A 135/3.5";3.5;22
            BAD CODE;x;2;16
            ZZ;rozbité;8;2
            """.trimIndent(),
        )
        assertEquals(listOf("TAK50", "JUP37"), r.lenses.map { it.code })
        assertEquals(1.4, r.lenses[0].fMax); assertEquals(22.0, r.lenses[1].fMin)
        assertEquals(2, r.errors.size)
        val comma = Optic.parse("TAK50,Takumar 50,1,4,16")
        assertTrue(comma.lenses.isEmpty() && comma.errors.single().contains("středník"))
        val back = Optic.parse(Optic.encode(r.lenses))
        assertEquals(r.lenses, back.lenses)
    }

    @Test fun `sidecar nese znacku skla a clony`() {
        val rec = FileRecord(FileKey("A.ARW", 1, 1), FileState.OVERENO, lensCode = "TAK50", fNumber = 2.8)
        assertTrue(rec.hasMeta)
        val x = Sidecar.render(rec)
        assertTrue(x.contains("rw:LensCode=\"TAK50\"") && x.contains("rw:FNumber=\"2.8\""))
        assertFalse(Sidecar.render(rec.copy(lensCode = null, fNumber = null, rating = 1)).contains("LensCode"))
        assertTrue(Sidecar.appliesTo("A.ARW")); assertFalse(Sidecar.appliesTo("A.JPG")); assertFalse(Sidecar.appliesTo("a.jpeg"))
    }

    @Test fun `historie - zapis, cteni, orez, druh`() {
        val e = HistoryEntry(1_794_045_600_000L, HistoryKind.CHYBA, "Mazání\tselhalo\nznovu")
        val line = History.encode(e)
        assertFalse(line.substringAfter('\t').substringAfter('\t').contains('\t'))
        assertEquals(e.copy(text = "Mazání selhalo znovu"), History.decode(line))
        assertNull(History.decode("rozbité"))
        assertEquals(HistoryKind.CHYBA, History.classify("Ověření selhalo: timeout"))
        assertEquals(HistoryKind.AKCE, History.classify("Přejmenováno 3"))
        assertEquals((5..9).map { "$it" }, History.trim((0..9).map { "$it" }, 5))
        assertTrue(History.format(e, TimeZone.getTimeZone("UTC")).contains("[CHYBA]"))
    }

    @Test fun `mereni spojeni`() {
        val s = LinkProbe.summarize(listOf(120L, null, 80L, 300L, 100L))
        assertEquals(5, s.n); assertEquals(4, s.okCount); assertEquals(80, s.minMs); assertEquals(110, s.medianMs); assertEquals(300, s.maxMs)
        assertEquals(0, LinkProbe.summarize(listOf(null, null)).okCount)
    }
}

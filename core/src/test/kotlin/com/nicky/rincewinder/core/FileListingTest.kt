package com.nicky.rincewinder.core

import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileListingTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val h = 3_600_000L
    // 2026-11-07 10:00 UTC a 2026-11-08 09:00 UTC
    private val d7 = 1_794_045_600_000L
    private val d8 = d7 + 23 * h

    private fun rec(name: String, size: Long, mtime: Long, state: FileState = FileState.NA_KARTE, rating: Int = 0, label: String? = null) =
        FileRecord(FileKey(name, size, mtime), state, rating = rating, label = label)

    private val all = listOf(
        rec("NCK00003.ARW", 300, d8, FileState.NA_KARTE),
        rec("NCK00001.ARW", 100, d7, FileState.OVERENO, rating = 4, label = "Red"),
        rec("NCK00002.ARW", 200, d7 + h, FileState.STAZENO, rating = -1),
        rec("OLD.ARW", 50, d7 - 40 * h, FileState.STARE),
        rec("PIXEL.ARW", 60, d7, FileState.NEZNAMY),
        rec("SMAZ.ARW", 70, d8 + h, FileState.SMAZANO_Z_KARTY, rating = 5),
    )

    private fun names(q: ListQuery) = FileListing.query(all, q, utc).map { it.key.name }

    @Test fun `filtr podle stavu - nove, stazene, vse bez jen-na-Pixelu`() {
        assertEquals(listOf("NCK00003.ARW"), names(ListQuery(state = StateFilter.NOVE)))
        assertEquals(setOf("NCK00001.ARW", "NCK00002.ARW", "SMAZ.ARW"), names(ListQuery(state = StateFilter.STAZENE)).toSet())
        assertEquals(5, names(ListQuery(state = StateFilter.VSE)).size)
        assertTrue("PIXEL.ARW" !in names(ListQuery(state = StateFilter.VSE)))
    }

    @Test fun `razeni cas nazev velikost stav obe strany a stabilni pri shode`() {
        val q = ListQuery(state = StateFilter.VSE)
        assertEquals(listOf("SMAZ.ARW", "NCK00003.ARW", "NCK00002.ARW", "NCK00001.ARW", "OLD.ARW"), names(q))
        assertEquals(listOf("OLD.ARW", "NCK00001.ARW", "NCK00002.ARW", "NCK00003.ARW", "SMAZ.ARW"), names(q.copy(descending = false)))
        assertEquals(listOf("NCK00001.ARW", "NCK00002.ARW", "NCK00003.ARW", "OLD.ARW", "SMAZ.ARW"), names(q.copy(sort = SortKey.NAZEV, descending = false)))
        assertEquals("NCK00003.ARW", names(q.copy(sort = SortKey.VELIKOST)).first())
        assertEquals("NCK00003.ARW", names(q.copy(sort = SortKey.STAV, descending = false)).first(), "co je potřeba řešit, první")
        assertEquals("SMAZ.ARW", names(q.copy(sort = SortKey.HODNOCENI)).first())
    }

    @Test fun `hledani v nazvu, den, hodnoceni, odmitnute a stitek`() {
        val q = ListQuery(state = StateFilter.VSE)
        assertEquals(listOf("NCK00002.ARW"), names(q.copy(text = " 0002 ")))
        assertEquals(setOf("NCK00001.ARW", "NCK00002.ARW"), names(q.copy(day = "2026-11-07")).toSet())
        assertEquals(setOf("NCK00001.ARW", "SMAZ.ARW"), names(q.copy(minRating = 4)).toSet())
        assertEquals(listOf("NCK00002.ARW"), names(q.copy(rejected = RejectedFilter.JEN)))
        assertTrue("NCK00002.ARW" !in names(q.copy(rejected = RejectedFilter.SKRYT)))
        assertEquals(listOf("NCK00001.ARW"), names(q.copy(label = "red")))
    }

    @Test fun `seskupeni po dnech zachova poradi a vyber pracuje jen nad zobrazenym`() {
        val shown = FileListing.query(all, ListQuery(state = StateFilter.VSE), utc)
        val g = FileListing.groupByDay(shown, utc)
        assertEquals(listOf("2026-11-08", "2026-11-07", "2026-11-05"), g.map { it.day })
        assertEquals(listOf("SMAZ.ARW", "NCK00003.ARW"), g[0].items.map { it.key.name })
        assertEquals(listOf("2026-11-08" to 2, "2026-11-07" to 2, "2026-11-05" to 1), FileListing.days(all.filter { it.state != FileState.NEZNAMY }, utc))

        val selAll = FileListing.selectAll(shown)
        assertEquals(5, selAll.size)
        val one = setOf(shown[0].key)
        val inv = FileListing.invert(shown, one)
        assertEquals(4, inv.size); assertTrue(shown[0].key !in inv)
        assertEquals(2, FileListing.selectDay(shown, emptySet(), "2026-11-08", utc).size)
        // po zúžení filtru zmizí z výběru to, co není vidět
        val narrowed = FileListing.query(all, ListQuery(state = StateFilter.NOVE), utc)
        assertEquals(setOf(narrowed.single().key), FileListing.clamp(narrowed, selAll))
    }
}

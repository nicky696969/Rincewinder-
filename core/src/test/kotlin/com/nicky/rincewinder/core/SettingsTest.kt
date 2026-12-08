package com.nicky.rincewinder.core

import com.nicky.rincewinder.testing.FakeAgent
import java.io.File
import java.nio.file.Files
import java.util.TimeZone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SettingsTest {
    @Test fun `meze nastaveni`() {
        assertEquals(1, SettingsRules.parallel(0)); assertEquals(2, SettingsRules.parallel(9)); assertEquals(2, SettingsRules.parallel(2))
        assertEquals(2, SettingsRules.columns(1)); assertEquals(3, SettingsRules.columns(7))
        assertEquals(setOf("ARW"), SettingsRules.fileTypes(false)); assertTrue("JPG" in SettingsRules.fileTypes(true))
    }

    @Test fun `vzor pro stahovani - n je zakazano, neplatny vzor = puvodni jmeno`() {
        assertEquals(null, SettingsRules.downloadPatternError("{date}_{orig}.{ext}"))
        assertTrue(SettingsRules.downloadPatternError("{n}_{orig}")!!.contains("{n}"))
        val rec = FileRecord(FileKey("NCK1.ARW", 1, 1_794_045_600_000L), FileState.NA_KARTE, cardDir = "DCIM/10361107")
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals("2026-11-07_NCK1.ARW", SettingsRules.downloadNamer("{date}_{orig}.{ext}", utc)(rec))
        assertEquals("NCK1.ARW", SettingsRules.downloadNamer("{foo}", utc)(rec))
        assertEquals("NCK1.ARW", SettingsRules.downloadNamer(NamePattern.DEFAULT, utc)(rec))
    }

    @Test fun `popisek auto power-off je odhad`() {
        assertEquals("300 (patrně s, 5 min)", SettingsRules.autoPowerOffLabel(300))
        assertEquals("30 (patrně s)", SettingsRules.autoPowerOffLabel(30))
    }
}

class AgentSettingsTest {
    private lateinit var card: File
    private lateinit var agent: FakeAgent

    @BeforeTest fun up() { card = Files.createTempDirectory("card").toFile(); agent = FakeAgent(card) }
    @AfterTest fun down() { agent.close(); card.deleteRecursively() }

    private fun client(key: String? = agent.secret) = HttpAgentClient("127.0.0.1", agent.port, key)

    @Test fun `status hlasi caps a hodiny a power-off se zapisou jen s klicem`() {
        assertEquals(setOf("settime", "autopoweroff"), client().status().caps)
        val now = System.currentTimeMillis()
        assertTrue(client().setClock(now).startsWith("OK"))
        assertEquals(listOf("time:$now"), agent.bodyWrites)
        assertTrue(client().setAutoPowerOff(60).startsWith("OK"))
        assertEquals("poweroff:60", agent.bodyWrites.last())
        // bez klíče: 403, nic se nezapíše
        val before = agent.bodyWrites.size
        assertEquals(403, assertFailsWith<AgentHttpException> { client(null).setClock(now) }.code)
        assertEquals(403, assertFailsWith<AgentHttpException> { client(null).setAutoPowerOff(60) }.code)
        // hodnota mimo nabídku: Agent odmítne, klient to ohlásí jako chybu
        assertEquals(500, assertFailsWith<AgentHttpException> { client().setAutoPowerOff(7) }.code)
        assertEquals(before, agent.bodyWrites.size)
        // rok 1970 (hodiny po startu těla) se jako čas nenastaví
        assertEquals(400, assertFailsWith<AgentHttpException> { client().setClock(1000) }.code)
    }

    @Test fun `starsi Agent bez caps - klient nic nenabizi`() {
        agent.close()
        agent = FakeAgent(card, caps = "")
        assertTrue(client().status().caps.isEmpty())
        assertEquals(501, assertFailsWith<AgentHttpException> { client().setClock(System.currentTimeMillis()) }.code)
        assertTrue(agent.bodyWrites.isEmpty())
    }
}

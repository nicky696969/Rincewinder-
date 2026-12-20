package com.nicky.rincewinder.core

import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 503 od Agenta 0.3 (plný pruh) = počkat a zkusit znovu, ne chyba ani výpadek. */
class BusyRetryTest {
    @Test fun `retryWhileBusy opakuje jen 503 a pak vrati vysledek`() = runBlocking {
        var calls = 0
        val r = retryWhileBusy {
            calls++
            if (calls < 3) throw AgentBusyException(5, "bulk")
            42
        }
        assertEquals(42, r)
        assertEquals(3, calls)
    }

    @Test fun `retryWhileBusy po vycerpani pokusu vyhodi 503 a jine chyby propusti hned`() = runBlocking {
        var busyCalls = 0
        val e1 = runCatching { retryWhileBusy<Int>(maxWaits = 2) { busyCalls++; throw AgentBusyException(1, "md5") } }.exceptionOrNull()
        assertTrue(e1 is AgentBusyException, "e1=$e1")
        assertEquals(3, busyCalls)   // první pokus + 2 opakování
        var calls = 0
        val e2 = runCatching { retryWhileBusy<Int> { calls++; throw java.io.IOException("výpadek") } }.exceptionOrNull()
        assertTrue(e2 is java.io.IOException && e2 !is AgentBusyException, "e2=$e2")
        assertEquals(1, calls)
    }

    @Test fun `klient precte 503 s Retry-After a X-Busy`() {
        val srv = ServerSocket(0)
        val t = thread {
            srv.accept().use { s ->
                val inp = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                while (true) { val l = inp.readLine() ?: break; if (l.isEmpty()) break }
                val body = "zaneprázdněno: bulk\n".toByteArray()
                s.getOutputStream().write(("HTTP/1.1 503 Service Unavailable\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\n" +
                    "Retry-After: 2\r\nX-Busy: bulk\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1) + body)
                s.getOutputStream().flush()
            }
        }
        try {
            val e = assertFailsWith<AgentBusyException> { HttpAgentClient("127.0.0.1", srv.localPort).md5("DCIM/A.ARW") }
            assertEquals("bulk", e.what)
            assertEquals(503, e.code)
            assertTrue(e.retryAfterMs in 2000L..2500L, "retryAfterMs=${e.retryAfterMs}")
        } finally {
            t.join(5000)
            srv.close()
        }
    }
}

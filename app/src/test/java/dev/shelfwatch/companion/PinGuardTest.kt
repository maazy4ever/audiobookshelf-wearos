package dev.shelfwatch.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class PinGuardTest {
    private var jetzt = 0L
    private val waechter = PinGuard { jetzt }
    private fun pruefe(pin: String?, ip: String = "1") = waechter.check(ip, pin, "123456")

    @Test
    fun `sperrt nach fuenf Fehlversuchen fuer 60 s, auch den richtigen Code`() {
        repeat(5) { assertEquals(PinGuard.Result.WRONG, pruefe("000000")) }
        assertEquals(PinGuard.Result.LOCKED, pruefe("123456"))
        assertEquals(PinGuard.Result.OK, pruefe("123456", ip = "2"))
        jetzt = 60_000
        assertEquals(PinGuard.Result.OK, pruefe("123456"))
    }

    @Test
    fun `richtiger Code setzt die Zaehlung zurueck`() {
        repeat(3) {
            repeat(4) { assertEquals(PinGuard.Result.WRONG, pruefe(null)) }
            assertEquals(PinGuard.Result.OK, pruefe("123456"))
        }
        assertEquals(0, waechter.size)
    }

    @Test
    fun `parallele Anfragen bekommen zusammen nur fuenf Versuche`() {
        val n = 32
        val pool = Executors.newFixedThreadPool(n)
        val start = CountDownLatch(1)
        val aufgaben = List(n) { pool.submit(Callable { start.await(); pruefe("000000") }) }
        start.countDown()
        val ergebnisse = aufgaben.map { it.get() }
        pool.shutdown()
        assertEquals(5, ergebnisse.count { it == PinGuard.Result.WRONG })
        assertEquals(n - 5, ergebnisse.count { it == PinGuard.Result.LOCKED })
    }

    @Test
    fun `viele Adressen lassen die Liste nicht wachsen`() {
        repeat(1000) { pruefe("000000", ip = "ip$it") }
        assertTrue(waechter.size <= PinGuard.MAX_ENTRIES)
        assertEquals(PinGuard.Result.LOCKED, pruefe("000000", ip = "neu"))
        jetzt = PinGuard.FORGET_MS
        assertEquals(PinGuard.Result.OK, pruefe("123456", ip = "neu"))
    }
}

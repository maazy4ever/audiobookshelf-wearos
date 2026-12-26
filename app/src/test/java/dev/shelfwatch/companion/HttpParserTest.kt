package dev.shelfwatch.companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException

class HttpParserTest {
    private val gesendet = ByteArrayOutputStream()

    private fun lies(text: String) =
        HttpParser.parse(text.replace("\n", "\r\n").toByteArray().inputStream(), gesendet, "1.2.3.4")

    private fun fehler(text: String): Int =
        assertThrows(HttpError::class.java) { lies(text)!!.body.text() }.code

    @Test
    fun `liest Anfrage, Parameter und Inhalt`() {
        val r = lies("post /api/local?name=K%C3%A4se%26.mp3&x=1 HTTP/1.1\nX-ShelfWatch-PIN:  12 \nContent-Length: 3\n\nabcREST")!!
        assertEquals("POST", r.method)
        assertEquals("/api/local", r.path)
        assertEquals("Käse&.mp3", r.queryParam("name"))
        assertNull(r.queryParam("fehlt"))
        assertEquals("12", r.headers["x-shelfwatch-pin"])
        assertEquals("abc", r.body.text())
        assertEquals("1.2.3.4", r.ip)
    }

    @Test
    fun `liest chunked mit Erweiterung und Trailer`() {
        assertEquals("abcdefghijklm", lies("POST / HTTP/1.1\nTransfer-Encoding: chunked\n\n3\nabc\nA;x=1\ndefghijklm\n0\nT: 1\n\n")!!.body.text())
    }

    @Test
    fun `ohne Inhalt ist der Text leer`() = assertEquals("", lies("GET / HTTP/1.1\n\n")!!.body.text())

    @Test
    fun `kaputte Chunks ergeben 400`() {
        for (groesse in listOf("-5", "+5", "zz", "", "fffffffffffffffff")) {
            assertEquals(groesse, 400, fehler("POST / HTTP/1.1\nTransfer-Encoding: chunked\n\n$groesse\nabcde\n0\n\n"))
        }
        assertEquals(400, fehler("POST / HTTP/1.1\nTransfer-Encoding: chunked\n\n2\nabcde\n0\n\n"))
    }

    @Test
    fun `kaputte Anfragen ergeben 4xx`() {
        assertEquals(400, fehler("quatsch\n\n"))
        assertEquals(400, fehler("GET http://x/ HTTP/1.1\n\n"))
        assertEquals(400, fehler("GET / HTTP/1.1\nohne doppelpunkt\n\n"))
        for (laenge in listOf("-1", "+1", "x", "", "99999999999999999999")) {
            assertEquals(laenge, 400, fehler("POST / HTTP/1.1\nContent-Length: $laenge\n\n"))
        }
        assertEquals(400, fehler("POST / HTTP/1.1\nContent-Length: 1\nContent-Length: 2\n\n"))
        assertEquals(400, fehler("POST / HTTP/1.1\nContent-Length: 1\nTransfer-Encoding: chunked\n\n"))
        assertEquals(501, fehler("POST / HTTP/1.1\nTransfer-Encoding: gzip\n\n"))
    }

    @Test
    fun `zu Grosses wird begrenzt`() {
        val lang = "a".repeat(9_000)
        assertEquals(414, fehler("GET /$lang HTTP/1.1\n\n"))
        assertEquals(431, fehler("GET / HTTP/1.1\nX: $lang\n\n"))
        assertEquals(431, fehler("GET / HTTP/1.1\n" + "X: ${"a".repeat(8_000)}\n".repeat(5) + "\n"))
        assertEquals(431, fehler("GET / HTTP/1.1\n" + "X: 1\n".repeat(101) + "\n"))
        assertEquals(413, fehler("POST / HTTP/1.1\nContent-Length: 65537\n\n"))
        assertEquals(413, fehler("POST / HTTP/1.1\nTransfer-Encoding: chunked\n\n" + "8000\n${"a".repeat(0x8000)}\n".repeat(3) + "0\n\n"))
    }

    @Test
    fun `Verbindungsende im Kopf ist keine Anfrage, im Inhalt ein Fehler`() {
        assertNull(lies(""))
        assertNull(lies("GET / HTTP/1.1\nHost: x"))
        assertThrows(EOFException::class.java) { lies("POST / HTTP/1.1\nContent-Length: 5\n\nabc")!!.body.text() }
        assertThrows(EOFException::class.java) { lies("POST / HTTP/1.1\nTransfer-Encoding: chunked\n\n5\nabc")!!.body.text() }
    }

    @Test
    fun `100 Continue geht erst beim Lesen und nur einmal hinaus`() {
        val r = lies("POST / HTTP/1.1\nExpect: 100-Continue\nContent-Length: 4\n\nabcd")!!
        assertEquals(0, gesendet.size())
        val buf = ByteArray(2)
        r.body.read(buf)
        r.body.read(buf)
        assertArrayEquals("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(), gesendet.toByteArray())
        assertEquals(-1, r.body.read(buf))
    }
}

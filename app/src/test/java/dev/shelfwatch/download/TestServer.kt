package dev.shelfwatch.download

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import java.util.concurrent.CopyOnWriteArrayList

/** Eine Datei, wie Audiobookshelf sie ausliefert: mit Range, If-Range, ETag und 416. */
class ServerDatei(@Volatile var inhalt: ByteArray, @Volatile var etag: String? = "\"v1\"") {
    /** So viele Bytes ankommen lassen, dann die Verbindung trennen (einmalig). */
    @Volatile var abbruchNach: Int? = null

    fun antwort(r: RecordedRequest): MockResponse {
        val b = MockResponse.Builder()
        etag?.let { b.setHeader("ETag", it) }
        val ab = r.headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
        val passt = r.headers["If-Range"]?.let { it == etag } ?: true
        if (ab == null || !passt) return b.koerper(inhalt)
        if (ab >= inhalt.size) return b.code(416).setHeader("Content-Range", "bytes */${inhalt.size}").build()
        b.code(206).setHeader("Content-Range", "bytes $ab-${inhalt.size - 1}/${inhalt.size}")
        return b.koerper(inhalt.copyOfRange(ab, inhalt.size))
    }

    private fun MockResponse.Builder.koerper(daten: ByteArray): MockResponse {
        val n = abbruchNach
        abbruchNach = null
        if (n == null || n >= daten.size) return body(Buffer().write(daten)).build()
        body(Buffer().write(daten, 0, n))
        setHeader("Content-Length", daten.size.toString())
        return onResponseEnd(SocketEffect.ShutdownConnection).build()
    }
}

fun bytes(n: Int, start: Int = 0) = ByteArray(n) { ((it + start) % 251).toByte() }

/** Audiobookshelf mit Büchern „b1“, „b2“ … aus je einer oder mehreren Dateien. */
class AbsServer {
    val server = MockWebServer()
    val anfragen = CopyOnWriteArrayList<String>()
    /** itemId → Dateien; der Schlüssel „ino“ ist `<itemId>-<index>` */
    val buecher = LinkedHashMap<String, List<ServerDatei>>()
    /** Eigene Antwort für bestimmte Anfragen, null = normal */
    @Volatile var sonderfall: (RecordedRequest) -> MockResponse? = { null }
    /** Größe laut Metadaten; weicht bei Bedarf von der Datei ab */
    @Volatile var metaGroesse: (ServerDatei) -> Int = { it.inhalt.size }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                anfragen += request.url.encodedPath
                return sonderfall(request) ?: normal(request)
            }
        }
        server.start()
    }

    private fun normal(r: RecordedRequest): MockResponse {
        val teile = r.url.pathSegments
        val id = teile.getOrNull(2)
        val dateien = buecher[id] ?: return MockResponse(code = 404)
        if (teile.size == 3) return MockResponse(body = json(id!!, dateien))
        if (teile[3] == "cover") return MockResponse(code = 404)
        val index = teile[4].substringAfterLast('-').toInt()
        return dateien.getOrNull(index - 1)?.antwort(r) ?: MockResponse(code = 404)
    }

    private fun json(id: String, dateien: List<ServerDatei>) = dateien.mapIndexed { i, d ->
        """{"index":${i + 1},"ino":"$id-${i + 1}","duration":60,"metadata":{"filename":"${i + 1}.mp3","ext":".mp3","size":${metaGroesse(d)}}}"""
    }.joinToString(",", """{"id":"$id","media":{"metadata":{"title":"Buch $id"},"duration":60,"audioFiles":[""", "]}}")
}

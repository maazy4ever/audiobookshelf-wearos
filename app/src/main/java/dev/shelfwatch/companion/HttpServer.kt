package dev.shelfwatch.companion

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder

class HttpResponse(val code: Int, val json: String)

/** Anfrage, die mit einer Fehlerantwort endet. */
class HttpError(val code: Int, message: String) : IOException(message)

class HttpRequest(
    val method: String,
    val path: String,
    private val query: String,
    /** Namen in Kleinbuchstaben */
    val headers: Map<String, String>,
    val ip: String,
    val body: HttpBody,
) {
    fun queryParam(key: String): String? =
        query.split('&').firstOrNull { it.substringBefore('=') == key }
            ?.let { decodeUrl(it.substringAfter('=', "")) }
}

internal fun decodeUrl(text: String): String = try {
    URLDecoder.decode(text, "UTF-8")
} catch (e: IllegalArgumentException) {
    throw HttpError(400, "Malformed URL encoding")
}

/**
 * Inhalt einer Anfrage. Erst beim ersten Lesen wird eine mit `Expect: 100-continue` wartende
 * Gegenseite aufgefordert, ihn zu senden; vorher lässt er sich ohne Übertragung ablehnen.
 */
class HttpBody internal constructor(
    private val input: InputStream,
    /** Angekündigte Länge, null bei „chunked“ oder ohne Inhalt. */
    val length: Long?,
    private val chunked: Boolean,
    private var sendContinue: (() -> Unit)?,
) {
    private var left = if (chunked) 0L else length ?: 0L
    private var ended = !chunked && left == 0L

    /** Wurde alles gelesen? Sonst muss der Server vor dem Schließen den Rest abwarten. */
    internal val consumed: Boolean get() = ended

    /** Liest bis zu [size] Bytes, -1 am Ende. Bricht die Verbindung vorher ab: [EOFException]. */
    fun read(buf: ByteArray, size: Int = buf.size): Int {
        if (ended) return -1
        sendContinue?.let {
            sendContinue = null
            it()
        }
        if (chunked && left == 0L && !nextChunk()) return -1
        val n = input.read(buf, 0, minOf(size.toLong(), left).toInt())
        if (n < 0) throw EOFException("Connection closed early")
        left -= n
        if (left == 0L) {
            if (!chunked) ended = true
            else if (HttpParser.readLine(input, 2)?.isEmpty() != true) throw HttpError(400, "Malformed chunk")
        }
        return n
    }

    private fun nextChunk(): Boolean {
        val line = HttpParser.readLine(input, HttpParser.MAX_LINE) ?: throw EOFException("Connection closed early")
        val digits = line.substringBefore(';').trim()
        // Nur Hexziffern: toLong() würde auch Vorzeichen annehmen
        if (digits.isEmpty() || digits.length > 15 || digits.any { it.digitToIntOrNull(16) == null }) {
            throw HttpError(400, "Malformed chunk size")
        }
        left = digits.toLong(16)
        if (left > 0) return true
        var trailers = 0
        while (true) {
            val trailer = HttpParser.readLine(input, HttpParser.MAX_LINE) ?: break
            if (trailer.isEmpty()) break
            if (++trailers > HttpParser.MAX_HEADERS) throw HttpError(400, "Too many trailers")
        }
        ended = true
        return false
    }

    /** Liest den ganzen Inhalt als Text; mehr als [max] Bytes führen zu Status 413. */
    fun text(max: Int = MAX_TEXT): String {
        if ((length ?: 0L) > max) throw HttpError(413, "Request too large")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (true) {
            val n = read(buf)
            if (n < 0) return out.toString(Charsets.UTF_8.name())
            if (out.size() + n > max) throw HttpError(413, "Request too large")
            out.write(buf, 0, n)
        }
    }

    private companion object {
        const val MAX_TEXT = 64 * 1024
    }
}

internal object HttpParser {
    const val MAX_LINE = 8 * 1024
    const val MAX_HEADERS = 100
    private const val MAX_HEAD = 32 * 1024

    /** Zeile ohne Zeilenende, null am Ende des Datenstroms. */
    fun readLine(input: InputStream, max: Int, tooLong: Int = 400): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return sb.toString().removeSuffix("\r")
            if (sb.length >= max) throw HttpError(tooLong, "Line too long")
            sb.append(c.toChar())
        }
    }

    /**
     * Liest Anfragezeile und Kopfzeilen. null, wenn die Gegenseite vorher aufgelegt hat;
     * [HttpError] bei einer kaputten Anfrage.
     */
    fun parse(input: InputStream, output: OutputStream, ip: String): HttpRequest? {
        val requestLine = readLine(input, MAX_LINE, tooLong = 414) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size != 3 || parts[0].isEmpty() || !parts[1].startsWith('/') || !parts[2].startsWith("HTTP/1.")) {
            throw HttpError(400, "Malformed request line")
        }
        val headers = HashMap<String, String>()
        var size = 0
        var count = 0
        while (true) {
            val line = readLine(input, MAX_LINE, tooLong = 431) ?: return null
            if (line.isEmpty()) break
            size += line.length
            if (++count > MAX_HEADERS || size > MAX_HEAD) throw HttpError(431, "Too many header fields")
            val colon = line.indexOf(':')
            if (colon <= 0 || line[colon - 1].isWhitespace() || line[0].isWhitespace()) throw HttpError(400, "Malformed header")
            val name = line.substring(0, colon).lowercase()
            val value = line.substring(colon + 1).trim()
            val previous = headers.put(name, value)
            if (name == "content-length" && previous != null && previous != value) {
                throw HttpError(400, "Conflicting Content-Length")
            }
        }
        val encoding = headers["transfer-encoding"]
        val chunked = encoding.equals("chunked", ignoreCase = true)
        if (encoding != null && !chunked) throw HttpError(501, "Unsupported Transfer-Encoding")
        val length = headers["content-length"]?.let { text ->
            text.takeIf { t -> t.isNotEmpty() && t.all { it in '0'..'9' } }?.toLongOrNull()
                ?: throw HttpError(400, "Malformed Content-Length")
        }
        if (chunked && length != null) throw HttpError(400, "Conflicting body length")
        val waits = parts[2] != "HTTP/1.0" && headers["expect"].equals("100-continue", ignoreCase = true)
        val body = HttpBody(input, length, chunked, if (waits) ({ sendContinue(output) }) else null)
        val target = parts[1]
        return HttpRequest(
            parts[0].uppercase(), target.substringBefore('?'), target.substringAfter('?', ""), headers, ip, body,
        )
    }

    private fun sendContinue(output: OutputStream) {
        output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
        output.flush()
    }
}

/**
 * Minimaler HTTP/1.1-Server (JSON, eine Anfrage je Verbindung) für die Windows-Companion-App.
 * Kennt weder Endpunkte noch Android.
 */
class HttpServer(
    private val scope: CoroutineScope,
    private val timeouts: Timeouts = Timeouts(),
    private val maxConnections: Int = 8,
    private val handler: suspend (HttpRequest) -> HttpResponse,
) : Closeable {
    data class Timeouts(
        /** Anfragezeile und Kopfzeilen müssen in dieser Zeit vollständig da sein. */
        val headMs: Int = 15_000,
        /** So lange darf beim Inhalt nichts ankommen. */
        val bodyMs: Int = 30_000,
        /** Nach einer Ablehnung höchstens so lange und so viel weiterlesen. */
        val lingerMs: Int = 30_000,
        val lingerIdleMs: Int = 3_000,
        val lingerBytes: Long = 100L * 1024 * 1024,
    )

    private val clients = HashSet<Socket>()
    private var server: ServerSocket? = null
    @Volatile private var closed = false

    // Lesen blockiert einen Thread je Verbindung; nicht den Vorrat der übrigen App aufbrauchen
    private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(2 * maxConnections + 1)

    /** Öffnet [port] (0 = beliebiger) und liefert den tatsächlichen. */
    fun start(port: Int): Int {
        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(port))
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        val ok = synchronized(clients) {
            server = socket
            !closed
        }
        if (!ok) socket.close()
        scope.launch(io) { acceptLoop(socket) }
        return socket.localPort
    }

    /** Beendet auch laufende Anfragen. */
    override fun close() {
        val open = synchronized(clients) {
            closed = true
            clients.toList<Closeable>() + listOfNotNull(server)
        }
        open.forEach { closeQuietly(it) }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (true) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                if (socket.isClosed) return
                Thread.sleep(200) // z. B. zu viele offene Dateien
                continue
            }
            val count = synchronized(clients) {
                if (!closed) clients += client
                clients.size
            }
            // Überzählige bekommen noch eine Antwort, ab der doppelten Zahl nicht einmal das
            if (closed || count > 2 * maxConnections) {
                drop(client)
                continue
            }
            scope.launch(io) {
                try {
                    client.use { serve(it, busy = count > maxConnections) }
                } catch (e: IOException) {
                    // Gegenseite weg
                } finally {
                    drop(client)
                }
            }.invokeOnCompletion { drop(client) } // auch wenn der Scope schon beendet war
        }
    }

    private fun drop(client: Socket) {
        synchronized(clients) { clients -= client }
        closeQuietly(client)
    }

    private fun closeQuietly(c: Closeable) = try {
        c.close()
    } catch (e: IOException) {
        // war schon zu
    }

    private suspend fun serve(socket: Socket, busy: Boolean) {
        val source = DeadlineInput(socket, timeouts.headMs)
        val input = BufferedInputStream(source)
        val output = socket.getOutputStream()
        var request: HttpRequest? = null
        val response = try {
            if (busy) throw HttpError(503, "Too many connections")
            request = HttpParser.parse(input, output, socket.inetAddress?.hostAddress.orEmpty()) ?: return
            source.bodyStarts(timeouts.bodyMs)
            handler(request)
        } catch (e: HttpError) {
            HttpResponse(e.code, Json.encodeToString(CResult(false, e.message)))
        } catch (e: SocketTimeoutException) {
            HttpResponse(408, Json.encodeToString(CResult(false, "Request timed out")))
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            HttpResponse(500, Json.encodeToString(CResult(false, e.message ?: e.javaClass.simpleName)))
        }
        write(output, response)
        if (request?.body?.consumed != true) linger(socket)
    }

    /**
     * Wer noch sendet, sähe beim sofortigen Schließen „Verbindung zurückgesetzt“ statt der Antwort.
     * Deshalb in Grenzen weiterlesen, bis die Gegenseite fertig ist.
     */
    private fun linger(socket: Socket) {
        val end = System.nanoTime() + timeouts.lingerMs * 1_000_000L
        val buf = ByteArray(64 * 1024)
        var total = 0L
        try {
            socket.shutdownOutput()
            socket.soTimeout = timeouts.lingerIdleMs
            val input = socket.getInputStream()
            while (total < timeouts.lingerBytes && System.nanoTime() < end) {
                val n = input.read(buf)
                if (n < 0) return
                total += n
            }
        } catch (e: IOException) {
            // Zeit abgelaufen oder Gegenseite weg
        }
    }

    private fun write(out: OutputStream, response: HttpResponse) {
        val bytes = response.json.toByteArray(Charsets.UTF_8)
        out.write(
            ("HTTP/1.1 ${response.code} ${reason(response.code)}\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII) + bytes
        )
        out.flush()
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        408 -> "Request Timeout"
        409 -> "Conflict"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        414 -> "URI Too Long"
        429 -> "Too Many Requests"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        503 -> "Service Unavailable"
        507 -> "Insufficient Storage"
        else -> "Error"
    }

    /** Begrenzt bis [bodyStarts] die Gesamtzeit, nicht nur die Pause zwischen zwei Paketen. */
    private class DeadlineInput(private val socket: Socket, headMs: Int) : InputStream() {
        private val input = socket.getInputStream()
        private var end: Long? = System.nanoTime() + headMs * 1_000_000L

        fun bodyStarts(idleMs: Int) {
            end = null
            socket.soTimeout = idleMs
        }

        private fun limitWait() {
            val left = ((end ?: return) - System.nanoTime()) / 1_000_000L
            if (left <= 0) throw SocketTimeoutException()
            socket.soTimeout = left.toInt()
        }

        override fun read(): Int {
            limitWait()
            return input.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            limitWait()
            return input.read(b, off, len)
        }
    }
}

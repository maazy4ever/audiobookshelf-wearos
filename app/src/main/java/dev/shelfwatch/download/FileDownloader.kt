package dev.shelfwatch.download

import dev.shelfwatch.data.ApiException
import dev.shelfwatch.data.await
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Der Speicher ist voll; Wiederholen hilft erst, wenn Platz geschaffen wurde. */
class DiskFullException(cause: Throwable? = null) : IOException("Not enough storage", cause)

/** Woran der Server die Dateiversion erkennt; liegt neben der `.part`-Datei. */
@Serializable
internal data class PartInfo(val etag: String? = null, val lastModified: String? = null, val total: Long = -1) {
    /**
     * Wert für `If-Range`: Schwache ETags sind dort nicht erlaubt; strenge Server würden damit
     * jedes Mal die ganze Datei schicken.
     */
    val ifRange: String? get() = etag?.takeIf { !it.startsWith("W/") } ?: lastModified

    /** Beschreibt [other] dieselbe Datei? Es zählt nur, was beide Seiten kennen. */
    fun matches(other: PartInfo): Boolean =
        same(etag?.removePrefix("W/"), other.etag?.removePrefix("W/")) &&
            same(lastModified, other.lastModified) &&
            (total < 0 || other.total < 0 || total == other.total)

    private fun same(a: String?, b: String?) = a == null || b == null || a == b
}

/**
 * Lädt eine Datei nach `<Ziel>.part` und benennt sie um, sobald sie vollständig ist. Ein
 * vorhandener Teil wird per HTTP-Range fortgesetzt. Ob er zur Datei auf dem Server passt und ob
 * alles angekommen ist, entscheiden nur dessen Angaben (`Content-Range`, `Content-Length`, ETag).
 */
class FileDownloader(
    private val freeBytes: () -> Long = { Long.MAX_VALUE },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val open: (file: File, append: Boolean) -> OutputStream = ::FileOutputStream,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private enum class Outcome { DONE, NEXT_URL, RESTART }

    /**
     * Probiert [urls] der Reihe nach, solange der Server mit 403 oder 404 antwortet. [onBytes]
     * erhält die Größe des bisher geladenen Teils; sie kann kleiner werden, wenn neu begonnen wird.
     */
    suspend fun download(client: OkHttpClient, urls: List<String>, target: File, onBytes: (Long) -> Unit = {}) =
        withContext(io) {
            var restarted = false
            var next = 0
            var lastCode = 404
            while (next < urls.size) {
                val request = request(urls[next], target)
                val outcome = client.newCall(request).executeCancellable { response ->
                    if (response.code == 403 || response.code == 404) {
                        lastCode = response.code
                        Outcome.NEXT_URL
                    } else {
                        receive(response, target, onBytes)
                    }
                }
                when (outcome) {
                    Outcome.DONE -> return@withContext
                    Outcome.NEXT_URL -> next++
                    Outcome.RESTART -> {
                        discardPart(target)
                        if (restarted) throw IOException("Server contradicts itself about ${target.name}")
                        restarted = true
                    }
                }
            }
            throw ApiException(lastCode, "")
        }

    private fun request(url: String, target: File): Request {
        val existing = partFile(target).length()
        // identity: Eine komprimierte Antwort hätte weder brauchbare Länge noch Bereiche
        val builder = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (existing > 0) {
            builder.header("Range", "bytes=$existing-")
            readInfo(target)?.ifRange?.let { builder.header("If-Range", it) }
        }
        return builder.build()
    }

    private suspend fun receive(r: Response, target: File, onBytes: (Long) -> Unit): Outcome {
        val part = partFile(target)
        val existing = part.length()
        val known = readInfo(target)
        when (r.code) {
            416 -> {
                if (existing == 0L) throw ApiException(416, "")
                val total = totalOf(r.header("Content-Range")) ?: known?.total ?: -1
                // Der Teil muss genau so groß sein wie die Datei auf dem Server
                if (total != existing || known?.matches(infoOf(r, total)) == false) return Outcome.RESTART
                onBytes(existing)
                finish(target)
                return Outcome.DONE
            }
            206 -> {
                val range = r.header("Content-Range")
                val total = totalOf(range) ?: -1
                val info = infoOf(r, total)
                val start = range?.let { CONTENT_RANGE.find(it) }?.groupValues?.get(1)?.toLongOrNull()
                if (start != existing || known?.matches(info) == false) return Outcome.RESTART
                writeInfo(target, info)
                val length = r.body.contentLength()
                val expected = if (total >= 0) total else if (length >= 0) existing + length else -1
                write(r, part, append = true, existing, expected, onBytes)
            }
            else -> {
                if (!r.isSuccessful) throw ApiException(r.code, "")
                val expected = r.body.contentLength()
                part.delete()
                // Merkdatei vor dem ersten Byte: Ein Teil ohne sie ließe sich nicht mehr prüfen
                writeInfo(target, infoOf(r, expected))
                write(r, part, append = false, 0L, expected, onBytes)
            }
        }
        finish(target)
        return Outcome.DONE
    }

    private suspend fun write(r: Response, part: File, append: Boolean, from: Long, expected: Long, onBytes: (Long) -> Unit) {
        if (expected - from > freeBytes() - WRITE_RESERVE) throw DiskFullException()
        var written = from
        var nextSpaceCheck = from + SPACE_CHECK_INTERVAL
        val context = currentCoroutineContext()
        onDisk { open(part, append) }.use { out ->
            r.body.byteStream().use { input ->
                val buf = ByteArray(BUFFER)
                while (true) {
                    context.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    onDisk { out.write(buf, 0, n) }
                    written += n
                    onBytes(written)
                    if (written >= nextSpaceCheck) {
                        // Den Speicher nie ganz füllen, sonst scheitert auch das Sichern des Hörfortschritts
                        if (freeBytes() < WRITE_RESERVE) throw DiskFullException()
                        nextSpaceCheck = written + SPACE_CHECK_INTERVAL
                    }
                }
            }
            onDisk {
                out.flush()
                (out as? FileOutputStream)?.fd?.sync()
            }
        }
        if (expected in 0..<written) {
            // Mehr als angekündigt: nicht zu retten
            part.delete()
            throw IOException("Received $written of $expected bytes")
        }
        if (written < expected) throw IOException("Received $written of $expected bytes")
    }

    private inline fun <T> onDisk(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw if (isDiskFull(e)) DiskFullException(e) else e
    }

    private fun finish(target: File) {
        partFile(target).replaceAtomically(target)
        infoFile(target).delete()
    }

    private fun discardPart(target: File) {
        partFile(target).delete()
        infoFile(target).delete()
    }

    private fun infoOf(r: Response, total: Long) = PartInfo(r.header("ETag"), r.header("Last-Modified"), total)

    private fun readInfo(target: File): PartInfo? =
        runCatching { json.decodeFromString<PartInfo>(infoFile(target).readText()) }.getOrNull()

    private fun writeInfo(target: File, info: PartInfo) = onDisk { infoFile(target).writeText(json.encodeToString(info)) }

    companion object {
        private const val BUFFER = 128 * 1024
        private const val SPACE_CHECK_INTERVAL = 8L * 1024 * 1024
        /** So viel Speicher bleibt beim Schreiben immer frei. */
        internal const val WRITE_RESERVE = 20L * 1024 * 1024
        private val CONTENT_RANGE = Regex("""^bytes (\d+)-\d+/""")

        fun partFile(target: File) = File(target.path + ".part")
        internal fun infoFile(target: File) = File(target.path + ".part.info")

        private fun totalOf(contentRange: String?): Long? = contentRange?.substringAfterLast('/', "")?.trim()?.toLongOrNull()

        fun isDiskFull(e: Throwable): Boolean = e is DiskFullException || generateSequence(e) { it.cause }.take(10).any {
            val m = it.message.orEmpty()
            "ENOSPC" in m || "EDQUOT" in m || "No space left" in m
        }
    }
}

/** Ersetzt [target] in einem Schritt; es gibt immer entweder die alte oder die neue Datei. */
internal fun File.replaceAtomically(target: File) {
    Files.move(toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

/**
 * Führt den Aufruf aus und verarbeitet die Antwort. Wird die Coroutine abgebrochen, endet auch ein
 * gerade blockierendes Lesen sofort statt erst nach dem Zeitlimit.
 */
private suspend fun <T> Call.executeCancellable(block: suspend (Response) -> T): T {
    val call = this
    try {
        return coroutineScope {
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.await().use { block(it) }
            } finally {
                watcher.cancel()
            }
        }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive() // Folge des Abbruchs, kein Netzfehler
        throw e
    }
}

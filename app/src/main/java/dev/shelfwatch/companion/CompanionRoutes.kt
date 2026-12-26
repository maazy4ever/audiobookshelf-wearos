package dev.shelfwatch.companion

import android.content.Context
import android.os.Build
import android.provider.Settings
import dev.shelfwatch.BuildConfig
import dev.shelfwatch.R
import dev.shelfwatch.data.Auth
import dev.shelfwatch.data.LoginException
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.data.ProgressStore
import dev.shelfwatch.data.ProgressSyncer
import dev.shelfwatch.download.DlState
import dev.shelfwatch.download.DownloadEngine
import dev.shelfwatch.download.DownloadStore
import dev.shelfwatch.download.FileDownloader
import dev.shelfwatch.playback.LocalAudio
import dev.shelfwatch.playback.PlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.FileOutputStream
import java.io.IOException

/** Name der Uhr, wie er auch in den Systemeinstellungen steht. */
fun deviceName(context: Context): String =
    Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL

/**
 * Endpunkte der Companion-API. Alle außer /api/hello erfordern den Header `X-ShelfWatch-Pin`.
 * Dateiuploads (POST /api/local) werden als Binärstream direkt auf die Platte geschrieben.
 */
class CompanionRoutes(
    private val context: Context,
    private val json: Json,
    private val prefs: Prefs,
    private val auth: Auth,
    private val store: DownloadStore,
    private val engine: DownloadEngine,
    private val progress: ProgressStore,
    private val syncer: ProgressSyncer,
    private val playback: PlaybackState,
    private val uploads: Uploads,
    private val pinGuard: PinGuard = PinGuard(),
    private val freeBytes: () -> Long = store::freeBytes,
    /** Eine Anfrage mit richtigem Code von dieser Adresse */
    private val onRequest: (ip: String) -> Unit = {},
) {
    private val idPattern = Regex("^[A-Za-z0-9_-]{1,64}$")

    suspend fun handle(request: HttpRequest): HttpResponse = try {
        route(request)
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpError) {
        throw e
    } catch (e: Exception) {
        error(400, e.message ?: e.javaClass.simpleName)
    }

    private suspend fun route(r: HttpRequest): HttpResponse {
        val method = r.method
        val path = r.path
        if (method == "GET" && path == "/api/hello") {
            return reply(CHello("ShelfWatch", deviceName(context), BuildConfig.VERSION_NAME))
        }
        checkPin(r)?.let { return it }

        return when {
            method == "GET" && path == "/api/status" -> reply(status())
            method == "GET" && path == "/api/downloads" -> reply(downloads())
            method == "POST" && path == "/api/downloads" -> enqueue(json.decodeFromString<CEnqueue>(r.body.text()).itemId)
            method == "DELETE" && path.startsWith("/api/downloads/") -> remove(path.removePrefix("/api/downloads/"))
            method == "GET" && path == "/api/local" -> reply(LocalAudio.list(context).map { CLocalFile(it.first, it.second) })
            method == "POST" && path == "/api/local" -> upload(r)
            method == "DELETE" && path.startsWith("/api/local/") -> deleteLocal(decodeUrl(path.removePrefix("/api/local/")))
            method == "POST" && path == "/api/login" -> login(json.decodeFromString(r.body.text()))
            method == "POST" && path == "/api/logout" -> {
                auth.logout()
                ok()
            }
            else -> error(404, "Unknown path: $method $path")
        }
    }

    /** Liefert null bei richtigem Code, sonst die Fehlerantwort. */
    private fun checkPin(r: HttpRequest): HttpResponse? =
        when (pinGuard.check(r.ip, r.headers["x-shelfwatch-pin"], prefs.companionPin)) {
            PinGuard.Result.LOCKED -> error(429, str(R.string.err_too_many_attempts))
            PinGuard.Result.WRONG -> error(401, str(R.string.err_wrong_code))
            PinGuard.Result.OK -> {
                onRequest(r.ip)
                null
            }
        }

    private fun status(): CStatus {
        val now = playback.nowPlaying.value
        return CStatus(
            device = deviceName(context),
            appVersion = BuildConfig.VERSION_NAME,
            loggedIn = auth.loggedIn.value,
            authExpired = auth.authExpired.value,
            server = prefs.serverUrl,
            username = prefs.username.orEmpty(),
            freeBytes = freeBytes(),
            usedBytes = store.usedBytes(),
            pendingSync = progress.pending.value,
            lastSyncAt = syncer.status.value.lastSuccessAt,
            nowPlaying = now?.let {
                CNowPlaying(
                    itemId = it.itemId,
                    title = it.title,
                    positionSec = progress.get(it.itemId)?.currentTime ?: 0.0,
                    durationSec = it.duration,
                    playing = playback.isPlaying.value,
                )
            },
        )
    }

    private fun downloads(): List<CDownload> {
        val states = engine.state.value
        val items = store.items.value
        return (states.keys + items.keys).map { id ->
            val d = items[id]
            val s = states[id]
            // Nur diese Werte kennt die Windows-App
            val status = when (s?.status) {
                DlState.Status.QUEUED -> "queued"
                DlState.Status.RUNNING -> if (s.waitingForNetwork) "waiting" else "running"
                DlState.Status.PAUSED -> "waiting"
                DlState.Status.FAILED -> "failed"
                null -> if (d?.complete == true) "complete" else "incomplete"
            }
            CDownload(
                itemId = id,
                title = d?.title.orEmpty(),
                author = d?.author.orEmpty(),
                durationSec = d?.duration ?: 0.0,
                sizeBytes = d?.totalSize ?: 0L,
                status = status,
                progress = if (status == "complete") 1.0 else (s?.progress ?: engine.storedProgress(id)).toDouble(),
                error = s?.error,
            )
        }
    }

    private fun enqueue(itemId: String): HttpResponse {
        if (!idPattern.matches(itemId)) return error(400, str(R.string.err_invalid_id))
        if (!auth.loggedIn.value) return error(409, str(R.string.err_watch_not_signed_in))
        // Sonst bleibt der Download in der Warteschlange und startet beim nächsten Öffnen der App
        return if (engine.enqueue(itemId)) ok() else error(409, str(R.string.err_download_deferred))
    }

    private suspend fun remove(itemId: String): HttpResponse {
        if (!idPattern.matches(itemId)) return error(400, str(R.string.err_invalid_id))
        // Die Windows-App fragt gleich danach die Liste ab
        val job = engine.remove(itemId)
        withTimeoutOrNull(REMOVE_TIMEOUT_MS) { job.join() }
        return ok()
    }

    /**
     * Überträgt eine MP3/Opus-Datei: POST /api/local?name=<Dateiname>, Body = Rohdaten mit
     * Content-Length. Alle Ablehnungen kommen vor dem ersten Lesen des Inhalts.
     */
    private fun upload(r: HttpRequest): HttpResponse {
        val name = r.queryParam("name")?.let { LocalAudio.sanitize(it) } ?: return error(400, str(R.string.err_local_type))
        val length = r.body.length ?: return error(411, str(R.string.err_length_required))
        if (length <= 0 || length > MAX_UPLOAD) return error(413, str(R.string.err_local_too_large))
        val upload = uploads.begin(length, freeBytes()) ?: return error(507, str(R.string.err_local_no_space))
        upload.use {
            try {
                FileOutputStream(upload.part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = receive(r.body, buf) ?: return error(400, str(R.string.err_local_incomplete))
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            } catch (e: IOException) {
                return if (FileDownloader.isDiskFull(e)) error(507, str(R.string.err_local_no_space))
                else error(500, str(R.string.err_local_save))
            }
            if (!LocalAudio.replace(context, upload.part, name)) return error(500, str(R.string.err_local_save))
        }
        onRequest(r.ip)
        return ok()
    }

    /** null = Verbindung abgebrochen */
    private fun receive(body: HttpBody, buf: ByteArray): Int? = try {
        body.read(buf)
    } catch (e: IOException) {
        null
    }

    private fun deleteLocal(name: String): HttpResponse =
        if (LocalAudio.delete(context, name)) ok() else error(400, str(R.string.err_invalid_id))

    private suspend fun login(r: CLogin): HttpResponse = try {
        auth.login(r.server, r.username, r.password)
        ok()
    } catch (e: LoginException) {
        error(400, e.message ?: str(R.string.err_login_failed))
    }

    private inline fun <reified T> reply(value: T) = HttpResponse(200, json.encodeToString(value))
    private fun ok() = reply(CResult(true))
    private fun error(code: Int, message: String) = HttpResponse(code, json.encodeToString(CResult(false, message)))
    private fun str(id: Int) = context.getString(id)

    private companion object {
        const val MAX_UPLOAD = 2L * 1024 * 1024 * 1024
        const val REMOVE_TIMEOUT_MS = 5_000L
    }
}

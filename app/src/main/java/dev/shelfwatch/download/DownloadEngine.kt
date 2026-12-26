package dev.shelfwatch.download

import android.content.Context
import android.os.SystemClock
import dev.shelfwatch.R
import dev.shelfwatch.data.AbsApi
import dev.shelfwatch.data.ApiException
import dev.shelfwatch.data.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import java.io.File
import java.io.IOException

data class DlState(
    val status: Status,
    /** 0..1; bleibt bei PAUSED und FAILED auf dem erreichten Stand */
    val progress: Float = 0f,
    /** Grund für FAILED oder PAUSED */
    val error: String? = null,
    /** Verbindung weg: Zeitpunkt (elapsedRealtime), seit dem nichts mehr ankommt */
    val waitingSince: Long? = null,
) {
    /** true = der Download wartet auf Netz und setzt dann von selbst fort */
    val waitingForNetwork: Boolean get() = waitingSince != null

    enum class Status {
        QUEUED,
        RUNNING,
        /** Unterbrochen, bleibt in der Warteschlange: geht beim nächsten App-Start oder über WLAN weiter. */
        PAUSED,
        /** Endgültig gescheitert; Geladenes bleibt, [DownloadEngine.enqueue] setzt fort. */
        FAILED,
    }
}

/** Noch nicht vollständiger Download. [state] null = in einer früheren Sitzung gescheitert. */
data class IncompleteDownload(
    val itemId: String,
    /** leer, solange der Server noch nicht geantwortet hat */
    val title: String,
    val author: String,
    val loadedBytes: Long,
    val totalBytes: Long,
    val state: DlState?,
)

/** Hält den Prozess wach, während geladen wird (Vordergrunddienst). Aufrufe aus beliebigen Threads. */
interface DownloadHost {
    fun onBookStarted()

    /** Nichts mehr zu tun. Der Host gibt sich mit [DownloadEngine.releaseIfIdle] frei. */
    fun onIdle()
}

/** Startet einen [DownloadHost] (in Tests ersetzbar). */
interface DownloadLauncher {
    /** false = Android lässt den Start gerade nicht zu. */
    fun launch(): Boolean

    /** Später erneut [DownloadEngine.resumePending] versuchen, sobald es WLAN gibt. */
    fun resumeLater()
}

/**
 * Warteschlange, Zustand und Ablauf der Downloads. Lebt im Prozess; geladen wird nur, solange
 * mindestens ein [DownloadHost] angemeldet ist. Bei einem Verbindungsabbruch wird auf Netz gewartet
 * und per HTTP-Range fortgesetzt; erst nach 30 min ohne jeden Fortschritt pausiert der Download.
 */
class DownloadEngine(
    private val context: Context,
    private val api: AbsApi,
    private val prefs: Prefs,
    private val store: DownloadStore,
    private val files: FileDownloader,
    private val network: DownloadNetwork,
    private val launcher: DownloadLauncher,
    private val scope: CoroutineScope,
    /** Nach jedem fertigen Buch, solange das Netz noch gehalten wird. Fehler bleiben ohne Folgen. */
    private val onFinished: suspend (DownloadedItem) -> Unit = {},
    private val freeBytes: () -> Long = store::freeBytes,
    private val limits: Limits = Limits(),
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) {
    data class Limits(
        val stallMs: Long = 30 * 60_000L,
        /** Nach einem Stillstand für die weiteren Bücher, bis wieder etwas ankommt */
        val stallAgainMs: Long = 2 * 60_000L,
        val awaitOnlineMs: Long = 5 * 60_000L,
        val retryStepMs: Long = 2_000L,
        val retryMaxMs: Long = 30_000L,
    )

    /** Ein Durchgang für ein Buch. Nach Abbruch oder Pause ([active] = false) ändert er nichts mehr. */
    private class Run(val id: String, now: Long) {
        lateinit var job: Job
        @Volatile var active = true
        @Volatile var progressAt = now
        var reportedAt = 0L
    }

    /** Seit dem erlaubten Zeitraum kam kein einziges Byte an. */
    private class StalledException(cause: Throwable) : Exception(cause)

    /** Endgültiger Fehler mit fertiger Meldung. */
    private class FinalException(message: String) : Exception(message)

    private val lock = Any()
    // Alles Folgende nur mit [lock] ändern
    private val hosts = LinkedHashSet<DownloadHost>()
    private val pending = ArrayDeque<String>()
    private val removals = HashMap<String, Job>()
    private var current: Run? = null
    private var worker: Job? = null
    /** Vorheriger Worker, der noch ausläuft. Der nächste wartet auf ihn, damit nie zwei zugleich schreiben. */
    private var retired: Job? = null
    @Volatile private var stalled = false

    private val _state = MutableStateFlow(
        prefs.downloadQueue.associateWith { DlState(DlState.Status.PAUSED, storedProgress(it)) }
    )
    /** Alle nicht abgeschlossenen Downloads dieser Sitzung und der gespeicherten Warteschlange. */
    val state = _state.asStateFlow()

    /** Unvollständige Downloads: erst die aus [state], dann in früheren Sitzungen gescheiterte. */
    val incomplete: Flow<List<IncompleteDownload>> =
        combine(_state, store.items, ::incompleteOf).distinctUntilChanged().flowOn(Dispatchers.IO)

    /** Steht noch etwas in der dauerhaften Warteschlange? */
    val hasUnfinished: Boolean get() = prefs.downloadQueue.isNotEmpty()

    private fun incompleteOf(states: Map<String, DlState>, items: Map<String, DownloadedItem>): List<IncompleteDownload> {
        val others = items.values.filter { !it.complete && it.itemId !in states }.sortedBy { it.title.lowercase() }
        return (states.keys + others.map { it.itemId }).map { id ->
            val item = items[id]
            IncompleteDownload(
                itemId = id,
                title = item?.title.orEmpty(),
                author = item?.author.orEmpty(),
                loadedBytes = item?.let { store.loadedBytes(it) } ?: 0L,
                totalBytes = item?.totalSize ?: 0L,
                state = states[id],
            )
        }
    }

    /** Anteil 0..1, der von einem angefangenen Buch schon auf der Uhr liegt. */
    fun storedProgress(itemId: String): Float {
        val item = store.items.value[itemId] ?: return 0f
        val total = item.totalSize
        return if (total > 0) (store.loadedBytes(item).toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    // --- Aufträge ---------------------------------------------------------------

    /**
     * Lädt ein Buch oder setzt einen angefangenen, pausierten oder gescheiterten Download fort.
     * false = vorgemerkt, aber Android lässt den Start gerade nicht zu.
     */
    fun enqueue(itemId: String): Boolean {
        val needsHost = synchronized(lock) {
            if (itemId !in removals && store.get(itemId) != null) return true
            prefs.addToDownloadQueue(itemId)
            queue(itemId)
            ensureWorker()
            hosts.isEmpty()
        }
        return !needsHost || launchHost()
    }

    /** Setzt alles aus der dauerhaften Warteschlange fort. Endgültig Gescheitertes gehört nicht dazu. */
    fun resumePending(): Boolean {
        if (!prefs.isLoggedIn) return true
        val needsHost = synchronized(lock) {
            prefs.downloadQueue.forEach { queue(it) }
            ensureWorker()
            hosts.isEmpty() && pending.isNotEmpty()
        }
        return !needsHost || launchHost()
    }

    /**
     * Bricht einen laufenden oder wartenden Download sofort ab bzw. entfernt einen fertigen und löscht
     * seine Dateien im Hintergrund. Ein sofort folgendes [enqueue] beginnt danach von vorn.
     */
    fun remove(itemId: String): Job = synchronized(lock) {
        prefs.removeFromDownloadQueue(itemId)
        pending.remove(itemId)
        val running = current?.takeIf { it.id == itemId }
        running?.active = false
        running?.job?.cancel()
        _state.update { it - itemId }

        val previous = removals[itemId]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            running?.job?.join() // schreibt danach nicht mehr
            store.delete(itemId)
        }
        removals[itemId] = job
        job.invokeOnCompletion { synchronized(lock) { if (removals[itemId] === job) removals.remove(itemId) } }
        job.start()
        job
    }

    /** Mit [lock] aufrufen. */
    private fun queue(itemId: String) {
        if (itemId in pending || current?.let { it.active && it.id == itemId } == true) return
        pending.addLast(itemId)
        _state.update { it + (itemId to DlState(DlState.Status.QUEUED, it[itemId]?.progress ?: 0f)) }
    }

    private fun launchHost(): Boolean = launcher.launch().also { if (!it) launcher.resumeLater() }

    // --- Hosts ------------------------------------------------------------------

    fun addHost(host: DownloadHost) {
        val idle = synchronized(lock) {
            hosts += host
            ensureWorker()
            worker == null
        }
        if (idle) host.onIdle()
    }

    /** Meldet [host] ab, aber nur, wenn wirklich nichts mehr zu tun ist. */
    fun releaseIfIdle(host: DownloadHost): Boolean = synchronized(lock) {
        if (worker != null || pending.isNotEmpty()) return false
        hosts -= host
        true
    }

    /** [host] endet. Ohne einen anderen pausiert alles; [reason] wird angezeigt. */
    fun removeHost(host: DownloadHost, reason: String? = null) {
        synchronized(lock) { hosts -= host }
        pauseWithoutHost(reason)
    }

    /** Es ließ sich kein Host starten bzw. der letzte ist weg: Einträge bleiben für später vorgemerkt. */
    fun pauseWithoutHost(reason: String? = null) {
        synchronized(lock) {
            if (hosts.isNotEmpty()) return
            val open = pending + listOfNotNull(current?.takeIf { it.active }?.id)
            current?.active = false
            pending.clear()
            worker?.let {
                it.cancel()
                retired = it
            }
            worker = null
            if (open.isEmpty()) return
            _state.update { m ->
                m.mapValues { (id, s) ->
                    if (id in open) DlState(DlState.Status.PAUSED, s.progress, reason) else s
                }
            }
        }
        launcher.resumeLater()
    }

    /**
     * Wird gerade geladen? Wer schon über 30 min nur auf Netz wartet, zählt nicht mehr
     * und hält die PC-Verbindung nicht aktiv.
     */
    fun isWorking(): Boolean = synchronized(lock) {
        if (worker == null) return false
        val since = current?.takeIf { it.active }?.let { _state.value[it.id]?.waitingSince } ?: return true
        elapsed() - since <= limits.stallMs
    }

    // --- Ablauf -----------------------------------------------------------------

    /** Mit [lock] aufrufen. */
    private fun ensureWorker() {
        if (worker != null || hosts.isEmpty() || pending.isEmpty()) return
        val previous = retired
        worker = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            work()
        }.also { it.start() }
    }

    private suspend fun work() {
        stalled = false
        var paused = false
        try {
            supervisorScope {
                while (true) {
                    val run = startNext(this) ?: break
                    hostList().forEach { it.onBookStarted() }
                    run.job.join()
                    paused = paused || stalled
                }
            }
        } finally {
            network.release()
        }
        if (paused) launcher.resumeLater()
        hostList().forEach { it.onIdle() }
    }

    private fun hostList() = synchronized(lock) { hosts.toList() }

    private fun startNext(workScope: CoroutineScope): Run? = synchronized(lock) {
        workScope.ensureActive() // abgelöst: nichts mehr aus der Warteschlange nehmen
        current = null
        val id = pending.removeFirstOrNull()
        if (id == null) {
            retired = worker
            worker = null
            return null
        }
        val removal = removals[id]
        val run = Run(id, elapsed())
        run.job = workScope.launch(start = CoroutineStart.LAZY) {
            removal?.join() // Dateien des abgebrochenen Vorgängers sind dann weg
            download(run)
        }
        current = run
        change(run) { DlState(DlState.Status.RUNNING, it.progress) }
        run
    }

    private suspend fun download(run: Run) {
        try {
            val item = if (store.get(run.id) == null) load(run) else null
            if (end(run, null)) item?.let { onFinished(it) }
        } catch (e: CancellationException) {
            throw e // abgebrochen oder ohne Host: Zustand ist schon gesetzt
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (e is StalledException) {
                stalled = true
                end(run, DlState(DlState.Status.PAUSED, error = str(R.string.dl_paused)))
            } else {
                end(run, DlState(DlState.Status.FAILED, error = describe(e)))
            }
        }
    }

    /** Schließt den Durchgang ab; null = fertig geladen. false, wenn er vorher abgebrochen wurde. */
    private fun end(run: Run, result: DlState?): Boolean = synchronized(lock) {
        if (!run.active) return false
        if (result?.status != DlState.Status.PAUSED) prefs.removeFromDownloadQueue(run.id)
        if (result == null) _state.update { it - run.id } else change(run) { result.copy(progress = storedProgress(run.id)) }
        run.active = false
        true
    }

    private fun change(run: Run, transform: (DlState) -> DlState) = synchronized(lock) {
        if (run.active) _state.update { m -> m + (run.id to transform(m[run.id] ?: DlState(DlState.Status.RUNNING))) }
    }

    private suspend fun load(run: Run): DownloadedItem {
        val item = describeBook(run)
        discardOutdated(item)
        store.saveMeta(item)
        val missing = item.tracks.sumOf { t ->
            if (store.trackFile(run.id, t).exists()) 0L else (t.size - store.loadedBytes(run.id, t)).coerceAtLeast(0L)
        }
        if (missing > 0 && missing + RESERVE_BYTES > freeBytes()) throw DiskFullException()

        // Die Größen des Servers dienen nur der Anzeige, sie können veraltet sein
        val total = item.tracks.sumOf { weight(it) }.toDouble()
        var done = 0L
        for (t in item.tracks) {
            val target = store.trackFile(run.id, t)
            if (!target.exists()) {
                val urls = listOf(api.downloadUrl(run.id, t.ino), api.fileUrl(run.id, t.ino))
                fetch(run, urls, target) { bytes -> report(run, (done + bytes.coerceAtMost(weight(t))) / total) }
            }
            done += weight(t)
            report(run, done / total, force = true)
        }
        val hasCover = loadCover(run.id)
        currentCoroutineContext().ensureActive()
        val complete = item.copy(hasCover = hasCover, complete = true, downloadedAt = System.currentTimeMillis())
        store.prune(complete)
        store.saveMeta(complete)
        return complete
    }

    private fun weight(t: LocalTrack) = t.size.coerceAtLeast(1L)

    private suspend fun describeBook(run: Run): DownloadedItem {
        val li = retrying(run) { api.item(run.id) }
        val media = li.media ?: throw FinalException(str(R.string.err_no_media))
        val audio = media.audioFiles.filter { !it.exclude }.sortedBy { it.index }
        if (audio.isEmpty()) throw FinalException(str(R.string.err_no_audio))
        return DownloadedItem(
            itemId = run.id,
            libraryId = li.libraryId,
            title = media.metadata.title ?: str(R.string.audiobook),
            author = media.metadata.authorName.orEmpty(),
            duration = media.duration,
            tracks = audio.map {
                LocalTrack(
                    index = it.index,
                    ino = it.ino,
                    fileName = it.metadata.filename,
                    ext = it.metadata.ext.trimStart('.').ifBlank { "audio" },
                    duration = it.duration,
                    size = it.metadata.size,
                )
            },
            chapters = media.chapters.map { LocalChapter(it.start, it.end, it.title) },
        )
    }

    /**
     * Hat der Server seit dem letzten Versuch andere Dateien gemeldet, passen die geladenen eventuell
     * nicht mehr dazu. Angefangene mit Merkdatei prüft der [FileDownloader] selbst.
     */
    private fun discardOutdated(item: DownloadedItem) {
        val before = store.items.value[item.itemId]?.tracks.orEmpty().associateBy { it.index }
        for (t in item.tracks) {
            val old = before[t.index]
            if (old != null && old.ino == t.ino && old.size == t.size) continue
            val file = store.trackFile(item.itemId, t)
            if (t.size <= 0 || file.length() != t.size) file.delete()
            if (!FileDownloader.infoFile(file).exists()) FileDownloader.partFile(file).delete()
        }
    }

    private suspend fun loadCover(itemId: String): Boolean = try {
        files.download(network.client(), listOf(api.coverUrl(itemId, 400)), store.coverFile(itemId))
        true
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        store.coverFile(itemId).exists()
    }

    private suspend fun fetch(run: Run, urls: List<String>, target: File, onBytes: (Long) -> Unit) {
        var last = FileDownloader.partFile(target).length()
        var best = last
        var restarts = 0
        retrying(run) {
            val client = network.client()
            val attemptStart = run.progressAt
            try {
                files.download(client, urls, target) { bytes ->
                    // Muss neu begonnen werden, zählt das nur wenige Male als Fortschritt. Sonst liefe ein
                    // Server ohne Range-Unterstützung bei schlechter Verbindung endlos.
                    if (bytes < last && restarts < MAX_RESTARTS) {
                        restarts++
                        best = 0
                    }
                    last = bytes
                    if (bytes > best) {
                        best = bytes
                        run.progressAt = elapsed()
                        stalled = false
                    }
                    onBytes(bytes)
                }
                network.succeeded()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is ApiException && e.code in FILE_GONE) throw FinalException(str(R.string.err_file_access))
                if (isTemporary(e)) {
                    if (run.progressAt != attemptStart) network.succeeded()
                    network.failed()
                }
                throw e
            }
        }
    }

    /** Wiederholt [block] bei Netzproblemen, bis [Limits.stallMs] lang nichts mehr vorangeht. */
    private suspend fun <T> retrying(run: Run, block: suspend () -> T): T {
        run.progressAt = elapsed()
        var attempt = 0
        while (true) {
            val before = run.progressAt
            try {
                return block()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (!isTemporary(e)) throw e
                val limit = if (stalled) limits.stallAgainMs else limits.stallMs
                if (elapsed() - run.progressAt > limit) throw StalledException(e)
                attempt = if (run.progressAt != before) 1 else attempt + 1
                change(run) { it.copy(waitingSince = it.waitingSince ?: elapsed()) }
                network.awaitOnline(limits.awaitOnlineMs)
                delay((limits.retryStepMs * attempt).coerceAtMost(limits.retryMaxMs))
            }
        }
    }

    private fun isTemporary(e: IOException) = when {
        FileDownloader.isDiskFull(e) -> false
        e is ApiException -> e.code !in 400..499 || e.code in RETRY_HTTP
        else -> true
    }

    private fun describe(e: Exception): String = when {
        FileDownloader.isDiskFull(e) -> str(R.string.err_dl_no_space)
        e is ApiException && e.code == 401 -> str(R.string.auth_expired)
        e is ApiException && e.code == 403 -> str(R.string.err_no_permission)
        e is ApiException && e.code in FILE_GONE -> str(R.string.err_book_gone)
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun report(run: Run, fraction: Double, force: Boolean = false) {
        val now = elapsed()
        val waiting = _state.value[run.id]?.waitingForNetwork == true
        if (!force && !waiting && now - run.reportedAt < REPORT_INTERVAL_MS) return
        run.reportedAt = now
        change(run) { DlState(DlState.Status.RUNNING, fraction.toFloat().coerceIn(0f, 1f)) }
    }

    private fun str(id: Int) = context.getString(id)

    private companion object {
        /** Muss nach dem Download noch frei sein. */
        const val RESERVE_BYTES = 50L * 1024 * 1024
        const val REPORT_INTERVAL_MS = 1_000L
        const val MAX_RESTARTS = 3
        val FILE_GONE = setOf(403, 404, 410)
        val RETRY_HTTP = setOf(408, 425, 429)
    }
}

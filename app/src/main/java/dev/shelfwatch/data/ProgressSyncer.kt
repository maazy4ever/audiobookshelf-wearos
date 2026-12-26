package dev.shelfwatch.data

import android.os.SystemClock
import dev.shelfwatch.playback.LocalAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

data class SyncStatus(
    /** Letzter echter Datenaustausch mit dem Server; überlebt Neustarts */
    val lastSuccessAt: Long = 0L,
    val lastAttemptAt: Long = 0L,
    val lastError: String? = null,
)

/**
 * Überträgt den Hörfortschritt zum Server. Einzige Stelle, die Fortschritt sendet.
 *
 * - Der Wiedergabedienst meldet über [open] und [OpenBook]; gespeichert wird sofort lokal,
 *   gesendet danach der Reihe nach in [scope].
 * - Alle Sendungen laufen unter [mutex], und der zu sendende Stand wird erst dort gelesen.
 *   So kann kein alter Stand einen neueren überholen.
 * - Fehlgeschlagenes bleibt im [ProgressStore] offen, auch die Hörzeit, und wird später
 *   über [pushPending] nachgeholt.
 */
class ProgressSyncer(
    private val api: ProgressApi,
    private val prefs: Prefs,
    private val progress: ProgressStore,
    private val clock: ServerClock,
    private val scheduler: SyncScheduler,
    private val scope: CoroutineScope,
    /** Bücher, die ohne Netz starten können und deren Server-Stand deshalb lokal bekannt sein muss */
    private val downloaded: () -> Set<String> = { emptySet() },
    private val now: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) {
    private val _status = MutableStateFlow(SyncStatus(lastSuccessAt = prefs.lastSyncAt))
    val status = _status.asStateFlow()

    private val mutex = Mutex()
    private val jobs = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** Laufende Übertragung, abbrechbar beim Kontowechsel */
    @Volatile
    private var transfer: Deferred<*>? = null

    /** Zuletzt geöffnetes, noch nicht geschlossenes Buch */
    @Volatile
    private var current: OpenBook? = null

    /** Ungerade, während das Konto wechselt; Antworten aus einem früheren Konto werden so erkannt. */
    private val accountEpoch = AtomicInteger()

    /** Zuletzt gesendete Position je Buch, um eigene Stände auf dem Server wiederzuerkennen. */
    private val sentPositions = ConcurrentHashMap<String, Double>()

    private val gate = Any()
    private var runningPushes = 0
    private var nextRestartAt = 0L

    init {
        scope.launch {
            for (job in jobs) {
                try {
                    job()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportFailure(e) // die Warteschlange muss weiterlaufen
                }
            }
        }
    }

    // --- Schnittstelle für die Wiedergabe -------------------------------------

    /**
     * Meldet den Start eines Buchs an der Position [startSec]. Ein noch offenes Buch wird vorher
     * geschlossen. Die Server-Sitzung wird im Hintergrund geöffnet.
     */
    fun open(itemId: String, durationSec: Double, startSec: Double): OpenBook {
        current?.end()
        val book = OpenBook(itemId, durationSec, progress.account, startSec)
        if (!book.isLocal) {
            current = book
            book.enqueue()
        }
        return book
    }

    /** Ein laufendes Buch. Aufrufe kehren sofort zurück, der Stand ist dann lokal gespeichert. */
    inner class OpenBook internal constructor(
        val itemId: String,
        val durationSec: Double,
        internal val account: String,
        startSec: Double,
    ) {
        internal val isLocal = LocalAudio.isLocalId(itemId)
        private val queued = AtomicBoolean()
        private var lastPosition = startSec
        private var lastFinished = false
        private var unsavedListened = 0.0

        @Volatile
        internal var closed = false

        // Nur unter dem Mutex verwendet
        internal var sessionId: String? = null
        internal var nextOpenAt = Long.MIN_VALUE

        /**
         * Zwischenstand. [listenedSec] ist die seit der letzten Meldung gehörte Zeit.
         * Mit [send] = false wird nur lokal gespeichert, die nächste Meldung überträgt mit.
         */
        fun report(positionSec: Double, listenedSec: Double, finished: Boolean = false, send: Boolean = true) {
            save(positionSec, listenedSec, finished)
            if (send) enqueue()
        }

        /** Letzter Stand; schließt danach die Server-Sitzung. */
        fun close(positionSec: Double, listenedSec: Double, finished: Boolean = false) {
            save(positionSec, listenedSec, finished)
            end()
        }

        internal fun end() {
            if (closed) return
            closed = true
            if (current === this) current = null
            enqueue()
        }

        /**
         * Ohne Änderung bleibt der alte Zeitstempel. Sonst würde das Beenden eines lange
         * pausierten Buchs den inzwischen am Handy gehörten Fortschritt überschreiben.
         */
        private fun save(positionSec: Double, listenedSec: Double, finished: Boolean) {
            unsavedListened += listenedSec
            if (abs(positionSec - lastPosition) < 1.0 && finished == lastFinished && unsavedListened < 1.0) return
            progress.put(itemId, positionSec, durationSec, finished, unsavedListened, account)
            lastPosition = positionSec
            lastFinished = finished
            unsavedListened = 0.0
        }

        internal fun enqueue() {
            // Wartet das Buch schon, nimmt der Durchlauf den neuesten Stand mit
            if (!isLocal && queued.compareAndSet(false, true)) {
                jobs.trySend {
                    queued.set(false)
                    process(this)
                }
            }
        }

        internal val belongsToCurrentAccount: Boolean
            get() = progress.resolve(account) == progress.account
    }

    /**
     * Startposition in Sekunden: gleicht mit dem Server ab, falls er innerhalb von [serverWaitMs]
     * antwortet; mit 0 zählt sofort der lokale Stand. Beendete Bücher beginnen von vorn.
     */
    suspend fun startPosition(itemId: String, durationSec: Double, serverWaitMs: Long = START_TIMEOUT_MS): Double {
        if (serverWaitMs > 0 && !LocalAudio.isLocalId(itemId)) {
            try {
                withTimeoutOrNull(serverWaitMs) { fetchProgress(itemId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // offline: lokaler Stand
            }
        }
        val p = progress.get(itemId) ?: return 0.0
        val atEnd = p.isFinished || (durationSec > 0 && p.currentTime >= durationSec - 5)
        return if (atEnd) 0.0 else p.currentTime.coerceAtLeast(0.0)
    }

    // --- Server-Stände abfragen -----------------------------------------------

    /** Fragt den Fortschritt eines Buchs ab und führt ihn mit dem lokalen Stand zusammen. */
    suspend fun fetchProgress(itemId: String): MediaProgress? {
        val epoch = accountEpoch.get()
        val account = progress.account
        // Vor der Anfrage lesen: Was danach übertragen wird, kennt die Antwort noch nicht
        val before = progress.get(itemId)
        val server = api.progress(itemId)
        if (server != null && isSameAccount(epoch)) merge(account, itemId, before, server)
        return server
    }

    /**
     * Lädt das Benutzerkonto, trägt eine noch fehlende Konto-ID nach und gleicht alle Bücher ab,
     * zu denen es einen lokalen Stand gibt oder die auf der Uhr liegen. Ein nie geöffneter Download
     * begänne sonst offline bei 0 und überschriebe später den Stand vom Handy.
     */
    suspend fun fetchMe(): AbsUser {
        val epoch = accountEpoch.get()
        val account = progress.account
        val before = progress.entries.value
        val me = api.me()
        if (me.id.isBlank()) return me
        if (prefs.userId.isNullOrBlank()) mutex.withLock {
            // Der Token gehört zum bisher nur dem Namen nach bekannten Konto
            if (isSameAccount(epoch) && prefs.userId.isNullOrBlank()) {
                prefs.userId = me.id
                progress.useCurrentAccount()
            }
        }
        if (isSameAccount(epoch) && prefs.userId == me.id) {
            val offline = downloaded()
            me.mediaProgress
                .filter { it.episodeId == null && (it.libraryItemId in before || it.libraryItemId in offline) }
                .forEach { merge(account, it.libraryItemId, before[it.libraryItemId], it) }
        }
        return me
    }

    private fun isSameAccount(epoch: Int) =
        epoch % 2 == 0 && accountEpoch.get() == epoch && prefs.isLoggedIn

    private fun merge(account: String, itemId: String, local: LocalProgress?, server: MediaProgress) {
        if (isServerAhead(itemId, local, server)) {
            progress.adoptServer(server.copy(libraryItemId = itemId), local, account)
        }
    }

    private fun isServerAhead(itemId: String, local: LocalProgress?, server: MediaProgress): Boolean {
        // Unsere eigene Meldung kam an, nur die Antwort ging verloren: seitdem hat niemand anders gehört
        val own = sentPositions[itemId]?.let { abs(it - server.currentTime) < 0.5 } == true
        if (own && local?.dirty == true) return false
        return serverWins(local, server, clock.offsetMs)
    }

    // --- Nachholen offener Stände ---------------------------------------------

    /** Offene Stände und nennenswerte noch nicht gemeldete Hörzeit des aktuellen Kontos. */
    private fun unsynced(): Map<String, LocalProgress> = progress.entries.value
        .filter { (id, p) -> !LocalAudio.isLocalId(id) && (p.dirty || p.unsentListened >= MIN_LISTENED_SEC) }

    /** Überträgt alles Offene. false = etwas ist fehlgeschlagen und wird später wiederholt. */
    suspend fun pushPending(): Boolean {
        if (!prefs.isLoggedIn || unsynced().isEmpty()) return true
        if (prefs.userId.isNullOrBlank() && !fetchMissingUserId()) {
            ensureScheduled()
            return false
        }
        var ok = true
        var networkErrors = 0
        val tried = HashSet<Pair<String, Long>>()
        var registered = true
        synchronized(gate) { runningPushes++ }
        try {
            while (networkErrors < MAX_NETWORK_ERRORS) {
                // Abmelden und „nichts mehr offen“ gehören zusammen, damit [schedule] nichts übersieht
                val (itemId, p) = synchronized(gate) {
                    unsynced().entries.firstOrNull { (id, p) -> (id to p.lastUpdate) !in tried }
                        .also { if (it == null) { runningPushes--; registered = false } }
                } ?: break
                tried += itemId to p.lastUpdate
                val outcome = attempt { sendItem(itemId, openBookFor(itemId)) }
                if (outcome != Outcome.OK) ok = false
                if (outcome == Outcome.NETWORK) networkErrors++
                if (outcome == Outcome.INTERRUPTED) break
            }
        } finally {
            if (registered) synchronized(gate) { runningPushes-- }
        }
        if (!ok) ensureScheduled()
        return ok
    }

    private suspend fun fetchMissingUserId(): Boolean = try {
        fetchMe()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        true
    } catch (e: Exception) {
        reportFailure(e)
        false
    }

    /**
     * Startet den Hintergrund-Sync neu, auch wenn ein Versuch gerade abwartet. Gedacht für
     * Anlässe, bei denen der Server wahrscheinlich erreichbar ist.
     */
    fun schedule() {
        if (unsynced().isEmpty()) return
        // Ein laufender Durchgang nimmt neue Stände mit; Ersetzen würde ihn abbrechen
        if (synchronized(gate) { runningPushes > 0 }) return
        scheduler.schedule(restart = true)
    }

    /** Sorgt dafür, dass ein Hintergrund-Sync eingeplant ist, ohne dessen Wartezeit zu verkürzen. */
    fun ensureScheduled() {
        if (unsynced().isNotEmpty()) scheduler.schedule(restart = false)
    }

    /** Wartet auf alle gemeldeten Stände und holt Offenes nach. false = nicht alles geschafft. */
    suspend fun flush(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) {
        awaitReported()
        pushPending()
    } ?: false

    /**
     * Wartet, bis alle bisherigen Meldungen übertragen oder gescheitert sind. Damit weiß die
     * Wiedergabe, wie lange sie die Uhr nach einer Pause wach halten muss.
     */
    suspend fun awaitReported() {
        val done = CompletableDeferred<Unit>()
        jobs.trySend { done.complete(Unit) }
        done.await()
    }

    /**
     * Führt [change] (Anmelden, Abmelden) aus, während garantiert nichts gesendet wird. Eine laufende
     * Übertragung wird abgebrochen; ihr Stand bleibt offen und an das alte Konto gebunden.
     */
    suspend fun changeAccount(change: () -> Unit) {
        accountEpoch.incrementAndGet()
        try {
            transfer?.cancel()
            mutex.withLock {
                val before = progress.account
                change()
                progress.useCurrentAccount()
                if (progress.account != progress.resolve(before)) {
                    sentPositions.clear()
                    prefs.lastSyncAt = 0L
                    _status.value = SyncStatus()
                }
            }
        } finally {
            accountEpoch.incrementAndGet()
        }
    }

    // --- Übertragung ----------------------------------------------------------

    private enum class Outcome { OK, REFUSED, NETWORK, INTERRUPTED }

    /** Verarbeitet eine Meldung der Wiedergabe. */
    private suspend fun process(book: OpenBook) {
        if (!book.belongsToCurrentAccount || !prefs.isLoggedIn) return
        val outcome = attempt { sendItem(book.itemId, book) }
        if (outcome != Outcome.OK) {
            ensureScheduled()
            return
        }
        // Server ist erreichbar: anderes Offenes nachholen, aber nicht alle 15 s aufs Neue
        if (unsynced().isNotEmpty() && (book.closed || elapsed() >= nextRestartAt)) {
            nextRestartAt = elapsed() + RESTART_INTERVAL_MS
            schedule()
        }
    }

    /** Führt eine Übertragung unter dem Mutex aus und wertet das Ergebnis aus. */
    private suspend fun attempt(block: suspend () -> Boolean): Outcome = mutex.withLock {
        if (!prefs.isLoggedIn || accountEpoch.get() % 2 != 0) return Outcome.INTERRUPTED
        try {
            supervisorScope {
                val run = async { block() }
                transfer = run
                // Kontowechsel kurz vor dem Setzen von [transfer] nicht verpassen
                if (accountEpoch.get() % 2 != 0) run.cancel()
                if (run.await()) reportSuccess()
            }
            Outcome.OK
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            Outcome.INTERRUPTED
        } catch (e: Exception) {
            reportFailure(e)
            if (e is ApiException) Outcome.REFUSED else Outcome.NETWORK
        } finally {
            transfer = null
        }
    }

    private fun openBookFor(itemId: String): OpenBook =
        current?.takeIf { it.itemId == itemId && it.belongsToCurrentAccount }
            // Nicht (mehr) laufendes Buch: Sitzung nur kurz öffnen, um Hörzeit gutzuschreiben
            ?: OpenBook(itemId, 0.0, progress.account, 0.0).apply { closed = true }

    /**
     * Sendet den aktuellen Stand eines Buchs und öffnet oder schließt bei Bedarf dessen Sitzung.
     * Liefert true, wenn der Server tatsächlich geantwortet hat.
     */
    private suspend fun sendItem(itemId: String, book: OpenBook): Boolean {
        progress.flush()
        // Vor dem Stand lesen: Wird das Buch erst währenddessen geschlossen, folgt noch ein Durchlauf
        val closing = book.closed
        var contact = false
        var server: MediaProgress? = null
        var p = progress.get(itemId)

        // Frische Stände einer offenen Sitzung direkt senden, alles andere vorher vergleichen. Auch
        // reine Hörzeit: Ihre Sitzung überträgt die Position mit, die am Handy überholt sein kann
        if (p != null && (p.dirty || p.unsentListened > 0) && (book.sessionId == null || !isFresh(p))) {
            server = api.progress(itemId)
            contact = true
            if (server != null) {
                merge(progress.account, itemId, p, server)
                p = progress.get(itemId)
            }
        }
        if (p != null && !p.dirty && p.unsentListened > 0 && p.isFinished && p.duration - p.currentTime > 5) {
            // Eine Sitzung mit dieser Position würde das beendete Buch wieder als offen markieren
            progress.consumeListened(itemId, p.unsentListened)
            p = p.copy(unsentListened = 0.0)
        }

        val hasData = p != null && (p.dirty || p.unsentListened > 0)
        var sent = false
        if (hasData && book.sessionId != null) {
            sent = sendToSession(itemId, book, p)
            contact = true
        }
        if (book.sessionId == null && !(hasData && sent) && shouldOpenSession(book, closing, p)) {
            book.nextOpenAt = elapsed() + REOPEN_INTERVAL_MS
            contact = openSession(book) || contact
            if (hasData && book.sessionId != null) sent = sendToSession(itemId, book, p)
        }
        if (p != null && p.dirty) {
            // Sitzungen kennen kein „beendet“
            if (!sent || p.isFinished) patch(itemId, p, server)
            progress.markClean(itemId, p.lastUpdate)
            contact = true
        }

        val sid = book.sessionId
        if (sid != null && (closing || p?.isFinished == true)) {
            book.sessionId = null
            try {
                api.closeSession(sid)
                contact = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Der Server schließt verwaiste Sitzungen selbst
            }
        }
        return contact
    }

    // Marken laufen bei schnellen Änderungen bis zu 1 s vor, siehe [ProgressStore.put]
    private fun isFresh(p: LocalProgress) = now() - p.lastUpdate in -1_000..FRESH_MS

    private fun shouldOpenSession(book: OpenBook, closing: Boolean, p: LocalProgress?): Boolean {
        val credit = (p?.unsentListened ?: 0.0) >= MIN_LISTENED_SEC
        if (closing) {
            // Der Server erlaubt je Gerät nur eine Sitzung; die des laufenden Buchs nicht verdrängen
            return credit && current?.sessionId == null
        }
        // Beendet und noch nicht von vorn begonnen: nur für restliche Hörzeit
        if (p != null && p.isFinished && !credit) return false
        return elapsed() >= book.nextOpenAt
    }

    /** true, wenn der Server geantwortet hat; auch dann kann er die Sitzung verweigert haben. */
    private suspend fun openSession(book: OpenBook): Boolean = try {
        book.sessionId = api.startSession(book.itemId)
        true
    } catch (e: ApiException) {
        if (e.code == 401) throw e
        false
    }

    /** false, wenn der Server die Sitzung nicht (mehr) annimmt. Die Hörzeit bleibt dann stehen. */
    private suspend fun sendToSession(itemId: String, book: OpenBook, p: LocalProgress): Boolean {
        sentPositions[itemId] = p.currentTime
        try {
            api.syncSession(book.sessionId!!, p.currentTime, p.unsentListened, p.duration)
        } catch (e: ApiException) {
            if (e.code == 401) throw e
            book.sessionId = null
            return false
        }
        progress.consumeListened(itemId, p.unsentListened)
        return true
    }

    private suspend fun patch(itemId: String, p: LocalProgress, server: MediaProgress?) {
        sentPositions[itemId] = p.currentTime
        try {
            api.updateProgress(itemId, p.currentTime, p.duration, p.isFinished)
            // Beim Wechsel von „beendet“ auf „offen“ setzt ABS die Position auf 0 und verwirft die
            // mitgesendete; erst die zweite Meldung zählt
            if (server?.isFinished == true && !p.isFinished) {
                api.updateProgress(itemId, p.currentTime, p.duration, false)
            }
        } catch (e: ApiException) {
            if (e.code != 404) throw e
            // Auch ein Proxy vor einem gestoppten Server antwortet mit 404. Nur wenn ABS selbst
            // antwortet, ist das Buch wirklich gelöscht und der Stand gilt als erledigt.
            if (api.me().id.isBlank()) throw e
            progress.consumeListened(itemId, p.unsentListened)
        }
    }

    // --- Status ---------------------------------------------------------------

    private fun reportSuccess() {
        val time = now()
        prefs.lastSyncAt = time
        _status.value = SyncStatus(lastSuccessAt = time, lastAttemptAt = time)
    }

    private fun reportFailure(e: Exception) {
        _status.update { it.copy(lastAttemptAt = now(), lastError = e.message ?: e.javaClass.simpleName) }
    }

    private companion object {
        const val START_TIMEOUT_MS = 3_000L

        /** So lange nach dem Speichern gilt ein Stand als sicher neuer als der des Servers. */
        const val FRESH_MS = 30_000L

        /** Höchstens ein Versuch pro Minute, eine Sitzung zu öffnen */
        const val REOPEN_INTERVAL_MS = 60_000L
        const val RESTART_INTERVAL_MS = 5 * 60_000L

        /** Für weniger Hörzeit lohnt keine eigene Sitzung */
        const val MIN_LISTENED_SEC = 5.0
        const val MAX_NETWORK_ERRORS = 2
    }
}

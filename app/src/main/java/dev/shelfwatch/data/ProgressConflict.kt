package dev.shelfwatch.data

/**
 * Einzige Konfliktregel zwischen lokalem und Server-Fortschritt; true = Server gewinnt.
 * - Lokal alles übertragen (`dirty=false`): Der Server kennt den Stand schon, sein Stand gilt.
 * - Lokal offen (`dirty=true`): Der neuere Zeitstempel gewinnt, bei Gleichstand der lokale.
 *
 * @param serverOffsetMs Serverzeit minus Uhrzeit der Uhr, siehe [ServerClock]
 */
fun serverWins(local: LocalProgress?, server: MediaProgress?, serverOffsetMs: Long): Boolean = when {
    server == null -> false
    local == null || !local.dirty -> true
    else -> server.lastUpdate > local.lastUpdate + serverOffsetMs
}

/** Versatz zwischen Server- und Uhrzeit, gemessen am `Date`-Header der Antworten. */
class ServerClock {
    /** Serverzeit minus lokale Zeit in ms; 0, solange keine Antwort vorliegt. */
    @Volatile
    var offsetMs = 0L
        private set

    @Volatile
    private var known = false

    fun update(serverDateMs: Long, sentAt: Long, receivedAt: Long) {
        // Bei langsamen Antworten ist unklar, wann der Server den Header gesetzt hat
        if (known && receivedAt - sentAt > MAX_ROUNDTRIP_MS) return
        // Der Header ist auf ganze Sekunden abgeschnitten, im Mittel fehlen 500 ms
        offsetMs = serverDateMs + 500 - (sentAt + receivedAt) / 2
        known = true
    }

    private companion object {
        const val MAX_ROUNDTRIP_MS = 5_000L
    }
}

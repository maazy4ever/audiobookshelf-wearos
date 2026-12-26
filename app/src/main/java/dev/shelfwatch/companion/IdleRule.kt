package dev.shelfwatch.companion

/** Wann sich die PC-Verbindung selbst ausschaltet: 30 min ohne Anfrage, Übertragung und Download. */
object IdleRule {
    const val TIMEOUT_MS = 30 * 60_000L

    fun shouldTurnOff(now: Long, lastActivity: Long, uploads: Int, downloading: Boolean): Boolean =
        now - lastActivity > TIMEOUT_MS && uploads == 0 && !downloading
}

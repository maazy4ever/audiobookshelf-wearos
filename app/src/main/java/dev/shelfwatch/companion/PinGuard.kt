package dev.shelfwatch.companion

import android.os.SystemClock
import java.security.MessageDigest

/**
 * Prüft den Code der PC-Verbindung. Nach [MAX_FAILURES] Fehlversuchen ist die Adresse
 * [LOCK_MS] gesperrt, auch für den richtigen Code. Prüfen und Zählen sind ein einziger Schritt,
 * damit parallele Anfragen keine zusätzlichen Versuche bekommen.
 */
class PinGuard(private val elapsed: () -> Long = SystemClock::elapsedRealtime) {
    enum class Result { OK, WRONG, LOCKED }

    private class Entry(val failures: Int, val locked: Boolean, val until: Long)

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun check(ip: String, given: String?, expected: String): Result {
        val now = elapsed()
        entries.values.removeAll { it.until <= now }
        val entry = entries[ip]
        // Volle Liste nur bei einem Angriff mit vielen Adressen: dann keine neuen mehr zulassen
        if (entry?.locked == true || entry == null && entries.size >= MAX_ENTRIES) return Result.LOCKED
        if (given != null && MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())) {
            entries.remove(ip)
            return Result.OK
        }
        val failures = (entry?.failures ?: 0) + 1
        val locked = failures >= MAX_FAILURES
        entries[ip] = Entry(failures, locked, now + if (locked) LOCK_MS else FORGET_MS)
        return Result.WRONG
    }

    internal val size: Int @Synchronized get() = entries.size

    companion object {
        const val MAX_FAILURES = 5
        const val LOCK_MS = 60_000L
        /** Einzelne Fehlversuche verfallen nach dieser Zeit. */
        const val FORGET_MS = 10 * 60_000L
        const val MAX_ENTRIES = 64
    }
}

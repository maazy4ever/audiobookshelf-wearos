package dev.shelfwatch.data

import android.content.Context
import dev.shelfwatch.playback.LocalAudio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class LocalProgress(
    val currentTime: Double,
    val duration: Double,
    val isFinished: Boolean = false,
    /** ms-Zeitstempel; dient auch als Versionsmarke */
    val lastUpdate: Long,
    /** true = noch nicht zum Server übertragen */
    val dirty: Boolean,
    /** Gehörte Zeit in Sekunden, die der Server noch nicht kennt */
    val unsentListened: Double = 0.0,
)

/**
 * Lokaler Hörfortschritt inkl. Offline-Warteschlange, getrennt nach Konto.
 *
 * Schlüssel in der Datei `progress`:
 * - `@<Konto>/<itemId>` für Bücher vom Server, Konto siehe [Prefs.accountKey]
 * - `local:<Datei>` für eigene Dateien, ohne Konto
 * - `<itemId>` ohne Zusatz: Bestand aus Version 1.x, wird beim Start dem angemeldeten Konto zugeordnet
 */
class ProgressStore(
    context: Context,
    private val json: Json,
    private val prefs: Prefs,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val sp = context.getSharedPreferences("progress", Context.MODE_PRIVATE)
    private val cache = HashMap<String, LocalProgress>()

    /** Vorläufige Kontoschlüssel, deren Einträge inzwischen unter der Konto-ID liegen. */
    private val aliases = HashMap<String, String>()

    /** Konto, dessen Fortschritt sichtbar ist und übertragen wird. */
    @Volatile
    var account: String = prefs.accountKey
        private set

    private val _entries = MutableStateFlow<Map<String, LocalProgress>>(emptyMap())
    /** Fortschritt des aktuellen Kontos und der eigenen Dateien, Schlüssel = itemId. */
    val entries = _entries.asStateFlow()

    private val _pending = MutableStateFlow(0)
    /** Anzahl der noch nicht übertragenen Stände des aktuellen Kontos. */
    val pending = _pending.asStateFlow()

    init {
        sp.all.forEach { (k, v) ->
            (v as? String)?.let { s -> runCatching { cache[k] = json.decodeFromString<LocalProgress>(s) } }
        }
        useCurrentAccount()
    }

    // --- Konten ---------------------------------------------------------------

    /**
     * Wechselt zum Konto aus [Prefs]. Einträge ohne Konto (Version 1.x) und solche unter dem
     * vorläufigen Namensschlüssel werden übernommen. Beliebig oft wiederholbar; das Verschieben
     * ist ein einziger atomarer Schreibvorgang, ein Abbruch hinterlässt also alt oder neu.
     */
    @Synchronized
    fun useCurrentAccount() {
        account = prefs.accountKey
        val nameKey = prefs.nameKey
        if (nameKey != account) aliases[nameKey] = account

        val moves = cache.keys.filter { key ->
            val owner = ownerOf(key)
            owner == null && !LocalAudio.isLocalId(key) || owner == nameKey && owner != account
        }
        if (moves.isNotEmpty()) {
            val edit = sp.edit()
            for (old in moves) {
                val moved = cache.remove(old) ?: continue
                val target = storageKey(account, itemIdOf(old))
                val merged = preferred(moved, cache[target])
                cache[target] = merged
                edit.putString(target, json.encodeToString(merged)).remove(old)
            }
            edit.commit()
        }
        publish()
    }

    /** Offene Stände behalten Vorrang; über sie entscheidet beim Übertragen die Konfliktregel. */
    private fun preferred(a: LocalProgress, b: LocalProgress?): LocalProgress {
        if (b == null) return a
        val winner = if (a.dirty != b.dirty) (if (a.dirty) a else b) else if (a.lastUpdate >= b.lastUpdate) a else b
        return winner.copy(unsentListened = a.unsentListened + b.unsentListened)
    }

    /** Löst einen vorläufigen Kontoschlüssel zur inzwischen bekannten Konto-ID auf. */
    @Synchronized
    fun resolve(account: String): String = aliases[account] ?: account

    private fun storageKey(account: String, itemId: String) =
        if (LocalAudio.isLocalId(itemId)) itemId else "@${resolve(account)}/$itemId"

    // itemIds enthalten nie „/“, Benutzernamen möglicherweise schon
    private fun ownerOf(key: String) = if (key.startsWith("@")) key.substring(1).substringBeforeLast('/') else null
    private fun itemIdOf(key: String) = if (key.startsWith("@")) key.substringAfterLast('/') else key

    // --- Lesen ----------------------------------------------------------------

    @Synchronized
    fun get(itemId: String, account: String = this.account): LocalProgress? = cache[storageKey(account, itemId)]

    /** Offene Stände des aktuellen Kontos. */
    fun dirtyItems(): Map<String, LocalProgress> = entries.value.filterValues { it.dirty }

    // --- Schreiben ------------------------------------------------------------

    /**
     * Speichert einen Stand sofort und liefert die Versionsmarke. Bücher vom Server gelten danach
     * als offen, eigene Dateien nicht. [listenedSec] kommt zur noch nicht gemeldeten Hörzeit dazu.
     */
    @Synchronized
    fun put(
        itemId: String,
        currentTime: Double,
        duration: Double,
        isFinished: Boolean,
        listenedSec: Double = 0.0,
        account: String = this.account,
    ): Long {
        val key = storageKey(account, itemId)
        val old = cache[key]
        val local = LocalAudio.isLocalId(itemId)
        // Marke muss sich ändern, auch bei zwei Ständen in derselben Millisekunde. Wurde die Uhr
        // deutlich zurückgestellt, gilt die neue Zeit.
        val time = now()
        val stamp = if (old != null && old.lastUpdate - time in 0 until 1_000) old.lastUpdate + 1 else time
        val unsent = if (local) 0.0 else (old?.unsentListened ?: 0.0) + listenedSec.coerceAtLeast(0.0)
        save(key, LocalProgress(currentTime, duration, isFinished, stamp, dirty = !local, unsentListened = unsent))
        return stamp
    }

    /** Der Stand mit dieser Marke ist auf dem Server angekommen. */
    @Synchronized
    fun markClean(itemId: String, stamp: Long, account: String = this.account) {
        val key = storageKey(account, itemId)
        val p = cache[key] ?: return
        if (p.dirty && p.lastUpdate == stamp) save(key, p.copy(dirty = false))
    }

    /** Zieht gemeldete Hörzeit ab; inzwischen neu gehörte Zeit bleibt stehen. */
    @Synchronized
    fun consumeListened(itemId: String, listenedSec: Double, account: String = this.account) {
        val key = storageKey(account, itemId)
        val p = cache[key] ?: return
        save(key, p.copy(unsentListened = (p.unsentListened - listenedSec).coerceAtLeast(0.0)))
    }

    /**
     * Übernimmt den Server-Stand, falls sich der lokale seit [expected] nicht geändert hat.
     * Sonst käme ein vor der Änderung abgefragter, veralteter Stand zurück.
     */
    @Synchronized
    fun adoptServer(server: MediaProgress, expected: LocalProgress?, account: String = this.account): Boolean {
        val key = storageKey(account, server.libraryItemId)
        val current = cache[key]
        if (current?.lastUpdate != expected?.lastUpdate || current?.dirty != expected?.dirty) return false
        val adopted = LocalProgress(
            server.currentTime, server.duration, server.isFinished, server.lastUpdate,
            dirty = false, unsentListened = current?.unsentListened ?: 0.0,
        )
        if (adopted != current) save(key, adopted)
        return true
    }

    /** Wartet, bis alle Änderungen auf dem Speicher liegen. Nicht im Haupt-Thread aufrufen. */
    fun flush() {
        sp.edit().commit()
    }

    private fun save(key: String, p: LocalProgress) {
        cache[key] = p
        sp.edit().putString(key, json.encodeToString(p)).apply()
        publish()
    }

    private fun publish() {
        val visible = HashMap<String, LocalProgress>()
        for ((key, p) in cache) {
            val owner = ownerOf(key)
            if (owner == account || owner == null && LocalAudio.isLocalId(key)) visible[itemIdOf(key)] = p
        }
        _entries.value = visible
        _pending.value = visible.values.count { it.dirty }
    }
}

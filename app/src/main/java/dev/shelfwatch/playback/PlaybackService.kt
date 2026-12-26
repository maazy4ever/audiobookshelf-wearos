package dev.shelfwatch.playback

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.app.ServiceCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.str
import dev.shelfwatch.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Wiedergabe als Foreground-Service (Typ mediaPlayback). Hier liegen nur Lebenszyklus,
 * MediaSession und Benachrichtigung; die Steuerung übernimmt der [PlaybackController].
 *
 * - Wakelock + WLAN-Lock während der Wiedergabe und großer Puffer: [PlayerFactory]
 * - automatische Wiederholung und Synchronisierung: [PlaybackController]
 * - läuft weiter, wenn die App geschlossen/weggewischt wird
 *
 * [MediaLibraryService] statt MediaSessionService, weil nur darüber die Systemsteuerung nach dem
 * zuletzt gehörten Buch fragt, wenn der Dienst nicht läuft. Durchsuchen lässt sich nichts.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    companion object {
        const val CMD_PLAY_ITEM = "dev.shelfwatch.PLAY_ITEM"
        const val CMD_STOP = "dev.shelfwatch.STOP"
        const val CMD_SET_SLEEP_TIMER = "dev.shelfwatch.SET_SLEEP_TIMER"
        const val CMD_CANCEL_SLEEP_TIMER = "dev.shelfwatch.CANCEL_SLEEP_TIMER"
        const val ARG_ITEM_ID = "itemId"
        const val ARG_SLEEP_MODE = "sleepMode"
        private val COMMANDS = listOf(CMD_PLAY_ITEM, CMD_STOP, CMD_SET_SLEEP_TIMER, CMD_CANCEL_SLEEP_TIMER)
        private const val BUTTON_START_TIMEOUT_MS = 5_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var bookPlayer: BookPlayer
    private lateinit var controller: PlaybackController
    private lateinit var notifications: WearMediaNotificationProvider
    private var session: MediaLibrarySession? = null
    private var buttonStartJob: Job? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.K_PAUSE_ON_DISCONNECT -> player.setHandleAudioBecomingNoisy(Graph.prefs.pauseOnDisconnect)
            Prefs.K_SKIP_BACK, Prefs.K_SKIP_FORWARD -> {
                bookPlayer.refresh()
                updateButtons(Graph.playback.nowPlaying.value)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val factory = PlayerFactory(this, Graph.http, Graph.prefs)
        player = factory.create()
        controller = PlaybackController(
            context = this,
            player = player,
            setBook = { item, startMs -> factory.setBook(player, item, startMs) },
            source = PlayableResolver(this, Graph.api, Graph.downloads),
            syncer = Graph.syncer,
            progress = Graph.progress,
            prefs = Graph.prefs,
            state = Graph.playback,
            isOnline = ::isOnline,
            wakeLocks = ::acquireWakeLock,
            scope = scope,
            hangover = Graph.appScope,
            elapsed = SystemClock::elapsedRealtime,
        )
        controller.start(Graph.downloads.items, LocalAudio.removals)
        bookPlayer = BookPlayer(player, Graph.prefs, controller)

        val sessionActivity = PendingIntent.getActivity(
            this, 0, MainActivity.playerIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, bookPlayer, sessionCallback)
            .setSessionActivity(sessionActivity)
            .setBitmapLoader(factory.bitmapLoader())
            .build()
        notifications = WearMediaNotificationProvider(this)
        setMediaNotificationProvider(notifications)

        scope.launch { Graph.playback.nowPlaying.collect { updateButtons(it) } }
        Graph.prefs.register(prefListener)
        Graph.stopPlayback = controller::stop
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Von der Kopfhörertaste gestartet: Das System verlangt innerhalb weniger Sekunden den
        // Vordergrund, das Laden eines Streams kann länger dauern.
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON && player.mediaItemCount == 0) showLoadingNotification()
        return super.onStartCommand(intent, flags, startId)
    }

    private fun showLoadingNotification() {
        ServiceCompat.startForeground(
            this, notifications.notificationId, notifications.loadingNotification(),
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        buttonStartJob?.cancel()
        buttonStartJob = scope.launch {
            // Media3 stellt den Tastendruck verzögert zu
            withTimeoutOrNull(BUTTON_START_TIMEOUT_MS) { Graph.playback.loading.first { it != null } }
            Graph.playback.loading.first { it == null }
            if (player.mediaItemCount == 0) {
                ServiceCompat.stopForeground(this@PlaybackService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    /** App weggewischt: Wiedergabe läuft weiter, solange etwas abgespielt oder geladen wird. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (Graph.playback.loading.value != null) return
        if (!player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        Graph.stopPlayback = null
        Graph.prefs.unregister(prefListener)
        controller.release()
        session?.release()
        session = null
        bookPlayer.release()
        scope.cancel()
        super.onDestroy()
    }

    // --- Session --------------------------------------------------------------

    private val sessionCallback = object : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            // Eigene Befehle nur für die App selbst
            if (controller.packageName == packageName) {
                COMMANDS.forEach { commands.add(SessionCommand(it, Bundle.EMPTY)) }
            }
            return MediaSession.ConnectionResult.accept(
                commands.build(),
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val playback = this@PlaybackService.controller
            when (customCommand.customAction) {
                CMD_PLAY_ITEM -> args.getString(ARG_ITEM_ID)?.let { playback.playItem(it) }
                CMD_STOP -> playback.stop()
                CMD_SET_SLEEP_TIMER -> SleepMode.entries.find { it.name == args.getString(ARG_SLEEP_MODE) }
                    ?.let { playback.setSleepTimer(it) }
                CMD_CANCEL_SLEEP_TIMER -> playback.cancelSleepTimer()
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        /**
         * Angaben für die Systemsteuerung, während nichts geladen ist. Das Abspielen selbst läuft
         * nicht hierüber, sondern über [PlaybackController.play]; Begründung dort.
         */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val last = Graph.playback.lastPlayed.value
                ?: return Futures.immediateFailedFuture(UnsupportedOperationException("nothing played yet"))
            val item = PlayerFactory.mediaItem(last.itemId, last.title, last.author, last.coverUri)
            val positionMs = Graph.progress.get(last.itemId)?.let { (it.currentTime * 1000).toLong() } ?: C.TIME_UNSET
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(listOf(item), 0, positionMs))
        }
    }

    /** Hörbuch: Sprungtasten. Eigene Dateien: die üblichen Tasten für vorige/nächste Datei. */
    private fun updateButtons(item: PlayableItem?) {
        val buttons = if (item == null || LocalAudio.isLocalId(item.itemId)) emptyList() else listOf(
            CommandButton.Builder(skipBackIcon(Graph.prefs.skipBackSec))
                .setPlayerCommand(Player.COMMAND_SEEK_BACK)
                .setDisplayName(str(R.string.rewind))
                .setSlots(CommandButton.SLOT_BACK)
                .build(),
            CommandButton.Builder(skipForwardIcon(Graph.prefs.skipForwardSec))
                .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                .setDisplayName(str(R.string.fast_forward))
                .setSlots(CommandButton.SLOT_FORWARD)
                .build(),
        )
        session?.setMediaButtonPreferences(buttons)
    }

    private fun skipBackIcon(sec: Int) = when (sec) {
        5 -> CommandButton.ICON_SKIP_BACK_5
        10 -> CommandButton.ICON_SKIP_BACK_10
        15 -> CommandButton.ICON_SKIP_BACK_15
        30 -> CommandButton.ICON_SKIP_BACK_30
        else -> CommandButton.ICON_SKIP_BACK
    }

    private fun skipForwardIcon(sec: Int) = when (sec) {
        5 -> CommandButton.ICON_SKIP_FORWARD_5
        10 -> CommandButton.ICON_SKIP_FORWARD_10
        15 -> CommandButton.ICON_SKIP_FORWARD_15
        30 -> CommandButton.ICON_SKIP_FORWARD_30
        else -> CommandButton.ICON_SKIP_FORWARD
    }

    // --- System ---------------------------------------------------------------

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun acquireWakeLock(timeoutMs: Long): AutoCloseable {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ShelfWatch:playback")
            .apply { setReferenceCounted(false) }
        lock.acquire(timeoutMs)
        return AutoCloseable { if (lock.isHeld) lock.release() }
    }
}

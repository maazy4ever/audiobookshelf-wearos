package dev.shelfwatch.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.wear.ambient.AmbientLifecycleObserver
import dev.shelfwatch.Graph
import dev.shelfwatch.ui.player.AmbientInfo
import dev.shelfwatch.ui.player.PlayerViewModel

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"

        /** Öffnet den Player und spielt das zuletzt gehörte Buch ab (für Kachel und Komplikation). */
        const val EXTRA_PLAY_LAST = "play_last"

        fun playerIntent(ctx: Context): Intent =
            Intent(ctx, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_PLAYER, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    private val session: SessionViewModel by viewModels {
        viewModelFactory { initializer { SessionViewModel.create() } }
    }
    private val player: PlayerViewModel by viewModels {
        viewModelFactory { initializer { PlayerViewModel.create() } }
    }

    /**
     * Always-on: Die App bleibt beim Senken des Handgelenks im Vordergrund (gedimmte Ansicht),
     * statt zum Zifferblatt zurückzukehren. Die Wiedergabe selbst läuft ohnehin im Service weiter.
     */
    private val ambientObserver by lazy {
        AmbientLifecycleObserver(this, object : AmbientLifecycleObserver.AmbientLifecycleCallback {
            override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                player.setAmbient(
                    AmbientInfo(
                        burnInProtection = ambientDetails.burnInProtectionRequired,
                        lowBit = ambientDetails.deviceHasLowBitAmbient,
                        minute = 0,
                        time = System.currentTimeMillis(),
                    )
                )
            }

            override fun onUpdateAmbient() {
                val info = player.ambient.value ?: return
                player.setAmbient(info.copy(minute = info.minute + 1, time = System.currentTimeMillis()))
            }

            override fun onExitAmbient() = player.setAmbient(null)
        })
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player.setAmbient(null)
        if (Graph.prefs.alwaysOn) lifecycle.addObserver(ambientObserver)
        // Nach einem Neuaufbau oder aus der Liste der letzten Apps kommt die alte Absicht noch einmal
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) handleIntent(intent)
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            ShelfWatchUi(session, player, onAlwaysOnChanged = ::recreate)
        }
    }

    override fun onResume() {
        super.onResume()
        // Unterbrochene Downloads (Prozess-Kill, Neustart, Zeitlimit) automatisch fortsetzen
        Graph.downloadEngine.resumePending()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (!Graph.loggedIn.value) return
        player.onLaunch(
            openPlayer = intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false),
            playLast = intent.getBooleanExtra(EXTRA_PLAY_LAST, false),
        )
    }
}

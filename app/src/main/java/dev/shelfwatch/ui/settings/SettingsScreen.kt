package dev.shelfwatch.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import dev.shelfwatch.R
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.ButtonStyle
import dev.shelfwatch.ui.common.ConfirmDialog
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.ListSwitch
import dev.shelfwatch.ui.common.SyncLine

@Composable
fun SettingsScreen(vm: SettingsViewModel, onAlwaysOnChanged: () -> Unit, onLogout: () -> Unit) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    var confirmLogout by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        vm.onResume()
        onPauseOrDispose { }
    }

    ListScreen {
        item("title") { Header(stringResource(R.string.settings)) }
        item("bluetooth") {
            ListButton(
                label = stringResource(R.string.pair_headphones),
                icon = R.drawable.ic_bluetooth,
                onClick = { openBluetooth(context) },
            )
        }
        item("battery") {
            ListButton(
                label = stringResource(R.string.battery_optimization),
                secondary = stringResource(if (state.batteryExempt) R.string.battery_disabled else R.string.battery_enabled),
                onClick = { requestBatteryExemption(context) },
            )
        }
        item("always-on") {
            ListSwitch(
                label = stringResource(R.string.always_on),
                secondary = stringResource(R.string.always_on_sub),
                checked = state.alwaysOn,
                onCheckedChange = {
                    vm.setAlwaysOn(it)
                    onAlwaysOnChanged()
                },
            )
        }
        item("disconnect") {
            ListSwitch(
                label = stringResource(R.string.pause_on_disconnect),
                checked = state.pauseOnDisconnect,
                onCheckedChange = vm::setPauseOnDisconnect,
            )
        }
        item("wifi") {
            ListSwitch(
                label = stringResource(R.string.wifi_downloads),
                secondary = stringResource(R.string.wifi_downloads_sub),
                checked = state.preferWifi,
                onCheckedChange = vm::setPreferWifi,
            )
        }
        item("skip-back") {
            ListButton(stringResource(R.string.skip_back, state.skipBackSec), onClick = vm::nextSkipBack)
        }
        item("skip-forward") {
            ListButton(stringResource(R.string.skip_forward, state.skipForwardSec), onClick = vm::nextSkipForward)
        }

        item("h-sync") { Header(stringResource(R.string.sync)) }
        item("sync") {
            ListButton(
                label = stringResource(R.string.sync_now),
                secondary = when (val result = state.manualSync) {
                    ManualSync.Idle -> null
                    ManualSync.Running -> stringResource(R.string.connecting)
                    ManualSync.Done -> stringResource(R.string.all_synced)
                    is ManualSync.Failed -> stringResource(R.string.sync_failed, result.message)
                },
                icon = R.drawable.ic_refresh,
                enabled = state.manualSync != ManualSync.Running,
                onClick = vm::syncNow,
            )
        }
        item("sync-status") { SyncLine(sync, pending) }

        item("h-account") { Header(stringResource(R.string.account)) }
        item("account") { BodyText(vm.account, style = MaterialTheme.typography.bodyExtraSmall) }
        item("logout") {
            ListButton(
                label = stringResource(R.string.logout),
                secondary = stringResource(R.string.downloads_kept),
                style = ButtonStyle.Danger,
                onClick = { confirmLogout = true },
            )
        }
    }

    ConfirmDialog(
        visible = confirmLogout,
        title = stringResource(R.string.confirm_logout),
        text = stringResource(R.string.downloads_kept),
        onConfirm = {
            confirmLogout = false
            onLogout()
        },
        onDismiss = { confirmLogout = false },
    )
}

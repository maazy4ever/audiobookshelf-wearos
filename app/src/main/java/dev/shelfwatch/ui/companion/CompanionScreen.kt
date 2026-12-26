package dev.shelfwatch.ui.companion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import dev.shelfwatch.R
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.ErrorText
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.ListSwitch
import dev.shelfwatch.ui.common.formatAgo
import dev.shelfwatch.ui.common.rememberNow

@Composable
fun CompanionScreen(vm: CompanionViewModel) {
    val info by vm.info.collectAsStateWithLifecycle()
    val pin by vm.pin.collectAsStateWithLifecycle()
    val active = info.running || info.starting

    ListScreen {
        item("title") { Header(stringResource(R.string.pc_connection)) }
        item("switch") {
            ListSwitch(
                label = stringResource(if (active) R.string.companion_on else R.string.companion_off),
                secondary = stringResource(if (info.starting) R.string.companion_connecting else R.string.companion_sub),
                checked = active,
                onCheckedChange = vm::setActive,
            )
        }
        info.error?.let { item("error") { ErrorText(it) } }
        if (info.running) {
            item("address") {
                BodyText(
                    info.address ?: stringResource(R.string.companion_no_wifi),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        item("code") {
            BodyText(
                stringResource(R.string.companion_code, pin),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleLarge,
            )
        }
        info.lastClient?.let { client ->
            item("client") {
                val now = maxOf(rememberNow(), info.lastClientAt)
                BodyText(
                    stringResource(
                        R.string.companion_last_pc, client,
                        formatAgo(LocalResources.current, info.lastClientAt, now),
                    )
                )
            }
        }
        item("new-code") {
            ListButton(
                label = stringResource(R.string.new_code),
                secondary = stringResource(R.string.new_code_sub),
                onClick = vm::newPin,
            )
        }
        item("hint") {
            BodyText(stringResource(R.string.companion_idle_hint), style = MaterialTheme.typography.bodyExtraSmall)
        }
    }
}

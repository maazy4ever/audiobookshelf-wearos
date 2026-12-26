package dev.shelfwatch.ui.login

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.shelfwatch.R
import dev.shelfwatch.ui.common.ButtonStyle
import dev.shelfwatch.ui.common.ErrorText
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.InputField
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen

@Composable
fun LoginScreen(vm: LoginViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val (savedServer, savedUser) = remember(vm) { vm.suggestion() }
    val server = rememberTextFieldState(savedServer)
    val user = rememberTextFieldState(savedUser)
    // Bewusst nicht im gespeicherten Zustand der Activity
    val password = remember { TextFieldState() }

    ListScreen {
        item("title") { Header(stringResource(R.string.login_title)) }
        item("server") { InputField(stringResource(R.string.server_url), server, KeyboardType.Uri) }
        item("user") { InputField(stringResource(R.string.username), user, KeyboardType.Text) }
        item("password") { InputField(stringResource(R.string.password), password, KeyboardType.Password, password = true) }
        item("sign-in") {
            ListButton(
                label = stringResource(if (state.busy) R.string.connecting else R.string.sign_in),
                style = ButtonStyle.Primary,
                enabled = !state.busy && server.text.isNotBlank() && user.text.isNotBlank(),
                onClick = { vm.login(server.text.toString(), user.text.toString(), password.text.toString()) },
            )
        }
        state.error?.let { item("error") { ErrorText(it) } }
    }
}

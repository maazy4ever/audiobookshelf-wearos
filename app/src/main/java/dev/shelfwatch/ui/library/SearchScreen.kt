package dev.shelfwatch.ui.library

import android.app.Activity
import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.input.RemoteInputIntentHelper
import androidx.wear.input.wearableExtender
import dev.shelfwatch.R
import dev.shelfwatch.ui.Routes
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.BookButton
import dev.shelfwatch.ui.common.ErrorText
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.Spinner

private const val KEY_QUERY = "query"

/** Öffnet sofort die Texteingabe des Systems (Sprache oder Tastatur) und zeigt danach die Treffer. */
@Composable
fun SearchScreen(vm: SearchViewModel, open: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val label = stringResource(R.string.search_hint)
    var asked by rememberSaveable { mutableStateOf(false) }
    var noInput by remember { mutableStateOf(false) }
    val input = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = result.data?.takeIf { result.resultCode == Activity.RESULT_OK }
            ?.let { RemoteInput.getResultsFromIntent(it) }?.getCharSequence(KEY_QUERY)
        // Abgebrochen: die bisherigen Treffer behalten
        if (!text.isNullOrBlank()) vm.search(text.toString())
    }
    fun ask() {
        try {
            input.launch(queryIntent(label))
            noInput = false
        } catch (e: ActivityNotFoundException) {
            noInput = true
        }
    }
    LaunchedEffect(Unit) {
        if (!asked) {
            asked = true
            ask()
        }
    }

    ListScreen {
        item("title") { Header(stringResource(R.string.search)) }
        item("query") {
            ListButton(
                label = state.query.ifEmpty { label },
                secondary = if (state.query.isEmpty()) null else stringResource(R.string.search_again),
                icon = R.drawable.ic_search,
                onClick = ::ask,
            )
        }
        if (noInput) item("no-input") { ErrorText(stringResource(R.string.search_no_input)) }
        if (state.searching) item("spinner") { Spinner() }
        state.problem?.let { item("problem") { ProblemButton(it, vm::retry) } }
        state.hits?.let { hits ->
            if (hits.isEmpty()) item("empty") { BodyText(stringResource(R.string.search_empty)) }
            items(hits, key = { "book-${it.id}" }) { row -> BookButton(row) { open(Routes.item(row.id, row.title)) } }
        }
    }
}

private fun queryIntent(label: String): Intent {
    val input = RemoteInput.Builder(KEY_QUERY)
        .setLabel(label)
        .wearableExtender {
            setEmojisAllowed(false)
            setInputActionType(EditorInfo.IME_ACTION_SEARCH)
        }
        .build()
    return RemoteInputIntentHelper.createActionRemoteInputIntent()
        .also { RemoteInputIntentHelper.putRemoteInputsExtra(it, listOf(input)) }
}

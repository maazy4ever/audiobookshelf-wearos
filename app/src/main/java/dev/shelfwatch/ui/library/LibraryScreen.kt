package dev.shelfwatch.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.items
import dev.shelfwatch.R
import dev.shelfwatch.ui.Routes
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.BookButton
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.common.Spinner

@Composable
fun LibraryScreen(vm: LibraryViewModel, libraryId: String, name: String, open: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm) { vm.loadMore() }
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.retryOnNetwork() }
    }

    ListScreen {
        item("title") { Header(name.ifBlank { stringResource(R.string.library) }) }
        item("search") {
            ListButton(
                label = stringResource(R.string.search),
                icon = R.drawable.ic_search,
                onClick = { open(Routes.search(libraryId)) },
            )
        }
        items(state.books, key = { "book-${it.id}" }) { row ->
            BookButton(row) { open(Routes.item(row.id, row.title)) }
        }
        when {
            state.problem != null -> item("problem") { ProblemButton(state.problem, vm::retry) }
            !state.complete -> item("more") {
                // Wird erst gezeichnet, wenn das Listenende in Sicht kommt
                LaunchedEffect(state.nextPage, state.loading) { if (!state.loading) vm.loadMore() }
                Spinner()
            }
            state.books.isEmpty() -> item("empty") { BodyText(stringResource(R.string.library_empty)) }
        }
    }
}

@Composable
internal fun TransformingLazyColumnItemScope.ProblemButton(problem: LoadProblem?, onRetry: () -> Unit) = ListButton(
    label = stringResource(R.string.retry),
    secondary = when (problem) {
        is LoadProblem.Offline -> stringResource(R.string.unreachable, problem.message)
        is LoadProblem.Server -> stringResource(R.string.server_error, problem.message)
        null -> null
    },
    icon = R.drawable.ic_refresh,
    onClick = onRetry,
)

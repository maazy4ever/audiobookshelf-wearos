package dev.shelfwatch.ui.common

import dev.shelfwatch.data.ApiException
import java.io.IOException

/** Warum etwas nicht geladen werden konnte. */
sealed interface LoadProblem {
    val message: String

    /** Keine Verbindung zum Server */
    data class Offline(override val message: String) : LoadProblem

    /** Der Server antwortet, aber nicht mit dem Gewünschten. */
    data class Server(override val message: String) : LoadProblem
}

fun loadProblem(e: Exception): LoadProblem {
    val message = e.message ?: e.javaClass.simpleName
    return if (e is IOException && e !is ApiException) LoadProblem.Offline(message) else LoadProblem.Server(message)
}

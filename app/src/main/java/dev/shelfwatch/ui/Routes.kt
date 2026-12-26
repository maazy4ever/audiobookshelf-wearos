package dev.shelfwatch.ui

import android.net.Uri

/** Ziele der Navigation. IDs und Namen werden für die Route kodiert. */
object Routes {
    const val HOME = "home"
    const val PLAYER = "player"
    const val PLAYER_CHAPTERS = "player/chapters"
    const val PLAYER_SLEEP = "player/sleep"
    const val PLAYER_OPTIONS = "player/options"
    const val DOWNLOADS = "downloads"
    const val SETTINGS = "settings"
    const val COMPANION = "companion"
    const val LOCAL = "local"

    const val ARG_ID = "id"
    const val ARG_NAME = "name"
    const val LIBRARY = "library/{$ARG_ID}?name={$ARG_NAME}"
    const val SEARCH = "search/{$ARG_ID}"
    const val ITEM = "item/{$ARG_ID}?name={$ARG_NAME}"

    fun library(id: String, name: String) = "library/${Uri.encode(id)}?name=${Uri.encode(name)}"
    fun search(libraryId: String) = "search/${Uri.encode(libraryId)}"

    /** [title] erscheint, solange die Beschreibung des Buchs fehlt, zum Beispiel ohne Netz. */
    fun item(id: String, title: String?) = "item/${Uri.encode(id)}?name=${Uri.encode(title.orEmpty())}"
}

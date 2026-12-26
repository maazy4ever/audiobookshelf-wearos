package dev.shelfwatch.playback

import android.content.Context
import android.net.Uri
import dev.shelfwatch.R
import dev.shelfwatch.data.AbsApi
import dev.shelfwatch.data.ApiException
import dev.shelfwatch.download.DownloadStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Findet zu einer itemId die abzuspielenden Dateien (in Tests ersetzbar). */
interface BookSource {
    /** Eigene Datei, Download oder Stream. Wirft [IOException] mit verständlicher Meldung. */
    suspend fun resolve(itemId: String): PlayableItem

    /** Wie [resolve], aber immer vom Server, auch wenn es einen Download gibt. */
    suspend fun stream(itemId: String): PlayableItem

    /** Nachbar einer eigenen Datei in der alphabetischen Liste, null am Anfang bzw. Ende. */
    suspend fun neighbour(localId: String, step: Int): String?
}

class PlayableResolver(
    private val context: Context,
    private val api: AbsApi,
    private val downloads: DownloadStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : BookSource {

    override suspend fun resolve(itemId: String): PlayableItem = withContext(io) {
        if (LocalAudio.isLocalId(itemId)) localFile(itemId)
        else downloads.get(itemId)?.let { downloads.toPlayable(it) } ?: stream(itemId)
    }

    override suspend fun neighbour(localId: String, step: Int): String? = withContext(io) {
        val names = LocalAudio.list(context).map { it.first }
        val index = names.indexOf(localId.removePrefix(LocalAudio.PREFIX))
        if (index < 0) null else names.getOrNull(index + step)?.let { LocalAudio.idFor(it) }
    }

    /** Eigene MP3/Opus-Datei: keine Server-Anbindung, Dauer aus den Datei-Metadaten. */
    private fun localFile(itemId: String): PlayableItem {
        val file = LocalAudio.fileFor(context, itemId.removePrefix(LocalAudio.PREFIX))?.takeIf { it.exists() }
            ?: throw IOException(context.getString(R.string.err_file_access))
        val durSec = LocalAudio.durationSec(file)
        return PlayableItem(
            itemId = itemId,
            title = file.nameWithoutExtension,
            author = "",
            duration = durSec,
            tracks = listOf(PlayTrack(Uri.fromFile(file).toString(), durSec)),
            chapters = emptyList(),
            coverUri = null,
            isLocal = true,
        )
    }

    override suspend fun stream(itemId: String): PlayableItem = withContext(io) {
        val li = try {
            api.item(itemId)
        } catch (e: ApiException) {
            throw if (e.code == 404) IOException(context.getString(R.string.err_book_gone)) else e
        } catch (e: IOException) {
            throw IOException(context.getString(R.string.err_offline_not_downloaded, e.message.orEmpty()))
        }
        val media = li.media ?: throw IOException(context.getString(R.string.err_no_media))
        val files = media.audioFiles.filter { !it.exclude }.sortedBy { it.index }
        if (files.isEmpty()) throw IOException(context.getString(R.string.err_no_audio))
        PlayableItem(
            itemId = itemId,
            title = media.metadata.title ?: context.getString(R.string.unknown),
            author = media.metadata.authorName.orEmpty(),
            duration = media.duration.takeIf { it > 0 } ?: files.sumOf { it.duration },
            tracks = files.map { PlayTrack(api.fileUrl(itemId, it.ino), it.duration) },
            chapters = media.chapters.map { Chapter(it.start, it.end, it.title) },
            coverUri = api.coverUrl(itemId, 400),
            isLocal = false,
        )
    }
}

package dev.shelfwatch.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.session.CacheBitmapLoader
import dev.shelfwatch.BuildConfig
import dev.shelfwatch.data.Prefs
import okhttp3.OkHttpClient

/** Baut den ExoPlayer und seine Quellen. */
@OptIn(UnstableApi::class)
class PlayerFactory(private val context: Context, http: OkHttpClient, private val prefs: Prefs) {
    private val dataSourceFactory = DefaultDataSource.Factory(
        context,
        OkHttpDataSource.Factory(http).setUserAgent("ShelfWatch/${BuildConfig.VERSION_NAME}"),
    )
    private val mediaSourceFactory: MediaSource.Factory = DefaultMediaSourceFactory(dataSourceFactory)
        .setLoadErrorHandlingPolicy(PlaybackErrors.LoadPolicy())

    fun create(): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            // min 60 s, max 10 min Puffer – überbrückt Aussetzer der Bluetooth-/WLAN-Verbindung
            .setBufferDurationsMs(60_000, 10 * 60_000, 2_500, 5_000)
            .setTargetBufferBytes(32 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(prefs.pauseOnDisconnect)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .apply { playbackParameters = PlaybackParameters(prefs.speed) }
    }

    fun bitmapLoader(): BitmapLoader = CacheBitmapLoader(
        DataSourceBitmapLoader.Builder(context).setDataSourceFactory(dataSourceFactory).build()
    )

    /** Alle Audiodateien als eine durchgehende Zeitleiste → Position = ABS-currentTime. */
    fun setBook(player: ExoPlayer, item: PlayableItem, startMs: Long) {
        val builder = ConcatenatingMediaSource2.Builder()
            .setMediaSourceFactory(mediaSourceFactory)
            .setMediaItem(mediaItem(item.itemId, item.title, item.author, item.coverUri))
        item.tracks.forEach { t ->
            builder.add(MediaItem.fromUri(t.uri), (t.duration * 1000).toLong().coerceAtLeast(1L))
        }
        player.setMediaSource(builder.build(), startMs)
    }

    companion object {
        /** Angaben für Benachrichtigung und Systemsteuerung, ohne abspielbare Quelle. */
        fun mediaItem(itemId: String, title: String, author: String, coverUri: String?): MediaItem {
            val metadata = MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(author)
                .setAlbumTitle(title)
                .setArtworkUri(coverUri?.let(Uri::parse))
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                .build()
            return MediaItem.Builder().setMediaId(itemId).setMediaMetadata(metadata).build()
        }
    }
}

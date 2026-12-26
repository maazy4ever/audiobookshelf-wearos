package dev.shelfwatch.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.FileNotFoundException

/** Einordnung der Player-Fehler: Was lohnt einen neuen Versuch, was nicht? */
@OptIn(UnstableApi::class)
object PlaybackErrors {
    const val MAX_RETRIES = 40
    private const val DECODER_RETRIES = 3

    /** Antworten, die sich durch Wiederholen nicht ändern: gesperrt, nicht (mehr) vorhanden. */
    private val FINAL_HTTP = setOf(403, 404, 410)

    fun httpCode(error: Throwable): Int? =
        causes(error).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode

    fun isFileMissing(error: PlaybackException) =
        error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
            causes(error).any { it is FileNotFoundException }

    fun isUnplayable(error: PlaybackException) = when (error.errorCode) {
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> true
        else -> false
    }

    /** Wie oft die Wiedergabe an derselben Stelle neu vorbereitet wird; 0 = endgültiger Fehler. */
    fun maxRetries(error: PlaybackException): Int = when {
        httpCode(error) in FINAL_HTTP || isFileMissing(error) || isUnplayable(error) -> 0
        // Ein Decoder kann vorübergehend belegt sein; ist die Datei defekt, hilft auch das nicht
        error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED -> DECODER_RETRIES
        else -> MAX_RETRIES
    }

    private fun causes(error: Throwable) = generateSequence(error) { it.cause }.take(10)

    /** Wiederholt schon beim Laden bis zu 10×, meldet endgültige Antworten des Servers aber sofort. */
    class LoadPolicy : DefaultLoadErrorHandlingPolicy(10) {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if (httpCode(info.exception) in FINAL_HTTP) C.TIME_UNSET else super.getRetryDelayMsFor(info)
    }
}

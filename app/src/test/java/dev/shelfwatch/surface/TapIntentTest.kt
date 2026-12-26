package dev.shelfwatch.surface

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.download.DownloadNotifications
import dev.shelfwatch.ui.MainActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class TapIntentTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun PendingIntent.hat(extra: String) = shadowOf(this).savedIntent.getBooleanExtra(extra, false)

    @Test
    fun `Komplikation und Benachrichtigungen ueberschreiben sich nicht gegenseitig`() {
        val abspielen = context.tapIntent(MainActivity.EXTRA_PLAY_LAST)
        val player = context.tapIntent(MainActivity.EXTRA_OPEN_PLAYER)
        val nurApp = context.tapIntent(null)
        val download = DownloadNotifications(context).ongoing(emptyMap()) { null }.contentIntent
        // Wie PlaybackService und CompanionService
        fun benachrichtigung(code: Int, intent: Intent) = PendingIntent.getActivity(
            context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        benachrichtigung(0, MainActivity.playerIntent(context))
        val pc = benachrichtigung(2, Intent(context, MainActivity::class.java))

        assertTrue(abspielen.hat(MainActivity.EXTRA_PLAY_LAST))
        assertTrue(player.hat(MainActivity.EXTRA_OPEN_PLAYER))
        assertFalse(nurApp.hat(MainActivity.EXTRA_OPEN_PLAYER))

        context.tapIntent(MainActivity.EXTRA_PLAY_LAST)
        context.tapIntent(MainActivity.EXTRA_OPEN_PLAYER)
        assertFalse(download.hat(MainActivity.EXTRA_PLAY_LAST))
        assertFalse(pc.hat(MainActivity.EXTRA_OPEN_PLAYER))
    }
}

package dev.shelfwatch.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import dev.shelfwatch.R
import dev.shelfwatch.ui.MainActivity

/** Benachrichtigungen der Downloads: laufender Fortschritt und „fertig“. */
class DownloadNotifications(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    private fun ensureChannel() = nm.createNotificationChannel(
        NotificationChannel(CHANNEL, str(R.string.downloads), NotificationManager.IMPORTANCE_LOW)
    )

    /** Zeigt den Stand des laufenden Downloads. */
    fun ongoing(states: Map<String, DlState>, titleOf: (String) -> String?): Notification {
        val (id, s) = states.entries.firstOrNull { it.value.status == DlState.Status.RUNNING }
            ?: return build(str(R.string.dl_preparing), null)
        val title = titleOf(id)
        return when {
            s.waitingForNetwork -> build(str(R.string.dl_waiting_connection), null)
            title == null -> build(str(R.string.dl_preparing), null)
            else -> build(title, (s.progress * 100).toInt())
        }
    }

    fun show(notification: Notification) = nm.notify(ONGOING_ID, notification)

    /** Wirkungslos, solange die Benachrichtigung zum Vordergrunddienst gehört. */
    fun hide() = nm.cancel(ONGOING_ID)

    fun finished(item: DownloadedItem) {
        ensureChannel()
        nm.notify(
            DONE_ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_book)
                .setContentTitle(str(R.string.dl_done))
                .setContentText(item.title)
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun build(text: String, progress: Int?): Notification {
        ensureChannel()
        val pi = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val label = if (progress != null) "$text · $progress %" else text
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle("Download")
            .setContentText(label)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(pi)
            .apply { if (progress != null) setProgress(100, progress, false) }
        // Wear OS: als laufende Aktivität kennzeichnen (Symbol auf dem Zifferblatt)
        OngoingActivity.Builder(context, ONGOING_ID, builder)
            .setStaticIcon(R.drawable.ic_download)
            .setTouchIntent(pi)
            .setStatus(Status.Builder().addTemplate("#t#").addPart("t", Status.TextPart(label)).build())
            .build()
            .apply(context)
        return builder.build()
    }

    private fun str(id: Int) = context.getString(id)

    companion object {
        private const val CHANNEL = "downloads"
        const val ONGOING_ID = 2001
        private const val DONE_ID = 2002
    }
}

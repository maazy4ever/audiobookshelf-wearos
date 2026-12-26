package dev.shelfwatch.ui.common

import android.content.res.Resources
import dev.shelfwatch.R
import java.text.NumberFormat
import java.util.Locale

fun formatClock(sec: Double): String {
    val s = sec.toLong().coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val ss = s % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, ss)
    else String.format(Locale.ROOT, "%d:%02d", m, ss)
}

fun formatDuration(sec: Double): String {
    val totalMin = (sec / 60).toLong()
    val h = totalMin / 60
    return if (h > 0) "$h h ${totalMin % 60} min" else "$totalMin min"
}

fun formatBytes(b: Long, locale: Locale = Locale.getDefault()): String = when {
    b >= 1L shl 30 -> String.format(locale, "%.1f GB", b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> String.format(locale, "%.0f MB", b / (1L shl 20).toDouble())
    else -> "${b / 1024} KB"
}

fun formatSpeed(speed: Float, locale: Locale = Locale.getDefault()): String =
    NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }.format(speed) + "×"

fun formatAgo(res: Resources, ms: Long, now: Long): String {
    if (ms <= 0) return res.getString(R.string.ago_never)
    val min = (now - ms) / 60_000
    return when {
        min < 1 -> res.getString(R.string.ago_now)
        min < 60 -> res.getString(R.string.ago_minutes, min.toInt())
        min < 24 * 60 -> res.getString(R.string.ago_hours, (min / 60).toInt())
        else -> (min / (24 * 60)).toInt().let { res.getQuantityString(R.plurals.ago_days, it, it) }
    }
}

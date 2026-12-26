package dev.shelfwatch.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
class PrefsTest {
    private val prefs = Prefs(ApplicationProvider.getApplicationContext<Context>())
    private var meldungen = 0

    private fun anmelden(): WeakReference<SharedPreferences.OnSharedPreferenceChangeListener> {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "speed") meldungen++ }
        prefs.register(listener)
        return WeakReference(listener)
    }

    @Test
    fun `Listener bleibt auch ohne fremde Referenz bis zum Abmelden`() {
        val listener = anmelden()
        repeat(5) { System.gc(); Thread.sleep(20) }
        prefs.speed = 1.5f
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, meldungen)

        prefs.unregister(listener.get()!!)
        prefs.speed = 1.25f
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, meldungen)
    }
}

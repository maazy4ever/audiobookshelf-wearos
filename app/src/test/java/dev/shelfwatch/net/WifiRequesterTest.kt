package dev.shelfwatch.net

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
class WifiRequesterTest {
    private val cm = ApplicationProvider.getApplicationContext<Context>().getSystemService(ConnectivityManager::class.java)
    private val alt = ShadowNetwork.newInstance(1)
    private val neu = ShadowNetwork.newInstance(2)

    @Test
    fun `folgt dem Netz und gibt es wieder frei`() = runBlocking {
        val wlan = WifiRequester(cm).open()!!
        assertNull(wlan.await(20))
        wlan.callback.onAvailable(alt)
        assertEquals(alt, wlan.await(20))
        wlan.callback.onAvailable(neu)
        wlan.callback.onLost(alt) // betrifft das aktuelle Netz nicht mehr
        assertEquals(neu, wlan.state.value.network)
        wlan.callback.onLost(neu)
        assertEquals(WifiState(), wlan.state.value)
        wlan.close()
        assertTrue(shadowOf(cm).networkCallbacks.isEmpty())
    }
}

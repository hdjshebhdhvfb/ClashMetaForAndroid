package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.os.Build
import androidx.core.app.NotificationCompat
import com.github.kr328.clash.core.model.ActiveProxy
import com.github.kr328.clash.core.util.downloadBytes
import com.github.kr328.clash.core.util.uploadBytes
import com.github.kr328.clash.service.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class FluidCloudTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun base() = NotificationCompat.Builder(context, StaticNotificationModule.CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_logo_service)
        .setContentTitle("Profile")
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .build()

    @Test
    fun limitsPromotionToSupportedDevices() {
        ShadowBuild.setManufacturer("OPPO")
        assertTrue(FluidCloud.isSupported)
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setBrand("google")
        assertFalse(FluidCloud.isSupported)
    }

    @Test
    fun liveUpdateKeepsForegroundAttributesAndUsesActiveNode() {
        val original = base()
        // Native traffic has raw upload bytes in the high word and 1.50 MiB/s in the low word.
        val now = (900L shl 32) or (2L shl 30) or 150L
        assertEquals(900L, now.uploadBytes())
        assertEquals(1572864L, now.downloadBytes())
        val live = FluidCloud.build(context, original, ActiveProxy("东京 01", 65), now)
        assertEquals(original.channelId, live.channelId)
        assertEquals("Profile", original.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("东京 01", live.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("↓1.5M/s", live.extras.getString("android.shortCriticalText"))
        assertTrue(live.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("65 ms"))
        assertEquals(context.getColor(R.color.live_fast), live.color)
        assertEquals(true, Notification::class.java.getMethod("hasPromotableCharacteristics").invoke(live))
        if (Build.VERSION.SDK_INT >= 37) {
            assertEquals("android.app.Notification\$MetricStyle", live.extras.getString(Notification.EXTRA_TEMPLATE))
        }
    }

    @Test
    fun chipFitsAtUnitBoundaries() {
        for (bytes in listOf(999L, 1000L, 1024L, 10240L, 1024L * 1000, 1L shl 30, 1L shl 40)) {
            assertTrue("Chip too wide at $bytes", LiveRate(bytes).compact.length <= 6)
        }
    }

    @Test
    fun noFakeDelayOrTrafficWhenUnknownOrHidden() {
        val live = FluidCloud.build(context, base(), ActiveProxy("A", 0), 200L shl 32)
        assertEquals("↑200B/s", live.extras.getString("android.shortCriticalText"))
        assertTrue(live.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("—"))
        val hidden = FluidCloud.build(context, base(), ActiveProxy("B", 310), null)
        assertEquals("310ms", hidden.extras.getString("android.shortCriticalText"))
        assertFalse(hidden.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("/s"))
        val idle = FluidCloud.build(context, base(), null, 0)
        assertEquals("Profile", idle.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("↓0B/s", idle.extras.getString("android.shortCriticalText"))
    }
}

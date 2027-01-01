package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.core.model.ActiveProxy
import com.github.kr328.clash.core.util.downloadBytes
import com.github.kr328.clash.core.util.uploadBytes
import com.github.kr328.clash.service.R
import com.github.kr328.clash.service.model.FluidCloudPanel
import com.github.kr328.clash.service.model.FluidCloudSpeed
import com.github.kr328.clash.service.TunService
import com.github.kr328.clash.service.store.ServiceStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class FluidCloudTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun base() = NotificationCompat.Builder(context, StaticNotificationModule.CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_logo_service)
        .setContentTitle("Profile")
        .setSubText("125 MiB")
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
        val graph = TrafficGraph()
        graph.push(now)
        val open = PendingIntent.getActivity(context, 0, Intent("test"), PendingIntent.FLAG_IMMUTABLE)
        val action = Notification.Action.Builder(null, "Nodes", open).build()
        val live = FluidCloud.build(context, original, ActiveProxy("东京 01", 65), now,
            graph = graph, proxyAction = action)
        assertEquals("125 MiB", live.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals(open, live.actions.single().actionIntent)
        assertNull(live.getLargeIcon())
        assertEquals(original.channelId, live.channelId)
        assertEquals("Profile", original.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("东京 01", live.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("↓1.5M↑900B", live.extras.getString("android.shortCriticalText"))
        assertTrue(live.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("65 ms"))
        assertEquals(context.getColor(R.color.live_fast), live.color)
        assertEquals(true, Notification::class.java.getMethod("hasPromotableCharacteristics").invoke(live))
        assertEquals(Notification.BigTextStyle::class.java.name, live.extras.getString(Notification.EXTRA_TEMPLATE))
        assertEquals(0, live.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        val rows = live.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().lines()
        assertEquals(3, rows.size)
        assertEquals(live.extras.getCharSequence(Notification.EXTRA_TEXT), rows[0])
        assertTrue(rows[1].startsWith("↓"))
        assertTrue(rows[2].startsWith("↑"))
    }

    @Test
    fun progressTracksLatencyAndChangesColorAtTheThresholds() {
        for ((delay, color) in listOf(
            1 to R.color.live_fast, 149 to R.color.live_fast,
            150 to R.color.live_moderate, 299 to R.color.live_moderate,
            300 to R.color.live_slow, 750 to R.color.live_slow
        )) {
            val live = FluidCloud.build(context, base(), ActiveProxy("Node", delay), 2048L)
            val extras = live.extras
            assertEquals("android.app.Notification\$ProgressStyle", extras.getString(Notification.EXTRA_TEMPLATE))
            assertTrue(extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("$delay ms"))
            assertEquals(500, extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            assertEquals(delay.coerceAtMost(500), extras.getInt(Notification.EXTRA_PROGRESS))
            assertFalse(extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
            assertEquals(context.getColor(color), live.color)
            val segment = extras.getParcelableArrayList("android.progressSegments", Bundle::class.java)!!.single()
            assertEquals(live.color, segment.getInt("colorInt"))
            assertEquals(true, Notification::class.java.getMethod("hasPromotableCharacteristics").invoke(live))
            assertNull(live.getLargeIcon())
        }
    }

    @Test
    fun unknownDelayIsEmptyAndDirectHasNoBar() {
        for (delay in listOf(0, -1, 65535)) {
            val live = FluidCloud.build(context, base(), ActiveProxy("Node", delay), null)
            assertEquals(0, live.extras.getInt(Notification.EXTRA_PROGRESS))
            assertEquals(context.getColor(R.color.live_connected), live.color)
            assertTrue(live.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("—"))
        }
        val direct = FluidCloud.build(context, base(), null, 0, direct = true)
        assertEquals(0, direct.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
    }

    @Test
    fun oneDirectionNeverShowsTheOtherOrAnIdleLatency() {
        val node = ActiveProxy("Node", 85)
        fun chip(now: Long?, speed: FluidCloudSpeed) =
            FluidCloud.build(context, base(), node, now, speed = speed).extras.getString("android.shortCriticalText")
        val now = (2048L shl 32) or 1024L
        assertEquals("↓1K↑2K", chip(now, FluidCloudSpeed.Both))
        assertEquals("↓1.0K/s", chip(now, FluidCloudSpeed.Download))
        assertEquals("↑2.0K/s", chip(now, FluidCloudSpeed.Upload))
        assertEquals("↓0B/s", chip(1024L shl 32, FluidCloudSpeed.Download))
        assertEquals("↑0B/s", chip(0, FluidCloudSpeed.Upload))
        assertEquals("85ms", chip(null, FluidCloudSpeed.Upload))
    }

    @Test
    fun vpnHasOneBottomActionAndKeepsNodesOnCardTap() {
        Global.init(context)
        val open = PendingIntent.getActivity(context, 0, Intent("nodes"), PendingIntent.FLAG_IMMUTABLE)
        val nodes = Notification.Action.Builder(null, "Nodes", open).build()
        val stop = requireNotNull(vpnStopAction(Robolectric.setupService(VpnService::class.java)))
        for (graph in listOf(null, TrafficGraph())) {
            val live = FluidCloud.build(context, base(), ActiveProxy("Node", 75), 100,
                graph = graph, proxyAction = nodes, stopAction = stop)
            assertEquals(open, live.contentIntent)
            assertEquals(stop.actionIntent, live.actions.single().actionIntent)
            assertTrue(live.actions.single().isAuthenticationRequired)
            assertEquals(true, Notification::class.java.getMethod("hasPromotableCharacteristics").invoke(live))
        }
        val direct = FluidCloud.build(context, base(), null, null, direct = true, proxyAction = nodes, stopAction = stop)
        assertEquals(stop.actionIntent, direct.actions.single().actionIntent)
        assertNotEquals(open, direct.contentIntent)
    }

    @Test
    fun serviceReadsSettingChangesWithoutRestart() {
        val service = Robolectric.buildService(TunService::class.java).get()
        val active = ServiceStore(service)
        val settings = ServiceStore(service)
        assertEquals(FluidCloudPanel.Latency, active.fluidCloudPanel)
        assertEquals(FluidCloudSpeed.Both, active.fluidCloudSpeed)
        settings.fluidCloudPanel = FluidCloudPanel.Traffic
        settings.fluidCloudSpeed = FluidCloudSpeed.Download
        assertEquals(FluidCloudPanel.Traffic, active.fluidCloudPanel)
        assertEquals(FluidCloudSpeed.Download, active.fluidCloudSpeed)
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
        assertEquals("↓0↑200B", live.extras.getString("android.shortCriticalText"))
        assertTrue(live.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("—"))
        val hidden = FluidCloud.build(context, base(), ActiveProxy("B", 310), null)
        assertEquals("310ms", hidden.extras.getString("android.shortCriticalText"))
        assertFalse(hidden.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("/s"))
        val idle = FluidCloud.build(context, base(), null, 0)
        assertEquals(context.getString(R.string.fluid_cloud_waiting), idle.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(context.getString(R.string.running), idle.extras.getString("android.shortCriticalText"))
        val direct = FluidCloud.build(context, base(), null, 0, direct = true)
        assertEquals(context.getString(R.string.fluid_cloud_direct), direct.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertTrue(direct.actions.isNullOrEmpty())
    }

    @Test
    fun idleChipShowsLastDelayAndNeverInheritsTheProfile() {
        val idle = FluidCloud.build(context, base(), ActiveProxy("🇸🇬 Singapore 02", 106), 0)
        assertEquals("🇸🇬 Singapore 02", idle.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("106ms", idle.extras.getString("android.shortCriticalText"))
        val switched = FluidCloud.build(context, base(), ActiveProxy("新节点", 65535), 0)
        assertEquals("新节点", switched.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(context.getString(R.string.running), switched.extras.getString("android.shortCriticalText"))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun graphStopsUpdatingWhenIdleAndClearsBetweenNodes() {
        val graph = TrafficGraph()
        assertFalse(graph.push(0))
        fun rows() = graph.details(context, "rates").toString().lines().drop(1)
        val idle = rows()
        assertTrue(idle.all { it.endsWith("⣀⣀") })
        assertTrue(graph.push(10))
        assertTrue(rows()[0].last().code and 8 != 0) // newest point is at the top right
        assertEquals(idle[1], rows()[1])
        repeat(12) { assertTrue(graph.push(0)) }
        assertEquals(idle, rows())
        assertFalse(graph.push(0))
        graph.push(77L shl 32)
        assertEquals(idle[0], rows()[0])
        assertNotEquals(idle[1], rows()[1])
        graph.clear()
        assertEquals(idle, rows())
    }
}

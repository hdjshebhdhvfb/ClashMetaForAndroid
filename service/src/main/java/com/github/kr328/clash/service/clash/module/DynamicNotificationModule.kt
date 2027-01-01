package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.constants.Components
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.ticker
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ActiveProxy
import com.github.kr328.clash.core.model.Traffic
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.service.R
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.model.FluidCloudPanel
import com.github.kr328.clash.service.model.FluidCloudSpeed
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import java.util.concurrent.TimeUnit

internal fun statusNotification(service: Service, store: ServiceStore): Module<Unit> {
    val showTraffic = store.dynamicNotification
    val live = FluidCloud.isSupported && store.fluidCloud
    return if (showTraffic || live) DynamicNotificationModule(service, store, showTraffic, live)
    else StaticNotificationModule(service)
}

internal class DynamicNotificationModule(
    service: Service,
    private val store: ServiceStore,
    private val showTraffic: Boolean,
    private var live: Boolean
) : Module<Unit>(service) {
    private data class Snapshot(
        val proxy: ActiveProxy?, val now: Traffic?, val total: Traffic?, val direct: Boolean,
        val panel: FluidCloudPanel, val speed: FluidCloudSpeed
    )

    private val graph = TrafficGraph()
    private val stopAction by lazy { vpnStopAction(service) }
    private val proxyAction by lazy {
        val intent = Intent().setComponent(Components.PROXY_ACTIVITY)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(
            service, R.id.nf_clash_status, intent, pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
        Notification.Action.Builder(null, service.getText(R.string.fluid_cloud_nodes), open).build()
    }

    private var previous: Snapshot? = null
    private val builder = NotificationCompat.Builder(service, StaticNotificationModule.CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_logo_service)
        .setOngoing(true)
        .setColor(service.getColorCompat(R.color.color_clash))
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setContentTitle("Not Selected")
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(
            PendingIntent.getActivity(
                service,
                R.id.nf_clash_status,
                Intent().setComponent(Components.MAIN_ACTIVITY)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
            )
        )

    private val notificationManager = NotificationManagerCompat.from(service)

    private fun update() {
        val now = if (showTraffic) Clash.queryTrafficNow() else null
        val total = if (showTraffic) Clash.queryTrafficTotal() else null

        if (now != null && total != null) {
            builder.setContentText(
                service.getString(
                    R.string.clash_notification_content,
                    "${now.trafficUpload()}/s", "${now.trafficDownload()}/s"
                )
            ).setSubText(
                service.getString(
                    R.string.clash_notification_content,
                    total.trafficUpload(), total.trafficDownload()
                )
            )
        } else {
            builder.setContentText(service.getText(R.string.running))
        }

        val id = R.id.nf_clash_status
        if (live && Build.VERSION.SDK_INT >= 36) {
            try {
                val proxy = Clash.queryActiveProxy()
                val direct = proxy == null && Clash.queryTunnelState().mode == TunnelState.Mode.Direct
                // The settings provider and this service share process-local preferences.
                // Include both options in the comparison so edits apply even while idle.
                val snapshot = Snapshot(proxy, now, total, direct, store.fluidCloudPanel, store.fluidCloudSpeed)
                val chart = now != null && snapshot.panel == FluidCloudPanel.Traffic
                if (previous == null || previous?.proxy?.name != proxy?.name) graph.clear()
                val graphChanged = now != null && graph.push(now)
                if (snapshot == previous && !(chart && graphChanged)) return

                val notification = FluidCloud.build(
                    service, builder.build(), proxy, now, direct,
                    graph = if (chart) graph else null,
                    proxyAction = proxyAction, stopAction = stopAction, speed = snapshot.speed
                )
                notificationManager.notify(id, notification)
                previous = snapshot
                return
            } catch (e: Exception) {
                // An OEM rejecting the enhanced presentation must not stop the proxy.
                live = false
                Log.w("Falling back to the regular service notification", e)
            }
        }
        notificationManager.notify(id, builder.build())
    }

    override suspend fun run() = coroutineScope {
        var loaded = false
        var shouldUpdate = service.getSystemService<PowerManager>()?.isInteractive ?: true

        val screenToggle = receiveBroadcast(false, Channel.CONFLATED) {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }

        val profileLoaded = receiveBroadcast(capacity = Channel.CONFLATED) {
            addAction(Intents.ACTION_PROFILE_LOADED)
        }

        val ticker = ticker(TimeUnit.SECONDS.toMillis(if (showTraffic) 1 else 3))

        while (true) {
            select<Unit> {
                screenToggle.onReceive {
                    when (it.action) {
                        Intent.ACTION_SCREEN_ON -> {
                            previous = null
                            shouldUpdate = true
                        }
                        Intent.ACTION_SCREEN_OFF ->
                            shouldUpdate = false
                    }
                }
                profileLoaded.onReceive {
                    builder.setContentTitle(StatusProvider.currentProfile ?: "Not selected")
                    loaded = true
                    previous = null
                    if (live || !showTraffic) update()
                }
                if (shouldUpdate && (showTraffic || live) && (!live || loaded)) {
                    ticker.onReceive {
                        update()
                    }
                }
            }
        }
    }
}

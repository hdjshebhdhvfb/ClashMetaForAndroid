package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.model.ActiveProxy
import com.github.kr328.clash.core.model.Traffic
import com.github.kr328.clash.core.util.downloadBytes
import com.github.kr328.clash.core.util.uploadBytes
import com.github.kr328.clash.service.R
import com.github.kr328.clash.service.model.FluidCloudSpeed

/** ColorOS renders the system Live Update, including its own lighting and transitions. */
object FluidCloud {
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= 36 && listOf(Build.MANUFACTURER, Build.BRAND).any {
            it.equals("OPPO", true) || it.equals("OnePlus", true) || it.equals("realme", true)
        }

    @RequiresApi(36)
    internal fun build(
        context: Context,
        base: Notification,
        proxy: ActiveProxy?,
        now: Traffic?,
        direct: Boolean = false,
        graph: TrafficGraph? = null,
        proxyAction: Notification.Action? = null,
        stopAction: Notification.Action? = null,
        speed: FluidCloudSpeed = FluidCloudSpeed.Both
    ): Notification {
        val delay = proxy?.delay?.takeIf { it in 1..65534 }
        val latency = context.getString(R.string.fluid_cloud_latency) + " " +
            (delay?.let { "$it ms" } ?: "—")
        val accent = context.getColorCompat(when {
            delay == null -> R.color.live_connected
            delay < 150 -> R.color.live_fast
            delay < 300 -> R.color.live_moderate
            else -> R.color.live_slow
        })
        val title = proxy?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: context.getString(if (direct) R.string.fluid_cloud_direct else R.string.fluid_cloud_waiting)
        val builder = Notification.Builder.recoverBuilder(context, base.clone())
            .setContentTitle(title)
            .setColor(accent)
            .setColorized(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)

        // A single action gets the entire bottom row on promoted Android 17 notifications.
        // Keep node selection available by tapping the card, separate from disconnect.
        if (stopAction != null) {
            builder.addAction(stopAction)
            if (!direct && proxyAction != null) builder.setContentIntent(proxyAction.actionIntent)
        } else if (!direct && proxyAction != null) {
            builder.addAction(proxyAction)
        }

        // Same platform extras as NotificationCompat 1.17, keeping this project's API 35 build.
        builder.extras.putBoolean("android.requestPromotedOngoing", true)
        val idle = delay?.let { "${it}ms" } ?: context.getString(R.string.running)
        if (now == null) {
            builder.setContentText(if (proxy == null) context.getString(R.string.running) else latency)
            builder.extras.putString("android.shortCriticalText", idle)
        } else {
            val download = LiveRate(now.downloadBytes())
            val upload = LiveRate(now.uploadBytes())
            val chip = when (speed) {
                FluidCloudSpeed.Download -> "↓${download.compact}"
                FluidCloudSpeed.Upload -> "↑${upload.compact}"
                FluidCloudSpeed.Both -> if (now == 0L) idle else "↓${download.short}↑${upload.short}"
            }
            builder.extras.putString("android.shortCriticalText", chip)
            val rates = "↓${download.compact}   ↑${upload.compact}"
            val summary = if (proxy == null) rates else "$latency  ·  $rates"
            builder.setContentText(summary)
            if (graph != null) {
                builder.setStyle(Notification.BigTextStyle().bigText(graph.details(context, summary)))
            }
        }

        if (proxy != null && (graph == null || now == null)) {
            val value = (delay ?: 0).coerceAtMost(MAX_DELAY)
            val progress = progressApi
            if (progress != null) {
                try {
                    return promote(builder.setStyle(progress.create(value, accent)))
                } catch (e: Exception) {
                    Log.w("ProgressStyle unavailable, using standard progress", e)
                    builder.setStyle(null)
                }
            }
            builder.setProgress(MAX_DELAY, value, false)
        }
        return promote(builder)
    }

    private fun promote(builder: Notification.Builder): Notification {
        val notification = builder.build()
        // Android 16 originally required colorization. QPR1 and later disallow it.
        // Probe the ROM's own eligibility check since both versions report API 36.
        if (Build.VERSION.SDK_INT == 36 && requiresColorization(notification)) {
            return builder.setColorized(true).build()
        }
        return notification
    }

    private val eligibilityCheck by lazy {
        runCatching { Notification::class.java.getMethod("hasPromotableCharacteristics") }.getOrNull()
    }

    private fun requiresColorization(notification: Notification): Boolean =
        runCatching { eligibilityCheck?.invoke(notification) }.getOrNull() == false

    // Only the visual scale saturates. Always show the exact measurement in milliseconds.
    private const val MAX_DELAY = 500
    private val progressApi by lazy { runCatching { ProgressStyleApi() }.getOrNull() }

    // Cache public API 36 methods while the project still compiles against SDK 35.
    private class ProgressStyleApi {
        private val style = Class.forName("android.app.Notification\$ProgressStyle")
            .asSubclass(Notification.Style::class.java)
        private val segment = Class.forName("android.app.Notification\$ProgressStyle\$Segment")
        private val newStyle = style.getConstructor()
        private val newSegment = segment.getConstructor(Int::class.javaPrimitiveType)
        private val setColor = segment.getMethod("setColor", Int::class.javaPrimitiveType)
        private val addSegment = style.getMethod("addProgressSegment", segment)
        private val setProgress = style.getMethod("setProgress", Int::class.javaPrimitiveType)

        fun create(value: Int, color: Int): Notification.Style {
            val result = newStyle.newInstance()
            val track = newSegment.newInstance(MAX_DELAY)
            setColor.invoke(track, color)
            addSegment.invoke(result, track)
            setProgress.invoke(result, value)
            return result
        }
    }
}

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
        now: Traffic?
    ): Notification {
        val delay = proxy?.delay?.takeIf { it in 1..65534 }
        val latency = delay?.let { "$it ms" } ?: "—"
        val accent = when {
            delay == null -> R.color.live_connected
            delay < 150 -> R.color.live_fast
            delay < 300 -> R.color.live_moderate
            else -> R.color.live_slow
        }
        val builder = Notification.Builder.recoverBuilder(context, base.clone())
            .setColor(context.getColorCompat(accent))
            .setColorized(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)

        if (proxy != null) {
            val profile = base.extras.getCharSequence(Notification.EXTRA_TITLE)
            val totals = base.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
            builder.setContentTitle(proxy.name)
                .setSubText(listOfNotNull(profile, totals).joinToString("  ·  "))
        }

        // Same platform extras as NotificationCompat 1.17, keeping this project's API 35 build.
        builder.extras.putBoolean("android.requestPromotedOngoing", true)
        if (now == null) {
            if (proxy != null) {
                builder.setContentText("${context.getString(R.string.running)}  ·  $latency")
            }
            builder.extras.putString("android.shortCriticalText", delay?.let { "${it}ms" }
                ?: context.getString(R.string.running))
        } else {
            val down = now.downloadBytes()
            val up = now.uploadBytes()
            val download = LiveRate(down)
            val upload = LiveRate(up)
            val chip = if (up > down) "↑${upload.compact}" else "↓${download.compact}"
            builder.extras.putString("android.shortCriticalText", chip)
            builder.setContentText("↓ ${download.value} ${download.unit}   ↑ ${upload.value} ${upload.unit}   ·   $latency")

            // A standard notification is also promotable on firmware without MetricStyle.
            if (Build.VERSION.SDK_INT >= 37) {
                metrics?.let {
                    try {
                        val style = it.create(context, download, upload, delay)
                        return builder.setStyle(style).build()
                    } catch (e: Exception) {
                        Log.w("MetricStyle unavailable, using text", e)
                        builder.setStyle(null)
                    }
                }
            }
        }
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

    private val metrics by lazy { runCatching { MetricStyleApi() }.getOrNull() }

    // Cache the public Android 17 constructors and method; no private OEM APIs.
    private class MetricStyleApi {
        private val style = Class.forName("android.app.Notification\$MetricStyle")
            .asSubclass(Notification.Style::class.java)
        private val metric = Class.forName("android.app.Notification\$Metric")
        private val newStyle = style.getConstructor()
        private val newValue = Class.forName("android.app.Notification\$Metric\$FixedText")
            .getConstructor(CharSequence::class.java, CharSequence::class.java)
        private val newMetric = metric.getConstructor(
            Class.forName("android.app.Notification\$Metric\$MetricValue"), CharSequence::class.java
        )
        private val addMetric = style.getMethod("addMetric", metric)

        fun create(context: Context, down: LiveRate, up: LiveRate, delay: Int?): Notification.Style {
            val result = newStyle.newInstance()
            fun add(value: String, unit: String?, label: Int) {
                val item = newMetric.newInstance(newValue.newInstance(value, unit), context.getText(label))
                addMetric.invoke(result, item)
            }
            add(down.value, down.unit, R.string.fluid_cloud_download)
            add(up.value, up.unit, R.string.fluid_cloud_upload)
            add(delay?.toString() ?: "—", delay?.let { "ms" }, R.string.fluid_cloud_latency)
            return result
        }
    }
}

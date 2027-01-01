package com.github.kr328.clash.service.clash.module

import java.util.Locale
import kotlin.math.roundToLong

internal class LiveRate(bytes: Long) {
    val value: String
    val unit: String
    val compact: String

    init {
        var rate = bytes.toDouble()
        var scale = 0
        // Reserve space for the direction and "/s" in the seven-character status chip.
        while (rate >= 999.5 && scale < 4) {
            rate /= 1024
            scale++
        }
        value = if (scale > 0 && rate < 9.95) {
            String.format(Locale.ROOT, "%.1f", rate)
        } else {
            rate.roundToLong().toString()
        }
        unit = when (scale) {
            0 -> "B/s"
            1 -> "KiB/s"
            2 -> "MiB/s"
            3 -> "GiB/s"
            else -> "TiB/s"
        }
        compact = "$value${unit.first()}/s"
    }
}

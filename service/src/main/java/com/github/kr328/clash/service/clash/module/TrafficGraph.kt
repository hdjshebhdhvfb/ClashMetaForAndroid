package com.github.kr328.clash.service.clash.module

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import com.github.kr328.clash.core.model.Traffic
import com.github.kr328.clash.core.util.downloadBytes
import com.github.kr328.clash.core.util.uploadBytes
import kotlin.math.sqrt

/** Rolling samples for a standard Live Update large icon. No custom RemoteViews. */
internal class TrafficGraph {
    private val samples = LongArray(12)

    fun clear() = samples.fill(0)

    /** Return false once the entire window is steady, so idle notifications stop updating. */
    fun push(now: Traffic): Boolean {
        if (samples.all { it == now }) return false
        samples.copyInto(samples, endIndex = samples.size, startIndex = 1)
        samples[samples.lastIndex] = now
        return true
    }

    fun icon(): Bitmap? {
        val peak = samples.maxOf { maxOf(it.downloadBytes(), it.uploadBytes()) }
        if (peak == 0L) return null
        val image = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 120f, 120f, 0xff163957.toInt(), 0xff10162e.toInt(), Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(0f, 0f, 120f, 120f, 30f, 30f, paint)
        paint.shader = null
        paint.strokeWidth = 5f
        paint.strokeCap = Paint.Cap.ROUND
        // Two equal scales, with a square-root transform to keep small transfers visible.
        fun row(y: Float, color: Int, direction: Float, bytes: (Traffic) -> Long) {
            paint.color = color
            canvas.drawLine(18f, y - direction * 10, 18f, y + direction * 9, paint)
            canvas.drawLine(11f, y + direction * 2, 18f, y + direction * 9, paint)
            canvas.drawLine(25f, y + direction * 2, 18f, y + direction * 9, paint)
            samples.forEachIndexed { index, sample ->
                val x = 36f + index * 6.5f
                val level = sqrt(bytes(sample).toFloat() / peak)
                paint.alpha = if (level == 0f) 52 else 135 + 10 * index
                canvas.drawLine(x, y + 14f, x, y + 14f - 32f * level, paint)
            }
        }
        row(39f, 0xff58f1dc.toInt(), 1f) { it.downloadBytes() }
        row(84f, 0xffb1a2ff.toInt(), -1f) { it.uploadBytes() }
        return image
    }
}

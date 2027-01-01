package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.content.Context
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.util.TypedValue
import androidx.annotation.RequiresApi
import com.github.kr328.clash.core.model.Traffic
import com.github.kr328.clash.core.util.downloadBytes
import com.github.kr328.clash.core.util.uploadBytes
import kotlin.math.roundToInt

/** Twelve one-second samples shown below the rates, in place of the latency bar. */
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

    // A large icon sits beside the title. Custom views and BigPictureStyle prevent
    // promotion. Plot into the final rows of BigText using the system's 2×4 dot cells.
    @RequiresApi(36)
    fun details(context: Context, summary: String): CharSequence {
        val resources = context.resources
        val metrics = resources.displayMetrics
        val paint = Paint().apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, metrics)
        }
        val dots = paint.hasGlyph("⣀") && paint.hasGlyph("⠉")
        // Allow for shade margins and the leading app icon. Large system fonts get
        // fewer cells, still covering the same window from oldest to newest.
        val width = (resources.configuration.screenWidthDp.coerceAtMost(392) - 132) * metrics.density
        val cellWidth = paint.measureText(if (dots) "⣀" else "▁").coerceAtLeast(1f)
        val cells = ((width - paint.measureText("↓  ")) / cellWidth).toInt().coerceIn(6, 24)
        val text = SpannableStringBuilder(summary)
        fun row(arrow: String, style: Int, bytes: (Traffic) -> Long) {
            text.append('\n')
            val start = text.length
            text.append(arrow).append("  ").append(line(cells, dots, bytes))
            // Public Android 17 semantic colors, optional on vendor implementations.
            val span = runCatching { semanticStyle?.invoke(null, style) }.getOrNull()
            if (span != null) text.setSpan(span, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        row("↓", 1) { it.downloadBytes() } // SEMANTIC_STYLE_INFO
        row("↑", 2) { it.uploadBytes() }   // SEMANTIC_STYLE_SAFE
        return text
    }

    // Each direction has its own vertical scale so bursts in one don't flatten the other.
    private fun line(cells: Int, dots: Boolean, bytes: (Traffic) -> Long): String {
        val peak = samples.maxOf(bytes).coerceAtLeast(1L)
        val last = (if (dots) cells * 2 else cells) - 1
        fun height(x: Int, max: Int): Int {
            val pos = x.toDouble() * samples.lastIndex / last
            val left = pos.toInt()
            val a = bytes(samples[left])
            val b = bytes(samples[(left + 1).coerceAtMost(samples.lastIndex)])
            return ((a + (b - a) * (pos - left)) / peak * max).roundToInt()
        }

        // Some third-party system fonts have no braille coverage.
        if (!dots) return String(CharArray(cells) { "▁▂▃▄▅▆▇█"[height(it, 7)] })
        val line = CharArray(cells) { '\u2800' }
        var previous = height(0, 3)
        for (x in 0..last) {
            val level = height(x, 3)
            val mask = if (x % 2 == 0) LEFT else RIGHT
            var y = previous
            do {
                y += level.compareTo(y)
                line[x / 2] = (line[x / 2].code or mask[y]).toChar()
            } while (y != level)
            previous = level
        }
        return String(line)
    }

    private companion object {
        // Bits for the two columns in a Unicode braille cell, from bottom to top.
        val LEFT = intArrayOf(64, 4, 2, 1)
        val RIGHT = intArrayOf(128, 32, 16, 8)
        val semanticStyle by lazy {
            runCatching {
                Notification::class.java.getMethod("createSemanticStyleAnnotation", Int::class.javaPrimitiveType)
            }.getOrNull()
        }
    }
}

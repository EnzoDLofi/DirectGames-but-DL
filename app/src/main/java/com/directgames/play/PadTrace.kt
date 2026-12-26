package com.directgames.play

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * For the logs: what the game was handed from the controllers. At most one line a second and controller,
 * only while something changes, each with the furthest of that second; a sum of it at the end.
 */
class PadTrace(private val put: (String) -> Unit) {
    private class Second(var from: Long) {
        val left = FloatArray(2)
        val right = FloatArray(2)
        val triggers = FloatArray(2)
        var buttons = 0
        var directions = 0
        fun add(b: Int, lx: Float, ly: Float, rx: Float, ry: Float, l2: Float, r2: Float, d: Int) {
            further(left, lx, ly); further(right, rx, ry)
            triggers[0] = maxOf(triggers[0], l2); triggers[1] = maxOf(triggers[1], r2)
            buttons = buttons or b; directions = directions or d
        }
        private fun further(s: FloatArray, x: Float, y: Float) { if (hypot(x, y) > hypot(s[0], s[1])) { s[0] = x; s[1] = y } }
    }

    private val now = arrayOfNulls<Second>(Pads.PLACES)
    private val all = arrayOfNulls<Second>(Pads.PLACES)
    /** The seconds the left stick was pushed all the way, and since when it is. */
    private val full = LongArray(Pads.PLACES)
    private val since = LongArray(Pads.PLACES) { -1 }
    private var first = -1L
    private var lines = 0
    private var ended = false

    @Synchronized fun tell(n: Int, time: Long, buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, l2: Float, r2: Float, directions: Int) {
        if (ended || n !in now.indices) return
        if (first < 0) first = time
        val s = now[n]
        if (s != null && time - s.from >= 1000) { line(n, s); now[n] = null }
        val far = hypot(lx, ly) >= 0.9f
        if (far && since[n] < 0) since[n] = time
        if (!far && since[n] >= 0) { full[n] += time - since[n]; since[n] = -1 }
        (now[n] ?: Second(time).also { now[n] = it }).add(buttons, lx, ly, rx, ry, l2, r2, directions)
        (all[n] ?: Second(time).also { all[n] = it }).add(buttons, lx, ly, rx, ry, l2, r2, directions)
    }

    /** Something else worth knowing. */
    @Synchronized fun note(t: String) { if (!ended) put(t) }
    /** Asked for at the end. */
    @Volatile var last: (() -> String?)? = null

    @Synchronized fun end(time: Long) {
        if (ended) return
        for (n in now.indices) now[n]?.let { line(n, it) }
        ended = true
        put("\n== In all")
        if (all.all { it == null }) put("nothing came from a controller")
        for ((n, s) in all.withIndex()) if (s != null) {
            if (since[n] >= 0) full[n] += time - since[n]
            put("controller ${n + 1}: ${said(s).ifEmpty { "nothing pressed" }}; left stick all the way for ${full[n] / 1000} s")
        }
        last?.invoke()?.let(put)
    }

    private fun line(n: Int, s: Second) {
        val t = said(s)
        if (t.isEmpty() || lines > MOST) return
        if (lines++ == MOST) { put("... no more of it"); return }
        put(String.format(Locale.US, "%6.1f s  controller %d: %s", (s.from - first) / 1000f, n + 1, t))
    }

    private fun said(s: Second) = listOfNotNull(
        stick("left stick", s.left), stick("right stick", s.right),
        percent("L2", s.triggers[0]), percent("R2", s.triggers[1]),
        NAMES.filterKeys { s.buttons and (1 shl it) != 0 }.values.joinToString(" ").ifEmpty { null },
        CROSS.filterKeys { s.directions and it != 0 }.values.joinToString(" ").ifEmpty { null }?.let { "cross $it" },
    ).joinToString(", ")

    private fun percent(name: String, v: Float) = (v * 100).roundToInt().let { if (it < 1) null else "$name $it %" }

    /** Down is more on the screen and in what Android says. */
    private fun stick(name: String, s: FloatArray): String? {
        val p = percent(name, hypot(s[0], s[1])) ?: return null
        val way = listOfNotNull(if (abs(s[1]) * 2 < abs(s[0])) null else if (s[1] < 0) "up" else "down", if (abs(s[0]) * 2 < abs(s[1])) null else if (s[0] < 0) "left" else "right")
        return p + " " + way.joinToString("-") + String.format(Locale.US, " (%.2f %.2f)", s[0], s[1])
    }

    companion object {
        private const val MOST = 3000
        private val NAMES = mapOf(0 to "A", 1 to "B", 2 to "X", 3 to "Y", 4 to "L1", 5 to "R1", 6 to "Select", 7 to "Start", 8 to "L3", 9 to "R3", 12 to "Home")
        private val CROSS = mapOf(1 to "up", 2 to "right", 4 to "down", 8 to "left")
    }
}

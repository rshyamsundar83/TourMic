package com.tripmic.app

import kotlin.math.max
import kotlin.math.min

/**
 * Timing for lyrics that have no timestamps. Starts from an estimate (lines spread over the song, after a short intro),
 * then every time you tap "next line starts now" the estimate is corrected, and between your taps it is interpolated.
 */
object LyricSync {
    class Anchor(val line: Int, val ms: Long)

    /** Start / end of the sung part of a song of this length. */
    private fun span(durMs: Long): Pair<Long, Long> {
        val intro = (durMs * 12 / 100).coerceIn(6_000L, 40_000L)
        val outro = (durMs * 8 / 100).coerceIn(4_000L, 30_000L)
        return intro to max(intro + 10_000L, durMs - outro)
    }

    /** Position of line [line] as a fraction (0..lines) given anchors; returns the line index at [posMs] (-1 = before the first line). */
    fun index(posMs: Long, lines: Int, durMs: Long, anchors: List<Anchor>, fallbackSecPerLine: Int): Int {
        if (lines <= 0) return -1
        if (durMs <= 0L && anchors.isEmpty()) return (posMs / (fallbackSecPerLine * 1000L)).toInt().coerceIn(0, lines - 1)
        val a = anchors.sortedBy { it.ms }
        val (s, e) = span(if (durMs > 0) durMs else lines * fallbackSecPerLine * 1000L + 20_000L)
        val perLine = (e - s).toDouble() / lines
        // points (time, line) that we trust
        val pts = ArrayList<Pair<Double, Double>>()
        if (a.isEmpty()) { pts.add(s.toDouble() to 0.0); pts.add(e.toDouble() to lines.toDouble()) }
        else {
            for (x in a) pts.add(x.ms.toDouble() to x.line.toDouble())
            // keep the overall speed realistic before the first and after the last tap
            val first = pts.first(); val last = pts.last()
            val rate = if (pts.size >= 2) (last.second - first.second) / max(1.0, last.first - first.first) else 1.0 / perLine
            pts.add(0, (first.first - first.second / rate) to 0.0)
            pts.add((last.first + (lines - last.second) / rate) to lines.toDouble())
        }
        val t = posMs.toDouble()
        if (t < pts.first().first) return -1
        var lineF = lines.toDouble()
        for (i in 0 until pts.size - 1) {
            val (t0, l0) = pts[i]; val (t1, l1) = pts[i + 1]
            if (t in t0..t1) { lineF = if (t1 > t0) l0 + (l1 - l0) * (t - t0) / (t1 - t0) else l0; break }
        }
        return min(lines - 1, max(0, lineF.toInt()))
    }

    /** Start time of each line, from the same model: used to save the result as a proper synced file. */
    fun times(lines: Int, durMs: Long, anchors: List<Anchor>, fallbackSecPerLine: Int): List<Long> {
        val out = ArrayList<Long>()
        var t = 0L
        for (i in 0 until lines) {
            // smallest time whose index reaches line i
            var lo = 0L; var hi = max(durMs, lines * fallbackSecPerLine * 1000L + 60_000L)
            while (lo < hi) { val mid = (lo + hi) / 2; if (index(mid, lines, durMs, anchors, fallbackSecPerLine) >= i) hi = mid else lo = mid + 1 }
            t = max(t, lo); out.add(t)
        }
        return out
    }
}

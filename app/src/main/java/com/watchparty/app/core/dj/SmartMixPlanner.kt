package com.watchparty.app.core.dj

import kotlin.math.*

/** Experimental pure planner. Requires externally measured beat grid and energy frames. */
object SmartMixPlanner {
    data class Track(val durationMs: Long, val bpm: Double, val beatsMs: List<Long>, val energy: List<Double>, val frameMs: Long = 1000)
    data class Plan(val cueMs: Long, val speed: Double, val overlapMs: Long, val beatAligned: Boolean)
    fun plan(old: Track, next: Track, highlight: Boolean): Plan {
        val valid = old.bpm.isFinite() && next.bpm.isFinite() && old.bpm > 0 && next.bpm > 0
        val ratio = if (valid) old.bpm / next.bpm else 1.0
        val match = valid && ratio in 0.94..1.06 && next.beatsMs.isNotEmpty() && old.beatsMs.isNotEmpty()
        val limit = (next.durationMs - 90000L).coerceAtLeast(0L)
        val fallback = (next.durationMs / 4).coerceIn(0L, limit)
        val candidates = next.beatsMs.filter { it in 0L..limit }
        val target = if (!highlight) 0L else if (next.frameMs > 0 && next.energy.isNotEmpty() && candidates.isNotEmpty()) {
            candidates.maxByOrNull { beat ->
                val i = (beat / next.frameMs).coerceAtMost(next.energy.lastIndex.toLong()).toInt()
                next.energy.subList(i, (i + 12).coerceAtMost(next.energy.size)).average()
            } ?: fallback
        } else fallback
        val cue = if (highlight) target else 0L
        val overlap = if (match) (60000.0 / old.bpm * 8).roundToLong().coerceIn(1000L, 8000L) else 2500L
        return Plan(cue, if (match) ratio else 1.0, overlap, match && highlight && cue in next.beatsMs)
    }
    fun gains(progress: Double): Pair<Double, Double> {
        val p = progress.coerceIn(0.0, 1.0)
        return cos(p * PI / 2) to sin(p * PI / 2)
    }
}

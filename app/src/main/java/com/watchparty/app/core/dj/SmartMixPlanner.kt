package com.watchparty.app.core.dj

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/** Chooses queue entry points from media time, measured energy and optional beat markers. */
object SmartMixPlanner {
    // Longer seeks bypass the player's overlap path. Leave at least this much music after a highlight.
    internal const val MAX_CUE_MS = 90_000L
    private const val MIN_REMAINING_MS = 90_000L
    internal const val WINDOW_MS = 12_000L

    data class Track(
        val durationMs: Long,
        val bpm: Double = 0.0,
        val beatsMs: List<Long> = emptyList(),
        val energy: List<Double> = emptyList(),
        val frameMs: Long = 1000L,
    )

    data class Plan(val cueMs: Long, val speed: Double, val overlapMs: Long, val beatAligned: Boolean)

    /** [introMs] is a separately verified non-music intro. Missing frames are represented by NaN. */
    fun cueMs(next: Track, highlight: Boolean, introMs: Long = 0L): Long {
        val intro = introMs.takeIf { it in 1L..MAX_CUE_MS && (next.durationMs <= 0L || it < next.durationMs) } ?: 0L
        if (!highlight || next.durationMs <= MIN_REMAINING_MS || next.durationMs > 720_000L) return intro
        val lastCue = (next.durationMs - MIN_REMAINING_MS).coerceAtMost(MAX_CUE_MS)
        if (intro >= lastCue) return intro
        val fallback = (next.durationMs / 4).coerceIn(intro, lastCue)
        if (next.energy.isEmpty() || next.frameMs !in 1L..WINDOW_MS) return fallback

        val frameCount = ((WINDOW_MS + next.frameMs - 1) / next.frameMs).toInt()
        val lastFrame = next.energy.size - frameCount
        if (lastFrame < 0) return fallback
        // A beat grid is optional. Never label an energy-only cue as beat-aligned.
        val candidates = if (next.beatsMs.isNotEmpty()) {
            next.beatsMs.asSequence()
        } else {
            (0..lastFrame).asSequence().map { it * next.frameMs }
        }
        var bestCue = fallback
        var bestEnergy = Double.NEGATIVE_INFINITY
        var minEnergy = Double.POSITIVE_INFINITY
        for (cue in candidates) {
            if (cue !in intro..lastCue) continue
            val index = cue / next.frameMs
            if (index > lastFrame) continue
            var sum = 0.0
            for (i in index.toInt() until index.toInt() + frameCount) sum += next.energy[i]
            // A seek may leave gaps. Only compare complete, observed windows.
            if (!sum.isFinite()) continue
            if (sum > bestEnergy) {
                bestEnergy = sum
                bestCue = cue
            }
            minEnergy = minOf(minEnergy, sum)
        }
        return if (bestEnergy > minEnergy) bestCue else fallback
    }

    fun plan(old: Track, next: Track, highlight: Boolean): Plan {
        val valid = old.bpm.isFinite() && next.bpm.isFinite() && old.bpm > 0 && next.bpm > 0
        val ratio = if (valid) old.bpm / next.bpm else 1.0
        val match = valid && ratio in 0.94..1.06 && next.beatsMs.isNotEmpty() && old.beatsMs.isNotEmpty()
        val cue = cueMs(next, highlight)
        val overlap = if (match) (60000.0 / old.bpm * 8).roundToLong().coerceIn(1000L, 8000L) else 2500L
        return Plan(cue, if (match) ratio else 1.0, overlap, match && highlight && cue in next.beatsMs)
    }

    /** Ignore stale/invalid room cues and never cue a different local queue head. */
    internal fun matchesSharedCue(anchor: String, next: String?, sentAnchor: String, sentNext: String, cueMs: Long): Boolean =
        anchor.isNotBlank() && anchor == sentAnchor && !next.isNullOrBlank() &&
            next != anchor && next == sentNext && cueMs in 0L..MAX_CUE_MS

    /** A ready player alone is not sufficient: count buffer from the actual cue, not time zero. */
    internal fun bufferedAtCue(cueMs: Long, positionMs: Long, bufferedMs: Long, durationMs: Long): Boolean {
        if (cueMs < 0L || durationMs <= cueMs || kotlin.math.abs(positionMs - cueMs) > 50L) return false
        val neededMs = minOf(20_000L, durationMs - cueMs)
        return bufferedMs >= cueMs && bufferedMs - cueMs >= neededMs
    }

    fun gains(progress: Double): Pair<Double, Double> {
        val p = progress.coerceIn(0.0, 1.0)
        return cos(p * PI / 2) to sin(p * PI / 2)
    }
}

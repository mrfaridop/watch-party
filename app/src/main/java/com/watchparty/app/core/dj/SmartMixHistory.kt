package com.watchparty.app.core.dj

/** Room-local measurements, sampled on the player thread. Stores levels only, indexed by media time. */
internal class SmartMixHistory {
    private class MeasuredTrack(val durationMs: Long) {
        var beatGrid: BeatGrid? = null
        val energy = DoubleArray(((SmartMixPlanner.MAX_CUE_MS + SmartMixPlanner.WINDOW_MS) / 1000).toInt()) { Double.NaN }
    }

    private val tracks = object : LinkedHashMap<String, MeasuredTrack>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MeasuredTrack>?): Boolean = size > 24
    }

    fun record(id: String, durationMs: Long, positionMs: Long, rms: Float) {
        if (id.isBlank() || durationMs !in 90_001L..720_000L || positionMs !in 0L until durationMs ||
            !rms.isFinite() || rms !in 0f..1f
        ) return
        val entry = tracks[id]?.takeIf { it.durationMs == durationMs }
            ?: MeasuredTrack(durationMs).also { tracks[id] = it }
        val index = positionMs / 1000
        if (index >= entry.energy.size) return
        val i = index.toInt()
        val previous = entry.energy[i]
        if (previous.isNaN() || rms > previous) entry.energy[i] = rms.toDouble()
    }

    fun recordGrid(id: String, durationMs: Long, grid: BeatGrid?) {
        if (grid?.usable() != true || durationMs !in 90_001L..720_000L) return
        val entry = tracks[id]?.takeIf { it.durationMs == durationMs }
            ?: MeasuredTrack(durationMs).also { tracks[id] = it }
        entry.beatGrid = grid
    }

    fun beatGrid(id: String, durationMs: Long): BeatGrid? =
        tracks[id]?.takeIf { durationMs > 0L && it.durationMs == durationMs }?.beatGrid

    fun track(id: String, standbyDurationMs: Long): SmartMixPlanner.Track {
        val entry = tracks[id]
        val duration = standbyDurationMs.takeIf { it > 0L } ?: entry?.durationMs ?: 0L
        val levels = entry?.takeIf { it.durationMs == duration }?.energy?.asList().orEmpty()
        return SmartMixPlanner.Track(durationMs = duration, energy = levels)
    }
}

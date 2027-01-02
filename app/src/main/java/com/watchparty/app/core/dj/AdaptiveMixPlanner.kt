package com.watchparty.app.core.dj

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** Measured tempo/phase, not a genre or chorus classifier. Phase is in absolute media time. */
internal data class BeatGrid(val bpm: Double, val phaseMs: Double, val confidence: Double, val bassShare: Double) {
    val periodMs: Double get() = 60_000.0 / bpm
    fun usable(): Boolean = bpm.isFinite() && bpm in 70.0..175.0 &&
        phaseMs.isFinite() && confidence.isFinite() && confidence >= 0.42
    fun atOrBefore(ms: Double): Double = phaseMs + floor((ms - phaseMs) / periodMs) * periodMs
    fun atOrAfter(ms: Double): Double = phaseMs + ceil((ms - phaseMs) / periodMs) * periodMs
}

/** Compact host-authoritative plan. No independent tempo guess on the receiving phone. */
internal data class AdaptiveMixPlan(
    val durationMs: Long, val speed: Float, val style: Int, val outgoingStartMs: Long,
    val aligned: Boolean = false,
) {
    fun valid(): Boolean = durationMs in 1_000L..15_000L && speed.isFinite() &&
        speed in 0.93f..1.07f && style in 0..4 && outgoingStartMs >= 0L
}

internal object AdaptiveMixPlanner {
    fun ratio(a: BeatGrid?, b: BeatGrid?): Float {
        if (a?.usable() != true || b?.usable() != true) return 1f
        val r = a.bpm / b.bpm
        return if (r in 0.93..1.07) r.toFloat() else 1f
    }

    fun cue(baseMs: Long, durationMs: Long, a: BeatGrid?, b: BeatGrid?): Long {
        if (a?.usable() != true || b?.usable() != true || a.bpm / b.bpm !in 0.93..1.07) return baseMs
        val snap = b.atOrAfter(baseMs.toDouble()).roundToLong()
        val max = minOf(SmartMixPlanner.MAX_CUE_MS, durationMs - 90_000L)
        return if (snap >= baseMs && snap <= max && snap - baseMs <= 900L) snap else baseMs
    }

    fun plan(a: BeatGrid?, b: BeatGrid?, cueMs: Long, durationA: Long, overlapMs: Long, style: Int): AdaptiveMixPlan {
        val duration = overlapMs.coerceIn(1_000L, 15_000L)
        val nominal = (durationA - duration).coerceAtLeast(0L)
        val canMatch = a?.usable() == true && b?.usable() == true && a.bpm / b.bpm in 0.93..1.07
        val aligned = canMatch && b != null &&
            minOf(abs(b.atOrBefore(cueMs.toDouble()) - cueMs), abs(b.atOrAfter(cueMs.toDouble()) - cueMs)) <= 35.0
        val start = if (aligned && a != null) a.atOrBefore(nominal.toDouble()).roundToLong().coerceAtLeast(0L) else nominal
        // Respect explicit FX choices. Default Bass Swap is retained for unknown/strong rhythmic tracks.
        val chosen = if (style == 1 && a?.usable() == true && b?.usable() == true &&
            a.bassShare < 0.22 && b.bassShare < 0.22) 0 else style.coerceIn(0, 4)
        return AdaptiveMixPlan(duration, if (aligned) ratio(a, b) else 1f, chosen, start, aligned)
    }

    /** Conservative headroom prevents summed full-scale inputs from clipping at the overlap. */
    fun headroom(out: Float, incoming: Float): Pair<Float, Float> {
        val scale = maxOf(1f, out + incoming)
        return out / scale to incoming / scale
    }
}

/** Small rolling energy/low-frequency envelope. No downloads and no third audio player. */
internal class BeatEnvelope {
    private val hop = 20.0
    private val capacity = 600
    private val levels = FloatArray(capacity)
    private val lows = FloatArray(capacity)
    private var count = 0L
    private var frames = 0
    private var sum = 0.0
    private var lowSum = 0.0
    private var low = 0.0
    @Volatile var grid: BeatGrid? = null
        private set
    @Volatile var elapsedMs: Long = 0
        private set

    fun reset() {
        count = 0; frames = 0; sum = 0.0; lowSum = 0.0; low = 0.0
        grid = null; elapsedMs = 0
    }

    fun feed(mono: Float, sampleRate: Int, originMs: Long) {
        val x = mono.toDouble()
        low += (x - low) * (750.0 / sampleRate).coerceIn(0.001, 0.1)
        sum += x * x
        lowSum += low * low
        frames++
        if (frames < (sampleRate * hop / 1000).roundToInt()) return
        val i = (count % capacity).toInt()
        levels[i] = sqrt(sum / frames).toFloat()
        lows[i] = sqrt(lowSum / frames).toFloat()
        count++; elapsedMs = (count * hop).roundToLong()
        frames = 0; sum = 0.0; lowSum = 0.0
        if (count >= 400 && count % 100 == 0L) estimate(originMs)
    }

    private fun estimate(originMs: Long) {
        val n = minOf(count, capacity.toLong()).toInt()
        val from = count - n
        val e = FloatArray(n) { levels[((from + it) % capacity).toInt()] }
        val lowEnergy = FloatArray(n) { lows[((from + it) % capacity).toInt()] }
        val on = DoubleArray(n) { if (it == 0) 0.0 else maxOf(0.0, (e[it] - e[it - 1]).toDouble()) }
        if ((on.maxOrNull() ?: 0.0) < 0.008) { grid = null; return }
        fun corr(lag: Int): Double {
            var xy = 0.0; var xx = 0.0; var yy = 0.0
            for (i in lag until n) {
                val x = on[i]; val y = on[i-lag]; xy += x*y; xx += x*x; yy += y*y
            }
            return if (xx * yy > 1e-12) xy / sqrt(xx * yy) else 0.0
        }
        val lag = (18..43).maxByOrNull { corr(it) } ?: return
        val score = corr(lag)
        if (score < 0.42) { grid = null; return }
        val left = corr(lag - 1); val right = corr(lag + 1)
        val denominator = left - 2 * score + right
        val correction = if (abs(denominator) > 1e-8) (0.5 * (left - right) / denominator).coerceIn(-0.5, 0.5) else 0.0
        val period = (lag + correction) * hop
        val bpm = 60000.0 / period
        if (bpm !in 70.0..175.0) { grid = null; return }
        val bins = DoubleArray(32)
        for (i in 1 until n) {
            val phase = ((i * hop) % period / period * bins.size).toInt().coerceIn(0, bins.lastIndex)
            bins[phase] += on[i]
        }
        val best = bins.indices.maxByOrNull { bins[it] } ?: return
        val mass = bins.sum()
        val around = bins[best] + bins[(best+1)%bins.size] + bins[(best+bins.size-1)%bins.size]
        if (mass <= 0.0 || around / mass < 0.16) { grid = null; return }
        val bassShare = (lowEnergy.sum().toDouble() / e.sum().toDouble().coerceAtLeast(0.0001)).coerceIn(0.0, 1.0)
        grid = BeatGrid(bpm, originMs + from * hop + (best + 0.5) * period / bins.size, score, bassShare)
    }
}

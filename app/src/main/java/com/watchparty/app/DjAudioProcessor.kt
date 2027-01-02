package com.watchparty.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight, zero-allocation per-deck DJ DSP processor for Media3 ExoPlayer.
 *
 * Features:
 * - 3-band biquad EQ (Low Shelf 120 Hz, Mid Peak 1.1 kHz, High Shelf 8.5 kHz) for Bass Swap & warmth.
 * - Resonant sweep filter (High-Pass & Low-Pass biquads) for club Filter Sweep transitions.
 * - Stereo circular-buffer Echo-Out delay tail & subtle ambient reverb diffuser (lazily allocated).
 * - Optional low-CPU PCM energy envelope analyzer for Smart Intro/Outro Skip & rough Auto BPM detection.
 *
 * Passes audio bytes straight through with near-zero CPU cost when all DSP controls are neutral
 * and analysis is disabled.
 */
@OptIn(UnstableApi::class)
class DjAudioProcessor : BaseAudioProcessor() {

    // ---- Volatile control parameters (updated on Main thread at ~30 FPS) ----
    @Volatile var lowGainDb: Float = 0f
    @Volatile var midGainDb: Float = 0f
    @Volatile var highGainDb: Float = 0f

    // 0f = off, >0f = cutoff in Hz
    @Volatile var highPassCutoffHz: Float = 0f
    @Volatile var lowPassCutoffHz: Float = 0f

    // Echo-Out delay (0..1)
    @Volatile var echoMix: Float = 0f
    @Volatile var echoFeedback: Float = 0.42f
    @Volatile var echoTimeMs: Float = 360f

    // Ambient Reverb diffuser (0..1) for Slowed + Reverb
    @Volatile var reverbMix: Float = 0f

    // Analysis feature toggles
    @Volatile var smartSkipAnalysisEnabled: Boolean = true
    @Volatile var bpmAnalysisEnabled: Boolean = false

    // ---- Analyzed metrics (read by ExoYoutubePlayer / RoomController) ----
    @Volatile var detectedIntroCueMs: Long = 0L
        private set
    @Volatile var estimatedBpm: Float = 0f
        private set
    @Volatile var trailingSilence: Boolean = false
        private set
    @Volatile var trailingLowEnergy: Boolean = false
        private set
    @Volatile var liveRms: Float = 0f
        private set
    @Volatile var livePeak: Float = 0f
        private set
    @Volatile private var totalAnalyzedMs: Double = 0.0
    @Volatile private var introLocked: Boolean = false

    // ---- Audio-thread internal state ----
    private var inputEncoding: Int = C.ENCODING_PCM_16BIT
    private var outputEncoding: Int = C.ENCODING_PCM_16BIT
    private var sampleRate: Int = 44_100
    private var channelCount: Int = 2

    // Biquad coefficients & Direct Form II Transposed states (max 2ch handled fast; fallback up to 8ch)
    private val maxCh = 8

    private var lpB0 = 1.0; private var lpB1 = 0.0; private var lpB2 = 0.0
    private var lpA1 = 0.0; private var lpA2 = 0.0
    private val lpZ1 = DoubleArray(maxCh)
    private val lpZ2 = DoubleArray(maxCh)

    private var hpB0 = 1.0; private var hpB1 = 0.0; private var hpB2 = 0.0
    private var hpA1 = 0.0; private var hpA2 = 0.0
    private val hpZ1 = DoubleArray(maxCh)
    private val hpZ2 = DoubleArray(maxCh)

    private var lowB0 = 1.0; private var lowB1 = 0.0; private var lowB2 = 0.0
    private var lowA1 = 0.0; private var lowA2 = 0.0
    private val lowZ1 = DoubleArray(maxCh)
    private val lowZ2 = DoubleArray(maxCh)

    private var midB0 = 1.0; private var midB1 = 0.0; private var midB2 = 0.0
    private var midA1 = 0.0; private var midA2 = 0.0
    private val midZ1 = DoubleArray(maxCh)
    private val midZ2 = DoubleArray(maxCh)

    private var highB0 = 1.0; private var highB1 = 0.0; private var highB2 = 0.0
    private var highA1 = 0.0; private var highA2 = 0.0
    private val highZ1 = DoubleArray(maxCh)
    private val highZ2 = DoubleArray(maxCh)

    // Last applied params so coefficients are only recomputed when values actually change
    private var lastLowDb = 0f
    private var lastMidDb = 0f
    private var lastHighDb = 0f
    private var lastHpHz = 0f
    private var lastLpHz = 0f

    // Lazily allocated circular delay buffers (stereo L/R)
    private var echoBufL: FloatArray? = null
    private var echoBufR: FloatArray? = null
    private var echoWriteIdx = 0

    private var revBuf1L: FloatArray? = null
    private var revBuf1R: FloatArray? = null
    private var revBuf2L: FloatArray? = null
    private var revBuf2R: FloatArray? = null
    private var revIdx1 = 0
    private var revIdx2 = 0

    // Lightweight PCM energy envelope analyzer (100 ms hops, ~18s window = 180 bins)
    private val hopMs = 100.0
    private val maxBpmBins = 180
    private val energyBins = FloatArray(maxBpmBins)
    private var energyBinCount = 0
    private var hopSumSq = 0.0
    private var hopSampleCount = 0
    private var silenceConsecutiveHops = 0
    private var lowEnergyConsecutiveHops = 0
    private var songBaselineRms = 0f
    private var sustainedSoundHops = 0
    private var bpmComputed = false

    fun resetFx() {
        lowGainDb = 0f
        midGainDb = 0f
        highGainDb = 0f
        highPassCutoffHz = 0f
        lowPassCutoffHz = 0f
        echoMix = 0f
        echoFeedback = 0.42f
        reverbMix = 0f
    }

    private val adaptiveEnvelope = com.watchparty.app.core.dj.BeatEnvelope()
    @Volatile private var beatOriginMs: Long = 0L
    @Volatile private var beatOriginVersion: Long = 0L
    @Volatile private var appliedBeatOriginVersion = -1L

    /** Position discontinuities invalidate the old measured grid. */
    internal fun setBeatOrigin(positionMs: Long) {
        beatOriginMs = positionMs.coerceAtLeast(0L)
        beatOriginVersion++
    }

    internal fun measuredBeatGrid(positionMs: Long): com.watchparty.app.core.dj.BeatGrid? {
        if (appliedBeatOriginVersion != beatOriginVersion) return null
        // PCM is decoded slightly ahead of the audible position; reject unknown discontinuities.
        if (kotlin.math.abs(positionMs - (beatOriginMs + adaptiveEnvelope.elapsedMs)) > 750L) return null
        return adaptiveEnvelope.grid
    }

    /** Estimated beat phase relative to the start of the analyzed PCM segment. */
    @Volatile var estimatedBeatPhaseMs: Long = -1L
        private set

    fun resetAnalysis() {
        estimatedBeatPhaseMs = -1L
        detectedIntroCueMs = 0L
        estimatedBpm = 0f
        trailingSilence = false
        trailingLowEnergy = false
        liveRms = 0f
        livePeak = 0f
        totalAnalyzedMs = 0.0
        introLocked = false
        energyBinCount = 0
        hopSumSq = 0.0
        hopSampleCount = 0
        silenceConsecutiveHops = 0
        lowEnergyConsecutiveHops = 0
        songBaselineRms = 0f
        sustainedSoundHops = 0
        bpmComputed = false
    }

    private fun isDspActive(): Boolean =
        abs(lowGainDb) > 0.15f ||
            abs(midGainDb) > 0.15f ||
            abs(highGainDb) > 0.15f ||
            highPassCutoffHz > 25f ||
            (lowPassCutoffHz > 25f && lowPassCutoffHz < 19_500f) ||
            echoMix > 0.005f ||
            reverbMix > 0.005f

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        val inEnc = inputAudioFormat.encoding
        val outEnc = when (inEnc) {
            C.ENCODING_PCM_16BIT -> C.ENCODING_PCM_16BIT
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT -> C.ENCODING_PCM_FLOAT
            else -> return AudioProcessor.AudioFormat.NOT_SET
        }
        if (inputAudioFormat.channelCount !in 1..maxCh) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        inputEncoding = inEnc
        outputEncoding = outEnc
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        channelCount = inputAudioFormat.channelCount
        recomputeAllCoefficients(force = true)
        return AudioProcessor.AudioFormat(sampleRate, channelCount, outEnc)
    }

    override fun onFlush() {
        adaptiveEnvelope.reset()
        appliedBeatOriginVersion = beatOriginVersion
        lpZ1.fill(0.0); lpZ2.fill(0.0)
        hpZ1.fill(0.0); hpZ2.fill(0.0)
        lowZ1.fill(0.0); lowZ2.fill(0.0)
        midZ1.fill(0.0); midZ2.fill(0.0)
        highZ1.fill(0.0); highZ2.fill(0.0)
        echoBufL?.fill(0f); echoBufR?.fill(0f); echoWriteIdx = 0
        revBuf1L?.fill(0f); revBuf1R?.fill(0f); revIdx1 = 0
        revBuf2L?.fill(0f); revBuf2R?.fill(0f); revIdx2 = 0
    }

    override fun onReset() {
        onFlush()
        resetFx()
        resetAnalysis()
        inputEncoding = C.ENCODING_PCM_16BIT
        outputEncoding = C.ENCODING_PCM_16BIT
        echoBufL = null; echoBufR = null
        revBuf1L = null; revBuf1R = null
        revBuf2L = null; revBuf2R = null
    }

    private fun ensureEchoBuffers(): Boolean {
        val len = ((sampleRate * 1.0f).toInt()).coerceIn(4_096, 65_536)
        if (echoBufL == null || echoBufL!!.size != len) {
            echoBufL = FloatArray(len)
            echoBufR = FloatArray(len)
            echoWriteIdx = 0
        }
        return true
    }

    private fun ensureReverbBuffers(): Boolean {
        val len1 = ((sampleRate * 0.089f).toInt()).coerceIn(512, 8_192)
        val len2 = ((sampleRate * 0.137f).toInt()).coerceIn(768, 12_288)
        if (revBuf1L == null || revBuf1L!!.size != len1) {
            revBuf1L = FloatArray(len1)
            revBuf1R = FloatArray(len1)
            revIdx1 = 0
        }
        if (revBuf2L == null || revBuf2L!!.size != len2) {
            revBuf2L = FloatArray(len2)
            revBuf2R = FloatArray(len2)
            revIdx2 = 0
        }
        return true
    }

    private fun recomputeAllCoefficients(force: Boolean = false) {
        val low = lowGainDb.coerceIn(-28f, 12f)
        val mid = midGainDb.coerceIn(-24f, 12f)
        val high = highGainDb.coerceIn(-24f, 12f)
        val hp = highPassCutoffHz
        val lp = lowPassCutoffHz

        if (force || abs(low - lastLowDb) > 0.05f) {
            lastLowDb = low
            setLowShelf(125.0, low.toDouble(), 0.707)
        }
        if (force || abs(mid - lastMidDb) > 0.05f) {
            lastMidDb = mid
            setPeakingEq(1_150.0, mid.toDouble(), 0.85)
        }
        if (force || abs(high - lastHighDb) > 0.05f) {
            lastHighDb = high
            setHighShelf(8_200.0, high.toDouble(), 0.707)
        }
        if (force || abs(hp - lastHpHz) > 1f) {
            lastHpHz = hp
            if (hp > 25f) setHighPass(hp.toDouble().coerceIn(25.0, sampleRate * 0.42), 0.78)
        }
        if (force || abs(lp - lastLpHz) > 1f) {
            lastLpHz = lp
            if (lp in 25f..19_500f) setLowPass(lp.toDouble().coerceIn(80.0, sampleRate * 0.45), 0.85)
        }
    }

    private fun setLowShelf(freqHz: Double, gainDb: Double, q: Double) {
        val safeFreq = freqHz.coerceIn(20.0, sampleRate * 0.45)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * (safeFreq / sampleRate)
        val cosW = cos(w0)
        val sinW = sin(w0)
        val alpha = sinW / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha
        lowB0 = (a * ((a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha)) / a0
        lowB1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW)) / a0
        lowB2 = (a * ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha)) / a0
        lowA1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW)) / a0
        lowA2 = ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha) / a0
    }

    private fun setHighShelf(freqHz: Double, gainDb: Double, q: Double) {
        val safeFreq = freqHz.coerceIn(20.0, sampleRate * 0.45)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * (safeFreq / sampleRate)
        val cosW = cos(w0)
        val sinW = sin(w0)
        val alpha = sinW / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha
        highB0 = (a * ((a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha)) / a0
        highB1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW)) / a0
        highB2 = (a * ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha)) / a0
        highA1 = (2.0 * ((a - 1.0) - (a + 1.0) * cosW)) / a0
        highA2 = ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha) / a0
    }

    private fun setPeakingEq(freqHz: Double, gainDb: Double, q: Double) {
        val safeFreq = freqHz.coerceIn(20.0, sampleRate * 0.45)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * (safeFreq / sampleRate)
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        midB0 = (1.0 + alpha * a) / a0
        midB1 = (-2.0 * cosW) / a0
        midB2 = (1.0 - alpha * a) / a0
        midA1 = (-2.0 * cosW) / a0
        midA2 = (1.0 - alpha / a) / a0
    }

    private fun setHighPass(freqHz: Double, q: Double) {
        val w0 = 2.0 * PI * (freqHz / sampleRate)
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        hpB0 = ((1.0 + cosW) * 0.5) / a0
        hpB1 = (-(1.0 + cosW)) / a0
        hpB2 = ((1.0 + cosW) * 0.5) / a0
        hpA1 = (-2.0 * cosW) / a0
        hpA2 = (1.0 - alpha) / a0
    }

    private fun setLowPass(freqHz: Double, q: Double) {
        val w0 = 2.0 * PI * (freqHz / sampleRate)
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        lpB0 = ((1.0 - cosW) * 0.5) / a0
        lpB1 = (1.0 - cosW) / a0
        lpB2 = ((1.0 - cosW) * 0.5) / a0
        lpA1 = (-2.0 * cosW) / a0
        lpA2 = (1.0 - alpha) / a0
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
        else -> 2
    }

    private fun readSampleAt(buf: ByteBuffer, byteIndex: Int, encoding: Int): Double = when (encoding) {
        C.ENCODING_PCM_16BIT -> buf.getShort(byteIndex).toDouble() / 32_768.0
        C.ENCODING_PCM_24BIT -> {
            val b0 = buf.get(byteIndex).toInt() and 0xFF
            val b1 = buf.get(byteIndex + 1).toInt() and 0xFF
            val b2 = buf.get(byteIndex + 2).toInt() shl 16
            (b0 or (b1 shl 8) or b2).toDouble() / 8_388_608.0
        }
        C.ENCODING_PCM_32BIT -> buf.getInt(byteIndex).toDouble() / 2_147_483_648.0
        C.ENCODING_PCM_FLOAT -> buf.getFloat(byteIndex).toDouble()
        else -> 0.0
    }

    private fun readNextSample(buf: ByteBuffer, encoding: Int): Double = when (encoding) {
        C.ENCODING_PCM_16BIT -> buf.getShort().toDouble() / 32_768.0
        C.ENCODING_PCM_24BIT -> {
            val b0 = buf.get().toInt() and 0xFF
            val b1 = buf.get().toInt() and 0xFF
            val b2 = buf.get().toInt() shl 16
            (b0 or (b1 shl 8) or b2).toDouble() / 8_388_608.0
        }
        C.ENCODING_PCM_32BIT -> buf.getInt().toDouble() / 2_147_483_648.0
        C.ENCODING_PCM_FLOAT -> buf.getFloat().toDouble()
        else -> 0.0
    }

    private fun writeNextSample(out: ByteBuffer, encoding: Int, sample: Double) {
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> out.putFloat(sample.coerceIn(-1.0, 1.0).toFloat())
            else -> out.putShort((sample * 32_767.0).toInt().coerceIn(-32_768, 32_767).toShort())
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val inSampleBytes = bytesPerSample(inputEncoding)
        val outSampleBytes = bytesPerSample(outputEncoding)
        val inFrameBytes = channelCount * inSampleBytes
        val outFrameBytes = channelCount * outSampleBytes
        val sameEncoding = inputEncoding == outputEncoding

        val dspOn = isDspActive()
        val analyzeOn = smartSkipAnalysisEnabled || bpmAnalysisEnabled

        if (!dspOn && !analyzeOn && sameEncoding) {
            sampleLiveMeterFast(inputBuffer, inSampleBytes, inFrameBytes, remaining / inFrameBytes)
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        var frames = remaining / inFrameBytes
        val requiredOutBytes = if (sameEncoding) remaining else frames * outFrameBytes
        val out = replaceOutputBuffer(requiredOutBytes)
        out.order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)

        if (!dspOn) {
            // Fast path: analyze energy without modifying source precision.
            val startPos = inputBuffer.position()
            val samplesPerHop = ((sampleRate * hopMs) / 1000.0).toInt().coerceAtLeast(256)
            var idx = startPos
            if (sameEncoding) {
                if (analyzeOn) {
                    var rem = frames
                    while (rem > 0) {
                        var mono = 0.0
                        for (ch in 0 until channelCount) {
                            mono += readSampleAt(inputBuffer, idx + ch * inSampleBytes, inputEncoding)
                        }
                        feedAnalysisSample((mono / channelCount).toFloat(), samplesPerHop)
                        idx += inFrameBytes
                        rem--
                    }
                }
                out.put(inputBuffer)
                out.flip()
                return
            }
            while (frames > 0) {
                var mono = 0.0
                for (ch in 0 until channelCount) {
                    val sample = readNextSample(inputBuffer, inputEncoding)
                    if (analyzeOn) mono += sample
                    writeNextSample(out, outputEncoding, sample)
                }
                if (analyzeOn) {
                    feedAnalysisSample((mono / channelCount).toFloat(), samplesPerHop)
                }
                frames--
            }
            out.flip()
            return
        }

        recomputeAllCoefficients()
        val useLow = abs(lastLowDb) > 0.15f
        val useMid = abs(lastMidDb) > 0.15f
        val useHigh = abs(lastHighDb) > 0.15f
        val useHp = lastHpHz > 25f
        val useLp = lastLpHz in 25f..19_500f
        val eMix = echoMix.coerceIn(0f, 0.85f)
        val eFb = echoFeedback.coerceIn(0f, 0.72f)
        val rMix = reverbMix.coerceIn(0f, 0.65f)
        val useEcho = eMix > 0.005f && ensureEchoBuffers()
        val useReverb = rMix > 0.005f && ensureReverbBuffers()
        val delaySamples = if (useEcho) {
            ((sampleRate * (echoTimeMs.coerceIn(80f, 950f) / 1000f)).toInt())
                .coerceIn(64, echoBufL!!.size - 1)
        } else 0
        val samplesPerHop = if (analyzeOn) ((sampleRate * hopMs) / 1000.0).toInt().coerceAtLeast(256) else 0

        val extraSamples = if ((useEcho || useReverb) && channelCount > 2) DoubleArray(channelCount) else null
        while (frames > 0) {
            var dryL = 0.0
            var dryR = 0.0
            var monoSum = 0.0
            for (ch in 0 until channelCount) {
                var x = readNextSample(inputBuffer, inputEncoding)
                if (analyzeOn) monoSum += x
                if (useLow) {
                    val y = lowB0 * x + lowZ1[ch]
                    lowZ1[ch] = lowB1 * x - lowA1 * y + lowZ2[ch]
                    lowZ2[ch] = lowB2 * x - lowA2 * y
                    x = y
                }
                if (useMid) {
                    val y = midB0 * x + midZ1[ch]
                    midZ1[ch] = midB1 * x - midA1 * y + midZ2[ch]
                    midZ2[ch] = midB2 * x - midA2 * y
                    x = y
                }
                if (useHigh) {
                    val y = highB0 * x + highZ1[ch]
                    highZ1[ch] = highB1 * x - highA1 * y + highZ2[ch]
                    highZ2[ch] = highB2 * x - highA2 * y
                    x = y
                }
                if (useHp) {
                    val y = hpB0 * x + hpZ1[ch]
                    hpZ1[ch] = hpB1 * x - hpA1 * y + hpZ2[ch]
                    hpZ2[ch] = hpB2 * x - hpA2 * y
                    x = y
                }
                if (useLp) {
                    val y = lpB0 * x + lpZ1[ch]
                    lpZ1[ch] = lpB1 * x - lpA1 * y + lpZ2[ch]
                    lpZ2[ch] = lpB2 * x - lpA2 * y
                    x = y
                }
                if (ch == 0) dryL = x
                else if (ch == 1) dryR = x
                else if (extraSamples != null) {
                    extraSamples[ch] = x
                }
                if (!useEcho && !useReverb) {
                    writeNextSample(out, outputEncoding, x)
                }
            }
            if (analyzeOn) {
                feedAnalysisSample((monoSum / channelCount).toFloat(), samplesPerHop)
            }
            if (useEcho || useReverb) {
                if (channelCount == 1) dryR = dryL
                var outL = dryL
                var outR = dryR
                if (useEcho) {
                    val bl = echoBufL!!
                    val br = echoBufR!!
                    var readIdx = echoWriteIdx - delaySamples
                    if (readIdx < 0) readIdx += bl.size
                    val delL = bl[readIdx].toDouble()
                    val delR = br[readIdx].toDouble()
                    // Subtle ping-pong cross-feed for wide DJ echo feel
                    bl[echoWriteIdx] = (dryL + delR * eFb).toFloat().coerceIn(-1.2f, 1.2f)
                    br[echoWriteIdx] = (dryR + delL * eFb).toFloat().coerceIn(-1.2f, 1.2f)
                    echoWriteIdx++
                    if (echoWriteIdx >= bl.size) echoWriteIdx = 0
                    outL += delL * eMix
                    outR += delR * eMix
                }
                if (useReverb) {
                    val r1L = revBuf1L!!; val r1R = revBuf1R!!
                    val r2L = revBuf2L!!; val r2R = revBuf2R!!
                    val d1L = r1L[revIdx1].toDouble(); val d1R = r1R[revIdx1].toDouble()
                    val d2L = r2L[revIdx2].toDouble(); val d2R = r2R[revIdx2].toDouble()
                    r1L[revIdx1] = (outL + d1R * 0.42).toFloat().coerceIn(-1.2f, 1.2f)
                    r1R[revIdx1] = (outR + d1L * 0.42).toFloat().coerceIn(-1.2f, 1.2f)
                    r2L[revIdx2] = (outL + d2R * 0.36).toFloat().coerceIn(-1.2f, 1.2f)
                    r2R[revIdx2] = (outR + d2L * 0.36).toFloat().coerceIn(-1.2f, 1.2f)
                    revIdx1++; if (revIdx1 >= r1L.size) revIdx1 = 0
                    revIdx2++; if (revIdx2 >= r2L.size) revIdx2 = 0
                    val wet = (d1L + d2L) * 0.5
                    val wetR = (d1R + d2R) * 0.5
                    outL = outL * (1.0 - rMix * 0.35) + wet * rMix
                    outR = outR * (1.0 - rMix * 0.35) + wetR * rMix
                }
                writeNextSample(out, outputEncoding, outL)
                if (channelCount >= 2) {
                    writeNextSample(out, outputEncoding, outR)
                }
                if (extraSamples != null) {
                    for (ch in 2 until channelCount) {
                        writeNextSample(out, outputEncoding, extraSamples[ch])
                    }
                }
            }
            frames--
        }
        // Copy any trailing partial byte only when byte layout matches
        if (sameEncoding) {
            while (inputBuffer.hasRemaining() && out.hasRemaining()) {
                out.put(inputBuffer.get())
            }
        }
        out.flip()
    }

    private fun sampleLiveMeterFast(buffer: ByteBuffer, sampleBytes: Int, frameBytes: Int, frames: Int) {
        if (frames <= 0 || frameBytes <= 0 || channelCount <= 0) return
        val start = buffer.position()
        val stride = max(1, frames / 32)
        var sumSq = 0.0
        var peak = 0f
        var count = 0
        var f = 0
        while (f < frames) {
            val off = start + f * frameBytes
            val l = readSampleAt(buffer, off, inputEncoding).toFloat()
            val s = if (channelCount >= 2) {
                val r = readSampleAt(buffer, off + sampleBytes, inputEncoding).toFloat()
                max(abs(l), abs(r))
            } else {
                abs(l)
            }
            sumSq += (s * s).toDouble()
            if (s > peak) peak = s
            count++
            f += stride
        }
        if (count > 0) {
            val rms = sqrt(sumSq / count).toFloat().coerceIn(0f, 1f)
            liveRms = liveRms * 0.45f + rms * 0.55f
            livePeak = max(peak.coerceIn(0f, 1f), livePeak * 0.72f)
        }
    }

    private fun feedAnalysisSample(mono: Float, samplesPerHop: Int) {
        if (bpmAnalysisEnabled) {
            val version = beatOriginVersion
            if (appliedBeatOriginVersion != version) {
                adaptiveEnvelope.reset()
                appliedBeatOriginVersion = version
            }
            adaptiveEnvelope.feed(mono, sampleRate, beatOriginMs)
        }
        hopSumSq += (mono * mono).toDouble()
        val a = abs(mono)
        if (a > livePeak) livePeak = a.coerceIn(0f, 1f)
        hopSampleCount++
        if (hopSampleCount < samplesPerHop) return
        val rms = sqrt(hopSumSq / hopSampleCount).toFloat()
        liveRms = liveRms * 0.4f + rms.coerceIn(0f, 1f) * 0.6f
        livePeak = max(rms.coerceIn(0f, 1f), livePeak * 0.72f)
        hopSumSq = 0.0
        hopSampleCount = 0
        totalAnalyzedMs += hopMs

        // Track running active song energy so soft fade-outs/quiet outro tails are caught reliably
        if (totalAnalyzedMs >= 15_000.0 && rms > 0.04f) {
            songBaselineRms = if (songBaselineRms <= 0f) rms else (songBaselineRms * 0.96f + rms * 0.04f)
        }
        val quietThreshold = max(0.015f, songBaselineRms * 0.24f)

        // Smart Intro/Outro silence detection (-37 dBFS ≈ 0.014) + low-energy fade-out tail
        if (rms < 0.014f) {
            silenceConsecutiveHops++
            lowEnergyConsecutiveHops++
            sustainedSoundHops = 0
            if (silenceConsecutiveHops >= 14) {
                trailingSilence = true
            }
            if (lowEnergyConsecutiveHops >= 22) {
                trailingLowEnergy = true
            }
        } else {
            silenceConsecutiveHops = 0
            trailingSilence = false
            if (totalAnalyzedMs >= 20_000.0 && songBaselineRms > 0.04f && rms < quietThreshold) {
                lowEnergyConsecutiveHops++
                if (lowEnergyConsecutiveHops >= 22) {
                    trailingLowEnergy = true
                }
            } else {
                lowEnergyConsecutiveHops = 0
                trailingLowEnergy = false
            }
            sustainedSoundHops++
            if (!introLocked && sustainedSoundHops >= 2) {
                val cueCandidate = (totalAnalyzedMs - (sustainedSoundHops * hopMs)).toLong()
                    .coerceIn(0L, 28_000L)
                if (cueCandidate >= 800L) {
                    detectedIntroCueMs = cueCandidate
                }
                introLocked = true
            }
        }
        if (!introLocked && totalAnalyzedMs > 30_000.0) {
            introLocked = true
        }

        // Optional rough BPM estimation via onset-flux autocorrelation over first 18 seconds
        if (bpmAnalysisEnabled && !bpmComputed && energyBinCount < maxBpmBins) {
            energyBins[energyBinCount++] = rms
            if (energyBinCount >= 120) {
                val bpm = estimateBpmFromEnvelope(energyBins, energyBinCount, hopMs.toFloat())
                if (bpm in 70f..175f) {
                    estimatedBpm = bpm
                    estimatedBeatPhaseMs = estimateBeatPhase(energyBins, energyBinCount, bpm, hopMs.toDouble())
                }
                if (energyBinCount >= maxBpmBins || bpm > 0f) {
                    bpmComputed = true
                }
            }
        }
    }

    private fun estimateBeatPhase(env: FloatArray, count: Int, bpm: Float, hop: Double): Long {
        val period = 60000.0 / bpm
        val bins = 32
        val scores = DoubleArray(bins)
        for (i in 1 until count) {
            val onset = max(0f, env[i] - env[i - 1]).toDouble()
            val phase = ((i * hop) % period / period * bins).toInt().coerceIn(0, bins - 1)
            scores[phase] += onset
        }
        val best = scores.indices.maxByOrNull { scores[it] } ?: return -1L
        return if (scores[best] > 0.0) (best * period / bins).toLong() else -1L
    }

    private fun estimateBpmFromEnvelope(env: FloatArray, count: Int, hopDurationMs: Float): Float {
        if (count < 60) return 0f
        // Positive first-order energy difference highlights drum kicks/onsets
        val onset = FloatArray(count)
        var maxOnset = 0f
        for (i in 1 until count) {
            val diff = max(0f, env[i] - env[i - 1])
            onset[i] = diff
            if (diff > maxOnset) maxOnset = diff
        }
        if (maxOnset < 0.01f) return 0f
        val minLag = max(3, (60_000f / (172f * hopDurationMs)).toInt())
        val maxLag = min(count / 2, (60_000f / (72f * hopDurationMs)).toInt())
        if (minLag >= maxLag) return 0f

        var bestLag = -1
        var bestScore = 0f
        for (lag in minLag..maxLag) {
            var corr = 0f
            val limit = count - lag
            for (i in 1 until limit) {
                corr += onset[i] * onset[i + lag]
            }
            val norm = corr / max(1, limit)
            if (norm > bestScore) {
                bestScore = norm
                bestLag = lag
            }
        }
        if (bestLag <= 0 || bestScore <= 0f) return 0f
        return (60_000f / (bestLag * hopDurationMs)).coerceIn(72f, 172f)
    }
}

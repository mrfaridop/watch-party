package com.watchparty.app.core.voice

import android.os.SystemClock
import io.agora.rtc2.Constants

enum class VoiceQualityTier(
    val agoraProfile: Int,
    val label: String,
    val approxKbps: Int,
) {
    SAVER(Constants.AUDIO_PROFILE_SPEECH_STANDARD, "Saver", 18),
    BALANCED(Constants.AUDIO_PROFILE_MUSIC_STANDARD, "HD", 48),
    STUDIO(Constants.AUDIO_PROFILE_MUSIC_HIGH_QUALITY, "Studio", 96),
}

/**
 * Pure network-speed/quality-driven audio profile controller (agnostic to Wi-Fi vs SIM data).
 * Uses Agora's live measured TX/RX quality, RTT (lastmileDelay), and packet loss rate
 * with asymmetric hysteresis: fast downgrade on drops, slow upgrade once stable.
 */
class AdaptiveVoiceQualityController(
    initialTier: VoiceQualityTier = VoiceQualityTier.SAVER,
) {
    @Volatile
    var currentTier: VoiceQualityTier = initialTier
        private set

    private var lastChangeElapsedMs: Long = 0L
    private var lastEvaluateElapsedMs: Long = 0L
    private var strongStreak: Int = 0
    private var weakStreak: Int = 0
    private var lastTxQuality: Int = Constants.QUALITY_UNKNOWN
    private var lastRxQuality: Int = Constants.QUALITY_UNKNOWN
    private var lastRttMs: Int = 0
    private var lastLossPct: Int = 0

    companion object {
        private const val MIN_SWITCH_COOLDOWN_MS = 12_000L
        private const val MIN_EVALUATE_INTERVAL_MS = 1_500L
        private const val UPGRADE_REQUIRED_STREAK = 4
        private const val DOWNGRADE_REQUIRED_STREAK = 2
    }

    fun reset(tier: VoiceQualityTier = VoiceQualityTier.SAVER) {
        currentTier = tier
        lastChangeElapsedMs = SystemClock.elapsedRealtime()
        lastEvaluateElapsedMs = 0L
        strongStreak = 0
        weakStreak = 0
        lastTxQuality = Constants.QUALITY_UNKNOWN
        lastRxQuality = Constants.QUALITY_UNKNOWN
        lastRttMs = 0
        lastLossPct = 0
    }

    /** Feed Agora onNetworkQuality(uid=0, txQuality, rxQuality). Returns new tier if switch is recommended. */
    fun onNetworkQuality(txQuality: Int, rxQuality: Int): VoiceQualityTier? {
        if (txQuality in 1..6) lastTxQuality = txQuality
        if (rxQuality in 1..6) lastRxQuality = rxQuality
        return evaluate()
    }

    /** Feed Agora onRtcStats(lastmileDelay, txPacketLossRate, rxPacketLossRate). Returns new tier if switch is recommended. */
    fun onRtcStats(rttMs: Int, txLossPct: Int, rxLossPct: Int): VoiceQualityTier? {
        lastRttMs = if (rttMs > 0) rttMs else 0
        val maxLoss = maxOf(txLossPct, rxLossPct).coerceIn(0, 100)
        lastLossPct = maxLoss
        return evaluate()
    }

    private fun evaluate(): VoiceQualityTier? {
        val worstQ = maxOf(
            if (lastTxQuality in 1..6) lastTxQuality else 0,
            if (lastRxQuality in 1..6) lastRxQuality else 0,
        )
        val rtt = lastRttMs
        val loss = lastLossPct

        // Severe drop: downgrade to SAVER immediately if currently higher.
        val severe = (worstQ >= Constants.QUALITY_BAD) || loss >= 8 || rtt >= 450
        if (severe) {
            strongStreak = 0
            weakStreak++
            if (currentTier != VoiceQualityTier.SAVER) {
                return applyTier(VoiceQualityTier.SAVER)
            }
            return null
        }

        // Prevent onNetworkQuality + onRtcStats from double-counting the same telemetry tick.
        val now = SystemClock.elapsedRealtime()
        if (lastEvaluateElapsedMs > 0L && (now - lastEvaluateElapsedMs) < MIN_EVALUATE_INTERVAL_MS) {
            return null
        }
        lastEvaluateElapsedMs = now

        // Noticeable congestion: step down cleanly after 2 weak readings.
        val weak = (worstQ == Constants.QUALITY_POOR) || loss >= 5 || rtt >= 280
        if (weak) {
            strongStreak = 0
            weakStreak++
            if (weakStreak >= DOWNGRADE_REQUIRED_STREAK) {
                val target = when (currentTier) {
                    VoiceQualityTier.STUDIO -> VoiceQualityTier.BALANCED
                    VoiceQualityTier.BALANCED -> VoiceQualityTier.SAVER
                    VoiceQualityTier.SAVER -> VoiceQualityTier.SAVER
                }
                if (target != currentTier && cooldownElapsed()) {
                    return applyTier(target)
                }
            }
            return null
        }

        // Good enough to leave SAVER -> BALANCED.
        val good = (worstQ in 1..Constants.QUALITY_GOOD) && loss <= 3 && (rtt == 0 || rtt <= 220)
        // Excellent network: require a real RTT sample (1..120 ms) before upgrading to STUDIO (96 kbps).
        val excellent = (worstQ == Constants.QUALITY_EXCELLENT) && loss <= 1 && (rtt in 1..120)

        weakStreak = 0
        if (currentTier == VoiceQualityTier.SAVER && good) {
            strongStreak++
            if (strongStreak >= UPGRADE_REQUIRED_STREAK && cooldownElapsed()) {
                return applyTier(VoiceQualityTier.BALANCED)
            }
        } else if (currentTier == VoiceQualityTier.BALANCED && excellent) {
            strongStreak++
            if (strongStreak >= UPGRADE_REQUIRED_STREAK && cooldownElapsed()) {
                return applyTier(VoiceQualityTier.STUDIO)
            }
        } else {
            strongStreak = 0
        }
        return null
    }

    private fun cooldownElapsed(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return lastChangeElapsedMs == 0L || (now - lastChangeElapsedMs) >= MIN_SWITCH_COOLDOWN_MS
    }

    private fun applyTier(next: VoiceQualityTier): VoiceQualityTier {
        currentTier = next
        lastChangeElapsedMs = SystemClock.elapsedRealtime()
        strongStreak = 0
        weakStreak = 0
        return next
    }
}

package com.watchparty.app

import kotlin.math.abs

/**
 * Pure deterministic Micro-Speed Sync math (Google Cast / YouTube Watch Together style).
 * Eliminates audible seek stutters for small network drift (180ms–1500ms) by gently
 * nudging playback speed (0.92x–1.08x) with preserved pitch until phones lock together.
 */
object MicroSyncMath {

    enum class SyncAction {
        IN_SYNC,
        MICRO_SPEED,
        HARD_SEEK,
    }

    data class SyncDecision(
        val action: SyncAction,
        val speedMultiplier: Float,
        val driftMs: Long,
    )

    const val IN_SYNC_TOLERANCE_MS = 180L
    const val HARD_SEEK_THRESHOLD_MS = 1_500L

    /**
     * @param localPosSec Current ExoPlayer playback position in seconds.
     * @param targetPosSec Expected synced room position in seconds.
     * Positive [driftMs] means local playback is AHEAD of target (need to slow down slightly).
     * Negative [driftMs] means local playback is BEHIND target (need to speed up slightly).
     */
    fun evaluate(localPosSec: Double, targetPosSec: Double): SyncDecision {
        if (!localPosSec.isFinite() || !targetPosSec.isFinite()) {
            return SyncDecision(SyncAction.IN_SYNC, 1.0f, 0L)
        }
        val driftMs = ((localPosSec - targetPosSec) * 1000.0).toLong()
        val absDrift = abs(driftMs)
        return when {
            absDrift < IN_SYNC_TOLERANCE_MS -> SyncDecision(
                action = SyncAction.IN_SYNC,
                speedMultiplier = 1.0f,
                driftMs = driftMs,
            )
            absDrift <= HARD_SEEK_THRESHOLD_MS -> {
                // Smooth proportional ramp: 180ms -> ±2.5%, 600ms -> ±4.5%, 1500ms -> ±8.0%
                val frac = ((absDrift - IN_SYNC_TOLERANCE_MS).toFloat() /
                    (HARD_SEEK_THRESHOLD_MS - IN_SYNC_TOLERANCE_MS).toFloat()).coerceIn(0f, 1f)
                val delta = 0.025f + frac * 0.055f
                val mult = if (driftMs > 0L) {
                    (1.0f - delta).coerceIn(0.92f, 0.975f)
                } else {
                    (1.0f + delta).coerceIn(1.025f, 1.08f)
                }
                SyncDecision(
                    action = SyncAction.MICRO_SPEED,
                    speedMultiplier = mult,
                    driftMs = driftMs,
                )
            }
            else -> SyncDecision(
                action = SyncAction.HARD_SEEK,
                speedMultiplier = 1.0f,
                driftMs = driftMs,
            )
        }
    }
}

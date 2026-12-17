package com.watchparty.app.core.calling

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/**
 * Lightweight, safe tone helper for call ringback, connected chime, and call-end feedback.
 */
object CallTonePlayer {
    private val main = Handler(Looper.getMainLooper())

    private fun playTone(toneType: Int, durationMs: Int, volume: Int = 55) {
        Thread {
            var gen: ToneGenerator? = null
            try {
                gen = ToneGenerator(AudioManager.STREAM_VOICE_CALL, volume.coerceIn(10, 90))
                gen.startTone(toneType, durationMs)
                Thread.sleep(durationMs + 80L)
            } catch (_: Throwable) {
            } finally {
                try {
                    gen?.release()
                } catch (_: Throwable) {
                }
            }
        }.start()
    }

    fun playConnectedTone() {
        main.post { playTone(ToneGenerator.TONE_PROP_ACK, 180, 50) }
    }

    fun playEndTone() {
        main.post { playTone(ToneGenerator.TONE_PROP_BEEP2, 260, 48) }
    }

    fun playRingbackBeep() {
        main.post { playTone(ToneGenerator.TONE_SUP_RINGTONE, 420, 35) }
    }
}

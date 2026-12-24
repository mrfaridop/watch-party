package com.watchparty.app.core.voice

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

data class RecordedVoiceNote(
    val filePath: String,
    val durationSec: Int,
)

/**
 * Local AAC/M4A voice note recorder & player with live amplitude waveform polling
 * and 1x / 1.5x / 2x playback speed control.
 */
class VoiceNoteEngine(private val context: Context) {

    private val appCtx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null
    private var recordStartMs = 0L

    var onAutoStop: ((RecordedVoiceNote?) -> Unit)? = null

    private var player: MediaPlayer? = null

    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    private val _recordingElapsedSec = MutableStateFlow(0)
    val recordingElapsedSec: StateFlow<Int> = _recordingElapsedSec.asStateFlow()

    private val _liveAmplitude = MutableStateFlow(0f)
    val liveAmplitude: StateFlow<Float> = _liveAmplitude.asStateFlow()

    private val _playingPath = MutableStateFlow<String?>(null)
    val playingPath: StateFlow<String?> = _playingPath.asStateFlow()

    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val recordTicker = object : Runnable {
        override fun run() {
            val rec = recorder ?: return
            val sec = ((System.currentTimeMillis() - recordStartMs) / 1000L).toInt().coerceAtLeast(0)
            _recordingElapsedSec.value = sec
            val amp = try {
                (rec.maxAmplitude / 32767f).coerceIn(0f, 1f)
            } catch (_: Throwable) {
                0f
            }
            _liveAmplitude.value = amp
            if (sec >= 180) {
                val recorded = stopRecording(save = true)
                onAutoStop?.invoke(recorded)
                return
            }
            main.postDelayed(this, 100L)
        }
    }

    private val playTicker = object : Runnable {
        override fun run() {
            val mp = player ?: return
            try {
                if (mp.isPlaying) {
                    val dur = mp.duration.coerceAtLeast(1)
                    _playbackProgress.value = (mp.currentPosition.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                    main.postDelayed(this, 80L)
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun startRecording(): Boolean {
        if (_recording.value) return false
        stopPlayback()
        val dir = File(appCtx.filesDir, "voice_notes").apply { mkdirs() }
        val file = File(dir, "vn_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.m4a")
        return try {
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(appCtx)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder = rec
            currentFile = file
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(64_000)
            rec.setAudioSamplingRate(32_000)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
            recordStartMs = android.os.SystemClock.elapsedRealtime()
            _recordingElapsedSec.value = 0
            _liveAmplitude.value = 0f
            _recording.value = true
            main.postDelayed(recordTicker, 100L)
            true
        } catch (_: Throwable) {
            cleanupRecorder(deleteFile = true)
            false
        }
    }

    fun stopRecording(save: Boolean): RecordedVoiceNote? {
        if (!_recording.value) return null
        main.removeCallbacks(recordTicker)
        val elapsedMs = (android.os.SystemClock.elapsedRealtime() - recordStartMs).coerceAtLeast(0L)
        val file = currentFile
        val rec = recorder
        recorder = null
        currentFile = null
        _recording.value = false
        _liveAmplitude.value = 0f
        _recordingElapsedSec.value = 0

        try {
            rec?.stop()
        } catch (_: Throwable) {
            try {
                rec?.release()
            } catch (_: Throwable) {
            }
            file?.delete()
            return null
        }
        try {
            rec?.release()
        } catch (_: Throwable) {
        }
        if (!save || file == null || !file.exists() || file.length() < 1024L || elapsedMs < 500L) {
            file?.delete()
            return null
        }
        val sec = ((elapsedMs + 499L) / 1000L).toInt().coerceAtLeast(1)
        return RecordedVoiceNote(filePath = file.absolutePath, durationSec = sec)
    }

    private fun cleanupRecorder(deleteFile: Boolean) {
        main.removeCallbacks(recordTicker)
        try {
            recorder?.release()
        } catch (_: Throwable) {
        }
        recorder = null
        if (deleteFile) {
            currentFile?.delete()
        }
        currentFile = null
        _recording.value = false
        _liveAmplitude.value = 0f
        _recordingElapsedSec.value = 0
    }

    fun togglePlayback(filePath: String) {
        if (_playingPath.value == filePath) {
            stopPlayback()
            return
        }
        stopPlayback()
        val f = File(filePath)
        if (!f.exists() || !f.canRead()) return
        try {
            val mp = MediaPlayer().apply {
                setDataSource(filePath)
                prepare()
                playbackParams = PlaybackParams().setSpeed(_playbackSpeed.value)
                setOnCompletionListener {
                    stopPlayback()
                }
                start()
            }
            player = mp
            _playingPath.value = filePath
            _playbackProgress.value = 0f
            main.postDelayed(playTicker, 80L)
        } catch (_: Throwable) {
            stopPlayback()
        }
    }

    fun cycleSpeed(): Float {
        val next = when (_playbackSpeed.value) {
            1f -> 1.5f
            1.5f -> 2f
            else -> 1f
        }
        _playbackSpeed.value = next
        try {
            val mp = player
            if (mp != null && mp.isPlaying) {
                mp.playbackParams = PlaybackParams().setSpeed(next)
            }
        } catch (_: Throwable) {
        }
        return next
    }

    fun stopPlayback() {
        main.removeCallbacks(playTicker)
        try {
            player?.stop()
        } catch (_: Throwable) {
        }
        try {
            player?.release()
        } catch (_: Throwable) {
        }
        player = null
        _playingPath.value = null
        _playbackProgress.value = 0f
    }

    fun release() {
        cleanupRecorder(deleteFile = true)
        stopPlayback()
        main.removeCallbacksAndMessages(null)
    }
}

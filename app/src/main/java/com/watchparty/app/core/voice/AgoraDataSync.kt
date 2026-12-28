package com.watchparty.app.core.voice

import com.watchparty.app.CrossfadeMode
import com.watchparty.app.DjMixStyle
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Compact JSON wire packets transmitted over Agora RTC `DataStream` (~30–60 ms P2P relay)
 * while 2+ room members have Voice active, with automatic Firestore fallback otherwise.
 *
 * Strictly bounded below Agora's 1 KB single-packet limit (`MAX_PACKET_BYTES = 960`).
 */
sealed interface AgoraDataPacket {
    data class Cmd(
        val action: String,
        val videoId: String,
        val position: Double,
        val playing: Boolean,
        val seq: Long,
        val by: String,
        val queue: List<String>? = null,
    ) : AgoraDataPacket

    data class Queue(
        val queue: List<String>,
        val seq: Long,
        val by: String,
    ) : AgoraDataPacket

    data class Volume(
        val volume: Float,
        val finalWrite: Boolean,
        val seq: Long,
        val by: String,
    ) : AgoraDataPacket

    data class Crossfade(
        val mode: Int,
        val seconds: Int,
        val style: Int,
        val seq: Long,
        val by: String,
    ) : AgoraDataPacket

    data class AudioPrefs(
        val autoDuck: Boolean,
        val volumeNorm: Boolean,
        val bluetoothMic: Boolean,
        val seq: Long,
        val by: String,
    ) : AgoraDataPacket

    data class Reaction(
        val id: String,
        val emoji: String,
        val name: String,
        val by: String,
    ) : AgoraDataPacket

    data class Typing(
        val isTyping: Boolean,
        val by: String,
    ) : AgoraDataPacket

    data class Dj(
        val op: String,
        val videoId: String,
        val isSpotify: Boolean,
        val style: Int,
        val pos: Float = 0f,
        val cueOn: Boolean = false,
        val gliding: Boolean = false,
        val seq: Long,
        val by: String,
    ) : AgoraDataPacket

    data class VoiceQuality(
        val mode: String,
        val by: String,
    ) : AgoraDataPacket

    data class VoiceEq(
        val enabled: Boolean,
        val by: String,
    ) : AgoraDataPacket

    data class VoiceLab(
        val ains: Boolean,
        val raw: Boolean,
        val chatroom: Boolean,
        val micGainPercent: Int,
        val aec: Boolean,
        val agc: Boolean,
        val by: String,
    ) : AgoraDataPacket
}

object AgoraDataSyncCodec {
    const val MAX_PACKET_BYTES = 960

    fun encodeCmd(
        action: String,
        videoId: String,
        position: Double,
        playing: Boolean,
        seq: Long,
        by: String,
        queue: List<String>? = null,
    ): String {
        val safePos = if (position.isFinite() && position >= 0.0) {
            (position * 100.0).roundToInt() / 100.0
        } else {
            0.0
        }
        val base = JSONObject().apply {
            put("t", "cmd")
            put("a", action.take(12))
            if (videoId.isNotBlank()) put("vid", videoId.take(32))
            put("p", safePos)
            put("pl", playing)
            put("seq", seq)
            put("by", by)
        }
        if (queue != null) {
            val withQueue = JSONObject(base.toString()).apply {
                put("q", JSONArray().apply { queue.forEach { put(it.take(32)) } })
            }
            val encodedWithQueue = withQueue.toString()
            if (encodedWithQueue.toByteArray(Charsets.UTF_8).size <= MAX_PACKET_BYTES) {
                return encodedWithQueue
            }
        }
        return base.toString()
    }

    fun encodeQueue(
        queue: List<String>,
        seq: Long,
        by: String,
    ): String? {
        val obj = JSONObject().apply {
            put("t", "q")
            put("q", JSONArray().apply { queue.forEach { put(it.take(32)) } })
            put("seq", seq)
            put("by", by)
        }
        val encoded = obj.toString()
        return if (encoded.toByteArray(Charsets.UTF_8).size <= MAX_PACKET_BYTES) encoded else null
    }

    fun encodeVolume(
        volume: Float,
        finalWrite: Boolean,
        seq: Long,
        by: String,
    ): String {
        val clamped = ((volume.coerceIn(0f, 1f) * 100f).roundToInt() / 100.0)
        return JSONObject().apply {
            put("t", "vol")
            put("v", clamped)
            if (finalWrite) put("fin", 1)
            put("seq", seq)
            put("by", by)
        }.toString()
    }

    fun encodeCrossfade(
        mode: Int,
        seconds: Int,
        style: Int,
        seq: Long,
        by: String,
    ): String = JSONObject().apply {
        put("t", "cf")
        put("m", CrossfadeMode.coerce(mode))
        put("s", CrossfadeMode.clampSeconds(seconds))
        put("st", DjMixStyle.coerce(style))
        put("seq", seq)
        put("by", by)
    }.toString()

    fun encodeAudioPrefs(
        autoDuck: Boolean,
        volumeNorm: Boolean,
        bluetoothMic: Boolean,
        seq: Long,
        by: String,
    ): String = JSONObject().apply {
        put("t", "ap")
        put("ad", if (autoDuck) 1 else 0)
        put("vn", if (volumeNorm) 1 else 0)
        put("bm", if (bluetoothMic) 1 else 0)
        put("seq", seq)
        put("by", by)
    }.toString()

    fun encodeReaction(
        id: String,
        emoji: String,
        name: String,
        by: String,
    ): String = JSONObject().apply {
        put("t", "react")
        put("id", id.take(32))
        put("e", emoji.take(16))
        put("n", name.take(24))
        put("by", by)
    }.toString()

    fun encodeTyping(
        isTyping: Boolean,
        by: String,
    ): String = JSONObject().apply {
        put("t", "typ")
        put("on", if (isTyping) 1 else 0)
        put("by", by)
    }.toString()

    fun encodeDj(
        op: String,
        videoId: String,
        isSpotify: Boolean,
        style: Int,
        pos: Float = 0f,
        cueOn: Boolean = false,
        gliding: Boolean = false,
        seq: Long,
        by: String,
    ): String {
        val posPct = (pos.coerceIn(0f, 1f) * 100f).roundToInt().coerceIn(0, 100)
        return JSONObject().apply {
            put("t", "dj")
            put("op", op.take(12))
            if (videoId.isNotBlank()) put("vid", videoId.take(32))
            if (isSpotify) put("sp", 1)
            put("st", DjMixStyle.coerce(style))
            if (op == "pos") put("p", posPct)
            if (op == "cue") put("on", if (cueOn) 1 else 0)
            if (gliding) put("g", 1)
            put("seq", seq)
            put("by", by)
        }.toString()
    }

    fun encodeVoiceQuality(
        mode: String,
        by: String,
    ): String {
        val clean = when (mode.trim().lowercase()) {
            "saver", "hd", "studio" -> mode.trim().lowercase()
            else -> "auto"
        }
        return JSONObject().apply {
            put("t", "vq")
            put("m", clean)
            put("by", by)
        }.toString()
    }

    fun encodeVoiceEq(
        enabled: Boolean,
        by: String,
    ): String = JSONObject().apply {
        put("t", "veq")
        put("on", if (enabled) 1 else 0)
        put("by", by)
    }.toString()

    fun encodeVoiceLab(
        ains: Boolean,
        raw: Boolean,
        chatroom: Boolean,
        micGainPercent: Int,
        aec: Boolean,
        agc: Boolean,
        by: String,
    ): String = JSONObject().apply {
        put("t", "vl")
        put("ai", if (ains && !raw) 1 else 0)
        put("rw", if (raw) 1 else 0)
        put("ch", if (chatroom) 1 else 0)
        put("gn", micGainPercent.coerceIn(50, 200))
        put("ae", if (raw) 0 else if (aec) 1 else 0)
        put("ag", if (agc) 1 else 0)
        put("by", by)
    }.toString()

    fun decode(raw: String, localClientId: String): AgoraDataPacket? {
        if (raw.isBlank() || raw.length > 2048) return null
        return try {
            val obj = JSONObject(raw)
            val by = obj.optString("by", "").trim()
            if (by.isBlank() || by == localClientId) return null

            when (obj.optString("t", "")) {
                "cmd" -> {
                    val action = obj.optString("a", "").trim()
                    if (action.isBlank() || action == "init") return null
                    val vid = obj.optString("vid", "").trim().take(32)
                    val pos = obj.optDouble("p", 0.0).let { if (it.isFinite() && it >= 0.0) it else 0.0 }
                    val playing = obj.optBoolean("pl", false)
                    val seq = obj.optLong("seq", 0L)
                    if (seq <= 0L) return null
                    val queueArr = obj.optJSONArray("q")
                    val queue = if (queueArr != null) parseQueueArray(queueArr) else null
                    AgoraDataPacket.Cmd(
                        action = action,
                        videoId = vid,
                        position = pos,
                        playing = playing,
                        seq = seq,
                        by = by,
                        queue = queue,
                    )
                }

                "q" -> {
                    val seq = obj.optLong("seq", 0L)
                    val queueArr = obj.optJSONArray("q") ?: return null
                    if (seq <= 0L) return null
                    AgoraDataPacket.Queue(
                        queue = parseQueueArray(queueArr),
                        seq = seq,
                        by = by,
                    )
                }

                "vol" -> {
                    val seq = obj.optLong("seq", 0L)
                    if (seq <= 0L) return null
                    val vol = obj.optDouble("v", 1.0).toFloat()
                        .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }
                    val fin = obj.optInt("fin", 0) == 1
                    AgoraDataPacket.Volume(
                        volume = vol,
                        finalWrite = fin,
                        seq = seq,
                        by = by,
                    )
                }

                "cf" -> {
                    val seq = obj.optLong("seq", 0L)
                    if (seq <= 0L) return null
                    AgoraDataPacket.Crossfade(
                        mode = CrossfadeMode.coerce(obj.optInt("m", CrossfadeMode.AUTOMATIC)),
                        seconds = CrossfadeMode.clampSeconds(obj.optInt("s", CrossfadeMode.DEFAULT_MANUAL_SECONDS)),
                        style = DjMixStyle.coerce(obj.optInt("st", DjMixStyle.BASS_SWAP)),
                        seq = seq,
                        by = by,
                    )
                }

                "ap" -> {
                    val seq = obj.optLong("seq", 0L)
                    if (seq <= 0L) return null
                    AgoraDataPacket.AudioPrefs(
                        autoDuck = obj.optInt("ad", 0) == 1,
                        volumeNorm = obj.optInt("vn", 0) == 1,
                        bluetoothMic = obj.optInt("bm", 1) == 1,
                        seq = seq,
                        by = by,
                    )
                }

                "react" -> {
                    val id = obj.optString("id", "").trim().take(32)
                    val emoji = obj.optString("e", "").trim().take(16)
                    if (id.isBlank() || emoji.isBlank()) return null
                    val name = obj.optString("n", "Friend").trim().ifBlank { "Friend" }.take(24)
                    AgoraDataPacket.Reaction(
                        id = id,
                        emoji = emoji,
                        name = name,
                        by = by,
                    )
                }

                "typ" -> AgoraDataPacket.Typing(
                    isTyping = obj.optInt("on", 0) == 1,
                    by = by,
                )

                "vq" -> {
                    val m = when (obj.optString("m", "auto").trim().lowercase()) {
                        "saver", "hd", "studio" -> obj.optString("m", "auto").trim().lowercase()
                        else -> "auto"
                    }
                    AgoraDataPacket.VoiceQuality(
                        mode = m,
                        by = by,
                    )
                }

                "veq" -> AgoraDataPacket.VoiceEq(
                    enabled = obj.optInt("on", 0) == 1,
                    by = by,
                )

                "vl" -> {
                    val raw = obj.optInt("rw", 0) == 1
                    val ains = !raw && obj.optInt("ai", 0) == 1
                    AgoraDataPacket.VoiceLab(
                        ains = ains,
                        raw = raw,
                        chatroom = obj.optInt("ch", 0) == 1,
                        micGainPercent = obj.optInt("gn", 100).coerceIn(50, 200),
                        aec = if (raw) false else obj.optInt("ae", 1) == 1,
                        agc = obj.optInt("ag", 1) == 1,
                        by = by,
                    )
                }

                "dj" -> {
                    val op = obj.optString("op", "").trim()
                    val seq = obj.optLong("seq", 0L)
                    if (op.isBlank() || seq <= 0L) return null
                    val vid = obj.optString("vid", "").trim().take(32)
                    val sp = obj.optInt("sp", 0) == 1
                    val style = DjMixStyle.coerce(obj.optInt("st", DjMixStyle.BASS_SWAP))
                    val pos = (obj.optInt("p", 0).coerceIn(0, 100) / 100f)
                    val cueOn = obj.optInt("on", 0) == 1
                    val gliding = obj.optInt("g", 0) == 1
                    AgoraDataPacket.Dj(
                        op = op,
                        videoId = vid,
                        isSpotify = sp,
                        style = style,
                        pos = pos,
                        cueOn = cueOn,
                        gliding = gliding,
                        seq = seq,
                        by = by,
                    )
                }

                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseQueueArray(arr: JSONArray): List<String> {
        val out = ArrayList<String>(arr.length().coerceAtMost(50))
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim().take(32)
            if (s.isNotEmpty() && seen.add(s)) {
                out.add(s)
                if (out.size >= 50) break
            }
        }
        return out
    }
}

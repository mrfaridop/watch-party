package com.watchparty.app

import android.os.Handler
import android.os.Looper
import org.json.JSONObject

data class Peer(
    val id: String,
    val name: String,
    val lastSeen: Long,
)

data class ChatMsg(
    val id: String,
    val name: String,
    val text: String,
    val ts: Long,
    val mine: Boolean,
)

sealed interface PlayerCmd {
    data class Load(val videoId: String, val by: String) : PlayerCmd
    data class Play(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Pause(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Seek(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Sync(
        val videoId: String,
        val t: Double,
        val playing: Boolean,
        val ts: Long,
        val by: String,
        /** Set by the VM when this heartbeat introduced a video we didn't have. */
        val newVideo: Boolean = false,
    ) : PlayerCmd
}

/**
 * One room connection over the public MQTT broker.
 *
 * Topics:
 *   watchparty/v1/<ROOM>/ev       -> chat + player commands (QoS 0)
 *   watchparty/v1/<ROOM>/p/<id>   -> retained presence + Last-Will offline
 *
 * The app is private (2 users) so a random 6-char room code is enough to keep
 * the topic out of sight; there is no account or paid service involved.
 */
class RoomClient(
    private val roomCode: String,
    private val clientId: String,
    private val displayName: String,
    private val onPeers: (List<Peer>) -> Unit,
    private val onChat: (ChatMsg) -> Unit,
    private val onPlayer: (PlayerCmd) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onPeerJoined: (String) -> Unit = {},
) {
    private val base = "watchparty/v1/${roomCode.uppercase()}"
    private val evTopic = "$base/ev"
    private val presenceTopic = "$base/p/$clientId"
    private val peers = LinkedHashMap<String, Peer>()
    private val main = Handler(Looper.getMainLooper())

    private data class OutEvent(
        val topic: String,
        val payload: String,
        val retain: Boolean,
        val at: Long,
    )

    // MQTT is QoS 0, and the socket may still be connecting when the user hits
    // Load/Play. Keep recent events and flush them as soon as CONNACK arrives.
    private val outbox = java.util.ArrayDeque<OutEvent>()

    @Volatile
    private var mqtt: MqttMini? = null

    @Volatile
    private var running = false

    private val presenceTick = object : Runnable {
        override fun run() {
            if (!running) return
            publishPresence(true)
            prune()
            main.postDelayed(this, 20_000L)
        }
    }

    fun start() {
        if (running) return
        running = true

        val will = JSONObject().apply {
            put("v", 1)
            put("type", "presence")
            put("from", clientId)
            put("name", displayName)
            put("online", false)
            put("ts", System.currentTimeMillis())
        }.toString()

        lateinit var m: MqttMini
        val listener = object : MqttMini.Listener {
            override fun onConnected() {
                m.subscribe("$base/#")
                flushOutbox()
                publishPresence(true)
                sendEvent("join", JSONObject().put("name", displayName))
                main.post { onStatus("Connected") }
                main.removeCallbacks(presenceTick)
                main.post(presenceTick)

                // Ask whoever is already in the room to resend video + position.
                // Send twice because the first one may race our SUBSCRIBE.
                main.postDelayed({ if (running) sendEvent("syncreq") }, 800L)
                main.postDelayed({ if (running) sendEvent("syncreq") }, 2_600L)
            }

            override fun onMessage(topic: String, payload: String, retained: Boolean) {
                handle(payload)
            }

            override fun onDisconnected(reason: String) {
                main.post { onStatus("Reconnecting…") }
            }
        }

        // Pick the broker from the room code. If each phone independently
        // fell back to a different broker, both would show "Connected" but
        // never receive each other's events.
        val hosts = arrayOf("broker.emqx.io", "broker.hivemq.com")
        val broker = hosts[Math.floorMod(roomCode.uppercase().hashCode(), hosts.size)]

        m = MqttMini(
            arrayOf(broker),
            1883,
            "wp-${clientId.take(12)}",
            presenceTopic,
            will,
            listener,
        )
        mqtt = m
        m.start()
    }

    fun stop() {
        running = false
        main.removeCallbacks(presenceTick)
        synchronized(outbox) { outbox.clear() }
        try {
            publishPresence(false)
        } catch (_: Throwable) {
        }
        try {
            mqtt?.stop()
        } catch (_: Throwable) {
        }
        mqtt = null
    }

    fun sendChat(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val ts = System.currentTimeMillis()
        val local = ChatMsg("me-$ts-${System.nanoTime()}", displayName, trimmed, ts, true)
        main.post { onChat(local) }
        sendEvent("chat", JSONObject().put("text", trimmed))
    }

    fun sendLoad(videoId: String) {
        sendEvent("load", JSONObject().put("vid", videoId))
    }

    fun sendPlay(t: Double) {
        sendEvent("play", JSONObject().put("t", t))
    }

    fun sendPause(t: Double) {
        sendEvent("pause", JSONObject().put("t", t))
    }

    fun sendSeek(t: Double) {
        sendEvent("seek", JSONObject().put("t", t))
    }

    /** Lightweight heartbeat so a lost play/pause/seek fixes itself. */
    fun sendSync(videoId: String, t: Double, playing: Boolean) {
        if (videoId.isBlank()) return
        sendEvent(
            "state",
            JSONObject()
                .put("vid", videoId)
                .put("t", t)
                .put("playing", playing),
        )
    }

    /** Sends the current room state to a peer who just joined. */
    fun sendState(videoId: String, t: Double, playing: Boolean) {
        if (videoId.isBlank()) return
        sendEvent("load", JSONObject().put("vid", videoId))
        sendEvent(if (playing) "play" else "pause", JSONObject().put("t", t))
        sendSync(videoId, t, playing)
    }

    private fun handle(payload: String) {
        val o = try {
            JSONObject(payload)
        } catch (_: Throwable) {
            return
        }
        val type = o.optString("type")
        val from = o.optString("from")
        if (from.isBlank() || from == clientId) return

        val name = o.optString("name", "Guest")
        val ts = o.optLong("ts", System.currentTimeMillis())

        when (type) {
            "presence" -> {
                val online = o.optBoolean("online", true)
                synchronized(peers) {
                    if (online) {
                        peers[from] = Peer(from, name, System.currentTimeMillis())
                    } else {
                        peers.remove(from)
                    }
                }
                emitPeers()
            }

            "join", "ping", "syncreq" -> {
                synchronized(peers) {
                    peers[from] = Peer(from, name, System.currentTimeMillis())
                }
                emitPeers()
                if (type == "join") {
                    // Make sure the newcomer gets our retained presence too.
                    publishPresence(true)
                    sendEvent("ping", JSONObject().put("name", displayName))
                }
                // Both join and syncreq ask us for the current video state.
                if (type != "ping") main.post { onPeerJoined(from) }
            }

            "chat" -> {
                val text = o.optString("text")
                if (text.isNotBlank()) {
                    val msg = ChatMsg("$from-$ts-${System.nanoTime()}", name, text, ts, false)
                    main.post { onChat(msg) }
                }
            }

            "load" -> {
                val vid = o.optString("vid")
                if (vid.isNotBlank()) {
                    main.post { onPlayer(PlayerCmd.Load(vid, from)) }
                }
            }

            "play" -> main.post { onPlayer(PlayerCmd.Play(o.optDouble("t", 0.0), ts, from)) }
            "pause" -> main.post { onPlayer(PlayerCmd.Pause(o.optDouble("t", 0.0), ts, from)) }
            "seek" -> main.post { onPlayer(PlayerCmd.Seek(o.optDouble("t", 0.0), ts, from)) }

            "state" -> {
                val vid = o.optString("vid")
                if (vid.isNotBlank()) {
                    main.post {
                        onPlayer(
                            PlayerCmd.Sync(
                                videoId = vid,
                                t = o.optDouble("t", 0.0),
                                playing = o.optBoolean("playing", false),
                                ts = ts,
                                by = from,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun sendEvent(type: String, extra: JSONObject = JSONObject()) {
        val o = JSONObject()
        o.put("v", 1)
        o.put("type", type)
        o.put("from", clientId)
        o.put("name", displayName)
        o.put("ts", System.currentTimeMillis())
        val keys = extra.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            o.put(k, extra.get(k))
        }
        val payload = o.toString()
        if (!publish(evTopic, payload, false)) {
            synchronized(outbox) {
                if (outbox.size >= 120) outbox.removeFirst()
                outbox.addLast(OutEvent(evTopic, payload, false, System.currentTimeMillis()))
            }
        }
    }

    private fun flushOutbox() {
        synchronized(outbox) {
            val now = System.currentTimeMillis()
            while (true) {
                val first = outbox.peekFirst() ?: break
                if (now - first.at > 30_000L) outbox.removeFirst() else break
            }
            while (true) {
                val e = outbox.peekFirst() ?: break
                if (!publish(e.topic, e.payload, e.retain)) return
                outbox.removeFirst()
            }
        }
    }

    private fun publish(topic: String, payload: String, retain: Boolean): Boolean =
        mqtt?.publish(topic, payload, retain) ?: false

    private fun publishPresence(online: Boolean) {
        val o = JSONObject()
        o.put("v", 1)
        o.put("type", "presence")
        o.put("from", clientId)
        o.put("name", displayName)
        o.put("online", online)
        o.put("ts", System.currentTimeMillis())
        mqtt?.publish(presenceTopic, o.toString(), true)

        if (online) {
            synchronized(peers) {
                peers[clientId] = Peer(clientId, displayName, System.currentTimeMillis())
            }
            emitPeers()
        }
    }

    private fun prune() {
        val cutoff = System.currentTimeMillis() - 70_000L
        synchronized(peers) {
            val it = peers.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.key != clientId && e.value.lastSeen < cutoff) it.remove()
            }
        }
        emitPeers()
    }

    private fun emitPeers() {
        val snapshot = synchronized(peers) { peers.values.toList() }
            .sortedWith(compareBy({ it.id != clientId }, { it.name.lowercase() }))
        main.post { onPeers(snapshot) }
    }
}

package com.watchparty.app

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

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

data class ReactionEvent(
    val id: String,
    val emoji: String,
    val name: String,
    val mine: Boolean,
    val ts: Long,
)

sealed interface PlayerCmd {
    data class Load(val videoId: String, val by: String) : PlayerCmd
    data class Play(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Pause(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Seek(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Previous(val videoId: String, val by: String) : PlayerCmd
    data class Next(val videoId: String, val by: String) : PlayerCmd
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
 * One room connection over the public MQTT brokers.
 *
 * All outbound socket writes / subscribes run on [netExec] so callers on the
 * Android main thread never hit NetworkOnMainThreadException.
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
    private val onLinks: (Int) -> Unit = {},
    private val onQueue: (List<String>) -> Unit = {},
    private val onReaction: (ReactionEvent) -> Unit = {},
) {
    private val base = "watchparty/v1/${roomCode.uppercase()}"
    private val evTopic = "$base/ev"
    private val presenceTopic = "$base/p/$clientId"
    private val stateTopic = "$base/state"
    private val queueTopic = "$base/queue"
    private val chatLogTopic = "$base/cl/$clientId"

    private val peers = LinkedHashMap<String, Peer>()
    private val main = Handler(Looper.getMainLooper())
    private val netExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "watchparty-net").apply { isDaemon = true }
    }

    @Volatile
    private var currentVid = ""
    @Volatile
    private var lastT = 0.0
    @Volatile
    private var lastPlaying = false
    @Volatile
    private var currentQueue: List<String> = emptyList()
    private var chatSeq = 0
    private var reactSeq = 0

    private val chatLog = LinkedHashMap<String, JSONObject>()
    private val chatIds = HashSet<String>()

    private data class OutEvent(
        val topic: String,
        val payload: String,
        val retain: Boolean,
        val at: Long,
    )

    private val outbox = java.util.ArrayDeque<OutEvent>()
    private val mqtts = CopyOnWriteArrayList<MqttMini>()
    private val live = java.util.Collections.newSetFromMap(
        ConcurrentHashMap<MqttMini, Boolean>()
    )

    @Volatile
    private var running = false

    private val seen = LinkedHashSet<String>()

    private val presenceTick = object : Runnable {
        override fun run() {
            if (!running) return
            netExec.execute {
                if (!running) return@execute
                publishPresence(true)
                prune()
            }
            main.postDelayed(this, 5_000L)
        }
    }

    fun start() {
        if (running) return
        running = true

        data class Endpoint(val host: String, val port: Int, val ws: Boolean, val path: String)
        val endpoints = listOf(
            Endpoint("broker.emqx.io", 1883, false, ""),
            Endpoint("broker.hivemq.com", 1883, false, ""),
            Endpoint("broker.emqx.io", 8084, true, "/mqtt"),
            Endpoint("broker.hivemq.com", 8884, true, "/mqtt"),
            Endpoint("test.mosquitto.org", 8081, true, "/mqtt"),
        )
        val started = ArrayList<MqttMini>()
        for ((idx, ep) in endpoints.withIndex()) {
            val holder = arrayOfNulls<MqttMini>(1)
            val listener = object : MqttMini.Listener {
                override fun onConnected() {
                    val m = holder[0] ?: return
                    m.subscribe("$base/#")
                    onAnyConnected(m)
                }

                override fun onMessage(topic: String, payload: String, retained: Boolean) {
                    handle(payload, retained)
                }

                override fun onDisconnected(reason: String) {
                    onAnyDisconnected(holder[0])
                }
            }
            val m = MqttMini(
                arrayOf(ep.host),
                ep.port,
                "wp-${clientId.take(10)}-$idx",
                null,
                null,
                listener,
                ep.ws,
                ep.path,
            )
            holder[0] = m
            started.add(m)
        }
        mqtts.addAll(started)
        for (m in started) m.start()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        synchronized(outbox) { outbox.clear() }
        netExec.execute {
            try {
                publishPresence(false)
                publish(chatLogTopic, "", true)
            } catch (_: Throwable) {
            }
            for (m in mqtts) {
                try {
                    m.stop()
                } catch (_: Throwable) {
                }
            }
            mqtts.clear()
            synchronized(live) { live.clear() }
            netExec.shutdown()
        }
    }

    private fun onAnyConnected(m: MqttMini) {
        val first: Boolean
        synchronized(live) {
            first = live.isEmpty()
            live.add(m)
        }
        netExec.execute {
            if (!running) return@execute
            flushOutbox()
            publishPresence(true)
        }
        main.post { onStatus("Connected") }
        main.removeCallbacks(presenceTick)
        main.post(presenceTick)
        reportLinks()

        if (first) {
            netExec.execute {
                if (running) sendEvent("join", JSONObject().put("name", displayName))
            }
            main.postDelayed({
                netExec.execute { if (running) sendEvent("syncreq") }
            }, 800L)
            main.postDelayed({
                netExec.execute { if (running) sendEvent("syncreq") }
            }, 2_600L)
        }
    }

    private fun onAnyDisconnected(m: MqttMini?) {
        if (m == null) return
        val none: Boolean
        synchronized(live) {
            live.remove(m)
            none = live.isEmpty()
        }
        reportLinks()
        if (none && running) main.post { onStatus("Reconnecting…") }
    }

    private fun reportLinks() {
        val n = synchronized(live) { live.size }
        main.post { onLinks(n) }
    }

    fun sendChat(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val ts = System.currentTimeMillis()
        val id = "$clientId-$ts-${chatSeq++}"
        val o = JSONObject()
        o.put("v", 1)
        o.put("type", "chat")
        o.put("from", clientId)
        o.put("name", displayName)
        o.put("ts", ts)
        o.put("text", trimmed)
        o.put("id", id)
        val local = ChatMsg(id, displayName, trimmed, ts, true)
        main.post { onChat(local) }
        netExec.execute {
            if (!running) return@execute
            rememberChat(o)
            publishEvent(o)
            publishChatLog()
        }
    }

    fun sendReaction(emoji: String) {
        val clean = emoji.trim()
        if (clean.isEmpty()) return
        val ts = System.currentTimeMillis()
        val id = "$clientId-$ts-${reactSeq++}"
        val o = JSONObject()
        o.put("v", 1)
        o.put("type", "react")
        o.put("from", clientId)
        o.put("name", displayName)
        o.put("ts", ts)
        o.put("emoji", clean)
        o.put("id", id)
        val local = ReactionEvent(id, clean, displayName, true, ts)
        main.post { onReaction(local) }
        netExec.execute {
            if (running) publishEvent(o)
        }
    }

    fun sendLoad(videoId: String) {
        currentVid = videoId
        lastT = 0.0
        lastPlaying = false
        netExec.execute {
            if (!running) return@execute
            sendEvent("load", JSONObject().put("vid", videoId))
            publishRetainedState()
        }
        main.postDelayed({
            netExec.execute { if (running && currentVid == videoId) publishRetainedState() }
        }, 800L)
        main.postDelayed({
            netExec.execute { if (running && currentVid == videoId) publishRetainedState() }
        }, 2_000L)
    }

    fun sendPlay(t: Double) {
        lastT = t
        lastPlaying = true
        netExec.execute {
            if (!running) return@execute
            sendEvent("play", JSONObject().put("t", t))
            publishRetainedState()
        }
    }

    fun sendPause(t: Double) {
        lastT = t
        lastPlaying = false
        netExec.execute {
            if (!running) return@execute
            sendEvent("pause", JSONObject().put("t", t))
            publishRetainedState()
        }
    }

    fun sendSeek(t: Double) {
        lastT = t
        netExec.execute {
            if (!running) return@execute
            sendEvent("seek", JSONObject().put("t", t))
            publishRetainedState()
        }
    }

    /** Previous video in shared queue/history */
    fun sendPrevious(videoId: String) {
        currentVid = videoId
        lastT = 0.0
        lastPlaying = true
        netExec.execute {
            if (!running) return@execute
            sendEvent("previous", JSONObject().put("vid", videoId))
            publishRetainedState()
        }
    }

    /** Next video in shared queue */
    fun sendNext(videoId: String) {
        currentVid = videoId
        lastT = 0.0
        lastPlaying = true
        netExec.execute {
            if (!running) return@execute
            sendEvent("next", JSONObject().put("vid", videoId))
            publishRetainedState()
        }
    }

    /** Sync the shared watch queue across all peers in the room. */
    fun sendQueue(items: List<String>) {
        currentQueue = items
        netExec.execute {
            if (!running) return@execute
            val arr = JSONArray()
            for (vid in items) arr.put(vid)
            sendEvent("queue", JSONObject().put("items", arr))
            publishRetainedQueue()
        }
    }

    fun sendSync(videoId: String, t: Double, playing: Boolean) {
        if (videoId.isBlank()) return
        currentVid = videoId
        lastT = t
        lastPlaying = playing
        netExec.execute {
            if (running) publishRetainedState()
        }
    }

    fun sendState(videoId: String, t: Double, playing: Boolean) {
        if (videoId.isBlank()) return
        currentVid = videoId
        lastT = t
        lastPlaying = playing
        netExec.execute {
            if (!running) return@execute
            sendEvent("load", JSONObject().put("vid", videoId))
            sendEvent(if (playing) "play" else "pause", JSONObject().put("t", t))
            publishRetainedState()
        }
    }

    fun requestState() {
        netExec.execute {
            if (running) sendEvent("syncreq")
        }
    }

    fun refresh() {
        if (!running) return
        netExec.execute {
            if (!running) return@execute
            for (m in mqtts) {
                try {
                    if (m.isConnected()) m.subscribe("$base/#")
                } catch (_: Throwable) {
                }
            }
            publishChatLog()
            sendEvent("syncreq")
        }
    }

    private fun handle(payload: String, retained: Boolean = false) {
        val o = try {
            JSONObject(payload)
        } catch (_: Throwable) {
            return
        }
        val type = o.optString("type")
        val from = o.optString("from")
        if (from.isBlank() || from == clientId) return

        val ts = o.optLong("ts", System.currentTimeMillis())

        if (retained && type == "presence" &&
            System.currentTimeMillis() - ts > 60_000L
        ) return

        val name = o.optString("name", "Guest")

        if (retained && (type == "state" || type == "queue") &&
            System.currentTimeMillis() - ts > 12L * 60L * 60L * 1000L
        ) return

        touchPeer(from, name)

        if (type != "presence" && type != "chatlog" && type != "queue") {
            val key = type + "|" + from + "|" + ts + "|" +
                o.optString("id") + "|" + o.optString("emoji") + "|" +
                o.optString("text") + "|" + o.optString("vid") + "|" +
                o.optDouble("t") + "|" + o.optBoolean("playing")
            synchronized(seen) {
                if (!seen.add(key)) return
                if (seen.size > 900) {
                    val it = seen.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    }
                }
            }
        }

        when (type) {
            "presence" -> {
                val online = o.optBoolean("online", true)
                // Only LIVE presence counts as online. Retained presence is
                // replayed from old sessions and must not create fake peers.
                synchronized(peers) {
                    if (online && !retained) {
                        peers[from] = Peer(from, name, System.currentTimeMillis())
                    } else if (!online) {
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
                    netExec.execute {
                        if (!running) return@execute
                        publishPresence(true)
                        sendEvent("ping", JSONObject().put("name", displayName))
                    }
                }
                if (type != "ping") {
                    netExec.execute {
                        if (!running) return@execute
                        publishRetainedState()
                        publishRetainedQueue()
                        publishChatLog()
                    }
                    main.post { onPeerJoined(from) }
                }
            }

            "chat" -> handleIncomingChat(o)

            "react" -> {
                if (retained) return
                val emoji = o.optString("emoji").trim()
                if (emoji.isNotBlank()) {
                    val id = o.optString("id").ifBlank { "$from-$ts-$emoji" }
                    main.post { onReaction(ReactionEvent(id, emoji, name, false, ts)) }
                }
            }

            "chatlog" -> {
                val arr = o.optJSONArray("messages") ?: return
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    handleIncomingChat(m)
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

            "previous" -> {
                val vid = o.optString("vid")
                if (vid.isNotBlank()) {
                    main.post { onPlayer(PlayerCmd.Previous(vid, from)) }
                }
            }

            "next" -> {
                val vid = o.optString("vid")
                if (vid.isNotBlank()) {
                    main.post { onPlayer(PlayerCmd.Next(vid, from)) }
                }
            }

            "queue" -> {
                val arr = o.optJSONArray("items") ?: return
                val list = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotBlank() && !list.contains(v)) list.add(v)
                }
                currentQueue = list
                main.post { onQueue(list) }
            }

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

    private fun buildEvent(type: String, extra: JSONObject = JSONObject()): JSONObject {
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
        return o
    }

    private fun sendEvent(type: String, extra: JSONObject = JSONObject()) {
        publishEvent(buildEvent(type, extra))
    }

    private fun publishEvent(o: JSONObject) {
        val payload = o.toString()
        if (!publish(evTopic, payload, false)) {
            synchronized(outbox) {
                if (outbox.size >= 120) outbox.removeFirst()
                outbox.addLast(OutEvent(evTopic, payload, false, System.currentTimeMillis()))
            }
        }
    }

    private fun publishRetainedState() {
        val vid = currentVid
        if (vid.isBlank()) return
        val o = JSONObject()
        o.put("v", 1)
        o.put("type", "state")
        o.put("from", clientId)
        o.put("name", displayName)
        o.put("vid", vid)
        o.put("t", lastT)
        o.put("playing", lastPlaying)
        o.put("ts", System.currentTimeMillis())
        publish(stateTopic, o.toString(), true)
    }

    private fun publishRetainedQueue() {
        val arr = JSONArray()
        for (vid in currentQueue) arr.put(vid)
        val o = JSONObject()
        o.put("v", 1)
        o.put("type", "queue")
        o.put("from", clientId)
        o.put("name", displayName)
        o.put("items", arr)
        o.put("ts", System.currentTimeMillis())
        publish(queueTopic, o.toString(), true)
    }

    private fun rememberChat(o: JSONObject) {
        val id = o.optString("id")
        if (id.isBlank()) return
        synchronized(chatLog) {
            chatLog[id] = o
            while (chatLog.size > 40) {
                val first = chatLog.keys.firstOrNull() ?: break
                chatLog.remove(first)
            }
        }
    }

    private fun publishChatLog() {
        val arr = JSONArray()
        synchronized(chatLog) {
            for (v in chatLog.values) arr.put(v)
        }
        if (arr.length() == 0) return
        val o = JSONObject()
        o.put("v", 1)
        o.put("type", "chatlog")
        o.put("from", clientId)
        o.put("name", displayName)
        o.put("ts", System.currentTimeMillis())
        o.put("messages", arr)
        publish(chatLogTopic, o.toString(), true)
    }

    private fun handleIncomingChat(o: JSONObject) {
        val from = o.optString("from")
        if (from.isBlank() || from == clientId) return
        val text = o.optString("text")
        if (text.isBlank()) return
        val ts = o.optLong("ts", System.currentTimeMillis())
        val id = o.optString("id").ifBlank { "$from-$ts" }
        synchronized(chatIds) {
            if (!chatIds.add(id)) return
            if (chatIds.size > 1000) chatIds.clear()
        }
        rememberChat(o)
        val msg = ChatMsg(id, o.optString("name", "Guest"), text, ts, false)
        main.post { onChat(msg) }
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

    private fun publish(topic: String, payload: String, retain: Boolean): Boolean {
        var ok = false
        for (m in mqtts) {
            if (!m.isConnected()) continue
            try {
                if (m.publish(topic, payload, retain)) ok = true
            } catch (_: Throwable) {
            }
        }
        return ok
    }

    private fun publishPresence(online: Boolean) {
        val o = JSONObject()
        o.put("v", 1)
        o.put("type", "presence")
        o.put("from", clientId)
        o.put("name", displayName)
        o.put("online", online)
        o.put("ts", System.currentTimeMillis())
        val payload = o.toString()
        for (m in mqtts) {
            try {
                if (m.isConnected()) m.publish(presenceTopic, payload, true)
            } catch (_: Throwable) {
            }
        }

        if (online) {
            synchronized(peers) {
                peers[clientId] = Peer(clientId, displayName, System.currentTimeMillis())
            }
            emitPeers()
        }
    }

    private fun touchPeer(from: String, name: String) {
        synchronized(peers) {
            peers[from] = Peer(from, name, System.currentTimeMillis())
        }
        emitPeers()
    }

    private fun prune() {
        val cutoff = System.currentTimeMillis() - 20_000L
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

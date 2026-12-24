package com.watchparty.app.core.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.watchparty.app.ChatMsg
import com.watchparty.app.core.chat.ChatProtocol
import com.watchparty.app.core.chat.MessageStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class RoomMetaRecord(
    val roomCode: String,
    val title: String,
    val friendEmail: String,
    val lastMessagePreview: String,
    val lastMessageTs: Long,
    val lastMessageMine: Boolean,
    val lastMessageStatus: MessageStatus,
    val unreadCount: Int,
    val pinned: Boolean,
    val muted: Boolean,
    val wallpaperId: Int,
)

data class StarredMessageRecord(
    val roomCode: String,
    val roomTitle: String,
    val msgId: String,
    val senderName: String,
    val text: String,
    val ts: Long,
    val mine: Boolean,
)

enum class CallDirection(val wire: String) {
    OUTGOING("OUTGOING"),
    INCOMING("INCOMING"),
    MISSED("MISSED");

    companion object {
        fun fromWire(value: String?): CallDirection =
            entries.firstOrNull { it.wire == value } ?: OUTGOING
    }
}

data class CallLogRecord(
    val id: Long,
    val roomCode: String,
    val peerName: String,
    val peerEmail: String,
    val direction: CallDirection,
    val startedAtMs: Long,
    val durationSec: Int,
    val kind: String,
)

data class OutboxRecord(
    val id: Long,
    val roomCode: String,
    val msgId: String,
    val kind: String,
    val payload: String,
    val localFilePath: String?,
    val durationSec: Int,
    val attempts: Int,
    val createdAtMs: Long,
)

data class GroupRoomRecord(
    val roomCode: String,
    val title: String,
    val memberEmails: List<String>,
    val createdByEmail: String,
    val lastActiveMs: Long,
)

/**
 * Offline-first SQLite WAL store for Watch Party chat history, delivery/read status,
 * reactions, starred messages, room metadata (unread, pin, mute, wallpaper), and call logs.
 * Uses Android's built-in SQLiteOpenHelper for zero annotation-processor overhead.
 */
class WatchPartyDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "watchparty_local.db"
        private const val DB_VERSION = 2

        @Volatile
        private var instance: WatchPartyDb? = null

        fun get(context: Context): WatchPartyDb =
            instance ?: synchronized(this) {
                instance ?: WatchPartyDb(context.applicationContext).also { instance = it }
            }

        private val _revision = MutableStateFlow(0L)
        val revisionFlow: StateFlow<Long> = _revision.asStateFlow()

        private fun bumpRevision() {
            _revision.value = _revision.value + 1L
        }

        private fun encodeReactions(map: Map<String, List<String>>): String {
            if (map.isEmpty()) return ""
            val obj = JSONObject()
            map.forEach { (emoji, users) ->
                if (users.isNotEmpty()) {
                    val arr = JSONArray()
                    users.forEach { arr.put(it) }
                    obj.put(emoji, arr)
                }
            }
            return obj.toString()
        }

        private fun decodeReactions(raw: String?): Map<String, List<String>> {
            if (raw.isNullOrBlank()) return emptyMap()
            return try {
                val obj = JSONObject(raw)
                val out = LinkedHashMap<String, List<String>>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val emoji = keys.next()
                    val arr = obj.optJSONArray(emoji) ?: continue
                    val users = ArrayList<String>(arr.length())
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i).trim()
                        if (u.isNotBlank()) users.add(u)
                    }
                    if (users.isNotEmpty()) out[emoji] = users
                }
                out
            } catch (_: Throwable) {
                emptyMap()
            }
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        try {
            db.enableWriteAheadLogging()
        } catch (_: Throwable) {
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS messages (
                room_code TEXT NOT NULL,
                msg_id TEXT NOT NULL,
                sender_name TEXT NOT NULL,
                sender_uid TEXT NOT NULL DEFAULT '',
                text TEXT NOT NULL,
                ts INTEGER NOT NULL,
                mine INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'DELIVERED',
                edited INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0,
                starred INTEGER NOT NULL DEFAULT 0,
                reactions_json TEXT NOT NULL DEFAULT '',
                voice_local_path TEXT,
                voice_remote_url TEXT,
                voice_duration_sec INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (room_code, msg_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_messages_room_ts ON messages(room_code, ts)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_messages_starred ON messages(starred, ts)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS room_meta (
                room_code TEXT PRIMARY KEY,
                title TEXT NOT NULL DEFAULT 'Watch Party',
                friend_email TEXT NOT NULL DEFAULT '',
                last_msg_preview TEXT NOT NULL DEFAULT '',
                last_msg_ts INTEGER NOT NULL DEFAULT 0,
                last_msg_mine INTEGER NOT NULL DEFAULT 0,
                last_msg_status TEXT NOT NULL DEFAULT 'SENT',
                unread_count INTEGER NOT NULL DEFAULT 0,
                pinned INTEGER NOT NULL DEFAULT 0,
                muted INTEGER NOT NULL DEFAULT 0,
                wallpaper_id INTEGER NOT NULL DEFAULT -1
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS call_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                room_code TEXT NOT NULL,
                peer_name TEXT NOT NULL,
                peer_email TEXT NOT NULL DEFAULT '',
                direction TEXT NOT NULL,
                started_at_ms INTEGER NOT NULL,
                duration_sec INTEGER NOT NULL DEFAULT 0,
                kind TEXT NOT NULL DEFAULT 'INVITE'
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_call_logs_ts ON call_logs(started_at_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pending_outbox (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                room_code TEXT NOT NULL,
                msg_id TEXT NOT NULL UNIQUE,
                kind TEXT NOT NULL,
                payload TEXT NOT NULL DEFAULT '',
                local_file_path TEXT,
                duration_sec INTEGER NOT NULL DEFAULT 0,
                attempts INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                last_error TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_outbox_created ON pending_outbox(created_at_ms ASC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_rooms (
                room_code TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                member_emails_json TEXT NOT NULL,
                created_by_email TEXT NOT NULL DEFAULT '',
                last_active_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE messages ADD COLUMN voice_remote_url TEXT")
            } catch (_: Throwable) {
            }
        }
        onCreate(db)
    }

    fun upsertMessages(roomCode: String, batch: List<ChatMsg>, roomTitle: String = "Watch Party", friendEmail: String = "") {
        if (roomCode.isBlank() || batch.isEmpty()) return
        val db = writableDatabase
        var lastReal: ChatMsg? = null
        db.beginTransaction()
        try {
            for (msg in batch) {
                if (msg.name == "System") continue
                val existing = queryMessageMeta(db, roomCode, msg.id)
                val finalStatus = if (existing != null && statusRank(existing.status) > statusRank(msg.status)) {
                    existing.status
                } else {
                    msg.status
                }
                val finalStarred = existing?.starred ?: msg.starred
                val finalEdited = (existing?.edited ?: false) || msg.edited
                val finalDeleted = (existing?.deleted ?: false) || msg.deleted
                val finalText = when {
                    finalDeleted -> ChatProtocol.DELETED_PLACEHOLDER
                    finalEdited && !msg.edited -> existing?.text ?: msg.text
                    else -> msg.text
                }
                val finalReactions = if (msg.reactions.isNotEmpty()) msg.reactions else (existing?.reactions ?: emptyMap())
                val finalVoicePath = msg.voiceLocalPath ?: existing?.voiceLocalPath
                val finalVoiceUrl = msg.voiceRemoteUrl ?: existing?.voiceRemoteUrl
                val finalVoiceSec = if (msg.voiceDurationSec > 0) msg.voiceDurationSec else (existing?.voiceDurationSec ?: 0)
                val finalUid = msg.senderUid.ifBlank { existing?.senderUid.orEmpty() }

                val cv = ContentValues().apply {
                    put("room_code", roomCode)
                    put("msg_id", msg.id)
                    put("sender_name", msg.name)
                    put("sender_uid", finalUid)
                    put("text", finalText)
                    put("ts", msg.ts)
                    put("mine", if (msg.mine) 1 else 0)
                    put("status", finalStatus.name)
                    put("edited", if (finalEdited) 1 else 0)
                    put("deleted", if (finalDeleted) 1 else 0)
                    put("starred", if (finalStarred) 1 else 0)
                    put("reactions_json", encodeReactions(finalReactions))
                    if (finalVoicePath != null) put("voice_local_path", finalVoicePath) else putNull("voice_local_path")
                    if (finalVoiceUrl != null) put("voice_remote_url", finalVoiceUrl) else putNull("voice_remote_url")
                    put("voice_duration_sec", finalVoiceSec)
                }
                db.insertWithOnConflict("messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                val prevLast = lastReal
                if (prevLast == null || msg.ts >= prevLast.ts) {
                    lastReal = msg.copy(text = finalText, deleted = finalDeleted, status = finalStatus)
                }
            }
            lastReal?.let { lr ->
                updateRoomMetaLastMessageTx(db, roomCode, roomTitle, friendEmail, lr)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bumpRevision()
    }

    private data class ExistingMsgMeta(
        val text: String,
        val status: MessageStatus,
        val edited: Boolean,
        val deleted: Boolean,
        val starred: Boolean,
        val reactions: Map<String, List<String>>,
        val voiceLocalPath: String?,
        val voiceRemoteUrl: String?,
        val voiceDurationSec: Int,
        val senderUid: String,
    )

    private fun statusRank(s: MessageStatus): Int = when (s) {
        MessageStatus.FAILED -> 0
        MessageStatus.SENDING -> 1
        MessageStatus.SENT -> 2
        MessageStatus.DELIVERED -> 3
        MessageStatus.READ -> 4
    }

    private fun queryMessageMeta(db: SQLiteDatabase, roomCode: String, msgId: String): ExistingMsgMeta? {
        db.rawQuery(
            "SELECT text, status, edited, deleted, starred, reactions_json, voice_local_path, voice_duration_sec, sender_uid, voice_remote_url FROM messages WHERE room_code=? AND msg_id=? LIMIT 1",
            arrayOf(roomCode, msgId),
        ).use { c ->
            if (!c.moveToFirst()) return null
            val status = runCatching { MessageStatus.valueOf(c.getString(1)) }.getOrDefault(MessageStatus.DELIVERED)
            return ExistingMsgMeta(
                text = c.getString(0),
                status = status,
                edited = c.getInt(2) == 1,
                deleted = c.getInt(3) == 1,
                starred = c.getInt(4) == 1,
                reactions = decodeReactions(c.getString(5)),
                voiceLocalPath = if (c.isNull(6)) null else c.getString(6),
                voiceRemoteUrl = if (c.isNull(9)) null else c.getString(9),
                voiceDurationSec = c.getInt(7),
                senderUid = c.getString(8).orEmpty(),
            )
        }
    }

    private fun updateRoomMetaLastMessageTx(
        db: SQLiteDatabase,
        roomCode: String,
        title: String,
        friendEmail: String,
        msg: ChatMsg,
    ) {
        var existingTs = 0L
        var existingTitle = title
        var existingEmail = friendEmail
        var unread = 0
        var pinned = 0
        var muted = 0
        var wallpaperId = -1
        db.rawQuery(
            "SELECT title, friend_email, last_msg_ts, unread_count, pinned, muted, wallpaper_id FROM room_meta WHERE room_code=? LIMIT 1",
            arrayOf(roomCode),
        ).use { c ->
            if (c.moveToFirst()) {
                existingTitle = c.getString(0).ifBlank { title }
                existingEmail = c.getString(1).ifBlank { friendEmail }
                existingTs = c.getLong(2)
                unread = c.getInt(3)
                pinned = c.getInt(4)
                muted = c.getInt(5)
                wallpaperId = c.getInt(6)
            }
        }
        val shouldUpdateMsg = msg.ts >= existingTs
        val cv = ContentValues().apply {
            put("room_code", roomCode)
            put("title", if (title.isNotBlank() && title != "Watch Party") title else existingTitle)
            put("friend_email", if (friendEmail.isNotBlank()) friendEmail else existingEmail)
            if (shouldUpdateMsg) {
                put("last_msg_preview", ChatProtocol.humanPreview(msg.text, msg.deleted).take(120))
                put("last_msg_ts", msg.ts)
                put("last_msg_mine", if (msg.mine) 1 else 0)
                put("last_msg_status", msg.status.name)
            }
            put("unread_count", unread)
            put("pinned", pinned)
            put("muted", muted)
            put("wallpaper_id", wallpaperId)
        }
        db.insertWithOnConflict("room_meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun loadMessages(roomCode: String, limit: Int = 200): List<ChatMsg> {
        if (roomCode.isBlank()) return emptyList()
        val out = ArrayList<ChatMsg>()
        readableDatabase.rawQuery(
            """
            SELECT msg_id, sender_name, text, ts, mine, status, edited, deleted, starred, reactions_json, voice_local_path, voice_duration_sec, sender_uid, voice_remote_url
            FROM messages WHERE room_code=? ORDER BY ts DESC LIMIT ?
            """.trimIndent(),
            arrayOf(roomCode, limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val status = runCatching { MessageStatus.valueOf(c.getString(5)) }.getOrDefault(MessageStatus.DELIVERED)
                out.add(
                    ChatMsg(
                        id = c.getString(0),
                        name = c.getString(1),
                        text = c.getString(2),
                        ts = c.getLong(3),
                        mine = c.getInt(4) == 1,
                        status = status,
                        edited = c.getInt(6) == 1,
                        deleted = c.getInt(7) == 1,
                        starred = c.getInt(8) == 1,
                        reactions = decodeReactions(c.getString(9)),
                        voiceLocalPath = if (c.isNull(10)) null else c.getString(10),
                        voiceRemoteUrl = if (c.isNull(13)) null else c.getString(13),
                        voiceDurationSec = c.getInt(11),
                        senderUid = c.getString(12).orEmpty(),
                    ),
                )
            }
        }
        out.reverse()
        return out
    }

    fun markOutgoingReadUpTo(roomCode: String, lastReadTs: Long) {
        if (roomCode.isBlank() || lastReadTs <= 0L) return
        val cv = ContentValues().apply { put("status", MessageStatus.READ.name) }
        val updated = writableDatabase.update(
            "messages",
            cv,
            "room_code=? AND mine=1 AND ts<=? AND status!=?",
            arrayOf(roomCode, lastReadTs.toString(), MessageStatus.READ.name),
        )
        val metaCv = ContentValues().apply { put("last_msg_status", MessageStatus.READ.name) }
        writableDatabase.update(
            "room_meta",
            metaCv,
            "room_code=? AND last_msg_mine=1 AND last_msg_ts<=?",
            arrayOf(roomCode, lastReadTs.toString()),
        )
        if (updated > 0) bumpRevision()
    }

    fun updateMessageStatus(roomCode: String, msgId: String, status: MessageStatus) {
        val db = writableDatabase
        val existing = queryMessageMeta(db, roomCode, msgId) ?: return
        if (statusRank(existing.status) >= statusRank(status)) return
        val cv = ContentValues().apply { put("status", status.name) }
        db.update("messages", cv, "room_code=? AND msg_id=?", arrayOf(roomCode, msgId))
        refreshRoomMetaFromLatestMessage(db, roomCode)
        bumpRevision()
    }

    fun setMessageStarred(roomCode: String, msgId: String, starred: Boolean) {
        val cv = ContentValues().apply { put("starred", if (starred) 1 else 0) }
        writableDatabase.update("messages", cv, "room_code=? AND msg_id=?", arrayOf(roomCode, msgId))
        bumpRevision()
    }

    fun applyMessageEdit(roomCode: String, msgId: String, newText: String) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("text", newText)
            put("edited", 1)
        }
        db.update("messages", cv, "room_code=? AND msg_id=? AND deleted=0", arrayOf(roomCode, msgId))
        refreshRoomMetaFromLatestMessage(db, roomCode)
        bumpRevision()
    }

    fun applyMessageDeleted(roomCode: String, msgId: String) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("text", ChatProtocol.DELETED_PLACEHOLDER)
            put("deleted", 1)
            put("reactions_json", "")
        }
        db.update("messages", cv, "room_code=? AND msg_id=?", arrayOf(roomCode, msgId))
        refreshRoomMetaFromLatestMessage(db, roomCode)
        bumpRevision()
    }

    fun applyMessageReaction(roomCode: String, msgId: String, actorId: String, emoji: String) {
        val db = writableDatabase
        val existing = queryMessageMeta(db, roomCode, msgId) ?: return
        val updated = LinkedHashMap<String, MutableList<String>>()
        existing.reactions.forEach { (e, users) ->
            val filtered = users.filterNot { it == actorId }.toMutableList()
            if (filtered.isNotEmpty()) updated[e] = filtered
        }
        if (emoji.isNotBlank()) {
            val prevHadSame = existing.reactions[emoji]?.contains(actorId) == true
            if (!prevHadSame) {
                val list = updated.getOrPut(emoji) { ArrayList() }
                list.add(actorId)
            }
        }
        val cv = ContentValues().apply { put("reactions_json", encodeReactions(updated)) }
        db.update("messages", cv, "room_code=? AND msg_id=?", arrayOf(roomCode, msgId))
        bumpRevision()
    }

    private fun refreshRoomMetaFromLatestMessage(db: SQLiteDatabase, roomCode: String) {
        db.rawQuery(
            "SELECT text, ts, is_mine, status FROM messages WHERE room_code=? ORDER BY ts DESC LIMIT 1",
            arrayOf(roomCode),
        ).use { c ->
            val cv = ContentValues()
            if (c.moveToFirst()) {
                val rawText = c.getString(0).orEmpty()
                cv.put("last_msg_preview", ChatProtocol.humanPreview(rawText).take(120))
                cv.put("last_msg_ts", c.getLong(1))
                cv.put("last_msg_mine", c.getInt(2))
                cv.put("last_msg_status", c.getString(3).orEmpty().ifBlank { MessageStatus.SENT.name })
            } else {
                cv.put("last_msg_preview", "")
                cv.put("last_msg_ts", 0L)
                cv.put("unread_count", 0)
            }
            db.update("room_meta", cv, "room_code=?", arrayOf(roomCode))
        }
    }

    fun clearRoomMessages(roomCode: String, beforeTs: Long = Long.MAX_VALUE) {
        val db = writableDatabase
        db.delete("messages", "room_code=? AND ts<=?", arrayOf(roomCode, beforeTs.toString()))
        refreshRoomMetaFromLatestMessage(db, roomCode)
        bumpRevision()
    }

    fun setRoomUnreadCount(roomCode: String, count: Int) {
        if (roomCode.isBlank()) return
        ensureRoomMetaRow(roomCode)
        val cv = ContentValues().apply { put("unread_count", count.coerceAtLeast(0)) }
        writableDatabase.update("room_meta", cv, "room_code=?", arrayOf(roomCode))
        bumpRevision()
    }

    fun setRoomPinned(roomCode: String, pinned: Boolean, title: String = "Watch Party", friendEmail: String = "") {
        ensureRoomMetaRow(roomCode, title, friendEmail)
        val cv = ContentValues().apply { put("pinned", if (pinned) 1 else 0) }
        writableDatabase.update("room_meta", cv, "room_code=?", arrayOf(roomCode))
        bumpRevision()
    }

    fun setRoomMuted(roomCode: String, muted: Boolean, title: String = "Watch Party", friendEmail: String = "") {
        ensureRoomMetaRow(roomCode, title, friendEmail)
        val cv = ContentValues().apply { put("muted", if (muted) 1 else 0) }
        writableDatabase.update("room_meta", cv, "room_code=?", arrayOf(roomCode))
        bumpRevision()
    }

    fun setRoomWallpaper(roomCode: String, wallpaperId: Int, title: String = "Watch Party", friendEmail: String = "") {
        ensureRoomMetaRow(roomCode, title, friendEmail)
        val cv = ContentValues().apply { put("wallpaper_id", wallpaperId) }
        writableDatabase.update("room_meta", cv, "room_code=?", arrayOf(roomCode))
        bumpRevision()
    }

    private fun ensureRoomMetaRow(roomCode: String, title: String = "Watch Party", friendEmail: String = "") {
        val cv = ContentValues().apply {
            put("room_code", roomCode)
            put("title", title.ifBlank { "Watch Party" })
            put("friend_email", friendEmail)
        }
        writableDatabase.insertWithOnConflict("room_meta", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun loadAllRoomMeta(): Map<String, RoomMetaRecord> {
        val out = LinkedHashMap<String, RoomMetaRecord>()
        readableDatabase.rawQuery(
            "SELECT room_code, title, friend_email, last_msg_preview, last_msg_ts, last_msg_mine, last_msg_status, unread_count, pinned, muted, wallpaper_id FROM room_meta",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val code = c.getString(0)
                val status = runCatching { MessageStatus.valueOf(c.getString(6)) }.getOrDefault(MessageStatus.SENT)
                out[code] = RoomMetaRecord(
                    roomCode = code,
                    title = c.getString(1),
                    friendEmail = c.getString(2),
                    lastMessagePreview = c.getString(3),
                    lastMessageTs = c.getLong(4),
                    lastMessageMine = c.getInt(5) == 1,
                    lastMessageStatus = status,
                    unreadCount = c.getInt(7),
                    pinned = c.getInt(8) == 1,
                    muted = c.getInt(9) == 1,
                    wallpaperId = c.getInt(10),
                )
            }
        }
        return out
    }

    fun loadStarredMessages(roomCode: String? = null, limit: Int = 100): List<StarredMessageRecord> {
        val out = ArrayList<StarredMessageRecord>()
        val sql = if (roomCode.isNullOrBlank()) {
            """
            SELECT m.room_code, COALESCE(r.title, 'Watch Party'), m.msg_id, m.sender_name, m.text, m.ts, m.mine
            FROM messages m LEFT JOIN room_meta r ON m.room_code = r.room_code
            WHERE m.starred=1 AND m.deleted=0 ORDER BY m.ts DESC LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT m.room_code, COALESCE(r.title, 'Watch Party'), m.msg_id, m.sender_name, m.text, m.ts, m.mine
            FROM messages m LEFT JOIN room_meta r ON m.room_code = r.room_code
            WHERE m.starred=1 AND m.deleted=0 AND m.room_code=? ORDER BY m.ts DESC LIMIT ?
            """.trimIndent()
        }
        val args = if (roomCode.isNullOrBlank()) arrayOf(limit.toString()) else arrayOf(roomCode, limit.toString())
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StarredMessageRecord(
                        roomCode = c.getString(0),
                        roomTitle = c.getString(1),
                        msgId = c.getString(2),
                        senderName = c.getString(3),
                        text = c.getString(4),
                        ts = c.getLong(5),
                        mine = c.getInt(6) == 1,
                    ),
                )
            }
        }
        return out
    }

    fun insertCallLog(
        roomCode: String,
        peerName: String,
        peerEmail: String,
        direction: CallDirection,
        startedAtMs: Long = System.currentTimeMillis(),
        durationSec: Int = 0,
        kind: String = "INVITE",
    ): Long {
        val cv = ContentValues().apply {
            put("room_code", roomCode)
            put("peer_name", peerName.ifBlank { "Friend" })
            put("peer_email", peerEmail)
            put("direction", direction.wire)
            put("started_at_ms", startedAtMs)
            put("duration_sec", durationSec.coerceAtLeast(0))
            put("kind", kind)
        }
        val id = writableDatabase.insert("call_logs", null, cv)
        bumpRevision()
        return id
    }

    fun updateCallLogDuration(id: Long, durationSec: Int) {
        if (id <= 0L) return
        val cv = ContentValues().apply { put("duration_sec", durationSec.coerceAtLeast(0)) }
        writableDatabase.update("call_logs", cv, "id=?", arrayOf(id.toString()))
        bumpRevision()
    }

    fun loadCallLogs(limit: Int = 100): List<CallLogRecord> {
        val out = ArrayList<CallLogRecord>()
        readableDatabase.rawQuery(
            "SELECT id, room_code, peer_name, peer_email, direction, started_at_ms, duration_sec, kind FROM call_logs ORDER BY started_at_ms DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    CallLogRecord(
                        id = c.getLong(0),
                        roomCode = c.getString(1),
                        peerName = c.getString(2),
                        peerEmail = c.getString(3),
                        direction = CallDirection.fromWire(c.getString(4)),
                        startedAtMs = c.getLong(5),
                        durationSec = c.getInt(6),
                        kind = c.getString(7),
                    ),
                )
            }
        }
        return out
    }

    fun clearCallLogs() {
        writableDatabase.delete("call_logs", null, null)
        bumpRevision()
    }

    fun setMessageRemoteVoiceUrl(roomCode: String, msgId: String, remoteUrl: String) {
        val cv = ContentValues().apply { put("voice_remote_url", remoteUrl) }
        writableDatabase.update("messages", cv, "room_code=? AND msg_id=?", arrayOf(roomCode, msgId))
        bumpRevision()
    }

    fun enqueueOutbox(
        roomCode: String,
        msgId: String,
        kind: String,
        payload: String,
        localFilePath: String? = null,
        durationSec: Int = 0,
        createdAtMs: Long = System.currentTimeMillis(),
    ): Long {
        val cv = ContentValues().apply {
            put("room_code", roomCode)
            put("msg_id", msgId)
            put("kind", kind)
            put("payload", payload)
            if (localFilePath != null) put("local_file_path", localFilePath) else putNull("local_file_path")
            put("duration_sec", durationSec.coerceAtLeast(0))
            put("attempts", 0)
            put("created_at_ms", createdAtMs)
            put("last_error", "")
        }
        val id = writableDatabase.insertWithOnConflict("pending_outbox", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        bumpRevision()
        return id
    }

    fun loadPendingOutbox(limit: Int = 30): List<OutboxRecord> {
        val out = ArrayList<OutboxRecord>()
        readableDatabase.rawQuery(
            "SELECT id, room_code, msg_id, kind, payload, local_file_path, duration_sec, attempts, created_at_ms FROM pending_outbox ORDER BY created_at_ms ASC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    OutboxRecord(
                        id = c.getLong(0),
                        roomCode = c.getString(1),
                        msgId = c.getString(2),
                        kind = c.getString(3),
                        payload = c.getString(4),
                        localFilePath = if (c.isNull(5)) null else c.getString(5),
                        durationSec = c.getInt(6),
                        attempts = c.getInt(7),
                        createdAtMs = c.getLong(8),
                    ),
                )
            }
        }
        return out
    }

    fun countPendingOutbox(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM pending_outbox", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun incrementOutboxAttempt(id: Long, lastError: String) {
        writableDatabase.execSQL(
            "UPDATE pending_outbox SET attempts = attempts + 1, last_error = ? WHERE id = ?",
            arrayOf<Any>(lastError.take(160), id),
        )
        bumpRevision()
    }

    fun deleteOutboxItem(id: Long) {
        writableDatabase.delete("pending_outbox", "id=?", arrayOf(id.toString()))
        bumpRevision()
    }

    fun deleteOutboxItemByMsgId(roomCode: String, msgId: String) {
        val deleted = writableDatabase.delete(
            "pending_outbox",
            "room_code=? AND msg_id=?",
            arrayOf(roomCode, msgId),
        )
        if (deleted > 0) bumpRevision()
    }

    fun upsertGroupRoom(group: GroupRoomRecord) {
        val arr = JSONArray()
        group.memberEmails.forEach { arr.put(it.trim().lowercase()) }
        val cv = ContentValues().apply {
            put("room_code", group.roomCode.trim().uppercase())
            put("title", group.title.trim().ifBlank { "Group Party" }.take(64))
            put("member_emails_json", arr.toString())
            put("created_by_email", group.createdByEmail.trim().lowercase())
            put("last_active_ms", group.lastActiveMs)
        }
        writableDatabase.insertWithOnConflict("group_rooms", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        bumpRevision()
    }

    fun loadGroupRooms(): List<GroupRoomRecord> {
        val out = ArrayList<GroupRoomRecord>()
        readableDatabase.rawQuery(
            "SELECT room_code, title, member_emails_json, created_by_email, last_active_ms FROM group_rooms ORDER BY last_active_ms DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val members = ArrayList<String>()
                try {
                    val arr = JSONArray(c.getString(2))
                    for (i in 0 until arr.length()) {
                        val em = arr.optString(i).trim().lowercase()
                        if (em.isNotBlank()) members.add(em)
                    }
                } catch (_: Throwable) {
                }
                out.add(
                    GroupRoomRecord(
                        roomCode = c.getString(0),
                        title = c.getString(1),
                        memberEmails = members,
                        createdByEmail = c.getString(3),
                        lastActiveMs = c.getLong(4),
                    ),
                )
            }
        }
        return out
    }

    fun deleteGroupRoom(roomCode: String) {
        writableDatabase.delete("group_rooms", "room_code=?", arrayOf(roomCode.trim().uppercase()))
        bumpRevision()
    }
}

package com.watchparty.app.core.chat

/**
 * Delivery/read lifecycle matching familiar messaging tick semantics.
 */
enum class MessageStatus {
    SENDING,
    SENT,
    DELIVERED,
    READ,
    FAILED,
}

/**
 * Built-in chat wallpaper presets (0..5) rendered cleanly with Compose gradients & Canvas patterns.
 */
enum class ChatWallpaper(val id: Int, val label: String) {
    CLASSIC(0, "Classic"),
    MIDNIGHT_TEAL(1, "Midnight Teal"),
    DOODLE_EMERALD(2, "Emerald Pattern"),
    WARM_GRAPHITE(3, "Warm Graphite"),
    OCEAN_MIST(4, "Ocean Mist"),
    AMOLED_BLACK(5, "AMOLED Black");

    companion object {
        fun fromId(id: Int): ChatWallpaper = entries.firstOrNull { it.id == id } ?: CLASSIC
    }
}

sealed interface ChatControlEvent {
    data class ReadAck(val lastReadTs: Long) : ChatControlEvent
    data class Reaction(val targetMsgId: String, val emoji: String) : ChatControlEvent
    data class Edit(val targetMsgId: String, val newText: String) : ChatControlEvent
    data class Delete(val targetMsgId: String) : ChatControlEvent
    data class Typing(val isTyping: Boolean) : ChatControlEvent
}

data class ParsedVoiceNote(
    val durationSec: Int,
    val label: String,
    val remoteUrl: String? = null,
)

/**
 * Zero-schema-change wire protocol encoded inside the existing Firestore `messages.text` field
 * (strictly <= 500 chars) so read receipts, reactions, edits, deletes, typing indicators,
 * and cloud-synced voice notes work cleanly against existing Firestore message documents.
 */
object ChatProtocol {
    private const val PREFIX = "<<wp:"
    private const val SUFFIX = ">>"
    const val MAX_WIRE_LEN = 500
    const val DELETED_PLACEHOLDER = "This message was deleted"

    val quickReactions = listOf("❤️", "😂", "😮", "😢", "🙏", "👍")

    fun encodeReadAck(lastReadTs: Long): String = "${PREFIX}ack:${lastReadTs.coerceAtLeast(0L)}$SUFFIX"

    fun encodeReaction(targetMsgId: String, emoji: String): String {
        val id = sanitizeId(targetMsgId)
        val em = emoji.replace(SUFFIX, "").replace(":", "").trim().take(12)
        return "${PREFIX}rx:$id:$em$SUFFIX".take(MAX_WIRE_LEN)
    }

    fun encodeEdit(targetMsgId: String, newText: String): String {
        val id = sanitizeId(targetMsgId)
        val header = "${PREFIX}edit:$id:"
        val maxBody = (MAX_WIRE_LEN - header.length - SUFFIX.length).coerceAtLeast(1)
        val body = newText.replace(SUFFIX, "").trim().take(maxBody)
        return "$header$body$SUFFIX"
    }

    fun encodeDelete(targetMsgId: String): String =
        "${PREFIX}del:${sanitizeId(targetMsgId)}$SUFFIX"

    fun encodeTyping(isTyping: Boolean): String =
        "${PREFIX}typing:${if (isTyping) "1" else "0"}$SUFFIX"

    fun encodeVoiceNote(
        durationSec: Int,
        label: String = "Voice note",
        remoteUrl: String? = null,
    ): String {
        val sec = durationSec.coerceIn(1, 3600)
        val safeLabel = label
            .replace(SUFFIX, "")
            .replace(":", " ")
            .replace("|", " ")
            .trim()
            .take(48)
            .ifBlank { "Voice note" }
        val cleanUrl = remoteUrl?.trim()?.takeIf { it.startsWith("https://") && !it.contains(SUFFIX) && !it.contains("|") }
        return if (cleanUrl != null && ("${PREFIX}vn:$sec:$safeLabel|$cleanUrl$SUFFIX").length <= MAX_WIRE_LEN) {
            "${PREFIX}vn:$sec:$safeLabel|$cleanUrl$SUFFIX"
        } else {
            "${PREFIX}vn:$sec:$safeLabel$SUFFIX".take(MAX_WIRE_LEN)
        }
    }

    fun isControlMessage(raw: String): Boolean =
        raw.startsWith(PREFIX) && raw.endsWith(SUFFIX) && !raw.startsWith("${PREFIX}vn:")

    fun parseControl(raw: String): ChatControlEvent? {
        if (!raw.startsWith(PREFIX) || !raw.endsWith(SUFFIX)) return null
        val inner = raw.substring(PREFIX.length, raw.length - SUFFIX.length)
        val firstColon = inner.indexOf(':')
        if (firstColon <= 0) return null
        val kind = inner.substring(0, firstColon)
        val rest = inner.substring(firstColon + 1)
        return when (kind) {
            "ack" -> {
                val ts = rest.trim().toLongOrNull() ?: return null
                ChatControlEvent.ReadAck(ts)
            }
            "rx" -> {
                val sep = rest.indexOf(':')
                if (sep <= 0) return null
                val targetId = sanitizeId(rest.substring(0, sep))
                val emoji = rest.substring(sep + 1).trim().take(12)
                if (targetId.isBlank()) return null
                ChatControlEvent.Reaction(targetId, emoji)
            }
            "edit" -> {
                val sep = rest.indexOf(':')
                if (sep <= 0) return null
                val targetId = sanitizeId(rest.substring(0, sep))
                val newText = rest.substring(sep + 1).trim()
                if (targetId.isBlank() || newText.isBlank()) return null
                ChatControlEvent.Edit(targetId, newText)
            }
            "del" -> {
                val targetId = sanitizeId(rest)
                if (targetId.isBlank()) return null
                ChatControlEvent.Delete(targetId)
            }
            "typing" -> ChatControlEvent.Typing(rest.trim() == "1")
            else -> null
        }
    }

    fun parseVoiceNote(raw: String): ParsedVoiceNote? {
        if (!raw.startsWith("${PREFIX}vn:") || !raw.endsWith(SUFFIX)) return null
        val inner = raw.substring("${PREFIX}vn:".length, raw.length - SUFFIX.length)
        val sep = inner.indexOf(':')
        val sec = (if (sep > 0) inner.substring(0, sep) else inner).trim().toIntOrNull() ?: return null
        val rest = if (sep > 0) inner.substring(sep + 1).trim() else ""
        val pipe = rest.indexOf('|')
        val label = (if (pipe >= 0) rest.substring(0, pipe) else rest).trim().ifBlank { "Voice note" }
        val remoteUrl = if (pipe >= 0) {
            rest.substring(pipe + 1).trim().takeIf { it.startsWith("https://") }
        } else {
            null
        }
        return ParsedVoiceNote(durationSec = sec.coerceIn(1, 3600), label = label, remoteUrl = remoteUrl)
    }

    fun humanPreview(raw: String, deleted: Boolean = false): String {
        if (deleted) return DELETED_PLACEHOLDER
        parseVoiceNote(raw)?.let { vn ->
            val m = vn.durationSec / 60
            val s = vn.durationSec % 60
            return "Voice note (${m}:${"%02d".format(s)})"
        }
        if (raw.startsWith("↩ ")) {
            val nl = raw.indexOf('\n')
            if (nl in 1 until raw.length - 1) return raw.substring(nl + 1).trim()
        }
        return raw.trim()
    }

    private fun sanitizeId(raw: String): String =
        raw.trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(80)
}

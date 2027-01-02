package com.watchparty.app.core.dj

/** One queue snapshot supplies the item, the remaining queue and the cue used on each phone. */
internal data class QueueAdvance(val videoId: String, val remaining: List<String>, val startMs: Long) {
    val startSeconds: Double get() = startMs / 1000.0

    companion object {
        fun select(queue: List<String>, currentId: String, startMsFor: (String) -> Long): QueueAdvance? {
            val index = queue.indexOfFirst { it.isNotBlank() && it != currentId }
            if (index < 0) return null
            val nextId = queue[index]
            return QueueAdvance(nextId, queue.drop(index + 1), startMsFor(nextId).coerceAtLeast(0L))
        }
    }
}

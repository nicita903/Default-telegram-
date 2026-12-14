package com.vector.core.messaging

data class ConversationBookmark(val anchor: Long, val offset: Int, val nearLatest: Boolean)
object ConversationScrollPolicy {
    fun openingTarget(saved: ConversationBookmark?, unread: Long?): Pair<Long?, Int> = when {
        saved == null -> unread to 0
        saved.nearLatest -> null to 0
        else -> saved.anchor to saved.offset
    }

    fun shouldFollowNewHead(following: Boolean, atLatest: Boolean, previous: List<Long>, current: List<Long>): Boolean {
        val oldHead = previous.firstOrNull() ?: return false
        val newHead = current.firstOrNull() ?: return false
        return following && atLatest && newHead > oldHead && oldHead in current
    }

    fun survivingAnchor(previous: List<Long>, current: List<Long>, anchor: Long): Long? {
        val index = previous.indexOf(anchor)
        if (index < 0) return null
        val survivors = current.toHashSet()
        return previous.drop(index + 1).firstOrNull { it in survivors }
            ?: (index - 1 downTo 0).firstNotNullOfOrNull { i -> previous[i].takeIf { it in survivors } }
    }
}

fun encodeConversationBookmark(bookmark: ConversationBookmark): String =
    "${bookmark.anchor}:${bookmark.offset}:${bookmark.nearLatest}"

fun decodeConversationBookmark(value: String?): ConversationBookmark? {
    val saved = value?.split(':') ?: return null
    if (saved.size != 3) return null
    val anchor = saved[0].toLongOrNull()?.takeIf { it != 0L } ?: return null
    val offset = saved[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val latest = saved[2].toBooleanStrictOrNull() ?: return null
    return ConversationBookmark(anchor, offset, latest)
}

package com.vector.core

import com.vector.core.media.MediaKind

data class ConversationRow(val messages: List<Message>) {
    val newest: Message get() = messages.last()
    val oldest: Message get() = messages.first()
}

/** Group only contiguous visible album photos and videos. Keep each message addressable. */
fun conversationRows(messages: List<Message>, groupChannelAlbums: Boolean): List<ConversationRow> {
    if (!groupChannelAlbums) return messages.asReversed().map { ConversationRow(listOf(it)) }
    fun Message.albumId(): Long? = mediaAlbumId.takeIf {
        it != 0L && !restricted && !localCopy && !isService &&
            delivery != Delivery.Sending && delivery != Delivery.Failed &&
            (media?.kind == MediaKind.Photo || media?.kind == MediaKind.Video)
    }
    return buildList {
        var i = messages.lastIndex
        while (i >= 0) {
            val newest = messages[i]
            val album = newest.albumId()
            var start = i
            while (album != null && start > 0) {
                val previous = messages[start - 1]
                if (previous.chatId != newest.chatId || previous.albumId() != album ||
                    previous.outgoing != newest.outgoing || previous.senderId != newest.senderId ||
                    previous.senderIsChat != newest.senderIsChat || (previous.channelPost == null) != (newest.channelPost == null)) break
                start--
            }
            add(ConversationRow(messages.subList(start, i + 1)))
            i = start - 1
        }
    }
}

fun List<ConversationRow>.albumAnchors(): Map<Long, Long> = buildMap {
    for (row in this@albumAnchors) {
        if (row.messages.size > 1) for (message in row.messages) put(message.id, row.newest.id)
    }
}

package com.vector.core

import com.vector.core.media.MediaFile
import com.vector.core.media.MediaKind
import com.vector.core.media.TelegramMedia
import org.junit.Assert.*
import org.junit.Test

class ConversationRowTest {
    private fun post(id: Long, album: Long = 19L, kind: MediaKind = MediaKind.Photo) =
        Message(id, -100, "", "", Delivery.Received, mediaAlbumId = album,
            media = TelegramMedia(kind, MediaFile(id.toInt()), "", ""), channelPost = ChannelPost())

    @Test fun contiguousChannelAlbumUsesNewestRealMessageAsAnchor() {
        val messages = listOf(post(10), post(11, kind = MediaKind.Video), post(12, album = 0))
        val rows = conversationRows(messages, groupChannelAlbums = true)
        assertEquals(listOf(12L, 11L), rows.map { it.newest.id })
        assertEquals(listOf(10L, 11L), rows[1].messages.map(Message::id))
        assertEquals(mapOf(10L to 11L, 11L to 11L), rows.albumAnchors())
        val expanded = conversationRows(listOf(post(9)) + messages, groupChannelAlbums = true)
        assertEquals(rows[1].newest.id, expanded[1].newest.id)
        assertEquals(11L, expanded.albumAnchors()[9L])
    }

    @Test fun restrictionsAndOtherMessageTypesSplitAlbums() {
        val messages = listOf(post(10), post(11).copy(restricted = true), post(12), post(13, kind = MediaKind.Audio),
            post(14).copy(localCopy = true), post(15).copy(delivery = Delivery.Sending),
            post(16).copy(channelPost = null))
        assertTrue(conversationRows(messages, groupChannelAlbums = true).all { it.messages.size == 1 })
        assertTrue(conversationRows(listOf(post(10), post(12)), groupChannelAlbums = false).albumAnchors().isEmpty())
    }

    @Test fun directAndGroupAlbumsRespectSenderAndAlbumBoundaries() {
        val first = post(1).copy(channelPost = null, senderId = 55)
        val second = first.copy(id = 2)
        val rows = conversationRows(listOf(first, second), true)
        check(rows.single().messages == listOf(first, second))
        check(rows.albumAnchors()[1L] == 2L)
        for (other in listOf(second.copy(chatId = 9), second.copy(senderId = 56),
            second.copy(outgoing = true), second.copy(mediaAlbumId = 0), second.copy(mediaAlbumId = 22),
            second.copy(restricted = true), second.copy(delivery = Delivery.Failed), second.copy(localCopy = true))) {
            check(conversationRows(listOf(first, other), true).size == 2)
        }
    }
}

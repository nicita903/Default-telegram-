package com.vector.core

import com.vector.core.messaging.*

import org.junit.Assert.*
import org.junit.Test

class ConversationPositionTest {
    @Test fun persistedBookmarkRestoresExactOffsetAndWinsOverUnreadPosition() {
        val bookmark = ConversationBookmark(91, 24, false)
        val restored = decodeConversationBookmark(encodeConversationBookmark(bookmark))
        assertEquals(bookmark, restored)
        assertEquals(91L to 24, ConversationScrollPolicy.openingTarget(restored, 150))
        assertEquals(null to 0, ConversationScrollPolicy.openingTarget(bookmark.copy(nearLatest = true), 150))
        assertNull(decodeConversationBookmark("91:-24:false"))
    }

    @Test fun followsNewHeadOnlyAtLatestAndKeepsAnchorAcrossPagination() {
        val before = listOf(30L, 20L, 10L)
        val delivery = listOf(40L) + before
        assertTrue(ConversationScrollPolicy.shouldFollowNewHead(true, true, before, delivery))
        assertFalse(ConversationScrollPolicy.shouldFollowNewHead(false, true, before, delivery))
        assertFalse(ConversationScrollPolicy.shouldFollowNewHead(true, false, before, delivery))
        assertFalse(ConversationScrollPolicy.shouldFollowNewHead(true, true, before, before + 1L))
        assertEquals(10L, ConversationScrollPolicy.survivingAnchor(before, listOf(30L, 10L), 20))
    }
}

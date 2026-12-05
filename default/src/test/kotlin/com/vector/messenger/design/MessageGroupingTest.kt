package com.vector.messenger.design

import com.vector.core.Delivery
import com.vector.core.Message
import org.junit.Assert.*
import org.junit.Test

class MessageGroupingTest {
    private fun message(id: Long, date: Long = 1_800_000_000L) =
        Message(id, 1, "fixture", "", Delivery.Received, date = date, senderId = 7)
    @Test fun adjacentMessagesKeepExistingGrouping() {
        val first = message(1)
        val next = message(2, first.date + 30)
        assertTrue(MessageGrouping.connects(first, next))
        assertEquals(MessageGroupPosition.FIRST, MessageGrouping.position(null, first, next))
        assertEquals(MessageGroupPosition.LAST, MessageGrouping.position(first, next, null))
    }
    @Test fun chatSenderServiceAndTimeBoundariesStaySeparate() {
        val first = message(1)
        assertFalse(MessageGrouping.connects(first, message(2).copy(chatId = 2)))
        assertFalse(MessageGrouping.connects(first, message(2).copy(senderId = 8)))
        assertFalse(MessageGrouping.connects(first, message(2).copy(senderIsChat = true)))
        assertFalse(MessageGrouping.connects(first, message(2).copy(isService = true)))
        assertFalse(MessageGrouping.connects(first, message(2, first.date + 301)))
    }
}

package com.vector.messenger

import com.vector.messenger.telegram.provider.TelegramPublicQuery
import org.junit.Assert.*
import org.junit.Test

class TelegramPublicQueryTest {
    @Test fun namesHandlesAndPublicLinksProduceTheCorrectLookup() {
        assertEquals(TelegramPublicQuery("Public News", null), TelegramPublicQuery.parse(" Public News "))
        assertEquals(TelegramPublicQuery("ChannelName", "ChannelName"), TelegramPublicQuery.parse("@ChannelName"))
        assertEquals(TelegramPublicQuery("ch", null), TelegramPublicQuery.parse("@ch"))
        assertEquals(TelegramPublicQuery(null, "ChannelName"), TelegramPublicQuery.parse("https://t.me/ChannelName?single"))
        assertEquals(TelegramPublicQuery(null, "ChannelName"), TelegramPublicQuery.parse("t.me/s/ChannelName/123"))
    }

    @Test fun malformedHandlesInviteLinksAndOtherHostsAreNotResolved() {
        for (input in listOf("@", "@bad/user", "t.me/+Invite", "https://t.me/joinchat/Secret",
            "https://t.me/c/12", "https://t.me.evil/ChannelName", "https://t.me:8090/ChannelName", "t.me/ChannelName/extra")) {
            assertNull(input, TelegramPublicQuery.parse(input))
        }
    }
}

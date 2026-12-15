package com.vector.messenger

import com.vector.messenger.telegram.provider.TelegramPresence
import com.vector.messenger.telegram.provider.telegramEnablesOnline
import org.junit.Assert.*
import org.junit.Test

class TelegramPresenceTest {
    @Test fun foregroundAndBackgroundSetPresenceButLeavingAnAllowedChatDoesNot() {
        val presence = TelegramPresence()
        assertEquals(true, presence.desired(10, 1, true, true))
        presence.observed(10, 1, true)
        assertNull(presence.desired(10, 1, true, true))
        assertEquals(false, presence.desired(10, 1, false, true))
        presence.observed(10, 1, false)
        assertNull(presence.desired(10, 1, false, true))
        assertEquals(true, presence.desired(10, 1, true, true))
    }

    @Test fun hiddenPresenceReconcilesOnInteractionsAndAllowReopensItForCurrentSession() {
        val presence = TelegramPresence()
        assertEquals(false, presence.desired(10, 1, true, false))
        presence.observed(10, 1, false)
        repeat(5) { assertNull(presence.desired(10, 1, true, false)) }
        presence.observed(10, 1, true)
        assertEquals(false, presence.desired(10, 1, true, false))
        presence.observed(10, 1, false)
        assertEquals(true, presence.desired(10, 1, true, true))
        presence.invalidate()
        assertEquals(false, presence.desired(10, 1, true, false))
        assertNull(presence.desired(0, 2, true, true))
        assertEquals(false, presence.desired(20, 2, true, false))
    }

    @Test fun implicitOnlineValuesAreGatedLikeExplicitTrue() {
        assertTrue(telegramEnablesOnline(null, false))
        assertTrue(telegramEnablesOnline("optionValueEmpty", false))
        assertTrue(telegramEnablesOnline("optionValueBoolean", true))
        assertFalse(telegramEnablesOnline("optionValueBoolean", false))
    }
}

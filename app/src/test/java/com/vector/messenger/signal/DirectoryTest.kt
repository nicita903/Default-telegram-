package com.vector.messenger.signal

import com.vector.core.Chat
import com.vector.core.ChatFilter
import com.vector.core.identity.*
import org.junit.Assert.*
import org.junit.Test

class DirectoryTest {
    private val telegram = listOf(
        Chat(1, "Same", "", "", lastActivityEpochSeconds = 20),
        Chat(2, "Same", "", "", pinned = true, lastActivityEpochSeconds = 2))
    private fun entry(id: String, time: Long, unread: Int = 0, pinned: Boolean = false) =
        SignalListing(CoreChatId(AccountId(ProviderId("signal"), "test"), id), "signal/$id", "Same",
            "", time, pinned, unread, true, "")
    private val signal = listOf(entry("1", 25000, 2), entry("2", 10000, pinned = true), entry("3", 0))

    @Test fun scopedRowsStaySeparateAndPinnedFirst() {
        val rows = directoryRows(telegram, signal, AccountFilter.All, ChatFilter.All)
        assertEquals(listOf(2000L, 10000L, 25000L, 20000L), rows.map { it.time })
        assertEquals(2, rows.count { it.pinned })
        assertEquals(2, rows.filterIsInstance<DirectoryRow.Signal>().size)
    }

    @Test fun providerAndFolderFiltersIntersect() {
        assertTrue(directoryRows(telegram, signal, AccountFilter.Telegram, ChatFilter.All).all { it is DirectoryRow.Telegram })
        val unread = directoryRows(telegram, signal, AccountFilter.Signal, ChatFilter.Unread)
        assertEquals(2, (unread.single() as DirectoryRow.Signal).entry.unread)
        assertTrue(directoryRows(telegram, signal, AccountFilter.Signal, ChatFilter.Groups).isEmpty())
    }

    @Test fun largeListKeepsKeysAcrossActivityChanges() {
        val contacts = List(5000) { entry(it.toString(), it.toLong() + 1) }
        val rows = directoryRows(telegram, contacts, AccountFilter.All, ChatFilter.All)
        val moved = directoryRows(telegram, contacts.drop(1) + contacts.first().copy(time = 90000), AccountFilter.All, ChatFilter.All)
        fun keys(list: List<DirectoryRow>) = list.filterIsInstance<DirectoryRow.Signal>().map { it.entry.key }
        assertEquals(keys(rows).toSet(), keys(moved).toSet())
        assertEquals(contacts.first().key, keys(moved).first())
    }
}

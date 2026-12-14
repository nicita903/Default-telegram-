package com.vector.core

import com.vector.core.identity.AccountId
import com.vector.core.identity.ProviderId
import com.vector.core.messaging.*
import com.vector.core.provider.CoreResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PublicDiscoveryTest {
    @Test fun rapidInputAndAccountSwitchCannotPublishOutdatedResults() = runTest {
        val owner = AccountId(ProviderId("test"), "1")
        val old = PublicDiscoveryRequest(owner, 1, "old query")
        val started = mutableListOf<String>()
        val states = mutableListOf<PublicDiscoveryState>()
        val requests = MutableStateFlow<PublicDiscoveryRequest?>(old.copy(query = "o"))
        backgroundScope.launch {
            requests.publicDiscoveryStates { _, query ->
                started += query
                if (query == old.query) withContext(NonCancellable) { delay(600) }
                CoreResult.Success(emptyList())
            }.collect { states += it }
        }
        runCurrent(); advanceTimeBy(150); requests.value = old; runCurrent()
        advanceTimeBy(300); runCurrent()
        val latest = old.copy(account = owner.copy(accountKey = "2"), session = 2, query = "new channel")
        requests.value = latest; runCurrent(); advanceTimeBy(950); runCurrent()
        assertEquals(listOf(old.query, latest.query), started)
        assertEquals(listOf(latest), states.filter { it.result != null }.map { it.request })
        requests.value = null; runCurrent()
        assertEquals(PublicDiscoveryState(), states.last())
    }

    @Test fun localRowsWinAndChannelsAppearOnlyUnderAll() {
        val local = Chat(1, "Local", "Preserved preview", "12:00")
        val channel = Chat(2, "Public", "", "", kind = ChatKind.Channel)
        assertEquals(listOf(local, channel), mergePublicDiscoveryRows(listOf(local),
            listOf(local.copy(preview = "Remote"), channel, channel), Chat::id))
        assertTrue(ChatSearchFilter.All.shows(ChatKind.Channel))
        assertFalse(ChatSearchFilter.Groups.shows(ChatKind.Channel))
        assertTrue(ChatSearchFilter.Groups.shows(ChatKind.Group))
        assertTrue(ChatSearchFilter.People.shows(ChatKind.Contact))
        assertFalse(ChatSearchFilter.Messages.shows(ChatKind.Contact))
    }
}

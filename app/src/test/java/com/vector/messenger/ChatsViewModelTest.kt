package com.vector.messenger

import com.vector.core.*
import com.vector.core.demo.DemoChatRepository
import com.vector.messenger.feature.ChatsViewModel
import com.vector.messenger.navigation.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun viewModelFiltersRepositoryUpdates() = runTest(dispatcher) {
        val repository = DemoChatRepository()
        val viewModel = ChatsViewModel(repository)
        viewModel.search("mira")
        // Filtering runs on Dispatchers.Default, outside the virtual test clock.
        assertEquals(2L, viewModel.filteredChats.first { it.isNotEmpty() }.single().id)
        viewModel.filter(ChatFilter.Unread)
        viewModel.open(2)
        viewModel.filteredChats.first { it.isEmpty() }
        assertEquals(0, repository.chats.value.single { it.id == 2L }.unread)
        viewModel.filter(ChatFilter.All)
        assertEquals(2L, viewModel.filteredChats.first { it.isNotEmpty() }.single().id)
    }
    @Test fun sendClearsDraftOnlyOnSuccess() = runTest(dispatcher) {
        val viewModel = ChatsViewModel(DemoChatRepository())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.error.collect() }
        var cleared = false
        viewModel.send(1, " ") { cleared = true }
        advanceUntilIdle()
        assertFalse(cleared)
        assertEquals("Write a message first.", viewModel.error.value)
        viewModel.send(1, "Hello") { cleared = true }
        advanceUntilIdle()
        assertTrue(cleared)
        assertNull(viewModel.error.value)
    }
    @Test fun conversationRoutesRequireValidIdentifiers() {
        assertEquals("conversation/42", Routes.conversation(42))
        assertEquals("conversation/-100", Routes.conversation(-100))
        assertThrows(IllegalArgumentException::class.java) { Routes.conversation(0) }
    }
}

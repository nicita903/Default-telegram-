package com.vector.core

import com.vector.core.auth.*
import com.vector.core.demo.DemoChatRepository
import com.vector.core.messaging.*
import com.vector.core.model.*
import com.vector.core.provider.*
import com.vector.core.profile.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultCoreRichRepositoryTest {
    private class Client : TelegramMessagingClient {
        val events = Channel<ChatUpdate>(Channel.UNLIMITED)
        override val updates = events.receiveAsFlow()
        override val connection = MutableStateFlow(ProfileConnection.Ready)
        var page = listOf(Message(10, 1, "one", "", Delivery.Received), Message(20, 1, "two", "", Delivery.Received))
        var gate: CompletableDeferred<Unit>? = null
        var historyFailure: Exception? = null
        var forwardFailure: Exception? = null
        var allowed = true; var forwards = 0; var textSends = 0; var historyRequests = 0
        var forwarded = emptyList<Long>(); var destination = 0L
        override suspend fun loadChats(archived: Boolean, limit: Int) = false
        override suspend fun history(chatId: Long, fromId: Long, limit: Int): List<Message> {
            historyRequests++; gate?.await(); historyFailure?.let { throw it }
            return if (fromId == 0L) page else emptyList()
        }
        override suspend fun sendText(chatId: Long, text: String, replyTo: Long?): Message { textSends++; return page.first() }
        override suspend fun canForward(chatId: Long, ids: List<Long>) = allowed
        override suspend fun forwardMessages(chatId: Long, ids: List<Long>, destination: Long): List<Message> {
            forwards++; forwarded = ids; this.destination = destination; forwardFailure?.let { throw it }
            if (!allowed) throw MessagingException(MessagingFailure.Forbidden)
            return ids.mapIndexed { index, id -> page.first { it.id == id }.copy(id = 100L + index, chatId = destination, outgoing = true, delivery = Delivery.Sending) }
        }
        override suspend fun resend(chatId: Long, messageId: Long) = emptyList<Message>()
        override suspend fun openChat(chatId: Long) = Unit
        override suspend fun closeChat(chatId: Long) = Unit
        override suspend fun view(chatId: Long, ids: List<Long>) = Unit
        override suspend fun pin(chatId: Long, archived: Boolean, pinned: Boolean) = Unit
        override suspend fun archive(chatId: Long, archived: Boolean) = Unit
        override suspend fun downloadAvatar(fileId: Int) = ProfilePhoto(fileId)
    }
    private class Fixture(scope: TestScope) {
        val client = Client()
        val auth = object : AuthenticationRepository {
            override val state = MutableStateFlow(AuthState(AuthStep.Ready))
            override fun start() = Unit
            override suspend fun submit(action: AuthAction) = Unit
        }
        val repository = SessionChatRepository(auth, client, DemoChatRepository(), scope.backgroundScope)
        suspend fun seed() { client.events.send(ChatUpdate.Snapshot(TelegramChat(Chat(1, "Source", "", ""), listOf(ChatPosition(false, 10, false))))) }
    }
    @Test fun singleForwardUsesRemoteIdAndNativeForwardOperationOnce() = runTest {
        val f = Fixture(this); runCurrent(); f.seed(); runCurrent()
        f.repository.historyOperation(1, HistoryCommand.Open)
        assertEquals(CoreResult.Success(true), f.repository.canForward(1, listOf(10)))
        assertEquals(SendResult.Sent, f.repository.forwardMessages(1, listOf(10), 2))
        assertEquals(listOf(10L), f.client.forwarded); assertEquals(2L, f.client.destination)
        assertEquals(1, f.client.forwards); assertEquals(0, f.client.textSends)
    }
    @Test fun multipleForwardedMessagesPreserveTelegramChronologicalIdOrder() = runTest {
        val f = Fixture(this); runCurrent(); f.seed(); runCurrent(); f.repository.historyOperation(1, HistoryCommand.Open)
        assertEquals(SendResult.Sent, f.repository.forwardMessages(1, listOf(20, 10), 2))
        assertEquals(listOf(10L, 20L), f.client.forwarded); assertEquals(1, f.client.forwards)
        assertEquals(listOf(10L, 20L), f.repository.messages.value.map { it.id })
    }
    @Test fun protectedAndArchivedSelectionsNeverReachForwardTransport() = runTest {
        val f = Fixture(this); runCurrent(); f.seed(); runCurrent(); f.repository.historyOperation(1, HistoryCommand.Open)
        f.client.events.send(ChatUpdate.Protection(1, true)); runCurrent()
        assertEquals(SendResult.Forbidden, f.repository.forwardMessages(1, listOf(10), 2))
        f.client.events.send(ChatUpdate.Protection(1, false))
        f.client.events.send(ChatUpdate.Upsert(f.client.page.first().copy(localCopy = true))); runCurrent()
        assertEquals(SendResult.Forbidden, f.repository.forwardMessages(1, listOf(10), 2))
        assertEquals(0, f.client.forwards)
    }
    @Test fun forwardingServerRestrictionsAndTimeoutsRemainDistinctWithoutRetry() = runTest {
        val f = Fixture(this); runCurrent(); f.seed(); runCurrent(); f.repository.historyOperation(1, HistoryCommand.Open)
        f.client.forwardFailure = MessagingException(MessagingFailure.Unavailable, ProviderError.RateLimited, false)
        assertEquals(SendResult.Rejected(ProviderError.RateLimited), f.repository.forwardMessages(1, listOf(10), 2))
        f.client.forwardFailure = MessagingException(MessagingFailure.Network)
        assertEquals(SendResult.Uncertain, f.repository.forwardMessages(1, listOf(10), 2))
        assertEquals(2, f.client.forwards)
    }
    @Test fun historyCompletionWaitsForExistingJobAndPreservesOrderedBoundaries() = runTest {
        val f = Fixture(this); runCurrent(); f.seed(); runCurrent()
        val gate = CompletableDeferred<Unit>(); f.client.gate = gate
        var loading = 0
        val request = async { f.repository.historyOperation(1, HistoryCommand.Open) { loading++ } }
        runCurrent(); assertFalse(request.isCompleted); assertEquals(1, loading)
        gate.complete(Unit); runCurrent()
        val result = request.await()
        assertEquals(CoreHistoryStage.PageLoaded, result.stage)
        assertEquals(10L, result.oldest); assertEquals(20L, result.newest)
        assertEquals(listOf(10L, 20L), f.repository.messages.value.map { it.id })
        assertEquals(1, f.client.historyRequests)
    }
    @Test fun historyBoundaryAndFailureDoNotPretendToBeLoadedPages() = runTest {
        val f = Fixture(this); runCurrent(); f.seed(); runCurrent(); f.repository.historyOperation(1, HistoryCommand.Open)
        assertEquals(CoreHistoryStage.Boundary, f.repository.historyOperation(1, HistoryCommand.Older).stage)
        val requests = f.client.historyRequests
        assertEquals(CoreHistoryStage.Boundary, f.repository.historyOperation(1, HistoryCommand.Older).stage)
        assertEquals(requests, f.client.historyRequests)
        f.repository.closeConversation(1)
        f.client.historyFailure = MessagingException(MessagingFailure.Network, ProviderError.NetworkUnavailable, false)
        val result = f.repository.historyOperation(1, HistoryCommand.Latest)
        assertEquals(CoreHistoryStage.Failed, result.stage); assertEquals(ProviderError.NetworkUnavailable, result.error)
    }
    @Test fun explicitCloseReportsCanceledAndDoesNotLogoutSession() = runTest {
        val f = Fixture(this); runCurrent(); f.seed(); runCurrent()
        f.client.gate = CompletableDeferred()
        val request = async { f.repository.historyOperation(1, HistoryCommand.Open) }
        runCurrent(); f.repository.closeConversation(1); runCurrent()
        assertEquals(CoreHistoryStage.Canceled, request.await().stage)
        assertTrue(f.repository.status.value.live)
    }
    @Test fun cancelingHistoryObserverDoesNotCancelAuthoritativeSessionJob() = runTest {
        val f = Fixture(this); runCurrent(); f.seed(); runCurrent()
        val gate = CompletableDeferred<Unit>(); f.client.gate = gate
        val observer = launch { f.repository.historyOperation(1, HistoryCommand.Open) }
        runCurrent(); observer.cancel(); runCurrent(); gate.complete(Unit); runCurrent()
        assertEquals(2, f.repository.messages.value.size); assertTrue(f.repository.status.value.live)
    }
    @Test fun utf16ValidationRejectsSplitSurrogatesOverflowAndLostOffsets() {
        val text = "😀 link"
        assertTrue(CoreText(text, listOf(CoreTextEntity(0, 2, "customEmoji", "42"), CoreTextEntity(3, 4, "textUrl", data = "https://example.com"))).hasValidEntities())
        assertFalse(CoreText(text, listOf(CoreTextEntity(1, 1, "bold"))).hasValidEntities())
        assertFalse(CoreText(text, listOf(CoreTextEntity(0, 1, "bold"))).hasValidEntities())
        assertFalse(CoreText(text, listOf(CoreTextEntity(1, Int.MAX_VALUE, "bold"))).hasValidEntities())
    }
}

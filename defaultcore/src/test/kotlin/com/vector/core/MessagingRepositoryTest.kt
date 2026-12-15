package com.vector.core

import com.vector.core.auth.*
import com.vector.core.demo.DemoChatRepository
import com.vector.core.messaging.*
import com.vector.core.profile.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MessagingRepositoryTest {
    @Test fun changingReadPolicyRetriesOnlyTheCurrentViewport() = runTest {
        val auth = Auth()
        val client = Client().apply { pages[0] = listOf(message(10), message(20)); suppressViews = true }
        val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        client.event(ChatUpdate.Snapshot(chat().let { it.copy(chat = it.chat.copy(unread = 0)) })); runCurrent()
        repo.openConversation(-100); runCurrent()
        repo.viewMessages(-100, listOf(10)); runCurrent()
        repo.viewMessages(-100, listOf(20)); runCurrent()
        assertTrue(client.reportedViewport.isEmpty())
        client.suppressViews = false; client.readPolicyChanges.value++; runCurrent()
        assertEquals(listOf(20L), client.reportedViewport)
        repo.closeConversation(-100); runCurrent()
        client.readPolicyChanges.value++; runCurrent()
        assertEquals(listOf(20L), client.reportedViewport)
    }
    @Test fun channelMetadataUpdatesKeepMessageIdentityAndNeverReportReads() = runTest {
        val auth = Auth()
        val poll = MessagePoll(40, "Choose", listOf(MessagePollOption("One", false, 0)), null, false, true)
        val client = Client().apply {
            pages[0] = listOf(message(10).copy(channelPost = ChannelPost(views = 12), poll = poll))
        }
        val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        val record = chat()
        client.event(ChatUpdate.Snapshot(record.copy(chat = record.chat.copy(kind = ChatKind.Channel, unread = 0))))
        runCurrent()
        repo.openConversation(-100); runCurrent()
        client.event(ChatUpdate.PinnedMessage(-100, 10, true))
        client.event(ChatUpdate.Reactions(-100, 10, listOf(MessageReaction("👍", 1)), ChannelPost(15, 2, 1)))
        val updatedPoll = poll.copy(voters = 1, options = listOf(MessagePollOption("One", true, 100)))
        client.event(ChatUpdate.Content(-100, 10, updatedPoll.question, poll = updatedPoll)); runCurrent()
        val post = repo.messages.value.single()
        assertEquals(10L, post.id)
        assertEquals(ChannelPost(15, 2, 1, true), post.channelPost)
        assertEquals(updatedPoll, post.poll)
        assertEquals(1, post.reactions.single().count)
        assertTrue(client.receipts.isEmpty())
        assertFalse(client.calls.any { it.startsWith("view:") })
    }

    @Test fun pendingSendReportsOnlyOnSuccessAndDoesNotReplayAcrossReconnect() = runTest {
        val auth = Auth(); val client = Client().apply { pages[0] = listOf(message(10)) }
        val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        client.event(ChatUpdate.Snapshot(chat().let { it.copy(chat = it.chat.copy(unread = 0)) })); runCurrent()
        repo.openConversation(-100); runCurrent()
        repo.send(-100, "pending"); runCurrent()
        assertTrue(client.receipts.isEmpty())
        client.event(ChatUpdate.Upsert(message(1002, Delivery.Sent), oldId = 1000)); runCurrent()
        assertEquals(listOf(10L to com.vector.core.ghost.ReadReportOrigin.AfterSending), client.receipts)
        client.event(ChatUpdate.Upsert(message(20), isNew = true)); runCurrent()
        client.sent = message(2000, Delivery.Sending)
        repo.send(-100, "offline transition"); runCurrent()
        client.connection.value = ProfileConnection.WaitingForNetwork; runCurrent()
        client.connection.value = ProfileConnection.Ready; runCurrent()
        client.event(ChatUpdate.Upsert(message(2002, Delivery.Sent), oldId = 2000)); runCurrent()
        assertEquals(1, client.receipts.size)
        repo.enteredText(-100); repo.enteredText(-100); runCurrent()
        assertEquals(20L to com.vector.core.ghost.ReadReportOrigin.AfterTyping, client.receipts.last())
        assertEquals(2, client.receipts.size)
    }
    @Test fun arrivalsSampleTheViewportAndAcceptedSendsCarryTheirOwnTarget() = runTest {
        val auth = Auth()
        val client = Client().apply { pages[0] = listOf(message(10)) }
        val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        val arrivals = mutableListOf<MessageArrival>()
        backgroundScope.launch { repo.arrivals.collect { arrivals += it } }
        auth.ready(true); runCurrent()
        client.event(ChatUpdate.Snapshot(chat().let { it.copy(chat = it.chat.copy(unread = 0)) })); runCurrent()
        repo.openConversation(-100); runCurrent()
        repo.reportViewport(-100, nearLatest = true, scrolling = false)
        client.event(ChatUpdate.Upsert(message(20), isNew = true)); runCurrent()
        repo.reportViewport(-100, nearLatest = false, scrolling = true)
        client.event(ChatUpdate.Upsert(message(30), isNew = true)); runCurrent()
        assertEquals(SendResult.Sent, repo.send(-100, "Synthetic send")); runCurrent()
        assertEquals(listOf(20L, 30L, 1000L), arrivals.map { it.messageId })
        assertTrue(arrivals[0].followLatest)
        assertFalse(arrivals[1].followLatest)
        assertTrue(arrivals[2].localSend)
    }

    @Test fun reopeningCachedChatUsesNewUnreadBoundaryThenClearsItWhenRead() = runTest {
        val auth = Auth()
        val client = Client().apply {
            pages[0] = listOf(message(10), message(20), message(30))
            pages[20] = listOf(message(20), message(30), message(40))
        }
        val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        val record = chat()
        client.event(ChatUpdate.Snapshot(record.copy(chat = record.chat.copy(unread = 0), lastMessageId = 40))); runCurrent()
        repo.openConversation(-100); runCurrent()
        repo.closeConversation(-100); runCurrent()
        client.event(ChatUpdate.Unread(-100, 2, 20)); runCurrent()
        repo.openConversation(-100); runCurrent()
        assertEquals(30L, repo.history.value.initialMessageId)
        repo.closeConversation(-100); runCurrent()
        client.event(ChatUpdate.Unread(-100, 0, 40)); runCurrent()
        repo.openConversation(-100); runCurrent()
        assertNull(repo.history.value.initialMessageId)
        assertNull(repo.history.value.unreadMessageId)
    }

    private class Auth : AuthenticationRepository {
        override val state = MutableStateFlow(AuthState(AuthStep.Phone))
        override fun start() = Unit
        override suspend fun submit(action: AuthAction) = Unit
        fun ready(value: Boolean) { state.value = AuthState(if (value) AuthStep.Ready else AuthStep.LoggingOut) }
    }
    private class Client : TelegramMessagingClient {
        val events = Channel<ChatUpdate>(Channel.UNLIMITED)
        override val updates = events.receiveAsFlow()
        override val connection = MutableStateFlow(ProfileConnection.Ready)
        val calls = mutableListOf<String>()
        val receipts = mutableListOf<Pair<Long, com.vector.core.ghost.ReadReportOrigin>>()
        override suspend fun reportReadInteraction(chatId: Long, id: Long, origin: com.vector.core.ghost.ReadReportOrigin): Boolean {
            receipts += id to origin
            return true
        }
        val pages = mutableMapOf<Long, List<Message>>()
        var historyGate: CompletableDeferred<Unit>? = null
        var sendGate: CompletableDeferred<Unit>? = null
        var viewGate: CompletableDeferred<Unit>? = null
        var suppressViews = false
        override val readPolicyChanges = MutableStateFlow(0L)
        val reportedViewport = mutableListOf<Long>()
        override suspend fun reportViewportRead(chatId: Long, ids: List<Long>): Boolean {
            if (suppressViews) return false
            view(chatId, ids)
            reportedViewport += ids
            return true
        }
        var failure = false
        var sent = message(1000, Delivery.Sending)
        override suspend fun loadChats(archived: Boolean, limit: Int): Boolean { calls += "load:$archived"; return false }
        override suspend fun history(chatId: Long, fromId: Long, limit: Int): List<Message> {
            calls += "history:$chatId:$fromId:$limit"
            val page = pages[fromId].orEmpty().map { it.copy(chatId = chatId) }
            historyGate?.await(); if (failure) throw MessagingException(MessagingFailure.Network)
            return page
        }
        override suspend fun sendText(chatId: Long, text: String, replyTo: Long?): Message {
            calls += "send"; val result = sent.copy(chatId = chatId); sendGate?.await()
            if (failure) throw MessagingException(MessagingFailure.Network)
            return result
        }
        override suspend fun sendVoice(chatId: Long, clip: com.vector.core.audio.VoiceClip, replyTo: Long?): Message {
            calls += "voice"
            sendGate?.await()
            if (failure) throw MessagingException(MessagingFailure.Network)
            return sent.copy(chatId = chatId)
        }
        override suspend fun resend(chatId: Long, messageId: Long): List<Message> { calls += "retry"; return listOf(sent.copy(chatId = chatId)) }
        override suspend fun removePreserved(chatId: Long, messageId: Long) { calls += "local-delete:$messageId" }
        override suspend fun openChat(chatId: Long) { calls += "open:$chatId" }
        override suspend fun closeChat(chatId: Long) { calls += "close:$chatId" }
        override suspend fun view(chatId: Long, ids: List<Long>) {
            if (suppressViews) return
            viewGate?.await()
            calls += "view:${ids.size}"
        }
        override suspend fun pin(chatId: Long, archived: Boolean, pinned: Boolean) { calls += "pin:$pinned" }
        override suspend fun archive(chatId: Long, archived: Boolean) { calls += "archive:$archived" }
        override suspend fun downloadAvatar(fileId: Int) = ProfilePhoto(fileId)
    }
    private fun chat(id: Long = -100, order: Long = 10, archived: Boolean = false, pinned: Boolean = false) =
        TelegramChat(Chat(id, "Synthetic", "Preview", "12:00", unread = 5), listOf(ChatPosition(archived, order, pinned)))
    private suspend fun Client.event(update: ChatUpdate) { events.send(update) }
    @Test fun voiceSubmissionUsesNativePendingAndDoesNotInventDeliveryOrCrossSessions() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent(); client.event(ChatUpdate.Snapshot(chat())); runCurrent(); repo.openConversation(-100); runCurrent()
        val clip = com.vector.core.audio.VoiceClip("/fixture/voice.ogg", 2, listOf(0, 31))
        assertEquals(SendResult.Sent, repo.sendVoice(-100, clip, null))
        assertEquals(Delivery.Sending, repo.messages.value.single().delivery)
        assertEquals(1, client.calls.count { it == "voice" })
        client.failure = true
        assertEquals(SendResult.Uncertain, repo.sendVoice(-100, clip, null))
        auth.ready(false); runCurrent()
        assertEquals(SendResult.Unsupported, repo.sendVoice(-100, clip, null))
        assertTrue(repo.messages.value.none { it.chatId == -100L })
    }
    @Test fun signedInSourceNeverMergesDemoAndStartupEventsAreRetained() = runTest {
        val auth = Auth(); val client = Client()
        client.event(ChatUpdate.Snapshot(chat()))
        val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        runCurrent(); assertFalse(repo.status.value.live); assertTrue(repo.chats.value.any { it.id == 1L })
        auth.ready(true); runCurrent()
        assertTrue(repo.status.value.live); assertEquals(listOf(-100L), repo.chats.value.map { it.id })
        assertEquals(2, client.calls.count { it.startsWith("load:") })
        auth.ready(false); runCurrent()
        assertFalse(repo.status.value.live); assertFalse(repo.chats.value.any { it.id == -100L }); assertTrue(repo.messages.value.all { it.chatId > 0 })
    }
    @Test fun positionsDriveOrderPinArchiveRemovalAndUnreadIsServerOwned() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        client.event(ChatUpdate.Snapshot(chat(-100, 900))); client.event(ChatUpdate.Snapshot(chat(-200, 800))); runCurrent()
        assertEquals(listOf(-100L, -200L), repo.chats.value.map { it.id })
        repo.markRead(-100); assertEquals(5, repo.chats.value.first().unread)
        client.event(ChatUpdate.Unread(-100, 2)); client.event(ChatUpdate.Position(-200, ChatPosition(false, 1000, true))); runCurrent()
        assertEquals(-200L, repo.chats.value.first().id); assertTrue(repo.chats.value.first().pinned)
        assertEquals(2, repo.chats.value.last().unread)
        repo.toggleArchive(-100); runCurrent(); assertFalse(repo.chats.value.last().archived)
        client.event(ChatUpdate.Position(-100, ChatPosition(false, 0, false))); client.event(ChatUpdate.Position(-100, ChatPosition(true, 20, false))); runCurrent()
        assertTrue(repo.chats.value.find { it.id == -100L }!!.archived)
        client.event(ChatUpdate.Position(-100, ChatPosition(true, 0, false))); runCurrent()
        assertEquals(listOf(-200L), repo.chats.value.map { it.id })
    }
    @Test fun historyPagesDeduplicateCursorAndAreBoundedWithoutTreatingShortPagesAsEnd() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        client.pages[0] = (451L..500L).map { message(it) }
        auth.ready(true); runCurrent(); repo.openConversation(-100); runCurrent()
        assertEquals(50, repo.messages.value.size); assertTrue(repo.history.value.hasMore)
        repeat(9) {
            val from = repo.messages.value.first().id
            client.pages[from] = ((from - 49).coerceAtLeast(1)..from).map { message(it) }
            repo.loadOlder(-100); runCurrent()
            assertTrue(repo.messages.value.size <= SessionChatRepository.WINDOW)
            assertEquals(repo.messages.value.size, repo.messages.value.map { it.id }.distinct().size)
        }
        val from = repo.messages.value.first().id
        client.pages[from] = listOf(message(from - 1), message(from)) // A short page with progress isn't end.
        repo.loadOlder(-100); runCurrent(); assertTrue(repo.history.value.hasMore)
        val last = repo.messages.value.first().id
        client.pages[last] = listOf(message(last)); repo.loadOlder(-100); runCurrent(); assertFalse(repo.history.value.hasMore)
        assertTrue(client.calls.filter { it.startsWith("history:") }.all { it.endsWith(":50") })
        client.event(ChatUpdate.Upsert(message(9000))); runCurrent()
        assertTrue(repo.messages.value.none { it.id == 9000L }) // No artificial gap while reading an evicted older window.
        client.pages[0] = listOf(message(9000)); repo.latest(-100); runCurrent()
        assertEquals(listOf(9000L), repo.messages.value.map { it.id })
    }
    @Test fun contentAndDeletionUpdatesWinOverInflightHistory() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        client.pages[0] = listOf(message(10), message(11)); client.historyGate = CompletableDeferred()
        repo.openConversation(-100); runCurrent()
        client.event(ChatUpdate.Upsert(message(10).copy(text = "Edited fixture")))
        client.event(ChatUpdate.Deleted(-100, listOf(11))); runCurrent()
        client.historyGate!!.complete(Unit); runCurrent()
        assertEquals(listOf(10L), repo.messages.value.map { it.id }); assertEquals("Edited fixture", repo.messages.value.single().text)
    }
    @Test fun sendsUseTdlibStatesAndSucceededReplacementCannotResurrectTemporaryMessages() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent(); client.event(ChatUpdate.Snapshot(chat())); runCurrent(); repo.openConversation(-100); runCurrent()
        client.sendGate = CompletableDeferred()
        val result = async { repo.send(-100, "Synthetic text") }; runCurrent()
        client.event(ChatUpdate.Upsert(message(1001, Delivery.Sent), oldId = 1000)); runCurrent()
        client.sendGate!!.complete(Unit); runCurrent(); assertEquals(SendResult.Sent, result.await())
        assertEquals(listOf(1001L), repo.messages.value.map { it.id }); assertEquals(Delivery.Sent, repo.messages.value.single().delivery)
        client.event(ChatUpdate.ReadOutbox(-100, 1001)); runCurrent(); assertEquals(Delivery.Read, repo.messages.value.single().delivery)
    }
    @Test fun sameIdFailureStaysVisibleAndRetryRespectsTdlibPermissionsAndDelay() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent(); repo.openConversation(-100); runCurrent()
        client.event(ChatUpdate.Upsert(message(10, Delivery.Failed).copy(canRetry = true, retryAt = Long.MAX_VALUE), oldId = 10)); runCurrent()
        assertEquals(Delivery.Failed, repo.messages.value.single().delivery)
        repo.retry(-100, 10); runCurrent(); assertFalse("retry" in client.calls)
        client.event(ChatUpdate.Upsert(message(10, Delivery.Failed).copy(canRetry = true))); runCurrent()
        repo.retry(-100, 10); runCurrent(); assertTrue("retry" in client.calls)
    }
    @Test fun logoutInvalidatesPendingSendsAndClearsRealHistory() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent(); client.event(ChatUpdate.Snapshot(chat())); runCurrent(); repo.openConversation(-100); runCurrent()
        client.sendGate = CompletableDeferred(); val result = async { repo.send(-100, "Synthetic") }; runCurrent()
        val session = repo.status.value.session
        auth.ready(false); runCurrent(); client.sendGate!!.complete(Unit); runCurrent()
        // The request was already issued before logout; rejection/delivery cannot be assumed.
        assertEquals(SendResult.Uncertain, result.await()); assertTrue(repo.status.value.session > session)
        assertTrue(repo.messages.value.none { it.chatId == -100L })
    }
    @Test fun validationAndUnknownSendOutcomeNeverCreateDeliveredMessages() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent(); client.event(ChatUpdate.Snapshot(chat())); runCurrent()
        assertEquals(SendResult.Empty, repo.send(-100, " "))
        assertEquals(SendResult.TooLong, repo.send(-100, "x".repeat(4097)))
        assertEquals(SendResult.Unsupported, repo.send(-100, "file", attachment = Attachment("Fixture", "local", "text/plain")))
        client.failure = true
        assertEquals(SendResult.Uncertain, repo.send(-100, "Synthetic")); assertTrue(repo.messages.value.isEmpty())
    }
    @Test fun visibleReadsAreDeduplicatedAndRestrictionChangesHideExistingAndFutureContent() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent(); client.event(ChatUpdate.Snapshot(chat().copy(peerId = 42, supergroup = true))); runCurrent()
        repo.openConversation(-100); runCurrent(); client.event(ChatUpdate.Upsert(message(10))); runCurrent()
        repo.viewMessages(-100, listOf(10)); repo.viewMessages(-100, listOf(10)); runCurrent()
        assertEquals(1, client.calls.count { it.startsWith("view:") })
        client.event(ChatUpdate.Access(42, true, true)); runCurrent()
        assertTrue(repo.messages.value.isEmpty()); assertEquals("Content unavailable", repo.chats.value.single().preview)
        client.event(ChatUpdate.Upsert(message(11))); runCurrent(); assertTrue(repo.messages.value.isEmpty())
        assertEquals(SendResult.Forbidden, repo.send(-100, "Synthetic"))
    }
    @Test fun openingHistoryAndClosingDoNotReportReadsUntilMessagesAreActuallyVisible() = runTest {
        val auth = Auth(); val client = Client(); val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent(); client.event(ChatUpdate.Snapshot(chat())); runCurrent()
        client.pages[0] = listOf(message(10))
        repo.markRead(-100); repo.openConversation(-100); runCurrent()
        assertTrue(client.calls.none { it.startsWith("view:") })
        assertEquals(5, repo.chats.value.single().unread)
        repo.viewMessages(-100, listOf(10)); runCurrent()
        assertEquals(1, client.calls.count { it.startsWith("view:") })
        assertEquals(5, repo.chats.value.single().unread) // A local callback cannot fabricate server read state.
        repo.closeConversation(-100); runCurrent(); repo.viewMessages(-100, listOf(10)); runCurrent()
        assertEquals(1, client.calls.count { it.startsWith("view:") })
        client.event(ChatUpdate.Unread(-100, 0)); runCurrent(); assertEquals(0, repo.chats.value.single().unread)
    }
    @Test fun suppressedViewportReportsAreNotReplayedAndClosingCancelsPendingReports() = runTest {
        val auth = Auth()
        val client = Client().apply { pages[0] = listOf(message(10), message(20), message(30)) }
        val repo = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        auth.ready(true); runCurrent()
        client.event(ChatUpdate.Snapshot(chat())); runCurrent()
        repo.openConversation(-100); runCurrent()

        client.suppressViews = true
        repo.viewMessages(-100, listOf(10)); runCurrent()
        client.suppressViews = false
        client.connection.value = ProfileConnection.Connecting
        runCurrent()
        client.connection.value = ProfileConnection.Ready
        repo.viewMessages(-100, listOf(10)); runCurrent()
        assertTrue(client.calls.none { it.startsWith("view:") })

        val gate = CompletableDeferred<Unit>()
        client.viewGate = gate
        repo.viewMessages(-100, listOf(20)); runCurrent()
        repo.closeConversation(-100)
        gate.complete(Unit); runCurrent()
        assertTrue(client.calls.none { it.startsWith("view:") })
        assertEquals(5, repo.chats.value.single().unread)

        repo.openConversation(-100); runCurrent()
        repo.viewMessages(-100, listOf(30)); runCurrent()
        assertEquals(1, client.calls.count { it == "view:1" })
    }

    @Test fun antiDeleteCopiesKeepIdentityAndOrderWithoutServerReadsOrReactions() = runTest {
        val auth=Auth(); val client=Client(); val repo=SessionChatRepository(auth,client,DemoChatRepository(),backgroundScope)
        client.pages[0]=listOf(message(30),message(20),message(10))
        auth.ready(true);runCurrent();client.event(ChatUpdate.Snapshot(chat()));runCurrent();repo.openConversation(-100);runCurrent()
        val preserved=message(20).copy(localCopy=true,localHighlight=true)
        client.event(ChatUpdate.Deleted(-100,listOf(20),listOf(preserved)));runCurrent()
        assertEquals(listOf(10L,20L,30L),repo.messages.value.map { it.id })
        assertEquals(1,repo.messages.value.count { it.localCopy })
        repo.viewMessages(-100,listOf(20));repo.toggleReaction(-100,20,"❤");runCurrent()
        assertTrue(client.calls.none { it.startsWith("view:") })
        assertNull(repo.reactionError.value)
        repo.deleteLocalCopy(-100,20);runCurrent()
        assertEquals(listOf(10L,30L),repo.messages.value.map { it.id })
        assertTrue("local-delete:20" in client.calls)
    }
    @Test fun antiDeleteClearKeepsLiveMessagesAndAccountTransitionsRemoveCopies() = runTest {
        val auth=Auth();val client=Client();val repo=SessionChatRepository(auth,client,DemoChatRepository(),backgroundScope)
        client.pages[0]=listOf(message(10),message(20),message(30))
        auth.ready(true);runCurrent();client.event(ChatUpdate.Snapshot(chat()));runCurrent();repo.openConversation(-100);runCurrent()
        client.event(ChatUpdate.Deleted(-100,listOf(10,20),listOf(message(10).copy(localCopy=true),message(20).copy(localCopy=true))));runCurrent()
        assertEquals(2,repo.messages.value.count { it.localCopy })
        client.event(ChatUpdate.LocalCopiesChanged(-100));runCurrent()
        assertEquals(listOf(30L),repo.messages.value.map { it.id })
        client.event(ChatUpdate.Deleted(-100,listOf(30),listOf(message(30).copy(localCopy=true))));runCurrent()
        auth.ready(false);runCurrent()
        assertTrue(repo.messages.value.none { it.localCopy })
    }
    @Test fun antiDeleteOpeningPageCannotOverwriteAConcurrentPreservedDeletion() = runTest {
        val auth=Auth();val client=Client();val repo=SessionChatRepository(auth,client,DemoChatRepository(),backgroundScope)
        auth.ready(true);runCurrent()
        val record=chat();client.event(ChatUpdate.Snapshot(record.copy(chat=record.chat.copy(unread=0))));runCurrent()
        client.pages[0]=listOf(message(20),message(10));client.historyGate=CompletableDeferred()
        repo.openConversation(-100);runCurrent()
        client.event(ChatUpdate.Upsert(message(20)));runCurrent()
        client.event(ChatUpdate.Deleted(-100,listOf(20),listOf(message(20).copy(localCopy=true))));runCurrent()
        client.historyGate!!.complete(Unit);runCurrent()
        assertEquals(listOf(10L,20L),repo.messages.value.map {it.id})
        assertTrue(repo.messages.value.single {it.id==20L}.localCopy)
    }
    companion object {
        private fun message(id: Long, delivery: Delivery = Delivery.Received) = Message(id, -100, "Synthetic fixture", "12:00", delivery)
    }
}

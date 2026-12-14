package com.vector.messenger

import com.vector.core.*
import com.vector.core.account.*
import com.vector.core.auth.*
import com.vector.core.ghost.PrivacyCapability
import com.vector.core.ghost.ReadReportOrigin
import com.vector.core.identity.*
import com.vector.core.media.*
import com.vector.core.model.*
import com.vector.core.messaging.*
import com.vector.core.profile.*
import com.vector.core.provider.*
import com.vector.messenger.telegram.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlin.coroutines.CoroutineContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultCoreTelegramTest {
    @Test fun ghostClassifiesOnlySupportedIndicatorRequests() {
        fun activity(request: String, hint: String?) =
            com.vector.messenger.telegram.provider.telegramGhostActivity(request, hint)
        assertEquals(com.vector.core.ghost.GhostActivity.Typing, activity("sendChatAction", "chatActionTyping"))
        assertEquals(com.vector.core.ghost.GhostActivity.RecordingVideoNote, activity("sendChatAction", "chatActionRecordingVideoNote"))
        assertEquals(com.vector.core.ghost.GhostActivity.Uploading, activity("sendChatAction", "chatActionUploadingDocument"))
        assertEquals(com.vector.core.ghost.GhostActivity.UploadingRecording, activity("sendChatAction", "chatActionUploadingVoiceNote"))
        assertEquals(com.vector.core.ghost.GhostActivity.Cancel, activity("sendChatAction", "chatActionCancel"))
        for (request in listOf("sendMessage", "sendMessageAlbum", "preliminaryUploadFile", "viewMessages")) {
            assertNull(activity(request, "chatActionUploadingDocument"))
        }
        assertNull(activity("sendChatAction", "chatActionChoosingSticker"))
    }

    @Test fun ghostReadGateProtectsDirectChats() =
        assertReadGate("chatTypePrivate", userId = 42, expectedPeer = 42)

    @Test fun secretChatsUseTheSameContactPolicyInsteadOfBeingPermanentlyBlocked() {
        assertReadGate("chatTypeSecret", userId = 42, expectedPeer = 42)
        assertEquals(-1L, telegramPrivacyPeer("chatTypeSecret", 0))
        assertEquals(-1L, telegramPrivacyPeer("unknownFutureChat", 42))
    }

    @Test fun ghostReadGateProtectsBasicGroupsAndSupergroups() {
        assertReadGate("chatTypeBasicGroup", userId = 0, expectedPeer = 0)
        assertReadGate("chatTypeSupergroup", userId = 0, expectedPeer = 0)
    }

    @Test fun ghostReadGateProtectsChannelsUsingTdlibsSupergroupChatType() =
        assertReadGate("chatTypeSupergroup", userId = 0, expectedPeer = 0)

    private fun assertReadGate(type: String, userId: Long, expectedPeer: Long) {
        assertTrue(PrivacyCapability.ReadReporting in TelegramPrivacyCapabilities)
        assertEquals(expectedPeer, telegramPrivacyPeer(type, userId))
        assertFalse(telegramMayReportRead("openChat", ReadReportOrigin.Automatic) { false })
        assertFalse(telegramMayReportRead("viewMessages", ReadReportOrigin.Automatic) { false })
        assertTrue(telegramMayReportRead("openChat", ReadReportOrigin.Automatic) { true })
        assertTrue(telegramMayReportRead("viewMessages", ReadReportOrigin.Automatic) { true })
        assertTrue(telegramMayReportRead("viewMessages", ReadReportOrigin.Explicit) { error("Explicit action checked automatic policy") })
        assertFalse(telegramMayReportRead("openChat", ReadReportOrigin.Explicit) { false })
        assertTrue(telegramMayReportRead("getChatHistory", ReadReportOrigin.Automatic) { error("History checked read policy") })
    }

    internal class Auth : AuthenticationRepository {
        override val state = MutableStateFlow(AuthState(AuthStep.Ready))
        override fun start() = error("Provider must never start authentication")
        override suspend fun submit(action: AuthAction) = error("Provider must never submit authentication")
    }
    internal class Source : ChatRepository {
        override val chats = MutableStateFlow(listOf(Chat(1, "Test", "Preview", "12:00", unread = 3, order = 100, lastActivityEpochSeconds = 123)))
        override val messages = MutableStateFlow(listOf(Message(10, 1, "text", "12:00", Delivery.Sent)))
        override val status = MutableStateFlow(ChatStatus(live = true, session = 1))
        override val history = MutableStateFlow(HistoryState(chatId = 1))
        override val reactionError = MutableStateFlow<String?>(null)
        var sends = 0; var edits = 0; var reactions = 0; var reads = 0; var opens = 0
        var serverDeletes = 0; var localDeletes = 0
        var sendResult: SendResult = SendResult.Sent
        var photoCalls = 0; var voiceCalls = 0; var videoCalls = 0; var expressionCalls = 0; var forwardCalls = 0; var cancelCalls = 0
        var photos = emptyList<UploadPhoto>(); var caption = ""; var album = false; var reply: Long? = null
        var voice: com.vector.core.audio.VoiceClip? = null; var video: VideoNoteClip? = null; var expression: ExpressionMessage? = null
        var forwardedIds = emptyList<Long>(); var forwardedDestination = 0L; var forwardAllowed = true
        override suspend fun canForward(chatId: Long, ids: List<Long>): CoreResult<Boolean> = CoreResult.Success(forwardAllowed)
        override suspend fun forwardMessages(from: Long, ids: List<Long>, destination: Long): SendResult {
            forwardCalls++; forwardedIds = ids; forwardedDestination = destination; return sendResult
        }
        override suspend fun sendPhotos(chatId: Long, photos: List<UploadPhoto>, caption: String, album: Boolean, replyTo: Long?): PhotoSendResult {
            photoCalls++; this.photos = photos; this.caption = caption; this.album = album; reply = replyTo
            return PhotoSendResult(if (sendResult == SendResult.Sent) photos.size else 0, sendResult)
        }
        override suspend fun sendExpression(chatId: Long, content: ExpressionMessage, replyTo: Long?): SendResult {
            expressionCalls++; expression = content; reply = replyTo; return sendResult
        }
        override suspend fun sendVoice(chatId: Long, clip: com.vector.core.audio.VoiceClip, replyTo: Long?): SendResult {
            voiceCalls++; voice = clip; reply = replyTo; return sendResult
        }
        override suspend fun sendVideoNote(chatId: Long, clip: VideoNoteClip, replyTo: Long?): VideoNoteSubmission {
            videoCalls++; video = clip; reply = replyTo; return VideoNoteSubmission(sendResult, 100, 200)
        }
        override fun cancelPhotoSend(chatId: Long, messageId: Long) { cancelCalls++ }
        override suspend fun send(chatId: Long, text: String, replyTo: Long?, attachment: Attachment?): SendResult { sends++; return sendResult }
        override suspend fun editText(chatId: Long, messageId: Long, text: String): SendResult { edits++; return SendResult.Sent }
        override suspend fun deletionPermissions(chatId: Long, targets: List<MessageDeleteTarget>) = MessageDeletePermissions(true, targets.any { !it.localCopy })
        override suspend fun deleteMessages(chatId: Long, targets: List<MessageDeleteTarget>, forEveryone: Boolean): MessageDeleteResult {
            serverDeletes += targets.count { !it.localCopy }; localDeletes += targets.count { it.localCopy }
            return MessageDeleteResult(targets.map { it.id }.toSet())
        }
        override fun toggleReaction(chatId: Long, messageId: Long, reaction: String) { reactions++ }
        override fun markRead(chatId: Long) = Unit
        override fun toggleArchive(chatId: Long) = Unit
        override fun togglePin(chatId: Long) = Unit
        override fun viewMessages(chatId: Long, messageIds: List<Long>) { reads++ }
        override fun openConversation(chatId: Long) { opens++ }
        override suspend fun historyOperation(chatId: Long, command: HistoryCommand, loading: suspend () -> Unit): RepositoryHistoryResult {
            if (command == HistoryCommand.Open) openConversation(chatId)
            return RepositoryHistoryResult(CoreHistoryStage.PageLoaded, history.value, 10, 10)
        }
    }
    internal class Fixture(scope: TestScope, projectionDispatcher: CoroutineDispatcher = StandardTestDispatcher(scope.testScheduler),
        mediaState: (() -> StateFlow<MediaState>)? = null) {
        val source = Source(); val auth = Auth()
        val owner = MutableStateFlow<Long?>(7)
        val connection = MutableStateFlow(ProfileConnection.Ready)
        val profile = MutableStateFlow(ProfileState(authenticated = true))
        val diagnostics = CoreDiagnostics()
        val provider = TelegramProvider(source, auth, owner, connection, profile, scope.backgroundScope, diagnostics,
            StandardTestDispatcher(scope.testScheduler), projectionDispatcher, mediaState)
        val registry = ProviderRegistry(listOf(provider))
        val accounts = AccountManager(registry, scope.backgroundScope, diagnostics)
        val engine = MessagingEngine(registry, accounts, diagnostics, scope.backgroundScope)
        val chat = TelegramIds.chat(TelegramIds.account(7), 1)
        val message = CoreMessageRef(TelegramIds.message(chat, 10))
    }
    @Test fun telegramIdsPreserveSignedAndLargeRemoteNumbers() {
        val account = TelegramIds.account(9007199254740993)
        val chat = TelegramIds.chat(account, -1001234567890)
        val message = TelegramIds.message(chat, Long.MAX_VALUE)
        assertEquals(-1001234567890, TelegramIds.remoteChat(chat))
        assertEquals(Long.MAX_VALUE, TelegramIds.remoteMessage(message))
        assertNull(TelegramIds.remoteChat(chat.copy(remoteId = "01")))
        assertNull(TelegramIds.remoteChat(chat.copy(accountId = account.copy(providerId = ProviderId("other")))))
    }
    @Test fun networkLossIsNotLogoutAndAuthIsNeverRestarted() = runTest {
        val f = Fixture(this); runCurrent()
        assertEquals(1, f.accounts.active().size)
        f.connection.value = ProfileConnection.WaitingForNetwork; runCurrent()
        assertEquals(AccountStatus.Reconnecting, f.accounts.accounts.value.single().status)
        assertEquals(AccountAuthentication.Authorized, f.accounts.accounts.value.single().authentication)
        f.auth.state.value = AuthState(AuthStep.LoggingOut); f.owner.value = null; runCurrent()
        assertTrue(f.accounts.accounts.value.isEmpty())
        assertNull(f.provider.currentAccount())
    }
    @Test fun chatProjectionPreservesSourceOrderAndSharesOneSourceCollector() = runTest {
        val f = Fixture(this)
        val first = backgroundScope.launch { f.provider.observeChats(f.chat.accountId).collect() }
        val second = backgroundScope.launch { f.provider.observeChats(f.chat.accountId).collect() }
        runCurrent()
        assertEquals(1, f.source.chats.subscriptionCount.value)
        val row = f.provider.observeChats(f.chat.accountId).first().single()
        assertSame(f.source.chats.value.single(), (row.providerData as TelegramChatData).value)
        assertEquals(3, row.unread); assertEquals(123L, row.lastActivityEpochSeconds)
        first.cancel(); second.cancel(); runCurrent()
        assertEquals(0, f.source.chats.subscriptionCount.value)
    }
    @Test fun messageProjectionReusesUnchangedObjectsAndSeparatesLocalOrigins() = runTest {
        val f = Fixture(this)
        val retained = f.source.messages.value.single().copy(id = 11, localCopy = true)
        f.source.messages.value = f.source.messages.value + retained
        var rows = emptyList<CoreMessage>()
        backgroundScope.launch { f.provider.observeMessages(f.chat).collect { rows = it } }; runCurrent()
        val original = rows[0]
        assertEquals(CoreMessageOrigin.AntiDelete, rows[1].origin)
        assertEquals(CorePermission.Denied, rows[1].permissions.react)
        f.source.messages.value = listOf(f.source.messages.value[0], retained.copy(text = "changed")); runCurrent()
        assertSame(original, rows[0])
        f.owner.value = null; runCurrent(); assertTrue(rows.isEmpty())
    }
    @Test fun mediaAndUnsupportedTypesAreStructuredWithoutLosingLegacyPayload() = runTest {
        val f = Fixture(this)
        val photo = f.source.messages.value.single().copy(media = TelegramMedia(MediaKind.Photo, MediaFile(5), "Photo", "image/jpeg"),
            customEmoji = listOf(CustomEmoji(0, 2, 123)))
        f.source.messages.value = listOf(photo, photo.copy(id = 11, media = null, providerContentType = "messagePoll"))
        var rows = emptyList<CoreMessage>()
        backgroundScope.launch { f.provider.observeMessages(f.chat).collect { rows = it } }; runCurrent()
        val content = rows[0].content as CoreMessageContent.Media
        assertEquals(CoreMediaType.Photo, content.attachment.type)
        assertEquals("customEmoji", content.caption.entities.single().type)
        assertSame(photo.media, (rows[0].providerData as TelegramMessageData).value.media)
        assertTrue(rows[1].content is CoreMessageContent.Unsupported)
    }
    @Test fun retainedDeletionNeverBecomesProviderDeletionAndForgedOriginsFail() = runTest {
        val f = Fixture(this); f.source.messages.value = listOf(f.source.messages.value.single().copy(localCopy = true)); runCurrent()
        assertTrue(f.engine.delete(f.chat, listOf(f.message), false) is CoreResult.Failure)
        val local = f.message.copy(origin = CoreMessageOrigin.AntiDelete)
        assertTrue(f.engine.delete(f.chat, listOf(local), false) is CoreResult.Success)
        assertEquals(0, f.source.serverDeletes); assertEquals(1, f.source.localDeletes)
        assertEquals(CoreResult.Failure(ProviderError.PermissionDenied), f.engine.delete(f.chat, listOf(local), true))
    }
    @Test fun queuedOperationsAndUncertainSendKeepTheirActualMeaning() = runTest {
        val f = Fixture(this); runCurrent()
        assertEquals(CoreResult.Success(CommandReceipt.Accepted), f.engine.react(f.message, "👍"))
        assertEquals(1, f.source.reactions)
        f.source.sendResult = SendResult.Uncertain
        assertEquals(CoreResult.Failure(ProviderError.OutcomeUnknown), f.engine.sendText(f.chat, "test"))
        f.auth.state.value = AuthState(AuthStep.LoggingOut)
        assertTrue(f.provider.sendText(f.chat, "test", null) is CoreResult.Failure)
        assertEquals(1, f.source.sends)
    }
    @Test fun existingUiBridgeExercisesCoreStreamsAndCommandsWithoutDuplicatingSends() = runTest {
        val f = Fixture(this)
        val bridge = CoreChatRepository(f.source, f.provider, f.engine, backgroundScope)
        backgroundScope.launch { bridge.chats.collect() }
        backgroundScope.launch { bridge.messages.collect() }
        runCurrent()
        assertEquals(f.source.chats.value, bridge.chats.value)
        assertSame(f.source.messages.value.single(), bridge.messages.value.single())
        assertEquals(SendResult.Sent, bridge.send(1, "test"))
        assertEquals(SendResult.Sent, bridge.editText(1, 10, "edit"))
        bridge.openConversation(1); bridge.toggleReaction(1, 10, "👍"); runCurrent()
        assertEquals(1, f.source.sends); assertEquals(1, f.source.edits)
        assertEquals(1, f.source.opens); assertEquals(1, f.source.reactions)
    }
    @Test fun uiProjectionsStopWithoutConsumersAndResumeFromTheAuthoritativeCache() = runTest {
        val f = Fixture(this)
        val bridge = CoreChatRepository(f.source, f.provider, f.engine, backgroundScope)
        runCurrent()
        assertEquals(0, f.source.chats.subscriptionCount.value)
        assertEquals(0, f.source.messages.subscriptionCount.value)
        val before = f.diagnostics.snapshot().projections
        f.source.messages.value = f.source.messages.value + f.source.messages.value.single().copy(id = 11)
        f.source.chats.value = listOf(f.source.chats.value.single().copy(unread = 4))
        runCurrent(); assertEquals(before, f.diagnostics.snapshot().projections)
        assertTrue(f.source.status.value.live); assertEquals(2, f.source.messages.value.size)
        val chats = backgroundScope.launch { bridge.chats.collect() }
        val messages = backgroundScope.launch { bridge.messages.collect() }
        runCurrent(); assertEquals(4, bridge.chats.value.single().unread); assertEquals(2, bridge.messages.value.size)
        f.connection.value = ProfileConnection.WaitingForNetwork
        runCurrent(); assertEquals(4, bridge.chats.value.single().unread); assertEquals(2, bridge.messages.value.size)
        chats.cancel(); messages.cancel(); runCurrent()
        assertEquals(0, f.source.chats.subscriptionCount.value); assertEquals(0, f.source.messages.subscriptionCount.value)
        assertEquals(0, f.engine.diagnosticSnapshot().counters.subscriptions)
        f.owner.value = null; runCurrent()
        assertTrue(bridge.chats.value.isEmpty()); assertTrue(bridge.messages.value.isEmpty())
    }
    @Test fun newerSnapshotsCancelQueuedProjectionWorkWithoutLosingLatestRows() = runTest {
        class PausedDispatcher : CoroutineDispatcher() {
            val pending = ArrayDeque<Runnable>()
            override fun dispatch(context: CoroutineContext, block: Runnable) { pending.addLast(block) }
            fun drain() { while (pending.isNotEmpty()) pending.removeFirst().run() }
        }
        val paused = PausedDispatcher()
        val f = Fixture(this, paused)
        var rows = emptyList<com.vector.core.model.CoreChat>()
        backgroundScope.launch { f.provider.observeChats(f.chat.accountId).collect { rows = it } }
        runCurrent()
        f.source.chats.value = listOf(f.source.chats.value.single().copy(title = "Latest"))
        runCurrent()
        repeat(3) { paused.drain(); runCurrent() }
        assertEquals("Latest", rows.single().title)
        assertTrue(f.diagnostics.snapshot().canceledProjections > 0)
    }
    @Test fun logoutDuringProjectionCannotPublishSignedOutDemoRowsAsTelegramChats() = runTest {
        class PausedDispatcher : CoroutineDispatcher() {
            val pending = ArrayDeque<Runnable>()
            override fun dispatch(context: CoroutineContext, block: Runnable) { pending.addLast(block) }
            fun drain() { while (pending.isNotEmpty()) pending.removeFirst().run() }
        }
        val paused = PausedDispatcher()
        val f = Fixture(this, paused)
        val seen = mutableListOf<List<com.vector.core.model.CoreChat>>()
        backgroundScope.launch { f.provider.observeChats(f.chat.accountId).collect { seen += it } }
        runCurrent()
        assertTrue(paused.pending.isNotEmpty())
        f.source.chats.value = listOf(Chat(99, "Demo", "", ""))
        f.source.status.value = ChatStatus(live = false, session = 2)
        f.owner.value = null
        runCurrent(); paused.drain(); runCurrent()
        assertTrue(seen.all { it.isEmpty() })
    }
}

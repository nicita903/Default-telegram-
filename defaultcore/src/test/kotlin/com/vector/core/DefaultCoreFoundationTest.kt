package com.vector.core

import com.vector.core.account.*
import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.provider.*
import com.vector.core.messaging.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.channels.Channel
import com.vector.core.auth.*
import com.vector.core.profile.*
import com.vector.core.demo.DemoChatRepository
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultCoreFoundationTest {
    private fun account(provider: String = "telegram", key: String = "1") = CoreAccount(
        AccountId(ProviderId(provider), key), "Test", AccountStatus.Connected, ProviderConnectionState.Connected,
        AccountAuthentication.Authorized, null, ProviderCapabilities(setOf(CoreCapability.Text)),
    )
    private fun chat(account: AccountId, id: String, date: Long = 1, pinned: Boolean = false) = CoreChat(
        CoreChatId(account, id), "Test", "", "", 2, pinned, false, 1, CoreChatType.Direct, null, date,
        CoreChatPermissions(true, false, false, false),
    )
    private open class Provider(account: CoreAccount) : MessagingProvider, TextMessaging {
        override val providerId = account.id.providerId
        override val capabilities = account.capabilities
        override val connection = MutableStateFlow(ProviderConnectionState.Connected)
        override val accounts = MutableStateFlow(listOf(account))
        val rows = MutableStateFlow(emptyList<CoreChat>())
        var subscriptions = 0
        var sends = 0
        var lastChat: CoreChatId? = null
        var result: CoreResult<CommandReceipt> = CoreResult.Success(CommandReceipt.Submitted)
        var cancelled = false
        override fun observeChats(account: AccountId): Flow<List<CoreChat>> = flow {
            subscriptions++
            try { rows.collect { emit(it.filter { it.accountId == account }) } } finally { subscriptions-- }
        }
        override fun observeMessages(chat: CoreChatId): Flow<List<CoreMessage>> = flowOf(emptyList())
        override suspend fun sendText(chat: CoreChatId, text: String, replyTo: CoreMessageId?): CoreResult<CommandReceipt> {
            if (cancelled) throw CancellationException()
            sends++; lastChat = chat; return result
        }
    }
    private fun TestScope.engine(registry: ProviderRegistry): MessagingEngine {
        val diagnostics = CoreDiagnostics()
        return MessagingEngine(registry, AccountManager(registry, backgroundScope, diagnostics), diagnostics, backgroundScope)
    }

    @Test fun actionVisibilityRequiresRegistrationAuthorizationAndImplementation() = runTest {
        val owner = account().copy(capabilities = ProviderCapabilities(setOf(CoreCapability.Text, CoreCapability.Editing)))
        val provider = Provider(owner)
        val registry = ProviderRegistry(listOf(provider))
        val engine = engine(registry)
        assertTrue(engine.supports(owner.id, CoreCapability.Text))
        assertFalse(engine.supports(owner.id, CoreCapability.Editing))
        assertFalse(engine.supports(account("other").id, CoreCapability.Text))
        provider.accounts.value = listOf(owner.copy(capabilities = ProviderCapabilities(emptySet())))
        assertFalse(engine.supports(owner.id, CoreCapability.Text))
        provider.accounts.value = listOf(owner.copy(authentication = AccountAuthentication.Required))
        assertFalse(engine.supports(owner.id, CoreCapability.Text))
        provider.accounts.value = listOf(owner)
        registry.unregister(owner.providerId)
        assertFalse(engine.supports(owner.id, CoreCapability.Text))
    }

    @Test fun directStreamsDropRowsOutsideRequestedScope() = runTest {
        val owner = account()
        val current = chat(owner.id, "1")
        val foreign = chat(account("other").id, "1")
        val denied = CorePermission.Denied
        val message = CoreMessage(CoreMessageId(current.id, "1"), CoreMessageSender(null, CoreMessageSender.Kind.Unknown),
            CoreMessageContent.Text(CoreText("test")), false, 1, CoreMessageStatus.Received,
            CoreMessageOrigin.Provider, null, null, emptyList(), CoreMessagePermissions(denied, denied, denied, denied))
        val provider = object : Provider(owner) {
            override fun observeChats(account: AccountId) = flowOf(listOf(current, foreign))
            override fun observeMessages(chat: CoreChatId) = flowOf(listOf(message,
                message.copy(id = CoreMessageId(foreign.id, "1")),
                message.copy(id = CoreMessageId(CoreChatId(owner.id, "2"), "1"))))
        }
        val engine = engine(ProviderRegistry(listOf(provider)))
        assertEquals(listOf(current), engine.observeChats(owner.id).first())
        assertEquals(listOf(message), engine.observeMessages(current.id).first())
    }

    @Test fun identitiesAreQualifiedAndRoundTripWithoutDelimiterCollisions() {
        val a = AccountId(ProviderId("network:one"), "account:🌌")
        val c = CoreChatId(a, "12:34")
        val m = CoreMessageId(c, "9007199254740993")
        assertEquals(a, CoreIdentityCodec.account(CoreIdentityCodec.encode(a)))
        assertEquals(c, CoreIdentityCodec.chat(CoreIdentityCodec.encode(c)))
        assertEquals(m, CoreIdentityCodec.message(CoreIdentityCodec.encode(m)))
        val u = CoreUserId(a, "12:34")
        assertEquals(u, CoreIdentityCodec.user(CoreIdentityCodec.encode(u)))
        assertNotEquals(CoreIdentityCodec.encode(u), CoreIdentityCodec.encode(c))
        assertEquals(3, setOf(m, m.copy(chatId = c.copy(accountId = a.copy(accountKey = "other"))),
            m.copy(chatId = c.copy(accountId = a.copy(providerId = ProviderId("other"))))).size)
    }
    @Test fun malformedPersistenceKeysAreRejected() {
        val valid = CoreIdentityCodec.encode(CoreMessageId(CoreChatId(account().id, "2"), "3"))
        listOf("", valid + "x", valid.dropLast(1), "dc1:m:9999999999999:x", valid.replaceFirst("8:", "08:")).forEach { key ->
            assertThrows(IllegalArgumentException::class.java) { CoreIdentityCodec.message(key) }
        }
    }
    @Test fun registryRejectsDuplicatesAndCanRemoveBorrowedProviders() = runTest {
        val provider = Provider(account())
        val registry = ProviderRegistry(listOf(provider))
        assertThrows(IllegalArgumentException::class.java) { registry.register(provider) }
        assertSame(provider, registry[provider.providerId])
        registry.unregister(provider.providerId)
        assertNull(registry[provider.providerId])
        assertEquals(AccountAuthentication.Authorized, provider.accounts.value.single().authentication)
    }
    @Test fun commandsRouteByProviderAndAccountRatherThanRemoteNumber() = runTest {
        val first = Provider(account())
        val second = Provider(account("other"))
        val engine = engine(ProviderRegistry(listOf(first, second)))
        val target = CoreChatId(second.accounts.value.single().id, "42")
        assertTrue(engine.sendText(target, "test") is CoreResult.Success)
        assertEquals(0, first.sends); assertEquals(1, second.sends); assertEquals(target, second.lastChat)
        val wrongAccount = target.copy(accountId = target.accountId.copy(accountKey = "missing"))
        assertEquals(CoreResult.Failure(ProviderError.AccountUnavailable), engine.sendText(wrongAccount, "test"))
        assertEquals(1, second.sends)
    }
    @Test fun crossChatRepliesAndUnsupportedOperationsNeverReachProvider() = runTest {
        val provider = Provider(account())
        val engine = engine(ProviderRegistry(listOf(provider)))
        val chat = CoreChatId(provider.accounts.value.single().id, "1")
        assertEquals(CoreResult.Failure(ProviderError.InvalidIdentity), engine.sendText(chat, "text", CoreMessageId(chat.copy(remoteId = "2"), "3")))
        assertEquals(CoreResult.Failure(ProviderError.UnsupportedOperation), engine.forward(chat, listOf(CoreMessageRef(CoreMessageId(chat, "3")))))
        assertEquals(0, provider.sends)
    }
    @Test fun typedErrorsAndCancellationPropagate() = runTest {
        val provider = Provider(account())
        val engine = engine(ProviderRegistry(listOf(provider)))
        val chat = CoreChatId(provider.accounts.value.single().id, "1")
        provider.result = CoreResult.Failure(ProviderError.RateLimited)
        assertEquals(provider.result, engine.sendText(chat, "text"))
        assertEquals(1, engine.diagnosticSnapshot().counters.routingErrors)
        provider.cancelled = true
        try { engine.sendText(chat, "text"); fail("Cancellation must propagate") } catch (_: CancellationException) { }
    }
    @Test fun offlineAccountStaysAuthorizedAndLogoutRemovesItsChats() = runTest {
        val account = account()
        val provider = Provider(account)
        provider.rows.value = listOf(chat(account.id, "1"))
        val engine = engine(ProviderRegistry(listOf(provider)))
        val collector = backgroundScope.launch { engine.chats.collect() }
        runCurrent()
        assertEquals(1, engine.chats.value.size)
        provider.accounts.value = listOf(account.copy(status = AccountStatus.Reconnecting, connection = ProviderConnectionState.Reconnecting))
        runCurrent()
        assertEquals(1, engine.accounts.active().size); assertEquals(1, engine.chats.value.size)
        assertEquals(1, provider.subscriptions)
        provider.accounts.value = emptyList(); runCurrent()
        assertTrue(engine.chats.value.isEmpty()); assertEquals(0, provider.subscriptions)
        collector.cancel()
    }
    @Test fun unifiedStreamPreservesSingleAccountOrderAndSharesSubscriptions() = runTest {
        val account = account()
        val provider = Provider(account)
        val a = chat(account.id, "1", date = 10)
        val b = chat(account.id, "2", date = 20, pinned = true)
        provider.rows.value = listOf(a, b)
        val engine = engine(ProviderRegistry(listOf(provider)))
        val first = backgroundScope.launch { engine.chats.collect() }
        val second = backgroundScope.launch { engine.chats.collect() }
        runCurrent()
        assertEquals(listOf(a, b), engine.chats.value); assertSame(a, engine.chats.value[0])
        assertEquals(1, provider.subscriptions)
        first.cancel(); second.cancel(); runCurrent()
        assertEquals(0, provider.subscriptions)
        assertEquals(0, engine.diagnosticSnapshot().counters.subscriptions)
    }
    @Test fun multipleAccountsWithIdenticalRemoteIdsRemainDistinctAndOrdered() = runTest {
        val one = account(key = "1"); val two = account(key = "2")
        val provider = Provider(one)
        provider.accounts.value = listOf(one, two)
        val a = chat(one.id, "42", date = 10)
        val b = chat(two.id, "42", date = 20)
        provider.rows.value = listOf(a, b)
        val engine = engine(ProviderRegistry(listOf(provider)))
        backgroundScope.launch { engine.chats.collect() }; runCurrent()
        assertEquals(listOf(b, a), engine.chats.value)
        assertEquals(2, engine.chats.value.map { it.id }.toSet().size)
        provider.accounts.value = listOf(one.copy(displayName = "Renamed"), two); runCurrent()
        assertEquals(2, provider.subscriptions)
    }
    @Test fun localRetentionAndInvalidSelectionsNeverInvokeLiveCommands() = runTest {
        val provider = Provider(account())
        val engine = engine(ProviderRegistry(listOf(provider)))
        val chat = CoreChatId(provider.accounts.value.single().id, "1")
        val ref = CoreMessageRef(CoreMessageId(chat, "2"), CoreMessageOrigin.AntiDelete)
        assertEquals(CoreResult.Failure(ProviderError.PermissionDenied), engine.edit(ref, "text"))
        assertEquals(CoreResult.Failure(ProviderError.PermissionDenied), engine.react(ref, "👍"))
        assertEquals(CoreResult.Failure(ProviderError.PermissionDenied), engine.markRead(chat, listOf(ref)))
        assertEquals(CoreResult.Failure(ProviderError.PermissionDenied), engine.delete(chat, listOf(ref), true))
        assertEquals(CoreResult.Failure(ProviderError.InvalidSelection), engine.delete(chat, listOf(ref, ref), false))
    }
    @Test fun existingSessionPipelineProcessesMetadataWithOneUpdateConsumer() = runTest {
        val events = Channel<ChatUpdate>(Channel.UNLIMITED)
        var consumers = 0
        val original = Message(10, 1, "text", "", Delivery.Received)
        val client = object : TelegramMessagingClient {
            override val connection = MutableStateFlow(ProfileConnection.Ready)
            override val updates = flow {
                consumers++
                try { events.receiveAsFlow().collect { emit(it) } } finally { consumers-- }
            }
            override suspend fun loadChats(archived: Boolean, limit: Int) = false
            override suspend fun history(chatId: Long, fromId: Long, limit: Int) = listOf(original)
            override suspend fun sendText(chatId: Long, text: String, replyTo: Long?) = original
            override suspend fun resend(chatId: Long, messageId: Long) = emptyList<Message>()
            override suspend fun openChat(chatId: Long) = Unit
            override suspend fun closeChat(chatId: Long) = Unit
            override suspend fun view(chatId: Long, ids: List<Long>) = Unit
            override suspend fun pin(chatId: Long, archived: Boolean, pinned: Boolean) = Unit
            override suspend fun archive(chatId: Long, archived: Boolean) = Unit
            override suspend fun downloadAvatar(fileId: Int) = ProfilePhoto(fileId)
        }
        val auth = object : AuthenticationRepository {
            override val state = MutableStateFlow(AuthState(AuthStep.Ready))
            override fun start() = Unit
            override suspend fun submit(action: AuthAction) = Unit
        }
        val repository = SessionChatRepository(auth, client, DemoChatRepository(), backgroundScope)
        runCurrent()
        events.send(ChatUpdate.Snapshot(TelegramChat(Chat(1, "Test", "", ""), listOf(ChatPosition(false, 10, false)))))
        runCurrent(); repository.openConversation(1); runCurrent()
        events.send(ChatUpdate.Edited(1, 10, 123))
        events.send(ChatUpdate.Preview(1, "text", "", 10, listOf(ChatPosition(false, 10, false)), date = 456))
        runCurrent()
        assertEquals(123L, repository.messages.value.single().editedAtEpochSeconds)
        assertEquals(456L, repository.chats.value.single().lastActivityEpochSeconds)
        repository.closeConversation(1); runCurrent()
        assertTrue(repository.status.value.live); assertEquals(1, consumers)
    }
}

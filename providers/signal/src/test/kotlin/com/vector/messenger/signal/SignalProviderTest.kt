package com.vector.messenger.signal

import com.vector.core.account.AccountManager
import com.vector.core.identity.*
import com.vector.core.messaging.CoreDiagnostics
import com.vector.core.messaging.MessagingEngine
import com.vector.core.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class SignalProviderTest {
    @Test fun explicitRegistrationStillCannotLinkOrSend() = runBlocking {
        val registry = ProviderRegistry(listOf(SignalProvider))
        val diagnostics = CoreDiagnostics()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val engine = MessagingEngine(registry, AccountManager(registry, scope, diagnostics), diagnostics, scope)
            val account = AccountId(SignalProvider.providerId, "1")
            val chat = CoreChatId(account, "2")
            val message = CoreMessageId(chat, "3")
            val other = CoreMessageId(CoreChatId(AccountId(ProviderId("telegram"), "1"), "2"), "3")
            assertNotEquals(CoreIdentityCodec.encode(other), CoreIdentityCodec.encode(message))
            assertEquals(message, CoreIdentityCodec.message(CoreIdentityCodec.encode(message)))
            assertEquals(ProviderConnectionState.Unavailable, SignalProvider.connection.value)
            assertTrue(SignalProvider.accounts.value.isEmpty())
            assertTrue(SignalProvider.capabilities.supported.isEmpty())
            assertTrue(CoreCapability.entries.none { engine.supports(account, it) })
            assertTrue(engine.observeChats(account).first().isEmpty())
            assertTrue(engine.observeMessages(chat).first().isEmpty())
            assertEquals(CoreResult.Failure(ProviderError.AccountUnavailable), engine.sendText(chat, "test"))
            assertEquals(CoreResult.Failure(ProviderError.InvalidIdentity), engine.sendText(chat, "test", other))
        } finally {
            scope.cancel()
        }
    }
}

package com.vector.messenger.di

import com.vector.core.ChatRepository
import com.vector.core.GhostRepository
import com.vector.core.demo.DemoChatRepository
import com.vector.core.demo.DemoGhostRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object RepositoryModule {
    @Provides @Singleton fun player(@dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        scope: kotlinx.coroutines.CoroutineScope) = com.vector.messenger.feature.audio.SharedMediaPlayer(context, scope)
    @Provides @Singleton fun media(authentication: com.vector.core.auth.AuthenticationRepository,
        client: com.vector.messenger.telegram.TdlibClientManager,
        @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        scope: kotlinx.coroutines.CoroutineScope) = com.vector.core.media.MediaRepository(authentication,
        com.vector.messenger.telegram.TdlibFileClient(client, context), scope)
    @Provides fun appearance(store: com.vector.messenger.feature.AppearanceStore): com.vector.messenger.feature.AppearancePreferences = store
    @Provides @Singleton fun sessionChats(@dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        authentication: com.vector.core.auth.AuthenticationRepository,
        client: com.vector.messenger.telegram.TdlibClientManager, scope: kotlinx.coroutines.CoroutineScope,
        archive: com.vector.messenger.feature.antidelete.AntiDeleteStore): com.vector.core.messaging.SessionChatRepository =
        com.vector.core.messaging.SessionChatRepository(authentication, com.vector.messenger.telegram.TdlibMessagingClient(client, archive = archive), DemoChatRepository(), scope) { event -> com.vector.messenger.telegram.SessionDiagnostics.mark(context, event) }
    @Provides @Singleton internal fun telegramProvider(source: com.vector.core.messaging.SessionChatRepository,
        client: com.vector.messenger.telegram.TdlibClientManager, authentication: com.vector.core.auth.AuthenticationRepository,
        profile: com.vector.core.profile.ProfileRepository, diagnostics: com.vector.core.messaging.CoreDiagnostics, media: dagger.Lazy<com.vector.core.media.MediaRepository>,
        scope: kotlinx.coroutines.CoroutineScope, discovery: com.vector.messenger.telegram.TdlibPublicDiscovery) =
        com.vector.messenger.telegram.provider.TelegramProvider(source, authentication, client.coreAccount, client.connection,
            profile.state, scope, diagnostics, mediaState = { media.get().state }, publicDiscovery = discovery::search)
    @Provides @Singleton fun coreDiagnostics() = com.vector.core.messaging.CoreDiagnostics()
    @Provides @Singleton fun providerRegistry(telegram: com.vector.messenger.telegram.provider.TelegramProvider) =
        com.vector.core.provider.ProviderRegistry(listOf(telegram))
    @Provides @Singleton fun accountManager(registry: com.vector.core.provider.ProviderRegistry,
        scope: kotlinx.coroutines.CoroutineScope, diagnostics: com.vector.core.messaging.CoreDiagnostics) =
        com.vector.core.account.AccountManager(registry, scope, diagnostics)
    @Provides @Singleton fun messagingEngine(registry: com.vector.core.provider.ProviderRegistry,
        accounts: com.vector.core.account.AccountManager, diagnostics: com.vector.core.messaging.CoreDiagnostics,
        scope: kotlinx.coroutines.CoroutineScope) = com.vector.core.messaging.MessagingEngine(registry, accounts, diagnostics, scope)
    @Provides @Singleton fun chats(source: com.vector.core.messaging.SessionChatRepository,
        telegram: com.vector.messenger.telegram.provider.TelegramProvider, engine: com.vector.core.messaging.MessagingEngine,
        scope: kotlinx.coroutines.CoroutineScope): ChatRepository =
        com.vector.messenger.telegram.provider.CoreChatRepository(source, telegram, engine, scope)
    @Provides @Singleton fun ghostStore(@dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context) =
        com.vector.messenger.feature.SecureGhostStore(context)
    @Provides @Singleton fun ghostPolicies(store: com.vector.messenger.feature.SecureGhostStore) =
        com.vector.core.ghost.GhostPolicies(store)
    @Provides @Singleton fun ghost(authentication: com.vector.core.auth.AuthenticationRepository,
        client: com.vector.messenger.telegram.TdlibClientManager, store: com.vector.messenger.feature.SecureGhostStore,
        policies: com.vector.core.ghost.GhostPolicies,
        scope: kotlinx.coroutines.CoroutineScope): GhostRepository = com.vector.core.ghost.SelectiveGhostRepository(authentication,
        com.vector.messenger.telegram.TdlibGhostClient(client), store, DemoGhostRepository(), scope, policies)
}

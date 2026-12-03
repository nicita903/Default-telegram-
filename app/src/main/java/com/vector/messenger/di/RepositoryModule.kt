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
    @Provides @Singleton fun chats(@dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        authentication: com.vector.core.auth.AuthenticationRepository,
        client: com.vector.messenger.telegram.TdlibClientManager, scope: kotlinx.coroutines.CoroutineScope,
        archive: com.vector.messenger.feature.antidelete.AntiDeleteStore): ChatRepository =
        com.vector.core.messaging.SessionChatRepository(authentication, com.vector.messenger.telegram.TdlibMessagingClient(client, archive = archive), DemoChatRepository(), scope) { event -> com.vector.messenger.telegram.SessionDiagnostics.mark(context, event) }
    @Provides @Singleton fun ghost(authentication: com.vector.core.auth.AuthenticationRepository,
        client: com.vector.messenger.telegram.TdlibClientManager, @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        scope: kotlinx.coroutines.CoroutineScope): GhostRepository = com.vector.core.ghost.SelectiveGhostRepository(authentication,
        com.vector.messenger.telegram.TdlibGhostClient(client), com.vector.messenger.feature.SecureGhostStore(context), DemoGhostRepository(), scope)
}

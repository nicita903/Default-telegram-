package com.vector.messenger

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class DefaultApplication : Application() {
    @javax.inject.Inject lateinit var notifications: com.vector.messenger.notifications.TelegramNotifications
    @javax.inject.Inject lateinit var authentication: com.vector.core.auth.AuthenticationRepository
    @javax.inject.Inject lateinit var calls: com.vector.messenger.calling.TelegramVoiceCalls
    // Keep the existing single messaging/update collector alive even on a background-only start.
    @javax.inject.Inject lateinit var chats: com.vector.core.ChatRepository
    // Install and restore the existing account privacy policies on background-only starts too.
    @javax.inject.Inject lateinit var ghost: com.vector.core.GhostRepository
    @javax.inject.Inject lateinit var messagingEngine: com.vector.core.messaging.MessagingEngine
    override fun onCreate() {
        super.onCreate()
        com.vector.messenger.notifications.PushDiagnostics.install(this)
        com.vector.messenger.telegram.SessionDiagnostics.install(this)
        com.vector.messenger.telegram.SessionDiagnostics.attachCore(messagingEngine)
        // Restoration must never depend on notification channels, permission, or Firebase.
        authentication.start()
        calls.start()
        try { notifications.start() }
        catch (_: Exception) { android.util.Log.w("DefaultNotifications", "Notification startup deferred; Telegram restoration continues") }
        catch (_: LinkageError) { android.util.Log.w("DefaultNotifications", "Notification dependency unavailable; Telegram restoration continues") }
    }
}

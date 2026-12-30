package com.vector.messenger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.isSystemInDarkTheme
import android.content.res.Configuration
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import com.vector.messenger.calling.TelegramCallPlatform
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.design.personalizationColors
import com.vector.messenger.feature.ChatsViewModel
import com.vector.messenger.feature.PreferencesViewModel
import com.vector.messenger.feature.AuthenticationViewModel
import com.vector.messenger.feature.ProfileViewModel
import com.vector.messenger.feature.AuthenticationDialog
import com.vector.messenger.feature.AccountPanel
import com.vector.messenger.feature.AccountPicker
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.accessibleAppearance
import androidx.compose.runtime.CompositionLocalProvider
import com.vector.messenger.feature.search.SearchViewModel
import com.vector.messenger.navigation.DefaultApp
import dagger.hilt.android.AndroidEntryPoint

/** Only explicit launcher entries reset the chat directory. Recents and permission returns keep their place. */
internal object ChatLauncher {
    var entry by mutableStateOf(java.util.UUID.randomUUID().toString())
        private set
    var dismissSignal: (() -> Unit)? = null
    fun accept(intent: android.content.Intent?) {
        if (intent == null || intent.action != android.content.Intent.ACTION_MAIN ||
            !intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER) ||
            intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        entry = java.util.UUID.randomUUID().toString()
        dismissSignal?.invoke()
    }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @javax.inject.Inject lateinit var messagingProviders: com.vector.core.provider.ProviderRegistry
    @javax.inject.Inject lateinit var messagingEngine: com.vector.core.messaging.MessagingEngine
    private var frameMetrics: com.vector.messenger.performance.WindowFrameMetrics? = null
    override fun onDestroy() { frameMetrics?.close(); frameMetrics = null; super.onDestroy() }
    @javax.inject.Inject lateinit var sounds: com.vector.messenger.sound.DefaultSounds
    @javax.inject.Inject lateinit var notifications: com.vector.messenger.notifications.TelegramNotifications
    @javax.inject.Inject lateinit var appLock: com.vector.messenger.feature.AppPasscode
    @javax.inject.Inject lateinit var telegram: com.vector.messenger.telegram.TdlibClientManager
    override fun onStart() { super.onStart(); telegram.setPresenceForeground(true); appLock.foreground(); notifications.foreground = true; sounds.foreground(true) }
    override fun onStop() { preferences.personalization.flush(); if (!isChangingConfigurations) {
        appLock.background()
        telegram.setPresenceForeground(false)
    }; notifications.foreground = false; sounds.foreground(false); frameMetrics?.report(); super.onStop() }
    private val chats: ChatsViewModel by viewModels()
    private val preferences: PreferencesViewModel by viewModels()
    private val authentication: AuthenticationViewModel by viewModels()
    private val profile: ProfileViewModel by viewModels()
    private val avatars: com.vector.messenger.feature.avatar.AvatarViewModel by viewModels()
    private val profileModule: com.vector.messenger.feature.profile.ProfileModuleViewModel by viewModels()
    private val search: SearchViewModel by viewModels()
    private val media: com.vector.messenger.feature.media.MediaViewModel by viewModels()
    private val audio: com.vector.messenger.feature.audio.AudioViewModel by viewModels()
    private val voice: com.vector.messenger.feature.audio.VoiceViewModel by viewModels()
    @javax.inject.Inject lateinit var voiceCalls: com.vector.messenger.calling.TelegramVoiceCalls
    private var pendingCallAnswer: android.content.Intent? = null
    private var openedForCall = false
    private var sawIncomingCall = false
    private val callMicrophone = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingCallAnswer; pendingCallAnswer = null
        if (action != null) lifecycleScope.launch {
            if (voiceCalls.resolveCallIntent(action)) {
                if (granted) voiceCalls.answer() else voiceCalls.end("Microphone permission was denied.")
            }
        }
    }
    private fun handleCallIntent(action: android.content.Intent?) {
        if (action == null || !voiceCalls.issuedCallIntent(action)) return
        com.vector.messenger.calling.callAudioDiagnostic("CALL_WINDOW_OPEN_REQUESTED", "action=${if (action.action == TelegramCallPlatform.ANSWER) "answer" else "open"}")
        setShowWhenLocked(true); setTurnScreenOn(true)
        lifecycleScope.launch {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            if (!voiceCalls.resolveCallIntent(action)) {
                com.vector.messenger.calling.callAudioDiagnostic("CALL_WINDOW_RESOLVED", "valid=false")
                setShowWhenLocked(false); setTurnScreenOn(false); return@launch
            }
            com.vector.messenger.calling.callAudioDiagnostic("CALL_WINDOW_RESOLVED", "valid=true")
            if (action.action == TelegramCallPlatform.ANSWER) {
                if (androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                    voiceCalls.answer()
                else { pendingCallAnswer = action; callMicrophone.launch(android.Manifest.permission.RECORD_AUDIO) }
            }
        }
    }
    private val callHistory: com.vector.messenger.calling.CallHistoryViewModel by viewModels()
    private val contactProfile: com.vector.messenger.feature.profile.ContactProfileViewModel by viewModels()
    private val videoNotes: com.vector.messenger.feature.video.VideoNoteViewModel by viewModels()
    private val music: com.vector.messenger.feature.music.MusicViewModel by viewModels()
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent); setIntent(intent); ChatLauncher.accept(intent); notifications.accept(intent); handleCallIntent(intent)
        if (intent.getBooleanExtra("open_music_player", false)) music.openPlayer()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) ChatLauncher.accept(intent)
        val savedAppearance = preferences.appearance.value
        val systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val initialColors = personalizationColors(savedAppearance.copy(theme = savedAppearance.theme.resolve(systemDark)))
        if (initialColors.isWhite) window.setBackgroundDrawableResource(android.R.color.white)
        frameMetrics = com.vector.messenger.performance.WindowFrameMetrics.attach(window, "main")
        notifications.accept(intent)
        openedForCall = savedInstanceState == null && intent?.action in setOf(TelegramCallPlatform.OPEN, TelegramCallPlatform.ANSWER)
        handleCallIntent(intent)
        lifecycleScope.launch {
            voiceCalls.state.collect { call ->
                if (call.phase == com.vector.messenger.calling.VoiceCallPhase.Incoming) sawIncomingCall = true
                if (call.phase in setOf(com.vector.messenger.calling.VoiceCallPhase.Idle, com.vector.messenger.calling.VoiceCallPhase.Ended, com.vector.messenger.calling.VoiceCallPhase.Failed)) {
                    setShowWhenLocked(false); setTurnScreenOn(false)
                    if (openedForCall && sawIncomingCall && call.phase == com.vector.messenger.calling.VoiceCallPhase.Idle) finish()
                }
            }
        }
        enableEdgeToEdge()
        val account = authentication // Starts/restores the process-owned Telegram session asynchronously.
        setContent {
            val lockState by appLock.state.collectAsStateWithLifecycle()
            val capture = remember { com.vector.messenger.feature.CapturePreference(applicationContext) }
            if (lockState.locked || !capture.allowed) com.vector.messenger.feature.SecureSettingsWindow()
            val appearance by preferences.appearance.collectAsStateWithLifecycle()
            val videoRecording by videoNotes.state.collectAsStateWithLifecycle()
            val recording by voice.state.collectAsStateWithLifecycle()
            SideEffect { sounds.recording(recording.phase in setOf(com.vector.core.audio.RecordingPhase.Starting, com.vector.core.audio.RecordingPhase.Recording,
                com.vector.core.audio.RecordingPhase.Locked, com.vector.core.audio.RecordingPhase.Finishing) || videoRecording.phase in setOf(
                    com.vector.messenger.feature.video.VideoNotePhase.Starting, com.vector.messenger.feature.video.VideoNotePhase.Recording, com.vector.messenger.feature.video.VideoNotePhase.Paused)) }
            val effectiveTheme = appearance.theme.resolve(isSystemInDarkTheme())
            val background = remember(effectiveTheme, appearance.appBackground, appearance.customBackground, appearance.amoledBlack) {
                personalizationColors(appearance.copy(theme = effectiveTheme)).base
            }
            androidx.compose.runtime.LaunchedEffect(background) {
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(background.toArgb()))
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = com.vector.messenger.design.appearanceContrast(androidx.compose.ui.graphics.Color.Black, background) >=
                        com.vector.messenger.design.appearanceContrast(androidx.compose.ui.graphics.Color.White, background)
                    isAppearanceLightNavigationBars = isAppearanceLightStatusBars
                }
            }
            var accountPanel by remember { mutableStateOf<AccountPanel?>(null) }
            val pinLimit = remember(chats) { com.vector.messenger.feature.ChatPinLimit(applicationContext, chats) }
            CompositionLocalProvider(com.vector.messenger.feature.LocalCapture provides capture,
                com.vector.messenger.feature.LocalChatPinLimit provides pinLimit,
                LocalAppearance provides accessibleAppearance(appearance),
                com.vector.messenger.feature.LocalPersonalization provides preferences,
                com.vector.messenger.feature.media.LocalMediaViewModel provides media,
                com.vector.messenger.feature.media.LocalShareChats provides chats,
                com.vector.messenger.feature.audio.LocalAudioViewModel provides audio,
                com.vector.messenger.feature.audio.LocalVoiceViewModel provides voice,
                com.vector.messenger.feature.video.LocalVideoNotes provides videoNotes,
                com.vector.messenger.feature.profile.LocalContactProfileViewModel provides contactProfile,
                com.vector.messenger.calling.LocalCallHistory provides callHistory,
                com.vector.messenger.calling.LocalVoiceCalls provides voiceCalls,
                com.vector.messenger.feature.avatar.LocalAvatarViewModel provides avatars,
                com.vector.messenger.feature.profile.LocalProfileModuleViewModel provides profileModule,
                com.vector.messenger.feature.avatar.LocalAccountAction provides { accountPanel = AccountPanel.Overview },
                com.vector.messenger.feature.music.LocalMusicViewModel provides music) {
            DefaultTheme {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalHapticFeedback provides com.vector.messenger.feature.personalizedHaptics(appearance)) {
                if (lockState.locked) {
                    com.vector.messenger.feature.AppUnlockScreen(appLock)
                    // Calling remains available over the gate; no chat or account navigation is composed.
                    com.vector.messenger.calling.VoiceCallHost()
                } else {
                DefaultApp(chats, preferences, search, onAccount = { accountPanel = AccountPanel.Overview },
                    notificationHost = notifications, soundHost = sounds, onAddAccount = { accountPanel = AccountPanel.Choose })
                com.vector.messenger.feature.audio.AudioLifecycle()
                com.vector.messenger.feature.music.NowPlayingHost()
                androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { music.refresh() }
                androidx.compose.runtime.LaunchedEffect(Unit) { if (intent.getBooleanExtra("open_music_player", false)) music.openPlayer() }
                com.vector.messenger.signal.SignalSession(messagingProviders, messagingEngine, preferences)
                when (accountPanel) {
                    AccountPanel.Choose -> AccountPicker { accountPanel = it }
                    AccountPanel.Overview, AccountPanel.Telegram, AccountPanel.Signal ->
                        AuthenticationDialog(account, profile, onClose = { accountPanel = null },
                            showAccounts = accountPanel != AccountPanel.Telegram, signalFirst = accountPanel == AccountPanel.Signal)
                    null -> Unit
                }
                com.vector.messenger.feature.avatar.AvatarHost(avatars, chats)
                }
                }
            }
            }
        }
    }
}

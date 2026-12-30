package com.vector.messenger.signal

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.navigation.conversationEnter
import com.vector.messenger.navigation.conversationExit
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.provider.ProviderRegistry
import com.vector.messenger.design.*
import com.vector.messenger.feature.LoginQr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val signalAvailable = true

internal object Session {
    var pinLimit: com.vector.messenger.feature.ChatPinLimit? = null
    var target by mutableStateOf<com.vector.core.identity.CoreChatId?>(null)
    val avatars = android.util.LruCache<String, android.graphics.Bitmap>(32)
    var instance by mutableStateOf<SignalLink?>(null)
    lateinit var engine: com.vector.core.messaging.MessagingEngine
    // Both callers resume on the main dispatcher. Publish one engine even if the
    // account picker opens while the startup check is in flight.
    suspend fun load(context: Context, selected: Boolean) {
        if (instance != null) return
        val (vault, saved) = withContext(Dispatchers.IO) {
            val store = SignalKeyStore(context.applicationContext)
            store to store.exists()
        }
        if (instance != null || (!selected && !saved)) return
        instance = SignalLink(vault).also { if (saved) it.restore() }
    }
}

@Composable
internal fun SignalSession(registry: ProviderRegistry, messaging: com.vector.core.messaging.MessagingEngine,
    preferences: com.vector.messenger.feature.PreferencesViewModel) {
    val context = LocalContext.current.applicationContext
    Session.engine = messaging
    LaunchedEffect(registry) { Session.load(context, selected = false) }
    val link = Session.instance ?: return
    val active by link.inbox.collectAsStateWithLifecycle()
    val inbox = active ?: return
    PublishSignalIdentity(inbox)
    val limit = com.vector.messenger.feature.LocalChatPinLimit.current
    DisposableEffect(inbox, limit) {
        val keys = { inbox.peers.value.filter { it.pinned }.map { "s:${it.stableKey}" } }
        limit?.signalKeys = keys
        Session.pinLimit = limit
        onDispose {
            if (limit?.signalKeys === keys) {
                limit?.signalKeys = null
                if (Session.pinLimit === limit) Session.pinLimit = null
            }
        }
    }
    DisposableEffect(inbox) {
        val dismiss: () -> Unit = {
            if (Session.target != null) {
                Session.target = null
                inbox.open("")
            }
        }
        com.vector.messenger.ChatLauncher.dismissSignal = dismiss
        onDispose {
            if (com.vector.messenger.ChatLauncher.dismissSignal === dismiss)
                com.vector.messenger.ChatLauncher.dismissSignal = null
        }
    }
    // Only observe network availability while the linked account is in the foreground.
    LifecycleStartEffect(link) {
        val network = context.getSystemService(android.net.ConnectivityManager::class.java)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            private var available = false
            override fun onCapabilitiesChanged(net: android.net.Network, caps: android.net.NetworkCapabilities) {
                val valid = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (valid && !available) {
                    val current = link.inbox.value
                    if (current?.cached == true) link.restore() else current?.networkAvailable()
                }
                available = valid
            }
            override fun onLost(net: android.net.Network) { available = false }
        }
        network.registerDefaultNetworkCallback(callback)
        onStopOrDispose { network.unregisterNetworkCallback(callback) }
    }
    val ghost by preferences.ghostState.collectAsStateWithLifecycle()
    SideEffect { inbox.setGhost(ghost.globalEnabled == true || !ghost.initialized && ghost.globalEnabled == null) }
    DisposableEffect(registry, inbox) {
        if (registry[link.provider.providerId] == null) registry.register(link.provider)
        onDispose { Session.target = null; Session.avatars.evictAll(); registry.unregister(link.provider.providerId) }
    }
    Session.target?.takeIf { it.accountId == inbox.account }?.let { target ->
        fun dismiss() { Session.target = null; inbox.open("") }
        val page by inbox.page.collectAsStateWithLifecycle()
        if (page.previousAddress == target.remoteId && page.peer.isNotEmpty()) {
            LaunchedEffect(target, page.peer) {
                if (Session.target == target) Session.target = com.vector.core.identity.CoreChatId(inbox.account, page.peer)
            }
        }
        if (page.peer == target.remoteId || page.previousAddress == target.remoteId) {
            key(inbox, target) {
                CompositionLocalProvider(com.vector.messenger.feature.LocalPersonalization provides preferences) {
                    SignalConversationWindow(inbox, messaging, link, target, ::dismiss)
                }
            }
        }
    }
    val automatic by inbox.discoveryEnabled.collectAsStateWithLifecycle()
    var permission by remember(inbox) { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(inbox, automatic) {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context,
            android.Manifest.permission.READ_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (automatic && granted && !permission) inbox.contactsChanged()
        permission = granted
        onPauseOrDispose { }
    }
    LifecycleStartEffect(inbox) {
        inbox.setForeground(true) { region -> phoneContacts(context, region) }
        onStopOrDispose { inbox.setForeground(false) }
    }
    LifecycleStartEffect(inbox, automatic, permission) {
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = inbox.contactsChanged()
        }
        if (automatic && permission) try {
            context.contentResolver.registerContentObserver(android.provider.ContactsContract.AUTHORITY_URI, true, observer)
        } catch (_: SecurityException) { permission = false }
        onStopOrDispose {
            context.contentResolver.unregisterContentObserver(observer)
        }
    }
}

@Composable
internal fun SignalAccount(onClose: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { Session.load(context, selected = true) }
    val engine = Session.instance ?: return
    val state by engine.state.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    val inbox by engine.inbox.collectAsStateWithLifecycle()
    fun close() { engine.cancelPhone(); engine.cancel(); onClose() }
    DisposableEffect(engine) { onDispose { engine.cancel() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { engine.cancel() }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn
    )) {
        FloatingBackdropHost {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if ((state == LinkState.Linked || state == LinkState.Cached) && inbox != null) {
                    // The shared Account screen takes over once the account identity is published.
                    Waiting("Opening account…")
                } else {
                Column(Modifier.fillMaxSize().designCanvas().safeDrawingPadding()
                    .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Signal", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        DefaultIconControl(MaterialSymbols.Close, "Close Signal", ::close, quiet = true)
                    }
                    if (state !is LinkState.Phone) Text("Link to receive new messages. Optional history imports supported direct text from archives up to 16 MiB. Keep DEFAULT open during transfer.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AnimatedContent(state, label = "Signal account") { step ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            when (step) {
                                is LinkState.Phone -> PhoneRegistration(engine, step)
                                LinkState.Idle, LinkState.Expired -> {
                                    DefaultAction("Use phone number", {
                                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                                        engine.enterPhone()
                                    }, emphasized = true, animateTone = true)
                                    HorizontalDivider()
                                    if (step == LinkState.Expired) Text("This code expired. Create a new code to continue.")
                                    Text("Open Signal on your primary phone. In Settings, choose Linked devices, then Link a new device.")
                                    DefaultAction("Show QR code", {
                                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                                        engine.connect()
                                    }, emphasized = true)
                                    DefaultAction("Link with text history (experimental)", engine::connectWithHistory)
                                }
                                LinkState.Opening -> {
                                    Waiting("Requesting a temporary code…")
                                    DefaultAction("Cancel", engine::cancel)
                                }
                                is LinkState.Scan -> {
                                    Text("Scan with your primary phone and approve the link. The code expires within 90 seconds.")
                                    Box(Modifier.widthIn(max = 340.dp).align(Alignment.CenterHorizontally)) {
                                        LoginQr(step.uri, "Signal linking QR code", "Unable to display this code. Cancel and try again.")
                                    }
                                    DefaultAction("Cancel", engine::cancel)
                                }
                                LinkState.Registering -> Waiting("Registering this device with Signal…")
                                LinkState.Checking -> Waiting("Verifying this device with Signal…")
                                LinkState.Removing -> Waiting("Removing this device…")
                                LinkState.Linked, LinkState.Cached -> Waiting("Opening encrypted conversations…")
                                is LinkState.Error -> {
                                    Text(step.message, color = MaterialTheme.colorScheme.error)
                                    DefaultAction("Try again", if (step.stored) engine::restore else engine::connect)
                                    if (step.stored) {
                                        if (!engine.primary) RemoveAction(engine, false)
                                        RemoveAction(engine, true)
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

@Composable private fun Waiting(text: String) {
    CircularProgressIndicator(Modifier.size(28.dp))
    Text(text)
}

@Composable internal fun RemoveAction(engine: SignalLink, local: Boolean) {
    var confirm by remember { mutableStateOf(false) }
    val label = if (engine.primary) "Log out of Signal" else if (local) "Erase local data" else "Unlink device"
    DefaultAction(label, { confirm = true }, destructive = true)
    if (confirm) DefaultDialog("$label?", { confirm = false }) {
        Text(if (engine.primary) "Erase the local Signal keys and messages on this primary device? Your account will not be deleted. You will need to register again to receive messages."
            else if (local) "This erases your Signal keys here. Remove the device separately on your primary phone."
            else "Remove this device from Signal and erase its local keys? Your Telegram session stays active.")
        DefaultAction(label, { confirm = false; engine.unlink(local || engine.primary) }, destructive = true)
        DefaultAction("Cancel", { confirm = false })
    }
}

@Composable
private fun SignalConversationWindow(
    inbox: SignalInbox, messaging: com.vector.core.messaging.MessagingEngine, link: SignalLink,
    target: com.vector.core.identity.CoreChatId, dismiss: () -> Unit,
) {
    val appearance = LocalAppearance.current
    val amount = VectorMotionSpec.strength(appearance)
    val header = remember { AvatarAnchor() }
    val motion = remember {
        AvatarMotion().apply {
            if (amount > 0f) com.vector.messenger.feature.signalAvatarOrigins[target]?.frame()?.let {
                flight = AvatarFlight(1L, it)
            }
        }
    }
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    fun close() {
        if (!visible.targetState) return
        if (amount > 0f) {
            com.vector.messenger.feature.signalAvatarOrigins[target]?.let { origin ->
                motion.visibleRows[1L] = origin
                motion.flight = motion.flight?.reverse() ?: header.frame()?.let { AvatarFlight(1L, it, returning = true) }
            }
        }
        visible.targetState = false
    }
    LaunchedEffect(visible.isIdle, visible.targetState) {
        if (visible.isIdle && !visible.targetState && Session.target == target) dismiss()
    }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn
    )) {
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.setWindowAnimations(0)
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            onDispose { }
        }
        CompositionLocalProvider(LocalAvatarMotion provides motion, LocalHeaderAvatar provides header) {
            Box(Modifier.fillMaxSize()) {
                AnimatedVisibility(visibleState = visible,
                    enter = conversationEnter(VectorMotionSpec.duration(365, appearance), VectorMotionSpec.duration(235, appearance), amount),
                    exit = conversationExit(VectorMotionSpec.duration(290, appearance), amount)) {
                    FloatingBackdropHost { DefaultCanvas { SignalConversation(inbox, messaging, link, ::close) } }
                }
                AvatarOverlay(motion, header, if (visible.targetState) 1L else null)
            }
        }
    }
}

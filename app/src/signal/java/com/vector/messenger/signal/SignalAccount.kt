package com.vector.messenger.signal

import android.content.Context
import androidx.compose.animation.AnimatedContent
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

internal object Session {
    var target by mutableStateOf<com.vector.core.identity.CoreChatId?>(null)
    val avatars = android.util.LruCache<String, android.graphics.Bitmap>(32)
    var instance by mutableStateOf<SignalLink?>(null)
    lateinit var engine: com.vector.core.messaging.MessagingEngine
    fun get(context: Context): SignalLink = instance
        ?: SignalLink(SignalKeyStore(context.applicationContext)).also { instance = it }
}

@Composable
internal fun SignalSession(registry: ProviderRegistry, messaging: com.vector.core.messaging.MessagingEngine,
    preferences: com.vector.messenger.feature.PreferencesViewModel) {
    val context = LocalContext.current.applicationContext
    Session.engine = messaging
    LaunchedEffect(registry) {
        if (Session.instance == null && withContext(Dispatchers.IO) { SignalKeyStore(context).exists() }) {
            Session.get(context).restore()
        }
    }
    val link = Session.instance ?: return
    val active by link.inbox.collectAsStateWithLifecycle()
    val inbox = active ?: return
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
        if (page.peer == target.remoteId) {
            Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(
                usePlatformDefaultWidth = false, decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn
            )) {
                FloatingBackdropHost {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        SignalWorkspace(inbox, messaging, link, ::dismiss, direct = true)
                    }
                }
            }
        }
    }
    LifecycleStartEffect(inbox) {
        inbox.setForeground(true)
        onStopOrDispose { inbox.setForeground(false) }
    }
}

@Composable
internal fun SignalAccount() {
    val context = LocalContext.current
    val existing = Session.instance
    val state = existing?.state?.collectAsStateWithLifecycle()?.value ?: LinkState.Idle
    val haptic = LocalHapticFeedback.current
    var open by remember { mutableStateOf(false) }
    HorizontalDivider()
    Text("Signal", style = MaterialTheme.typography.titleMedium)
    DefaultAction(if (state == LinkState.Idle) "Connect Signal" else "Manage Signal", {
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        open = true
        Session.get(context)
    })
    if (!open) return
    val engine = existing ?: return
    val inbox by engine.inbox.collectAsStateWithLifecycle()
    fun close() { engine.cancel(); open = false }
    DisposableEffect(engine) { onDispose { engine.cancel() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { engine.cancel() }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn
    )) {
        FloatingBackdropHost {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if ((state == LinkState.Linked || state == LinkState.Cached) && inbox != null) {
                    SignalWorkspace(inbox!!, Session.engine, engine, ::close)
                } else {
                Column(Modifier.fillMaxSize().designCanvas().safeDrawingPadding()
                    .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Signal", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        DefaultIconControl(MaterialSymbols.Close, "Close Signal", ::close, quiet = true)
                    }
                    Text("Link to receive new messages. Optional history imports supported direct text from archives up to 16 MiB. Keep DEFAULT open during transfer.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AnimatedContent(state, label = "Signal account") { step ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            when (step) {
                                LinkState.Idle, LinkState.Expired -> {
                                    if (step == LinkState.Expired) Text("This code expired. Create a new code to continue.")
                                    Text("Open Signal on your primary phone. In Settings, choose Linked devices, then Link a new device.")
                                    DefaultAction("Show QR code", engine::connect, emphasized = true)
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
                                        RemoveAction(engine, false)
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
    val label = if (local) "Erase local data" else "Unlink device"
    DefaultAction(label, { confirm = true }, destructive = true)
    if (confirm) DefaultDialog("$label?", { confirm = false }) {
        Text(if (local) "This erases your Signal keys here. Remove the device separately on your primary phone."
            else "Remove this device from Signal and erase its local keys? Your Telegram session stays active.")
        DefaultAction(label, { confirm = false; engine.unlink(local) }, destructive = true)
        DefaultAction("Cancel", { confirm = false })
    }
}

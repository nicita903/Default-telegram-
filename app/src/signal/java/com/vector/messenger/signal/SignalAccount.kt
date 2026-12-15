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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.provider.ProviderRegistry
import com.vector.messenger.design.*
import com.vector.messenger.feature.LoginQr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private object Session {
    @Volatile private var instance: SignalLink? = null
    @Synchronized fun get(context: Context): SignalLink = instance
        ?: SignalLink(SignalKeyStore(context.applicationContext)).also { instance = it }
}

@Composable
internal fun SignalSession(registry: ProviderRegistry) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(registry) {
        withContext(Dispatchers.IO) {
            val engine = Session.get(context)
            if (registry[engine.provider.providerId] == null) registry.register(engine.provider)
            if (SignalKeyStore(context).exists()) engine.restore()
        }
    }
}

@Composable
internal fun SignalAccount() {
    val context = LocalContext.current
    val engine = remember { Session.get(context) }
    val state by engine.state.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    var open by remember { mutableStateOf(false) }
    HorizontalDivider()
    Text("Signal", style = MaterialTheme.typography.titleMedium)
    DefaultAction(if (state == LinkState.Idle) "Connect Signal" else "Manage Signal", {
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        open = true
        if (state == LinkState.Linked) engine.restore()
    })
    if (!open) return
    fun close() { engine.cancel(); open = false }
    DisposableEffect(engine) { onDispose { engine.cancel() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { engine.cancel() }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn
    )) {
        FloatingBackdropHost {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().designCanvas().safeDrawingPadding()
                    .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Signal", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        DefaultIconControl(MaterialSymbols.Close, "Close Signal", ::close, quiet = true)
                    }
                    Text("Link one device to this installation. Message sync is unavailable.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AnimatedContent(state, label = "Signal account") { step ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            when (step) {
                                LinkState.Idle, LinkState.Expired -> {
                                    if (step == LinkState.Expired) Text("This code expired. Create a new code to continue.")
                                    Text("Open Signal on your primary phone. In Settings, choose Linked devices, then Link a new device.")
                                    DefaultAction("Show QR code", engine::connect, emphasized = true)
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
                                LinkState.Linked -> {
                                    Text("Device linked", style = MaterialTheme.typography.headlineSmall)
                                    RemoveAction(engine, false)
                                }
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

@Composable private fun Waiting(text: String) {
    CircularProgressIndicator(Modifier.size(28.dp))
    Text(text)
}

@Composable private fun RemoveAction(engine: SignalLink, local: Boolean) {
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

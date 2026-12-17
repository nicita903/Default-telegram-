package com.vector.messenger.feature

import com.vector.messenger.design.MaterialSymbols

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import com.vector.messenger.feature.profile.*
import com.vector.messenger.design.TelegramAvatar
import com.vector.messenger.design.DefaultDesign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.vector.core.auth.*
import com.vector.core.profile.ProfileState
import com.vector.messenger.design.DefaultAction
import com.vector.messenger.design.DefaultIconControl
import com.vector.messenger.design.DefaultDialog
import com.vector.messenger.design.FloatingBackdropHost
import com.vector.messenger.design.designCanvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class AccountPanel { Overview, Choose, Telegram, Signal }

@Composable
internal fun AccountPicker(select: (AccountPanel?) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val appearance = LocalAppearance.current
    fun choose(panel: AccountPanel?) {
        if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        select(panel)
    }
    DefaultDialog("Add account", { select(null) }) {
        DefaultAction("Telegram", { choose(AccountPanel.Telegram) }, icon = MaterialSymbols.Person, animateTone = true)
        if (com.vector.messenger.signal.signalAvailable) {
            DefaultAction("Signal", { choose(AccountPanel.Signal) }, icon = MaterialSymbols.Add, animateTone = true)
        }
        DefaultAction("Cancel", { select(null) })
    }
}

@Composable
fun AuthenticationDialog(viewModel: AuthenticationViewModel, profile: ProfileViewModel, onClose: () -> Unit,
    showAccounts: Boolean = true, signalFirst: Boolean = false) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val profileState by profile.state.collectAsStateWithLifecycle()
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn)) {
        FloatingBackdropHost {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val signal by signalProfiles.collectAsStateWithLifecycle()
            val identity = signal.firstOrNull()
            var panel by remember { mutableStateOf(if (signalFirst) AccountPanel.Signal else if (showAccounts) AccountPanel.Overview else AccountPanel.Telegram) }
            var chooser by remember { mutableStateOf(false) }
            val connected = identity != null || state.step == AuthStep.Ready
            val telegram = panel == AccountPanel.Telegram || (panel == AccountPanel.Overview && !connected)
            fun back() {
                if (connected && panel != AccountPanel.Overview && showAccounts) panel = AccountPanel.Overview else onClose()
            }
            androidx.activity.compose.BackHandler(enabled = panel != AccountPanel.Overview) { back() }
            if (telegram) {
                AuthenticationContent(state, viewModel::submit, viewModel::start, ::back, profileState, profile::refresh,
                    onAddAccount = { chooser = true })
            } else {
                Column(Modifier.fillMaxSize().designCanvas().safeDrawingPadding().imePadding()
                    .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Account", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        DefaultIconControl(MaterialSymbols.Close, "Close account", onClose, quiet = true)
                    }
                    val owner = profileState.profile
                    if (state.step == AuthStep.Ready) {
                        AccountRow(owner?.displayName ?: "Telegram", "Telegram", false, { panel = AccountPanel.Telegram }) {
                            if (owner != null) TelegramAvatar(owner.displayName, owner.photo, 48.dp, owner.id, true, allowGallery = false)
                            else com.vector.messenger.design.ChatAvatar("Telegram", 48.dp)
                        }
                    }
                    if (identity != null) {
                        AccountRow(identity.displayName, "Signal", panel == AccountPanel.Signal, {
                            panel = if (panel == AccountPanel.Signal) AccountPanel.Overview else AccountPanel.Signal
                        }) { IdentityAvatar(identity, 48.dp) }
                    }
                    DefaultAction("Add account", { chooser = true }, icon = MaterialSymbols.Add, animateTone = true)
                    androidx.compose.animation.AnimatedVisibility(panel == AccountPanel.Signal && identity != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            com.vector.messenger.signal.SignalAccountControls(onClose)
                        }
                    }
                }
            }
            if (chooser) AccountPicker { choice -> chooser = false; if (choice != null) panel = choice }
            if (panel == AccountPanel.Signal && identity == null) {
                com.vector.messenger.signal.SignalAccount {
                    if (signalProfiles.value.isEmpty()) {
                        if (signalFirst) onClose() else panel = if (showAccounts) AccountPanel.Overview else AccountPanel.Telegram
                    }
                }
            }
        }
        }
    }
}

@Composable
internal fun AuthenticationContent(state: AuthState, submit: (AuthAction) -> Unit, start: () -> Unit, onClose: () -> Unit,
    profileState: ProfileState = ProfileState(authenticated = true, loading = true), refreshProfile: () -> Unit = {},
    onAddAccount: (() -> Unit)? = null) {
    var changingNumber by remember { mutableStateOf(false) }
    LaunchedEffect(state.stepRevision, state.step::class) { changingNumber = false }
    val step = if (changingNumber) AuthStep.Phone else state.step
    // Authentication input is deliberately not rememberSaveable and never enters a SavedStateHandle.
    var input by remember(step::class) { mutableStateOf("") }
    var logoutConfirmation by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().designCanvas().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Telegram account", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            DefaultIconControl(MaterialSymbols.Close, "Close account", { input = ""; onClose() }, quiet = true)
        }
        if (onAddAccount != null && com.vector.messenger.signal.signalAvailable) {
            DefaultAction("Add account", onAddAccount, icon = MaterialSymbols.Add, animateTone = true)
        }
        when (step) {
            AuthStep.Starting -> { CircularProgressIndicator(Modifier.size(28.dp)); Text("Restoring your Telegram session…") }
            AuthStep.Phone, is AuthStep.Code, is AuthStep.Password, AuthStep.Email, is AuthStep.EmailCode -> {
                val title = when (step) {
                    AuthStep.Phone -> "Your phone number"
                    is AuthStep.Code -> "Verification code"
                    is AuthStep.Password -> "Two-step verification"
                    AuthStep.Email -> "Email address"
                    else -> "Email verification"
                }
                Text(title, style = MaterialTheme.typography.headlineSmall)
                Text(when (step) {
                    AuthStep.Phone -> "Enter your phone number with its country code, for example +441234567890."
                    is AuthStep.Code -> step.delivery
                    is AuthStep.Password -> if (step.hint.isEmpty()) "Enter your Telegram two-step verification password." else "Password hint: ${step.hint}"
                    AuthStep.Email -> "Telegram requires an email address for this sign-in."
                    is AuthStep.EmailCode -> "Enter the code sent to ${step.pattern}."
                }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val secret = step is AuthStep.Password || step is AuthStep.Code || step is AuthStep.EmailCode
                OutlinedTextField(
                    value = input, onValueChange = { input = it }, label = { Text(title) }, singleLine = true, enabled = !state.busy,
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = when (step) { AuthStep.Phone -> KeyboardType.Phone; AuthStep.Email -> KeyboardType.Email; else -> KeyboardType.Password }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(enabled = (if (step is AuthStep.Password) input.isNotEmpty() else input.isNotBlank()) && !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                    val value = input
                    if (step != AuthStep.Phone) input = ""
                    submit(when (step) {
                        AuthStep.Phone -> AuthAction.Phone(normalizePhoneNumber(value))
                        is AuthStep.Code -> AuthAction.Code(value.trim())
                        is AuthStep.Password -> AuthAction.Password(value)
                        AuthStep.Email -> AuthAction.Email(value.trim())
                        else -> AuthAction.EmailCode(value.trim())
                    })
                }) {
                    if (state.busy) CircularProgressIndicator(Modifier.size(16.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                    Text(if (state.busy) "Checking…" else "Continue")
                }
                // Use the actual TDLib step, including when a local change-number form is open.
                // Keep displaying it until WaitOtherDeviceConfirmation supplies a native link.
                if (state.step.canStartQr() && (step == AuthStep.Phone || step is AuthStep.Code))
                    TextButton(enabled = !state.busy, onClick = { submit(AuthAction.Qr) }) { Text("Sign in with a QR code") }
                if ((step is AuthStep.Code && step.canResend) || step is AuthStep.EmailCode) {
                    TextButton(enabled = !state.busy && state.resendSeconds == 0, onClick = { submit(AuthAction.Resend) }) {
                        Text(if (state.resendSeconds > 0) "Request another code in ${state.resendSeconds}s" else "Request another code")
                    }
                    Text((step as? AuthStep.Code)?.nextDelivery?.let { "Next method: $it. Telegram controls its availability." }
                        ?: "Telegram controls resend availability.", style = MaterialTheme.typography.bodySmall)
                }
                if (step is AuthStep.Code && !step.canResend)
                    Text("Telegram hasn't offered another verification option.", style = MaterialTheme.typography.bodySmall)
                if (step.canChangeNumber()) TextButton(enabled = !state.busy, onClick = { changingNumber = true }) { Text("Change phone number") }
                Text("Enter verification details only here. They are not saved or written to logs.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            is AuthStep.Qr -> {
                Text("Scan to sign in", style = MaterialTheme.typography.headlineSmall)
                Text("On another signed-in device, open Telegram → Settings → Devices → Link Desktop Device and scan this code.")
                LoginQr(step.link)
                Text("Phone verification is available again only if Telegram returns to a supported phone-verification step.", style = MaterialTheme.typography.bodySmall)
                Text("The code refreshes when Telegram provides a new link. Keep this screen private.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AuthStep.Ready -> {
                Text("Signed in to Telegram", style = MaterialTheme.typography.titleMedium)
                AccountProfileContent(profileState, refreshProfile)
                Text("Your Telegram session is restored automatically.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DefaultAction("Log out", { logoutConfirmation = true }, enabled = !state.busy)
            }
            AuthStep.LoggingOut -> { CircularProgressIndicator(Modifier.size(28.dp)); Text("Closing your Telegram session… Keep a network connection available to complete logout.") }
            AuthStep.Closed -> { Text("Session closed"); Button(onClick = start) { Text("Sign in again") } }
            is AuthStep.SetupRequired -> { Text("Developer setup required", style = MaterialTheme.typography.headlineSmall); Text(step.reason) }
            is AuthStep.Unsupported -> { Text("Additional Telegram step", style = MaterialTheme.typography.headlineSmall); Text(step.explanation) }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if (logoutConfirmation) DefaultDialog("Log out of Telegram?", { logoutConfirmation = false }) {
        Text("This closes the Telegram session and removes its local TDLib data after Telegram confirms logout. Demo chats are separate.")
        DefaultAction("Log out", { logoutConfirmation = false; submit(AuthAction.Logout) }, destructive = true)
        DefaultAction("Cancel", { logoutConfirmation = false })
    }
}

@Composable
internal fun LoginQr(link: String, description: String = "Telegram login QR code",
    error: String = "Unable to display this QR code. Wait for Telegram to provide an updated link.") {
    // Drop the previous bitmap immediately on a new TDLib link, including on expiry/rotation.
    key(link) {
        var failed by remember { mutableStateOf(false) }
        val bitmap by produceState<ImageBitmap?>(null, link) {
            try {
                value = withContext(Dispatchers.Default) {
                    val matrix = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 640, 640)
                    val pixels = IntArray(640 * 640) { index -> if (matrix[index % 640, index / 640]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
                    Bitmap.createBitmap(pixels, 640, 640, Bitmap.Config.ARGB_8888).asImageBitmap()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
        }
        bitmap?.let { Image(it, description, Modifier.fillMaxWidth().aspectRatio(1f).padding(8.dp)) }
            ?: if (failed) Text(error)
            else CircularProgressIndicator(Modifier.size(28.dp))
    }
}

@Composable
private fun AccountRow(name: String, provider: String, selected: Boolean, click: () -> Unit, avatar: @Composable () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val enabled = LocalAppearance.current.haptics
    Surface(color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)) {
        Row(Modifier.fillMaxWidth().clickable {
            if (enabled) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
            click()
        }.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            avatar()
            Column(Modifier.weight(1f)) {
                Text(name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProviderGlyph(provider.lowercase())
                    Text(provider, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

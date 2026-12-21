package com.vector.messenger.signal

import androidx.compose.runtime.Composable
import com.vector.core.provider.ProviderRegistry

@Composable internal fun SignalSession(registry: ProviderRegistry, messaging: com.vector.core.messaging.MessagingEngine,
    preferences: com.vector.messenger.feature.PreferencesViewModel) = Unit
internal const val signalAvailable = false
@Composable internal fun SignalAccount(onClose: () -> Unit) = Unit
@Composable internal fun signalListings(): List<SignalListing>? = null
@Composable internal fun SignalContactPortrait(entry: SignalListing) = Unit
@Composable internal fun SignalAvatar(entry: SignalListing) = Unit
internal fun openSignal(entry: SignalListing) = Unit
internal fun pinSignal(entry: SignalListing) = Unit
@Composable internal fun SignalProfileEdit(identity: com.vector.messenger.feature.profile.ProfileIdentity) = Unit
@Composable internal fun SignalAccountControls(onConversation: () -> Unit) = Unit

@Composable internal fun SignalMediaLibrary(chat: com.vector.core.identity.CoreChatId?) = Unit

@Composable internal fun SignalSearchAction(term: String, enabled: Boolean, dismiss: () -> Unit) = Unit

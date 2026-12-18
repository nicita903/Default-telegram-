package com.vector.messenger.signal

import android.graphics.BitmapFactory
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.vector.messenger.feature.profile.ProfileCard
import com.vector.messenger.feature.profile.ProfileTile
import com.vector.messenger.design.VectorIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.design.DefaultDesign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun signalListings(): List<SignalListing>? {
    val inbox = Session.instance?.inbox?.collectAsStateWithLifecycle()?.value ?: return null
    val peers by inbox.peers.collectAsStateWithLifecycle()
    return remember(peers) { peers.map {
        SignalListing(it.id, it.stableKey, it.name, if (it.changed) "Check safety number" else it.preview,
            it.last, it.pinned, it.unread, it.contact, it.photo)
    } }
}

internal fun openSignal(entry: SignalListing) {
    val inbox = Session.instance?.inbox?.value ?: return
    if (inbox.account != entry.id.accountId || inbox.peers.value.none { it.id == entry.id }) return
    Session.target = entry.id
    inbox.open(entry.id.remoteId)
}

internal fun pinSignal(entry: SignalListing) {
    Session.instance?.inbox?.value?.pin(entry.id, !entry.pinned)
}

@Composable
internal fun SignalContactPortrait(entry: SignalListing) {
    var show by remember(entry.userId) { mutableStateOf(false) }
    Box(Modifier.clickable(onClickLabel = "Signal contact profile") { show = true }) { SignalAvatar(entry) }
    if (show) Dialog(onDismissRequest = { show = false }, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Box(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(24.dp))) {
            ProfileCard(entry.title, false, { 1f }, subtitle = {
                Text("Signal", style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
            }, actions = {
                ProfileTile(VectorIcons.Chat, "Message", { show = false; openSignal(entry) }, Modifier.fillMaxWidth(), primary = true)
            }, avatar = { SignalAvatar(entry, 60) }, details = { SignalMediaLibrary(entry.id) })
        }
    }
}

@Composable
internal fun SignalAvatar(entry: SignalListing, size: Int = 42) {
    val inbox = Session.instance?.inbox?.value
    val key = entry.key + "/" + entry.photo
    key(key) {
        val bitmap by produceState(Session.avatars.get(key), key) {
            if (inbox == null || value != null || entry.photo.isEmpty()) return@produceState
            val bytes = inbox.avatar(entry.id) ?: return@produceState
            val decoded = withContext(Dispatchers.Default) {
                try {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (options.outWidth !in 1..8192 || options.outHeight !in 1..8192) return@withContext null
                    options.inJustDecodeBounds = false
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 160)
                        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                } finally { bytes.fill(0) }
            }
            if (decoded != null && Session.instance?.inbox?.value === inbox) {
                Session.avatars.put(key, decoded)
                value = decoded
            }
        }
        val colors = DefaultDesign.colors
        Box(Modifier.size(size.dp).clip(DefaultDesign.avatarShape).background(colors.accent), contentAlignment = Alignment.Center) {
            Crossfade(bitmap, label = "Contact photo") { photo ->
                if (photo != null) Image(photo.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Text(entry.title.take(1).uppercase(), color = colors.onAccent)
            }
        }
    }
}

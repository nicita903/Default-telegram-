package com.vector.messenger.signal

import com.vector.messenger.feature.profile.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import com.vector.messenger.R
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import kotlinx.coroutines.launch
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
            it.last, it.pinned, it.unread, it.contact, it.photo, it.phone, it.username)
    } }
}

internal fun openSignal(entry: SignalListing) {
    val inbox = Session.instance?.inbox?.value ?: return
    if (inbox.account != entry.id.accountId || inbox.peers.value.none { it.id == entry.id }) return
    Session.target = entry.id
    inbox.open(entry.id.remoteId)
}

internal fun pinSignal(entry: SignalListing) {
    val inbox = Session.instance?.inbox?.value ?: return
    val peer = inbox.peers.value.firstOrNull { it.id == entry.id } ?: return
    if (Session.pinLimit?.allow("s:${peer.stableKey}", peer.pinned) != false) inbox.pin(entry.id, !peer.pinned)
}

@Composable
internal fun SignalContactPortrait(entry: SignalListing) {
    var show by remember(entry.userId) { mutableStateOf(false) }
    Box(Modifier.clickable(onClickLabel = "Signal contact profile") { show = true }) { SignalAvatar(entry) }
    if (show) SignalContactProfile(entry, null, { show = false }, { show = false; openSignal(entry) })
}

@Composable
internal fun SignalContactProfile(entry: SignalListing, nameOrigin: Rect?, onClose: () -> Unit,
    message: () -> Unit, search: (() -> Unit)? = null) {
    val inbox = Session.instance?.inbox?.collectAsStateWithLifecycle()?.value ?: return
    if (inbox.account != entry.id.accountId) return
    val settings = LocalAppearance.current
    val canvas = profileCanvas()
    var closing by remember(entry.id) { mutableStateOf(false) }
    val shared = nameOrigin != null && VectorMotionSpec.strength(settings) > 0f
    val dismiss: () -> Unit = { if (shared) closing = true else onClose() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window, canvas, settings.reducedMotion, settings.intensity, nameOrigin) {
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if (shared) android.graphics.Color.TRANSPARENT else canvas.toArgb()))
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(if (nameOrigin != null || VectorMotionSpec.strength(settings) == 0f) 0 else R.style.DefaultFloatingWindowAnimation)
            onDispose { }
        }
        ContactNameTransition(nameOrigin, closing, onClose) {
            val initialPhoto = LocalProfileEntrance.current?.source?.image
            val thumbnail = remember(entry.id) { initialPhoto }
            val photo = signalPhoto(entry) ?: thumbnail
            val tabs = remember { listOf("Media", "Files", "Audio", "Links") }
            val pager = rememberPagerState { tabs.size }
            val scope = rememberCoroutineScope()
            ProfilePortraitLayout(Portrait(entry.title, null, null, photo),
                Modifier.then(LocalProfileEntrance.current?.backdrop(canvas) ?: Modifier.background(canvas)).safeDrawingPadding(),
                back = dismiss, onPullDismiss = dismiss, fromConversation = true,
                header = { height, rounding ->
                    Column {
                        if (photo != null) Spacer(Modifier.fillMaxWidth().height(height))
                        ProfileCard(entry.title, photo != null, rounding, subtitle = {
                            Text("Signal", style = MaterialTheme.typography.labelSmall,
                                color = if (photo != null) androidx.compose.ui.graphics.Color.White else DefaultDesign.colors.secondary)
                        }, actions = {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (search == null) ProfileTile(VectorIcons.Chat, "Message", message, Modifier.weight(1f), primary = true)
                                if (search != null) ProfileTile(MaterialSymbols.Search, "Search", search, Modifier.weight(1f))
                            }
                        }, avatar = { SignalAvatar(entry, 60) }, details = {})
                    }
                }, categories = {
                    ProfileCategories(pager, canvas, tabs) { tab ->
                        scope.launch {
                            if (VectorMotionSpec.strength(settings) == 0f) pager.scrollToPage(tab)
                            else pager.animateScrollToPage(tab)
                        }
                    }
                }, pages = {
                    val revision by inbox.transfers.updates.collectAsStateWithLifecycle()
                    val files by produceState<List<SignalMediaEntry>?>(null, inbox, entry.id, revision) {
                        value = inbox.transfers.library(entry.id)
                    }
                    HorizontalPager(pager, modifier = Modifier.fillMaxSize(), verticalAlignment = Alignment.Top) { tab ->
                        if (tab == 3) SignalLinks(inbox, entry)
                        else {
                            val entries = remember(files, tab) {
                                files?.filter { file ->
                                    val category = when {
                                        file.item.photo || file.item.video -> 0
                                        file.item.mime.startsWith("audio/") -> 2
                                        else -> 1
                                    }
                                    category == tab
                                }
                            }
                            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (entries == null) item { androidx.compose.material3.CircularProgressIndicator() }
                                else if (entries.isEmpty()) item { Text("Nothing shared yet", color = DefaultDesign.colors.secondary) }
                                else items(entries, key = { it.message.remoteId + "/" + it.item.id }) { file ->
                                    SignalAttachments(inbox, file.message, listOf(file.item), false, file.timed)
                                }
                            }
                        }
                    }
                })

        }
    }
}

@Composable
private fun signalPhoto(entry: SignalListing): androidx.compose.ui.graphics.ImageBitmap? {
    val inbox = Session.instance?.inbox?.value
    if (inbox?.account != entry.id.accountId) return null
    val key = entry.key + "/" + entry.photo
    return key(inbox, key) {
        val bitmap by produceState(Session.avatars.get(key), key) {
            if (value != null || entry.photo.isEmpty()) return@produceState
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
        remember(bitmap) { bitmap?.asImageBitmap() }
    }
}

@Composable
internal fun SignalAvatar(entry: SignalListing, size: Int = 42) {
    val image = signalPhoto(entry)
    val anchor = LocalAvatarAnchor.current
    SideEffect { anchor?.apply { name = entry.title; this.image = image; owner = 0L } }
    PinTint(image)
    val edge = LocalDirectoryEdge.current.takeIf { it > 0 } ?: size
    Box(Modifier.size(edge.dp).clip(DefaultDesign.avatarShape), contentAlignment = Alignment.Center) {
        Crossfade(image, label = "Contact photo") { photo ->
            if (photo != null) Image(photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else ChatAvatar(entry.title, edge.dp)
        }
    }
}

@Composable
internal fun SignalSearchAction(term: String, enabled: Boolean, dismiss: () -> Unit) {
    val inbox = Session.instance?.inbox?.collectAsStateWithLifecycle()?.value ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = DefaultDesign.colors
    var busy by remember(inbox) { mutableStateOf(false) }
    var notice by remember(inbox) { mutableStateOf<String?>(null) }
    val sync by inbox.syncState.collectAsStateWithLifecycle()
    val automatic by inbox.discoveryEnabled.collectAsStateWithLifecycle()
    var enableAfterGrant by remember(inbox) { mutableStateOf(false) }
    val access = android.Manifest.permission.READ_CONTACTS
    var region by androidx.compose.runtime.saveable.rememberSaveable(inbox) {
        mutableStateOf(inbox.contactRegion.ifBlank {
            val sim = runCatching {
                context.getSystemService(android.telephony.TelephonyManager::class.java)?.simCountryIso
            }.getOrNull()
            sim?.takeIf { it.length == 2 }?.uppercase(java.util.Locale.ROOT)
                ?: java.util.Locale.getDefault().country
        })
    }
    var requested by remember(inbox) { mutableStateOf(false) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        requested = true
        if (contactAccess(readsPhonebook = true, granted, requested) == ContactAccess.Sync &&
            Session.instance?.inbox?.value === inbox) {
            if (enableAfterGrant) inbox.setDiscovery(true, region) else inbox.checkPhoneContacts(region)
        }
        else notice = "Contacts unavailable. You can still search by username or number."
    }
    if (term.isBlank()) {
        Text("Country for local numbers · Phone, SIM, Samsung and Google contacts are checked privately. Names stay here.",
            style = MaterialTheme.typography.bodySmall, color = colors.secondary)
        ContactRegion(region) { region = it; notice = null }
        val available = enabled && !inbox.cached && sync != "Requesting contacts"
        fun scan(enable: Boolean) {
            enableAfterGrant = enable
            notice = null
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, access) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            when (contactAccess(readsPhonebook = true, granted, requested)) {
                ContactAccess.Sync -> if (enable) inbox.setDiscovery(true, region) else inbox.checkPhoneContacts(region)
                ContactAccess.Ask -> permission.launch(access)
                ContactAccess.Denied -> notice = "Allow Contacts in Android settings to refresh."
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Refresh Signal contacts automatically", Modifier.weight(1f), color = colors.text,
                style = MaterialTheme.typography.bodyMedium)
            androidx.compose.material3.Switch(checked = automatic, enabled = available, onCheckedChange = {
                if (it) scan(true) else inbox.setDiscovery(false, region)
            })
        }
        androidx.compose.material3.TextButton(enabled = available, onClick = { scan(false) }) {
            Text("Find Signal contacts on this phone")
        }
        if (!inbox.primary) androidx.compose.material3.TextButton(enabled = available, onClick = {
            notice = null
            inbox.requestSync()
        }) { Text("Sync from primary device") }
        Text(notice ?: sync, style = MaterialTheme.typography.bodySmall, color = colors.secondary)
    } else {
        androidx.compose.material3.TextButton(enabled = enabled && !busy && !inbox.cached, onClick = {
            busy = true
            notice = null
            scope.launch {
                val id = inbox.findRecipient(term)
                busy = false
                if (id != null && Session.instance?.inbox?.value === inbox) {
                    dismiss()
                    Session.target = id
                    inbox.open(id.remoteId)
                } else notice = inbox.error.value ?: "Recipient unavailable"
            }
        }) {
            Text(if (busy) "Looking up…" else if (term.startsWith("+")) "Look up phone number" else "Look up exact username")
        }
        Text(notice ?: "Use username.123 or a number starting with + and country code.", color = colors.secondary)
    }
}

private val httpLink = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

@Composable
private fun SignalLinks(inbox: SignalInbox, entry: SignalListing) {
    val page by inbox.page.collectAsStateWithLifecycle()
    val links by produceState<List<String>?>(null, inbox, entry.id, page, entry.time) {
        value = null
        val bodies = inbox.sharedLinkText(entry.id)
        value = withContext(Dispatchers.Default) {
            bodies.asSequence().flatMap { httpLink.findAll(it) }.map { it.value.trimEnd('.', ',', ')') }
                .distinct().take(100).toList()
        }
    }
    val urls = links
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    var failed by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        if (failed) item { Text("Could not open link", color = MaterialTheme.colorScheme.error) }
        if (urls == null) item { androidx.compose.material3.CircularProgressIndicator() }
        else if (urls.isEmpty()) item { Text("No shared links", color = DefaultDesign.colors.secondary) }
        else items(urls) { url ->
            Text(url, Modifier.fillMaxWidth().clickable {
                failed = runCatching { uri.openUri(url) }.isFailure
            }.padding(vertical = 12.dp), color = DefaultDesign.colors.accent, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

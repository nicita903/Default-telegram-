package com.vector.messenger.feature

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.media.PhotoQuality
import com.vector.messenger.design.*
import com.vector.messenger.feature.media.*
import kotlinx.coroutines.*

@Stable
class AttachmentDock internal constructor() {
    internal var category by mutableIntStateOf(0)
    internal var ready by mutableStateOf(false)
    internal var enabled by mutableStateOf(false)
    internal var press: (Int) -> Unit = {}
}

@Composable
internal fun AttachmentPicker(
    model: ChatsViewModel, dock: AttachmentDock, selection: List<String>, documents: List<DocumentDraft>,
    formats: Map<String, PhotoQuality>, caption: TextFieldValue, album: Boolean,
    busy: Boolean, uncertain: Boolean, error: String?, onSelect: (String) -> Unit,
    onFormat: (String, PhotoQuality) -> Unit, onCaption: (TextFieldValue) -> Unit,
    onAlbum: (Boolean) -> Unit, browse: (() -> Unit)?, send: () -> Unit,
    sendPreview: (String, () -> Unit) -> Unit, restricted: Boolean,
    share: (SharedCard) -> Unit, dismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val library = remember(model) { model.photoGallery?.attachments() ?: LocalPhotoGallery(context.applicationContext).attachments() }
    val controller = remember(library) { LocalGalleryController(library, scope) }
    // Compose may still measure the previous lazy layout during a MediaStore refresh.
    // Capture the same immutable list for the item count, keys and content.
    val state = controller.state.collectAsStateWithLifecycle().value
    val haptic = LocalHapticFeedback.current
    val appearance = LocalAppearance.current
    fun close() { if (!busy) dismiss() }
    fun tick() { if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf<LocalPhoto?>(null) }
    var card by remember { mutableStateOf<SharedCard?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    val editable = !busy && !uncertain
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { controller.refresh() }
    fun grant() {
        val permissions = LocalPhotoGallery.permissions
        access.launch(if (Build.VERSION.SDK_INT >= 33) permissions + Manifest.permission.READ_MEDIA_VIDEO else permissions)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) controller.refresh()
            if (event == Lifecycle.Event.ON_STOP) controller.stop()
        }
        lifecycle.addObserver(listener)
        val stop = runCatching { controller.observe {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller.changed()
        } }.getOrElse { {} }
        onDispose { lifecycle.removeObserver(listener); stop(); controller.stop() }
    }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (tab == 2 && allowed) scope.launch {
            reading = true
            try { card = currentPin(context) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { card = null }
            finally { reading = false }
            if (card == null) notice = "Check location services and try again."
        } else if (tab == 2) notice = "Allow approximate location to share a pin."
    }
    val contact = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (tab == 3 && result.resultCode == Activity.RESULT_OK && uri != null) scope.launch {
            reading = true
            try {
                card = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content" && uri.authority == ContactsContract.AUTHORITY)
                    context.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use {
                        if (!it.moveToFirst()) return@use null
                        val number = it.getString(1)?.takeIf(String::isNotBlank) ?: return@use null
                        SharedCard.Person(it.getString(0).orEmpty().ifBlank { number }, number)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { card = null }
            finally { reading = false }
            if (card == null) notice = "Choose a contact with a phone number."
        }
    }
    fun back() {
        if (busy) return
        when {
            preview != null -> preview = null
            expanded && tab < 2 -> expanded = false
            else -> close()
        }
    }
    val item = preview
    val sharing = tab >= 2
    val ready = editable && !reading && item == null && (if (sharing) card != null else selection.isNotEmpty())
    val titles = listOf("Gallery", "Files", "Location", "Contact")
    val photos = remember(state.photos) { state.photos.associateBy { it.uri } }
    val strip = rememberLazyListState()
    val grid = rememberLazyGridState()
    fun openPreview(photo: LocalPhoto) {
        preview = photo
    }
    fun toggle(uri: String) {
        if (!editable) return
        if (uri !in selection && selection.size >= 100) { notice = "Choose up to 100 items."; return }
        notice = null
        tick()
        onSelect(uri)
    }
    LaunchedEffect(state.folder?.key) { strip.scrollToItem(0); grid.scrollToItem(0) }
    BackHandler { back() }
    val focus = LocalFocusManager.current
    DisposableEffect(dock) {
        onDispose { dock.press = {}; dock.ready = false; dock.enabled = false; dock.category = 0 }
    }
    SideEffect {
        dock.category = tab
        dock.enabled = editable && !reading && item == null
        dock.ready = ready
        dock.press = { i ->
            if (i == 4 && ready) {
                focus.clearFocus()
                if (sharing) card?.let(share) else send()
            } else if (i in 0..3 && dock.enabled && tab != i) {
                focus.clearFocus()
                tab = i
                if (i >= 2) expanded = false
                card = null
                notice = null
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
            val height = maxHeight
            LaunchedEffect(item?.uri) { if (item != null) focus.clearFocus() }
            val compact = height < 430.dp
            val trayHeight by animateDpAsState(
                if (expanded) (height - 60.dp).coerceAtLeast(72.dp) else if (compact) 84.dp else 116.dp,
                tween(290, easing = TrayEase), label = "Gallery height")
            // Use the conversation's existing wallpaper blur behind every attachment category.
            val trayText = DefaultDesign.colors.text
            val trayAccent = composerPlaneTint()
            val detail = DefaultDesign.colors.secondary
            val surface = composerButtonBrush()
            Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = selection.isNotEmpty() && !sharing && !expanded && height >= 285.dp,
                        modifier = Modifier.align(Alignment.End),
                        enter = fadeIn(tween(195)) + slideInVertically(tween(290, easing = TrayEase)) { it / 5 },
                        exit = fadeOut(tween(120)) + shrinkVertically(tween(175))) {
                        DraftCard(selection, documents, photos, formats, controller, state.revision, caption,
                            onCaption, editable, compact, ::openPreview, ::toggle, { expanded = true })
                    }
                    val drag = Modifier.pointerInput(tab, expanded, busy) {
                        var travel = 0f
                        detectVerticalDragGestures(onDragStart = { travel = 0f }, onDragEnd = {
                            if (!busy && travel > 36.dp.toPx()) back()
                            if (!busy && travel < -36.dp.toPx() && tab < 2) expanded = true
                        }) { _, dy -> travel += dy }
                    }
                    Box(Modifier.fillMaxWidth().then(drag).height(48.dp)) {
                        Box(Modifier.align(Alignment.TopCenter).offset(y = 5.dp).size(38.dp, 3.dp)
                            .background(trayText.copy(alpha = .42f), CircleShape))
                        Row(Modifier.fillMaxSize().padding(start = 15.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                        var folders by remember { mutableStateOf(false) }
                        Box(Modifier.widthIn(max = 104.dp)) {
                            val folder = state.folder?.takeIf { it.key != "all" }
                            val canBrowse = tab == 0 && state.folders.size > 1
                            Text(if (canBrowse) folder?.name ?: "Gallery" else titles[tab], modifier = Modifier.clickable(enabled = canBrowse && editable) { folders = true }.padding(vertical = 8.dp),
                                maxLines = 1, color = trayText, style = MaterialTheme.typography.titleMedium)
                            if (canBrowse) DefaultActionMenu(folders, { folders = false }) {
                                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                                    state.folders.forEach { entry ->
                                        val label = when {
                                            entry.key == "all" -> "Gallery"
                                            entry.collection?.contains("/video/") == true -> entry.name + " · Videos"
                                            else -> entry.name
                                        }
                                        TextButton({ controller.folder(entry); folders = false }) { Text(label + " (" + entry.count + ")") }
                                    }
                                }
                            }
                        }
                        if (!sharing && selection.isNotEmpty()) Text(
                            if (album) "   ${selection.size} selected" else "   ${selection.size} separate",
                            modifier = Modifier.clickable(enabled = editable && selection.size > 1,
                                onClickLabel = if (album) "Send separately" else "Group as album") { tick(); onAlbum(!album) },
                            color = trayAccent, style = MaterialTheme.typography.labelMedium)

                        Spacer(Modifier.weight(1f))
                        if (tab < 2) {
                            if (tab == 0 && state.access == GalleryAccess.Limited) TextButton(onClick = ::grant, enabled = editable) { Text("Access") }
                            IconButton({ expanded = !expanded }, enabled = !busy) {
                                DesignIcon(if (expanded) MaterialSymbols.KeyboardArrowDown else MaterialSymbols.KeyboardArrowUp,
                                    if (expanded) "Collapse" else "Expand", tint = trayText)
                            }
                        }
                        IconButton({ close() }, enabled = !busy) {
                            DesignIcon(MaterialSymbols.Close, "Close", tint = trayText)
                        }
                    }
                    }
                    val warning = notice ?: error ?: state.error?.takeIf { tab == 0 }
                    if (warning != null) Text(warning, Modifier.padding(horizontal = 14.dp), color = trayText, fontSize = 12.sp, maxLines = 2)
                    val entrance = remember(tab, expanded) { Animatable(0f) }
                    LaunchedEffect(entrance) { entrance.animateTo(1f, tween(290, easing = TrayEase)) }
                    Box(Modifier.weight(1f, fill = false).height(trayHeight).fillMaxWidth()
                        .then(if (!expanded) drag else Modifier).graphicsLayer {
                            alpha = .25f + .75f * entrance.value
                            translationY = 12.dp.toPx() * (1 - entrance.value)
                        }, contentAlignment = Alignment.Center) {
                        when (tab) {
                            0 -> when {
                                state.access == GalleryAccess.Denied -> TextButton(::grant, enabled = editable) { Text("Allow photos and videos", color = trayAccent) }
                                state.photos.isEmpty() -> Text(if (state.loading) "Loading…" else "No photos or videos", color = DefaultDesign.colors.secondary)
                                else -> {
                                    val page = state.photos
                                    val revision = state.revision
                                    val more = state.more
                                    val tile: @Composable (Int) -> Unit = { i ->
                                        val photo = page[i]
                                        if (i == page.lastIndex && more) LaunchedEffect(photo.uri, revision) { controller.more() }
                                        GalleryTile(photo, controller, revision, selection.indexOf(photo.uri) + 1,
                                            formats[photo.uri], editable, { openPreview(photo) }, { toggle(photo.uri) })
                                    }
                                    if (expanded) LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), state = grid,
                                        contentPadding = PaddingValues(horizontal = 13.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(page.size, key = { page[it].uri }) { i -> Box(Modifier.aspectRatio(118f/129f)) { tile(i) } }
                                    } else LazyRow(Modifier.fillMaxSize(), state = strip, contentPadding = PaddingValues(horizontal = 13.dp),
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                        items(page.size, key = { page[it].uri }) { i -> Box(Modifier.fillMaxHeight().width(if (compact) 76.dp else 103.dp)) { tile(i) } }
                                    }
                                }
                            }
                            1 -> {
                                val fileTile: @Composable (Int) -> Unit = { index ->
                                    val doc = documents.getOrNull(index - 1)
                                    Box(Modifier.fillMaxSize().clip(TileShape).background(surface)
                                        .border(1.dp, trayText.copy(alpha = .1f), TileShape)
                                        .clickable(enabled = editable && (doc != null || browse != null)) {
                                            if (doc != null) toggle(doc.uri) else browse?.invoke()
                                        }.padding(11.dp)) {
                                        DesignIcon(if (doc == null) MaterialSymbols.Add else MaterialSymbols.Description,
                                            null, Modifier.size(27.dp), tint = trayAccent)
                                        if (doc != null) BadgeDot(selection.indexOf(doc.uri) + 1, Modifier.align(Alignment.TopEnd))
                                        Column(Modifier.align(Alignment.BottomStart)) {
                                            Text(doc?.name ?: if (browse == null) "Unavailable" else "Browse files", color = trayText,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                                            if (doc != null) Text(android.text.format.Formatter.formatShortFileSize(context, doc.size), color = detail, fontSize = 11.sp)
                                        }
                                    }
                                }
                                if (expanded) LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(horizontal = 13.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(documents.size + 1) { Box(Modifier.height(129.dp)) { fileTile(it) } }
                                } else LazyRow(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 13.dp),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                    items(documents.size + 1) { Box(Modifier.fillMaxHeight().width(144.dp)) { fileTile(it) } }
                                }
                            }
                            else -> {
                                val value = card
                                val pin = tab == 2
                                Box(Modifier.fillMaxSize().padding(horizontal = 14.dp).clip(TileShape)
                                    .clickable(enabled = editable && !reading) {
                                        notice = null
                                        card = null
                                        if (pin) location.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                                        else try { contact.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) }
                                        catch (_: Exception) { notice = "No contact picker is available." }
                                    }, contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        if (value == null) DesignIcon(if (pin) AttachmentPin else MaterialSymbols.Contacts,
                                            null, Modifier.background(surface, CircleShape).padding(9.dp).size(22.dp), tint = trayAccent)
                                        Text(when (value) {
                                            is SharedCard.Person -> value.name + "\n" + value.number
                                            is SharedCard.Pin -> "${value.lat}, ${value.lon}\nApproximate · ±${value.accuracy.toInt()} m"
                                            null -> if (reading) "Loading…" else if (pin) "Preview current location" else "Choose contact"
                                        }, Modifier.background(surface, CircleShape).padding(14.dp, 5.dp), color = trayText, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
            }
    }

    // Keep the gallery mounted at its current scroll position. Only the preview
    // lives outside the blurred activity window.
    if (item != null) {
        RegisterFloatingBackdrop()
        Dialog(onDismissRequest = ::back, properties = DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            securePolicy = capturePolicy(restricted))) {
            val transition = remember { MutableTransitionState(false).apply { targetState = true } }
            val dim = if (backdropBlurAvailable()) .16f else .42f
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)).safeDrawingPadding()
                .imePadding().padding(12.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null) { back() })
                androidx.compose.animation.AnimatedVisibility(transition,
                    enter = fadeIn(tween(150)) + scaleIn(tween(260, easing = TrayEase), initialScale = .945f) +
                        slideInVertically(tween(260, easing = TrayEase)) { it / 12 }) {
                    val page = state.photos
                    val index = page.indexOfFirst { it.uri == item.uri }
                    Box(Modifier.widthIn(max = 440.dp)) {
                        PreviewCard(item, model, formats[item.uri] ?: PhotoQuality.HD, selection.indexOf(item.uri) + 1,
                            selectedCount = selection.size, enabled = editable, canMove = index >= 0 && page.size > 1,
                            busy = busy, error = error, caption = caption.text, back = ::back,
                            toggle = { toggle(item.uri) },
                            send = {
                                if (editable && preview?.uri == item.uri) {
                                    tick()
                                    sendPreview(item.uri) { preview = null }
                                }
                            },
                            change = { onFormat(item.uri, it) },
                            move = { delta ->
                                if (editable && index >= 0 && page.size > 1) {
                                    if (index >= page.size - 3 && state.more) controller.more()
                                    preview = adjacentPhoto(page, item, delta)
                                }
                            })
                    }
                }
            }
        }
    }
}

private fun adjacentPhoto(page: List<LocalPhoto>, current: LocalPhoto, delta: Int): LocalPhoto {
    val index = page.indexOfFirst { it.uri == current.uri }
    if (page.size < 2 || index < 0) return current
    return page.getOrNull(Math.floorMod(index + delta, page.size)) ?: current
}

private val TrayEase = CubicBezierEasing(.2f, .7f, .2f, 1f)
private val Ink = Color(0xfff2f5ff)
private val Ice = Color(0xffb4d1ff)
private val Subtle = Color(0xffaab5ce)
private val KeyBrush = Brush.verticalGradient(listOf(Color(0xff3d475d), Color(0xff242b3e)))
private val WallBrush = Brush.verticalGradient(listOf(Color(0xff1c2236), Color(0xff101420)))
private val TileShape = RoundedCornerShape(16.dp)
@Composable
private fun Tag(text: String, modifier: Modifier) {
    Text(text, modifier.padding(5.dp).background(Color.Black.copy(.58f), CircleShape).padding(6.dp, 3.dp),
        color = Color.White, style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun AttachmentImage(controller: LocalGalleryController, photo: LocalPhoto, revision: Int, modifier: Modifier) {
    key(photo.uri, revision) {
        val bitmap by produceState<Bitmap?>(null) {
            value = controller.thumbnail(photo, revision)?.takeUnless { it.isRecycled }
        }
        Box(modifier) {
            bitmap?.let { Image(it.asImageBitmap(), if (photo.video) "Video" else "Photo", Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
        }
    }
}

@Composable
private fun BadgeDot(number: Int, modifier: Modifier = Modifier) {
    val fill by animateColorAsState(if (number > 0) Ice else Color(0x85161c2c), tween(155), label = "Selection")
    val pop = remember { Animatable(1f) }
    LaunchedEffect(number) {
        if (number > 0) { pop.snapTo(.8f); pop.animateTo(1f, spring(.65f, 650f)) }
        else pop.snapTo(1f)
    }
    Box(modifier.size(24.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }
        .background(fill, CircleShape).border(1.dp, Color(0xabffffff), CircleShape), contentAlignment = Alignment.Center) {
        if (number > 0) Text(number.toString(), color = Color(0xff122442), fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

private fun LocalPhoto.timeLabel() = "▶ %d:%02d".format(durationMs / 60000, durationMs / 1000 % 60)

@Composable
private fun GalleryTile(photo: LocalPhoto, controller: LocalGalleryController, revision: Int, number: Int,
    quality: PhotoQuality?, editable: Boolean, open: () -> Unit, toggle: () -> Unit) {
    val rim by animateColorAsState(if (number > 0) Ice else Color.Transparent, tween(175), label = "Photo rim")
    Box(Modifier.fillMaxSize().clip(TileShape).background(Color(0xff283146)).border(2.dp, rim, TileShape)) {
        AttachmentImage(controller, photo, revision, Modifier.fillMaxSize().clickable(enabled = editable, onClickLabel = "Preview", onClick = open))
        if (photo.video) Tag(photo.timeLabel(), Modifier.align(Alignment.BottomStart))
        if (quality == PhotoQuality.FILE) DesignIcon(MaterialSymbols.Description, "As file",
            Modifier.padding(6.dp).background(Color(0xce151e30), CircleShape).padding(4.dp).size(16.dp), tint = Ink)
        Box(Modifier.align(Alignment.TopEnd).size(40.dp).clickable(enabled = editable, onClick = toggle)
            .semantics { contentDescription = if (number == 0) "Select" else "Deselect item $number" }, contentAlignment = Alignment.Center) {
            BadgeDot(number)
        }
    }
}

@Composable
private fun DraftCard(selection: List<String>, documents: List<DocumentDraft>, photos: Map<String, LocalPhoto>,
    formats: Map<String, PhotoQuality>, controller: LocalGalleryController, revision: Int, caption: TextFieldValue,
    onCaption: (TextFieldValue) -> Unit, enabled: Boolean, compact: Boolean, open: (LocalPhoto) -> Unit,
    toggle: (String) -> Unit, expand: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    val field = remember { androidx.compose.ui.focus.FocusRequester() }
    val docs = documents.associateBy { it.uri }
    val allFiles = selection.all { it in docs }
    Column(Modifier.padding(end = 13.dp, bottom = 5.dp).width(282.dp).clip(shape).background(Color(0xff293e60))
        .border(1.dp, Color(0x49a6c4ff), shape).padding(4.dp).animateContentSize(tween(240, easing = TrayEase))) {
        if (!compact && allFiles) {
            Column(Modifier.heightIn(max = 104.dp).verticalScroll(rememberScrollState())) {
                selection.forEach { uri ->
                    val doc = docs[uri] ?: return@forEach
                    Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                        DesignIcon(MaterialSymbols.Description, null, Modifier.padding(9.dp), tint = Ice)
                        Column(Modifier.weight(1f)) {
                            Text(doc.name, color = Ink, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(android.text.format.Formatter.formatShortFileSize(LocalContext.current, doc.size), color = Subtle, fontSize = 11.sp)
                        }
                        IconButton({ toggle(uri) }, enabled = enabled) { DesignIcon(MaterialSymbols.Close, "Remove", tint = Subtle) }
                    }
                }
            }
        } else if (!compact && selection.isNotEmpty()) {
            val piece: @Composable (Int, Modifier) -> Unit = { i, mod ->
                val uri = selection[i]
                val doc = docs[uri]
                val photo = photos[uri] ?: LocalPhoto(uri, 0, 0, 0, "video" in Uri.parse(uri).pathSegments)
                val overflow = i == 2 && selection.size > 3
                Box(mod.clip(RoundedCornerShape(11.dp)).background(Color(0xff172032)).clickable(enabled = enabled) {
                    when { overflow -> expand(); doc != null -> toggle(uri); else -> open(photo) }
                }, contentAlignment = Alignment.Center) {
                    if (doc == null) AttachmentImage(controller, photo, revision, Modifier.fillMaxSize())
                    else DesignIcon(MaterialSymbols.Description, "Remove " + doc.name, tint = Ice)
                    if (overflow) Box(Modifier.matchParentSize().background(Color(0xac0c1529)), contentAlignment = Alignment.Center) {
                        Text("+${selection.size - 2}", color = Ink, fontWeight = FontWeight.SemiBold)
                    } else if (formats[uri] == PhotoQuality.FILE) Tag("File", Modifier.align(Alignment.BottomStart))
                    else if (photo.video) Tag(photo.timeLabel(), Modifier.align(Alignment.BottomStart))
                }
            }
            Row(Modifier.fillMaxWidth().height(126.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                piece(0, Modifier.weight(if (selection.size >= 3) 1.9f else 1f).fillMaxHeight())
                if (selection.size == 2) piece(1, Modifier.weight(1f).fillMaxHeight())
                if (selection.size >= 3) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    piece(1, Modifier.weight(1f).fillMaxWidth())
                    piece(2, Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 37.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(caption, { onCaption(reconcileEmojiEdit(caption, it)) },
                Modifier.weight(1f).focusRequester(field).padding(horizontal = 10.dp), enabled = enabled, maxLines = 2,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink), cursorBrush = SolidColor(Ice),
                decorationBox = { inner -> Box { if (caption.text.isEmpty()) Text("Add a caption…", color = Subtle, fontSize = 14.sp); inner() } })
            IconButton({ field.requestFocus() }, Modifier.size(36.dp), enabled = enabled) {
                DesignIcon(MaterialSymbols.Edit, "Edit caption", Modifier.size(17.dp), tint = Ice)
            }
        }
    }
}

@Composable
private fun PreviewCard(photo: LocalPhoto, model: ChatsViewModel, format: PhotoQuality, number: Int, selectedCount: Int,
    enabled: Boolean, canMove: Boolean, busy: Boolean, error: String?, caption: String, back: () -> Unit,
    toggle: () -> Unit, send: () -> Unit, change: (PhotoQuality) -> Unit, move: (Int) -> Unit) {
    val context = LocalContext.current
    val size by produceState<String?>(null, photo.uri) {
        value = null
        value = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.query(Uri.parse(photo.uri), arrayOf(android.provider.OpenableColumns.SIZE),
                    null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) android.text.format.Formatter.formatShortFileSize(context, c.getLong(0)) else null
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }
    val title = if (photo.video) "Video" else "Photo"
    val shape = RoundedCornerShape(25.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 552.dp).clip(shape).background(WallBrush)
        .border(1.dp, Color(0xff424e69), shape).clickable(interactionSource = null, indication = null) {}) {
        val reserved = (if (error == null) 0.dp else 52.dp) + (if (caption.isBlank()) 0.dp else 48.dp)
        val imageHeight = (maxHeight - 283.dp - reserved).coerceIn(125.dp, 269.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Box(Modifier.fillMaxWidth().height(63.dp), contentAlignment = Alignment.Center) {
                IconButton(back, Modifier.align(Alignment.CenterStart)) { DesignIcon(MaterialSymbols.ArrowBack, "Back", tint = Ink) }
                Text("$title preview", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                IconButton(toggle, Modifier.align(Alignment.CenterEnd).semantics {
                    contentDescription = if (number > 0) "Remove from selection" else "Add to selection"
                }, enabled = enabled) { BadgeDot(number) }
            }
            Box(Modifier.fillMaxWidth().height(imageHeight).clip(RoundedCornerShape(18.dp)).background(Color(0xff0e1220))
                .pointerInput(photo.uri, canMove, enabled) {
                    var distance = 0f
                    detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                        if (canMove && enabled && kotlin.math.abs(distance) > 46.dp.toPx()) move(if (distance > 0) -1 else 1)
                    }) { _, dx -> distance += dx }
                }, contentAlignment = Alignment.Center) {
                key(photo.uri) { PreviewMedia(photo, model) }
                if (canMove) for (direction in listOf(-1, 1)) {
                    IconButton({ move(direction) }, Modifier.align(if (direction < 0) Alignment.CenterStart else Alignment.CenterEnd)
                        .size(52.dp), enabled = enabled) {
                        DesignIcon(if (direction < 0) MaterialSymbols.ArrowBack else MaterialSymbols.KeyboardArrowRight,
                            if (direction < 0) "Previous" else "Next", Modifier.background(Color(0xb010182d), CircleShape)
                                .padding(8.dp).size(18.dp), tint = Ink)
                    }
                }
                if (photo.video) Tag(photo.timeLabel(), Modifier.align(Alignment.BottomStart).padding(7.dp))
            }
            Row(Modifier.fillMaxWidth().height(51.dp).padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$title quality", Modifier.weight(1f), color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                size?.let { Text("$it original", color = Subtle, fontSize = 12.sp) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PhotoQuality.values().forEach { q ->
                    val active = format == q
                    val fill by animateColorAsState(if (active) Color(0xff435e86) else Color.Transparent, tween(190), label = "Quality")
                    Box(Modifier.weight(1f).height(42.dp).clip(CircleShape).background(KeyBrush).background(fill)
                        .border(1.dp, if (active) Color(0xff96bdf8) else Color(0x20ffffff), CircleShape)
                        .semantics { selected = active }.clickable(enabled = enabled) { change(q) }, contentAlignment = Alignment.Center) {
                        Text(when (q) { PhotoQuality.STANDARD -> "Standard"; PhotoQuality.HD -> "HD"; PhotoQuality.FILE -> "As file" },
                            color = if (active) Color(0xffd6e8ff) else Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Box(Modifier.heightIn(min = 58.dp).padding(horizontal = 5.dp), contentAlignment = Alignment.CenterStart) {
                Crossfade(format, animationSpec = tween(140), label = "Detail") { mode ->
                    Text(when (mode) {
                        PhotoQuality.STANDARD -> "Smaller size for faster sending."
                        PhotoQuality.HD -> "Higher detail with light compression."
                        PhotoQuality.FILE -> "Original file, including any location metadata."
                    }, color = Subtle, fontSize = 13.sp)
                }
            }
            if (caption.isNotBlank()) Text(caption, Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                color = Ink, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (error != null && !busy) Text(error, Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                color = Ink, fontSize = 13.sp)
            Box(Modifier.padding(horizontal = 2.dp).fillMaxWidth().height(51.dp).clip(CircleShape).background(KeyBrush)
                .border(1.dp, Ice.copy(alpha = .32f), CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = send), contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Ice, strokeWidth = 2.dp)
                else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    DesignIcon(ComposerPlane, null, Modifier.size(21.dp), tint = Ice)
                    Text(if (selectedCount == 0) "Send" else "Send selected ($selectedCount)", color = if (enabled) Ice else Subtle, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun PreviewMedia(photo: LocalPhoto, model: ChatsViewModel) {
    var failed by remember { mutableStateOf(false) }
    if (failed) { Text("Preview unavailable", color = Subtle); return }
    if (photo.video) {
        AndroidView(factory = { ctx ->
            VideoView(ctx).apply {
                setMediaController(MediaController(ctx))
                setOnErrorListener { _, _, _ -> failed = true; true }
                setOnPreparedListener { seekTo(1) }
                try { setVideoURI(Uri.parse(photo.uri)) } catch (_: Exception) { failed = true }
            }
        }, modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.stopPlayback() })
    } else {
        val edge = with(LocalDensity.current) { 368.dp.roundToPx().coerceIn(512, 1280) }
        var image by remember { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(photo.uri, edge) {
            try {
                val bitmap = model.photoPreview(photo.uri, edge)
                ensureActive()
                if (bitmap == null || bitmap.isRecycled || bitmap.width !in 1..1280 || bitmap.height !in 1..1280) failed = true
                else image = bitmap.asImageBitmap()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            catch (_: OutOfMemoryError) { failed = true }
        }
        val frame = image
        if (frame == null) CircularProgressIndicator(Modifier.size(24.dp), color = Ice, strokeWidth = 2.dp)
        else {
            val reveal = remember(frame) { Animatable(0f) }
            LaunchedEffect(reveal) { reveal.animateTo(1f, tween(210, easing = TrayEase)) }
            Image(frame, "Photo preview", Modifier.fillMaxSize().graphicsLayer {
                alpha = reveal.value
                scaleX = 1.025f - reveal.value * .025f
                scaleY = scaleX
            }, contentScale = ContentScale.Crop)
        }
    }
}

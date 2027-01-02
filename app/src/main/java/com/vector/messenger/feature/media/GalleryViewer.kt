package com.vector.messenger.feature.media

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.vector.core.media.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.ComposerPart
import com.vector.messenger.feature.rememberComposerHand
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.MenuAction
import kotlinx.coroutines.*
import kotlin.math.abs

internal class GalleryMovie {
    var player: Player? = null
    var wanted by mutableStateOf(true)
    var rendered by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var suspended by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var muted by mutableStateOf(false)
    var repeat by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
}

internal val LocalGalleryMovie = compositionLocalOf<GalleryMovie?> { null }
internal val LocalGalleryDrag = compositionLocalOf<GalleryDrag?> { null }

internal class GalleryDrag {
    var x by mutableFloatStateOf(0f)
    var width = 0f
    var previous = false
    var next = false
    var settling by mutableStateOf(false)
    var releaseAction: () -> Unit = {}
    fun move(delta: Float) {
        if (settling) return
        val edge = (delta > 0 && !previous) || (delta < 0 && !next)
        x = if (edge) delta.coerceIn(-width, width) * .14f else delta.coerceIn(-width, width)
    }
    fun release() { if (!settling && x != 0f) releaseAction() }
}

private enum class Sheet { Options, Speed, Grid, Share }

@Composable
internal fun BoxScope.GalleryViewer(
    items: List<MediaItem>, item: MediaItem, vm: MediaViewModel, actions: MediaViewerActions?,
    canExport: Boolean, failed: Boolean, select: (Long) -> Unit, onClose: () -> Unit
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val presentation by remember(item, state.session) { vm.observe(item) }
        .collectAsStateWithLifecycle(MediaPresentation())
    val settings = LocalAppearance.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val session = state.session
    val id = item.messageId
    val fid = item.media.file.id
    val file = state.files[fid] ?: presentation.takeIf { it.session == session }?.file?.takeIf { it.id == fid }
    val path = file?.takeIf { it.complete }?.path
    val thumb = item.media.thumbnail?.let { state.files[it.id] }
    val video = item.media.kind == MediaKind.Video
    val movie = remember(id, session) { GalleryMovie() }
    var sheet by remember(id, session) { mutableStateOf<Sheet?>(null) }
    var visible by rememberSaveable(id) { mutableStateOf(true) }
    val error by vm.error.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val entering = remember { Animatable(if (settings.reducedMotion) 1f else 0f) }
    LaunchedEffect(Unit) { entering.animateTo(1f, tween(VectorMotionSpec.duration(310, settings))) }
    val chrome by animateFloatAsState(if (visible) 1f else 0f,
        tween(VectorMotionSpec.duration(190, settings)), label = "Media controls")
    SideEffect { movie.suspended = sheet != null }
    LaunchedEffect(movie.failed, failed) { if (movie.failed || failed) visible = true }
    val drag = remember(session, id) { GalleryDrag() }
    val latestItems by rememberUpdatedState(items)
    fun settle(direction: Int) {
        if (drag.settling) return
        val next = if (direction == 0) null else adjacentMedia(latestItems, id, direction)
        drag.settling = true
        scope.launch {
            val end = if (next == null) 0f else -direction * drag.width
            animate(drag.x, end, animationSpec = tween(VectorMotionSpec.duration(
                if (next == null) 175 else 235, settings), easing = FastOutSlowInEasing)) { x, _ -> drag.x = x }
            if (next != null && latestItems.any { it.messageId == next.messageId }) select(next.messageId)
            drag.x = 0f
            drag.settling = false
        }
    }
    SideEffect { drag.releaseAction = { settle(0) } }
    val previewPath = thumb?.path ?: path.takeUnless { video }
    val preview by key(id, session) {
        produceState<DecodedMediaImage?>(null, previewPath) {
            value = previewPath?.let { MediaImages.load(it, 768, session) }
        }
    }
    val backdrop = if (android.os.Build.VERSION.SDK_INT >= 31 && !useLightweightEffects()) Modifier.blur(32.dp) else null
    if (backdrop != null) preview?.let {
        Image(it.image, null, Modifier.fillMaxSize().then(backdrop), contentScale = ContentScale.Crop, alpha = .36f)
    }
    BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer {
        clip = true
        alpha = entering.value
        scaleX = .94f + .06f * entering.value
        scaleY = scaleX
    }) {
        val widthPx = constraints.maxWidth.toFloat()
        SideEffect {
            drag.width = widthPx
            drag.previous = adjacentMedia(items, id, -1) != null
            drag.next = adjacentMedia(items, id, 1) != null
        }
        for (step in listOf(-1, 1)) {
            val neighbor = adjacentMedia(items, id, step) ?: continue
            key(neighbor.messageId) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val fraction = abs(drag.x / widthPx.coerceAtLeast(1f))
                    translationX = step * widthPx + drag.x
                    scaleX = .94f + .06f * fraction
                    scaleY = scaleX
                    alpha = fraction
                }) { GalleryTile(neighbor, vm, false) }
            }
        }
        // Use a single live player. Adjacent pages only decode still images.
        Box(Modifier.fillMaxSize().graphicsLayer {
            val fraction = abs(drag.x / widthPx.coerceAtLeast(1f))
            translationX = drag.x
            scaleX = 1f - .065f * fraction
            scaleY = scaleX
            alpha = 1f - .25f * fraction
        }) {
            key(session, id, fid) {
                val toggle = { visible = !visible }
                CompositionLocalProvider(LocalGalleryDrag provides drag, LocalGalleryMovie provides movie) {
                    if (!video) {
                        ZoomPhoto(item, file, thumb, session, toggle, onClose, ::settle, visible, preview)
                    } else {
                        if (!movie.rendered) preview?.let {
                            Image(it.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        }
                        if (path != null) VideoMedia(path, fid, false, PaddingValues(0.dp),
                            showControls = false, sourceWidth = item.media.width, sourceHeight = item.media.height,
                            onTap = toggle, onClose = onClose, onNavigate = ::settle)
                        else Box(Modifier.fillMaxSize().then(rememberMediaViewport(fid, item.media.width,
                            item.media.height, toggle, onClose, ::settle).gestures))
                    }
                }
            }
        }
    }
    if (chrome > .001f) {
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().graphicsLayer { alpha = chrome }
            .background(Brush.verticalGradient(listOf(Color.Black.copy(.65f), Color.Transparent)))
            .statusBarsPadding().padding(horizontal = 6.dp, vertical = 6.dp).heightIn(min = 48.dp)) {
            DefaultIconControl(MaterialSymbols.ArrowBack, "Close media", onClose,
                modifier = Modifier.align(Alignment.CenterStart), quiet = true)
            Text(actions?.detail?.takeIf { it.isNotBlank() } ?: actions?.title?.takeIf { it.isNotBlank() }
                ?: item.media.name, Modifier.align(Alignment.Center).fillMaxWidth(if (video) .39f else .58f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                style = MaterialTheme.typography.labelLarge, maxLines = 2, color = Color.White)
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                if (video) Box(Modifier.size(48.dp).clickable { sheet = Sheet.Speed }
                    .semantics { contentDescription = "Playback speed" }, contentAlignment = Alignment.Center) {
                    Text(movie.speed.toString().removeSuffix(".0") + "×", color = Color.White)
                }
                DefaultIconControl(MaterialSymbols.MoreVert, "More", { sheet = Sheet.Options }, quiet = true)
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().graphicsLayer {
            alpha = chrome
            translationY = (1f - chrome) * 10.dp.toPx()
        }.background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.72f))))
            .navigationBarsPadding().padding(horizontal = 6.dp, vertical = 6.dp)) {
            error?.let { Text(it, Modifier.padding(8.dp), color = Color.White) }
            if (video) MovieTimeline(movie, item.media.duration.toLong() * 1000L)
            if (file?.active == true) LinearProgressIndicator(progress = { file.progress },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 9.dp).height(2.dp))
            GalleryDock(item.chatId, entering.value, if (video) movie else null, path != null, failed,
                file?.active == true, fid in saving, fid in saved, canExport,
                canExport || actions?.forward != null,
                download = {
                    when {
                        file?.active == true -> vm.pause(fid)
                        path == null -> vm.download(item)
                        canExport -> vm.saveGallery(context, item)
                    }
                }, share = { sheet = Sheet.Share })
        }
    }
    val dismiss: () -> Unit = { sheet = null }
    if (sheet != null && sheet != Sheet.Share) {
        DefaultFloatingOverlay(dismiss) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(.5f))
                .pointerInput(Unit) { detectTapGestures { dismiss() } }.safeDrawingPadding(),
                contentAlignment = Alignment.Center) {
                if (sheet == Sheet.Grid) {
                    LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxWidth().fillMaxHeight(.78f).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(items,
                            key = { it.messageId }) { entry ->
                            Box(Modifier.aspectRatio(1f).background(Color.DarkGray).clickable {
                                dismiss(); select(entry.messageId)
                            }) { GalleryTile(entry, vm, true) }
                        }
                    }
                } else Column(Modifier.widthIn(max = 320.dp).fillMaxWidth(.85f).verticalScroll(rememberScrollState())) {
                    if (sheet == Sheet.Speed) {
                        listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).forEach { speed ->
                            MenuAction(speed.toString().removeSuffix(".0") + "×",
                                if (speed == movie.speed) VectorIcons.Check else MaterialSymbols.Speed) {
                                movie.speed = speed; dismiss()
                            }
                        }
                    } else {
                        actions?.showInChat?.let { go -> MenuAction("Show in chat", VectorIcons.Chat) { dismiss(); go() } }
                        MenuAction("All media", MaterialSymbols.PhotoLibrary) { sheet = Sheet.Grid }
                        actions?.forward?.let { forward ->
                            if (vm.sharing != null) MenuAction("Save to Saved Messages", MaterialSymbols.Star) {
                                dismiss(); vm.saveToSelf(context, item)
                            }
                            MenuAction("Forward", VectorIcons.Forward) { dismiss(); forward() }
                        }
                        actions?.copyLink?.let { copy -> MenuAction("Copy link", VectorIcons.Copy) { dismiss(); copy() } }
                        if (video) {
                            MenuAction(if (movie.repeat) "Turn off repeat" else "Repeat video", MaterialSymbols.Repeat) {
                                movie.repeat = !movie.repeat; dismiss()
                            }
                            MenuAction(if (movie.muted) "Unmute" else "Mute",
                                if (movie.muted) MaterialSymbols.VolumeUp else MaterialSymbols.VolumeOff) {
                                movie.muted = !movie.muted; dismiss()
                            }
                        }
                        if (canExport && path != null) MenuAction("Open in another app", VectorIcons.Share) {
                            dismiss(); vm.external(context, item, false, chooseApp = true)
                        }
                        actions?.delete?.let { delete -> MenuAction("Delete", MaterialSymbols.Close, true) { dismiss(); delete() } }
                    }
                }
            }
        }
    }
    MediaShareOverlay(sheet == Sheet.Share, item, vm, canExport, path != null,
        { vm.external(context, item, true) }, dismiss)
}

@Composable
private fun GalleryTile(item: MediaItem, vm: MediaViewModel, grid: Boolean) {
    val presentation by remember(item) { vm.observe(item) }.collectAsStateWithLifecycle(MediaPresentation())
    val thumb = item.media.thumbnail
    LaunchedEffect(grid, thumb?.id) {
        if (grid && thumb != null) vm.preview(item.copy(media = item.media.copy(file = thumb, thumbnail = null)))
    }
    val path = presentation.thumbnail?.path ?: presentation.file?.takeIf {
        it.complete && item.media.kind == MediaKind.Photo
    }?.path
    val bitmap by produceState<DecodedMediaImage?>(null, path, presentation.session, grid) {
        value = path?.let { MediaImages.load(it, if (grid) 256 else 768, presentation.session) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        bitmap?.let {
            Image(it.image, if (grid) item.media.name else null, Modifier.fillMaxSize(),
                contentScale = if (grid) ContentScale.Crop else ContentScale.Fit)
        }
        if (grid && item.media.kind == MediaKind.Video) DesignIcon(VectorIcons.Play, "Video", Modifier.size(24.dp), tint = Color.White)
        else if (grid && bitmap == null) Text(item.media.name, Modifier.padding(6.dp), maxLines = 2, color = Color.White)
    }
}

private fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0L) / 1000
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

@Composable
private fun MovieTimeline(movie: GalleryMovie, hint: Long) {
    var scrub by remember(movie) { mutableStateOf<Float?>(null) }
    val end = movie.duration.takeIf { it > 0 } ?: hint
    val at = scrub?.toLong() ?: movie.position
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock(at), color = Color.White, style = MaterialTheme.typography.labelMedium)
            Text(clock(end), color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
        Slider(value = at.toFloat().coerceIn(0f, end.coerceAtLeast(1L).toFloat()),
            onValueChange = { scrub = it }, valueRange = 0f..end.coerceAtLeast(1L).toFloat(),
            enabled = movie.duration > 0L && !movie.failed,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(.32f)),
            modifier = Modifier.fillMaxWidth().height(36.dp).semantics { contentDescription = "Seek video" },
            onValueChangeFinished = {
                scrub?.let { movie.position = it.toLong(); movie.player?.seekTo(it.toLong()) }
                scrub = null
            })
    }
}

@Composable
private fun GalleryDock(
    chatId: Long, entrance: Float, movie: GalleryMovie?, ready: Boolean, failed: Boolean, downloading: Boolean,
    saving: Boolean, saved: Boolean, canExport: Boolean, canShare: Boolean,
    download: () -> Unit, share: () -> Unit
) {
    val settings = LocalAppearance.current
    val videoWidth by animateFloatAsState(if (movie == null) 0f else 1f,
        tween(VectorMotionSpec.duration(260, settings)), label = "Playback slot")
    val buttons = settings.composer.buttons
    val mirrored = rememberComposerHand(chatId).mirrored
    val order = settings.composer.messageOrder
    fun source(index: Int) = when (order.getOrNull(if (mirrored) 3 - index else index)) {
        ComposerPart.Attachment -> VectorIcons.Plus
        ComposerPart.Action -> VectorIcons.Microphone
        ComposerPart.Emoji -> VectorIcons.Emoji
        else -> VectorIcons.Keyboard
    }
    val first = !ready || canExport
    val action = when {
        saving -> "Saving to Gallery"
        saved -> "Saved to Gallery"
        downloading -> "Pause download"
        failed && !ready -> "Retry download"
        !ready -> "Download media"
        else -> "Save to Gallery"
    }
    val symbol = when {
        saved -> VectorIcons.Check
        downloading -> VectorIcons.Pause
        failed && !ready -> VectorIcons.Refresh
        else -> VectorIcons.Download
    }
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun RowScope.slot(weight: Float, from: androidx.compose.ui.graphics.vector.ImageVector,
            icon: androidx.compose.ui.graphics.vector.ImageVector, description: String,
            enabled: Boolean, press: () -> Unit) {
            if (weight <= .001f) return
            Box(Modifier.weight(weight).fillMaxHeight().graphicsLayer { alpha = weight; clip = true }) {
                ComposerControl(if (entrance < .32f) from else icon, description, press, enabled,
                    composerButton = true, customColor = buttons, animateIcon = true)
            }
        }
        val saveWidth by animateFloatAsState(if (first) 1f else 0f, tween(VectorMotionSpec.duration(200, settings)), label = "Download slot")
        val shareWidth by animateFloatAsState(if (canShare) 1f else 0f, tween(VectorMotionSpec.duration(200, settings)), label = "Share slot")
        slot(1f - entrance + saveWidth * entrance, source(0),
            symbol, action, first && !saving && !saved, download)
        slot(1f - entrance, source(1), source(1), "Keyboard", false) {}
        slot(1f - entrance + videoWidth * entrance, source(2),
            when { movie?.failed == true -> VectorIcons.Refresh
                movie?.wanted == true -> VectorIcons.Pause
                else -> VectorIcons.Play },
            when { movie?.failed == true -> "Retry playback"
                movie?.wanted == true -> "Pause"
                else -> "Play" }, movie != null) {
            if (movie != null) movie.wanted = !movie.wanted
        }
        slot(1f - entrance + shareWidth * entrance, source(3),
            VectorIcons.Share, "Share media", canShare, share)
    }
}

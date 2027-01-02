package com.vector.messenger.feature.media

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.media.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.MenuAction
import androidx.compose.animation.core.*
import kotlinx.coroutines.*
import kotlin.math.*

data class MediaViewerActions(val title: String = "", val detail: String = "", val canExport: Boolean = false,
    val showInChat: (() -> Unit)? = null, val forward: (() -> Unit)? = null,
    val delete: (() -> Unit)? = null, val copyLink: (() -> Unit)? = null)

@Composable
fun MediaViewer(items: List<MediaItem>, initialId: Long, viewModel: MediaViewModel, loadActions: (suspend (MediaItem) -> MediaViewerActions)? = null, onClose: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var currentId by rememberSaveable(initialId, state.session) { mutableLongStateOf(initialId) }
    val item = items.find { it.messageId == currentId }
    LaunchedEffect(item, state.authenticated) { if (item == null || !state.authenticated) onClose() }
    if (item == null || !state.authenticated) return
    val file = state.files[item.media.file.id]
    val error by viewModel.error.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val saved by viewModel.saved.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    var menu by remember(currentId) { mutableStateOf(false) }
    var sharing by remember(currentId) { mutableStateOf(false) }
    var actions by remember(currentId, state.session) { mutableStateOf<MediaViewerActions?>(null) }
    val currentLoader by rememberUpdatedState(loadActions)
    LaunchedEffect(currentId, state.session) {
        actions = try { currentLoader?.invoke(item) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    val canExport = item.exportAllowed && (loadActions == null || actions?.canExport == true)
    val gallery = item.media.kind in listOf(MediaKind.Photo, MediaKind.Video)
    val galleryItems = remember(items) { items.filter { it.media.kind == MediaKind.Photo || it.media.kind == MediaKind.Video } }
    val readyToView = file?.let { it.complete && it.path != null } == true ||
        item.media.kind == MediaKind.Photo && item.media.thumbnail?.id?.let { state.files[it]?.path } != null
    LaunchedEffect(currentId, state.session, readyToView) {
        if (readyToView && item.media.kind in listOf(MediaKind.Photo, MediaKind.Video, MediaKind.Animation)) viewModel.reportOpened(item)
    }
    val failed = state.downloads.any { it.item.media.file.id == item.media.file.id && it.phase == DownloadPhase.Failed }
    fun share() { sharing = true }
    fun save() = viewModel.saveGallery(context, item)
    var controls by rememberSaveable(currentId) { mutableStateOf(true) }
    fun navigate(delta: Int) { adjacentMedia(items, currentId, delta)?.let { currentId = it.messageId } }
    val appearance=LocalAppearance.current
    val pageAlpha=remember(currentId,state.session){Animatable(if(appearance.reducedMotion)1f else 0f)}
    LaunchedEffect(currentId,state.session){pageAlpha.animateTo(1f,tween(VectorMotionSpec.duration(150,appearance)))}
    LaunchedEffect(item.media.file.id, state.session) {
        item.media.thumbnail?.let { viewModel.preview(item.copy(media = item.media.copy(file = it, thumbnail = null))) }
        // Opening is an explicit request. Large animations never auto-download inline.
        viewModel.download(item)
        // Prefetch adjacent small previews only; full-resolution files remain explicit requests.
        if (gallery) listOfNotNull(adjacentMedia(galleryItems, currentId, -1), adjacentMedia(galleryItems, currentId, 1)).forEach { adjacent ->
            adjacent.media.thumbnail?.let { thumbnail -> viewModel.preview(adjacent.copy(media = adjacent.media.copy(file = thumbnail, thumbnail = null))) }
        }
    }
    MediaViewerWindow(onClose, com.vector.messenger.feature.capturePolicy(!canExport)) {
            if (gallery) {
                GalleryViewer(galleryItems, item, viewModel, actions, canExport, failed,
                    select = { currentId = it }, onClose = onClose)
                return@MediaViewerWindow
            }
            key(state.session, item.messageId, item.media.file.id) {
                Box(Modifier.fillMaxSize().graphicsLayer {alpha=pageAlpha.value}) {
                when (item.media.kind) {
                    MediaKind.Sticker, MediaKind.AnimatedEmoji -> Box(Modifier.fillMaxSize().padding(48.dp), contentAlignment = Alignment.Center) {
                        ExpressionMedia(item, viewModel, Modifier.fillMaxWidth().aspectRatio(1f), explicit = true)
                    }
                    MediaKind.Photo, MediaKind.Video -> Unit // Handled by GalleryViewer above.
                    MediaKind.VideoNote -> Box(Modifier.align(Alignment.Center).padding(24.dp)) {
                        com.vector.messenger.feature.video.VideoNoteMessage(item, viewModel, true, false, null, false, {}, {}, {}, {})
                    }
                    MediaKind.Animation -> {
                        val path = file?.path
                        if (path != null && file.complete) {
                            if (item.media.mime == "image/gif") GifMedia(path)
                            else VideoMedia(path, item.media.file.id, item.media.kind == MediaKind.Animation,
                                contentPadding = PaddingValues(0.dp), showControls = controls,
                                sourceWidth = item.media.width, sourceHeight = item.media.height,
                                onTap = { controls = !controls }, onClose = onClose, onNavigate = ::navigate)
                        } else MediaPlaceholder(item, item.media.thumbnail?.let { state.files[it.id] }, state.session)
                    }
                    MediaKind.Document -> Unit
                    MediaKind.Voice, MediaKind.Audio -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        com.vector.messenger.feature.audio.VoiceAttachment(item, viewModel)
                    }
                }
            }
            }
            val visibleChrome = controls || item.media.kind !in listOf(MediaKind.Photo,MediaKind.Video)
            val chrome by animateFloatAsState(if(visibleChrome)1f else 0f,tween(VectorMotionSpec.duration(180,LocalAppearance.current)),label="Viewer controls")
            if (chrome > .001f) {
                MediaViewerHeader(actions?.title?.takeIf { it.isNotBlank() } ?: item.media.name,
                    actions?.detail?.takeIf { it.isNotBlank() } ?: "${items.indexOf(item) + 1} / ${items.size} · ${fileSize(file?.size ?: item.media.file.size)}", chrome, onClose) { menu = true }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().graphicsLayer {alpha=chrome}
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .8f))))
                    .navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    if (file?.active == true) LinearProgressIndicator(progress = { file.progress }, Modifier.fillMaxWidth(), color = DefaultDesign.colors.accent)
                    (error ?: state.error)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        if (canExport || actions?.forward!=null) Box(Modifier.size(64.dp,48.dp)) { ComposerControl(VectorIcons.Share,"Share media",::share,true,customColor=LocalAppearance.current.composer.buttons,inset={0.dp}) }
                        when {
                            item.media.file.id in saving -> CircularProgressIndicator(Modifier.size(24.dp).padding(2.dp))
                            item.media.file.id in saved -> Box(Modifier.size(64.dp,48.dp)) { ComposerControl(VectorIcons.Check,"Saved to Gallery",{},false,customColor=LocalAppearance.current.composer.buttons,inset={0.dp}) }
                            file?.active == true -> Box(Modifier.size(64.dp,48.dp)) { ComposerControl(MaterialSymbols.Close,"Pause download ${(file.progress * 100).toInt()} percent",{viewModel.pause(item.media.file.id)},true,customColor=LocalAppearance.current.composer.buttons,inset={0.dp}) }
                            file?.complete != true -> Box(Modifier.size(64.dp,48.dp)) { ComposerControl(if(failed)VectorIcons.Refresh else VectorIcons.Download,if(failed)"Retry download" else "Download media",{viewModel.download(item)},true,customColor=LocalAppearance.current.composer.buttons,inset={0.dp}) }
                            canExport && gallery -> Box(Modifier.size(64.dp,48.dp)) { ComposerControl(VectorIcons.Download,"Save to Gallery",::save,true,customColor=LocalAppearance.current.composer.buttons,inset={0.dp}) }
                            else -> Box(Modifier.size(64.dp,48.dp)) { ComposerControl(VectorIcons.Check,"Download complete",{},false,customColor=LocalAppearance.current.composer.buttons,inset={0.dp}) }
                        }
                    }
                }
            }
            DefaultActionOverlay(menu,"Media actions",{menu=false}) {
                fun choose(action:()->Unit){menu=false;action()}
                if(canExport || actions?.forward!=null)MenuAction("Share",VectorIcons.Share){choose(::share)}
                actions?.forward?.let {a->MenuAction("Forward",VectorIcons.Forward){choose(a)}}
                if(canExport && file?.complete==true && gallery)MenuAction("Save to Gallery",VectorIcons.Download,enabled=item.media.file.id !in saving && item.media.file.id !in saved){choose(::save)}
                actions?.showInChat?.let {a->MenuAction("Show in Chat",VectorIcons.Chat){choose(a)}}
                actions?.copyLink?.let {a->MenuAction("Copy Link",VectorIcons.Copy){choose(a)}}
                actions?.delete?.let {a->MenuAction("Delete",MaterialSymbols.Close,true){choose(a)}}
                if(file?.active==true)MenuAction("Pause download",MaterialSymbols.Close){choose {viewModel.pause(item.media.file.id)}}
                else if(file?.complete!=true)MenuAction(if(failed)"Retry download" else "Download",VectorIcons.Download){choose {viewModel.download(item)}}
            }
            MediaShareOverlay(sharing,item,viewModel,canExport,file?.complete==true,{viewModel.external(context,item,true)},{sharing=false})
    }
}

@Composable
internal fun MediaViewerWindow(onClose: () -> Unit, policy: SecureFlagPolicy, content: @Composable BoxScope.() -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = policy)) {
        MediaOverlayPalette {
        FloatingBackdropHost {
        Box(Modifier.fillMaxSize().designCanvas(DefaultDesign.colors.mediaCanvas).testTag("media_viewer")) {
            content()
        }
        }
        }
    }
}

@Composable
internal fun BoxScope.MediaViewerHeader(title: String, detail: String, chrome: Float,
    onClose: () -> Unit, more: (() -> Unit)? = null) {
                Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).graphicsLayer {alpha=chrome}
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .8f), Color.Transparent)))
                    .safeDrawingPadding().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    DefaultIconControl(MaterialSymbols.Close, "Close media", onClose, quiet = true)
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(title, color = Color.White, maxLines = 1)
                        Text(detail,
                            color = Color(0xFFD8DDE8), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    if (more != null) Box {
                        DefaultIconControl(MaterialSymbols.MoreVert, "Media options", more, quiet = true)

                    }
                }
}

@Composable
private fun MediaPlaceholder(item: MediaItem, thumbnail: MediaFile?, session: Long) {
    val image by produceState<DecodedMediaImage?>(null, thumbnail?.path, session) {
        value = thumbnail?.path?.let { MediaImages.load(it, 1024, session) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        image?.let { Image(it.image, item.media.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        if (image == null) Text(item.media.kind.name, color = DefaultDesign.colors.secondary)
    }
}

private data class ImageRegion(val image: androidx.compose.ui.graphics.ImageBitmap, val rect: Rect)

@Composable
internal fun ZoomPhoto(item: MediaItem, file: MediaFile?, thumbnail: MediaFile?, session: Long,
    onTap: () -> Unit, onClose: () -> Unit, onNavigate: (Int) -> Unit, showControls: Boolean = true, preview: DecodedMediaImage? = null) {
    val path = file?.takeIf { it.complete }?.path ?: thumbnail?.path
    var broken by remember(path) { mutableStateOf(false) }
    val decoded by produceState<DecodedMediaImage?>(null, path, session) {
        if (path != null) {
            val result = MediaImages.load(path, 2048, session)
            if (result != null) value = result else broken = file?.complete == true
        }
    }
    if (broken) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("Photo unavailable", color = Color.White)
    }
    ZoomableImage(decoded ?: preview, item.media.width, item.media.height, file?.takeIf { it.complete }?.path, item.media.file.id, item.media.name,
        "", onTap, onClose, onNavigate, showControls)
}

/** Shared pointer owner for local selection previews and authenticated Telegram photos. */
@Composable
internal fun ZoomableImage(decoded: DecodedMediaImage?, sourceWidth: Int, sourceHeight: Int,
    originalPath: String?, sourceKey: Any, description: String, placeholder: String,
    onTap: () -> Unit, onClose: () -> Unit, onNavigate: (Int) -> Unit, showControls: Boolean = true) {
    val width=sourceWidth.takeIf {it>0} ?: decoded?.width ?: 1
    val height=sourceHeight.takeIf {it>0} ?: decoded?.height ?: 1
    val transform=rememberMediaViewport(sourceKey,width,height,onTap,onClose,onNavigate)
    val zoom=transform.state.zoom;val pan=transform.state.pan;val viewport=transform.state.viewport
    val fit=if(viewport.width==0 || viewport.height==0)1f else min(viewport.width.toFloat()/width,viewport.height.toFloat()/height)
    // A sampled whole-image preview plus a bounded original-resolution visible tile.
    // Region decode waits for a short quiet interval; dragging never decodes on Main.
    val region by produceState<ImageRegion?>(null, originalPath, zoom, pan, viewport) {
        value = null
        if (originalPath != null && zoom > 1.25f && viewport.width > 0) {
            delay(90)
            val factor = fit * zoom
            val left = (viewport.width - width * factor) / 2 + pan.x
            val top = (viewport.height - height * factor) / 2 + pan.y
            val rect = Rect(floor(-left / factor).toInt().coerceIn(0, width), floor(-top / factor).toInt().coerceIn(0, height),
                ceil((viewport.width - left) / factor).toInt().coerceIn(0, width), ceil((viewport.height - top) / factor).toInt().coerceIn(0, height))
            if (!rect.isEmpty) value = withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                val decoder = runCatching { BitmapRegionDecoder.newInstance(originalPath, false) }.getOrNull()
                try {
                    var sample = 1
                    while (sample * 2 <= 1 / factor || rect.width().toLong() / sample * (rect.height() / sample) > 4_000_000) sample *= 2
                    decoder?.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()?.let { ImageRegion(it, rect) }
                } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                finally { decoder?.recycle() }
            }
        }
    }
    Box(Modifier.fillMaxSize().then(transform.gestures)) {
        val image = decoded
        if (image == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(placeholder, color = DefaultDesign.colors.secondary)
        } else Image(image.image, description, Modifier.fillMaxSize().then(transform.transform), contentScale = ContentScale.Fit)
        region?.let { tile -> Canvas(Modifier.fillMaxSize()) {
            val factor = fit * zoom
            val left = (size.width - width * factor) / 2 + pan.x
            val top = (size.height - height * factor) / 2 + pan.y
            drawImage(tile.image, dstOffset = IntOffset((left + tile.rect.left * factor).roundToInt(), (top + tile.rect.top * factor).roundToInt()),
                dstSize = IntSize((tile.rect.width() * factor).roundToInt().coerceAtLeast(1), (tile.rect.height() * factor).roundToInt().coerceAtLeast(1)))
        } }
        if (showControls && zoom > 1.01f) Text("${String.format(java.util.Locale.ROOT, "%.1f", zoom)}×", Modifier.align(Alignment.CenterEnd).padding(16.dp), color = DefaultDesign.colors.secondary)
    }
}



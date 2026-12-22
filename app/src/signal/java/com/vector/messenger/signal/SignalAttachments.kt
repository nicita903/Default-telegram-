package com.vector.messenger.signal

import android.graphics.Bitmap
import com.vector.messenger.feature.audio.AudioControls
import com.vector.messenger.feature.audio.AudioPhase
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.*
import androidx.lifecycle.compose.*
import com.vector.core.identity.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.media.*
import kotlinx.coroutines.*
import java.io.InputStream
import java.nio.ByteBuffer

private class VideoSource(private val content: SignalContent) : MediaDataSource() {
    private var input: InputStream? = null
    private var offset = 0L
    private val scratch = ByteArray(65536)
    override fun getSize() = content.item.size
    @Synchronized override fun readAt(position: Long, buffer: ByteArray, start: Int, length: Int): Int {
        if (position !in 0 until size) return -1
        if (position < offset || input == null) {
            input?.close()
            input = content.stream()
            offset = 0
        }
        val stream = checkNotNull(input)
        while (offset < position) {
            val n = stream.read(scratch, 0, minOf(position - offset, scratch.size.toLong()).toInt())
            if (n <= 0) return -1
            offset += n
        }
        return stream.read(buffer, start, length).also { if (it > 0) offset += it }
    }
    @Synchronized override fun close() { input?.close(); input = null; scratch.fill(0) }
}

private fun SignalContent.image(limit: Int): Bitmap? {
    if (item.video) {
        val retriever = MediaMetadataRetriever()
        return VideoSource(this).use { source ->
            try {
                retriever.setDataSource(source)
                retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, limit, limit)
            } finally { retriever.release() }
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    stream().use { BitmapFactory.decodeStream(it, null, options) }
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > limit)
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    options.inJustDecodeBounds = false
    return stream().use { BitmapFactory.decodeStream(it, null, options) }
}

@Composable
internal fun SignalAttachments(inbox: SignalInbox, id: CoreMessageId, currentFiles: List<SignalFile>, once: Boolean, timed: Boolean,
    statusOverlay: (@Composable () -> Unit)? = null) {
    val transfers = inbox.transfers
    val revision by transfers.updates.collectAsStateWithLifecycle()
    val progress by transfers.progress.collectAsStateWithLifecycle()
    val failed by transfers.failed.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var viewer by remember(id) { mutableIntStateOf(-1) }
    var held by remember(id) { mutableStateOf<List<SignalFile>>(emptyList()) }
    val files = if (once && viewer >= 0) held else currentFiles
    var error by remember(id) { mutableStateOf<String?>(null) }
    var exporting by remember(id) { mutableStateOf<SignalFile?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = exporting
        exporting = null
        if (uri != null && file != null && !once && !timed) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(transfers.open(id, file.id)).use { content ->
                        content.stream().use { input ->
                            checkNotNull(context.contentResolver.openOutputStream(uri)).use { input.copyTo(it, 65536) }
                        }
                    }
                }
            } catch (_: Exception) { error = "Could not save this file." }
        }
    }
    val available by produceState<Set<String>>(emptySet(), id, revision, files.map { it.id }) {
        value = files.filter { transfers.available(id, it.id) }.mapTo(mutableSetOf()) { it.id }
    }
    currentFiles.forEachIndexed { index, file ->
        key(file.id, index) {
            val percent = progress[file.id]
            val ready = file.id in available
            val visual = file.photo || file.video
            val preview by produceState<Bitmap?>(null, ready, file.id) {
                if (ready && !once && visual) value = withContext(Dispatchers.IO) {
                    runCatching { transfers.open(id, file.id)?.use { it.image(512) } }.getOrNull()
                }
            }
            val audio = file.mime.startsWith("audio/") && !once
            val playable = visual || audio
            val canSave = ready && !once && !timed
            val failure = file.id in failed
            val label = when {
                percent != null -> "Cancel · $percent%"
                !ready && inbox.cached -> "Unavailable offline"
                !ready -> if (failure) "Download failed · Retry" else "Download"
                once && inbox.cached -> "Unavailable offline"
                once -> "Open once"
                playable -> if (file.photo) "View" else "Play"
                canSave -> "Save a copy"
                else -> "Downloaded · Restricted"
            }
            val tap: (() -> Unit)? = when {
                percent != null -> ({ transfers.cancel(file.id) })
                !ready && !inbox.cached -> ({ transfers.download(id, file.id) })
                ready && playable && !(once && inbox.cached) -> ({ if (once) held = files; viewer = index })
                canSave -> ({ exporting = file; save.launch(file.name) })
                else -> null
            }
            val bitmap = preview.takeIf { ready && !once }
            if (bitmap != null) {
                ConversationMediaTile(bitmap.width, bitmap.height, bitmap, file.name, file.video, null,
                    { viewer = index }, statusOverlay)
            } else {
                Column(Modifier.widthIn(min = 175.dp, max = 260.dp).padding(if (visual) 8.dp else 0.dp)) {
                    val format = remember(file.id) { DocumentFormat.of(file.name, file.mime) }
                    DocumentRow(if (once) "View once" else file.name, format.label, file.size, label, percent,
                        true, failure, tap) { DocumentBadge(format) }
                    statusOverlay?.invoke()
                }
            }
        }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (viewer in files.indices) {
        val close = { viewer = -1; held = emptyList<SignalFile>() }
        MediaViewerWindow(close, SecureFlagPolicy.SecureOn) {
            LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { close() }
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                key(viewer) {
                    val file = files[viewer]
                    var content by remember { mutableStateOf<SignalContent?>(null) }
                    var invalid by remember { mutableStateOf(false) }
                    LaunchedEffect(file.id) {
                        try {
                            content = transfers.open(id, file.id, once)
                            invalid = content == null
                            awaitCancellation()
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { invalid = true }
                        finally { content?.close() }
                    }
                    if (invalid) Text("Media unavailable", color = Color.White)
                    else content?.let { source ->
                        val navigate: (Int) -> Unit = { step ->
                            if (!once) {
                                val next = viewer + step
                                if (next in files.indices && files[next].id in available && (files[next].photo || files[next].video)) viewer = next
                            }
                        }
                        when {
                            file.mime.startsWith("audio/") && !once -> SignalAudio(source)
                            file.video -> SignalVideo(source, close, once, navigate)
                            else -> SignalPhoto(source, close, navigate)
                        }
                    } ?: CircularProgressIndicator()
                }
            }
            val active = files[viewer]
            val allowSave = !once && !timed
            var menu by remember(active.id) { mutableStateOf(false) }
            MediaViewerHeader(if (once) "View once" else active.name,
                "${viewer + 1} / ${files.size} · ${fileSize(active.size)}", 1f, close,
                if (allowSave) ({ menu = true }) else null)
            if (allowSave) DefaultActionOverlay(menu, "Media actions", { menu = false }) {
                com.vector.messenger.feature.MenuAction("Save a copy", VectorIcons.Download) {
                    menu = false
                    exporting = active
                    save.launch(active.name)
                }
            }
        }
    }
}

@Composable
internal fun SignalPhoto(content: SignalContent, close: () -> Unit, navigate: (Int) -> Unit) {
    if (content.item.mime == "image/gif" && content.item.size <= 12 * 1024 * 1024) {
        val drawable by produceState<android.graphics.drawable.Drawable?>(null, content) {
            value = withContext(Dispatchers.IO) { runCatching {
                val bytes = content.stream().use { it.readBytes() }
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 1024).coerceAtLeast(1))
                }
            }.getOrNull() }
        }
        drawable?.let { image ->
            val viewport = rememberMediaViewport(content.item.id, image.intrinsicWidth, image.intrinsicHeight, {}, close, navigate)
            AndroidView({ ImageView(it).apply { setImageDrawable(image); (image as? AnimatedImageDrawable)?.start() } },
                Modifier.fillMaxSize().then(viewport.gestures).then(viewport.transform))
            DisposableEffect(image) { onDispose { (image as? AnimatedImageDrawable)?.stop() } }
            return
        }
    }
    val image by produceState<DecodedMediaImage?>(null, content) {
        value = withContext(Dispatchers.IO) { runCatching {
            content.image(3072)?.let { DecodedMediaImage(it, it.width, it.height) }
        }.getOrNull() }
    }
    ZoomableImage(image, 0, 0, null, content.item.id, content.item.name, "Opening verified photo…", {}, close, navigate)
}

@Composable
internal fun SignalVideo(content: SignalContent, close: () -> Unit, once: Boolean, navigate: (Int) -> Unit) {
    var ratio by remember { mutableFloatStateOf(16f / 9) }
    var failure by remember { mutableStateOf(false) }
    val player = remember { MediaPlayer() }
    val input = remember { VideoSource(content) }
    DisposableEffect(player) {
        player.setOnErrorListener { _, _, _ -> failure = true; true }
        player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) ratio = w.toFloat() / h }
        player.setOnCompletionListener { if (once) close() }
        player.setOnPreparedListener { it.start() }
        onDispose { player.release(); input.close() }
    }
    LaunchedEffect(player) {
        try {
            withContext(Dispatchers.IO) { player.setDataSource(input) }
            player.prepareAsync()
        } catch (_: Exception) { failure = true }
    }
    val viewport = rememberMediaViewport(content.item.id, (1000 * ratio).toInt(), 1000, {
        runCatching { if (player.isPlaying) player.pause() else player.start() }
    }, close, navigate)
    if (failure) Text("Video playback unavailable", color = Color.White)
    else AndroidView({ context -> SurfaceView(context).apply {
        setSecure(true)
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) { player.setDisplay(holder) }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) { runCatching { player.setDisplay(null) } }
        })
    } }, Modifier.aspectRatio(ratio).then(viewport.gestures).then(viewport.transform))
}

@Composable
internal fun SignalMediaLibrary(chat: CoreChatId?) {
    val inbox = Session.instance?.inbox?.collectAsStateWithLifecycle()?.value ?: return
    if (chat != null && inbox.account != chat.accountId) return
    var show by remember(chat, inbox) { mutableStateOf(false) }
    TextButton(onClick = { show = true }) { Text(if (chat == null) "Signal downloads" else "Shared media and files") }
    if (show) Dialog(onDismissRequest = { show = false }, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        val revision by inbox.transfers.updates.collectAsStateWithLifecycle()
        val entries by produceState<List<SignalMediaEntry>?>(null, inbox, revision) {
            value = inbox.transfers.library(chat)
        }
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(14.dp)) {
                Text(if (chat == null) "Signal downloads" else "Shared media and files", style = MaterialTheme.typography.titleMedium)
                val items = entries
                if (items == null) CircularProgressIndicator()
                else if (items.isEmpty()) Text("No files yet")
                else LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(items.size) { i ->
                        val entry = items[i]
                        key(entry.message, entry.item.id) {
                            SignalAttachments(inbox, entry.message, listOf(entry.item), false, entry.timed)
                        }
                    }
                }
                TextButton(onClick = { show = false }) { Text("Close") }
            }
        }
    }
}

@Composable
private fun SignalAudio(content: SignalContent) {
    val player = remember(content) { MediaPlayer() }
    var phase by remember { mutableStateOf(AudioPhase.Loading) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        val source = VideoSource(content)
        try {
            player.setOnPreparedListener {
                duration = it.duration.toLong().coerceAtLeast(0L)
                it.start()
                phase = AudioPhase.Playing
            }
            player.setOnCompletionListener { phase = AudioPhase.Complete; position = duration }
            player.setOnErrorListener { _, _, _ -> phase = AudioPhase.Failed; true }
            try {
                withContext(Dispatchers.IO) { player.setDataSource(source) }
                player.prepareAsync()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { phase = AudioPhase.Failed }
            while (isActive) {
                if (phase == AudioPhase.Playing) position = player.currentPosition.toLong()
                delay(250)
            }
        } finally {
            player.release()
            source.close()
        }
    }
    Box(Modifier.padding(24.dp)) {
        AudioControls(phase, phase != AudioPhase.Loading && phase != AudioPhase.Failed, {
            if (phase == AudioPhase.Playing) {
                player.pause()
                phase = AudioPhase.Paused
            } else {
                player.start()
                phase = AudioPhase.Playing
            }
        }, emptyList(), position, duration, if (duration > 0 && phase != AudioPhase.Failed) ({ fraction ->
            position = (duration * fraction).toLong()
            player.seekTo(position.toInt())
        }) else null, error = if (phase == AudioPhase.Failed) "Audio playback unavailable" else null)
    }
}

package com.vector.messenger.feature.media

import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.TextureView
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import com.vector.core.media.*
import com.vector.core.media.MediaItem
import androidx.compose.foundation.clickable
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.LocalFloatingContent
import com.vector.messenger.design.floatingInterfaceOpen
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.LocalExpressions
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

private val videoSlots = Semaphore(3)
private val drawableDecodes = Semaphore(2)
private val drawableAnimations = Semaphore(4)

/** All file paths come from MediaRepository's validated, session-scoped file state. */
@Composable
internal fun ExpressionMedia(item: MediaItem, viewModel: MediaViewModel, modifier: Modifier = Modifier,
    active: Boolean = true, explicit: Boolean = false, delivery: com.vector.core.Delivery? = null) {
    var revealed by remember(item.media.file.id) { mutableStateOf(false) }
    if (item.media.spoiler && !revealed) {
        Box(modifier.clickable(onClickLabel = "Reveal GIF spoiler") { revealed = true }, contentAlignment = Alignment.Center) {
            Text("Spoiler GIF · tap to reveal", color = DefaultDesign.colors.secondary)
        }
        return
    }
    val state by remember(viewModel, item.media.file.id, item.media.thumbnail?.id) { viewModel.observe(item) }
        .collectAsStateWithLifecycle(initialValue = MediaPresentation())
    var visible by remember(item.media.file.id) { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val animate = active && visible && windowFocused && lifecycle.isAtLeast(Lifecycle.State.RESUMED) &&
        !LocalAppearance.current.reducedMotion && LocalAppearance.current.intensity > 0 &&
        (!floatingInterfaceOpen() || LocalFloatingContent.current)
    val media = item.media
    val connection by (LocalExpressions.current?.connection ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(com.vector.core.profile.ProfileConnection.Ready)
    }).collectAsStateWithLifecycle()
    var rendered by remember(state.session, media.file.id) { mutableStateOf(false) }
    var failed by remember(state.session, media.file.id) { mutableStateOf(false) }
    var edge by remember(media.file.id) { mutableIntStateOf(128) }
    val tint = if (media.needsRepainting) DefaultDesign.colors.text else null
    LaunchedEffect(state.session, media.file.id, visible, active, state.file == null, connection == com.vector.core.profile.ProfileConnection.Ready) {
        if (visible && (active || explicit)) {
            media.thumbnail?.let { viewModel.preview(item.copy(media = media.copy(file = it, thumbnail = null))) }
            if (explicit || media.file.complete) viewModel.preview(item) else viewModel.automatic(item)
        }
    }
    val file = state.file?.takeIf { it.complete && it.path != null }
    val thumbPath = state.thumbnail?.takeIf { it.complete }?.path
    val thumbnail by produceState<DecodedMediaImage?>(null, thumbPath, state.session) {
        value = thumbPath?.let { MediaImages.load(it, 256, state.session) }
    }
    Box(modifier.testTag("telegram_media_${media.file.id}").onGloballyPositioned { coordinates ->
        val bounds = coordinates.boundsInWindow()
        visible = bounds.width > 1 && bounds.height > 1
        edge = maxOf(coordinates.size.width, coordinates.size.height).coerceIn(32, 512)
    }.semantics { contentDescription = media.fallbackEmoji.ifBlank { media.name } }, contentAlignment = Alignment.Center) {
        if (!rendered) thumbnail?.let { Image(it.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        val path = file?.path
        if (path != null) key(state.session, media.file.id, path) {
            when (media.mime) {
                "application/x-tgsticker", "video/webm" -> if (media.kind != MediaKind.Animation) NativeStickerContent(path, "${state.session}:${media.file.id}",
                    media.mime == "application/x-tgsticker", visible && (active || explicit), animate, edge, tint,
                    onReady = { rendered = true; failed = false }, onFailure = { failed = true })
                    else if (animate) LoopingVideo(path, if (media.width > 0 && media.height > 0) media.width.toFloat() / media.height else 1f)
                "image/webp" -> {
                    val image by produceState<DecodedMediaImage?>(null, path, state.session, edge) { value = MediaImages.load(path, edge, state.session) }
                    LaunchedEffect(image) { if (image != null) rendered = true }
                    image?.let { Image(it.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                        colorFilter = tint?.let { color -> androidx.compose.ui.graphics.ColorFilter.tint(color) }) }
                }
                "video/mp4" -> {
                    val context = LocalContext.current
                    val poster by produceState<DecodedMediaImage?>(null, path, state.session, visible) {
                        if (visible) value = MediaImages.loadVideoUri(context, android.net.Uri.fromFile(File(path)).toString(), state.session, edge)
                    }
                    poster?.let { Image(it.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    if (animate) LoopingVideo(path, if (media.width > 0 && media.height > 0) media.width.toFloat() / media.height else 1f)
                }
                else -> DrawableContent(path, animate) { rendered = true }
            }
        } else if (thumbnail == null) {
            if (media.customEmojiId != 0L) Text(media.fallbackEmoji, color = DefaultDesign.colors.secondary)
            else androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), color = DefaultDesign.colors.secondary, strokeWidth = androidx.compose.ui.unit.Dp(1.5f))
        }
        if (failed && !rendered) Text("Preview unavailable", color = DefaultDesign.colors.secondary, style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
        if (delivery == com.vector.core.Delivery.Sending) {
            val transfer = state.file ?: media.file
            val progress = if (transfer.size > 0) (transfer.uploaded.toDouble() / transfer.size).coerceIn(0.0, 1.0).toFloat() else 0f
            androidx.compose.material3.LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter), color = DefaultDesign.colors.accent)
        }
    }
}

@Composable
private fun DrawableContent(path: String, animate: Boolean, onReady: () -> Unit) {
    val drawable by produceState<Drawable?>(null, path) {
        value = withContext(Dispatchers.IO) {
            drawableDecodes.withPermit {
            try { ImageDecoder.decodeDrawable(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
                val scale = minOf(1f, 512f / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            } } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            }
        }
    }
    LaunchedEffect(drawable) { if (drawable != null) onReady() }
    val lightweight = com.vector.messenger.design.useLightweightEffects()
    LaunchedEffect(drawable, animate, lightweight) {
        val animation = drawable as? Animatable ?: return@LaunchedEffect
        if (!animate) return@LaunchedEffect
        drawableAnimations.withPermit {
            withAnimationBudget(lightweight) {
                animation.start()
                try { awaitCancellation() } finally { animation.stop() }
            }
        }
    }
    AndroidView(factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
        update = { if (it.drawable !== drawable) it.setImageDrawable(drawable) }, modifier = Modifier.fillMaxSize(),
        onRelease = { (drawable as? Animatable)?.stop(); it.setImageDrawable(null) })
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun LoopingVideo(path: String, ratio: Float) {
    val context = LocalContext.current
    var player by remember(path) { mutableStateOf<ExoPlayer?>(null) }
    val lightweight = com.vector.messenger.design.useLightweightEffects()
    LaunchedEffect(path, lightweight) {
        videoSlots.withPermit {
            withAnimationBudget(lightweight) {
            val current = ExoPlayer.Builder(context).build()
            try {
                current.volume = 0f; current.repeatMode = Player.REPEAT_MODE_ONE
                current.setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(File(path))))
                current.prepare(); current.playWhenReady = true; player = current
                awaitCancellation()
            } finally { player = null; current.release() }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val videoWidth = minOf(maxWidth, maxHeight * ratio)
        AndroidView(factory = { TextureView(it).apply { isOpaque = false } },
            update = { player?.setVideoTextureView(it) }, modifier = Modifier.size(videoWidth, videoWidth / ratio),
            onRelease = { player?.clearVideoTextureView(it) })
    }
}

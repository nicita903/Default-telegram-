package com.vector.messenger.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.profile.ProfilePhoto
import com.vector.messenger.feature.avatar.*
import com.vector.messenger.feature.media.MediaImages
import com.vector.messenger.feature.media.DecodedMediaImage
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.telegram.AvatarOwner
import com.vector.messenger.telegram.AvatarDiagnostics
import com.vector.messenger.telegram.AvatarStage
import kotlinx.coroutines.flow.flowOf

internal val LocalPinTint = compositionLocalOf<MutableState<Color?>?> { null }

// Reuse the decoded avatar. No extra image request or blur layer per card.
@Composable
internal fun PinTint(image: ImageBitmap?) {
    val target = LocalPinTint.current ?: return
    LaunchedEffect(target, image) {
        target.value = if (image == null) null else withContext(Dispatchers.Default) {
            try {
                val pixels = image.toPixelMap()
                var r = 0f
                var g = 0f
                var b = 0f
                var weight = 0f
                for (i in 1..7) for (j in 1..7) {
                    val c = pixels[image.width * i / 8, image.height * j / 8]
                    val w = c.alpha * (.1f + maxOf(c.red, c.green, c.blue) - minOf(c.red, c.green, c.blue))
                    r += c.red * w
                    g += c.green * w
                    b += c.blue * w
                    weight += w
                }
                if (weight > 0f) Color(r / weight, g / weight, b / weight) else null
            } catch (_: IllegalStateException) { null }
            catch (_: IllegalArgumentException) { null }
        }
    }
}

internal val LocalDirectoryEdge = compositionLocalOf { 0 }

/** One session-aware, sampled image cache for every avatar and media thumbnail. */
@Composable
fun TelegramAvatar(name: String, photo: ProfilePhoto?, size: Dp, id: Long = 0, user: Boolean = false,
    allowGallery: Boolean = true, onClick: (() -> Unit)? = null) {
    val edge = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx().coerceIn(32, 256) }
    val avatars = LocalAvatarViewModel.current
    val owner = remember(id, user) { AvatarOwner(id, user) }
    key(owner, avatars, avatars?.state?.value?.session) {
    val source = remember(avatars, owner, name, photo) {
        if (avatars != null && id != 0L) avatars.observe(owner, name, photo) else flowOf(AvatarDisplay(0, name, photo))
    }
    val display by source.collectAsStateWithLifecycle(initialValue = AvatarDisplay(avatars?.state?.value?.session ?: 0, name, null))
    LaunchedEffect(avatars, owner, display.session, photo) { if (id != 0L) avatars?.ensure(owner, name, photo) }
    key(display.session, owner, display.photo?.fileId, display.photo?.localPath) {
        val path = display.photo?.localPath
        val bitmap by produceState<DecodedMediaImage?>(null, path, edge) {
            value = path?.let { MediaImages.load(it, edge, display.session) }
            if (path != null && value == null) display.photo?.let {
                AvatarDiagnostics.record(AvatarStage.DecodeFailed); avatars?.missingFile(it.fileId)
            }
            else if (value != null) display.photo?.let {
                AvatarDiagnostics.record(AvatarStage.DecodeReady); avatars?.decoded(it.fileId)
            }
        }
        val anchor = LocalAvatarAnchor.current
        if (anchor != null) SideEffect {
            anchor.image = bitmap?.bitmap?.asImageBitmap()
            anchor.name = display.name
            anchor.owner = if (id != 0L) id else name.hashCode().toLong()
        }
        val interactive = onClick != null || (allowGallery && avatars != null && id != 0L && avatars.state.value.authenticated)
        if (LocalPinTint.current != null) PinTint(remember(bitmap) { bitmap?.bitmap?.asImageBitmap() })
        Box(Modifier.size(size).clip(DefaultDesign.avatarShape)
            .then(if (interactive) Modifier.excludeModuleGestures().clickable(onClickLabel = if (onClick != null) "Open profile" else "View ${display.name} profile photo") {
                if (onClick != null) onClick() else avatars?.open(owner, display.name, display.photo)
            } else Modifier), contentAlignment = androidx.compose.ui.Alignment.Center) {
            if (bitmap == null) ChatAvatar(display.name, size, if (id != 0L) id else name.hashCode().toLong())
            else Image(bitmap!!.bitmap.asImageBitmap(), "${display.name} profile picture", Modifier.size(size), contentScale = ContentScale.Crop)
        }
    }
    }
}

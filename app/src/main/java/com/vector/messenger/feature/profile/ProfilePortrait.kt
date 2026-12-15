package com.vector.messenger.feature.profile

import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.profile.ProfilePhoto
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.avatar.*
import com.vector.messenger.feature.media.DecodedMediaImage
import com.vector.messenger.feature.media.MediaImages
import com.vector.messenger.telegram.AvatarOwner
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

internal data class Portrait(val name: String, val owner: AvatarOwner, val photo: ProfilePhoto?)

// Only the portrait layer moves. Keep the pager, its lists and the name outside the blur.
@Composable
internal fun ProfilePortraitLayout(
    portrait: Portrait, modifier: Modifier = Modifier,
    back: (() -> Unit)? = null, menu: (() -> Unit)? = null,
    header: @Composable (Dp) -> Unit, categories: @Composable () -> Unit = {},
    pages: @Composable () -> Unit,
) {
    val canvas = profileCanvas()
    val scroll = rememberSaveable(saver = Saver<ContactHeaderScroll, Float>(
        save = { it.hidden }, restore = { ContactHeaderScroll(it) }
    )) { ContactHeaderScroll() }
    val motion = VectorMotionSpec.strength(LocalAppearance.current) > 0f
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().background(canvas)) {
        val bar = 64.dp
        val expanded = if (portrait.photo == null) 210.dp else (maxHeight * .88f - bar).coerceAtLeast(190.dp)
        val range = with(LocalDensity.current) { expanded.toPx() }
        val progress = remember(scroll, range) { { (scroll.hidden / range).coerceIn(0f, 1f) } }
        if (portrait.photo != null) {
            val effects = remember { arrayOfNulls<BlurEffect>(17) }
            Box(Modifier.fillMaxSize().testTag("profile_portrait").background(Color(0xFF182639))) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val p = progress()
                    transformOrigin = TransformOrigin(.5f, 0f)
                    scaleX = if (motion) 1.14f - .14f * p else 1f
                    scaleY = scaleX
                    val step = if (motion) (p * effects.lastIndex).roundToInt() else 0
                    renderEffect = if (Build.VERSION.SDK_INT >= 31 && step > 0) {
                        effects[step] ?: BlurEffect(step * 2f, step * 2f, TileMode.Clamp).also { effects[step] = it }
                    } else null
                    alpha = 1f - .45f * p
                }) { PortraitImage(portrait) }
            }
            Spacer(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                Color.Black.copy(alpha = .38f), Color.Transparent, Color.Transparent,
                Color.Black.copy(alpha = .62f), Color.Black.copy(alpha = .9f)))))
        }
        ContactProfileLayout(Modifier.padding(top = bar), scroll,
            header = { header(expanded) }, categories = categories, pages = pages)
        val compact by remember(progress) { derivedStateOf { progress() > .68f } }
        Row(Modifier.fillMaxWidth().height(bar).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (back != null) DefaultIconControl(MaterialSymbols.ArrowBack, "Back to conversation", back)
            if (compact) {
                Row(Modifier.weight(1f).padding(horizontal = 10.dp).testTag("profile_compact")
                    .graphicsLayer {
                        alpha = ((progress() - .68f) / .32f).coerceIn(0f, 1f)
                        if (motion) translationY = (1f - alpha) * 10.dp.toPx()
                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TelegramAvatar(portrait.name, portrait.photo, 40.dp, portrait.owner.id, portrait.owner.user)
                    Text(portrait.name, color = if (portrait.photo == null) DefaultDesign.colors.text else Color.White,
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else Spacer(Modifier.weight(1f))
            if (menu != null) DefaultIconControl(MaterialSymbols.MoreVert, "Contact actions", menu)
        }
    }
}

@Composable
private fun PortraitImage(portrait: Portrait) {
    val vm = LocalAvatarViewModel.current ?: return
    val owner = portrait.owner
    // Resolve the current account's large photo, retaining its thumbnail during download.
    val source = remember(vm, portrait) {
        vm.state.map { state ->
            val identity = state.identities[owner]
            val small = if (identity != null) identity.small else portrait.photo
            val large = identity?.big
            val path = if (!state.authenticated) null else listOfNotNull(large, small)
                .firstNotNullOfOrNull { (state.files[it.fileId] ?: it).localPath }
            Triple(state.session, if (state.authenticated) large?.fileId else null, path)
        }.distinctUntilChanged()
    }
    val current by source.collectAsStateWithLifecycle(Triple<Long, Int?, String?>(0L, null, null))
    val (session, big, path) = current
    LaunchedEffect(vm, session, portrait) { vm.ensure(owner, portrait.name, portrait.photo) }
    LaunchedEffect(vm, session, big) { if (big != null) vm.download(big) }
    key(session, owner, portrait.photo?.fileId) {
        val image by produceState<DecodedMediaImage?>(null, path) {
            value = path?.let { MediaImages.load(it, 1280, session) }
        }
        val loaded = image
        if (loaded != null) {
            Image(loaded.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ChatAvatar(portrait.name, 112.dp, owner.id)
            }
        }
    }
}

@Composable
internal fun ProfileHero(portrait: Portrait, height: Dp, subtitle: @Composable () -> Unit,
    actions: @Composable () -> Unit, details: @Composable ColumnScope.() -> Unit) {
    val vm = LocalAvatarViewModel.current
    val photo = portrait.photo
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(min = height)
            .then(if (photo != null && vm != null) Modifier.clickable(onClickLabel = "View profile photo") {
                vm.open(portrait.owner, portrait.name, photo)
            } else Modifier).padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)) {
            if (photo == null) TelegramAvatar(portrait.name, null, 76.dp, portrait.owner.id, portrait.owner.user)
            Text(portrait.name, color = if (photo != null) Color.White else DefaultDesign.colors.text,
                style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            subtitle()
            actions()
        }
        Column(Modifier.fillMaxWidth().background(profileCanvas(), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Spacer(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp)
                .background(DefaultDesign.colors.secondary.copy(alpha = .45f), RoundedCornerShape(2.dp)))
            details()
        }
    }
}

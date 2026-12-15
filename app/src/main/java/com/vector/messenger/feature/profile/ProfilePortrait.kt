package com.vector.messenger.feature.profile

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal data class Portrait(val name: String, val owner: AvatarOwner, val photo: ProfilePhoto?)

internal fun profileBannerHeight(screenHeightDp: Float): Float = (screenHeightDp * .25f).coerceIn(112f, 240f)

// Keep the pager, its lists and the name outside the portrait blur.
@Composable
internal fun ProfilePortraitLayout(
    portrait: Portrait, modifier: Modifier = Modifier,
    back: (() -> Unit)? = null, menu: (() -> Unit)? = null,
    compactSubtitle: @Composable () -> Unit = {},
    hasPages: Boolean = true, header: @Composable (Dp, () -> Float) -> Unit, categories: @Composable () -> Unit = {},
    pages: @Composable () -> Unit,
) {
    val canvas = profileCanvas()
    val scroll = rememberSaveable(saver = Saver<ContactHeaderScroll, Float>(
        save = { it.hidden }, restore = { ContactHeaderScroll(it) }
    )) { ContactHeaderScroll() }
    val motion = VectorMotionSpec.strength(LocalAppearance.current) > 0f
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().background(canvas)) {
        val bar = 64.dp
        // Only the visible banner and the sheet's curved corners need a bitmap.
        val banner = profileBannerHeight(maxHeight.value).dp
        val expanded = if (portrait.photo == null) 0.dp else banner - bar
        val density = LocalDensity.current
        val extra = if (portrait.photo == null) 0f else with(density) {
            (minOf(maxWidth, maxHeight - 108.dp) - banner).toPx().coerceAtLeast(0f)
        }
        SideEffect { scroll.allowExpansion(extra) }
        val pull by remember(scroll) { derivedStateOf { (-scroll.hidden).coerceAtLeast(0f) } }
        var touching by remember { mutableStateOf(false) }
        val settle = VectorMotionSpec.duration(240, LocalAppearance.current)
        LaunchedEffect(scroll, extra, settle) {
            snapshotFlow { touching }.collectLatest { down ->
                if (down) return@collectLatest
                var distance: Float
                do {
                    distance = pull
                    delay(85)
                } while (distance != pull)
                if (distance <= 0f || distance >= extra) return@collectLatest
                // Wait for finger release and fling completion before settling.
                if (touching || distance != pull) return@collectLatest
                val target = if (distance > extra * .38f) extra else 0f
                animate(distance, target, animationSpec = tween(settle)) { frame, _ ->
                    scroll.consume(frame + scroll.hidden)
                }
            }
        }
        val range = with(LocalDensity.current) { expanded.toPx().coerceAtLeast(1f) }
        val progress = remember(scroll, range) { { (scroll.hidden / range).coerceIn(0f, 1f) } }
        val titleStart = with(LocalDensity.current) { (expanded + 20.dp).toPx() }
        val titleTravel = with(LocalDensity.current) { 40.dp.toPx() }
        val titleProgress = remember(scroll, titleStart, titleTravel) {
            { ((scroll.hidden - titleStart) / titleTravel).coerceIn(0f, 1f) }
        }
        val rounding = remember(scroll, range, extra) {
            {
                val hidden = scroll.hidden
                when {
                    hidden < 0f && extra > 0f -> 1f + hidden / extra
                    else -> 1f - (hidden / (range * .2f)).coerceIn(0f, 1f)
                }.coerceIn(0f, 1f)
            }
        }
        if (portrait.photo != null) {
            val effects = remember { arrayOfNulls<BlurEffect>(17) }
            val fraction = if (extra == 0f) 0f else (pull / extra).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(banner + 28.dp * (1f - fraction) + with(density) { pull.toDp() }).clipToBounds().testTag("profile_portrait")) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val p = progress()
                    transformOrigin = TransformOrigin(.5f, 0f)
                    scaleX = if (motion) 1f + .04f * (1f - p) * (1f - fraction) else 1f
                    scaleY = scaleX
                    val step = if (motion) (p * effects.lastIndex).roundToInt() else 0
                    renderEffect = if (Build.VERSION.SDK_INT >= 31 && step > 0) {
                        effects[step] ?: BlurEffect(step * 2f, step * 2f, TileMode.Clamp).also { effects[step] = it }
                    } else null
                    alpha = 1f - .58f * p
                }) { PortraitImage(portrait, fraction) }
            }
            Spacer(Modifier.fillMaxWidth().height(bar).background(Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = .32f), Color.Transparent))))
        }
        ContactProfileLayout(Modifier.padding(top = bar).pointerInput(scroll) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touching = true
                try {
                    do { val event = awaitPointerEvent(PointerEventPass.Final) } while (event.changes.any { it.pressed })
                } finally { touching = false }
            }
        }, scroll,
            hasPages = hasPages, header = { header(expanded, rounding) }, categories = categories, pages = pages)
        val compact by remember(titleProgress) { derivedStateOf { titleProgress() > 0f } }
        Row(Modifier.fillMaxWidth().height(bar).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (back != null) DefaultIconControl(MaterialSymbols.ArrowBack, "Back to conversation", back)
            if (compact) {
                Row(Modifier.weight(1f).padding(horizontal = 10.dp).testTag("profile_compact")
                    .graphicsLayer {
                        alpha = titleProgress()
                        if (motion) translationY = (1f - alpha) * 10.dp.toPx()
                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TelegramAvatar(portrait.name, portrait.photo, 40.dp, portrait.owner.id, portrait.owner.user)
                    Column {
                        Text(portrait.name, color = if (portrait.photo == null) DefaultDesign.colors.text else Color.White,
                            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        compactSubtitle()
                    }
                }
            } else Spacer(Modifier.weight(1f))
            if (menu != null) DefaultIconControl(MaterialSymbols.MoreVert, "Contact actions", menu)
        }
    }
}

@Composable
private fun PortraitImage(portrait: Portrait, fraction: Float) {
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
            Image(loaded.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(),
                alignment = BiasAlignment(0f, -.34f * (1f - fraction)),
                contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ChatAvatar(portrait.name, 112.dp, owner.id)
            }
        }
    }
}

@Composable
internal fun ProfileHero(portrait: Portrait, height: Dp, rounding: () -> Float, subtitle: @Composable () -> Unit,
    actions: @Composable () -> Unit, details: @Composable ColumnScope.() -> Unit) {
    val vm = LocalAvatarViewModel.current
    val photo = portrait.photo
    Column(Modifier.fillMaxWidth()) {
        if (photo != null) {
            Spacer(Modifier.fillMaxWidth().height(height)
                .then(if (vm != null) Modifier.clickable(onClickLabel = "View profile photo") {
                    vm.open(portrait.owner, portrait.name, photo)
                } else Modifier))
        }
        val colors = DefaultDesign.colors
        Column(Modifier.fillMaxWidth().testTag("profile_card")
            .graphicsLayer {
                val radius = 28.dp * rounding()
                shape = RoundedCornerShape(topStart = radius, topEnd = radius)
                clip = true
            }.background(profileCanvas())
            .padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (photo != null) Spacer(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp)
                .background(colors.secondary.copy(alpha = .5f), RoundedCornerShape(2.dp)))
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (photo == null) TelegramAvatar(portrait.name, null, 60.dp, portrait.owner.id, portrait.owner.user)
                Column {
                    Text(portrait.name, modifier = LocalProfileNameModifier.current, color = colors.text, style = MaterialTheme.typography.headlineSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    subtitle()
                }
            }
            actions()
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(colors.line), verticalArrangement = Arrangement.spacedBy(1.dp), content = details)
        }
    }
}

@Composable
internal fun ProfileTile(icon: ImageVector, label: String, click: () -> Unit, modifier: Modifier,
    enabled: Boolean = true, primary: Boolean = false, description: String = label) {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.96f, settings) else 1f,
        VectorMotionSpec.press(pressed, settings), label = "Profile tile press")
    val foreground = if (primary) colors.onAccent else colors.text
    Column(modifier.heightIn(min = 70.dp).graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        alpha = if (enabled) 1f else .5f
    }.clip(RoundedCornerShape(18.dp)).background(if (primary) colors.accent else colors.raised)
        .semantics { contentDescription = description }
        .clickable(interactionSource = interaction, indication = LocalIndication.current, enabled = enabled,
            role = Role.Button, onClick = click).padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        DesignIcon(icon, null, Modifier.size(23.dp), tint = if (primary) foreground else colors.accent)
        Text(label, color = foreground, style = MaterialTheme.typography.labelMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

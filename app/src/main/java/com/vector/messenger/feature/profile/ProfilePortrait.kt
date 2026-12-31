package com.vector.messenger.feature.profile

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.graphics.drawscope.withTransform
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.semantics.selected
import kotlinx.coroutines.launch
import androidx.compose.foundation.pager.rememberPagerState
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.telegram.AvatarPicture
import kotlinx.coroutines.CancellationException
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.vector.messenger.feature.composerControlSurface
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

internal val LocalConversationCard = compositionLocalOf { false }
private val LocalPhotoReveal = compositionLocalOf { 0f }

internal data class Portrait(val name: String, val owner: AvatarOwner?, val photo: ProfilePhoto?,
                             val image: androidx.compose.ui.graphics.ImageBitmap? = null) {
    val hasPhoto get() = photo != null || image != null
}

internal fun profileBannerHeight(screenHeightDp: Float): Float = (screenHeightDp * .25f).coerceIn(112f, 240f)

private data class SelectedPortrait(val picture: AvatarPicture, val session: Long, val index: Int)

private fun ContactHeaderScroll.fullyOpen() = expansion > 0f && hidden <= -expansion + .5f

private fun shouldDismissContact(vertical: Boolean, dy: Float, sideways: Float, threshold: Float) =
    vertical && dy >= threshold && dy > sideways * 1.5f

// Observe the whole surface so a second pull works on the photo or on the card.
private fun Modifier.contactPullToClose(scroll: ContactHeaderScroll, dismiss: () -> Unit) =
    pointerInput(scroll) {
        val threshold = 72.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!scroll.fullyOpen()) return@awaitEachGesture
            var vertical = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull() ?: break
                if (change.id != down.id) break
                val delta = change.position - down.position
                val sideways = kotlin.math.abs(delta.x)
                if (!vertical && delta.getDistance() > viewConfiguration.touchSlop) {
                    if (delta.y <= sideways) break
                    vertical = true
                }
                if (!change.pressed) {
                    if (shouldDismissContact(vertical, delta.y, sideways, threshold) && scroll.fullyOpen()) {
                        dismiss()
                    }
                    break
                }
            }
        }
    }

// Keep the pager, its lists and the name outside the portrait blur.
@Composable
private fun PortraitEdgeAction(icon: ImageVector, label: String, action: () -> Unit,
    fromConversation: Boolean, photo: Boolean, entrance: ProfileEntrance?) {
    if (!fromConversation || !photo) {
        DefaultIconControl(icon, label, action, quiet = fromConversation)
        return
    }
    DefaultIconControl(icon, label, action, quiet = true, iconContent = { tint ->
        val reveal = flightPhase(entrance?.progress?.invoke() ?: 1f, .25f, .8f)
        DesignIcon(icon, null, Modifier.fillMaxSize(), tint = lerp(tint, Color.White, reveal))
    })
}

// Fade the effect itself during expansion. Keep the sharp portrait and text in separate layers.
internal fun profileBandOpacity(expansion: Float, collapse: Float): Float =
    (1f - flightPhase(expansion, 0f, .94f)) * (1f - flightPhase(collapse, 0f, .58f))

@Composable
private fun Modifier.portraitBand(expansion: Float, collapse: () -> Float): Modifier {
    if (!backdropBlurAvailable() || expansion >= .94f) return this
    val photo = rememberGraphicsLayer()
    val sample = rememberGraphicsLayer()
    val band = rememberGraphicsLayer()
    val radius = with(LocalDensity.current) { glassBlurRadius().toPx() }
    val amount by rememberUpdatedState(expansion)
    return drawWithCache {
        val w = size.width.roundToInt()
        val h = size.height.roundToInt()
        val strip = minOf(178.dp.roundToPx(), (h * .54f).roundToInt())
        val margin = minOf(h - strip, (radius * 2f).roundToInt())
        val top = (h - strip).toFloat()
        val fade = Brush.verticalGradient(0f to Color.Transparent, .57f to Color.White,
            1f to Color.White, endY = strip.toFloat().coerceAtLeast(1f))
        sample.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        band.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
        onDrawWithContent {
            val strength = profileBandOpacity(amount, collapse())
            if (strength <= 0f || strip <= 0 || w <= 0 || !drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                drawContent()
            } else {
                photo.record { this@onDrawWithContent.drawContent() }
                drawLayer(photo)
                sample.record(size = IntSize(w, strip + margin)) {
                    translate(top = margin - top) { drawLayer(photo) }
                }
                band.record(size = IntSize(w, strip)) {
                    translate(top = -margin.toFloat()) { drawLayer(sample) }
                    drawRect(fade, blendMode = BlendMode.DstIn)
                }
                band.alpha = strength
                translate(top = top) { drawLayer(band) }
            }
        }
    }
}

@Composable
internal fun ProfilePortraitLayout(
    portrait: Portrait, modifier: Modifier = Modifier,
    back: (() -> Unit)? = null, menu: (() -> Unit)? = null, backLabel: String = "Back to conversation",
    onPullDismiss: (() -> Unit)? = null, fromConversation: Boolean = false,
    compactSubtitle: @Composable () -> Unit = {},
    hasPages: Boolean = true, header: @Composable (Dp, () -> Float) -> Unit, categories: @Composable () -> Unit = {},
    pages: @Composable () -> Unit,
) {
    val canvas = profileCanvas()
    val entrance = LocalProfileEntrance.current
    val scroll = rememberSaveable(saver = Saver<ContactHeaderScroll, Float>(
        save = { it.hidden }, restore = { ContactHeaderScroll(it) }
    )) { ContactHeaderScroll() }
    val motion = VectorMotionSpec.strength(LocalAppearance.current) > 0f
    val dismiss by rememberUpdatedState(onPullDismiss)
    val pullGesture = if (onPullDismiss == null) Modifier else Modifier.contactPullToClose(scroll) { dismiss?.invoke() }
    val selection = remember(portrait.owner, portrait.photo?.fileId) { mutableStateOf<SelectedPortrait?>(null) }
    BoxWithConstraints(modifier.then(pullGesture).fillMaxSize().clipToBounds().then(if (entrance == null) Modifier.background(canvas) else Modifier)) {
        val bar = if (fromConversation) ConversationBarHeight else 64.dp
        // Only the visible banner and the sheet's curved corners need a bitmap.
        val banner = if (fromConversation) {
            minOf(maxWidth * .74f, maxHeight * .36f, 320.dp).coerceAtLeast(144.dp)
        } else profileBannerHeight(maxHeight.value).dp
        val identityHeight = if (fromConversation && portrait.hasPhoto) 76.dp else 0.dp
        val expanded = if (!portrait.hasPhoto) 0.dp else banner - bar
        val density = LocalDensity.current
        val extra = if (!portrait.hasPhoto) 0f else with(density) {
            (minOf(maxWidth, maxHeight - 108.dp) - banner).toPx().coerceAtLeast(0f)
        }
        SideEffect { scroll.allowExpansion(extra) }
        val onExpansion by rememberUpdatedState(LocalProfilePhotoExpanded.current)
        LaunchedEffect(scroll) {
            snapshotFlow { scroll.fullyOpen() }.collect { onExpansion(it) }
        }
        DisposableEffect(scroll) { onDispose { onExpansion(false) } }
        val pull by remember(scroll) { derivedStateOf { (-scroll.hidden).coerceAtLeast(0f) } }
        var touching by remember { mutableStateOf(false) }
        val settle = VectorMotionSpec.duration(205, LocalAppearance.current)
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
        val titleStart = with(LocalDensity.current) { (expanded - identityHeight + 20.dp).toPx() }
        val titleTravel = with(LocalDensity.current) { 40.dp.toPx() }
        val titleProgress = remember(scroll, titleStart, titleTravel) {
            { ((scroll.hidden - titleStart) / titleTravel).coerceIn(0f, 1f) }
        }
        val tick = rememberLightTick()
        LaunchedEffect(scroll, extra, titleStart, titleTravel) {
            // Trigger once on arrival and re-arm only after leaving the stop.
            var full = scroll.fullyOpen()
            var compact = titleProgress() >= 1f
            var pulled = pull > 0f
            snapshotFlow { scroll.hidden }.collect { hidden ->
                val nowFull = scroll.fullyOpen()
                val nowCompact = titleProgress() >= 1f
                if ((!full && nowFull) || (!compact && nowCompact) || (pulled && hidden >= 0f)) tick()
                if (nowFull || pull < extra * .90f) full = nowFull
                if (nowCompact || titleProgress() < .7f) compact = nowCompact
                if (hidden >= 0f) pulled = false else if (pull > extra * .35f) pulled = true
            }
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
        if (portrait.hasPhoto) {
            val effects = remember { arrayOfNulls<BlurEffect>(17) }
            val fraction = if (extra == 0f) 0f else (pull / extra).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(banner + (if (fromConversation) 88.dp else 28.dp) * (1f - fraction) + with(density) { pull.toDp() }).clipToBounds().testTag("profile_portrait").then(entrance?.portrait() ?: Modifier)) {
                val band = if (fromConversation) Modifier.portraitBand(fraction, progress) else Modifier
                Box(Modifier.fillMaxSize().then(band).graphicsLayer {
                    val p = progress()
                    transformOrigin = TransformOrigin(.5f, 0f)
                    scaleX = if (motion && !fromConversation) 1f + .04f * (1f - p) * (1f - fraction) else 1f
                    scaleY = scaleX
                    val step = if (motion) (p * effects.lastIndex).roundToInt() else 0
                    renderEffect = if (Build.VERSION.SDK_INT >= 31 && step > 0) {
                        effects[step] ?: BlurEffect(step * 2f, step * 2f, TileMode.Clamp).also { effects[step] = it }
                    } else null
                    alpha = 1f - .58f * p
                }, contentAlignment = Alignment.Center) {
                    val chosen = selection.value
                    val vm = LocalAvatarViewModel.current
                    if (chosen == null || vm == null) PortraitImage(portrait, fraction)
                    else key(chosen.session, chosen.picture.big.fileId) {
                        HistoryImage(vm, chosen.picture, chosen.session, chosen.index, banner = true)
                    }
                }
                if (fromConversation) {
                    val shade = remember(canvas) { Brush.verticalGradient(
                        0f to Color.Transparent, .38f to Color.Transparent,
                        .61f to Color.Black.copy(alpha = .48f), .75f to Color.Black.copy(alpha = .57f),
                        .87f to canvas.copy(alpha = .48f), 1f to canvas
                    ) }
                    Spacer(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - fraction }.background(shade))
                }
            }
        }
        val trackTouch = Modifier.pointerInput(scroll) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touching = true
                try {
                    do { val event = awaitPointerEvent(PointerEventPass.Final) } while (event.changes.any { it.pressed })
                } finally { touching = false }
            }
        }
        ContactProfileLayout(Modifier.padding(top = bar).then(entrance?.sheet(expanded) ?: Modifier).then(trackTouch), scroll,
            hasPages = hasPages, header = {
                val reveal = if (extra > 0f) (pull / extra).coerceIn(0f, 1f) else 0f
                CompositionLocalProvider(LocalConversationCard provides fromConversation, LocalPhotoReveal provides reveal) {
                    header((expanded - identityHeight).coerceAtLeast(0.dp), rounding)
                }
            }, categories = categories, pages = pages)
        if (extra > 0f) {
            val vertical = rememberScrollableState(scroll::consume)
            val fraction = (pull / extra).coerceIn(0f, 1f)
            ExpandedPhotos(portrait, scroll.fullyOpen(), (pull > extra * .65f || vertical.isScrollInProgress) && entrance?.source == null, selection,
                Modifier.fillMaxWidth().height(banner + with(density) { pull.toDp() })
                    .graphicsLayer { alpha = ((fraction - .65f) / .35f).coerceIn(0f, 1f) }
                    .excludeModuleGestures().then(trackTouch).scrollable(vertical, Orientation.Vertical))
        }
        if (portrait.hasPhoto) {
            Spacer(Modifier.fillMaxWidth().height(bar).then(entrance?.controls() ?: Modifier).background(Brush.verticalGradient(
                if (fromConversation) listOf(Color.Black.copy(alpha = .55f), Color.Black.copy(alpha = .42f), Color.Transparent)
                else listOf(Color.Black.copy(alpha = .32f), Color.Transparent))))
        }
        val compact by remember(titleProgress) { derivedStateOf { titleProgress() > 0f } }
        // Keep the two edge actions anchored while the portrait and sheet move.
        val barModifier = if (fromConversation) Modifier.conversationBar(safeAreaApplied = true)
            else Modifier.height(bar).then(entrance?.controls() ?: Modifier).padding(horizontal = 12.dp)
        Row(Modifier.fillMaxWidth().then(barModifier),
            verticalAlignment = Alignment.CenterVertically) {
            if (back != null) PortraitEdgeAction(MaterialSymbols.ArrowBack, backLabel, back, fromConversation, portrait.hasPhoto, entrance)
            if (compact) {
                Row(Modifier.weight(1f).padding(horizontal = if (fromConversation) 3.dp else 10.dp).testTag("profile_compact")
                    .graphicsLayer {
                        alpha = titleProgress()
                        if (motion) translationY = (1f - alpha) * (if (fromConversation) 6.dp else 10.dp).toPx()
                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val avatarSize = if (fromConversation) ConversationAvatarSize else 40.dp
                    if (portrait.owner != null) TelegramAvatar(portrait.name, portrait.photo, avatarSize, portrait.owner.id, portrait.owner.user)
                    else if (portrait.image != null) Image(portrait.image, null, Modifier.size(avatarSize).clip(DefaultDesign.avatarShape), contentScale = ContentScale.Crop)
                    else com.vector.messenger.design.ChatAvatar(portrait.name, avatarSize)
                    Column {
                        Text(portrait.name, color = if (!portrait.hasPhoto) DefaultDesign.colors.text else Color.White,
                            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        compactSubtitle()
                    }
                }
            } else Spacer(Modifier.weight(1f))
            if (menu != null) PortraitEdgeAction(MaterialSymbols.MoreVert, "Contact actions", menu, fromConversation, portrait.hasPhoto, entrance)
        }
    }
}

@Composable
private fun ExpandedPhotos(portrait: Portrait, expanded: Boolean, visible: Boolean,
    selection: MutableState<SelectedPortrait?>, modifier: Modifier) {
    val vm = LocalAvatarViewModel.current ?: return
    val owner = portrait.owner ?: return
    val source = remember(vm, owner) {
        vm.state.map { it.session to it.identities[owner]?.takeIf { identity ->
            it.authenticated && identity.canSave && identity.big != null
        } }.distinctUntilChanged()
    }
    val current by source.collectAsStateWithLifecycle(Pair<Long, com.vector.messenger.telegram.AvatarIdentity?>(0L, null))
    val identity = current.second ?: return
    val big = identity.big ?: return
    val session = current.first
    key(session, owner, big.fileId) {
        var history by remember {
            mutableStateOf(AvatarViewerState(identity, listOf(AvatarPicture(identity.photoId, identity.small, big))))
        }
        val pager = rememberPagerState { history.pictures.size }
        val nearEnd by remember { derivedStateOf { pager.settledPage >= history.pictures.lastIndex - 2 } }
        LaunchedEffect(expanded, nearEnd, history.offset, history.from) {
            if (!expanded || !nearEnd || !history.more) return@LaunchedEffect
            try {
                val next = vm.historyPage(history)
                if (vm.state.value.session == session && vm.state.value.authenticated) history = next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the current picture available offline. Re-expanding retries the request.
            }
        }
        // Keep the selected page and loaded history alive while the overlay is hidden.
        DisposableEffect(selection, session, big.fileId) {
            onDispose { selection.value = null }
        }
        val indexShown = pager.settledPage
        TickOnChange(indexShown, pager)
        val chosen = history.pictures.getOrNull(indexShown)
        SideEffect {
            selection.value = if (indexShown > 0 && chosen != null) SelectedPortrait(chosen, session, indexShown) else null
        }
        if (visible && history.pictures.size >= 2) {
            // Start at zero even if history arrives after the portrait has settled.
            val reveal = remember { Animatable(0f) }
            val duration = VectorMotionSpec.duration(if (expanded) 300 else 130, LocalAppearance.current)
            LaunchedEffect(expanded, duration) {
                val target = if (expanded) 1f else 0f
                if (duration == 0) reveal.snapTo(target)
                else reveal.animateTo(target, tween(duration, easing = if (expanded) PopEase else TravelEase))
            }
            Box(modifier) {
                HorizontalPager(pager, Modifier.fillMaxSize().photoStrip(history.pictures.size, reveal.asState()).testTag("expanded_profile_photos"), userScrollEnabled = expanded,
                    beyondViewportPageCount = 1) { index ->
                    val photo = history.pictures[index]
                    Box(Modifier.fillMaxSize().then(if (index == 0) Modifier else Modifier.background(profileCanvas())), contentAlignment = Alignment.Center) {
                        if (index == 0) {
                            Box(Modifier.fillMaxSize().clickable(onClickLabel = "View profile photo") {
                                vm.open(owner, portrait.name, portrait.photo)
                            }) { HistoryImage(vm, photo, session, index) }
                        } else key(photo.big.fileId) {
                            HistoryImage(vm, photo, session, index)
                        }
                    }
                }
                PhotoPosition(pager, expanded, Modifier.align(Alignment.BottomCenter), reveal.asState())
                if (history.pictures.size > 5) {
                    val suffix = if (history.more) "+" else ""
                    Text("${pager.currentPage + 1} / ${history.pictures.size}$suffix",
                        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 16.dp)
                            .indicatorPop(reveal.asState())
                            .background(Color.Black.copy(alpha = .46f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)
                }
            }
        }
    }
}

private val PopEase = CubicBezierEasing(.22f, 1.42f, .4f, 1f)
private val popLift = 10.dp
private fun indicatorScale(progress: Float) = .74f + .26f * progress

private fun Modifier.indicatorPop(reveal: State<Float>) = graphicsLayer {
    val progress = reveal.value
    alpha = progress.coerceIn(0f, 1f)
    translationY = popLift.toPx() * (1f - progress)
    scaleX = indicatorScale(progress)
    scaleY = scaleX
}

private val dotPitch = 24.dp
private val railCenter = 28.dp

// Record only the pager. The dots and ring are painted separately above the blurred crop.
@Composable
private fun Modifier.photoStrip(count: Int, reveal: State<Float>): Modifier {
    val blur = backdropBlurAvailable()
    val source = rememberGraphicsLayer()
    val sample = rememberGraphicsLayer()
    return drawWithCache {
        val width = (dotPitch * minOf(count, 5) + 12.dp).toPx()
        val h = 14.dp.toPx()
        val y = size.height - railCenter.toPx()
        val bounds = Rect((size.width - width) / 2f, y - h, (size.width + width) / 2f, y + h)
        val mask = Path().apply { addRoundRect(RoundRect(bounds, CornerRadius(h))) }
        val pad = 12.dp.roundToPx()
        val crop = IntSize(width.roundToInt() + 2 * pad, bounds.height.roundToInt() + 2 * pad)
        val left = bounds.left - pad
        val top = bounds.top - pad
        val radius = 10.dp.toPx()
        if (blur) sample.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        val border = Stroke(1.dp.toPx())
        onDrawWithContent {
            val progress = reveal.value
            val opacity = progress.coerceIn(0f, 1f)
            val useBlur = opacity > 0f && blur && drawContext.canvas.nativeCanvas.isHardwareAccelerated
            if (useBlur) {
                source.record { this@onDrawWithContent.drawContent() }
                drawLayer(source)
                sample.record(size = crop) { translate(-left, -top) { drawLayer(source) } }
                sample.alpha = opacity
            } else drawContent()
            if (opacity > 0f) {
                val zoom = indicatorScale(progress)
                val shift = popLift.toPx() * (1f - progress)
                withTransform({
                    translate(0f, shift)
                    scale(zoom, zoom, bounds.center)
                }) {
                    if (useBlur) clipPath(mask) { translate(left, top) { drawLayer(sample) } }
                    drawPath(mask, Color(0xFF161821).copy(alpha = opacity * (if (useBlur) .44f else .68f)))
                    drawPath(mask, Color.White.copy(alpha = .14f * opacity), style = border)
                }
            }
        }
    }
}

@Composable
private fun PhotoPosition(pager: PagerState, expanded: Boolean, modifier: Modifier, reveal: State<Float>) {
    val scope = rememberCoroutineScope()
    val settings = LocalAppearance.current
    val count = pager.pageCount
    val visible = minOf(count, 5)
    val first = (pager.currentPage - visible / 2).coerceIn(0, count - visible)
    Box(modifier.padding(bottom = railCenter - 24.dp).indicatorPop(reveal).testTag("profile_photo_position")) {
        Canvas(Modifier.matchParentSize()) {
            val pitch = size.width / visible
            val position = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, count - 1f)
            val window = (position - visible / 2).coerceIn(0f, (count - visible).toFloat())
            val base = window.toInt()
            fun point(slot: Float): Offset {
                val x = (slot + .5f) * pitch
                return Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x else x, center.y)
            }
            for (index in base..minOf(base + visible, count - 1)) {
                val slot = index - window
                val fade = minOf(slot + 1f, visible - slot).coerceIn(0f, 1f)
                val active = (1f - kotlin.math.abs(position - index)).coerceIn(0f, 1f)
                drawCircle(Color.White.copy(alpha = (.55f + .45f * active) * fade),
                    radius = 3.dp.toPx() * fade, center = point(slot))
            }
            drawCircle(Color.White, radius = 7.dp.toPx(), center = point(position - window),
                style = Stroke(1.6.dp.toPx()))
        }
        Row {
            repeat(visible) { slot ->
                val index = first + slot
                Box(Modifier.size(dotPitch, 48.dp).semantics {
                    contentDescription = "Profile photo ${index + 1} of $count"
                    selected = pager.currentPage == index
                }.clickable(enabled = expanded, role = Role.Tab,
                    interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    scope.launch {
                        if (VectorMotionSpec.strength(settings) == 0f) pager.scrollToPage(index)
                        else pager.animateScrollToPage(index, animationSpec = tween(
                            VectorMotionSpec.duration(280, settings), easing = TravelEase))
                    }
                })
            }
        }
    }
}

@Composable
private fun HistoryImage(vm: AvatarViewModel, photo: AvatarPicture, session: Long, index: Int, banner: Boolean = false) {
    val source = remember(vm, photo, session) {
        vm.state.map { state ->
            if (!state.authenticated || state.session != session) null else
                listOfNotNull(photo.big, photo.small).firstNotNullOfOrNull { (state.files[it.fileId] ?: it).localPath }
        }.distinctUntilChanged()
    }
    val path by source.collectAsStateWithLifecycle(photo.big.localPath ?: photo.small?.localPath)
    LaunchedEffect(vm, photo, session) {
        if (vm.state.value.session == session && photo.big.localPath == null) {
            photo.small?.takeIf { it.localPath == null }?.let { vm.download(it.fileId) }
            vm.download(photo.big.fileId)
        }
    }
    val image by produceState<DecodedMediaImage?>(null, path) {
        path?.let { MediaImages.load(it, 1280, session) }?.let { value = it }
    }
    val loaded = image
    if (loaded != null) {
        Image(loaded.bitmap.asImageBitmap(), "Profile photo ${index + 1}", Modifier.fillMaxSize(), contentScale = if (index == 0 || banner) ContentScale.Crop else ContentScale.Fit)
    } else if (index != 0) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun PortraitImage(portrait: Portrait, fraction: Float) {
    if (portrait.image != null) {
        Image(portrait.image, null, Modifier.fillMaxSize(), alignment = BiasAlignment(0f, -.34f * (1f - fraction)), contentScale = ContentScale.Crop)
        return
    }
    val vm = LocalAvatarViewModel.current ?: return
    val owner = portrait.owner ?: return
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
    val entrance = LocalProfileEntrance.current
    // The initial flow emits session 0. Never discard the header thumbnail on the
    // first authenticated emission, or clear a usable image during a resolution upgrade.
    val preview = remember(owner, portrait.photo?.fileId) { entrance?.source?.image }
    key(session, owner, portrait.photo?.fileId) {
        val image by produceState<DecodedMediaImage?>(null, path) {
            if (path != null) MediaImages.load(path, 1280, session)?.let { value = it }
        }
        val loaded = image
        val previewFade = animateFloatAsState(if (loaded == null) 1f else 0f,
            VectorMotionSpec.transition(LocalAppearance.current), label = "Profile photo resolution")
        if (loaded != null) {
            Image(loaded.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(),
                alignment = BiasAlignment(0f, -.34f * (1f - fraction)),
                contentScale = ContentScale.Crop)
        }
        val showingPreview by remember(previewFade) { derivedStateOf { previewFade.value > 0f } }
        if (preview != null && (showingPreview || entrance != null)) {
            Image(preview, null, Modifier.fillMaxSize().graphicsLayer {
                alpha = maxOf(previewFade.value, 1f - flightPhase(entrance?.progress?.invoke() ?: 1f, .66f, 1f))
            }, alignment = BiasAlignment(0f, -.34f * (1f - fraction)), contentScale = ContentScale.Crop)
        } else if (loaded == null) {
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
                    portrait.owner?.let { vm.open(it, portrait.name, photo) }
                } else Modifier))
        }
        ProfileCard(portrait.name, photo != null, rounding, subtitle, actions, avatar = {
            portrait.owner?.let { TelegramAvatar(portrait.name, null, 60.dp, it.id, it.user) }
        }, details = details)
    }
}

@Composable
internal fun ProfileCard(name: String, hasBanner: Boolean, rounding: () -> Float, subtitle: @Composable () -> Unit,
    actions: @Composable () -> Unit, avatar: @Composable () -> Unit, details: @Composable ColumnScope.() -> Unit) {
    if (LocalConversationCard.current) {
        val colors = DefaultDesign.colors
        val entrance = LocalProfileEntrance.current
        val reveal = LocalPhotoReveal.current
        Column(Modifier.fillMaxWidth().testTag("profile_card")) {
            Row(Modifier.fillMaxWidth().graphicsLayer { alpha = 1f - flightPhase(reveal, .3f, .9f) }
                .heightIn(min = if (hasBanner) 76.dp else 92.dp)
                .padding(horizontal = 14.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                if (!hasBanner) Box(entrance?.initialsTarget() ?: Modifier) { avatar() }
                Column(LocalProfileNameModifier.current, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(name, color = if (hasBanner) Color.White else colors.text,
                        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp,
                            lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
                        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.heightIn(min = 20.dp), contentAlignment = Alignment.Center) { subtitle() }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 13.dp)
                .padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                actions()
                Column(Modifier.fillMaxWidth().then(entrance?.rise() ?: Modifier)
                    .clip(RoundedCornerShape(20.dp)).background(colors.line),
                    verticalArrangement = Arrangement.spacedBy(1.dp), content = details)
            }
        }
        return
    }
    Column {
        val colors = DefaultDesign.colors
        Column(Modifier.fillMaxWidth().testTag("profile_card")
            .graphicsLayer {
                val radius = 28.dp * rounding()
                shape = RoundedCornerShape(topStart = radius, topEnd = radius)
                clip = true
            }.background(profileCanvas())
            .padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (hasBanner) Spacer(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp)
                .background(colors.secondary.copy(alpha = .5f), RoundedCornerShape(2.dp)))
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!hasBanner) Box(LocalProfileEntrance.current?.initialsTarget() ?: Modifier) {
                    avatar()
                }
                Column {
                    Text(name, modifier = LocalProfileNameModifier.current, color = colors.text, style = MaterialTheme.typography.headlineSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Box(LocalProfileEntrance.current?.controls() ?: Modifier) { subtitle() }
                }
            }
            actions()
            Column(Modifier.fillMaxWidth().then(LocalProfileEntrance.current?.rise() ?: Modifier).clip(RoundedCornerShape(18.dp))
                .background(colors.line), verticalArrangement = Arrangement.spacedBy(1.dp), content = details)
        }
    }
}

@Composable
internal fun ProfileTile(icon: ImageVector, label: String, click: () -> Unit, modifier: Modifier,
    enabled: Boolean = true, primary: Boolean = false, description: String = label, slot: Int = 0) {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.96f, settings) else 1f,
        VectorMotionSpec.press(pressed, settings), label = "Profile tile press")
    val foreground = if (primary) colors.onAccent else colors.text
    val inChat = LocalConversationCard.current
    val shape = RoundedCornerShape(if (inChat) 22.dp else 18.dp)
    val fill = when {
        primary -> colors.accent
        inChat -> composerControlSurface()
        else -> colors.raised
    }
    val entrance = LocalProfileEntrance.current
    Column(modifier.then(entrance?.action(slot) ?: Modifier).heightIn(min = if (inChat) 68.dp else 70.dp).graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        alpha = if (enabled) 1f else .5f
    }.clip(shape).background(fill)
        .then(if (inChat) Modifier.background(Brush.verticalGradient(listOf(
            colors.accent.copy(alpha = .11f), colors.accent.copy(alpha = .035f))))
            .border(1.dp, colors.text.copy(alpha = .09f), shape) else Modifier)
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

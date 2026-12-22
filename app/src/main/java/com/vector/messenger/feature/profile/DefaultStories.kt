package com.vector.messenger.feature.profile

import androidx.compose.animation.core.animateFloatAsState
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Chat
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.signal.signalStoryEntries

internal class StoryEntry(val key: String, val name: String, val provider: String,
    val viewer: @Composable (() -> Unit) -> Unit)

@Composable
internal fun defaultStoryEntries(chats: List<Chat>, session: Long): List<StoryEntry> {
    val profile = LocalProfileModuleViewModel.current
    val profiles = LocalContactProfileViewModel.current
    val signal = signalStoryEntries()
    if (profile == null || profiles == null) return signal
    val state by profile.storyState.collectAsStateWithLifecycle()
    val stories = profile.stories
    val active = key(session, state.account) {
        val flow = remember(stories, state.account) { stories.activeStories() }
        if (state.account != 0L) flow.collectAsStateWithLifecycle(emptyMap()).value else emptyMap()
    }
    val entries = remember(active, chats, stories, profiles, session) {
        val names = chats.filter { it.isContact }.associate { it.id to it.title }
        active.mapNotNull { (chat, refs) ->
            val title = names[chat] ?: return@mapNotNull null
            StoryEntry("telegram/$session/$chat", title, "Telegram") { dismiss ->
                var index by remember { mutableIntStateOf(0) }
                DirectoryViewer(chat, refs, index, profiles, stories) { if (it == null) dismiss() else index = it }
            }
        }
    }
    return entries + signal
}

@Composable
internal fun DefaultStoriesButton(active: Boolean, open: () -> Unit) {
    val settings = LocalAppearance.current
    val tick = rememberLightTick()
    val phase by animateFloatAsState(if (active) 1f else 0f, VectorMotionSpec.feedback(settings), label = "Story ring")
    val colors = DefaultDesign.colors
    DefaultIconControl(MaterialSymbols.Add, if (active) "Stories" else "Add story", { tick(); open() },
        Modifier.excludeModuleGestures(), quiet = true, iconContent = { tint ->
            Canvas(Modifier.size(24.dp)) {
                val progress = phase.coerceIn(0f, 1f)
                val stroke = 2.dp.toPx()
                val radius = size.minDimension * (.27f + .19f * progress)
                if (progress < 1f) {
                    val length = radius * (1f - progress * .65f)
                    val ink = tint.copy(alpha = 1f - progress)
                    drawLine(ink, center - Offset(length, 0f), center + Offset(length, 0f), stroke, StrokeCap.Round)
                    drawLine(ink, center - Offset(0f, length), center + Offset(0f, length), stroke, StrokeCap.Round)
                }
                if (progress > 0f) drawArc(colors.accent, -90f, progress * 357f, false,
                    topLeft = center - Offset(radius, radius), size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
                    style = Stroke(stroke, cap = StrokeCap.Round))
            }
        })
}

@Composable
internal fun DefaultStoriesHub(entries: List<StoryEntry>, close: () -> Unit, create: (() -> Unit)?) {
    var opened by remember { mutableStateOf<String?>(null) }
    val entry = entries.firstOrNull { it.key == opened }
    if (entry != null) {
        key(entry.key) { entry.viewer { opened = null } }
        return
    }
    val tick = rememberLightTick()
    DefaultDialog("Stories", close) {
        if (entries.isEmpty()) Text("No active stories", color = DefaultDesign.colors.secondary)
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(entries, key = { it.key }) { story ->
                DefaultAction("${story.name} · ${story.provider}", {
                    tick()
                    opened = story.key
                }, Modifier.fillMaxWidth())
            }
        }
        create?.let { DefaultAction("New story", it, icon = MaterialSymbols.Add) }
    }
}

@Composable
internal fun DefaultStoryAccountPicker(
    telegram: Boolean, signal: Boolean, onClose: () -> Unit, onTelegram: () -> Unit, onSignal: () -> Unit,
) {
    DefaultDialog("Publish story from", onClose) {
        if (telegram) DefaultAction("Telegram", onTelegram)
        if (signal) DefaultAction("Signal", onSignal)
        if (!telegram && !signal) {
            Text("Connect an account to publish a story.", color = DefaultDesign.colors.secondary)
            DefaultAction("Close", onClose)
        }
    }
}

@Composable
internal fun StoryViewerWindow(close: () -> Unit, security: SecureFlagPolicy, controls: Boolean,
    page: Int = 0, count: Int = 1, reading: Boolean = true, advance: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit) {
    val settings = LocalAppearance.current
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = security)) {
        val visible = remember { androidx.compose.animation.core.Animatable(0f) }
        LaunchedEffect(Unit) { visible.animateTo(1f, VectorMotionSpec.feedback(settings)) }
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = visible.value }, contentAlignment = Alignment.Center, content = content)
            if (controls) {
                val progress = remember(page) { androidx.compose.animation.core.Animatable(0f) }
                val next by rememberUpdatedState(advance)
                LaunchedEffect(page, reading) {
                    if (reading && next != null) {
                        val remaining = ((1f - progress.value) * 8000).toInt()
                        progress.animateTo(1f, androidx.compose.animation.core.tween(remaining,
                            easing = androidx.compose.animation.core.LinearEasing))
                        next?.invoke()
                    }
                }
                Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(horizontal = 16.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(count.coerceAtMost(30)) { index ->
                        Box(Modifier.weight(1f).height(2.dp).background(Color.White.copy(alpha = .35f))) {
                            Box(Modifier.matchParentSize().graphicsLayer {
                                scaleX = when {
                                    index < page -> 1f
                                    index > page -> 0f
                                    next == null -> 1f
                                    else -> progress.value
                                }
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, .5f)
                            }.background(Color.White))
                        }
                    }
                }
            }
            if (controls) DefaultIconControl(MaterialSymbols.Close, "Close story", close,
                Modifier.align(Alignment.TopEnd).padding(10.dp))
        }
    }
}

package com.vector.messenger.feature.profile

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.capturePolicy
import com.vector.messenger.telegram.ContactStoryRef
import com.vector.messenger.telegram.TelegramPost
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun DirectoryStories(chat: Long, includeStories: Boolean) {
    val vm = LocalContactProfileViewModel.current ?: return
    val stories = LocalProfileModuleViewModel.current?.stories ?: return
    key(chat) {
        if (includeStories) DirectoryStrip(chat, true, vm, stories)
        DirectoryStrip(chat, false, vm, stories)
    }
}

@Composable
private fun DirectoryStrip(chat: Long, active: Boolean, vm: ContactProfileViewModel, stories: TelegramStories) {
    var entries by remember { mutableStateOf(emptyList<ContactStoryRef>()) }
    var cursor by remember { mutableIntStateOf(0) }
    var next by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(chat, cursor, retry) {
        loading = true
        failed = false
        try {
            val result = vm.stories(chat, active, cursor)
            entries = (entries + result.entries).distinctBy { it.id }
            next = result.next
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val title = if (active) "Stories" else "Posts"
    Column(Modifier.fillMaxWidth().background(colors.panel)
        .animateContentSize(VectorMotionSpec.feedback(settings)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DesignIcon(if (active) MaterialSymbols.AutoStories else MaterialSymbols.PhotoLibrary,
                null, Modifier.size(21.dp), tint = colors.accent)
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.text)
            if (loading) Text("Loading…", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            else if (failed) DefaultAction("Retry", { retry++ }, compact = true)
            else if (entries.isEmpty()) Text(if (active) "No active stories" else "No public posts",
                color = colors.secondary, style = MaterialTheme.typography.bodySmall)
        }
        if (entries.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(entries, key = { _, ref -> ref.id }) { index, ref ->
                val date = remember(ref.date) { Instant.ofEpochSecond(ref.date).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern(if (active) "HH:mm" else "d MMM yy")) }
                Column(Modifier.background(colors.raised, RoundedCornerShape(16.dp))
                    .clickable(onClickLabel = "View ${if (active) "story" else "post"} ${index + 1}") { selected = index }
                    .padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    DesignIcon(if (active) VectorIcons.Play else MaterialSymbols.PhotoLibrary, null,
                        Modifier.size(24.dp), tint = colors.accent)
                    Text(date, style = MaterialTheme.typography.labelSmall, color = colors.text)
                }
            }
            if (next != 0 && !loading && !failed) item {
                DefaultAction("More", { cursor = next }, compact = true)
            }
        }
    }
    selected?.let { index ->
        val id = entries.getOrNull(index)?.id ?: return@let
        val close = { selected = null }
        key(id) {
            var post by remember { mutableStateOf<TelegramPost?>(null) }
            var unavailable by remember { mutableStateOf(false) }
            var controls by remember { mutableStateOf(true) }
            LaunchedEffect(id) {
                try { vm.watchStory(chat, id, stories) { post = it } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { unavailable = true }
            }
            val current = post
            Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false, securePolicy = capturePolicy(current?.protected != false))) {
                Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), contentAlignment = Alignment.Center) {
                    val file = current?.file
                    if (current != null && file != null) {
                        val loaded by remember(file) { stories.observeFile(file, requestPreview = true) }
                            .collectAsStateWithLifecycle(file)
                        PersonalStoryMedia(current, loaded.localPath, current.thumbnail?.localPath, controls,
                            PaddingValues(12.dp), { controls = !controls }, close) { delta ->
                            if (index + delta in entries.indices) selected = index + delta else close()
                        }
                        if (controls && current.caption.isNotBlank()) Text(current.caption, Modifier.align(Alignment.BottomCenter)
                            .background(Color.Black.copy(alpha = .65f)).padding(16.dp), color = Color.White, maxLines = 4)
                    } else Text(if (unavailable) "Unavailable or blocked by privacy settings" else "Loading…", color = Color.White)
                    if (controls) DefaultIconControl(MaterialSymbols.Close, "Close viewer", close,
                        Modifier.align(Alignment.TopEnd).padding(10.dp))
                }
            }
        }
    }
}

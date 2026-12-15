package com.vector.messenger.feature.profile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.media.*
import com.vector.messenger.telegram.ContactStoryRef
import com.vector.messenger.telegram.TelegramPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal class DirectoryPosts(val chat: Long, val vm: ContactProfileViewModel, val stories: TelegramStories) {
    var entries by mutableStateOf(emptyList<ContactStoryRef>())
    var loading by mutableStateOf(true)
    var failed by mutableStateOf(false)
    var next by mutableIntStateOf(0)
    var request by mutableIntStateOf(0)
    var account by mutableLongStateOf(0L)
    fun more() {
        if (!loading && (failed || next != 0)) {
            loading = true
            request++
        }
    }
}

@Composable
internal fun rememberDirectoryPosts(chat: Long, vm: ContactProfileViewModel, stories: TelegramStories): DirectoryPosts {
    val feed = remember(chat, vm, stories) { DirectoryPosts(chat, vm, stories) }
    LaunchedEffect(feed, feed.request) {
        feed.failed = false
        try {
            val owner = vm.directoryAccount(chat)
            val page = vm.stories(chat, false, feed.next, stories)
            check(vm.directoryAccount(chat) == owner)
            feed.account = owner
            feed.entries = (feed.entries + page.entries).distinctBy { it.id }
            feed.next = page.next
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feed.failed = true }
        finally { feed.loading = false }
    }
    return feed
}

@Composable
internal fun DirectoryPostStatus(feed: DirectoryPosts) {
    Box(Modifier.fillMaxWidth().background(profileCanvas()).padding(12.dp), contentAlignment = Alignment.Center) {
        when {
            feed.loading -> Text("Loading posts…", style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.secondary)
            feed.failed -> DefaultAction("Retry posts", feed::more, compact = true)
            feed.next != 0 -> DefaultAction("More posts", feed::more, compact = true)
            else -> Text("No posts to show", style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.secondary)
        }
    }
}

@Composable
internal fun DirectoryPostGrid(feed: DirectoryPosts) {
    val grid = rememberLazyGridState()
    val colors = DefaultDesign.colors
    var columns by rememberSaveable(feed.chat) { mutableIntStateOf(3) }
    var selected by remember(feed) { mutableStateOf<Int?>(null) }
    val entries = feed.entries
    LaunchedEffect(feed, grid, feed.next, feed.failed, feed.loading) {
        if (feed.next == 0 || feed.failed || feed.loading || entries.isEmpty()) return@LaunchedEffect
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { it >= maxOf(1, entries.size - 3) }
        feed.more()
    }
    LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
        modifier = Modifier.fillMaxSize().testTag("contact_posts")
            .photoGridZoom(columns, minimum = 2) { count, _, _ -> columns = count },
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item(key = "posts_heading", span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                DesignIcon(MaterialSymbols.PhotoLibrary, null, Modifier.size(18.dp), tint = colors.accent)
                Text("Posts", style = MaterialTheme.typography.titleSmall, color = colors.text)
            }
        }
        itemsIndexed(entries, key = { _, ref -> ref.id }) { index, ref ->
            val post = ref.post ?: return@itemsIndexed
            DirectoryPostTile(feed, post) { selected = index }
        }
        if (feed.loading || feed.failed) item(key = "posts_status", span = { GridItemSpan(maxLineSpan) }) {
            DirectoryPostStatus(feed)
        }
    }
    DirectoryViewer(feed.chat, entries, selected, feed.vm, feed.stories) { selected = it }
}

@Composable
private fun DirectoryPostTile(feed: DirectoryPosts, post: TelegramPost, open: () -> Unit) {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val kind = if (post.video) "Video" else "Photo"
    BoxWithConstraints(Modifier.aspectRatio(.78f).clip(RoundedCornerShape(4.dp)).background(colors.raised)
        .clickable(onClickLabel = "Open $kind post", onClick = open), contentAlignment = Alignment.Center) {
        // Never start a full video download or mark a story viewed while browsing the grid.
        val preview = post.thumbnail ?: post.file?.takeIf { !post.video }
        val file = if (preview == null) null else remember(feed, preview) {
            feed.stories.observeFile(preview, requestPreview = true)
        }.collectAsStateWithLifecycle(preview).value
        val edge = with(LocalDensity.current) { maxWidth.roundToPx().coerceIn(64, 512) }
        val context = LocalContext.current
        val path = file?.localPath
        val localVideo = if (post.video) post.file?.localPath else null
        val decoded by produceState<DecodedMediaImage?>(null, path, localVideo, feed.account, edge) {
            value = path?.let { MediaImages.load(it, edge, feed.account) }
                ?: localVideo?.let {
                    val uri = android.net.Uri.fromFile(java.io.File(it))
                    MediaImages.loadVideoUri(context, uri.toString(), feed.account, edge)
                }
        }
        val reveal = animateFloatAsState(if (decoded != null) 1f else 0f,
            VectorMotionSpec.feedback(settings), label = "Post thumbnail")
        if (decoded == null) DesignIcon(if (post.video) VectorIcons.Play else MaterialSymbols.PhotoLibrary,
            kind, Modifier.size(22.dp), tint = colors.secondary)
        decoded?.let { image ->
            Image(image.image, kind, Modifier.fillMaxSize().graphicsLayer {
                alpha = reveal.value
                scaleX = 1f + .025f * (1f - reveal.value)
                scaleY = scaleX
            }, contentScale = ContentScale.Crop)
            if (post.video) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)
                .background(Color.Black.copy(alpha = .52f), RoundedCornerShape(50)).padding(4.dp)) {
                DesignIcon(VectorIcons.Play, null, Modifier.size(14.dp), tint = Color.White)
            }
        }
    }
}

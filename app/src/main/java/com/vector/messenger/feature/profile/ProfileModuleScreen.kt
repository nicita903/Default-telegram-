package com.vector.messenger.feature.profile

import android.content.Intent
import android.content.ClipData
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import com.vector.messenger.telegram.TelegramPost
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import com.vector.messenger.design.*
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.avatar.*
import com.vector.messenger.feature.media.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal val LocalProfileModuleViewModel = staticCompositionLocalOf<ProfileModuleViewModel?> { null }

@Composable
internal fun ProfileModuleHome(vm: ProfileModuleViewModel, onBack: () -> Unit, onEdit: () -> Unit, onNew: (() -> Unit)?, onPost: (String) -> Unit) {
    val identities by vm.identities.collectAsStateWithLifecycle()
    val selected by vm.displayedProfile.collectAsStateWithLifecycle()
    val login = LocalAccountAction.current
    if (identities.isEmpty()) {
        val account by vm.account.collectAsStateWithLifecycle()
        Column(Modifier.fillMaxSize().background(profileCanvas()).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            DefaultIconControl(MaterialSymbols.ArrowBack, "Back from profile", onBack, Modifier.align(Alignment.Start))
            Text(if (account.loading) "Loading…" else "Sign in to view your profile.", color = DefaultDesign.colors.secondary)
            if (!account.loading) DefaultAction("Telegram account", login)
        }
        return
    }
    ContactNameTransition(origin = null, closing = false, onClosed = {}) {
        ProfileIdentityPager(identities, selected, vm::displayProfile) { identity ->
            LaunchedEffect(identity.key) { vm.ensureProfile(identity.key) }
            if (identity.key.providerId == TelegramProfileIdentityAdapter.Provider) {
                TelegramProfilePage(vm, identity, onBack, onEdit, onNew, onPost)
            } else {
                val bitmap = (identity.avatar as? ProfileAvatar.Memory)?.image
                val portrait = Portrait(identity.displayName, null, null, bitmap)
                var showPhoto by remember(identity.key) { mutableStateOf(false) }
                ProfilePortraitLayout(portrait, fromConversation = true, back = onBack, backLabel = "Back from profile", hasPages = false,
                    header = { height, rounding ->
                        Column(Modifier.fillMaxWidth()) {
                            if (bitmap != null) Spacer(Modifier.fillMaxWidth().height(height)
                                .clickable(onClickLabel = "View Signal profile photo") { showPhoto = true })
                            ProfileCard(identity.displayName, bitmap != null, rounding,
                                subtitle = { Text("Signal", color = if (bitmap != null) Color.White else DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelMedium) },
                                actions = {
                                    com.vector.messenger.signal.SignalProfileEdit(identity)
                                    if (onNew != null && com.vector.messenger.signal.signalStoryComposerAvailable())
                                        ProfileTile(VectorIcons.Plus, "Post", onNew, Modifier.fillMaxWidth(), description = "Create post", slot = 3)
                                },
                                avatar = { IdentityAvatar(identity, 60.dp) },
                                details = { PersonalDetails(identity, null) })
                        }
                    }, pages = {})
                if (showPhoto && bitmap != null) androidx.compose.ui.window.Dialog({ showPhoto = false },
                    properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false,
                        securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn)) {
                    Image(bitmap, "Signal profile photo", Modifier.fillMaxSize().background(Color.Black).clickable { showPhoto = false },
                        contentScale = ContentScale.Fit)
                }
            }
        }
    }
}

@Composable
internal fun profileCanvas(): Color = DefaultDesign.colors.canvas.compositeOver(DefaultDesign.colors.base.copy(alpha = 1f))

@Composable
internal fun PersonalProfileHeader(identity: ProfileIdentity, showProvider: Boolean, changePhoto: (() -> Unit)? = null,
    edit: (() -> Unit)? = null, editEnabled: Boolean = true, share: (() -> Unit)? = null, create: (() -> Unit)? = null,
    phone: String? = null) {
    val colors = DefaultDesign.colors
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PersonalAvatar(identity, changePhoto)
        Text(identity.displayName, color = colors.text, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (showProvider) Text(identity.key.providerId.replaceFirstChar { it.uppercase() }, color = colors.secondary,
            style = MaterialTheme.typography.labelSmall)
        if (edit != null || share != null || create != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (edit != null) ProfileAction(MaterialSymbols.Edit, "Edit profile", edit, Modifier.weight(1f), editEnabled)
                if (share != null) ProfileAction(VectorIcons.Share, "Share profile", share, Modifier.weight(1f))
                if (create != null) ProfileAction(VectorIcons.Plus, "Create post", create, Modifier.weight(1f))
            }
        }
        PersonalDetails(identity, phone)
    }
}

@Composable
private fun PersonalDetails(identity: ProfileIdentity, phone: String?) {
    identity.biography?.takeIf(String::isNotBlank)?.let { ContactInfoRow(MaterialSymbols.Info, it) }
    identity.username?.takeIf(String::isNotBlank)?.let { ContactInfoRow(MaterialSymbols.AccountCircle, "@$it", "username") }
    phone?.takeIf(String::isNotBlank)?.let { ContactInfoRow(com.vector.messenger.calling.CallIcons.Phone, "+${it.trimStart('+')}", "phone number") }
}

@Composable
internal fun IdentityAvatar(identity: ProfileIdentity, size: androidx.compose.ui.unit.Dp) {
    val image = (identity.avatar as? ProfileAvatar.Memory)?.image
    androidx.compose.animation.Crossfade(image, label = "Profile avatar") { bitmap ->
        if (bitmap != null) Image(bitmap, null, Modifier.size(size).clip(DefaultDesign.avatarShape), contentScale = ContentScale.Crop)
        else ChatAvatar(identity.displayName, size, identity.key.saveKey.hashCode().toLong())
    }
}

@Composable
private fun PersonalAvatar(identity: ProfileIdentity, change: (() -> Unit)?) {
    Box {
        when (val avatar = identity.avatar) {
            is ProfileAvatar.Memory -> IdentityAvatar(identity, 108.dp)
            is ProfileAvatar.Telegram -> TelegramAvatar(identity.displayName, avatar.photo, 108.dp, avatar.userId, user = true)
            is ProfileAvatar.LocalFile -> {
                val edge = with(LocalDensity.current) { 108.dp.roundToPx() }
                val decoded by produceState<DecodedMediaImage?>(null, identity.key, avatar.path, edge) {
                    value = MediaImages.load(avatar.path, edge, identity.key.saveKey.hashCode().toLong())
                }
                val image = decoded
                if (image == null) ChatAvatar(identity.displayName, 108.dp, identity.key.saveKey.hashCode().toLong())
                else Image(image.bitmap.asImageBitmap(), "${identity.displayName} profile picture",
                    Modifier.size(108.dp).clip(DefaultDesign.avatarShape), contentScale = ContentScale.Crop)
            }
            null -> ChatAvatar(identity.displayName, 108.dp, identity.key.saveKey.hashCode().toLong())
        }
        if (change != null) Box(Modifier.align(Alignment.BottomEnd).offset(x = 6.dp, y = 5.dp)
            .background(profileCanvas(), DefaultDesign.avatarShape)) {
            ProfileAction(VectorIcons.Plus, "Change profile photo", change, Modifier.width(42.dp))
        }
    }
}

@Composable
internal fun ProfileAction(icon: ImageVector, label: String, click: () -> Unit, modifier: Modifier, enabled: Boolean = true) {
    Box(modifier.height(48.dp).excludeModuleGestures()) {
        ComposerControl(icon, label, click, enabled, inset = { 0.dp }, customColor = LocalAppearance.current.composer.buttons)
    }
}

@Composable
private fun TelegramProfilePage(vm: ProfileModuleViewModel, identity: ProfileIdentity, onBack: () -> Unit, onEdit: () -> Unit, onNew: (() -> Unit)?, onPost: (String) -> Unit) {
    val account by vm.account.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val stories by remember(vm) { vm.storyState.map { it.copy(files = emptyMap()) }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(StoryState(loading = true))
    val story = stories.takeIf { it.account.toString() == identity.key.accountId } ?: StoryState(loading = true)
    val context = LocalContext.current
    val avatars = LocalAvatarViewModel.current
    val sharing = LocalMediaViewModel.current?.sharing
    val owner = account.profile?.takeIf { account.authenticated && it.id.toString() == identity.key.accountId }
    val username = identity.username?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_]{2,31}")) }
    var shareOpen by remember(identity.key, username) { mutableStateOf(false) }
    val avatar = identity.avatar as? ProfileAvatar.Telegram
    val portrait = Portrait(identity.displayName,
        com.vector.messenger.telegram.AvatarOwner(avatar?.userId ?: 0L), avatar?.photo)
    val changePhoto = avatars?.takeIf { owner != null && ProfileFieldCapability.Photo in identity.capabilities.fields }
    ProfilePortraitLayout(portrait, fromConversation = true, back = onBack, backLabel = "Back from profile", header = { height, rounding ->
        ProfileHero(portrait, height, rounding, subtitle = {
            Text("Telegram", color = if (portrait.hasPhoto) Color.White else DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelMedium)
        }, actions = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (identity.capabilities.canEdit) ProfileTile(MaterialSymbols.Edit, "Edit",
                    { vm.beginEdit(); onEdit() }, Modifier.weight(1f),
                    owner != null && state.details?.account == owner.id && !state.loading,
                    description = "Edit profile")
                if (changePhoto != null) ProfileTile(MaterialSymbols.PhotoLibrary, "Photo",
                    changePhoto::changeOwnPhoto, Modifier.weight(1f), description = "Change profile photo", slot = 1)
                if (username != null && owner != null) ProfileTile(VectorIcons.Share, "Share",
                    { shareOpen = true }, Modifier.weight(1f), description = "Share profile", slot = 2)
                if (onNew != null && identity.capabilities.canPublish && owner != null) ProfileTile(VectorIcons.Plus,
                    "Post", onNew, Modifier.weight(1f), description = "Create post", slot = 3)
            }
        }) {
            PersonalDetails(identity, owner?.phoneNumber)
            if (state.loading && state.details == null) Text("Loading profile…", color = DefaultDesign.colors.secondary)
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                DefaultAction("Retry profile", vm::reload, compact = true)
            }
        }
    }) {
        PersonalPostsGrid(identity.key.saveKey, story.posts, identity.capabilities.canReadPosts, story.loading, story.error,
            story.more && story.chat != 0L, onMore = { vm.stories.refresh(more = true) },
            retry = { vm.stories.refresh(more = story.posts.isNotEmpty()) }, onPost = { onPost(it.id.toString()) },
            thumbnailPath = { post ->
                val initial = post.thumbnail ?: post.file?.takeUnless { post.video }
                if (initial == null) null else {
                    val photo by remember(vm, initial) { vm.stories.observeFile(initial, requestPreview = true) }
                        .collectAsStateWithLifecycle(initial)
                    photo.localPath
                }
            }, includeHeader = false) {}
    }
    if (username != null && owner != null && shareOpen) {
        RecipientShareOverlay(true, "Share profile", identity.key, sharing,
            authorize = { _, session -> session.account == owner.id },
            send = { service, session, recipient -> service.sendProfileLink(session, username, recipient) },
            canExport = true, readyToExport = true, external = {
                runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "https://t.me/$username"), "Share profile")) }
            }, dismiss = { shareOpen = false })
    }
}

@Composable
internal fun PersonalPostsGrid(identityKey: String, posts: List<TelegramPost>, showPosts: Boolean, loading: Boolean,
    error: String?, more: Boolean, onMore: () -> Unit, retry: () -> Unit, onPost: (TelegramPost) -> Unit,
    thumbnailPath: @Composable (TelegramPost) -> String?, includeHeader: Boolean = true,
    header: @Composable ColumnScope.() -> Unit) {
    val colors = DefaultDesign.colors
    val grid = rememberLazyGridState()
    var filter by rememberSaveable(identityKey) { mutableIntStateOf(0) }
    val visible = remember(posts, filter) {
        when (filter) {
            1 -> posts.filterNot { it.video }
            2 -> posts.filter { it.video }
            else -> posts
        }
    }
    val load by rememberUpdatedState(onMore)
    LaunchedEffect(grid, more, loading, error, posts.size, filter, showPosts) {
        if (!showPosts || !more || loading || error != null || visible.isEmpty()) return@LaunchedEffect
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { it >= (visible.size - 2).coerceAtLeast(1) }
        load()
    }
    var columns by rememberSaveable(identityKey) { mutableIntStateOf(2) }
    val zoom = if (showPosts && visible.isNotEmpty()) {
        Modifier.photoGridZoom(columns, minimum = 1) { next, _, _ -> columns = next }
    } else Modifier
    LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize().background(profileCanvas())
        .then(zoom).testTag("personal_profile_grid"),
        state = grid, contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (includeHeader) item(key = "identity", span = { GridItemSpan(maxLineSpan) }) { Column(content = header) }
        if (showPosts) {
            item(key = "posts_heading", span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Posts", color = colors.text, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.weight(1f).height(1.dp).background(colors.line))
                        if (!loading || visible.isNotEmpty()) Text(
                            if (more) "${visible.size}+" else visible.size.toString(),
                            style = MaterialTheme.typography.labelMedium, color = colors.secondary)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf("All", "Photos", "Videos").forEachIndexed { index, title ->
                            ProfileFilter(title, filter == index) {
                                if (filter != index) {
                                    filter = index
                                    grid.requestScrollToItem(0)
                                }
                            }
                        }
                    }
                }
            }
            items(visible, key = { "$identityKey:${it.id}" }, contentType = { "telegram_story" }) { post ->
                val path = thumbnailPath(post)
                Column(Modifier.clickable(onClickLabel = "Open Telegram profile Story") { onPost(post) }) {
                    BoxWithConstraints(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(colors.raised)) {
                        val edge = with(LocalDensity.current) { maxWidth.roundToPx().coerceIn(48, 512) }
                        PostImage(path, post.chat, Modifier.fillMaxSize(), if (post.video) "Video" else "Photo", edge)
                        if (post.video) Box(Modifier.align(Alignment.BottomEnd).padding(5.dp)
                            .background(Color.Black.copy(alpha = .55f), RoundedCornerShape(4.dp)).padding(4.dp)) {
                            DesignIcon(VectorIcons.Play, null, Modifier.size(15.dp), tint = Color.White)
                        }
                    }
                    StoryInteractionCounts(post, Modifier.padding(top = 4.dp))
                    if (post.caption.isNotBlank()) Text(post.caption, Modifier.padding(top = 2.dp), color = colors.secondary,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (loading || error != null || visible.isEmpty()) item(key = "story_status", span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    val empty = when {
                        more -> "No matches in the loaded posts."
                        filter == 1 -> "No photo posts yet."
                        filter == 2 -> "No video posts yet."
                        else -> "No posts yet."
                    }
                    Text(error ?: if (loading) "Loading posts…" else empty, color = colors.secondary,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                    if (error != null) DefaultAction("Retry posts", retry, compact = true)
                    else if (!loading && more) DefaultAction("Load older posts", onMore, compact = true)
                }
            }
        }
    }
}

/** Both values come from TDLib interaction_info. Heart denotes total reactions, not heart likes. */
@Composable
private fun StoryInteractionCounts(post: TelegramPost, modifier: Modifier = Modifier) {
    if (post.viewCount == null && post.reactionCount == null) return
    val colors = DefaultDesign.colors
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        post.viewCount?.let { count -> Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "$count views" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            DesignIcon(VectorIcons.Views, null, Modifier.size(12.dp), tint = colors.secondary)
            Text(count.toString(), color = colors.secondary, fontSize = 11.sp, lineHeight = 14.sp)
        } }
        post.reactionCount?.let { count -> Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "$count reactions" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            DesignIcon(VectorIcons.Heart, null, Modifier.size(12.dp), tint = colors.secondary)
            Text(count.toString(), color = colors.secondary, fontSize = 11.sp, lineHeight = 14.sp)
        } }
    }
}

@Composable
internal fun EditProfileScreen(vm: ProfileModuleViewModel, onDone: () -> Unit) {
    val account by vm.account.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val first by vm.first.collectAsStateWithLifecycle(); val last by vm.last.collectAsStateWithLifecycle()
    val username by vm.username.collectAsStateWithLifecycle(); val bio by vm.bio.collectAsStateWithLifecycle()
    val avatars = LocalAvatarViewModel.current
    val own = account.profile?.takeIf { account.authenticated }
    var savedVersion by rememberSaveable(own?.id) { mutableIntStateOf(state.saved) }
    LaunchedEffect(state.saved) { if (state.saved != savedVersion) { savedVersion = state.saved; onDone() } }
    LaunchedEffect(state.details?.account) { vm.beginEdit() }
    if (own == null) { Text("Sign in to edit your Telegram profile.", Modifier.padding(24.dp), color = DefaultDesign.colors.secondary); return }
    Column(Modifier.fillMaxSize().background(profileCanvas()).imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val identity = TelegramProfileIdentityAdapter.connected(account, state.details).first()
        PersonalAvatar(identity, avatars?.takeUnless { state.saving }?.let { it::changeOwnPhoto })
        ProfileEditorField("First name", first, { vm.field("first", it) }, !state.saving, 64)
        ProfileEditorField("Last name", last, { vm.field("last", it) }, !state.saving, 64)
        ProfileEditorField("Username", username, { vm.field("username", it) }, !state.saving, 32)
        ProfileEditorField("Biography", bio, { vm.field("bio", it) }, !state.saving, state.details?.bioLimit, multiline = true)
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (state.saving) Text("Saving to Telegram…", color = DefaultDesign.colors.secondary)
        if (state.error != null) DefaultAction("Refresh Telegram values", vm::reload, enabled = !state.saving, compact = true)
    }
}

@Composable
private fun ProfileEditorField(label: String, value: String, onChange: (String) -> Unit, enabled: Boolean,
    limit: Int?, multiline: Boolean = false) {
    Column(Modifier.fillMaxWidth().excludeModuleGestures(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
        DefaultInput(value, { if (enabled) onChange(it) }, label,
            Modifier.fillMaxWidth(), singleLine = !multiline, maxLines = if (multiline) 5 else 1, framed = false)
        if (limit != null) Text("${value.codePointCount(0, value.length)} / $limit", Modifier.align(Alignment.End),
            color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun NewPostScreen(vm: ProfileModuleViewModel, onDone: () -> Unit) {
    val account by vm.account.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val story by remember(vm) { vm.storyState.map { it.copy(files = emptyMap()) }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(vm.storyState.value)
    val text by vm.text.collectAsStateWithLifecycle(); val media by vm.media.collectAsStateWithLifecycle()
    val visibility by vm.visibility.collectAsStateWithLifecycle(); val selected by vm.selectedUsers.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle(); val query by vm.contactQuery.collectAsStateWithLifecycle()
    val contactError by vm.contactError.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.selectMedia(it.map(Uri::toString)) }
    val context = LocalContext.current
    var postedVersion by rememberSaveable(account.profile?.id) { mutableIntStateOf(state.posted) }
    var releaseUnknown by remember { mutableStateOf(false) }
    LaunchedEffect(state.posted) { if (postedVersion != state.posted) { postedVersion = state.posted; onDone() } }
    if (!account.authenticated || account.profile == null) { Text("Sign in to publish Telegram Stories.", Modifier.padding(24.dp), color = DefaultDesign.colors.secondary); return }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Telegram Story · Active for 24 hours · Remains on your profile", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
        media.forEach { uri -> key(uri) {
            val type = remember(uri) { context.contentResolver.getType(Uri.parse(uri)).orEmpty() }
            Column {
                val image by produceState<DecodedMediaImage?>(null, uri) {
                    value = if (type.startsWith("video/")) MediaImages.loadVideoUri(context, uri, account.profile!!.id)
                        else MediaImages.loadUri(context, uri, account.profile!!.id, 800)
                }
                Box(Modifier.fillMaxWidth().heightIn(max = 300.dp).aspectRatio(9f / 16f).clip(RoundedCornerShape(16.dp)).background(androidx.compose.ui.graphics.Color.Black), contentAlignment = Alignment.Center) {
                    image?.let { Image(it.bitmap.asImageBitmap(), "Selected Story media preview", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    if (image == null) Text("Preview unavailable", color = DefaultDesign.colors.secondary)
                }
                DefaultAction("Remove selected media", { vm.removeMedia(uri) }, enabled = !state.posting, compact = true)
            }
        } }
        DefaultInput(text, vm::postText, "Add caption…", Modifier.fillMaxWidth().heightIn(min = 90.dp).excludeModuleGestures(), singleLine = false, maxLines = 8, framed = false)
        DefaultAction("+ Add photo / video", { picker.launch(arrayOf("image/*", "video/mp4")) }, enabled = media.isEmpty() && !state.posting)
        Text("Photos are fitted to 1080×1920 without cropping. Video must already be streamable 720×1280 H.265 MP4, up to 60 seconds; video conversion is not available.", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
        Text("VISIBILITY", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Everyone", "Contacts", "Selected").forEach { mode ->
                DefaultAction(if (visibility == mode) "● $mode" else mode, { vm.visibility(mode) }, compact = true, enabled = !state.posting)
            }
        }
        if (visibility.isBlank()) Text("Choose who can view this Story before publishing.", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
        if (visibility == "Selected") {
            DefaultInput(query, vm::searchContacts, "Search Telegram contacts", Modifier.fillMaxWidth().excludeModuleGestures())
            Text("${selected.size} selected", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
            contactError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                items(contacts, key = { it.owner.id }, contentType = { "profile_contact" }) { contact ->
                    Row(Modifier.fillMaxWidth().excludeModuleGestures().clickable(enabled = !state.posting) { vm.toggleUser(contact.owner.id) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        TelegramAvatar(contact.name, contact.small, 36.dp, contact.owner.id, user = true)
                        Text(contact.name, Modifier.weight(1f).padding(start = 10.dp), color = DefaultDesign.colors.text)
                        Text(if (contact.owner.id in selected) "●" else "○", color = DefaultDesign.colors.accent)
                    }
                }
            }
        }
        (story.publishError ?: state.error)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (story.posting) Text(story.progress?.let { "Uploading to Telegram · ${(it * 100).toInt()}% · waiting for publication confirmation" }
            ?: "Preparing or posting to Telegram… Waiting for confirmation.", color = DefaultDesign.colors.secondary)
        if (story.posting || story.uncertain) DefaultAction("Check publication", vm.stories::checkPending, compact = true)
        if (story.uncertain && !story.posting) DefaultAction("I checked Telegram — allow another post", { releaseUnknown = true }, compact = true)
        if (releaseUnknown) DefaultDialog("Allow another Story?", { releaseUnknown = false }) {
            Text("The previous Story may already be published or still uploading. Continue only after checking Telegram to avoid duplicates.", color = DefaultDesign.colors.secondary)
            DefaultAction("Allow another post", { releaseUnknown = false; vm.stories.acknowledgeUnknown() })
            DefaultAction("Cancel", { releaseUnknown = false })
        }
    }
}

@Composable
internal fun TelegramPostScreen(vm: ProfileModuleViewModel, id: Int, onBack: () -> Unit) {
    val story by remember(vm) { vm.storyState.map { it.copy(files = emptyMap()) }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(vm.storyState.value)
    val account by vm.account.collectAsStateWithLifecycle()
    var currentId by rememberSaveable(story.account, id) { mutableIntStateOf(id) }
    val available = if (story.account == account.profile?.id && account.authenticated) story.posts else emptyList()
    val post = available.find { it.id == currentId }
    fun navigate(delta: Int) {
        val index = available.indexOfFirst { it.id == currentId }
        available.getOrNull(index + delta)?.takeIf { index >= 0 }?.let { currentId = it.id }
    }
    var confirmDelete by remember(currentId) { mutableStateOf<Boolean?>(null) }
    var footerHeight by remember(id) { mutableIntStateOf(0) }
    val footerPadding = with(LocalDensity.current) { footerHeight.toDp() }
    var controls by rememberSaveable(id) { mutableStateOf(true) }
    LifecycleStartEffect(currentId, story.chat) {
        val openedId = currentId
        vm.stories.open(openedId)
        onStopOrDispose { vm.stories.close(openedId) }
    }
    LaunchedEffect(post?.file?.fileId, post?.thumbnail?.fileId, story.approvedView) {
        post?.takeIf { story.approvedView == currentId }?.let { item ->
            listOfNotNull(item.file, item.thumbnail).distinctBy { it.fileId }
                .filter { it.localPath == null }.forEach { vm.stories.download(it.fileId) }
        }
    }

    if (post == null || story.approvedView != currentId) {
        Column(Modifier.padding(24.dp)) {
            Text(story.viewError ?: story.error ?: if (post == null) "This Telegram profile Story is unavailable." else "Opening Story…", color = DefaultDesign.colors.secondary)
            DefaultAction("Refresh posts", { vm.stories.refresh() }); DefaultAction("Back", onBack)
        }
        return
    }
    if (post.protected) com.vector.messenger.feature.SecureSettingsWindow()
    val file = StoryViewerFile(vm.stories, post.file)
    val thumb = StoryViewerFile(vm.stories, post.thumbnail)
    val settings = LocalAppearance.current
    Box(Modifier.fillMaxSize().background(profileCanvas()).excludeModuleGestures().testTag("personal_story_viewer")) {
        PersonalStoryMedia(post, file?.localPath, thumb?.localPath, controls, PaddingValues(bottom = footerPadding),
            { controls = !controls }, onBack, ::navigate)
        AnimatedVisibility(controls, Modifier.align(Alignment.BottomCenter), enter = VectorMotionSpec.lockEnter(settings),
            exit = VectorMotionSpec.lockExit(settings)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 240.dp)
            .onSizeChanged { footerHeight = it.height }.background(DefaultDesign.colors.base.copy(alpha = .84f)).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val date = remember(post.date) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(post.date)) }
            Text(date, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
            StoryInteractionCounts(post)
            if (post.caption.isNotBlank()) androidx.compose.foundation.text.selection.SelectionContainer {
                Text(post.caption, color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyLarge)
            }
            story.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (file?.localPath == null && post.file != null) DefaultAction("Retry media",
                { vm.stories.download(post.file.fileId, force = true) }, compact = true)
        }
        }
        AnimatedVisibility(controls, Modifier.align(Alignment.TopEnd), enter = VectorMotionSpec.lockEnter(settings),
            exit = VectorMotionSpec.lockExit(settings)) {
            key(story.account, post.id) {
                StoryViewerActions(vm.stories, post, file?.localPath != null, story.account, story.posting) { confirmDelete = it }
            }
        }
        confirmDelete?.let { delete -> DefaultDialog(if (delete) "Delete Telegram Story?" else "Remove from profile?", { confirmDelete = null }) {
            Text(if (delete) "Permanently delete this Story from Telegram?" else "Make this Story private after expiration by removing it from your Telegram profile?", color = DefaultDesign.colors.secondary)
            DefaultAction(if (delete) "Delete" else "Remove", { confirmDelete = null; vm.delete(post, delete, onBack) }, destructive = delete, enabled = !story.posting)
            DefaultAction("Cancel", { confirmDelete = null })
        } }
    }
}

@Composable
private fun StoryViewerFile(stories: TelegramStories, initial: com.vector.core.profile.ProfilePhoto?): com.vector.core.profile.ProfilePhoto? {
    if (initial == null) return null
    val file by remember(stories, initial) { stories.observeFile(initial) }.collectAsStateWithLifecycle(initial)
    return file
}

@Composable
internal fun PersonalStoryMedia(post: TelegramPost, filePath: String?, thumbnailPath: String?, controls: Boolean,
    videoPadding: PaddingValues, onTap: () -> Unit, onBack: () -> Unit, navigate: (Int) -> Unit) {
    key(post.id, post.chat) {
        if (post.video && filePath != null && post.file != null) {
            VideoMedia(filePath, post.file.fileId, false, videoPadding, showControls = controls,
                sourceWidth = post.width, sourceHeight = post.height, onTap = onTap, onClose = onBack, onNavigate = navigate)
        } else {
            val path = filePath ?: thumbnailPath
            val decoded by produceState<DecodedMediaImage?>(null, path, post.chat) { value = path?.let { MediaImages.load(it, 2048, post.chat) } }
            ZoomableImage(decoded, post.width, post.height, filePath.takeUnless { post.video }, post.id, "Telegram Story",
                if (post.video) "Downloading video…" else "Downloading photo…", onTap, onBack, navigate, showControls = controls)
        }
    }
}

@Composable
private fun StoryViewerActions(stories: TelegramStories, post: TelegramPost, downloaded: Boolean, account: Long,
    busy: Boolean, confirm: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mime = if (post.video) "video/mp4" else "image/jpeg"
    val name = "Default Story ${post.id}.${if (post.video) "mp4" else "jpg"}"
    var menu by remember(post.id) { mutableStateOf(false) }
    var exporting by remember(account, post.id) { mutableStateOf(false) }
    fun toast(message: String) = android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { destination ->
        if (destination != null && !post.protected) scope.launch {
            exporting = true
            try {
                val path = stories.export(post)?.localPath ?: error("Story unavailable")
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(destination)?.use { out ->
                        java.io.File(path).inputStream().use { input ->
                            copyDocumentBytes(input, out) { check(stories.state.value.account == account) }
                        }
                    } ?: error("Destination unavailable")
                }
                toast("Story saved")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { toast("Unable to save this Story") }
            finally { exporting = false }
        }
    }
    Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!post.protected && post.file != null) {
            ProfileAction(VectorIcons.Share, "Share Story", {
                exporting = true
                scope.launch {
                    try {
                        val path = stories.export(post)?.localPath ?: error("Story unavailable")
                        check(stories.state.value.account == account)
                        val uri = TelegramContentProvider.storyUri(context, path, name, mime)
                        val intent = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        intent.clipData = ClipData.newRawUri("Story", uri)
                        context.startActivity(Intent.createChooser(intent, "Share Story"))
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { toast("Unable to share this Story") }
                    finally { exporting = false }
                }
            }, Modifier.width(48.dp), enabled = downloaded && !exporting)
            ProfileAction(VectorIcons.Download, "Save Story", {
                if (downloaded) save.launch(name) else stories.download(post.file.fileId, force = true)
            }, Modifier.width(48.dp), enabled = !exporting)
        }
        if (post.canRemove || post.canDelete) Box {
            ProfileAction(MaterialSymbols.MoreVert, "Story actions", { menu = true }, Modifier.width(48.dp))
            DefaultActionMenu(menu, { menu = false }) {
                if (post.canRemove) DefaultAction("Remove from profile", { menu = false; confirm(false) }, compact = true, enabled = !busy)
                if (post.canDelete) DefaultAction("Delete Story", { menu = false; confirm(true) }, destructive = true, compact = true, enabled = !busy)
            }
        }
    }
}
@Composable
private fun PostImage(path: String?, account: Long, modifier: Modifier, fallback: String, edge: Int) {
    val context = LocalContext.current
    val decoded by produceState<DecodedMediaImage?>(null, path, account, edge) {
        value = path?.let { MediaImages.load(it, edge, account) ?: if (fallback == "Video")
            MediaImages.loadVideoUri(context, Uri.fromFile(java.io.File(it)).toString(), account, edge) else null }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val image = decoded
        if (image != null) Image(image.bitmap.asImageBitmap(), fallback, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(fallback, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
    }
}

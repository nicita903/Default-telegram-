package com.vector.messenger.performance

import androidx.compose.foundation.background

import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.lifecycleScope
import com.vector.core.*
import com.vector.core.auth.*
import com.vector.core.demo.DemoChatRepository
import com.vector.core.media.*
import com.vector.core.model.CoreText
import com.vector.core.model.CoreTextEntity
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.design.LocalComposerBackdropEnabled
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.DefaultAction
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.compositeOver
import com.vector.messenger.feature.*
import com.vector.messenger.feature.media.LocalMediaViewModel
import com.vector.messenger.feature.media.MediaViewModel
import com.vector.messenger.feature.music.LocalMusicViewModel
import com.vector.messenger.feature.music.MusicViewModel
import com.vector.messenger.feature.music.NowPlayingHost
import com.vector.messenger.feature.music.PlayerSeekControl
import com.vector.messenger.feature.search.SearchOverlay
import com.vector.messenger.feature.search.SearchScope
import com.vector.messenger.feature.search.SearchViewModel
import com.vector.messenger.feature.profile.ContactCategoryState
import com.vector.messenger.feature.profile.ContactProfileContent
import com.vector.messenger.feature.profile.ContactProfileState
import com.vector.messenger.navigation.AppModule
import com.vector.messenger.navigation.VectorModuleMenu
import com.vector.messenger.navigation.MenuTileOrigin
import com.vector.messenger.navigation.MenuTileTransition
import com.vector.messenger.navigation.rememberMenuMotion
import com.vector.messenger.navigation.menuBackdrop
import com.vector.messenger.telegram.ContactDetails
import com.vector.messenger.telegram.SharedCategory
import com.vector.messenger.telegram.SharedEntry
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/** Shell-only fixture entry point. User account data never supplies or receives fixture messages. */
@AndroidEntryPoint
class PerformanceFixtureActivity : ComponentActivity() {
    private val fixtures = Fixtures()
    private val chats by viewModels<ChatsViewModel> { viewModelFactory { initializer { ChatsViewModel(fixtures) } } }
    private val preferences by viewModels<PreferencesViewModel>()
    private val music by viewModels<MusicViewModel>()
    private val search by viewModels<SearchViewModel> {
        viewModelFactory { initializer { SearchViewModel(androidx.lifecycle.SavedStateHandle(), fixtures, music.repository) } }
    }
    private val mediaClient = FixtureMediaClient()
    private val media by viewModels<MediaViewModel> {
        viewModelFactory { initializer { MediaViewModel(MediaRepository(FixtureAuth(), mediaClient, lifecycleScope)) } }
    }

    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val scenario = intent.getStringExtra("scenario")
        val runToken = intent.getStringExtra("scrollRun")
        val durationMinutes = intent.getIntExtra("durationMinutes", 0).coerceIn(0, 30)
        val effect = intent.getStringExtra("effect")
        val messageComposer = intent.getBooleanExtra("messageComposer", false)
        when (scenario) {
            "large-chats" -> fixtures.useLargeChatList()
            "paging" -> fixtures.startPaged(5_000)
            "large-history" -> fixtures.startPaged(50_000)
            "links-documents" -> fixtures.useLinksAndDocuments()
        }
        if (scenario == "context") fixtures.status.value = ChatStatus(session = 1)
        setContent {
            val chatListScenario = scenario == "chats" || scenario == "large-chats"
            var chat by remember { mutableStateOf(if (chatListScenario || scenario in listOf("appearance", "unified-menu")) null else 1L) }
            val chatList = rememberLazyListState()
            val messageList = rememberLazyListState()
            val usesImages = scenario in listOf("photos", "animations")
            val usesProfile = scenario == "contact-profile"
            val usesPersonalProfile = scenario == "my-profile"
            val usesMedia = usesImages || scenario == "links-documents"
            var ready by remember { mutableStateOf(!usesImages && !usesProfile && !usesPersonalProfile) }
            var profilePhotos by remember { mutableStateOf(emptyList<TelegramMedia>()) }
            LaunchedEffect(runToken, ready) {
                if (runToken != null && ready && !usesProfile && !usesPersonalProfile) {
                    delay(2000)
                    val list = if (chatListScenario) chatList else messageList
                    check(list.layoutInfo.totalItemsCount > 0)
                    val distance = list.layoutInfo.viewportSize.height * .51f
                    if (durationMinutes == 0) repeat(8) { list.animateScrollBy(distance, tween(250)) }
                    else {
                        val until = android.os.SystemClock.elapsedRealtime() + durationMinutes * 60_000L
                        var nextSample = 0L
                        while (android.os.SystemClock.elapsedRealtime() < until) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now >= nextSample) {
                                logGc(runToken)
                                nextSample = now + 30_000L
                            }
                            if (scenario == "idle") delay(1000)
                            else {
                                repeat(8) { list.animateScrollBy(distance, tween(250)) }
                                if (scenario != "large-history") repeat(8) { list.animateScrollBy(-distance, tween(250)) }
                                if (scenario == "animations") delay(1500)
                            }
                        }
                        logGc(runToken)
                    }
                    android.util.Log.i("DefaultFixture", "scroll-complete=$runToken")
                }
            }
            val settings = remember(messageComposer, effect) {
                var appearance = AppearanceSettings().let {
                    if (messageComposer) it.copy(composer = it.composer.copy(style = ComposerStyle.Message)) else it
                }
                appearance = when (effect) {
                    "all-blur-off" -> appearance.copy(glassBlur = 0)
                    "aurora-static" -> appearance.copy(appBackground = AppBackground.Aurora)
                    "gradient-wallpaper" -> appearance.copy(wallpaper = ChatWallpaper(kind = WallpaperKind.Gradient))
                    "solid-glass" -> appearance.copy(transparency = 1)
                    "motion-off" -> appearance.copy(reducedMotion = true)
                    else -> appearance
                }
                appearance
            }
            BackHandler(chat != null) { chat?.let(chats::leave); chat = null }
            LaunchedEffect(scenario) {
                if (usesProfile || usesPersonalProfile) {
                    profilePhotos = withContext(Dispatchers.IO) { mediaFixtures(animated = false) }
                    ready = true
                }
                if (usesImages) {
                    val files = withContext(Dispatchers.IO) { mediaFixtures(scenario == "animations") }
                    fixtures.useMedia(files)
                    ready = true
                }
                if (scenario == "links-documents") {
                    val files = fixtures.messages.value.mapNotNull { it.media?.file }.filter { it.active }
                    var step = 0
                    while (true) {
                        for (file in files) mediaClient.updates.emit(MediaEvent.File(
                            file.copy(downloaded = file.size * ((step + file.id) % 100) / 100)))
                        step = (step + 1) % 100
                        delay(160)
                    }
                }
                if (scenario == "incoming") {
                    delay(1500)
                    repeat(160) { fixtures.receive(); delay(75) }
                }
            }
            CompositionLocalProvider(LocalAppearance provides settings,
                LocalComposerBackdropEnabled provides (effect != "composer-blur-off"),
                LocalMediaViewModel provides if (usesMedia) media else null) {
                DefaultTheme {
                    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                        .semantics { testTagsAsResourceId = true }.then(if (ready) Modifier.testTag("performance_fixture") else Modifier)) {
                        val selected = chat
                        when {
                            usesPersonalProfile && ready -> PersonalProfileFixture(profilePhotos)
                            usesPersonalProfile -> Unit
                            usesProfile && ready -> ProfileFixture(profilePhotos)
                            usesProfile -> Unit
                            scenario == "unified-menu" -> UnifiedMenuFixture()
                            scenario == "spatial-search" -> SpatialSearchFixture()
                            scenario == "appearance" -> InteractivePersonalizationPage(preferences, {}, "")
                            selected != null && ready -> key(selected) { ConversationScreen(selected, chats, if (runToken != null) messageList else null) }
                            selected != null -> Unit
                            else -> ChatsScreen(chats, onSelect = { chat = it; chats.enter(it) }, listState = chatList)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SpatialSearchFixture() {
        var open by remember { mutableStateOf(false) }
        var scope by remember { mutableStateOf(SearchScope.Chats) }
        val motion = rememberMenuMotion(open)
        val stationaryMenu = rememberMenuMotion(false)
        val list = rememberLazyListState()
        var running by remember { mutableStateOf(false) }
        var finished by remember { mutableStateOf(false) }
        var position by remember { mutableLongStateOf(0L) }
        LaunchedEffect(running) {
            if (!running) return@LaunchedEffect
            repeat(3) { round ->
                motion.preview(.2f)
                delay(120)
                open = true
                motion.cancelDrag()
                delay(350)
                scope = SearchScope.Music
                delay(280)
                music.openPlayer()
                delay(370)
                music.closePlayer()
                delay(270)
                scope = SearchScope.Chats
                delay(280)
                open = false
                delay(270)
                position = (round + 1) * 35_000L
                list.animateScrollBy(90f, tween(220))
            }
            finished = true
        }
        CompositionLocalProvider(LocalMusicViewModel provides music) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().menuBackdrop(stationaryMenu, vertical = motion).background(DefaultDesign.colors.base)) {
                    if (!running) DefaultAction("Run workspace motions", { running = true }, Modifier.testTag("spatial_search_start"))
                    if (running) PlayerSeekControl(position, 180_000, true) { position = (it * 180_000).toLong() }
                    Box(Modifier.weight(1f)) { ChatsScreen(chats, {}, listState = list) }
                }
                SearchOverlay(open, open, search, scope, { scope = it }, { open = false }, {},
                    modifier = Modifier.zIndex(-1f), spatial = motion)
                NowPlayingHost()
                if (finished) Box(Modifier.size(1.dp).testTag("spatial_search_complete"))
            }
        }
    }

    @Composable
    private fun UnifiedMenuFixture() {
        var menu by remember { mutableStateOf(false) }
        var page by remember { mutableStateOf<String?>(null) }
        var scope by remember { mutableIntStateOf(0) }
        var active by remember { mutableStateOf(AppModule.Chats) }
        val motion = rememberMenuMotion(menu)
        var viewport by remember { mutableStateOf(IntSize.Zero) }
        var anchor by remember { mutableStateOf(Offset.Zero) }
        var tile by remember { mutableStateOf<MenuTileOrigin?>(null) }
        val tilePositions = remember { mutableMapOf<String, Rect>() }
        var running by remember { mutableStateOf(false) }
        var finished by remember { mutableStateOf(false) }
        LaunchedEffect(running) {
            if (!running) return@LaunchedEffect
            repeat(3) { round ->
                menu = true
                delay(110)
                menu = false
                delay(90)
                menu = true
                delay(390)
                motion.startDrag()
                repeat(9) {
                    withFrameNanos { motion.drag(-.07f) }
                }
                if (motion.finishDrag(-2f)) menu = false
                delay(270)
                menu = true
                delay(370)
                active = if (round % 2 == 0) AppModule.Music else AppModule.Contacts
                menu = false
                delay(270)
                menu = true
                delay(370)
                tile = tilePositions["notifications"]?.let { MenuTileOrigin("notifications", it.translate(-anchor), viewport) }
                page = "notifications"
                menu = false
                delay(330)
                for (selection in 1..2) {
                    scope = selection
                    delay(240)
                }
                page = null
                menu = true
                delay(370)
                menu = false
                delay(270)
            }
            finished = true
        }
        BackHandler(menu || page != null) {
            if (menu) menu = false else {
                page = null
                menu = true
            }
        }
        Box(Modifier.fillMaxSize().onGloballyPositioned {
            viewport = it.size
            anchor = it.positionInRoot()
        }) {
            Box(Modifier.fillMaxSize().menuBackdrop(motion).background(DefaultDesign.colors.base)) {
                when (page) {
                    "appearance" -> InteractivePersonalizationPage(preferences, {}, "")
                    "notifications" -> Column(Modifier.fillMaxSize().padding(20.dp).testTag("fixture_alerts")) {
                        SettingsHeading("Chat notifications")
                        TelegramNotificationSelector(scope) { scope = it }
                    }
                    else -> Column {
                        SettingsHeading(active.label)
                        DefaultAction("Open navigation", { menu = true }, Modifier.testTag("fixture_open_menu"),
                            enabled = !menu && !motion.visible && !motion.moving)
                        if (!running) DefaultAction("Run menu motions", { running = true }, Modifier.testTag("fixture_motion_start"))
                    }
                }
            }
            VectorModuleMenu(menu, active, onDismiss = { menu = false },
                onSelect = { active = it; menu = false; tile = null }, motion = motion, modifier = Modifier.zIndex(-1f),
                onTileBounds = { section, bounds ->
                    tile = bounds?.let { MenuTileOrigin(section, it.translate(-anchor), viewport) }
                }, onTilePositioned = { section, bounds ->
                    if (bounds == null) tilePositions.remove(section) else tilePositions[section] = bounds
                }, onSettings = { page = it; menu = false })
            tile?.let { MenuTileTransition(it, page != null, viewport) }
            if (finished) Box(Modifier.size(1.dp).testTag("fixture_motion_complete"))
        }
    }

    @Composable
    private fun ProfileFixture(photos: List<TelegramMedia>) {
        var muted by remember { mutableStateOf(false) }
        val pages = remember(photos) {
            SharedCategory.entries.filterNot { it == SharedCategory.All }.associateWith { category ->
                val items = when (category) {
                    SharedCategory.Media, SharedCategory.Circles -> List(72) { index ->
                        photos[index % photos.size].let { photo ->
                            if (category == SharedCategory.Circles) photo.copy(kind = MediaKind.VideoNote, duration = 12) else photo
                        }
                    }
                    SharedCategory.Files -> List(48) { index ->
                        TelegramMedia(MediaKind.Document, MediaFile(91_000 + index, size = 200_000),
                            "Document ${index + 1}.pdf", "application/pdf")
                    }
                    else -> emptyList()
                }
                ContactCategoryState(items.mapIndexed { index, item ->
                    SharedEntry(Message(index + 1L, 1, "", "12:00", Delivery.Received, media = item))
                }, loaded = true, more = false)
            }
        }
        val detail = remember(muted) { ContactDetails(1, "Fixture Contact", 2, "fixture_contact",
            "A synthetic profile for gesture testing.", "12025550123", muted = muted) }
        val presence = remember { mutableStateOf(ConversationSubtitle("online", online = true)) }
        val colors = DefaultDesign.colors
        val canvas = colors.canvas.compositeOver(colors.base.copy(alpha = 1f))
        ContactProfileContent(1, ContactProfileState(chat = 1, details = detail, pages = pages), presence, media, canvas,
            onClose = { finish() }, onSearch = {}, onMute = { muted = !muted }, onRefresh = {}, onLoad = { _, _ -> })
    }

    private fun logGc(token: String) {
        val counters = android.os.Debug.getRuntimeStats()
        val count = counters["art.gc.gc-count"] ?: "unavailable"
        val time = counters["art.gc.gc-time"] ?: "unavailable"
        android.util.Log.i("DefaultFixture", "gc-run=$token count=$count timeMs=$time")
    }

    private fun mediaFixtures(animated: Boolean): List<TelegramMedia> {
        val directory = File(noBackupFilesDir, "telegram/files/performance-fixtures").apply { mkdirs() }
        fun entry(index: Int, file: File, kind: MediaKind, mime: String, width: Int, height: Int) =
            TelegramMedia(kind, MediaFile(90_000 + index, file.length(), file.length(), complete = true, path = file.path),
                "Fixture image $index", mime, width = width, height = height)
        if (animated) {
            val sticker = File(directory, "renderer.tgs").apply {
                assets.open(name).use { input -> outputStream().use { input.copyTo(it) } }
            }
            val gif = File(directory, "animation.gif").apply {
                val data = "474946383961010001008000000000ffffff21ff0b4e45545343415045322e300301000000" +
                    "21f904000a0000002c000000000100010000020244010021f904000a0000002c00000000010001000002024c01003b"
                writeBytes(data.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            }
            return listOf(entry(1, sticker, MediaKind.Sticker, "application/x-tgsticker", 512, 512),
                entry(2, gif, MediaKind.Animation, "image/gif", 192, 192))
        }
        return List(12) { index ->
            val file = File(directory, "photo-$index.jpg")
            if (!file.isFile) {
                val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = android.graphics.Canvas(bitmap)
                    canvas.drawColor(Color.rgb(30 + index * 12, 65, 110))
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                    repeat(10) { stripe -> canvas.drawCircle(100f * stripe, 100f + index * 42f, 60f, paint) }
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
                } finally { bitmap.recycle() }
            }
            entry(index, file, MediaKind.Photo, "image/jpeg", 1200, 900)
        }
    }

    private class FixtureAuth : AuthenticationRepository {
        override val state = MutableStateFlow(AuthState(AuthStep.Ready))
        override fun start() = Unit
        override suspend fun submit(action: AuthAction) = Unit
    }

    private class FixtureMediaClient : TelegramFileClient {
        override val updates = MutableSharedFlow<MediaEvent>()
        override suspend fun downloads(offset: String) = DownloadPage(emptyList(), "")
        override suspend fun start(item: MediaItem, managed: Boolean, priority: Int) = item.media.file
        override suspend fun pause(id: Int, managed: Boolean) = Unit
        override suspend fun remove(id: Int) = Unit
        override suspend fun validate(file: MediaFile) = file
        override suspend fun exportFile(item: MediaItem): MediaFile? = null
    }

    private class Fixtures : ChatRepository by DemoChatRepository() {
        override val chats = MutableStateFlow(List(500) { index ->
            Chat(index.toLong() + 1, "Fixture chat ${index + 1}", "A deterministic preview", "12:00")
        })
        private val historyRows = (1L..1000L).map(::message)
        override val messages = MutableStateFlow(historyRows)
        override val status = MutableStateFlow(ChatStatus(live = true, session = 1))
        override val history = MutableStateFlow(HistoryState(chatId = 1, hasMore = false))
        override val arrivals = MutableSharedFlow<MessageArrival>(extraBufferCapacity = 64)
        private var nextId = 1001L
        private var nearLatest = false

        fun useMedia(files: List<TelegramMedia>) {
            messages.value = historyRows.takeLast(120).mapIndexed { index, row ->
                row.copy(text = "", media = files[index % files.size])
            }
        }

        fun useLinksAndDocuments() {
            val url = "https://example.org/notes"
            val text = "Project notes · $url"
            val formatted = CoreText(text, listOf(CoreTextEntity(0, 13, "bold"),
                CoreTextEntity(text.indexOf(url), url.length, "url")))
            val preview = MessageLinkPreview(url, "Project notes", "An example preview supplied by the fixture.")
            val filenames = listOf("Project requirements.pdf", "Build package.apk", "Archive.zip", "Tables.xlsx", "Notes.kt", "Original image.png")
            messages.value = historyRows.takeLast(250).mapIndexed { index, row ->
                if (index % 4 == 0) row.copy(text = text, formattedText = formatted, linkPreview = preview)
                else {
                    val file = MediaFile(100_000 + index, 30_000_000L, active = index >= 230 && index % 3 == 0)
                    row.copy(text = if (index % 5 == 0) text else "", formattedText = formatted.takeIf { index % 5 == 0 },
                        media = TelegramMedia(MediaKind.Document, file, filenames[index % filenames.size], "application/octet-stream"))
                }
            }
        }

        fun useLargeChatList() {
            chats.value += (501L..1000L).map { Chat(it, "Fixture chat $it", "A deterministic preview", "12:00") }
        }

        fun startPaged(total: Int) {
            messages.value = ((total - 39).toLong()..total.toLong()).map(::message)
            history.value = HistoryState(chatId = 1, hasMore = true)
        }

        override fun loadOlder(chatId: Long) {
            if (chatId != 1L || !history.value.hasMore) return
            val oldest = messages.value.first().id
            val start = (oldest - 40).coerceAtLeast(1)
            messages.value = ((start until oldest).map(::message) + messages.value).take(1000)
            history.value = history.value.copy(hasMore = start > 1)
        }

        override fun reportViewport(chatId: Long, nearLatest: Boolean, scrolling: Boolean) {
            this.nearLatest = nearLatest && !scrolling
        }

        fun receive() {
            val row = message(nextId++).copy(delivery = Delivery.Received)
            messages.update { it + row }
            arrivals.tryEmit(MessageArrival(1, 1, row.id, outgoing = false, followLatest = nearLatest))
        }

        private fun message(id: Long) = Message(
            id, 1, "Fixture message $id. ${"Sample text for scrolling. ".repeat((id % 4).toInt())}",
            "12:00", if (id % 3 == 0L) Delivery.Read else Delivery.Received, date = 1_767_268_800L + id * 45L,
        )
    }
}

package com.vector.messenger.performance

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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.lifecycleScope
import com.vector.core.*
import com.vector.core.auth.*
import com.vector.core.demo.DemoChatRepository
import com.vector.core.media.*
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.*
import com.vector.messenger.feature.media.LocalMediaViewModel
import com.vector.messenger.feature.media.MediaViewModel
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
        val messageComposer = intent.getBooleanExtra("messageComposer", false)
        if (scenario == "paging") fixtures.startPaged()
        if (scenario == "context") fixtures.status.value = ChatStatus(session = 1)
        setContent {
            var chat by remember { mutableStateOf(if (scenario == "chats" || scenario == "appearance") null else 1L) }
            val chatList = rememberLazyListState()
            val messageList = rememberLazyListState()
            LaunchedEffect(runToken) {
                if (runToken != null) {
                    delay(2000)
                    val list = if (scenario == "chats") chatList else messageList
                    check(list.layoutInfo.totalItemsCount > 0)
                    val distance = list.layoutInfo.viewportSize.height * .51f
                    repeat(8) { list.animateScrollBy(distance, tween(250)) }
                    android.util.Log.i("DefaultFixture", "scroll-complete=$runToken")
                }
            }
            val usesMedia = scenario in listOf("photos", "animations")
            var ready by remember { mutableStateOf(!usesMedia) }
            val settings = remember(messageComposer) {
                AppearanceSettings().let {
                    if (messageComposer) it.copy(composer = it.composer.copy(style = ComposerStyle.Message)) else it
                }
            }
            BackHandler(chat != null) { chat?.let(chats::leave); chat = null }
            LaunchedEffect(scenario) {
                if (usesMedia) {
                    val files = withContext(Dispatchers.IO) { mediaFixtures(scenario == "animations") }
                    fixtures.useMedia(files)
                    ready = true
                }
                if (scenario == "incoming") {
                    delay(1500)
                    repeat(40) { fixtures.receive(); delay(75) }
                }
            }
            CompositionLocalProvider(LocalAppearance provides settings, LocalMediaViewModel provides if (usesMedia) media else null) {
                DefaultTheme {
                    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                        .semantics { testTagsAsResourceId = true }.then(if (ready) Modifier.testTag("performance_fixture") else Modifier)) {
                        val selected = chat
                        when {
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

        fun startPaged() {
            messages.value = historyRows.takeLast(40)
            history.value = HistoryState(chatId = 1, hasMore = true)
        }

        override fun loadOlder(chatId: Long) {
            if (chatId != 1L || !history.value.hasMore) return
            val nextSize = (messages.value.size + 40).coerceAtMost(historyRows.size)
            messages.value = historyRows.takeLast(nextSize)
            history.value = history.value.copy(hasMore = nextSize < historyRows.size)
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

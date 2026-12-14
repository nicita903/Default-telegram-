package com.vector.messenger

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.animation.core.tween
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.vector.core.*
import com.vector.core.auth.*
import com.vector.core.identity.AccountId
import com.vector.core.identity.ProviderId
import com.vector.core.demo.DemoChatRepository
import com.vector.core.messaging.*
import com.vector.core.media.*
import com.vector.core.profile.*
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.ChatsScreen
import com.vector.messenger.feature.ChatsViewModel
import com.vector.messenger.feature.ConversationScreen
import com.vector.messenger.feature.ConversationBookmarks
import com.vector.messenger.feature.media.LocalMediaViewModel
import com.vector.messenger.feature.media.MediaViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.*

/** Entire transport is fake: no authentication, JNI or real message delivery. */
class RealMessagingUiTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var scope: CoroutineScope
    private lateinit var scrollScope: CoroutineScope
    private lateinit var vm: ChatsViewModel
    private lateinit var client: Client
    private lateinit var auth: Auth
    private class Auth : AuthenticationRepository {
        override val state = MutableStateFlow(AuthState(AuthStep.Ready))
        override fun start() = Unit
        override suspend fun submit(action: AuthAction) = Unit
    }
    private class Client : TelegramMessagingClient {
        val events = Channel<ChatUpdate>(Channel.UNLIMITED)
        override val updates = events.receiveAsFlow()
        override val connection = MutableStateFlow(ProfileConnection.Ready)
        var sendCount = 0; var retryCount = 0
        var sendGate: CompletableDeferred<Unit>? = null
        var reactionGate: CompletableDeferred<Unit>? = null
        var olderGate: CompletableDeferred<Unit>? = null
        var nextSendId = 20L
        var initial = listOf(Message(10, -100, "Remote fixture", "12:00", Delivery.Received))
        var older = emptyList<Message>()
        override suspend fun loadChats(archived: Boolean, limit: Int) = false
        override suspend fun history(chatId: Long, fromId: Long, limit: Int): List<Message> {
            if (fromId == 0L) return initial.map { it.copy(chatId = chatId) }
            olderGate?.await()
            return older.filter { it.id < fromId }.takeLast(limit).map { it.copy(chatId = chatId) }
        }
        override suspend fun historyAround(chatId: Long, anchor: Long, newer: Int, limit: Int) =
            if (anchor < (initial.minOfOrNull { it.id } ?: 0L) && older.any { it.id == anchor }) older
            else initial.filter { it.id >= anchor }
        override suspend fun sendText(chatId: Long, text: String, replyTo: Long?): Message {
            sendCount++; sendGate?.await(); return Message(nextSendId, chatId, text, "12:01", Delivery.Sending)
        }
        override suspend fun resend(chatId: Long, messageId: Long): List<Message> { retryCount++; return listOf(Message(31, chatId, "Retried fixture", "12:02", Delivery.Sending)) }
        override suspend fun openChat(chatId: Long) = Unit
        override suspend fun closeChat(chatId: Long) = Unit
        override suspend fun view(chatId: Long, ids: List<Long>) = Unit
        override suspend fun toggleReaction(chatId: Long, messageId: Long, emoji: String): List<MessageReaction> {
            reactionGate?.await()
            return listOf(MessageReaction(emoji, 1, true))
        }
        override suspend fun pin(chatId: Long, archived: Boolean, pinned: Boolean) = Unit
        override suspend fun archive(chatId: Long, archived: Boolean) = Unit
        override suspend fun downloadAvatar(fileId: Int) = ProfilePhoto(fileId)
    }
    @Before fun before() {
        compose.runOnUiThread {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            client = Client(); auth = Auth()
            client.events.trySend(ChatUpdate.Snapshot(TelegramChat(Chat(-100, "Telegram fixture", "Remote fixture", "12:00"), listOf(ChatPosition(false, 100, false)))))
            vm = ChatsViewModel(SessionChatRepository(auth, client, DemoChatRepository(), scope))
        }
    }
    @After fun after() { if (::scope.isInitialized) compose.runOnUiThread { scope.cancel() } }
    private fun event(update: ChatUpdate) { compose.runOnUiThread { client.events.trySend(update) }; compose.waitForIdle() }

    private fun message(id: Long) = Message(id, -100, "History fixture $id", "12:00", Delivery.Received)
    private fun historyFixture(unread: Int = 0, boundary: Long = 0) {
        compose.runOnUiThread {
            client.initial = (30L..80L).map(::message)
            client.nextSendId = 100L
            client.events.trySend(ChatUpdate.Snapshot(TelegramChat(
                Chat(-100, "Telegram fixture", "History fixture 80", "12:00", unread = unread),
                listOf(ChatPosition(false, 100, false)), lastMessageId = 80, lastReadInbox = boundary)))
        }
    }

    private fun anchor(list: LazyListState) = compose.runOnIdle {
        list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex }?.key to
            list.firstVisibleItemScrollOffset
    }
    private fun waitForMessage(id: Long) = compose.waitUntil(5000) { vm.messages.value.any { it.id == id } }
    @Composable private fun fixtureList(): LazyListState {
        scrollScope = rememberCoroutineScope()
        return rememberLazyListState()
    }

    private fun scrollViewport(list: LazyListState, viewportFraction: Float) {
        val job = compose.runOnIdle {
            scrollScope.launch { list.animateScrollBy(list.layoutInfo.viewportSize.height * viewportFraction, tween(220)) }
        }
        compose.waitUntil(5000) { job.isCompleted }
        compose.waitForIdle()
    }

    @Test fun channelAlbumKeepsMessageKeysAndOpensTheTappedMedia() {
        lateinit var media: MediaViewModel
        compose.runOnIdle {
            val files = object : TelegramFileClient {
                override val updates = MutableSharedFlow<MediaEvent>()
                override suspend fun downloads(offset: String) = DownloadPage(emptyList(), "")
                override suspend fun start(item: MediaItem, managed: Boolean, priority: Int) = item.media.file
                override suspend fun pause(id: Int, managed: Boolean) = Unit
                override suspend fun remove(id: Int) = Unit
                override suspend fun validate(file: MediaFile) = file
                override suspend fun exportFile(item: MediaItem): MediaFile? = null
            }
            media = MediaViewModel(MediaRepository(auth, files, scope))
            client.initial = (30L..31L).map { id ->
                message(id).copy(text = if (id == 30L) "Album caption" else "", mediaAlbumId = 99L,
                    channelPost = ChannelPost(views = 5), media = TelegramMedia(
                        if (id == 31L) MediaKind.Video else MediaKind.Photo,
                        MediaFile(id.toInt(), canDownload = false), "Album item $id", "image/jpeg", width = 400, height = 300))
            }
            client.events.trySend(ChatUpdate.Snapshot(TelegramChat(
                Chat(-100, "Channel fixture", "", "", kind = ChatKind.Channel, canSend = false),
                listOf(ChatPosition(false, 100, false)), lastMessageId = 31)))
        }
        lateinit var list: LazyListState
        compose.setContent {
            DefaultTheme {
                CompositionLocalProvider(LocalMediaViewModel provides media) {
                    list = fixtureList()
                    ConversationScreen(-100, vm, list)
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("channel_album_31", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val first = compose.onNodeWithTag("channel_album_item_30", useUnmergedTree = true)
        val second = compose.onNodeWithTag("channel_album_item_31", useUnmergedTree = true)
        compose.waitUntil(5000) { first.isDisplayed() && second.isDisplayed() }
        Assert.assertEquals(first.fetchSemanticsNode().boundsInRoot.top, second.fetchSemanticsNode().boundsInRoot.top, 1f)
        Assert.assertEquals(31L, anchor(list).first)
        compose.onNodeWithText("Album caption").assertIsDisplayed()
        Assert.assertTrue(media.state.value.authenticated)
        first.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick) { click -> Assert.assertTrue(click()) }
        compose.waitForIdle()
        compose.onNodeWithTag("media_viewer", useUnmergedTree = true).assertExists()
    }

    @Test fun incomingFollowsBottomButOnlyAnAcceptedSendFollowsFromOlderHistory() {
        historyFixture()
        lateinit var list: LazyListState
        compose.setContent { DefaultTheme {
            list = fixtureList()
            ConversationScreen(-100, vm, list)
        } }
        compose.onNodeWithText("History fixture 80").assertIsDisplayed()
        event(ChatUpdate.Upsert(message(81), isNew = true))
        waitForMessage(81)
        compose.waitUntil(5000) {
            list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 &&
                list.layoutInfo.visibleItemsInfo.any { it.index == 0 && it.key == 81L }
        }
        Assert.assertEquals(81L to 0, anchor(list))
        compose.runOnUiThread {
            for (id in 82L..85L) client.events.trySend(ChatUpdate.Upsert(message(id), isNew = true))
        }
        waitForMessage(85)
        compose.waitUntil(5000) { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 &&
            list.layoutInfo.visibleItemsInfo.any { it.index == 0 && it.key == 85L } }
        scrollViewport(list, .46f)
        val reading = anchor(list)
        Assert.assertNotEquals(85L, reading.first)
        event(ChatUpdate.Upsert(message(86), isNew = true))
        waitForMessage(86)
        Assert.assertEquals(reading, anchor(list))
        scrollViewport(list, -2f)
        Assert.assertEquals(86L to 0, anchor(list))
        event(ChatUpdate.Upsert(message(87), isNew = true))
        waitForMessage(87)
        compose.waitUntil(5000) { list.firstVisibleItemIndex == 0 &&
            list.layoutInfo.visibleItemsInfo.any { it.index == 0 && it.key == 87L } }
        scrollViewport(list, .46f)
        compose.runOnIdle { vm.send(-100, "Local send fixture") {} }
        compose.waitUntil(5000) { !list.isScrollInProgress && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 }
        Assert.assertEquals(100L to 0, anchor(list))
    }

    @Test fun persistedBookmarksAreIndependentAndRestoreAfterViewModelRecreation() {
        historyFixture()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "fixture_conversation_positions"
        val context = object : android.content.ContextWrapper(target) {
            override fun getSharedPreferences(ignored: String, mode: Int) = target.getSharedPreferences(name, mode)
        }
        target.deleteSharedPreferences(name)
        val account = AccountId(ProviderId("fixture"), "first")
        val other = AccountId(ProviderId("fixture"), "second")
        val expected = ConversationBookmark(25L, 17, false)
        try {
            ConversationBookmarks(context).apply {
                save(account, -100, expected)
                save(account, -200, ConversationBookmark(80, 0, true))
                save(other, -100, ConversationBookmark(65, 24, false))
            }
            Assert.assertTrue(context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).edit().commit())
            val savedFile = java.io.File(target.applicationInfo.dataDir, "shared_prefs/$name.xml")
            Assert.assertTrue(savedFile.readText().contains("25:17:false"))
            val reopened = ConversationBookmarks(context)
            Assert.assertEquals(expected, reopened.read(account, -100))
            Assert.assertEquals(ConversationBookmark(80, 0, true), reopened.read(account, -200))
            Assert.assertEquals(ConversationBookmark(65, 24, false), reopened.read(other, -100))
            compose.runOnUiThread {
                scope.cancel()
                client.older = (1L..29L).map(::message)
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                val source = SessionChatRepository(auth, client, DemoChatRepository(), scope)
                vm = ChatsViewModel(object : ChatRepository by source {
                    override val conversationAccount = MutableStateFlow<AccountId?>(account)
                }, bookmarks = reopened)
            }
            lateinit var list: LazyListState
            val chat = mutableLongStateOf(-100L)
            compose.setContent { DefaultTheme {
                key(chat.longValue) {
                    list = fixtureList()
                    ConversationScreen(chat.longValue, vm, list)
                }
            } }
            waitForMessage(25)
            compose.waitForIdle()
            Assert.assertEquals(25L to 17, anchor(list))
            compose.runOnIdle { chat.longValue = -200L }
            compose.waitUntil(5000) { vm.messages.value.any { it.chatId == -200L && it.id == 80L } }
            Assert.assertEquals(80L to 0, anchor(list))
            compose.runOnIdle { chat.longValue = -100L }
            waitForMessage(25)
            Assert.assertEquals(25L to 17, anchor(list))
        } finally {
            target.deleteSharedPreferences(name)
        }
    }

    @Test fun firstUnreadTakesPriorityAndReadReopenRestoresTheBookmark() {
        historyFixture(unread = 20, boundary = 59)
        compose.runOnIdle { client.older = (1L..58L).map(::message) }
        val showing = mutableStateOf(true)
        compose.runOnIdle { vm.scrollBookmarks[vm.status.value.session to -100L] = ConversationBookmark(78, 0, false) }
        lateinit var list: LazyListState
        compose.setContent { DefaultTheme {
            if (showing.value) {
                list = fixtureList()
                ConversationScreen(-100, vm, list)
            }
        } }
        compose.onNodeWithText("20 unread messages").assertIsDisplayed()
        compose.onNodeWithText("History fixture 60").assertIsDisplayed()
        scrollViewport(list, .46f)
        val reading = anchor(list)
        event(ChatUpdate.Unread(-100, 0, 80))
        compose.runOnIdle { showing.value = false }
        compose.waitForIdle()
        compose.runOnIdle { showing.value = true }
        compose.waitForIdle()
        Assert.assertEquals(reading, anchor(list))
    }

    @Test fun paginationAndRowRemeasureKeepTheAnchorAndReactionPausesFollow() {
        historyFixture()
        compose.runOnIdle {
            client.older = (10L..29L).map(::message)
            client.olderGate = CompletableDeferred()
        }
        lateinit var list: LazyListState
        compose.setContent { DefaultTheme {
            list = fixtureList()
            ConversationScreen(-100, vm, list)
        } }
        scrollViewport(list, .46f)
        val reading = anchor(list)
        compose.runOnIdle { vm.older(-100); client.olderGate!!.complete(Unit) }
        waitForMessage(10)
        Assert.assertEquals(reading, anchor(list))
        event(ChatUpdate.Upsert(message(80).copy(text = "Expanded fixture ".repeat(20))))
        Assert.assertEquals(reading, anchor(list))
        compose.onNodeWithText("↓ Latest messages").performClick()
        compose.waitUntil(5000) { list.firstVisibleItemIndex == 0 && !list.isScrollInProgress }
        compose.runOnIdle { client.reactionGate = CompletableDeferred(); vm.react(-100, 80, "👍") }
        compose.waitUntil(5000) { -100L in vm.reactingChats.value }
        event(ChatUpdate.Upsert(message(81), isNew = true))
        waitForMessage(81)
        Assert.assertEquals(80L, anchor(list).first)
        compose.runOnIdle { client.reactionGate!!.complete(Unit) }
        compose.waitForIdle()
        Assert.assertEquals(80L, anchor(list).first)
    }

    @Test fun keyboardAndComposerResizeKeepTheSameVisibleMessage() {
        historyFixture()
        lateinit var list: LazyListState
        var closeKeyboard: () -> Unit = {}
        compose.setContent { DefaultTheme {
            list = fixtureList()
            val keyboard = LocalSoftwareKeyboardController.current
            val focus = LocalFocusManager.current
            closeKeyboard = { focus.clearFocus(); keyboard?.hide() }
            ConversationScreen(-100, vm, list)
        } }
        scrollViewport(list, .46f)
        val reading = anchor(list)
        compose.onNodeWithTag("message_composer", useUnmergedTree = true).performTextInput("A retained fixture draft")
        compose.waitForIdle()
        Assert.assertEquals(reading.first, anchor(list).first)
        compose.runOnIdle { closeKeyboard() }
        compose.waitForIdle()
        Assert.assertEquals(reading.first, anchor(list).first)
    }
    @Test fun liveChatListContainsNoDemoAndLogoutRestoresAnExplicitDemoSource() {
        compose.setContent { DefaultTheme { ChatsScreen(vm, {}) } }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Telegram fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Alex Morgan").assertDoesNotExist()
        // ChatsScreen is rendered without the app header here, so the New chat control (now in the
        // header) is covered by RedesignUiTest and AppearanceNavigationUiTest instead.
        compose.onNodeWithText("Telegram fixture").assertIsDisplayed()
        compose.runOnUiThread { auth.state.value = AuthState(AuthStep.LoggingOut) }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Alex Morgan").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Telegram fixture").assertDoesNotExist()
    }
    @Test fun aDelayedSendResponseDoesNotEraseNewlyTypedText() {
        compose.runOnUiThread { client.sendGate = CompletableDeferred() }
        compose.setContent { DefaultTheme { ConversationScreen(-100, vm) } }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Remote fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("message_composer").performTextInput("First fixture")
        compose.onNodeWithContentDescription("Send message").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("message_composer").performTextInput(" retained")
        compose.runOnUiThread { client.sendGate!!.complete(Unit) }
        waitForMessage(20)
        compose.onNodeWithTag("message_composer").assertTextEquals("First fixture retained")
        compose.onNodeWithContentDescription("Sending message", substring = true).assertIsDisplayed()
    }
    @Test fun textSendAndNativeDeliveryUpdatesDriveBubbleStateAndFailureRetry() {
        compose.setContent { DefaultTheme { ConversationScreen(-100, vm) } }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Remote fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("message_composer").performTextInput("Synthetic send")
        compose.onNodeWithContentDescription("Send message").performSemanticsAction(SemanticsActions.OnClick)
        waitForMessage(20)
        compose.onNodeWithContentDescription("Sending message", substring = true).assertIsDisplayed()
        compose.runOnIdle { Assert.assertEquals(1, client.sendCount) }
        event(ChatUpdate.Upsert(Message(21, -100, "Synthetic send", "12:01", Delivery.Sent), 20))
        compose.onNodeWithContentDescription("Sent to Telegram", substring = true).assertIsDisplayed()
        event(ChatUpdate.ReadOutbox(-100, 21))
        compose.onNodeWithContentDescription(", Read", substring = true).assertIsDisplayed()
        event(ChatUpdate.Upsert(Message(30, -100, "Failed fixture", "12:02", Delivery.Failed, canRetry = true), 30))
        compose.runOnIdle { vm.retry(-100, 30) }
        waitForMessage(31)
        compose.runOnIdle { Assert.assertEquals(1, client.retryCount) }
    }
    @Test fun protectedMessagesDisableTextSelectionAndAuthChangeClearsTheComposer() {
        compose.setContent { DefaultTheme { ConversationScreen(-100, vm) } }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Remote fixture").fetchSemanticsNodes().isNotEmpty() }
        event(ChatUpdate.Protection(-100, true))
        val actions = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions) and hasAnyAncestor(hasTestTag("message_list")))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { actions.first { it.label == "Message Control" }.action() }
        compose.onNodeWithText("Select text").assertDoesNotExist()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("message_composer").performTextInput("Private fixture draft")
        compose.runOnUiThread { auth.state.value = AuthState(AuthStep.LoggingOut) }
        compose.waitForIdle()
        compose.onNodeWithTag("message_composer").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }
}

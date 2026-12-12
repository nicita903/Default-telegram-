package com.vector.messenger

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.AppearanceSettings
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.navigation.AppModule
import com.vector.messenger.navigation.VectorModuleMenu
import com.vector.messenger.navigation.menuBackdrop
import com.vector.messenger.navigation.rememberMenuMotion
import org.junit.Rule
import org.junit.Test
import org.junit.Before

class UnifiedSettingsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun waitForMainWindow() {
        compose.runOnUiThread { compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        compose.waitUntil(15_000) {
            runCatching { compose.onNodeWithContentDescription("Open navigation").fetchSemanticsNode() }.isSuccess
        }
    }

    @Test fun settingsBackRestoresTheMenuAndKeepsTheActiveModule() {
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Music").performClick()
        compose.onNodeWithText("Albums").performClick()
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Settings").assertDoesNotExist()
        compose.onNodeWithText("Ghost Mode").assertDoesNotExist()
        val storage = compose.onNodeWithTag("menu_settings_storage")
        storage.performScrollTo()
        val menu = compose.onNodeWithTag("module_menu")
        val before = menu.scrollPosition()
        storage.performClick()
        compose.onNodeWithText("Manage cache").assertIsDisplayed()
        compose.onNodeWithText("Manage cache").performClick()
        systemBack()
        compose.onNodeWithText("Manage cache").assertIsDisplayed()
        systemBack()
        storage.assertIsDisplayed()
        val restored = menu.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        org.junit.Assert.assertEquals(before.coerceAtMost(restored.maxValue()), restored.value(), 1f)
        compose.onNode(hasText("Music") and isSelected()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close navigation").performScrollTo().performClick()
        compose.onNodeWithTag("music_section:Albums").assertIsDisplayed()
    }

    @Test fun androidBackReturnsDirectlyToTheMenuFromSuccessiveCategories() {
        compose.onNodeWithContentDescription("Open navigation").performClick()
        for ((section, content) in listOf("sounds" to "Message sounds", "privacy" to "Ghost Mode")) {
            compose.onNodeWithTag("menu_settings_$section").performScrollTo().performClick()
            compose.onNodeWithText(content).assertIsDisplayed()
            systemBack()
            compose.onNodeWithTag("module_menu").assertIsDisplayed()
        }
    }

    private fun systemBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    @Test fun settingsSearchStaysAvailableFromSettings() {
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithTag("menu_settings_sounds").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Search settings").performClick()
        compose.onNodeWithText("Search settings…").performTextInput("ringback")
        compose.onNodeWithText("Call sound effects").performClick()
        compose.onNodeWithText("Ringtone volume").assertIsDisplayed()
    }

    @Test fun musicAndContactsUseTheSameInputAndPreserveGeneralState() {
        openSearch()
        compose.onNodeWithContentDescription("Search settings").assertDoesNotExist()
        val input = compose.onNodeWithTag("search_input")
        val before = input.fetchSemanticsNode().boundsInRoot
        input.performTextInput("unified-search-fixture")
        val music = compose.onNodeWithTag("search_music")
        music.performClick()
        music.assertIsSelected()
        compose.onNodeWithTag("music_results").assertIsDisplayed()
        compose.onNodeWithTag("compact_player_artwork").assertDoesNotExist()
        org.junit.Assert.assertEquals(before.left, input.fetchSemanticsNode().boundsInRoot.left, 1f)
        if (imeVisible()) systemBack()
        systemBack()
        input.assertTextEquals("unified-search-fixture")
        compose.onNodeWithTag("search_new_chat").performClick().assertIsSelected()
        compose.onNodeWithTag("search_results").assertIsDisplayed()
        compose.onNodeWithTag("search_contacts").assertDoesNotExist()
        compose.onNodeWithTag("search_new_chat").performClick().assertIsNotSelected()
        input.assertTextEquals("unified-search-fixture")
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText("Search anything…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNodeWithTag("chat_list").assertIsDisplayed()
    }

    @Test fun androidBackHidesTheKeyboardBeforeChangingSearchMode() {
        openSearch()
        compose.onNodeWithTag("search_music").performClick()
        val input = compose.onNodeWithTag("search_input")
        input.performClick().performTextInput("keyboard fixture")
        compose.waitUntil(5_000) { imeVisible() }
        systemBack()
        compose.waitUntil(5_000) { !imeVisible() }
        input.assertTextEquals("keyboard fixture")
        compose.onNodeWithTag("music_results").assertIsDisplayed()
        systemBack()
        compose.onNodeWithTag("search_results").assertIsDisplayed()
        systemBack()
        compose.onNodeWithTag("chat_list").assertIsDisplayed()
    }

    @Test fun newChatOpensTheSelectedContactConversation() {
        val search = androidx.lifecycle.ViewModelProvider(compose.activity)[com.vector.messenger.feature.search.SearchViewModel::class.java]
        val contact = search.chats.value.firstOrNull { it.isContact && it.unread == 0 && it.title.isNotBlank() }
        org.junit.Assume.assumeNotNull(contact)
        val title = requireNotNull(contact).title
        compose.onNodeWithContentDescription("New chat").assertDoesNotExist()
        openSearch()
        compose.onNodeWithTag("search_new_chat").performClick()
        compose.onNodeWithTag("search_results").performScrollToNode(hasText(title))
        compose.onNode(hasText(title) and hasClickAction()).performClick()
        compose.onNodeWithTag("search_layer").assertDoesNotExist()
        compose.onNodeWithTag("message_composer").assertIsDisplayed()
    }

    @Test fun telegramCreationOffersOnlySupportedActionsAndRequiresInput() {
        openSearch()
        compose.onNodeWithTag("search_handle").assertDoesNotExist()
        compose.onNodeWithTag("search_new_chat").performClick()
        val search = androidx.lifecycle.ViewModelProvider(compose.activity)[com.vector.messenger.feature.search.SearchViewModel::class.java]
        if (!search.status.value.live) {
            compose.onNodeWithTag("search_create").assertDoesNotExist()
            return
        }
        val creation = hasAnyAncestor(hasTestTag("search_create"))
        for ((action, field) in listOf("Contact" to "Phone number with country code",
            "Group" to "Find members", "Channel" to "Channel name")) {
            compose.onNode(hasText(action) and hasClickAction() and creation).performClick()
            compose.onNodeWithContentDescription(field).assertIsDisplayed()
            compose.onNodeWithTag("creation_submit").assertIsNotEnabled()
            if (action == "Contact") compose.onNodeWithContentDescription("Last name (optional)").assertIsDisplayed()
            if (action == "Group") {
                compose.onNodeWithText("Choose photo").assertIsDisplayed()
                val candidate = search.chats.value.firstOrNull { it.isContact && it.userId != null &&
                    it.userId != search.telegramContacts?.ownUser && it.title.isNotBlank() }
                if (candidate != null) {
                    compose.onNodeWithTag("creation_form").performScrollToNode(hasText(candidate.title))
                    compose.onNode(hasText(candidate.title) and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
                    compose.onNodeWithTag("group_member_chips").assertIsDisplayed()
                    compose.onNodeWithContentDescription("Remove ${candidate.title}").performClick()
                    compose.onNodeWithTag("group_member_chips").assertDoesNotExist()
                }
            }
            if (action == "Channel") {
                compose.onNodeWithText("Public channel").performClick()
                compose.onNodeWithContentDescription("Public username").assertIsDisplayed()
            }
            systemBack()
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        }
        compose.onNodeWithText("Secret chat").assertDoesNotExist()
    }

    private fun openSearch() {
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Search").performClick()
        compose.onNodeWithTag("search_input").assertIsDisplayed()
    }

    private fun imeVisible() = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true

    @Test fun pullFromTheTopOpensSearchAndUpwardExitReturnsToChats() {
        val settings = androidx.lifecycle.ViewModelProvider(compose.activity)[com.vector.messenger.feature.PreferencesViewModel::class.java]
        val appearance = settings.appearance.value
        org.junit.Assume.assumeTrue(appearance.pullSearch && appearance.dismissSearch)
        val list = compose.onNodeWithTag("chat_list")
        val header = compose.onNodeWithTag("header_gesture_surface")
        val headerBefore = header.fetchSemanticsNode().boundsInRoot
        val listBefore = list.fetchSemanticsNode().boundsInRoot
        val threshold = with(compose.density) { appearance.pullDistance.dp.toPx() }
        list.performTouchInput {
            val start = androidx.compose.ui.geometry.Offset(center.x, height * .20f)
            swipe(start, start + androidx.compose.ui.geometry.Offset(0f, threshold * 1.35f), 85)
        }
        compose.onNodeWithTag("search_input").assertDoesNotExist()
        list.performTouchInput {
            val start = androidx.compose.ui.geometry.Offset(center.x, height * .20f)
            down(start)
            moveBy(androidx.compose.ui.geometry.Offset(0f, threshold * 1.45f))
        }
        compose.onNodeWithTag("search_pull_icon").assertIsDisplayed()
        org.junit.Assert.assertEquals(headerBefore, header.fetchSemanticsNode().boundsInRoot)
        org.junit.Assert.assertTrue(list.fetchSemanticsNode().boundsInRoot.top > listBefore.top)
        compose.onNodeWithTag("search_input").assertDoesNotExist()
        Thread.sleep(210)
        list.performTouchInput { up() }
        compose.waitUntil(5_000) { compose.onNodeWithTag("search_input").isDisplayed() }
        compose.onNodeWithTag("search_pull_icon").assertDoesNotExist()
        compose.onNodeWithTag("search_exit").performTouchInput {
            swipe(center, center + androidx.compose.ui.geometry.Offset(0f, -threshold * 2.5f), 350)
        }
        list.assertIsDisplayed()
    }
}

class UnifiedMenuScrollingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pinnedChatsMoveAboveUnpinnedRowsWithoutChangingRowHeight() {
        val first = com.vector.core.Chat(1, "First fixture", "•", "12:04", order = 300)
        val second = com.vector.core.Chat(2, "Second fixture", "Preview", "12:03", pinned = true, order = 200)
        val third = com.vector.core.Chat(3, "Third fixture", "Preview", "12:02", order = 100)
        val rows = kotlinx.coroutines.flow.MutableStateFlow(listOf(first, second, third))
        val repository = object : com.vector.core.ChatRepository by com.vector.core.demo.DemoChatRepository() {
            override val chats = rows
        }
        compose.setContent {
            val viewModel = androidx.compose.runtime.remember { com.vector.messenger.feature.ChatsViewModel(repository) }
            DefaultTheme { com.vector.messenger.feature.ChatsScreen(viewModel, {}) }
        }
        compose.waitUntil(5_000) { compose.onNodeWithText(first.title).isDisplayed() }
        fun row(title: String) = compose.onNode(hasText(title) and hasClickAction()).fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(row(second.title).top < row(first.title).top)
        org.junit.Assert.assertEquals(row(first.title).height, row(second.title).height, 1f)
        compose.onNodeWithText("•").assertIsDisplayed()
        compose.runOnIdle { rows.value = listOf(first, second.copy(pinned = false), third) }
        compose.waitUntil(5_000) { row(first.title).top < row(second.title).top }
        compose.onNodeWithContentDescription("Pinned conversation").assertDoesNotExist()
    }

    @Test fun switchingToContactDiscoveryAndBackRestoresGeneralResultScroll() {
        val repository = object : com.vector.core.ChatRepository by com.vector.core.demo.DemoChatRepository() {
            override val chats = kotlinx.coroutines.flow.MutableStateFlow((1L..60L).map {
                com.vector.core.Chat(it, "Fixture contact $it", "Fixture preview", "12:00")
            } + listOf(
                com.vector.core.Chat(61, "Fixture group", "", "", kind = com.vector.core.ChatKind.Group),
                com.vector.core.Chat(62, "Fixture channel", "", "", kind = com.vector.core.ChatKind.Channel),
            ))
            override val messages = kotlinx.coroutines.flow.MutableStateFlow(emptyList<com.vector.core.Message>())
        }
        compose.setContent {
            val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
            val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
            val search = androidx.compose.runtime.remember {
                com.vector.messenger.feature.search.SearchViewModel(
                    androidx.lifecycle.SavedStateHandle(mapOf("chatQuery" to "Fixture")), repository,
                    com.vector.messenger.feature.search.MusicLibraryRepository(context, coroutineScope))
            }
            val mode = androidx.compose.runtime.remember { mutableStateOf(com.vector.messenger.feature.search.SearchScope.Chats) }
            DefaultTheme {
                com.vector.messenger.feature.search.SearchOverlay(
                    true, true, search, mode.value, { mode.value = it }, {}, {})
            }
        }
        compose.onNodeWithTag("search_results").performScrollToIndex(24)
        val row = compose.onNodeWithText("Fixture contact 25")
        val position = row.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("search_new_chat").performClick()
        compose.onNodeWithTag("search_results").assertIsDisplayed()
        compose.onNodeWithTag("search_new_chat").performClick()
        org.junit.Assert.assertEquals(position, row.fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithTag("search_input").assertTextEquals("Fixture")
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText("Fixture contact 1").assertIsDisplayed()
        val filters = listOf("All", "People", "Groups", "Messages").map {
            compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        filters.forEach {
            org.junit.Assert.assertEquals(filters.first().width, it.width, 1f)
            org.junit.Assert.assertEquals(filters.first().height, it.height, 1f)
        }
        filters.zipWithNext().map { (left, right) -> right.left - left.right }.let { gaps ->
            gaps.forEach { org.junit.Assert.assertEquals(gaps.first(), it, 1f) }
        }
        compose.onNodeWithText("Conversations").assertDoesNotExist()
        compose.onNodeWithText("Groups").performClick().assertIsSelected()
        compose.onNodeWithText("Fixture group").assertIsDisplayed()
        compose.onNodeWithText("Fixture contact 1").assertDoesNotExist()
        compose.onNodeWithText("Fixture channel").assertDoesNotExist()
    }

    @Test fun seekingHoldsTheRequestedPositionWhilePlaybackCatchesUp() {
        val position = androidx.compose.runtime.mutableLongStateOf(0L)
        var target = 0f
        var ticks = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalAppearance provides AppearanceSettings(haptics = false),
                androidx.compose.ui.platform.LocalHapticFeedback provides object : androidx.compose.ui.hapticfeedback.HapticFeedback {
                    override fun performHapticFeedback(hapticFeedbackType: androidx.compose.ui.hapticfeedback.HapticFeedbackType) {
                        ticks++
                    }
                },
            ) {
                DefaultTheme {
                    com.vector.messenger.feature.music.PlayerSeekControl(position.longValue, 180_000L, true) { target = it }
                }
            }
        }
        val slider = compose.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.SetProgress))
        slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(.5f) }
        compose.runOnIdle {
            org.junit.Assert.assertEquals(.5f, target, .02f)
            org.junit.Assert.assertEquals(0, ticks)
        }
        val visible = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        org.junit.Assert.assertEquals(.5f, visible, .02f)
        compose.runOnIdle { position.longValue = 90_000L }
        compose.onNodeWithText("1:30").assertIsDisplayed()
    }

    @Test fun reducedMotionOpensWithoutTravellingAcrossTheScreen() {
        val open = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides AppearanceSettings(reducedMotion = true)) {
                DefaultTheme { VectorModuleMenu(open.value, AppModule.Chats, { open.value = false }, {}) }
            }
        }
        val width = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { open.value = true }
            compose.mainClock.advanceTimeBy(48)
            org.junit.Assert.assertEquals(width,
                compose.onNodeWithTag("module_menu_panel").fetchSemanticsNode().boundsInRoot.right, 1f)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun interruptedCloseReturnsToAnInteractiveMenu() {
        val open = mutableStateOf(true)
        compose.setContent {
            DefaultTheme { SpatialMenuFixture(open.value) { open.value = false } }
        }
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { open.value = false }
            compose.mainClock.advanceTimeBy(96)
            compose.runOnIdle { open.value = true }
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithTag("module_menu").assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun horizontalDragCanReverseSnapBackAndDismiss() {
        val open = mutableStateOf(true)
        compose.setContent {
            DefaultTheme { SpatialMenuFixture(open.value) { open.value = false } }
        }
        val panel = compose.onNodeWithTag("module_menu_panel")
        val foreground = compose.onNodeWithTag("spatial_foreground")
        val stationaryLeft = foreground.fetchSemanticsNode().boundsInRoot.left
        panel.performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(-width * .20f, 0f), 120)
        }
        org.junit.Assert.assertTrue(foreground.fetchSemanticsNode().boundsInRoot.left < stationaryLeft)
        panel.performTouchInput {
            moveBy(androidx.compose.ui.geometry.Offset(width * .15f, 0f), 120)
            advanceEventTime(120)
            up()
        }
        org.junit.Assert.assertEquals(stationaryLeft, foreground.fetchSemanticsNode().boundsInRoot.left, 1f)
        panel.performTouchInput { swipeLeft() }
        panel.assertDoesNotExist()
    }

    @Test fun moduleMovesRightAndReturnsOverTheStationaryMenu() {
        val open = mutableStateOf(false)
        compose.setContent {
            DefaultTheme {
                SpatialMenuFixture(open.value) { open.value = false }
            }
        }
        val panel = compose.onNodeWithTag("module_menu_panel")
        val foreground = compose.onNodeWithTag("spatial_foreground")
        val screenWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { open.value = true }
            compose.mainClock.advanceTimeBy(96)
            org.junit.Assert.assertTrue(foreground.fetchSemanticsNode().boundsInRoot.left in 1f..<screenWidth)
            compose.mainClock.advanceTimeBy(500)
            org.junit.Assert.assertEquals(screenWidth, panel.fetchSemanticsNode().boundsInRoot.right, 1f)
            foreground.assertIsNotDisplayed()

            compose.runOnIdle { open.value = false }
            compose.mainClock.advanceTimeBy(96)
            org.junit.Assert.assertTrue(foreground.fetchSemanticsNode().boundsInRoot.left in 1f..<screenWidth)
            compose.mainClock.advanceTimeBy(500)
            panel.assertDoesNotExist()
            foreground.assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun smallViewportRestoresScrolledTilesAfterClosing() {
        val open = mutableStateOf(true)
        var destination: String? = null
        compose.setContent {
            DefaultTheme {
                Box(Modifier.fillMaxWidth().height(440.dp)) {
                    VectorModuleMenu(open.value, AppModule.Downloads, { open.value = false }, {},
                        onSettings = { destination = it; open.value = false })
                }
            }
        }
        val storage = compose.onNodeWithTag("menu_settings_storage")
        storage.assertIsNotDisplayed()
        compose.onNodeWithTag("module_menu").performTouchInput { swipeUp() }
        storage.performScrollTo().assertIsDisplayed()
        val menu = compose.onNodeWithTag("module_menu")
        val position = menu.scrollPosition()
        org.junit.Assert.assertTrue(position > 0f)
        storage.performClick()
        compose.runOnIdle {
            org.junit.Assert.assertEquals("storage", destination)
            open.value = true
        }
        storage.assertIsDisplayed()
        org.junit.Assert.assertEquals(position, menu.scrollPosition(), 1f)
    }
}

@androidx.compose.runtime.Composable
private fun SpatialMenuFixture(open: Boolean, close: () -> Unit) {
    val motion = rememberMenuMotion(open)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().menuBackdrop(motion).testTag("spatial_foreground"))
        VectorModuleMenu(open, AppModule.Chats, close, {}, motion = motion, modifier = Modifier.zIndex(-1f))
    }
}

private fun SemanticsNodeInteraction.scrollPosition() =
    fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

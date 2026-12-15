package com.vector.messenger

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.vector.core.*
import com.vector.core.auth.*
import com.vector.core.media.*
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.media.MediaViewModel
import com.vector.messenger.feature.profile.ContactCategoryState
import com.vector.messenger.feature.profile.ContactProfileContent
import com.vector.messenger.feature.profile.ContactProfileState
import com.vector.messenger.telegram.ContactDetails
import com.vector.messenger.telegram.SharedCategory
import com.vector.messenger.telegram.SharedEntry
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ContactProfileRefinementUiTest {
    @get:Rule val compose = createComposeRule()
    private val details = mutableStateOf(ContactDetails(1, "Fixture Contact", 2, "fixture_handle",
        "A fixture bio", "12025550123"))
    private var returned = false
    private var paginated = false
    private val scrolls = List(SharedCategory.entries.size) { LazyListState() }

    @Test fun headerOwnsNoHorizontalPagingAndStaysStillDuringAContentDrag() {
        open()
        val name = compose.onNodeWithText("Fixture Contact")
        val original = name.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("contact_profile_header").performTouchInput { swipeLeft() }
        compose.onNodeWithText("All").assertIsSelected()
        val pager = compose.onNodeWithTag("contact_profile_pager")
        compose.mainClock.autoAdvance = false
        try {
            pager.performTouchInput {
                down(Offset(width * .86f, height * .5f))
                moveTo(Offset(width * .42f, height * .5f), delayMillis = 180)
            }
            compose.mainClock.advanceTimeBy(32)
            assertEquals(original, name.fetchSemanticsNode().boundsInRoot)
            pager.performTouchInput {
                moveTo(Offset(width * .10f, height * .5f), delayMillis = 60)
                up()
            }
        } finally { compose.mainClock.autoAdvance = true }
        compose.onNodeWithText("Media").assertIsSelected()
        assertEquals(original, name.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun verticalScrollPinsTabsAndCategoryListsRestoreTheirPositions() {
        open()
        val tabs = compose.onNodeWithTag("contact_profile_categories")
        val initialTop = tabs.fetchSemanticsNode().boundsInRoot.top
        val pager = compose.onNodeWithTag("contact_profile_pager")
        pager.performTouchInput { swipeUp() }
        val pinnedTop = tabs.fetchSemanticsNode().boundsInRoot.top
        assertTrue(pinnedTop < initialTop)
        compose.onNodeWithText("Media").performClick().assertIsSelected()
        val media = compose.onNodeWithTag("contact_profile_page_Media")
        media.performScrollToIndex(8)
        compose.runOnIdle { assertTrue(paginated) }
        val list = scrolls[SharedCategory.Media.ordinal]
        val position = compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
        compose.onNodeWithText("Circles").performClick().assertIsSelected()
        compose.onNodeWithText("Media").performClick().assertIsSelected()
        assertEquals(position, compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset })
        assertEquals(pinnedTop, tabs.fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun labeledActionsAndOverviewTitlesWork() {
        open()
        compose.onNodeWithText("Message").assertDoesNotExist()
        compose.onNodeWithText("Mute").assertHasClickAction()
        compose.onNodeWithContentDescription("Mute notifications").performClick()
        compose.onNodeWithContentDescription("Unmute notifications").assertExists()
        compose.onNodeWithContentDescription("Copy username").assertHasClickAction()
        val overview = compose.onNodeWithTag("contact_profile_page_All")
        overview.performScrollToNode(hasText("MEDIA"))
        compose.onNodeWithText("View All →").assertDoesNotExist()
        compose.onNodeWithText("MEDIA").assertHasClickAction().performClick()
        compose.onNodeWithText("Media").assertIsSelected()
    }

    @Test fun portraitStaysAnchoredWhileTheSheetCollapsesAndExpands() {
        details.value = details.value.copy(photo = com.vector.core.profile.ProfilePhoto(42))
        open()
        val portrait = compose.onNodeWithTag("profile_portrait")
        val initial = portrait.fetchSemanticsNode().boundsInRoot
        val surface = compose.onNodeWithTag("contact_profile")
        val screen = surface.fetchSemanticsNode().boundsInRoot
        val card = compose.onNodeWithTag("profile_card").fetchSemanticsNode().boundsInRoot
        val visibleHeight = card.top - screen.top
        assertTrue(visibleHeight > 0f && visibleHeight < screen.height * .45f)
        assertTrue(compose.onNodeWithText("Fixture Contact").fetchSemanticsNode().boundsInRoot.top >= card.top)
        compose.onNodeWithTag("profile_compact").assertDoesNotExist()
        surface.performTouchInput { swipeUp() }
        compose.onNodeWithTag("profile_compact").assertIsDisplayed()
        assertEquals(initial, portrait.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription("Contact actions").assertIsDisplayed()
        surface.performTouchInput { swipeDown() }
        surface.performTouchInput { swipeDown() }
        compose.onNodeWithTag("profile_compact").assertDoesNotExist()
        assertEquals(initial.top, portrait.fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun pinchingChangesMediaRows() {
        open()
        compose.onNodeWithText("Media").performClick()
        val media = compose.onNodeWithTag("contact_profile_page_Media")
        media.performTouchInput {
            down(0, Offset(width * .2f, center.y))
            down(1, Offset(width * .8f, center.y))
            updatePointerTo(0, Offset(width * .35f, center.y))
            updatePointerTo(1, Offset(width * .65f, center.y))
            move()
            up(1)
            up(0)
        }
        compose.runOnIdle { assertEquals(6, scrolls[SharedCategory.Media.ordinal].layoutInfo.totalItemsCount) }
    }

    @Test fun circleTitleOpensGridAndSpreadingFingersEnlargesCircles() {
        open()
        val overview = compose.onNodeWithTag("contact_profile_page_All")
        overview.performScrollToNode(hasText("VIDEO CIRCLES"))
        compose.onNodeWithText("VIDEO CIRCLES").performClick()
        compose.onNodeWithText("Circles").assertIsSelected()
        compose.onNodeWithTag("contact_profile_page_Circles").performTouchInput {
            down(0, Offset(width * .35f, center.y))
            down(1, Offset(width * .65f, center.y))
            updatePointerTo(0, Offset(width * .2f, center.y))
            updatePointerTo(1, Offset(width * .8f, center.y))
            move()
            up(1)
            up(0)
        }
        compose.runOnIdle { assertEquals(16, scrolls[SharedCategory.Circles.ordinal].layoutInfo.totalItemsCount) }
    }

    @Test fun directoryDetailsAreNotShownInChat() {
        details.value = details.value.copy(birthday = "9 May", registration = "March 2020")
        open()
        compose.onNodeWithText("Posts").assertDoesNotExist()
        compose.onNodeWithText("User ID").assertDoesNotExist()
        compose.onNodeWithText("9 May").assertDoesNotExist()
        compose.onNodeWithText("March 2020").assertDoesNotExist()
    }

    @Test fun contactDirectoryIncludesKnownAccountFields() {
        details.value = details.value.copy(birthday = "9 May", registration = "March 2020")
        open(directory = true)
        compose.onNodeWithText("User ID").assertExists()
        compose.onNodeWithText("9 May").assertExists()
        compose.onNodeWithText("March 2020").assertExists()
        compose.onNodeWithTag("contact_profile_pager").assertDoesNotExist()
        compose.onNodeWithText("Media").assertDoesNotExist()
        compose.onNodeWithContentDescription("Message").performClick()
        compose.runOnIdle { assertTrue(returned) }
    }

    @Test fun pullExpandsTheSameBannerAndKeepsItsTopFixed() {
        details.value = details.value.copy(photo = com.vector.core.profile.ProfilePhoto(42))
        open()
        val portrait = compose.onNodeWithTag("profile_portrait")
        val bounds = portrait.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("contact_profile").performTouchInput {
            swipe(Offset(width * .5f, height * .21f), Offset(width * .5f, height * .84f), 400)
        }
        compose.waitForIdle()
        val expanded = portrait.fetchSemanticsNode().boundsInRoot
        assertEquals(bounds.top, expanded.top, 1f)
        assertTrue(expanded.height > bounds.height)
        if (expanded.width <= compose.onNodeWithTag("contact_profile").fetchSemanticsNode().boundsInRoot.height * .75f) {
            assertEquals(expanded.width, expanded.height, 1f)
        }
    }

    @Test fun onlyASeparateDownwardSwipeFromFullSizeClosesContact() {
        details.value = details.value.copy(photo = com.vector.core.profile.ProfilePhoto(42))
        open()
        val surface = compose.onNodeWithTag("contact_profile")
        fun pull() = surface.performTouchInput {
            swipe(Offset(width * .5f, height * .21f), Offset(width * .5f, height * .84f), 400)
        }
        pull()
        compose.runOnIdle { assertFalse(returned) }
        surface.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertFalse(returned) }
        pull()
        compose.runOnIdle { assertTrue(returned) }
    }

    private fun open(directory: Boolean = false) {
        val pages = SharedCategory.entries.filterNot { it == SharedCategory.All }.associateWith { category ->
            val entries = if (category in listOf(SharedCategory.Media, SharedCategory.Circles)) List(30) { index ->
                val type = if (category == SharedCategory.Media) MediaKind.Photo else MediaKind.VideoNote
                SharedEntry(Message(index + 1L, 1, "", "12:00", Delivery.Received,
                    media = TelegramMedia(type, MediaFile(index + 1), "Fixture photo", "image/jpeg")))
            } else emptyList()
            ContactCategoryState(entries, loaded = true, more = category == SharedCategory.Media)
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val media = remember { MediaViewModel(MediaRepository(FixtureAuth(), FixtureFiles(), scope)) }
            val presence = remember { mutableStateOf(ConversationSubtitle("online", online = true)) }
            DefaultTheme {
                ContactProfileContent(1, ContactProfileState(chat = 1, details = details.value, pages = pages),
                    presence, media, Color.Black, onClose = { returned = true }, onSearch = {},
                    onMute = { details.value = details.value.copy(muted = !details.value.muted) },
                    onRefresh = {}, onLoad = { category, _ -> if (category == SharedCategory.Media) paginated = true },
                    listStates = scrolls, directory = directory)
            }
        }
    }

    private class FixtureAuth : AuthenticationRepository {
        override val state = MutableStateFlow(AuthState(AuthStep.Ready))
        override fun start() = Unit
        override suspend fun submit(action: AuthAction) = Unit
    }

    private class FixtureFiles : TelegramFileClient {
        override val updates = MutableSharedFlow<MediaEvent>()
        override suspend fun downloads(offset: String) = DownloadPage(emptyList(), "")
        override suspend fun start(item: MediaItem, managed: Boolean, priority: Int) = item.media.file
        override suspend fun pause(id: Int, managed: Boolean) = Unit
        override suspend fun remove(id: Int) = Unit
        override suspend fun validate(file: MediaFile) = file
        override suspend fun exportFile(item: MediaItem): MediaFile? = null
    }
}

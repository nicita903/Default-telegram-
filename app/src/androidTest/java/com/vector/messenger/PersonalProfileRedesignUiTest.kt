package com.vector.messenger

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.profile.*
import com.vector.messenger.telegram.TelegramPost
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PersonalProfileRedesignUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun personalHeaderUsesIconActionsAndHidesMissingFields() {
        val actions = mutableListOf<String>()
        val profile = identity("Alice").copy(username = "alice_fixture")
        compose.setContent {
            DefaultTheme {
                PersonalProfileHeader(profile, true, changePhoto = { actions += "photo" }, edit = { actions += "edit" },
                    share = { actions += "share" }, create = { actions += "post" })
            }
        }
        compose.onNodeWithText("Alice").assertIsDisplayed()
        compose.onNodeWithText("@alice_fixture").assertIsDisplayed()
        compose.onNodeWithContentDescription("Copy username").assertHasClickAction()
        compose.onNodeWithContentDescription("Copy phone number").assertDoesNotExist()
        for (label in listOf("Change profile photo", "Edit profile", "Share profile", "Create post")) {
            compose.onNodeWithText(label).assertDoesNotExist()
            compose.onNodeWithContentDescription(label).performClick()
        }
        compose.runOnIdle { assertEquals(listOf("photo", "edit", "share", "post"), actions) }
    }

    @Test fun gridPagesIncrementallyAndOpensTheRequestedStory() {
        var loads = 0
        var selected = 0
        val stories = List(28) { index -> post(index + 1) }
        compose.setContent {
            DefaultTheme {
                PersonalPostsGrid("fixture", stories, true, false, null, true, { loads++ }, {},
                    { selected = it.id }, { null }) { PersonalProfileHeader(identity("Alice"), false) }
            }
        }
        compose.onNodeWithTag("personal_profile_grid").performScrollToIndex(26)
        compose.waitUntil(5_000) { loads > 0 }
        compose.onNodeWithText("Fixture post 27").performClick()
        compose.runOnIdle { assertEquals(27, selected) }
        compose.onNodeWithText("Load more").assertDoesNotExist()
    }

    @Test fun providerPagerSwipesAndKeepsProviderActionsSeparate() {
        val telegram = identity("Alice")
        val signal = identity("Bob").copy(key = ProfileIdentityKey("signal", "Bob"))
        var selected by mutableStateOf(telegram.key.saveKey)
        compose.setContent {
            DefaultTheme {
                ProfileIdentityPager(listOf(telegram, signal), selected, { selected = it.saveKey }) { owner ->
                    PersonalProfileHeader(owner, true, edit = if (owner == telegram) ({}) else null)
                }
            }
        }
        compose.onNodeWithText("Alice").assertIsDisplayed()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onNodeWithText("Bob").assertIsDisplayed()
        compose.onNodeWithContentDescription("Edit profile").assertDoesNotExist()
        compose.runOnIdle { assertEquals(signal.key.saveKey, selected) }
        compose.onNodeWithContentDescription("telegram: Alice").performClick()
        compose.onNodeWithContentDescription("Edit profile").assertIsDisplayed()
        compose.runOnIdle { assertEquals(telegram.key.saveKey, selected) }
    }

    @Test fun accountPagerRestoresTheGridForTheOriginalIdentity() {
        val profiles = listOf(identity("Alice"), identity("Bob"))
        var selected by mutableStateOf(profiles.first().key.saveKey)
        compose.setContent {
            DefaultTheme {
                ProfileIdentityPager(profiles, selected, { selected = it.saveKey }) { owner ->
                    PersonalPostsGrid(owner.key.saveKey, List(30) { post(it + 1) }, true, false, null, false,
                        {}, {}, {}, { null }) { PersonalProfileHeader(owner, true) }
                }
            }
        }
        compose.onNodeWithTag("personal_profile_grid").performScrollToIndex(14)
        val expected = compose.onNodeWithText("Fixture post 13").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("telegram: Bob").performClick()
        compose.onNodeWithText("Bob").assertIsDisplayed()
        compose.onNodeWithContentDescription("telegram: Alice").performClick()
        assertEquals(expected, compose.onNodeWithText("Fixture post 13").fetchSemanticsNode().boundsInRoot)
    }

    private fun identity(name: String) = ProfileIdentity(ProfileIdentityKey("telegram", name), name, null,
        null, null, ProfileCapabilities(emptySet(), emptySet()))

    private fun post(id: Int) = TelegramPost(id, 1, 0, "Fixture post $id", null, null, false, 1, 1,
        canDelete = false, canRemove = false, posted = true, pending = false, protected = false)
}

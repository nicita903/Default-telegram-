package com.vector.messenger

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.DefaultHeader
import com.vector.messenger.feature.GhostShortcut
import com.vector.messenger.feature.GhostMenuRow
import com.vector.messenger.feature.GhostQuickSettings
import com.vector.messenger.feature.ChatMenuEntry
import com.vector.messenger.feature.ConversationQuickActions
import com.vector.messenger.design.MaterialSymbols
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.vector.core.ghost.*
import com.vector.core.identity.AccountId
import com.vector.core.identity.ProviderId
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.AppearanceSettings
import com.vector.messenger.feature.AppTheme
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.SelectiveGhostScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Isolated fixtures never change live provider privacy. */
class SelectiveGhostUiTest {
    @get:Rule val compose = createComposeRule()

    private val account = AccountId(ProviderId("fixture"), "1")
    private val people = listOf(GhostContact(10, "Fixture A", "fixture_a"), GhostContact(11, "Fixture B", "fixture_b"))
    private val initial = GhostState(authenticated = true, initialized = true, accountId = account, contacts = people,
        privacyCapabilities = setOf(PrivacyCapability.Typing, PrivacyCapability.ReadReporting, PrivacyCapability.LastSeenAndOnline,
            PrivacyCapability.StoryViewReporting, PrivacyCapability.MediaConsumptionReporting),
        capabilitySupport = mapOf(PrivacyCapability.StoryViewReporting to PrivacySupport.Unverified,
            PrivacyCapability.MediaConsumptionReporting to PrivacySupport.Unsupported))

    private fun screen(state: MutableState<GhostState>, theme: AppTheme = AppTheme.Dark,
        apply: () -> Unit = {}, keep: () -> Unit = {}, restore: () -> Unit = {},
        selection: (Set<Long>) -> Unit = {}, contact: (Long, PrivacyCapability, Boolean?) -> Unit = { _, _, _ -> },
        online: (Long, Boolean?) -> Unit = { _, _ -> }, local: (GhostPolicyScope, PrivacyCapability, Boolean?) -> Unit = { _, _, _ -> }) {
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides AppearanceSettings(theme = theme, reducedMotion = true)) {
                DefaultTheme {
                    SelectiveGhostScreen(state.value,
                        enabled = { state.value = state.value.copy(globalEnabled = it) },
                        selectContacts = { ids ->
                            selection(ids)
                            state.value = state.value.copy(saved = state.value.saved.copy(contacts =
                                state.value.saved.contacts + ids.associateWith { ContactPrivacy() }))
                        },
                        remove = { state.value = state.value.copy(saved = state.value.saved.copy(contacts = state.value.saved.contacts - it)) },
                        contactPolicy = contact, refresh = {}, applyPrivacy = apply, keepCurrent = keep,
                        onlineScope = { _, _ -> }, onlineContact = online, restore = restore, localPolicy = local)
                }
            }
        }
    }

    private fun scrollTo(text: String) {
        compose.onNodeWithTag("privacy_scroll").performScrollToNode(hasText(text))
    }

    @Test fun narrowConversationMenuWrapsAndDispatchesEveryAction() {
        val labels = listOf("Profile", "Search", "Media", "Mute")
        val tapped = mutableListOf<String>()
        compose.setContent {
            DefaultTheme {
                Box(Modifier.width(240.dp)) {
                    ConversationQuickActions(labels.map { label ->
                        ChatMenuEntry(label, MaterialSymbols.Search) { tapped.add(label) }
                    }, enabled = true)
                }
            }
        }
        val first = compose.onNodeWithText("Profile").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText("Media").fetchSemanticsNode().boundsInRoot
        assertTrue(second.top >= first.bottom)
        labels.forEach { compose.onNodeWithText(it).assertIsDisplayed().performClick() }
        compose.runOnIdle { assertEquals(labels, tapped) }
    }

    @Test fun quickSettingsExpandWithoutTogglingAndUseContactValues() {
        val state = initial.copy(globalEnabled = false, configuredSuppression = setOf(PrivacyCapability.Typing),
            contactPolicies = mapOf(10L to GhostPolicy(typing = false, readReporting = true, contactEnabled = true)))
        var change: Pair<PrivacyCapability, Boolean>? = null
        var mode: GhostReadMode? = null
        compose.setContent {
            DefaultTheme {
                androidx.compose.foundation.layout.Column {
                    GhostMenuRow(true, true, { fail("Unexpected toggle") }) {
                        GhostQuickSettings(state, 10L, true, { feature, hide -> change = feature to hide }, { mode = it })
                    }
                }
            }
        }
        val expand = compose.onNodeWithTag("ghost_quick_expand")
        compose.onNodeWithText("Hide typing").assertDoesNotExist()
        expand.performClick()
        compose.onNodeWithText("Hide recording").assertDoesNotExist()
        compose.onNodeWithText("Hide typing").assertIsOff().performClick()
        compose.onNodeWithText("Hide read receipts").assertIsOn()
        compose.onNodeWithText("Manually").performClick()
        compose.runOnIdle {
            assertEquals(PrivacyCapability.Typing to true, change)
            assertEquals(GhostReadMode.Manually, mode)
        }
        expand.performClick()
        compose.onNodeWithText("Hide typing").assertDoesNotExist()
        compose.onNodeWithTag("ghost_contact_switch").assertIsOn()
    }

    @Test fun rowOpensSettingsAndOnlyTheSwitchChangesTheContact() {
        var active by mutableStateOf(false)
        compose.setContent {
            DefaultTheme {
                androidx.compose.foundation.layout.Column {
                    GhostMenuRow(active, true, { active = it }) {
                        androidx.compose.material3.Text("Contact controls")
                    }
                }
            }
        }
        compose.onNodeWithText("Ghost Mode").performClick()
        compose.onNodeWithText("Contact controls").assertIsDisplayed()
        compose.onNodeWithTag("ghost_contact_switch").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("This contact only").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Contact controls").assertDoesNotExist()
        compose.onNodeWithTag("ghost_contact_switch").assertIsOn()
    }

    @Test fun shortcutHoldDoesNotToggle() {
        var active by mutableStateOf(false)
        var opens = 0
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides AppearanceSettings(haptics = false)) {
                DefaultTheme { GhostShortcut(active, true, { active = !active }, { opens++ }) }
            }
        }
        val shortcut = compose.onNodeWithTag("ghost_shortcut")
        shortcut.performTouchInput { longClick() }
        shortcut.assertIsOff()
        shortcut.performTouchInput { click() }
        shortcut.assertIsOn()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test fun compactChatKeepsAllThreeHeaderTargets() {
        compose.setContent {
            DefaultTheme {
                Box(Modifier.width(320.dp)) {
                    DefaultHeader(
                        title = "A long conversation name", subtitle = "Online",
                        compactConversation = true,
                        trailing = {
                            GhostShortcut(false, true, {}, {})
                            Box(Modifier.size(48.dp).testTag("call_target"))
                            Box(Modifier.size(48.dp).testTag("more_target"))
                        },
                    )
                }
            }
        }
        for (tag in listOf("ghost_shortcut", "call_target", "more_target")) {
            compose.onNodeWithTag(tag).assertIsDisplayed().assertWidthIsEqualTo(48.dp)
        }
    }

    @Test fun busyShortcutKeepsSettingsAccessibleWithoutToggling() {
        var opens = 0
        compose.setContent {
            DefaultTheme { GhostShortcut(true, false, { fail("Unexpected toggle") }, { opens++ }) }
        }
        val shortcut = compose.onNodeWithTag("ghost_shortcut")
        shortcut.performTouchInput { click() }
        shortcut.performTouchInput { longClick() }
        shortcut.assertIsOn()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test fun pickerSearchesRealContactRowsAndConfirmsBothSelectionsTogether() {
        val state = mutableStateOf(initial)
        var confirmed = emptySet<Long>()
        screen(state, AppTheme.White, selection = { confirmed = it })
        compose.onNodeWithText("Ghost Mode").performClick().assertIsOn()
        scrollTo("Contact exceptions")
        compose.onNodeWithText("Contact exceptions").performClick()
        compose.onNodeWithText("Select contacts").performClick()
        val search = compose.onNodeWithContentDescription("Search contacts")
        search.performTextInput("fixture_a")
        compose.onNodeWithText("Fixture B").assertDoesNotExist()
        compose.onNodeWithText("Fixture A").performClick()
        compose.onNodeWithTag("ghost_contact_chips").assertIsDisplayed()
        search.performTextClearance()
        compose.onNodeWithText("Fixture B").performClick()
        compose.onNodeWithText("Confirm selection").performClick()
        compose.runOnIdle { assertEquals(setOf(10L, 11L), confirmed) }
        scrollTo("Fixture A")
        compose.onNodeWithText("Fixture A").performClick()
        compose.onNodeWithText("Remove exception").performClick()
        compose.runOnIdle { assertEquals(setOf(11L), state.value.saved.contacts.keys) }
    }

    @Test fun contactOverridesDistinguishLocalStateAndPendingProviderRules() {
        val state = mutableStateOf(initial.copy(saved = GhostSaved(enabled = true, contacts = mapOf(10L to ContactPrivacy())), serverLoaded = true))
        val choices = mutableListOf<Triple<Long, PrivacyCapability, Boolean?>>()
        val online = mutableListOf<Boolean?>()
        screen(state, contact = { id, feature, value ->
            choices += Triple(id, feature, value)
            val policy = when (value) { null -> GhostPolicy(); else -> GhostPolicy(typing = value) }
            val legacy = state.value.saved.contacts.getValue(id)
            state.value = state.value.copy(contactPolicies = mapOf(id to policy),
                saved = state.value.saved.copy(contacts = mapOf(id to legacy.copy(
                    inheritedActivity = if (value == null) setOf(feature) else emptySet()))))
        }, online = { _, value -> online += value })
        scrollTo("Contact exceptions")
        compose.onNodeWithText("Contact exceptions").performClick()
        scrollTo("Fixture A")
        compose.onNodeWithText("Fixture A").performClick()
        val policyList = compose.onNodeWithTag("ghost_contact_policies")
        policyList.performScrollToNode(hasText("Hide typing"))
        compose.onNodeWithText("Hide typing").assertIsOn().performClick()
        compose.onNodeWithText("Hide typing").assertIsOff().performClick()
        compose.runOnIdle {
            assertEquals(listOf(false, true), choices.map { it.third })
            assertTrue(choices.all { it.first == 10L && it.second == PrivacyCapability.Typing })
            assertTrue(online.isEmpty())
        }
        policyList.performScrollToNode(hasText("Hide story views"))
        compose.onNode(hasText("Remote behavior unverified") and hasAnyAncestor(hasTestTag("ghost_policy_StoryViewReporting"))).assertIsDisplayed()
        compose.onNodeWithText("Hide media consumption").assertDoesNotExist()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Back to Ghost Mode").performClick()
        scrollTo("Apply privacy changes")
        compose.onNodeWithText("Apply privacy changes").assertIsEnabled()
    }

    @Test fun providerConflictApplyAndRestoreRemainSeparate() {
        val state = mutableStateOf(initial.copy(serverLoaded = true, conflict = true,
            saved = GhostSaved(journal = PrivacyJournal(applied = emptyList()))))
        var kept = false
        var restored = false
        var applied = false
        screen(state, keep = { kept = true }, restore = { restored = true }, apply = { applied = true })
        scrollTo("Apply privacy changes")
        compose.onNodeWithText("Apply privacy changes").assertIsNotEnabled()
        scrollTo("Keep current server rules")
        compose.onNodeWithText("Keep current server rules").performClick()
        compose.runOnIdle { assertTrue(kept); state.value = state.value.copy(conflict = false, busy = true, operation = GhostOperation.Applying) }
        compose.onNodeWithText("Apply privacy changes").assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(busy = false, operation = GhostOperation.Idle) }
        scrollTo("Restore previous managed rules")
        compose.onNodeWithText("Restore previous managed rules").performClick()
        scrollTo("Apply privacy changes")
        compose.onNodeWithText("Apply privacy changes").performClick()
        compose.runOnIdle { assertTrue(restored); assertTrue(applied) }
    }
}

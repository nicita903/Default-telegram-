package com.vector.messenger

import com.vector.messenger.feature.*
import org.junit.Assert.*
import org.junit.Test

class PersonalizationStabilityTest {
    private fun follow(outgoing: Boolean = true, live: Boolean = true, unread: Boolean = false,
        restoring: Boolean = false, scrolling: Boolean = false, paused: Boolean = false, latest: Boolean = true) =
        ConversationScrollPolicy.follow(outgoing, live, unread, restoring, scrolling, paused, latest)

    @Test fun incomingArrivalsFollowLiveBottomButPreserveHistoryAndUnreadBoundaries() {
        assertTrue(follow(outgoing = false))
        assertFalse(follow(outgoing = false, live = false))
        assertFalse(follow(outgoing = false, unread = true))
        assertFalse(follow(outgoing = false, scrolling = true))
        assertFalse(follow(outgoing = false, latest = false))
    }
    @Test fun outgoingFollowsOnlyTheLiveBottomWithoutProtectedUnread() {
        assertTrue(follow())
        assertFalse(follow(live = false)) // Reading old history.
        assertFalse(follow(unread = true)) // Opened at an unread boundary, or new pending incoming.
        assertFalse(follow(latest = false)) // A historical window with newer pages.
        assertFalse(follow(restoring = true))
        assertFalse(follow(scrolling = true))
        assertFalse(follow(paused = true))
    }
    @Test fun insertionsPaginationAndPendingIdReplacementKeepASurvivingAnchor() {
        val old = listOf(50L, 40L, -3L, 20L)
        assertEquals(40L, ConversationScrollPolicy.survivingAnchor(old, listOf(60L) + old + listOf(10L), 40L))
        assertEquals(20L, ConversationScrollPolicy.survivingAnchor(old, listOf(50L, 40L, 30L, 20L), -3L))
        assertNull(ConversationScrollPolicy.survivingAnchor(old, emptyList(), 40L))
    }
    @Test fun oldMessageLayoutMigratesTextToKeyboardWithoutChangingAdaptive() {
        val old = listOf(ComposerPart.Action, ComposerPart.Text, ComposerPart.Emoji, ComposerPart.Attachment)
        val loaded = ComposerAppearance(adaptiveOrder = old, messageOrder = old).normalized()
        assertEquals(old, loaded.adaptiveOrder)
        assertEquals(listOf(ComposerPart.Action, ComposerPart.Keyboard, ComposerPart.Emoji, ComposerPart.Attachment), loaded.messageOrder)
        assertEquals(DefaultMessageComposerOrder, validComposerOrder(listOf(ComposerPart.Keyboard, ComposerPart.Keyboard), ComposerStyle.Message))
        // Hiding the keyboard is a layout operation; saved order includes it unchanged.
        assertEquals(loaded.messageOrder, loaded.copy(style = ComposerStyle.Message).order)
    }
    @Test fun flexibleTextReorderUsesMeasuredCentersAndDirectionWithoutOscillation() {
        val order = DefaultComposerOrder
        val centers = mapOf(ComposerPart.Attachment to 28f, ComposerPart.Emoji to 76f, ComposerPart.Text to 210f, ComposerPart.Action to 344f)
        assertEquals(order, reorderComposerPart(order, ComposerPart.Attachment, 70f, 20f, centers))
        val moved = reorderComposerPart(order, ComposerPart.Attachment, 90f, 20f, centers)
        assertEquals(listOf(ComposerPart.Emoji, ComposerPart.Attachment, ComposerPart.Text, ComposerPart.Action), moved)
        assertEquals(moved, reorderComposerPart(moved, ComposerPart.Attachment, 90f, 0f, centers))
        val textFirst = reorderComposerPart(order, ComposerPart.Text, 60f, -100f, centers)
        assertEquals(listOf(ComposerPart.Attachment, ComposerPart.Text, ComposerPart.Emoji, ComposerPart.Action), textFirst)
        assertEquals(order.toSet(), textFirst.toSet())
        assertEquals(order.size, textFirst.size)
    }
    @Test fun wideEditorCanReachBothEdgeSlotsWithoutLeavingPreviewBounds() {
        val widths = mapOf(ComposerPart.Text to 208f, ComposerPart.Attachment to 48f, ComposerPart.Emoji to 48f, ComposerPart.Action to 48f)
        val originalCenters = mapOf(ComposerPart.Attachment to 28f, ComposerPart.Emoji to 76f, ComposerPart.Text to 208f, ComposerPart.Action to 344f)
        val once = reorderComposerPart(DefaultComposerOrder, ComposerPart.Text, 170f, -38f, originalCenters, widths)
        assertEquals(listOf(ComposerPart.Attachment, ComposerPart.Text, ComposerPart.Emoji, ComposerPart.Action), once)
        val shiftedCenters = originalCenters + (ComposerPart.Text to 156f) + (ComposerPart.Emoji to 284f)
        val first = reorderComposerPart(once, ComposerPart.Text, 104f, -66f, shiftedCenters, widths)
        assertEquals(ComposerPart.Text, first.first())
        val last = reorderComposerPart(DefaultComposerOrder, ComposerPart.Text, 256f, 48f, originalCenters, widths)
        assertEquals(ComposerPart.Text, last.last())
    }
}

package com.vector.messenger

import com.vector.core.ghost.*
import com.vector.messenger.telegram.provider.*
import org.junit.Assert.*
import org.junit.Test

class TelegramMediaPrivacyTest {
    @Test fun nativeUploadRuleDistinguishesFileAndRecordingPoliciesAndUsesChatIds() {
        val chats = mapOf(-305L to 12L, 19L to 19L, -400L to 0L)
        val encoded = telegramNativeUploadPolicy(chats) { peer, action ->
            if (action == GhostActivity.UploadingRecording) peer != 12L else peer == 19L
        }
        assertEquals("1,19,;0,-305,", encoded)
        assertEquals("1,,;1,,", telegramNativeUploadPolicy(emptyMap()) { _, _ -> false })
        assertEquals("0,-305,;0,-305,", telegramNativeUploadPolicy(chats, setOf(-305)) { _, _ -> true })
        assertEquals("1,19,;1,19,", telegramNativeUploadPolicy(chats, setOf(-305)) { peer, _ -> peer > 0 })
    }
    @Test fun contentReportsAreClassifiedWithoutAffectingTransferOrSyncRequests() {
        for (type in listOf("messageVoiceNote", "messageVideoNote"))
            assertEquals(PrivacyCapability.MediaConsumptionReporting, telegramContentReportCapability(type))
        for (type in listOf("messagePhoto", "messageVideo", "messageAudio", "messageAnimation", "messageDocument", "messageLiveLocation"))
            assertEquals(PrivacyCapability.MediaViewingActivity, telegramContentReportCapability(type))
        for (type in listOf("downloadFile", "uploadFile", "sendMessage", "sendMessageAlbum", "getChatHistory", "viewMessages", "messageText", "futureContent"))
            assertNull(telegramContentReportCapability(type))
    }
    @Test fun capabilitiesDeclareRemoteVisibilityUnverified() {
        for (feature in listOf(PrivacyCapability.StoryViewReporting, PrivacyCapability.MediaConsumptionReporting, PrivacyCapability.MediaViewingActivity)) {
            assertTrue(feature in TelegramPrivacyCapabilities)
            assertEquals(PrivacySupport.Unverified, TelegramPrivacySupport[feature])
        }
        assertEquals(PrivacySupport.Supported, TelegramPrivacySupport[PrivacyCapability.Typing])
    }
    @Test fun stableReportKeysKeepStoriesAndContentSeparate() {
        assertEquals("story:10:2", telegramReportTarget(true, 10, 2))
        assertEquals("content:10:2", telegramReportTarget(false, 10, 2))
        assertNotEquals(telegramReportTarget(true, 10, 2), telegramReportTarget(true, 11, 2))
        for (invalid in listOf(0L to 1L, 1L to 0L, 1L to -1L)) {
            try { telegramReportTarget(true, invalid.first, invalid.second); fail("Invalid target accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun onlyActualStoryOpensAcquireCleanupAndDuplicatesRemainBalanced() {
        val leases=TelegramStoryReportLeases();val target=telegramReportTarget(true, 10, 1)
        assertFalse(leases.close(1,1,target)) // Suppressed open never registered.
        assertTrue(leases.begin(1,1,target));assertTrue(leases.begin(1,1,target))
        assertFalse(leases.close(2,1,target));assertFalse(leases.close(1,2,target))
        assertTrue(leases.close(1,1,target));assertTrue(leases.close(1,1,target))
        assertFalse(leases.close(1,1,target))
        assertTrue(leases.begin(1,1,target));leases.clear();assertFalse(leases.close(1,1,target))
    }
    @Test fun activeViewerTrackingIsBoundedWithoutEvictingExistingOpens() {
        val leases=TelegramStoryReportLeases()
        repeat(256) { assertTrue(leases.begin(1,1,"story:10:${it+1}")) }
        assertFalse(leases.begin(1,1,"story:10:257"))
        assertTrue(leases.close(1,1,"story:10:1"))
        assertTrue(leases.begin(1,1,"story:10:257"))
    }
    @Test fun mediaFiltersDoNotReplaceExistingReadAndActivityPolicies() {
        assertTrue(telegramMayReportRead("downloadFile", ReadReportOrigin.Automatic) { false })
        assertFalse(telegramMayReportRead("viewMessages", ReadReportOrigin.Automatic) { false })
        assertTrue(telegramMayReportRead("viewMessages", ReadReportOrigin.Explicit) { false })
        assertEquals(GhostActivity.RecordingVideoNote, telegramGhostActivity("sendChatAction", "chatActionRecordingVideoNote"))
        assertNull(telegramGhostActivity("openMessageContent", null))
    }
}

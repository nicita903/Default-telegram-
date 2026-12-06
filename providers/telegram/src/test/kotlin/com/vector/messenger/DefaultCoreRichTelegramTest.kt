package com.vector.messenger

import com.vector.core.*
import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.media.*
import com.vector.core.audio.VoiceClip
import com.vector.core.provider.*
import com.vector.messenger.telegram.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultCoreRichTelegramTest {
    @Test fun forwardingUsesQualifiedDestinationAndRejectsCrossAccountOrLocalIds() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        val target = f.chat.copy(remoteId = "2")
        assertEquals(CoreResult.Success(true), f.engine.canForward(listOf(f.message)))
        assertTrue(f.engine.forward(target, listOf(f.message)) is CoreResult.Success)
        assertEquals(1, f.source.forwardCalls); assertEquals(2L, f.source.forwardedDestination)
        val wrong = target.copy(accountId = target.accountId.copy(accountKey = "8"))
        assertTrue(f.engine.forward(wrong, listOf(f.message)) is CoreResult.Failure)
        assertTrue(f.engine.forward(target, listOf(f.message.copy(origin = CoreMessageOrigin.AntiDelete))) is CoreResult.Failure)
        assertEquals(1, f.source.forwardCalls)
    }
    @Test fun photoAlbumsAndOriginalFilesReusePreparedDescriptorsAndReply() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        val bridge = CoreChatRepository(f.source, f.provider, f.engine, backgroundScope)
        val photos = listOf(UploadPhoto("private/standard.jpg", 1280, 720), UploadPhoto("private/hd.jpg", 2560, 1440))
        val result = bridge.sendPhotos(1, photos, "caption", true, 10)
        assertEquals(2, result.accepted); assertEquals(SendResult.Sent, result.result)
        assertEquals(photos.map { it.path }, f.source.photos.map { it.path }); assertTrue(f.source.album); assertEquals(10L, f.source.reply)
        bridge.sendPhotos(1, listOf(UploadPhoto("private/original.png", 0, 0, document = true,
            customEmoji = listOf(CustomEmoji(0, 2, 123)))), "😀 file", false, 10)
        assertTrue(f.source.photos.single().document); assertEquals(2, f.source.photoCalls)
        assertEquals("😀 file", f.source.caption); assertEquals(10L, f.source.reply); assertFalse(f.source.album)
        assertEquals(CoreTextEntity(0, 2, "customEmoji", "123"), f.source.photos.single().captionEntities.single())
    }
    @Test fun stickerAndGifTypesRemainExpressionsAndSendOncePerAction() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        val bridge = CoreChatRepository(f.source, f.provider, f.engine, backgroundScope)
        for (fileId in listOf(1, 2, 3)) {
            bridge.sendExpression(1, ExpressionMessage.Sticker(fileId, 512, 512, "😀"), null)
            assertEquals(fileId, (f.source.expression as ExpressionMessage.Sticker).fileId)
        }
        bridge.sendExpression(1, ExpressionMessage.Animation(4, 640, 480, 2), 10)
        assertTrue(f.source.expression is ExpressionMessage.Animation)
        bridge.sendExpression(1, ExpressionMessage.Inline(123, "result"), null)
        assertTrue(f.source.expression is ExpressionMessage.Inline)
        assertEquals(5, f.source.expressionCalls); assertEquals(0, f.source.sends)
    }
    @Test fun formattedTextPreservesEntitiesUnicodeLinksMentionsAndEmojiOffsets() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        val bridge = CoreChatRepository(f.source, f.provider, f.engine, backgroundScope)
        val text = "😀 link user"
        val entities = listOf(CoreTextEntity(3, 4, "textUrl", data = "https://example.com"), CoreTextEntity(8, 4, "mentionName", "99"), CoreTextEntity(3, 4, "bold"))
        bridge.sendExpression(1, ExpressionMessage.Text(text, listOf(CustomEmoji(0, 2, 42)), entities = entities), null)
        val sent = f.source.expression as ExpressionMessage.Text
        assertEquals(text, sent.text); assertEquals(entities.size + 1, sent.entities.size)
        assertTrue(sent.entities.containsAll(entities)); assertEquals(0, sent.entities.single { it.type == "customEmoji" }.offset)
        assertEquals(2, sent.entities.single { it.type == "customEmoji" }.length)
        val before = f.source.expressionCalls
        assertEquals(CoreResult.Failure(ProviderError.InvalidFormatting), f.engine.sendExpression(f.chat, CoreExpression.Text(CoreText(text, listOf(CoreTextEntity(1, 1, "bold"))))))
        assertEquals(before, f.source.expressionCalls)
    }
    @Test fun formattedObservationRetainsUnknownEntityExtensionWithoutCopyingMedia() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this)
        val extension = object : ProviderData {}
        val text = CoreText("text", listOf(CoreTextEntity(0, 4, "providerSpecific", providerData = extension)))
        f.source.messages.value = listOf(f.source.messages.value.single().copy(formattedText = text))
        var rows = emptyList<CoreMessage>()
        backgroundScope.launch { f.provider.observeMessages(f.chat).collect { rows = it } }; runCurrent()
        assertSame(text, (rows.single().content as CoreMessageContent.Text).value)
        assertSame(extension, (rows.single().content as CoreMessageContent.Text).value.entities.single().providerData)
    }
    @Test fun voiceMetadataAndVideoNoteIdentityRemainIntact() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        val bridge = CoreChatRepository(f.source, f.provider, f.engine, backgroundScope)
        val clip = VoiceClip("private/recording.ogg", 12, listOf(0, 5, 31))
        assertEquals(SendResult.Sent, bridge.sendVoice(1, clip, 10)); assertSame(clip, f.source.voice); assertEquals(10L, f.source.reply)
        val video = VideoNoteClip("private/note.mp4", 4, 320)
        val result = bridge.sendVideoNote(1, video, 10)
        assertSame(video, f.source.video); assertEquals(100L, result.messageId); assertEquals(200, result.fileId)
        assertEquals(1, f.source.voiceCalls); assertEquals(1, f.source.videoCalls)
        assertFalse(CoreCapability.Videos in f.provider.capabilities)
    }
    @Test fun mediaErrorsAndUncertainOutcomesAreNotRetriedOrMarkedDelivered() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        f.source.sendResult = SendResult.Rejected(ProviderError.FileUnavailable)
        val result = f.engine.sendPhotos(f.chat, listOf(UploadPhoto("missing", 1, 1)), CoreText(""), false)
        assertEquals(ProviderError.FileUnavailable, (result as CoreResult.Success).value.error)
        assertEquals(0, result.value.accepted)
        f.source.sendResult = SendResult.Uncertain
        assertEquals(CoreResult.Failure(ProviderError.OutcomeUnknown), f.engine.sendVoice(f.chat, VoiceClip("path", 1, emptyList())))
        assertEquals(1, f.source.voiceCalls); assertEquals(1, f.source.photoCalls)
    }
    @Test fun historyCoreResultsReflectRepositoryCompletionRatherThanQueuedReceipt() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        val events = f.engine.loadHistory(f.chat, HistoryCommand.Open).toList()
        assertEquals(listOf(CoreHistoryStage.Accepted, CoreHistoryStage.PageLoaded), events.map { it.stage })
        assertEquals("10", events.last().oldest?.remoteId); assertEquals(1, f.source.opens)
    }
    @Test fun accountAndReplyValidationPreventsWrongSessionMediaOperations() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        val reply = f.message.id.copy(chatId = f.chat.copy(remoteId = "2"))
        assertEquals(CoreResult.Failure(ProviderError.InvalidIdentity), f.engine.sendVoice(f.chat, VoiceClip("path", 1, emptyList()), reply))
        val wrong = f.chat.copy(accountId = f.chat.accountId.copy(accountKey = "other"))
        assertTrue(f.engine.sendExpression(wrong, CoreExpression.Sticker("1", 1, 1, "")) is CoreResult.Failure)
        assertEquals(0, f.source.voiceCalls); assertEquals(0, f.source.expressionCalls)
    }
    @Test fun uploadCancellationRejectsArchivedAndCompletedMessages() = runTest {
        val f = DefaultCoreTelegramTest.Fixture(this); runCurrent()
        assertTrue(f.engine.cancelUpload(f.message) is CoreResult.Failure)
        assertTrue(f.engine.cancelUpload(f.message.copy(origin = CoreMessageOrigin.AntiDelete)) is CoreResult.Failure)
        f.source.messages.value = listOf(f.source.messages.value.single().copy(delivery = Delivery.Sending,
            media = TelegramMedia(MediaKind.Photo, MediaFile(7), "Photo", "image/jpeg")))
        assertEquals(CoreResult.Success(CommandReceipt.Accepted), f.engine.cancelUpload(f.message))
        assertEquals(1, f.source.cancelCalls)
    }
    @Test fun transferObservationIsLazyAndUsesExistingFileProgressUntilConsumerStops() = runTest {
        val media = MutableStateFlow(MediaState(authenticated = true))
        var initialized = 0
        val f = DefaultCoreTelegramTest.Fixture(this, mediaState = { initialized++; media })
        f.source.messages.value = listOf(f.source.messages.value.single().copy(delivery = Delivery.Sending,
            media = TelegramMedia(MediaKind.Photo, MediaFile(7, size = 100), "Photo", "image/jpeg")))
        runCurrent(); assertEquals(0, initialized)
        val events = mutableListOf<CoreTransferUpdate>()
        val observer = backgroundScope.launch { f.engine.observeTransfers(f.chat).collect { events += it } }
        runCurrent(); assertEquals(1, initialized); assertEquals(CoreTransferStage.Sending, events.last().stage)
        media.value = media.value.copy(files = mapOf(7 to MediaFile(7, size = 100, uploaded = 50, uploading = true)))
        runCurrent(); assertEquals(CoreTransferStage.Uploading, events.last().stage); assertEquals(50L, events.last().uploadedBytes)
        f.source.messages.value = listOf(f.source.messages.value.single().copy(delivery = Delivery.Sent))
        runCurrent(); assertEquals(CoreTransferStage.Sent, events.last().stage)
        observer.cancel(); runCurrent(); assertEquals(0, media.subscriptionCount.value)
    }
}

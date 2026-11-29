package com.vector.messenger.feature

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vector.core.auth.*
import com.vector.core.media.*
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.media.*
import com.vector.messenger.telegram.*
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class StickerEmojiRepairTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unicodeInsertionReplacementAndGraphemeDeletionPreserveRichText() {
        val family = "👨‍👩‍👧‍👦"
        val rich = buildAnnotatedString { append("hello world"); addStyle(SpanStyle(fontWeight = FontWeight.Bold), 0, 11); addStringAnnotation("other", "keep", 0, 5) }
        val middle = insertEmoji(TextFieldValue(rich, TextRange(5)), family)
        assertEquals("hello${family} world", middle.text)
        assertEquals(5 + family.length, middle.selection.start)
        assertTrue(middle.annotatedString.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start <= 5 && it.end >= 5 + family.length })
        assertEquals("keep", middle.annotatedString.getStringAnnotations("other", 0, 5).single().item)
        assertEquals("hello👍🏽", insertEmoji(TextFieldValue("hello world", TextRange(5, 11)), "👍🏽").text)
        assertEquals("❤️", insertEmoji(TextFieldValue(), "❤️").text)
        for (emoji in listOf(family, "👍🏽", "❤️", "🇺🇦", "😀")) {
            val old = TextFieldValue("x${emoji}y", TextRange(1 + emoji.length))
            val partial = TextFieldValue(old.text.removeRange(emoji.length, emoji.length + 1), TextRange(emoji.length))
            assertEquals("xy", reconcileEmojiEdit(old, partial).text)
        }
    }

    @Test fun customEmojiIdsSurviveRepeatedFallbackEditsAndSelectionChanges() {
        val first = insertEmoji(TextFieldValue(), "😀", 111)
        val both = insertEmoji(first, "😀", 222)
        assertEquals(listOf(111L, 222L), both.customEmoji().map { it.id })
        val deletedFirst = reconcileEmojiEdit(both.copy(selection = TextRange(2)), TextFieldValue("😀", TextRange(0)))
        assertEquals(222L, deletedFirst.customEmoji().single().id)
        val shifted = insertEmoji(both.copy(selection = TextRange(0)), "👩‍💻")
        assertEquals("👩‍💻".length, shifted.customEmoji().first().offset)
        val rich = both.copy(annotatedString = buildAnnotatedString { append(both.annotatedString); addStyle(SpanStyle(fontWeight = FontWeight.Bold), 0, both.text.length) })
        val selected = reconcileEmojiEdit(rich, rich.copy(selection = TextRange(0, 2)))
        assertTrue(selected.annotatedString.spanStyles.isNotEmpty())
        assertEquals(both.customEmoji(), selected.customEmoji())
    }

    @Test fun realUnicodeCatalogLoadsAndFloatingLibraryDeliversCellTapsAcrossReopen() {
        var open by mutableStateOf(true)
        var tab by mutableIntStateOf(0)
        var draft = TextFieldValue("ab", TextRange(1))
        compose.setContent { DefaultTheme {
            ConversationMediaLibrary(open, 0, tab, { tab = it }, { open = false }, { emoji, id -> draft = insertEmoji(draft, emoji, id) }, {}, false)
        } }
        compose.waitUntil(15000) { compose.onAllNodesWithText("😀").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("😀").performClick()
        compose.runOnIdle { assertTrue(open); assertEquals("a😀b", draft.text); assertEquals(3, draft.selection.start) }
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertFalse(open); open = true }
        compose.waitUntil(10000) { compose.onAllNodesWithText("😀").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("😀").performClick()
        compose.runOnIdle { assertEquals("a😀😀b", draft.text) }
    }

    @Test fun tgsPipelineDownloadsValidatesAndPresentsMoreThanAPoster() = checkPlayback("renderer.tgs", "application/x-tgsticker")
    @Test fun webmPipelinePresentsAlphaFramesAndStopsWhenInactive() = checkPlayback("alpha.webm", "video/webm")

    private fun checkPlayback(asset: String, mime: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "repair-$asset")
        val fixturePath = file.absolutePath
        instrumentation.context.assets.open("stickers/$asset").use { input -> file.outputStream().use { input.copyTo(it) } }
        val auth = object : AuthenticationRepository {
            override val state = MutableStateFlow(AuthState(AuthStep.Ready))
            override fun start() = Unit
            override suspend fun submit(action: AuthAction) = Unit
        }
        val client = object : TelegramFileClient {
            override val updates = emptyFlow<MediaEvent>()
            override suspend fun downloads(offset: String) = DownloadPage(emptyList(), "")
            override suspend fun start(item: MediaItem, managed: Boolean, priority: Int) = validate(item.media.file)
            override suspend fun pause(id: Int, managed: Boolean) = Unit
            override suspend fun remove(id: Int) = Unit
            override suspend fun validate(file: MediaFile) = file.copy(complete = true, path = fixturePath)
            override suspend fun exportFile(item: MediaItem): MediaFile? = null
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = MediaRepository(auth, client, scope)
        val vm = MediaViewModel(repository)
        val nativeMedia = TelegramMedia(MediaKind.Sticker, MediaFile(912, complete = true, path = file.absolutePath), "Decoder check", mime, width = 128, height = 128)
        val frames = AtomicLong(0); val restarts = AtomicInteger(0)
        var active by mutableStateOf(true); var unrelated by mutableIntStateOf(0)
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent { DefaultTheme { CompositionLocalProvider(LocalStickerFrameObserver provides { _, frame ->
                if (frame <= frames.get()) restarts.incrementAndGet(); frames.set(frame)
            }) { Column { Text(unrelated.toString()); ExpressionMedia(MediaItem(0, 0, nativeMedia, false), vm, Modifier.size(160.dp), active, explicit = true) } } } }
            fun awaitFrames(target: Long) {
                val until = System.currentTimeMillis() + 15000
                while (frames.get() < target && System.currentTimeMillis() < until) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(10) }
                assertTrue("Native Compose pipeline stayed on a poster: frames=${frames.get()}", frames.get() >= target)
            }
            awaitFrames(4)
            compose.runOnUiThread { unrelated++ }
            awaitFrames(8)
            assertEquals("Ordinary recomposition restarted playback", 0, restarts.get())
            compose.runOnUiThread { active = false }
            repeat(10) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(10) }
            val paused = frames.get()
            repeat(20) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(10) }
            assertEquals("Inactive preview kept decoding", paused, frames.get())
            assertTrue(repository.state.value.files.getValue(912).complete)
        } finally { compose.runOnUiThread { active = false }; scope.cancel(); compose.mainClock.autoAdvance = true }
    }

    @Test fun actualAccountStickerMetadataAndFilesResolveThroughExistingTdlib() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val graph = EntryPointAccessors.fromApplication(context, StickerRepairGraph::class.java)
        val ready = withTimeoutOrNull(20000) { graph.authentication().state.first { it.step == AuthStep.Ready } }
        assumeTrue("No authenticated Telegram session on the device", ready != null)
        val client = graph.expressions()
        val packs = client.packs(false)
        val recent = client.stickers("Recent", false, 0)
        val favorites = client.stickers("Favorites", false, 0)
        val media = packs.take(3).flatMap { client.pack(it.id).stickers }.plus(recent).plus(favorites).distinctBy { it.file.id }
        assertTrue(media.all { it.file.id > 0 })
        assumeTrue("The account has no installed, recent or favorite stickers", media.isNotEmpty())
        for (sample in media.distinctBy { it.mime }) {
            withContext(Dispatchers.Main) { graph.media().request(MediaItem(0, 0, sample, false), managed = false) }
            val downloaded = withTimeout(30000) { graph.media().state.first { it.files[sample.file.id]?.complete == true } }.files.getValue(sample.file.id)
            assertTrue(File(downloaded.path!!).isFile)
            if (sample.mime == "image/webp") assertNotNull(MediaImages.load(downloaded.path!!, 256, graph.media().state.value.session))
            else withContext(Dispatchers.Default) {
                val handle = NativeSticker.open(downloaded.path!!, "live:${sample.file.id}", sample.mime == "application/x-tgsticker")
                assertTrue("Real Telegram sticker did not open", handle != 0L)
                try {
                    val bitmap = android.graphics.Bitmap.createBitmap(128, 128, android.graphics.Bitmap.Config.ARGB_8888)
                    assertTrue(NativeSticker.nativeRender(handle, bitmap, 0) > 0)
                    assertTrue(NativeSticker.nativeRender(handle, bitmap, 300) > 0)
                } finally { NativeSticker.nativeClose(handle) }
            }
        }
        val emojiPacks = client.packs(true)
        val realEmoji = emojiPacks.firstOrNull()?.let { client.pack(it.id).stickers.firstOrNull { sticker -> sticker.customEmojiId != 0L } }
        if (realEmoji != null) {
            assertTrue(client.custom(listOf(realEmoji.customEmojiId)).any { it.customEmojiId == realEmoji.customEmojiId })
            assertEquals(realEmoji.customEmojiId, insertEmoji(TextFieldValue("ab", TextRange(1)), realEmoji.fallbackEmoji, realEmoji.customEmojiId).customEmoji().single().id)
        }
        val firstPack = packs.firstOrNull()?.let { client.pack(it.id) }
        val displayed = firstPack?.stickers?.firstOrNull() ?: recent.firstOrNull() ?: favorites.first()
        var open by mutableStateOf(true); var tab by mutableIntStateOf(1)
        var selected: ExpressionMessage? = null
        val liveFrames = AtomicLong(0)
        val vm = MediaViewModel(graph.media())
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent { DefaultTheme { CompositionLocalProvider(LocalExpressions provides client, LocalMediaViewModel provides vm,
                LocalStickerFrameObserver provides { key, _ -> if (key.endsWith(":${displayed.file.id}")) liveFrames.incrementAndGet() }) {
                ConversationMediaLibrary(open, 0, tab, { tab = it }, { open = false }, { _, _ -> }, { selected = it }, true)
            } } }
            fun until(condition: () -> Boolean) {
                val end = System.currentTimeMillis() + 20000
                var matched = false
                while (System.currentTimeMillis() < end) {
                    compose.mainClock.advanceTimeByFrame(); Thread.sleep(20)
                    matched = condition()
                    if (matched) break
                }
                val file = graph.media().state.value.files[displayed.file.id]
                assertTrue("Real sticker stalled: open=$open files=${graph.media().state.value.files.size} present=${file != null} complete=${file?.complete} active=${file?.active} error=${graph.media().state.value.error}", matched)
            }
            if (firstPack != null) {
                until { compose.onAllNodesWithContentDescription(firstPack.title, useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
                compose.onNodeWithContentDescription(firstPack.title, useUnmergedTree = true).performTouchInput { click() }
            }
            val cell = hasTestTag("telegram_media_${displayed.file.id}") and hasAnyAncestor(hasTestTag("telegram_sticker_grid_false"))
            until { compose.onAllNodes(cell, useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
            until { graph.media().state.value.files[displayed.file.id]?.complete == true }
            if (displayed.mime != "image/webp") until { liveFrames.get() >= 2 }
            compose.onNode(cell, useUnmergedTree = true).performTouchInput { click() }
            compose.runOnUiThread { assertEquals(displayed.file.id, (selected as ExpressionMessage.Sticker).fileId); assertFalse(open) }
            compose.mainClock.advanceTimeBy(300)
        } finally { compose.runOnUiThread { open = false }; compose.mainClock.autoAdvance = true }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
            putString("sticker_loading_diagnostic", "installed=${packs.size}; recent=${recent.size}; favorites=${favorites.size}; decodedFormats=${media.map { it.mime }.distinct()}; realCustomEmoji=${realEmoji != null}; realGridSelection=passed")
        })
    }
}

package com.vector.messenger.feature

import android.content.Context
import android.icu.text.BreakIterator
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.*
import com.vector.core.media.CustomEmoji
import com.vector.messenger.design.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

internal const val CustomEmojiTag = "telegram_custom_emoji"
internal fun TextFieldValue.customEmoji() = annotatedString.getStringAnnotations(CustomEmojiTag, 0, text.length).mapNotNull {
    it.item.toLongOrNull()?.let { id -> CustomEmoji(it.start, it.end - it.start, id) }
}
internal fun annotatedEmoji(text: String, entities: List<CustomEmoji>): AnnotatedString = buildAnnotatedString {
    append(text)
    entities.filter { it.offset >= 0 && it.length > 0 && it.offset + it.length <= text.length }.forEach {
        addStringAnnotation(CustomEmojiTag, it.id.toString(), it.offset, it.offset + it.length)
    }
}
private fun replaceEmojiRange(value: TextFieldValue, start: Int, end: Int, insertion: String, id: Long = 0): TextFieldValue {
    val shift = insertion.length - (end - start)
    val entities = value.customEmoji().mapNotNull { entity -> when {
        entity.offset + entity.length <= start -> entity
        entity.offset >= end -> entity.copy(offset = entity.offset + shift)
        else -> null
    } }.toMutableList()
    if (id != 0L) entities += CustomEmoji(start, insertion.length, id)
    val rich = value.annotatedString.flatMapAnnotations { if (it.tag == CustomEmojiTag) emptyList() else listOf(it) }
    val replacement = buildAnnotatedString {
        append(rich.subSequence(0, start)); append(insertion); append(rich.subSequence(end, rich.length))
        rich.spanStyles.filter { it.start <= start && it.end > start }.forEach { addStyle(it.item, start, start + insertion.length) }
    }
    return TextFieldValue(withCustomEmoji(replacement, entities), TextRange(start + insertion.length))
}
private fun withCustomEmoji(text: AnnotatedString, entities: List<CustomEmoji>) = buildAnnotatedString {
    append(text.flatMapAnnotations { if (it.tag == CustomEmojiTag) emptyList() else listOf(it) })
    entities.forEach { addStringAnnotation(CustomEmojiTag, it.id.toString(), it.offset, it.offset + it.length) }
}
internal fun insertEmoji(value: TextFieldValue, emoji: String, id: Long = 0): TextFieldValue {
    val boundaries = BreakIterator.getCharacterInstance().apply { setText(value.text) }
    val rawStart = value.selection.min.coerceIn(0, value.text.length)
    val rawEnd = value.selection.max.coerceIn(rawStart, value.text.length)
    val start = if (boundaries.isBoundary(rawStart)) rawStart else boundaries.preceding(rawStart).coerceAtLeast(0)
    val end = if (rawStart == rawEnd) start else if (boundaries.isBoundary(rawEnd)) rawEnd else boundaries.following(rawEnd).coerceAtMost(value.text.length)
    return replaceEmojiRange(value, start, end, emoji, id)
}

/** Preserve entity offsets through IME edits and expand partial backspace to a whole grapheme. */
internal fun reconcileEmojiEdit(old: TextFieldValue, next: TextFieldValue): TextFieldValue {
    if (old.text == next.text) return next.copy(annotatedString = withCustomEmoji(next.annotatedString, old.customEmoji()))
    var start = 0
    while (start < minOf(old.text.length, next.text.length) && old.text[start] == next.text[start]) start++
    var tail = 0
    while (tail < minOf(old.text.length, next.text.length) - start && old.text[old.text.lastIndex - tail] == next.text[next.text.lastIndex - tail]) tail++
    var end = old.text.length - tail
    var inserted = next.text.substring(start, next.text.length - tail)
    // Repeated fallback text can have different custom emoji IDs. Prefer the actual
    // selection/caret over an ambiguous common-prefix diff (for example 😀😀).
    val selectedStart = old.selection.min.coerceIn(0, old.text.length)
    val selectedEnd = old.selection.max.coerceIn(selectedStart, old.text.length)
    val insertionLength = next.text.length - old.text.length + selectedEnd - selectedStart
    if (insertionLength >= 0 && selectedStart + insertionLength <= next.text.length) {
        val candidate = next.text.substring(selectedStart, selectedStart + insertionLength)
        if (old.text.replaceRange(selectedStart, selectedEnd, candidate) == next.text) {
            start = selectedStart; end = selectedEnd; inserted = candidate
        }
    } else if (old.selection.collapsed && next.selection.collapsed && old.text.length > next.text.length) {
        val removed = old.text.length - next.text.length
        val candidateStart = if (next.selection.start < old.selection.start) old.selection.start - removed else old.selection.start
        val candidateEnd = candidateStart + removed
        if (candidateStart >= 0 && candidateEnd <= old.text.length && old.text.removeRange(candidateStart, candidateEnd) == next.text) {
            start = candidateStart; end = candidateEnd; inserted = ""
        }
    }
    if (inserted.isEmpty() && old.composition == null && next.composition == null) {
        val boundaries = BreakIterator.getCharacterInstance().apply { setText(old.text) }
        val safeStart = if (boundaries.isBoundary(start)) start else boundaries.preceding(start).coerceAtLeast(0)
        val safeEnd = if (boundaries.isBoundary(end)) end else boundaries.following(end).coerceAtMost(old.text.length)
        return replaceEmojiRange(old, safeStart, safeEnd, "")
    }
    val replacement = replaceEmojiRange(old, start, end, inserted)
    return next.copy(annotatedString = replacement.annotatedString)
}

private data class UnicodeEmoji(val text: String, val name: String, val category: String)
private fun withoutTone(text: String): String = text.codePoints().filter { it !in 0x1F3FB..0x1F3FF }.toArray().let { String(it, 0, it.size) }
private data class EmojiFamily(val primary: UnicodeEmoji, val variants: List<UnicodeEmoji>)
private data class EmojiCategory(val id: String, val name: String, val families: List<EmojiFamily>)
private data class EmojiCatalog(val categories: List<EmojiCategory>, val byText: Map<String, UnicodeEmoji>)

/** Parse/group the bundled Unicode data once, off the main thread; no hardcoded emoji subset. */
private object UnicodeEmojiCatalog {
    @Volatile var cached: EmojiCatalog? = null
        private set
    private val mutex = Mutex()
    private val whitespace = Regex("\\s+")
    suspend fun load(context: Context): EmojiCatalog = withContext(Dispatchers.IO) { mutex.withLock {
        cached ?: run {
            var group = "Emoji"
            val all = context.assets.open("emoji-test.txt").bufferedReader().useLines { lines -> lines.mapNotNull { line ->
                if (line.startsWith("# group:")) group = line.substringAfter(':').trim()
                if (!line.substringBefore('#').contains("; fully-qualified")) null else {
                    val points = line.substringBefore(';').trim().split(whitespace).map { it.toInt(16) }.toIntArray()
                    UnicodeEmoji(String(points, 0, points.size), line.substringAfter('#').trim().substringAfter(' ').substringAfter(' '), group)
                }
            }.toList().distinctBy { it.text } }
            val groups = linkedMapOf(
                "smileys" to ("Smileys & People" to listOf("Smileys & Emotion", "People & Body")),
                "nature" to ("Animals & Nature" to listOf("Animals & Nature")),
                "food" to ("Food & Drink" to listOf("Food & Drink")),
                "activities" to ("Activities" to listOf("Activities")),
                "travel" to ("Travel & Places" to listOf("Travel & Places")),
                "objects" to ("Objects" to listOf("Objects")),
                "symbols" to ("Symbols" to listOf("Symbols")),
                "flags" to ("Flags" to listOf("Flags")))
            val known = groups.values.flatMap { it.second }.toSet()
            all.map { it.category }.distinct().filterNot { it in known }.forEach { groups["extra:$it"] = it to listOf(it) }
            val categories = groups.mapNotNull { (id, category) ->
                val entries = all.filter { it.category in category.second }
                val families = entries.groupBy { withoutTone(it.text) }.values.map { variants ->
                    // Some multi-tone sequences have no unmodified fully-qualified base.
                    EmojiFamily(variants.firstOrNull { withoutTone(it.text) == it.text } ?: variants.first(), variants)
                }
                if (families.isEmpty()) null else EmojiCategory(id, category.first, families)
            }
            EmojiCatalog(categories, all.associateBy { it.text }).also { cached = it }
        }
    } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConversationEmojiPicker(compact: Boolean = false, onInsert: (String) -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("emoji_recents", Context.MODE_PRIVATE) }
    var catalogError by remember { mutableStateOf(false) }
    var catalogRetry by remember { mutableIntStateOf(0) }
    val catalog by produceState(UnicodeEmojiCatalog.cached, catalogRetry) {
        catalogError = false
        try { value = UnicodeEmojiCatalog.load(context.applicationContext) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { catalogError = true }
    }
    var recent by remember { mutableStateOf(preferences.getString("items", "").orEmpty().split('|').filter(String::isNotBlank).take(40)) }
    var category by rememberSaveable { mutableStateOf(preferences.getString("category", "smileys") ?: "smileys") }
    var variants by remember { mutableStateOf<List<UnicodeEmoji>>(emptyList()) }
    fun choose(emoji: String) {
        onInsert(emoji); variants = emptyList()
        recent = (listOf(emoji) + recent.filterNot { it == emoji }).take(40)
        preferences.edit().putString("items", recent.joinToString("|")).apply()
    }
    val pages = remember(catalog, recent) {
        val data = catalog
        if (data == null) emptyList() else {
            val recents = recent.distinct().mapNotNull { data.byText[it] }.map { EmojiFamily(it, listOf(it)) }
            (if (recents.isEmpty()) emptyList() else listOf(EmojiCategory("recent", "Recent", recents))) + data.categories
        }
    }
    Column(Modifier.fillMaxSize().semantics { paneTitle = "Unicode emoji" }.testTag("unicode_emoji_pages")) {
        if (pages.isEmpty()) {
            if (catalogError) DefaultAction("Reload emoji", { catalogRetry++ })
            else Text("Loading emoji…", color = DefaultDesign.colors.secondary)
        } else {
            val pager = rememberPagerState(initialPage = pages.indexOfFirst { it.id == category }.coerceAtLeast(0), pageCount = { pages.size })
            val scrollPositions = rememberSaveableStateHolder()
            val scope = rememberCoroutineScope()
            val ids = remember(pages) { pages.map { it.id } }
            LaunchedEffect(ids) {
                val index = pages.indexOfFirst { it.id == category }.coerceAtLeast(0)
                if (pager.currentPage != index) pager.scrollToPage(index)
            }
            LaunchedEffect(pager, ids) {
                snapshotFlow { pager.settledPage }.collect { index ->
                    pages.getOrNull(index)?.id?.let { id -> category = id; preferences.edit().putString("category", id).apply() }
                }
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { pages[it].id }, beyondViewportPageCount = 1) { index ->
                val page = pages[index]
                scrollPositions.SaveableStateProvider(page.id) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val density = LocalDensity.current
                        val cell = maxOf(42.dp, with(density) { 26.sp.toDp() + 12.dp })
                        val columns = (maxWidth / cell).toInt().coerceIn(4, 14)
                        val grid = rememberLazyGridState()
                        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize().testTag("emoji_category_${page.id}"), state = grid,
                            contentPadding = PaddingValues(vertical = 4.dp)) {
                            items(page.families, key = { it.primary.text }, contentType = { "unicode_emoji" }) { family ->
                                EmojiCell(family.primary, { choose(family.primary.text) }, {
                                    if (family.variants.size > 1) variants = family.variants
                                })
                            }
                        }
                    }
                }
            }
            EmojiPageIndicator(pager, pages.size, pages[pager.currentPage].name,
                onPrevious = { scope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) } },
                onNext = { scope.launch { pager.animateScrollToPage((pager.currentPage + 1).coerceAtMost(pages.lastIndex)) } })
        }
    }
    if (variants.isNotEmpty()) Popup(alignment = Alignment.Center, onDismissRequest = { variants = emptyList() }, properties = PopupProperties(focusable = true)) {
        LazyVerticalGrid(GridCells.Adaptive(48.dp), Modifier.widthIn(max = 320.dp).fillMaxWidth().height(((variants.size + 5) / 6 * 48 + 16).coerceIn(64, 260).dp)
            .clip(RoundedCornerShape(18.dp)).background(DefaultDesign.colors.raised).padding(8.dp)) {
            items(variants, key = { it.text }) { emoji -> EmojiCell(emoji, { choose(emoji.text) }, {}) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun EmojiCell(emoji: UnicodeEmoji, choose: () -> Unit, variants: () -> Unit) {
    val height = maxOf(48.dp, with(LocalDensity.current) { 28.sp.toDp() + 12.dp })
    Box(Modifier.fillMaxWidth().height(height).combinedClickable(onClick = choose, onLongClick = variants)
        .semantics { contentDescription = emoji.name }, contentAlignment = Alignment.Center) {
        Text(emoji.text, fontSize = 25.sp)
    }
}

@Composable private fun EmojiPageIndicator(pager: PagerState, count: Int, name: String, onPrevious: () -> Unit, onNext: () -> Unit) {
    val colors = DefaultDesign.colors
    val page = pager.currentPage + pager.currentPageOffsetFraction
    val position by animateFloatAsState(page, tween(VectorMotionSpec.duration(170, LocalAppearance.current)), label = "Emoji category indicator")
    Canvas(Modifier.fillMaxWidth().height(20.dp).semantics {
        contentDescription = "Emoji categories"; stateDescription = "$name, ${(page + .5f).toInt() + 1} of $count"
        customActions = listOf(CustomAccessibilityAction("Previous category") { onPrevious(); true }, CustomAccessibilityAction("Next category") { onNext(); true })
    }) {
        val slot = minOf(14.dp.toPx(), size.width / (count + 2))
        val start = (size.width - slot * count) / 2
        repeat(count) { index ->
            val selection = (1f - abs(position - index)).coerceIn(0f, 1f)
            val width = slot * (.22f + .55f * selection)
            val height = 3.dp.toPx()
            drawRoundRect(lerp(colors.secondary.copy(alpha = .32f), colors.accent, selection),
                Offset(start + slot * index + (slot - width) / 2, (size.height - height) / 2), Size(width, height), CornerRadius(height / 2))
        }
    }
}

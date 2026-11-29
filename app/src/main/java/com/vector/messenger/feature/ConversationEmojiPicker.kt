package com.vector.messenger.feature

import android.content.Context
import android.icu.text.BreakIterator
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.*
import com.vector.core.media.CustomEmoji
import com.vector.messenger.design.*
import kotlinx.coroutines.*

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConversationEmojiPicker(onInsert: (String) -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("emoji_recents", Context.MODE_PRIVATE) }
    var catalogError by remember { mutableStateOf(false) }
    var catalogRetry by remember { mutableIntStateOf(0) }
    val catalog by produceState<List<UnicodeEmoji>>(emptyList(), catalogRetry) {
        catalogError = false
        try { value = withContext(Dispatchers.IO) {
            var group = "Emoji"
            context.assets.open("emoji-test.txt").bufferedReader().useLines { lines -> lines.mapNotNull { line ->
                if (line.startsWith("# group:")) group = line.substringAfter(":").trim()
                if (!line.substringBefore('#').contains("; fully-qualified")) null else {
                    val points = line.substringBefore(';').trim().split(Regex("\\s+")).map { it.toInt(16) }.toIntArray()
                    UnicodeEmoji(String(points, 0, points.size), line.substringAfter('#').trim().substringAfter(' ').substringAfter(' '), group)
                }
            }.toList() }
        } } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { catalogError = true }
    }
    var recent by remember { mutableStateOf(preferences.getString("items", "").orEmpty().split('|').filter(String::isNotBlank).take(40)) }
    var category by rememberSaveable { mutableStateOf("Smileys & Emotion") }
    var query by rememberSaveable { mutableStateOf("") }
    var variants by remember { mutableStateOf<List<UnicodeEmoji>>(emptyList()) }
    fun choose(emoji: String) {
        onInsert(emoji); variants = emptyList()
        recent = (listOf(emoji) + recent.filterNot { it == emoji }).take(40)
        preferences.edit().putString("items", recent.joinToString("|")).apply()
    }
    Column(Modifier.fillMaxSize().semantics { paneTitle = "Unicode emoji" }) {
        DefaultInput(query, { query = it }, "Search emoji", Modifier.fillMaxWidth())
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            (listOf("Recent") + catalog.map { it.category }.distinct()).forEach { name ->
                DefaultAction(name, { category = name; variants = emptyList() }, Modifier.semantics { selected = category == name }, emphasized = category == name, compact = true)
            }
        }
        val entries = remember(catalog, category, query, recent, variants) {
            if (variants.isNotEmpty()) variants else if (query.isNotBlank()) catalog.filter { it.name.contains(query.trim(), true) || it.text == query.trim() }
            else if (category == "Recent") recent.mapNotNull { text -> catalog.find { it.text == text } }
            else catalog.filter { it.category == category && withoutTone(it.text) == it.text }
        }
        if (variants.isNotEmpty()) DefaultAction("Back to emoji", { variants = emptyList() }, compact = true)
        if (catalogError) DefaultAction("Reload emoji", { catalogRetry++ }, compact = true)
        else if (entries.isEmpty()) Text(if (catalog.isEmpty()) "Loading emoji…" else "No emoji here yet.", color = DefaultDesign.colors.secondary)
        LazyVerticalGrid(GridCells.Adaptive(46.dp), Modifier.weight(1f)) {
            items(entries, key = { it.text }) { emoji ->
                Box(Modifier.height(46.dp).combinedClickable(onClick = { choose(emoji.text) }, onLongClick = {
                    variants = catalog.filter { withoutTone(it.text) == withoutTone(emoji.text) }
                }).semantics { contentDescription = emoji.name }, contentAlignment = Alignment.Center) { Text(emoji.text, fontSize = 25.sp) }
            }
        }
    }
}

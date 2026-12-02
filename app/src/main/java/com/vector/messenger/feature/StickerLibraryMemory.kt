package com.vector.messenger.feature

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import com.vector.core.media.TelegramMedia
import com.vector.messenger.telegram.StickerPack

internal data class StickerLibraryPage(val stickers: List<TelegramMedia> = emptyList(), val packs: List<StickerPack> = emptyList(),
    val pack: StickerPack? = null, val offset: Int = 0, val more: Boolean = false)

/** Presentation cache owned by the conversation's existing session key, never a second repository. */
internal class StickerLibraryMemory(custom: Boolean = false) {
    var source by mutableStateOf(if (custom) "Suggested" else "Recent")
    var packId by mutableStateOf<Long?>(null)
    var installed by mutableStateOf<List<StickerPack>?>(null)
    var favorites by mutableStateOf<Set<Int>?>(null)
    var initialized by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    val pages = mutableStateMapOf<String, StickerLibraryPage>()
    private val grids = linkedMapOf<String, LazyGridState>()
    val strip = LazyListState()
    fun grid(key: String): LazyGridState {
        grids[key]?.let { return it }
        if (grids.size >= 48) grids.remove(grids.keys.first())
        return LazyGridState().also { grids[key] = it }
    }
    fun put(key: String, page: StickerLibraryPage) {
        if (key !in pages && pages.size >= 32) pages.keys.firstOrNull { it != "Recent" && it != "Favorites" }?.let { pages.remove(it); grids.remove(it) }
        pages[key] = page
    }
    fun changed(type: String) {
        when (type) {
            "updateRecentStickers" -> pages.remove("Recent")
            "updateFavoriteStickers" -> { pages.remove("Favorites"); favorites = null }
            "updateStickerSet", "updateInstalledStickerSets", "refresh" -> { pages.clear(); installed = null; favorites = null }
            else -> return
        }
        revision++
    }
}

/** Bounded session-owned result/grid retention across floating-window and tab changes. */
internal class GifLibraryMemory {
    var query = ""
    val pages = linkedMapOf<String, com.vector.messenger.telegram.GifPage>()
    private val grids = linkedMapOf<String, LazyGridState>()
    fun grid(query: String) = grids.getOrPut(query) {
        if (grids.size >= 8) grids.remove(grids.keys.first())
        LazyGridState()
    }
    fun put(query: String, page: com.vector.messenger.telegram.GifPage) {
        if (query !in pages && pages.size >= 8) pages.remove(pages.keys.first())
        pages[query] = page
    }
}

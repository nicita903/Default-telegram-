package com.vector.messenger

import com.vector.core.*
import com.vector.core.media.*
import com.vector.messenger.feature.search.*
import org.junit.Test

class GlobalSearchTest {
    private val message = Message(4, 17, "", "", Delivery.Received)
    private val song = TelegramMedia(MediaKind.Audio, MediaFile(12), "River.mp3", "audio/mpeg",
        artist = "Cedar", album = "Nightfall")

    @Test fun recentTerms() {
        val history = listOf("River", "Nightfall")
        check(recentQueries(history, "  ") == history)
        check(recentQueries(history, " nightFALL ") == listOf("nightFALL", "River"))
        check((1..30).fold(emptyList<String>()) { old, i -> recentQueries(old, i.toString()) } ==
            (30 downTo 7).map { it.toString() })
    }

    @Test fun categories() {
        check(GlobalCategory.People.accepts(ChatKind.Contact))
        check(!GlobalCategory.People.accepts(ChatKind.Channel))
        check(!GlobalCategory.Groups.searchesMessages)
        check(!GlobalCategory.Files.searchesChats)
        for ((kind, category) in listOf(MediaKind.Audio to GlobalCategory.Music,
            MediaKind.Voice to GlobalCategory.Voice, MediaKind.Document to GlobalCategory.Files,
            MediaKind.Video to GlobalCategory.Media, MediaKind.Photo to GlobalCategory.Media)) {
            val hit = message.copy(media = song.copy(kind = kind))
            check(GlobalCategory.entries.filter { it.includes(hit) }.toSet() ==
                setOf(GlobalCategory.All, GlobalCategory.Messages, category))
        }
    }

    @Test fun metadata() {
        val hit = message.copy(media = song)
        for (term in listOf("cedar", "River", "FALL")) check(matchesSearchMessage(hit, term))
        check(!matchesSearchMessage(hit, "   "))
        val link = message.copy(linkPreview = MessageLinkPreview("https://example.org", "A guide", "Walking routes"))
        check(GlobalCategory.Links.includes(link) && matchesSearchMessage(link, "routes"))
        check(GlobalCategory.Links.includes(message.copy(text = "see t.me/example")))
    }

    @Test fun excludedMessages() {
        for (hit in listOf(message.copy(isService = true), message.copy(restricted = true))) {
            check(!matchesSearchMessage(hit.copy(media = song), "river"))
            check(GlobalCategory.entries.none { it.includes(hit.copy(media = song)) })
        }
    }
}

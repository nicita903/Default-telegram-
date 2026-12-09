package com.vector.messenger.performance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.vector.core.media.TelegramMedia
import com.vector.core.profile.ProfilePhoto
import com.vector.messenger.design.DefaultAction
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.feature.profile.*
import com.vector.messenger.telegram.TelegramPost

@Composable
internal fun PersonalProfileFixture(photos: List<TelegramMedia>) {
    val identities = remember {
        List(2) { index ->
            ProfileIdentity(ProfileIdentityKey("telegram", "fixture-$index"), "Fixture profile ${index + 1}",
                "fixture_$index", "Synthetic profile", null, ProfileCapabilities(setOf(ProfileFieldCapability.Photo),
                    setOf(ProfilePostCapability.Read, ProfilePostCapability.Publish)))
        }
    }
    val posts = remember(photos) {
        List(80) { index ->
            val media = photos[index % photos.size]
            val photo = ProfilePhoto(media.file.id, media.file.path)
            TelegramPost(index + 1, 1, 0, "Fixture photo ${index + 1}", photo, photo, false,
                media.width, media.height, canDelete = false, canRemove = false, posted = true, pending = false,
                protected = false, viewCount = 100L + index, reactionCount = index.toLong())
        }
    }
    var open by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(identities.first().key.saveKey) }
    var index by remember { mutableIntStateOf(-1) }
    var controls by remember { mutableStateOf(true) }
    BackHandler(open) { if (index >= 0) index = -1 else open = false }
    Box(Modifier.fillMaxSize()) {
        if (open) ProfileIdentityPager(identities, selected, { selected = it.saveKey }) { identity ->
            PersonalPostsGrid(identity.key.saveKey, posts, true, false, null, false, {}, {},
                onPost = { index = it.id - 1 }, thumbnailPath = { it.thumbnail?.localPath }) {
                PersonalProfileHeader(identity, true, changePhoto = {}, edit = {}, share = {}, create = {})
            }
        } else DefaultAction("Open fixture profile", { open = true }, Modifier.align(Alignment.Center))
        if (index >= 0) {
            val post = posts[index]
            Box(Modifier.fillMaxSize().background(profileCanvas()).testTag("personal_story_viewer")) {
                PersonalStoryMedia(post, post.file?.localPath, null, controls, PaddingValues(),
                    { controls = !controls }, { index = -1 }, { index = (index + it).coerceIn(posts.indices) })
                if (controls) Text(post.caption, Modifier.align(Alignment.BottomCenter), color = DefaultDesign.colors.text)
            }
        }
    }
}

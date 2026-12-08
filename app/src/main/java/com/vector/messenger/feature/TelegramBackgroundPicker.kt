package com.vector.messenger.feature

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import com.vector.messenger.telegram.TelegramBackgroundChoice
import com.vector.messenger.telegram.TelegramBackgroundOptions
import kotlinx.coroutines.*

@Composable internal fun TelegramBackgroundPicker(vm: PreferencesViewModel, key: String?, dismiss: () -> Unit, apply: (ChatWallpaper) -> Unit) {
    var dark by remember { mutableStateOf(true) }
    var options by remember { mutableStateOf<TelegramBackgroundOptions?>(null) }
    var preview by remember { mutableStateOf<ChatWallpaper?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun choose(choice: TelegramBackgroundChoice) {
        busy = true; error = null; preview = null; selected = choice.title
        scope.launch {
            try { preview = vm.telegramBackgrounds.importBackground(choice) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "This background could not be loaded. Try another." }
            finally { busy = false }
        }
    }
    LaunchedEffect(key, dark) {
        options = null; preview = null; selected = null; error = null; busy = true
        try {
            val loaded = vm.telegramBackgrounds.options(key, dark)
            options = loaded
            // Show the actual chat/account wallpaper first when TDLib exposes it.
            if (loaded.hasSelected) loaded.choices.firstOrNull()?.let {
                selected = it.title; preview = vm.telegramBackgrounds.importBackground(it)
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Telegram backgrounds unavailable. Try again when connected." }
        finally { busy = false }
    }
    DefaultFloatingWorkspace(true, "Telegram backgrounds", dismiss) {
        Column(Modifier.fillMaxSize().background(DefaultDesign.colors.panel).padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Telegram backgrounds", Modifier.weight(1f), color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleLarge)
                DefaultAction("Close", dismiss)
            }
            SettingsSegments("", listOf("Dark", "Light"), if (dark) 0 else 1) { if (!busy) dark = it == 0 }
            preview?.let { AppearancePreview(it) }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                if (options?.hasSelected == false) item {
                    SettingsNote("Choose an original Telegram background below. A background saved only in another app may not be available here.")
                }
                if (options?.choices?.isEmpty() == true) item { SettingsNote("No Telegram backgrounds are available for this account yet.") }
                items(options?.choices.orEmpty(), key = { it.title }) { choice ->
                    CompactSettingsRow(choice.title, icon = SettingsIcons.Palette, enabled = !busy,
                        selected = selected == choice.title, subtitle = if (selected == choice.title) "Selected" else "Tap to preview",
                        leading = { TelegramBackgroundThumbnail(choice) }) { choose(choice) }
                }
                error?.let { item { SettingsNote(it) } }
            }
            if (busy) Text("Loading background…", Modifier.padding(vertical = 8.dp), color = DefaultDesign.colors.secondary)
            Text("Only changes Default. Motion becomes still; freeform colors use a static gradient.", Modifier.padding(vertical = 8.dp), color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
            DefaultAction("Use this background", { preview?.let(apply) }, enabled = preview != null && !busy, emphasized = true)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable private fun TelegramBackgroundThumbnail(choice: TelegramBackgroundChoice) {
    val thumbnail = remember(choice) {
        runCatching {
            val encoded = choice.data.optJSONObject("document")?.optJSONObject("minithumbnail")?.optString("data").orEmpty()
            if (encoded.isEmpty()) null else Base64.decode(encoded, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }.getOrNull()
    }
    Box(Modifier.size(48.dp, 60.dp).clip(RoundedCornerShape(8.dp)).background(DefaultDesign.colors.raised)) {
        if (thumbnail != null) Image(thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else DesignIcon(SettingsIcons.Palette, null, Modifier.align(androidx.compose.ui.Alignment.Center).size(22.dp), tint = DefaultDesign.colors.secondary)
    }
}

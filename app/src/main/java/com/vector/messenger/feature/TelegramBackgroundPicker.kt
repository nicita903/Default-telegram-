package com.vector.messenger.feature

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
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
    LaunchedEffect(key, dark) {
        options = null; preview = null; selected = null; error = null; busy = true
        try { options = vm.telegramBackgrounds.options(key, dark) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Telegram backgrounds unavailable. Your current background is unchanged." }
        finally { busy = false }
    }
    DefaultDialog("Use Telegram Background", dismiss) {
        SettingsSegments("Telegram theme", listOf("Dark", "Light"), if (dark) 0 else 1) { if (!busy) dark = it == 0 }
        preview?.let { AppearancePreview(it) }
        if (options?.hasSelected == false) SettingsNote("No selected background is exposed by this TDLib session. A wallpaper saved only inside another Telegram app may not be shared. You can choose an available installed background below.")
        if (options?.choices?.isEmpty() == true) SettingsNote("No Telegram background is currently available. Your Default background is unchanged.")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 230.dp)) {
            items(options?.choices.orEmpty(), key = { it.title }) { choice ->
                CompactSettingsRow(choice.title, if (selected == choice.title) "Preview" else "Choose", icon = SettingsIcons.Palette, enabled = !busy) {
                    busy = true; error = null; preview = null; selected = null
                    scope.launch {
                        try { preview = vm.telegramBackgrounds.importBackground(choice); selected = choice.title }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: "Background could not be imported. Your current background is unchanged." }
                        finally { busy = false }
                    }
                }
            }
        }
        SettingsNote("Read-only import into Default. Telegram settings stay unchanged. Motion is flattened; freeform gradients use a static color approximation. Vector and inverted patterns show an unavailable state.")
        if (busy) Text("Loading Telegram background…", color = DefaultDesign.colors.secondary)
        error?.let { SettingsNote(it) }
        DefaultAction("Apply background", { preview?.let(apply) }, enabled = preview != null && !busy, emphasized = true)
    }
}

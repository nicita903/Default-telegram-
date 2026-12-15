package com.vector.messenger.feature

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.content.Context
import android.widget.Toast
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import com.vector.messenger.calling.*
import com.vector.messenger.design.*
import com.vector.messenger.notifications.NotificationSettings
import com.vector.messenger.sound.DefaultSounds
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

object SettingsRoutes {
    const val Search = "settings/search"
    const val Category = "settings/category/{section}?focus={focus}"
    val menuCategories = listOf("appearance", "privacy", "sounds", "notifications", "devices", "storage")

    internal fun target(section: String, focus: String): Pair<String, String> = when {
        section == "home" -> "appearance" to focus
        section == "motion" -> "appearance" to focus.ifEmpty { "motion" }
        section == "calling" && focus in listOf("ringtone", "ring_volume", "call_effects") -> "sounds" to focus
        section == "calling" && focus in listOf("full_screen", "call_proximity") -> "notifications" to focus
        section == "calling" -> "privacy" to focus
        section == "messaging" -> "storage" to focus
        section == "tg_downloads" -> "storage" to "tg_downloads"
        section == "tg_antidelete" -> "privacy" to "tg_antidelete"
        section.startsWith("tg_notifications") -> "notifications" to focus.ifEmpty { section }
        else -> section to focus
    }

    fun category(section: String, focus: String = "") = target(section, focus).let { (page, anchor) ->
        "settings/category/$page?focus=$anchor"
    }

    fun title(section: String, focus: String = "") = when (val page = target(section, focus).first) {
        "appearance" -> "Appearance"
        "privacy" -> "Privacy"
        "sounds" -> "Sounds"
        "notifications" -> "Alerts"
        "devices" -> "Devices"
        "storage" -> "Storage"
        "about" -> "About Default"
        else -> telegramSettingLinks.firstOrNull { it.route == page }?.title ?: "Settings"
    }
}

internal data class SettingSearchResult(val id: String, val title: String, val page: String, val aliases: String) {
    val destination get() = SettingsRoutes.category(page, id)
}

private val settingsCatalog = buildList {
    fun group(page: String, vararg entries: Triple<String, String, String>) {
        entries.forEach { (id, name, aliases) -> add(SettingSearchResult(id, name, page, aliases)) }
    }
    group("appearance",
        Triple("typography", "Typography", "fonts weight message text size line spacing Manrope Inter Roboto Rubik Nunito Sans Montserrat"),
        Triple("icons", "Icons", "monochrome subtle accent colors"),
        Triple("accent", "Accent Color", "custom color palette hex"),
        Triple("app_background", "Application Background", "AMOLED graphite aurora solid theme"),
        Triple("chat_background", "Chat Background", "wallpaper image photo pattern gradient blur brightness"),
        Triple("messages", "Message styling", "text size bubble corners tint chat density"),
        Triple("composer", "Composer", "message input buttons customization"),
        Triple("effects", "Visual Effects", "interface transparency"),
        Triple("reset_appearance", "Reset Appearance", "restore defaults"),
        Triple("speed", "Animation speed", "motion reduced animation"),
        Triple("blur", "Blur intensity", "glass diffusion"),
        Triple("haptic", "Haptic feedback", "touch vibration"),
        Triple("modules", "Module gestures", "navigation menu swipe hold"),
        Triple("pull", "Pull-down search", "open search"),
        Triple("dismiss", "Swipe-down dismissal", "close search"),
        Triple("fast", "Fast Chat/Music switching", "horizontal search swipe"),
        Triple("distance", "Swipe activation distance", "navigation threshold"),
        Triple("hold", "Hold duration", "navigation gesture"),
        Triple("pull_distance", "Pull-down threshold", "search distance"),
        Triple("sensitivity", "Horizontal swipe sensitivity", "search switching"),
        Triple("auto_lock", "Automatic search locking", "query text"),
        Triple("lock_visible", "Lock indicator visibility", "search"),
        Triple("lock_feedback", "Lock feedback", "search resistance elastic"))
    group("about", Triple("about", "About Default", "version account encryption"))
    group("sounds",
        Triple("message_sounds", "Message sounds", "in app audio"),
        Triple("send_sound", "Sent messages", "send sound"),
        Triple("receive_sound", "Received messages", "receive sound"),
        Triple("error_sound", "Failed messages", "message error sound"),
        Triple("volume", "Volume", "in app sound volume"),
        Triple("interface_sound", "Interface sounds", "ui audio"),
        Triple("ringtone", "Ringtone", "incoming call android sound"),
        Triple("call_effects", "Call sound effects", "ringback connecting busy disconnect"),
        Triple("ring_volume", "Ringtone volume", "system ring silent do not disturb"))
    group("notifications",
        Triple("notification_enabled", "Notifications", "local message alerts delivery"),
        Triple("notification_previews", "Message previews", "hide message content identity"),
        Triple("notification_groups", "Group alerts", "local group notifications"),
        Triple("tg_notifications_private", "Private chat notifications", "telegram scope messages preview sound"),
        Triple("tg_notifications_groups", "Group chat notifications", "telegram scope messages preview sound"),
        Triple("tg_notifications_channels", "Channel notifications", "telegram scope messages preview sound"),
        Triple("full_screen", "Lock-screen calls", "display full screen incoming"),
        Triple("call_proximity", "Proximity during earpiece calls", "sensor screen ear display"),
        Triple("notification_access", "Notification permissions", "Android system delivery"),
        Triple("notification_channels", "Notification channels", "Android system messages groups mentions vibration sound"))
    group("storage",
        Triple("cache", "Storage usage", "app disk cache telegram media database size bytes"),
        Triple("video_autoplay", "Autoplay cached video circles", "video notes media"))
    group("privacy", Triple("verification", "Encryption verification", "call four emoji security key fingerprint"))
    telegramSettingLinks.filterNot { it.route.startsWith("tg_notifications") }.forEach { link ->
        val destination = SettingsRoutes.target(link.route, link.route).first
        add(SettingSearchResult(link.route, link.title, destination, "${link.words} ${link.group}"))
    }
}

internal fun searchSettings(query: String): List<SettingSearchResult> {
    val words = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    return settingsCatalog.filter { entry ->
        val text = "${entry.title} ${SettingsRoutes.title(entry.page)} ${entry.aliases}"
        words.all { text.contains(it, ignoreCase = true) }
    }
}

@Composable
fun SettingsScreen(
    viewModel: PreferencesViewModel,
    onNavigate: (String) -> Unit,
    page: String,
    focus: String = "",
    soundEngine: DefaultSounds? = null,
) {
    val (section, anchor) = SettingsRoutes.target(page, focus)
    var highlight by remember(page, anchor) { mutableStateOf(anchor) }
    LaunchedEffect(page, anchor) {
        if (anchor.isNotEmpty()) {
            delay(1800)
            highlight = ""
        }
    }
    CompositionLocalProvider(LocalSettingsHighlight provides settingsCatalog.firstOrNull { it.id == highlight }?.title.orEmpty()) {
        when (section) {
            "search" -> SearchSettings(onNavigate)
            "appearance" -> PersonalizationSettings(viewModel, onNavigate, anchor)
            "privacy" -> TelegramPrivacyIndex(viewModel, onNavigate, anchor)
            "tg_ghost" -> PrivacyScreen(emptyList(), viewModel, focus = anchor, showMaster = false)
            "sounds" -> SoundSettingsPage(viewModel, soundEngine, anchor)
            "notifications" -> AlertSettingsPage(viewModel, anchor)
            "storage" -> StorageSettingsPage(viewModel, onNavigate, anchor)
            "about" -> AboutSettings()
            else -> TelegramSettingsPage(section, viewModel, onNavigate)
        }
    }
}

@Composable
private fun SearchSettings(onNavigate: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { requester.requestFocus(); keyboard?.show() }
    val results = remember(query) { searchSettings(query) }
    Column(Modifier.fillMaxSize().excludeModuleGestures().padding(horizontal = 20.dp).testTag("settings_search")) {
        DefaultInput(query, { query = it }, "Search settings…",
            Modifier.fillMaxWidth().focusRequester(requester), leadingIcon = MaterialSymbols.Search,
            framed = false, surface = Color.Transparent)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (results.isEmpty()) item { SettingsNote("No matching settings") }
            items(results, key = { it.id }) { result ->
                CompactSettingsRow(result.title, icon = SettingsIcons.entry(result.id, result.page), subtitle = SettingsRoutes.title(result.page)) {
                    keyboard?.hide()
                    onNavigate(result.destination)
                }
            }
        }
    }
}

@Composable
private fun FlatSettingsPage(anchor: String, section: Int, content: LazyListScope.() -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(anchor, section) { if (anchor.isNotEmpty()) list.scrollToItem(section) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp).testTag("settings_scroll"),
        state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp), content = content)
}

@Composable
private fun SoundSettingsPage(vm: PreferencesViewModel, engine: DefaultSounds?, focus: String) {
    val sounds by vm.sounds.collectAsStateWithLifecycle()
    val calls = LocalVoiceCalls.current
    val callSettings by remember(calls) { calls?.settings?.state ?: MutableStateFlow(CallSettings()) }.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    fun ringtoneLabel(): String = manager.getNotificationChannel(CALL_CHANNEL)?.let { channel ->
        when (channel.sound) {
            null -> "Silent"
            android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE) -> "System default"
            else -> "Custom"
        }
    } ?: "Android"
    var ringtone by remember { mutableStateOf(ringtoneLabel()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ringtone = ringtoneLabel() }
    val section = when (focus) {
        "interface_sound" -> 1
        "ringtone", "ring_volume", "call_effects" -> 2
        else -> 0
    }
    FlatSettingsPage(focus, section) {
        item("message_sounds") {
            SettingsHeading("Messages")
            SettingsGroup {
                SettingToggle("Message sounds", sounds.messages) { vm.soundPreference { p -> p.copy(messages = it) } }
                SoundToggle("Sent messages", sounds.send, engine, DefaultSounds.Cue.Send) { vm.soundPreference { p -> p.copy(send = it) } }
                SoundToggle("Received messages", sounds.receive, engine, DefaultSounds.Cue.Receive) { vm.soundPreference { p -> p.copy(receive = it) } }
                SoundToggle("Failed messages", sounds.errors, engine, DefaultSounds.Cue.Error) { vm.soundPreference { p -> p.copy(errors = it) } }
                SettingsStepSlider("Volume", sounds.volume, (0..100 step 5).toList(), "%") { vm.soundPreference { p -> p.copy(volume = it) } }
            }
        }
        item("interface") {
            SettingsHeading("Interface")
            SoundToggle("Interface sounds", sounds.interfaceSounds, engine, DefaultSounds.Cue.Menu) { vm.soundPreference { p -> p.copy(interfaceSounds = it) } }
        }
        item("call_sounds") {
            SettingsHeading("Call sounds")
            SettingsGroup {
                CompactSettingsRow("Ringtone", ringtone, CallIcons.Phone) { context.openSettings(channelIntent(context, CALL_CHANNEL)) }
                if (calls != null) SettingToggle("Call sound effects", callSettings.effects) { value ->
                    calls.settings.update { it.copy(effects = value) }
                }
                CompactSettingsRow("Ringtone volume", "Android", SettingsIcons.Speaker) { context.openSettings(Intent(Settings.ACTION_SOUND_SETTINGS)) }
            }
        }
    }
}

@Composable
private fun SoundToggle(title: String, checked: Boolean, engine: DefaultSounds?, cue: DefaultSounds.Cue, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        if (engine != null) {
            DefaultIconControl(MaterialSymbols.PlayArrow, "Preview $title", onClick = { engine.preview(cue) })
        }
        Box(Modifier.weight(1f)) { SettingToggle(title, checked, change) }
    }
}

@Composable
internal fun SettingToggle(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    CompactSettingsRow(title, checked = checked, leading = {}) { change(!checked) }
}

@Composable
internal fun SettingsStepSlider(title: String, value: Int, options: List<Int>, unit: String = "",
    names: List<String>? = null, change: (Int) -> Unit) {
    val values = (options + value).distinct().sorted()
    val label = names?.getOrNull(options.indexOf(value)) ?: "$value$unit"
    SettingsValueSlider(title, label, values.indexOf(value), values.size) { change(values[it]) }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun AlertSettingsPage(vm: PreferencesViewModel, focus: String) {
    val repo = vm.telegram
    val state by repo.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    val calls = LocalVoiceCalls.current
    val callSettings by remember(calls) { calls?.settings?.state ?: MutableStateFlow(CallSettings()) }.collectAsStateWithLifecycle()
    val proximity = remember(context) { CallProximityController.supported(context) }
    var fullScreen by remember { mutableStateOf(Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        fullScreen = Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()
    }
    val requester = remember(focus) { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val scope = when {
        focus.startsWith("tg_notifications") -> 1
        focus in listOf("full_screen", "call_proximity") -> 2
        focus in listOf("notification_access", "notification_channels") -> 3
        else -> 0
    }
    fun anchored(section: Int): Modifier = if (scope == section) Modifier.bringIntoViewRequester(requester) else Modifier
    RefreshTelegramSettings(repo, "tg_notifications", state.account)
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).verticalScroll(rememberScrollState()).testTag("settings_scroll")) {
        NotificationSettings(vm, beforeSystem = {
            Column(anchored(1)) {
                SettingsHeading("Chat notifications")
                SettingsGroup { TelegramNotificationScopes(repo, state, focus) }
            }
            if (Build.VERSION.SDK_INT >= 34 || (proximity && calls != null)) Column(anchored(2)) {
                SettingsHeading("Call notifications")
                SettingsGroup {
                    if (Build.VERSION.SDK_INT >= 34) CompactSettingsRow(
                        "Lock-screen calls", if (fullScreen) "Allowed" else "Restricted", SettingsIcons.Lock
                    ) {
                        context.openSettings(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}")))
                    }
                    if (proximity && calls != null) SettingToggle("Proximity during earpiece calls", callSettings.proximity) { value ->
                        calls.settings.update { it.copy(proximity = value) }
                    }
                }
            }
        }, systemExtras = {
            Column(anchored(3)) {
                var channels by rememberSaveable { mutableStateOf(false) }
                CompactSettingsRow("Notification channels", "Android", SettingsIcons.Bell) { channels = true }
                if (channels) DefaultDialog("Notification channels", { channels = false }) {
                    listOf("Messages" to "messages_v1", "Groups" to "groups_v1", "Mentions" to "mentions_v1").forEach { (name, id) ->
                        CompactSettingsRow(name, icon = SettingsIcons.Bell) { context.openSettings(channelIntent(context, id)) }
                    }
                }
            }
        })
        Spacer(Modifier.height(28.dp))
    }
    LaunchedEffect(scope) {
        if (scope != 0 && (scope != 2 || Build.VERSION.SDK_INT >= 34 || (proximity && calls != null))) {
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
}

@Composable
private fun StorageSettingsPage(vm: PreferencesViewModel, onNavigate: (String) -> Unit, focus: String) {
    val repo = vm.telegram
    val state by repo.state.collectAsStateWithLifecycle()
    val video = com.vector.messenger.feature.video.LocalVideoNotes.current
    val autoplay by remember(video) { video?.autoplay ?: MutableStateFlow(false) }.collectAsStateWithLifecycle()
    RefreshTelegramSettings(repo, "tg_downloads", state.account)
    val section = when (focus) {
        "tg_downloads" -> 1
        "video_autoplay" -> if (video != null) 2 else 0
        else -> 0
    }
    FlatSettingsPage(focus, section) {
        item("usage") {
            SettingsGroup {
                SettingsStoragePanel(vm)
                CompactSettingsRow("Manage cache", icon = MaterialSymbols.CleaningServices) { onNavigate(SettingsRoutes.category("tg_cache")) }
            }
        }
        item("downloads") {
            SettingsHeading("Automatic downloads")
            SettingsGroup { DownloadSettings(repo, state) }
        }
        if (video != null) item("media") {
            SettingsHeading("Media")
            SettingToggle("Autoplay cached video circles", autoplay, video::autoplay)
        }
    }
}

@Composable
private fun AboutSettings() {
    val context = LocalContext.current
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(DefaultDesign.horizontalPadding)) {
        SettingsHeading("Default · $version")
        SettingsGroup {
            SettingsNote("Appearance preferences are stored on this device. Manage your Telegram session in Account.")
            SettingsNote("Only supported Telegram Secret Chats offer end-to-end encryption for messages.")
        }
    }
}

private const val CALL_CHANNEL = "telegram_incoming_calls_v1"

private fun channelIntent(context: Context, id: String) = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    .putExtra(Settings.EXTRA_CHANNEL_ID, id)

private fun Context.openSettings(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: android.content.ActivityNotFoundException) {
        Toast.makeText(this, "Android could not open these settings.", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, "Android could not open these settings.", Toast.LENGTH_SHORT).show()
    }
}

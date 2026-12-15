package com.vector.messenger.feature

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.content.edit
import org.json.JSONObject
import com.vector.core.identity.CoreIdentityCodec

@Singleton
class AppearanceStore @Inject constructor(@ApplicationContext context: Context) : AppearancePreferences {
    private val prefs = context.getSharedPreferences("appearance_v2", Context.MODE_PRIVATE)
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var dirty = false
    private val persistPending = Runnable { flush() }
    private fun nullableColor(key: String) = if (prefs.contains(key)) prefs.getLong(key, 0) else null
    private fun readMessageStyle(direction: String): MessageStyleOverrides {
        fun value(key: String) = "message.$direction.$key".let { if (prefs.contains(it)) prefs.getInt(it, 0) else null }
        return MessageStyleOverrides(value("corners"), value("opacity"), value("textSize"))
    }
    private fun readComposer(): ComposerAppearance = runCatching {
        val json = JSONObject(prefs.getString("composer.appearance", "{}")!!)
        fun order(key: String): List<ComposerPart> = json.optJSONArray(key)?.let { array -> (0 until array.length()).mapNotNull { i -> runCatching { ComposerPart.valueOf(array.getString(i)) }.getOrNull() } } ?: if (key == "message") DefaultMessageComposerOrder else DefaultComposerOrder
        fun color(key: String) = if (json.has(key)) json.getLong(key) else null
        ComposerAppearance(style = runCatching { ComposerStyle.valueOf(json.optString("style")) }.getOrDefault(ComposerStyle.Adaptive),
            adaptiveOrder = order("adaptive"), messageOrder = order("message"), draftBelow = json.optBoolean("below"),
            background = color("background"), text = color("text"), placeholder = color("placeholder"), buttons = color("buttons"), primary = color("primary"), send = color("send"),
            buttonSize = json.optInt("buttonSize", 1), radius = if (json.has("radius")) json.getInt("radius") else null, opacity = if (json.has("opacity")) json.getInt("opacity") else null,
            attachmentColor = color("attachment"), emojiColor = color("emoji"), keyboardColor = color("keyboard")).normalized()
    }.getOrDefault(ComposerAppearance())
    private fun wallpaper(json: JSONObject) = ChatWallpaper(
        kind = runCatching { WallpaperKind.valueOf(json.optString("kind")) }.getOrDefault(WallpaperKind.Default),
        color = json.optLong("color", 0xFF101722), secondColor = json.optLong("second", 0xFF202238),
        image = json.optString("image").takeIf(String::isNotBlank), dim = json.optInt("dim", 30), blur = json.optInt("blur", 0)).normalized()
    private fun readWallpaper() = runCatching { wallpaper(JSONObject(prefs.getString("wallpaper.global", "{}")!!)) }.getOrDefault(ChatWallpaper())
    private fun readOverrides(): Map<String, ChatWallpaper> = runCatching {
        val json = JSONObject(prefs.getString("wallpaper.chats", "{}")!!)
        json.keys().asSequence().mapNotNull { key -> runCatching { CoreIdentityCodec.chat(key); key to wallpaper(json.getJSONObject(key)) }.getOrNull() }.toMap()
    }.getOrDefault(emptyMap())
    private val mutable = MutableStateFlow(AppearanceSettings(
        theme = AppTheme.entries.firstOrNull { it.name == prefs.getString("appearance.theme", null) } ?: AppTheme.Dark,
        interfaceStyle = runCatching { InterfaceStyle.valueOf(prefs.getString("interfaceStyle", "AuroraGlass") ?: "AuroraGlass") }.getOrDefault(InterfaceStyle.AuroraGlass),
        modules = prefs.getBoolean("modules", true), distance = prefs.getInt("distance", 28),
        hold = prefs.getInt("hold", 180), haptics = prefs.getBoolean("haptics", true),
        zoom = prefs.getInt("zoom", 5), speed = prefs.getInt("speed", 100),
        pullSearch = prefs.getBoolean("pullSearch", true), pullDistance = prefs.getInt("pullDistance", 72),
        dismissSearch = prefs.getBoolean("dismissSearch", true),
        fastSearch = prefs.getBoolean("fastSearch", true), sensitivity = prefs.getInt("sensitivity", 100),
        autoLock = prefs.getBoolean("autoLock", true), lockVisible = prefs.getBoolean("lockVisible", true),
        elastic = prefs.getBoolean("elastic", true), compact = prefs.getBoolean("compact", true),
        accent = prefs.getInt("accent", 0), intensity = prefs.getInt("intensity", 100),
        appFont = TypefaceChoice.entries.find { it.name == prefs.getString("font.app", null) } ?: TypefaceChoice.Manrope,
        messageFont = TypefaceChoice.entries.find { it.name == prefs.getString("font.message", null) } ?: TypefaceChoice.Manrope,
        messageWeight = prefs.getInt("font.weight", 400), lineSpacing = prefs.getInt("font.leading", 100),
        iconTone = IconTone.entries.find { it.name == prefs.getString("icon.tone", null) } ?: IconTone.Subtle,
        reducedMotion = prefs.getBoolean("reducedMotion", false), typeScale = prefs.getInt("typeScale", 100),
        amoledBlack = prefs.getBoolean("amoledBlack", false), glassBlur = prefs.getInt("glassBlur", 2),
        customAccent = if (prefs.contains("accent.custom")) prefs.getLong("accent.custom", 0) else null,
        appBackground = runCatching { AppBackground.valueOf(prefs.getString("background.app", if (prefs.getBoolean("amoledBlack", false)) "Amoled" else "Default")!!) }.getOrDefault(AppBackground.Default),
        customBackground = prefs.getLong("background.custom", 0xFF121316), wallpaper = readWallpaper(), chatWallpapers = readOverrides(),
        messageTextSize = prefs.getInt("message.textSize", 1), bubbleCorners = prefs.getInt("message.corners", 1),
        bubbleTint = prefs.getInt("message.tint", 1), chatDensity = prefs.getInt("message.density", 1),
        transparency = prefs.getInt("appearance.transparency", if (prefs.getString("interfaceStyle", "AuroraGlass") == "Console") 0 else 2),
        hapticStrength = prefs.getInt("appearance.hapticStrength", if (prefs.getBoolean("haptics", true)) 2 else 0),
        incomingBubble = nullableColor("message.incomingBubble"), outgoingBubble = nullableColor("message.outgoingBubble"),
        incomingText = nullableColor("message.incomingText"), outgoingText = nullableColor("message.outgoingText"),
        messageSp = if (prefs.contains("message.sp")) prefs.getInt("message.sp", 16) else null,
        bubbleOpacity = if (prefs.contains("message.opacity")) prefs.getInt("message.opacity", 100) else null,
        composer = readComposer(),
        incomingStyle = readMessageStyle("incoming"), outgoingStyle = readMessageStyle("outgoing"),
    ).normalized())
    init {
        if (prefs.getString("interfaceStyle", "AuroraGlass") == "Console") prefs.edit {
            putString("interfaceStyle", InterfaceStyle.Standard.name)
            putInt("appearance.transparency", mutable.value.transparency)
        }
    }
    override val state = mutable.asStateFlow()
    @Synchronized
    override fun update(change: (AppearanceSettings) -> AppearanceSettings) {
        val next = change(mutable.value).normalized()
        if (next == mutable.value) return
        mutable.value = next
        dirty = true
        handler.removeCallbacks(persistPending)
        handler.postDelayed(persistPending, 180)
    }
    @Synchronized fun flush() {
        handler.removeCallbacks(persistPending)
        if (!dirty) return
        val next = mutable.value
        dirty = false
        prefs.edit { putString("interfaceStyle", next.interfaceStyle.name).putBoolean("modules", next.modules).putInt("distance", next.distance).putInt("hold", next.hold)
            .putBoolean("haptics", next.haptics).putInt("zoom", next.zoom).putInt("speed", next.speed)
            .putBoolean("pullSearch", next.pullSearch).putInt("pullDistance", next.pullDistance).putBoolean("dismissSearch", next.dismissSearch)
            .putBoolean("fastSearch", next.fastSearch).putInt("sensitivity", next.sensitivity)
            .putBoolean("autoLock", next.autoLock).putBoolean("lockVisible", next.lockVisible).putBoolean("elastic", next.elastic)
            .putBoolean("compact", next.compact).putInt("accent", next.accent).putInt("intensity", next.intensity)
            .putString("font.app", next.appFont.name).putString("font.message", next.messageFont.name)
            .putInt("font.weight", next.messageWeight).putInt("font.leading", next.lineSpacing).putString("icon.tone", next.iconTone.name)
            .putBoolean("reducedMotion", next.reducedMotion).putInt("typeScale", next.typeScale)
            .putBoolean("amoledBlack", next.amoledBlack).putInt("glassBlur", next.glassBlur)
            .putString("background.app", next.appBackground.name).putLong("background.custom", next.customBackground)
            .putString("appearance.theme", next.theme.name)
            .putInt("appearance.transparency", next.transparency).putInt("appearance.hapticStrength", next.hapticStrength)
            .putInt("message.textSize", next.messageTextSize).putInt("message.corners", next.bubbleCorners)
            .putInt("message.tint", next.bubbleTint).putInt("message.density", next.chatDensity)
            .putString("wallpaper.global", encodeWallpaper(next.wallpaper).toString())
            .putString("wallpaper.chats", JSONObject().apply { next.chatWallpapers.forEach { (key, value) -> put(key, encodeWallpaper(value)) } }.toString())
            // Removed controls: dropped on the next write so an old install cannot revive them.
            .remove("glassEffects").remove("glassOpacity")
            .remove("glassBorders").remove("reducedTransparency")
            next.customAccent?.let { putLong("accent.custom", it) } ?: remove("accent.custom")
            mapOf("message.incomingBubble" to next.incomingBubble, "message.outgoingBubble" to next.outgoingBubble,
                "message.incomingText" to next.incomingText, "message.outgoingText" to next.outgoingText).forEach { (key, value) -> if (value == null) remove(key) else putLong(key, value) }
            next.messageSp?.let { putInt("message.sp", it) } ?: remove("message.sp")
            next.bubbleOpacity?.let { putInt("message.opacity", it) } ?: remove("message.opacity")
            for ((direction, style) in listOf("incoming" to next.incomingStyle, "outgoing" to next.outgoingStyle)) {
                for ((name, value) in listOf("corners" to style.corners, "opacity" to style.opacity, "textSize" to style.textSize)) {
                    val key = "message.$direction.$name"
                    if (value == null) remove(key) else putInt(key, value)
                }
            }
            val c = next.composer
            putString("composer.appearance", JSONObject().put("style", c.style.name).put("adaptive", org.json.JSONArray(c.adaptiveOrder.map { it.name }))
                .put("message", org.json.JSONArray(c.messageOrder.map { it.name })).put("below", c.draftBelow)
                .put("background", c.background).put("text", c.text).put("placeholder", c.placeholder).put("buttons", c.buttons)
                .put("primary", c.primary).put("send", c.send).put("buttonSize", c.buttonSize).put("radius", c.radius).put("opacity", c.opacity)
                .put("attachment", c.attachmentColor).put("emoji", c.emojiColor).put("keyboard", c.keyboardColor).toString())
        }
    }

    private fun encodeWallpaper(value: ChatWallpaper) = JSONObject().put("kind", value.kind.name).put("color", value.color)
        .put("second", value.secondColor).put("image", value.image ?: "").put("dim", value.dim).put("blur", value.blur)
}

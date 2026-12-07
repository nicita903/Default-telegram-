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
        reducedMotion = prefs.getBoolean("reducedMotion", false), typeScale = prefs.getInt("typeScale", 100),
        amoledBlack = prefs.getBoolean("amoledBlack", false), glassBlur = prefs.getInt("glassBlur", 2),
        customAccent = if (prefs.contains("accent.custom")) prefs.getLong("accent.custom", 0) else null,
        appBackground = runCatching { AppBackground.valueOf(prefs.getString("background.app", if (prefs.getBoolean("amoledBlack", false)) "Amoled" else "Default")!!) }.getOrDefault(AppBackground.Default),
        customBackground = prefs.getLong("background.custom", 0xFF121316), wallpaper = readWallpaper(), chatWallpapers = readOverrides(),
        messageTextSize = prefs.getInt("message.textSize", 1), bubbleCorners = prefs.getInt("message.corners", 1),
        bubbleTint = prefs.getInt("message.tint", 1), chatDensity = prefs.getInt("message.density", 1),
        transparency = prefs.getInt("appearance.transparency", if (prefs.getString("interfaceStyle", "AuroraGlass") == "Console") 0 else 2),
        hapticStrength = prefs.getInt("appearance.hapticStrength", if (prefs.getBoolean("haptics", true)) 2 else 0),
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
        prefs.edit { putString("interfaceStyle", next.interfaceStyle.name).putBoolean("modules", next.modules).putInt("distance", next.distance).putInt("hold", next.hold)
            .putBoolean("haptics", next.haptics).putInt("zoom", next.zoom).putInt("speed", next.speed)
            .putBoolean("pullSearch", next.pullSearch).putInt("pullDistance", next.pullDistance).putBoolean("dismissSearch", next.dismissSearch)
            .putBoolean("fastSearch", next.fastSearch).putInt("sensitivity", next.sensitivity)
            .putBoolean("autoLock", next.autoLock).putBoolean("lockVisible", next.lockVisible).putBoolean("elastic", next.elastic)
            .putBoolean("compact", next.compact).putInt("accent", next.accent).putInt("intensity", next.intensity)
            .putBoolean("reducedMotion", next.reducedMotion).putInt("typeScale", next.typeScale)
            .putBoolean("amoledBlack", next.amoledBlack).putInt("glassBlur", next.glassBlur)
            .putString("background.app", next.appBackground.name).putLong("background.custom", next.customBackground)
            .putInt("appearance.transparency", next.transparency).putInt("appearance.hapticStrength", next.hapticStrength)
            .putInt("message.textSize", next.messageTextSize).putInt("message.corners", next.bubbleCorners)
            .putInt("message.tint", next.bubbleTint).putInt("message.density", next.chatDensity)
            .putString("wallpaper.global", encodeWallpaper(next.wallpaper).toString())
            .putString("wallpaper.chats", JSONObject().apply { next.chatWallpapers.forEach { (key, value) -> put(key, encodeWallpaper(value)) } }.toString())
            // Removed controls: dropped on the next write so an old install cannot revive them.
            .remove("glassEffects").remove("glassOpacity")
            .remove("glassBorders").remove("reducedTransparency")
            next.customAccent?.let { putLong("accent.custom", it) } ?: remove("accent.custom")
        }
    }

    private fun encodeWallpaper(value: ChatWallpaper) = JSONObject().put("kind", value.kind.name).put("color", value.color)
        .put("second", value.secondColor).put("image", value.image ?: "").put("dim", value.dim).put("blur", value.blur)
}

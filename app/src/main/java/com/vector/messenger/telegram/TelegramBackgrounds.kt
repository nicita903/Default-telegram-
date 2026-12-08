package com.vector.messenger.telegram

import android.graphics.*
import android.net.Uri
import com.vector.core.identity.CoreIdentityCodec
import com.vector.core.media.*
import com.vector.messenger.feature.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

data class TelegramBackgroundChoice(val title: String, val data: JSONObject, val account: Long, val session: Long, val dim: Int = 0)
data class TelegramBackgroundOptions(val choices: List<TelegramBackgroundChoice>, val hasSelected: Boolean)

/** Read-only background importer over the existing authenticated manager and file repository.
 * No setChatBackground/setDefaultBackground request is sent. No second TDLib client exists. */
@Singleton class TelegramBackgrounds @Inject constructor(private val manager: TdlibClientManager,
    private val media: MediaRepository, private val files: WallpaperFiles) {
    suspend fun options(key: String?, dark: Boolean): TelegramBackgroundOptions {
        val owner = manager.messagingAccount; check(owner != 0L) { "Sign in to Telegram to load backgrounds." }
        val session = media.state.value.session
        suspend fun call(type: String, vararg fields: Pair<String, Any?>): JSONObject {
            val result = manager.messagingRequest(request(type, *fields), owner)
            check(result.optString("@type") != "error") { "Telegram backgrounds are unavailable. Your current background is unchanged." }
            return result
        }
        val choices = mutableListOf<TelegramBackgroundChoice>()
        if (key != null) {
            val chat = CoreIdentityCodec.chat(key)
            check(chat.accountId.providerId.value == "telegram" && chat.accountId.accountKey == owner.toString()) { "The Telegram account changed. Reopen this selector." }
            call("getChat", "chat_id" to chat.remoteId.toLong()).optJSONObject("background")?.let { wrapper ->
                wrapper.optJSONObject("background")?.let { choices += TelegramBackgroundChoice("This chat’s Telegram background", it, owner, session, if (dark) wrapper.optInt("dark_theme_dimming") else 0) }
            }
        }
        // Documented cached-state snapshot exposes the selected light/dark defaults; installed
        // background is_default means a built-in preset, not the user's selected wallpaper.
        val updates = call("getCurrentState").optJSONArray("updates")
        for (i in 0 until (updates?.length() ?: 0)) {
            val update = updates?.optJSONObject(i) ?: continue
            if (update.optString("@type") == "updateDefaultBackground" && update.optBoolean("for_dark_theme") == dark)
                update.optJSONObject("background")?.let { choices += TelegramBackgroundChoice("Account background · ${if (dark) "Dark" else "Light"}", it, owner, session) }
        }
        val selected = choices.isNotEmpty()
        val installed = call("getInstalledBackgrounds", "for_dark_theme" to dark).optJSONArray("backgrounds")
        for (i in 0 until (installed?.length() ?: 0)) installed?.optJSONObject(i)?.let { choices += TelegramBackgroundChoice("Installed background ${i + 1}", it, owner, session) }
        // A chat-theme background references its real light/dark wallpaper in the cached themes.
        val themes = mutableMapOf<String, JSONObject>()
        for (i in 0 until (updates?.length() ?: 0)) {
            val update = updates?.optJSONObject(i) ?: continue
            if (update.optString("@type") != "updateEmojiChatThemes") continue
            val values = update.optJSONArray("chat_themes") ?: continue
            for (j in 0 until values.length()) {
                val theme = values.optJSONObject(j) ?: continue
                theme.optJSONObject(if (dark) "dark_settings" else "light_settings")?.optJSONObject("background")?.let { themes[theme.optString("name")] = it }
            }
        }
        val resolved = choices.map { choice ->
            val type = choice.data.optJSONObject("type")
            if (type?.optString("@type") == "backgroundTypeChatTheme") themes[type.optString("theme_name")]?.let { choice.copy(data = it) } ?: choice
            else choice
        }
        return TelegramBackgroundOptions(resolved.distinctBy { it.data.toString() to it.dim }, selected)
    }
    suspend fun importBackground(choice: TelegramBackgroundChoice): ChatWallpaper {
        check(manager.messagingAccount == choice.account && media.state.value.session == choice.session) { "The Telegram session changed. Reopen this selector." }
        val background = choice.data; val type = background.getJSONObject("type")
        val kind = type.getString("@type")
        check(kind in listOf("backgroundTypeWallpaper", "backgroundTypePattern", "backgroundTypeFill")) { "This Telegram chat-theme background cannot be imported yet." }
        var path: String? = null
        val document = background.optJSONObject("document")
        if (kind != "backgroundTypeFill") {
            check(document != null) { "Telegram has no downloadable file for this background." }
            if (kind == "backgroundTypePattern") {
                check(document.optString("mime_type") in listOf("image/png", "application/x-tgwallpattern", "image/svg+xml")) { "This Telegram pattern format is unavailable." }
            }
            val remote = mapMediaFile(document.getJSONObject("document"))
            val session = media.state.value.session
            val release = media.retainFiles(listOf(remote.id))
            try {
                media.request(MediaItem(0, 0, TelegramMedia(MediaKind.Document, remote, "Telegram background", document.optString("mime_type")), false), managed = false, priority = 4)
                val resolved = withTimeoutOrNull(60_000) { media.state.first { !it.authenticated || it.session != session || it.files[remote.id]?.complete == true || it.error != null } }
                    ?: error("Background download timed out. Your current background is unchanged; retry when connected.")
                check(resolved.authenticated && resolved.session == session && manager.messagingAccount == choice.account) { "The Telegram account changed." }
                path = resolved.files[remote.id]?.path
                check(path != null) { "Background download failed. Retry when connected." }
            } finally { release() }
        }
        val stable = "telegram:v2:${choice.account}:${background.opt("id")}:${document?.optJSONObject("document")?.optJSONObject("remote")?.optString("unique_id")}:${type}"
        val name = if (kind == "backgroundTypeWallpaper") files.importImage(Uri.fromFile(java.io.File(requireNotNull(path))), stable)
        else files.importRendered(stable) {
            val bitmap = Bitmap.createBitmap(800, 1280, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap); val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val fill = type.getJSONObject("fill")
            val colors = when (fill.getString("@type")) {
                "backgroundFillSolid" -> listOf(fill.getInt("color"))
                "backgroundFillGradient" -> listOf(fill.getInt("top_color"), fill.getInt("bottom_color"))
                else -> { val values = fill.getJSONArray("colors"); (0 until values.length()).map { values.getInt(it) } }
            }.map { it or (0xFF shl 24) }
            paint.color = colors.first()
            if (colors.size == 1) canvas.drawColor(colors.first()) else {
                // Static rasterization; freeform fills retain their colors as a linear approximation.
                val angle = Math.toRadians(fill.optInt("rotation_angle").toDouble())
                val dx = (kotlin.math.sin(angle) * 750).toFloat(); val dy = (kotlin.math.cos(angle) * 750).toFloat()
                paint.shader = LinearGradient(400f - dx, 640f - dy, 400f + dx, 640f + dy, colors.toIntArray(), null, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, 800f, 1280f, paint)
            }
            if (kind == "backgroundTypePattern") {
                val pattern = decodeTelegramPattern(requireNotNull(path), document?.optString("mime_type").orEmpty())
                try {
                    val fillShader = paint.shader
                    val intensity = type.optInt("intensity", 50).coerceIn(0, 100) * 255 / 100
                    if (type.optBoolean("is_inverted")) {
                        canvas.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
                        val layer = canvas.saveLayer(0f, 0f, 800f, 1280f, null)
                        paint.shader = fillShader; canvas.drawRect(0f, 0f, 800f, 1280f, paint)
                        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                        paint.shader = BitmapShader(pattern, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                        paint.alpha = intensity; canvas.drawRect(0f, 0f, 800f, 1280f, paint)
                        paint.xfermode = null; canvas.restoreToCount(layer)
                    } else {
                        paint.shader = BitmapShader(pattern, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                        paint.alpha = intensity; canvas.drawRect(0f, 0f, 800f, 1280f, paint)
                    }
                }
                finally { pattern.recycle() }
            }
            bitmap
        }
        check(manager.messagingAccount == choice.account && media.state.value.session == choice.session) { "The Telegram session changed. Reopen this selector." }
        return ChatWallpaper(WallpaperKind.Image, image = name, dim = choice.dim.coerceIn(0, 90), blur = if (type.optBoolean("is_blurred")) 12 else 0)
    }
}

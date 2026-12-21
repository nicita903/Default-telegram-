package com.vector.messenger.signal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.signal.libsignal.crypto.Aes256GcmDecryption
import org.signal.libsignal.net.*
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

class SignalOwner internal constructor(val first: String, val last: String, val about: String, val avatar: ByteArray?) {
    val name = listOf(first, last).filter(String::isNotBlank).joinToString(" ")
}

/** Called only on the owning inbox's serialized IO dispatcher. No public image paths or disk cache. */
internal class SignalProfile(private val db: SignalJournal, private val record: JSONObject, private val expected: IdentityKey) {
    private val saved = db.json("owner/info")
    private val current = MutableStateFlow(SignalOwner(saved?.optString("first").orEmpty(), saved?.optString("last").orEmpty(),
        saved?.optString("about").orEmpty(), db["owner/avatar"]))
    val owner = current.asStateFlow()
    private val prefixes = listOf("https://cdn.signal.org/", "https://cdn2.signal.org/", "https://cdn3.signal.org/")
    private val config by lazy { AvatarCdnUrlValidationConfig.fromUrlPrefixes(prefixes) }
    private val aci by lazy { ServiceId.Aci.parseFromString(record.getString("aci")) }
    private val key by lazy { ProfileKey(record.getString("profileKey").unbase()) }
    private var fetched: FetchedProfile? = null
    private var missing = false
    val editable get() = missing || fetched?.profile?.phoneNumberSharing != null

    fun fetch(socket: AuthenticatedChatConnection) {
        val result = AuthProfilesService(socket).getProfile(aci, key, null, config).get(20, TimeUnit.SECONDS)
        if (result is RequestResult.NonSuccess && result.error is ProfileNotFoundException) {
            missing = record.getInt("deviceId") == 1
            fetched = null
            return
        }
        val fresh = result.value() ?: return
        check(fresh.identityKey == expected)
        fetched = fresh
        missing = false
        publish(fresh.profile)
    }

    fun edit(socket: AuthenticatedChatConnection, first: String, last: String, about: String) {
        require(editable && first.isNotBlank() && first.encodeToByteArray().size <= 128 &&
            last.encodeToByteArray().size <= 128 && about.encodeToByteArray().size <= 512)
        val previous = fetched
        val profile = previous?.profile?.copy(givenName = first, familyName = last, about = about)
            ?: Profile(first, last, about, "", null, false, null, emptyList())
        val hash = AuthProfilesService(socket).setProfile(aci, key, profile, previous?.v2DataHash,
            previous?.let { key.getProfileKeyVersion(aci) }, config).get(30, TimeUnit.SECONDS).value()
        fetched = previous?.copy(profile = profile, v2DataHash = hash)
        missing = false
        publish(profile)
        if (previous == null) fetch(socket)
    }

    private fun publish(profile: Profile) {
        val url = profile.avatar
        val version = url?.let(::token)
        val photo = if (url == null) null else if (db.json("owner/info")?.optString("photo") == version)
            current.value.avatar else runCatching { download(url) }.getOrNull()
        val info = JSONObject().put("first", profile.givenName).put("last", profile.familyName)
            .put("about", profile.about).put("photo", version?.takeIf { photo != null })
        db.atomic {
            db.put("owner/info", info)
            if (photo !== current.value.avatar) db["owner/avatar"] = photo
        }
        current.value = SignalOwner(profile.givenName, profile.familyName, profile.about, photo)
    }

    fun recipient(socket: AuthenticatedChatConnection, peer: String, shared: ByteArray,
                  identity: IdentityKey): Pair<String, ByteArray?> {
        val recipientKey = ProfileKey(shared)
        val address = ServiceId.Aci.parseFromString(peer)
        val result = requireNotNull(AuthProfilesService(socket).getProfile(address, recipientKey, null, config)
            .get(20, TimeUnit.SECONDS).value())
        check(result.identityKey == identity)
        val profile = result.profile
        val name = listOf(profile.givenName, profile.familyName).filter(String::isNotBlank).joinToString(" ").take(160)
        return name to profile.avatar?.let { download(it, recipientKey) }
    }

    private fun download(url: String, avatarKey: ProfileKey = key): ByteArray {
        require(prefixes.any(url::startsWith) && config.validateUrl(url))
        val connection = URI(url).toURL().openConnection() as HttpsURLConnection
        val bytes = try {
            connection.sslSocketFactory = SignalService().sockets
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            require(connection.responseCode == 200)
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(out.size() + count <= 2 * 1024 * 1024)
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
        } finally { connection.disconnect() }
        require(bytes.size > 28)
        val cipher = Aes256GcmDecryption(avatarKey.serialize(), bytes.copyOfRange(0, 12), byteArrayOf())
        val image = bytes.copyOfRange(12, bytes.size - 16)
        cipher.decrypt(image)
        if (!cipher.verifyTag(bytes.copyOfRange(bytes.size - 16, bytes.size))) {
            image.fill(0)
            throw IllegalArgumentException()
        }
        return image
    }
}

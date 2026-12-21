package com.vector.messenger.signal

import com.google.i18n.phonenumbers.PhoneNumberUtil
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object SignalNumbers {
    private val util by lazy { PhoneNumberUtil.getInstance() }
    fun regions(): List<Pair<String, Int>> = util.supportedRegions.map { it to util.getCountryCodeForRegion(it) }
    fun contactNumber(raw: String?, normalized: String?, region: String): String? {
        // A national number may have been normalized using the device language or a roaming SIM.
        val number = raw.orEmpty().filterNot { it.isWhitespace() || it in "\u200E\u200F\u202A\u202C" }
            .replace('‑', '-').replace('–', '-')
        return parse(number, region) ?: normalized?.takeIf { it.startsWith("+") }?.let { parse(it, region) }
    }

    fun parse(input: String, region: String): String? {
        if (input.length !in 3..40 || input.any { !it.isDigit() && it !in "+ ()-." }) return null
        return try {
            val parsed = util.parse(input, region)
            if (util.isValidNumber(parsed)) util.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164) else null
        } catch (_: com.google.i18n.phonenumbers.NumberParseException) { null }
    }
}

internal fun ByteArray.derive(label: String): ByteArray = Mac.getInstance("HmacSHA256").run {
    init(SecretKeySpec(this@derive, "HmacSHA256"))
    doFinal(label.encodeToByteArray())
}

internal fun ByteArray.hexString() = joinToString("") { "%02x".format(Locale.ROOT, it) }

internal class PrimaryFailure(val status: Int, val detail: JSONObject?) : Exception()

// Separate public request and encrypted local record. Only Signal's response assigns account IDs.
internal class PrimaryRegistration(session: String, recovered: ByteArray?, region: String, sync: Boolean) {
    private val random = SecureRandom()
    private fun secret(size: Int) = ByteArray(size).also(random::nextBytes)
    val record = JSONObject().put("localId", UUID.randomUUID().toString()).put("deviceId", 1)
        .put("password", secret(18).base64()).put("region", region).put("discoverContacts", sync)
    private val attributes = JSONObject().put("fetchesMessages", true)
        .put("unrestrictedUnidentifiedAccess", false).put("discoverableByPhoneNumber", false)
        .put("capabilities", JSONObject().put("spqr", true))
    val request = JSONObject().put("sessionId", session).put("skipDeviceTransfer", true)
        .put("accountAttributes", attributes)

    init {
        val master = recovered ?: AccountEntropyPool.generate().let {
            record.put("entropy", it)
            AccountEntropyPool.deriveSvrKey(it)
        }
        try {
            record.put("masterKey", master.base64())
            attributes.put("recoveryPassword", master.derive("Registration Recovery").base64())
            if (recovered != null) attributes.put("registrationLock", master.derive("Registration Lock").hexString())
        } finally { master.fill(0) }
        val profile = secret(32)
        try {
            record.put("profileKey", profile.base64())
            attributes.put("unidentifiedAccessKey", ProfileKey(profile).deriveAccessKey().base64())
        } finally { profile.fill(0) }
        for (prefix in listOf("aci", "pni")) {
            val pair = ECKeyPair.generate()
            request.put(prefix + "IdentityKey", pair.publicKey.serialize().base64())
            DeviceRegistration.generatePreKeys(record, request, prefix,
                if (prefix == "aci") "registrationId" else "pniRegistrationId", pair.privateKey, random)
        }
    }

    fun accept(response: JSONObject, number: String): JSONObject {
        require(response.getString("number") == number)
        val aci = UUID.fromString(response.getString("uuid"))
        val pni = UUID.fromString(response.getString("pni").removePrefix("PNI:"))
        require(aci != pni)
        return record.put("aci", aci.toString()).put("pni", pni.toString())
    }
}

internal class VerificationSession(val number: String, val region: String, val contacts: Boolean) {
    private val tls = SignalService()
    val client by lazy {
        OkHttpClient.Builder().sslSocketFactory(tls.sockets, tls.trust)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(35, TimeUnit.SECONDS).build()
    }
    private var id = ""
    var lock: JSONObject? = null
    var verified = false
        private set
    private var details = JSONObject()
    private var updated = 0L
    private val path get() = "/v1/verification/session" + if (id.isEmpty()) "" else "/$id"

    fun create() = exchange("POST", path, JSONObject().put("number", number))
    fun captcha(token: String) = exchange("PATCH", path, JSONObject().put("captcha", token))
    fun request(voice: Boolean) {
        check(details.getBoolean("allowedToRequestCode") && !verified)
        check(delay(if (voice) "nextCall" else "nextSms") == 0L)
        exchange("POST", "$path/code", JSONObject().put("transport", if (voice) "voice" else "sms").put("client", "android"))
    }
    fun submit(code: String) {
        require(code.matches(Regex("[0-9]{6}")) && delay("nextVerificationAttempt") == 0L)
        exchange("PUT", "$path/code", JSONObject().put("code", code))
    }
    private fun delay(name: String): Long? = if (details.isNull(name)) null else
        (updated + details.getLong(name) * 1000 - System.nanoTime() / 1000000).coerceAtLeast(0)

    fun screen(error: String? = null): LinkState.Phone {
        val challenges = details.optJSONArray("requestedInformation")
        val allowed = details.optBoolean("allowedToRequestCode")
        val phase = when {
            lock != null -> PhoneStep.Pin
            verified -> PhoneStep.Confirm
            id.isEmpty() -> PhoneStep.Number
            !allowed && (0 until (challenges?.length() ?: 0)).any { challenges?.getString(it) == "captcha" } -> PhoneStep.Captcha
            !allowed && delay("nextVerificationAttempt") == null -> PhoneStep.Blocked
            else -> PhoneStep.Code
        }
        return LinkState.Phone(phase, error, if (allowed) delay("nextSms") else null,
            if (allowed) delay("nextCall") else null, delay("nextVerificationAttempt"), number.takeLast(3))
    }

    private fun exchange(method: String, route: String, body: JSONObject) {
        val request = Request.Builder().url("https://chat.signal.org$route").header("User-Agent", AGENT)
            .header("Accept-Language", Locale.getDefault().toLanguageTag())
            .method(method, body.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use { response ->
            val json = runCatching { JSONObject(response.body!!.string()) }.getOrNull()
            if (json != null && json.has("id") && response.code in listOf(200, 409, 418, 429)) {
                val value = json.getString("id")
                require(value.matches(Regex("[A-Za-z0-9_=-]{1,512}")) && (id.isEmpty() || id == value))
                id = value
                details = json
                updated = System.nanoTime() / 1000000
                verified = json.getBoolean("verified")
            } else if (response.code == 200) throw LinkFailure("Invalid Signal verification response.")
            if (response.code != 200) throw PrimaryFailure(response.code, null)
        }
    }

    fun register(pin: String?): JSONObject {
        check(verified)
        val master = lock?.let { SignalPin.restore(client, it, requireNotNull(pin)) }
        val keys = PrimaryRegistration(id, master, region, contacts)
        val result = tls.registerPrimary(number, keys.record.getString("password"), keys.request)
        return keys.accept(result, number)
    }
}
internal fun PrimaryFailure.description() = when (status) {
    400, 422 -> "Signal rejected the number or verification details."
    401, 403, 404 -> "Signal could not verify this session. Start again."
    409 -> "Signal requires another verification step. Check the available options."
    418, 440 -> "Signal could not deliver a code by that method. Try another available method."
    423 -> "Registration lock is active. Signal did not accept PIN recovery."
    429 -> "Signal has limited attempts. Wait before trying again."
    441 -> "Signal requires an additional second factor that DEFAULT does not support."
    499 -> "Signal requires a newer client. Registration stopped."
    else -> "Signal returned an error ($status). Check your account before retrying."
}

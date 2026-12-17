package com.vector.messenger.signal

import org.json.JSONObject
import java.net.URI
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

internal class LinkFailure(val safeMessage: String) : Exception() {
    companion object {
        val Network get() = LinkFailure("Signal could not be reached. Check the network and try again.")
        val Invalid get() = LinkFailure("Signal could not verify this link. Check Linked Devices on your primary phone.")
    }
}

internal interface DeviceService {
    fun register(registration: DeviceRegistration)
    fun verify(record: JSONObject)
    fun unlink(record: JSONObject)
}

/** Account endpoints only. No chat connection, redirects or HTTP logging. */
internal class SignalService : DeviceService {
    internal val trust by lazy {
        val ca = checkNotNull(javaClass.getResourceAsStream("/signal-ca.crt")).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val roots = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("signal", ca)
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }
        managers.trustManagers.single() as javax.net.ssl.X509TrustManager
    }
    internal val sockets by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
    }

    override fun register(registration: DeviceRegistration) {
        val response = call("PUT", "/link", registration.username, registration.password, registration.request)
        registration.accept(response)
    }

    override fun verify(record: JSONObject) {
        val devices = call("GET", "", record.login(), record.getString("password")).getJSONArray("devices")
        if ((0 until devices.length()).none { devices.getJSONObject(it).getInt("id") == record.getInt("deviceId") }) {
            if (record.getInt("deviceId") == 1) throw LinkFailure("Signal no longer recognizes this primary device.")
            throw LinkFailure.Invalid
        }
        record.put("hasLinkedPeers", devices.length() > 1)
    }

    override fun unlink(record: JSONObject) {
        require(record.getInt("deviceId") in 2..127)
        call("DELETE", "/${record.getInt("deviceId")}", record.login(), record.getString("password"))
    }

    private fun JSONObject.login(): String {
        val id = getInt("deviceId")
        if (id == 1) return getString("aci")
        require(id in 2..127)
        return getString("aci") + "." + id
    }

    internal fun registerPrimary(number: String, password: String, request: JSONObject): JSONObject =
        call("POST", "", number, password, request)

    private fun call(method: String, path: String, user: String, password: String, body: JSONObject? = null): JSONObject {
        val endpoint = if (method == "POST") "registration" else "devices$path"
        val http = URI("https://chat.signal.org/v1/$endpoint").toURL().openConnection() as HttpsURLConnection
        try {
            http.sslSocketFactory = sockets
            http.instanceFollowRedirects = false
            http.useCaches = false
            http.connectTimeout = 12_000
            http.readTimeout = 15_000
            http.requestMethod = method
            http.setRequestProperty("User-Agent", AGENT)
            http.setRequestProperty("Authorization", "Basic " + "$user:$password".encodeToByteArray().base64())
            if (body != null) {
                val bytes = body.toString().encodeToByteArray()
                try {
                    http.doOutput = true
                    http.setFixedLengthStreamingMode(bytes.size)
                    http.setRequestProperty("Content-Type", "application/json")
                    http.outputStream.use { it.write(bytes) }
                } finally { bytes.fill(0) }
            }
            if (method == "POST" && http.responseCode != 200) {
                val detail = if (http.responseCode == 423) http.errorStream?.bufferedReader()?.use { JSONObject(it.readText()) } else null
                throw PrimaryFailure(http.responseCode, detail)
            }
            return when (http.responseCode) {
                200 -> if (method == "DELETE") JSONObject() else JSONObject(http.inputStream.bufferedReader().use { it.readText() })
                204 -> if (method == "DELETE") JSONObject() else throw LinkFailure.Invalid
                401, 403 -> throw LinkFailure("Signal rejected this credential or linking code. Check your account registration.")
                409, 422 -> throw LinkFailure("This account requires a different Signal device configuration.")
                411 -> throw LinkFailure("Your Signal account has reached its linked device limit.")
                429 -> throw LinkFailure("Signal has limited linking attempts. Please wait before retrying.")
                else -> throw LinkFailure.Network
            }
        } finally { http.disconnect() }
    }
}

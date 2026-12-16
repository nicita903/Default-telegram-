package com.vector.messenger.signal

import kotlinx.coroutines.*
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit opt-in. Never prints the address or QR and stops before account approval. */
class LiveProvisioningTest {
    @Test fun serviceTrustAndAuthenticationRequired() {
        assumeTrue(System.getenv("DEFAULT_SIGNAL_LIVE_TEST") == "1")
        val http = java.net.URI("https://chat.signal.org/v1/devices").toURL().openConnection() as javax.net.ssl.HttpsURLConnection
        try {
            http.sslSocketFactory = SignalService().sockets
            http.instanceFollowRedirects = false
            http.connectTimeout = 12_000
            http.readTimeout = 12_000
            http.setRequestProperty("User-Agent", AGENT)
            assertTrue(http.responseCode in setOf(401, 403))
        } finally { http.disconnect() }
    }

    @Test fun requestAddressAndDisconnect() {
        assumeTrue(System.getenv("DEFAULT_SIGNAL_LIVE_TEST") == "1")
        runBlocking {
            withTimeout(30_000) {
                val received = CompletableDeferred<Unit>()
                val job = launch(Dispatchers.IO) {
                    NativeProvisionSocket().receive { uri ->
                        assertTrue(uri.startsWith("sgnl://linkdevice?uuid=") && uri.contains("&pub_key="))
                        val matrix = QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 640, 640)
                        val pixels = IntArray(640 * 640) { if (matrix[it % 640, it / 640]) 0xff000000.toInt() else -1 }
                        val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(640, 640, pixels)))
                        // Keep the actual URI out of assertion failure reports.
                        assertTrue(QRCodeReader().decode(image).text == uri)
                        received.complete(Unit)
                    }
                }
                received.await()
                job.cancelAndJoin()
            }
        }
    }
}

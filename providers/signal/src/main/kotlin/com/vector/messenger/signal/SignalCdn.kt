package com.vector.messenger.signal

import java.io.*
import java.util.concurrent.TimeUnit
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.signal.libsignal.net.UploadForm

/** Only Signal's authenticated form may select the upload endpoint. No redirects or disk HTTP cache. */
internal class SignalCdn {
    private val http by lazy {
        val service = SignalService()
        OkHttpClient.Builder().sslSocketFactory(service.sockets, service.trust)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .readTimeout(45, TimeUnit.SECONDS).writeTimeout(45, TimeUnit.SECONDS).build()
    }

    private fun request(builder: Request.Builder): Response =
        http.newCall(builder.header("User-Agent", AGENT).build()).execute()

    fun upload(form: UploadForm, file: File, item: SignalFile, progress: (Long) -> Unit): SignalFile {
        val cdn = form.cdn
        require(cdn == 2 || cdn == 3)
        val url = form.signedUploadUrl
        require(url.scheme == "https" && url.host == "cdn$cdn.signal.org" && url.userInfo == null && url.port in setOf(-1, 443))
        fun Request.Builder.signed() = apply {
            form.headers.forEach { (k, v) -> if (!k.equals("Host", true)) header(k, v) }
        }
        val post = Request.Builder().url(url.toString()).signed().post(byteArrayOf().toRequestBody())
        if (cdn == 3) post.header("Tus-Resumable", "1.0.0").header("Upload-Defer-Length", "1")
        else post.header("Content-Type", "application/octet-stream")
        val resume = request(post).use {
            check(it.isSuccessful)
            url.resolve(checkNotNull(it.header("Location")))
        }
        require(resume.scheme == url.scheme && resume.host == url.host && resume.port == url.port && resume.userInfo == null)
        val length = file.length()
        val body = object : RequestBody() {
            override fun contentType() = (if (cdn == 3) "application/offset+octet-stream" else "application/octet-stream").toMediaType()
            override fun contentLength() = length
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                val b = ByteArray(65536)
                file.inputStream().use { input ->
                    var sent = 0L
                    while (true) {
                        val n = input.read(b)
                        if (n < 0) break
                        sink.write(b, 0, n)
                        sent += n
                        progress(sent)
                    }
                    check(sent == length)
                }
            }
        }
        val write = Request.Builder().url(resume.toString())
        if (cdn == 3) write.signed().patch(body).header("Tus-Resumable", "1.0.0")
            .header("Upload-Length", length.toString()).header("Upload-Offset", "0")
        else write.put(body).header("Content-Range", "bytes 0-${length - 1}/$length")
        request(write).use {
            check(it.isSuccessful && (it.header("Upload-Offset") ?: length.toString()).toLong() == length)
        }
        return item.uploaded(cdn, form.key)
    }

    fun download(item: SignalFile, target: File, progress: (Long) -> Unit) {
        require(!item.local)
        val host = if (item.cdn == 0L) "cdn.signal.org" else "cdn${item.cdn}.signal.org"
        val part = File(target.path + ".part")
        val offset = part.length()
        val req = Request.Builder().url("https://$host/attachments/${item.remote}").header("Accept-Encoding", "identity")
        if (offset > 0) req.header("Range", "bytes=$offset-")
        request(req).use { response ->
            if (response.code == 416) part.delete()
            receive(item, target, response.code, response.header("Content-Range"), checkNotNull(response.body).byteStream(), progress)
        }
    }

    internal fun receive(item: SignalFile, target: File, status: Int, range: String?, input: InputStream, progress: (Long) -> Unit) {
        val part = File(target.path + ".part")
        val offset = part.length()
        val append = status == 206
        check(status == 200 || (append && range?.startsWith("bytes $offset-") == true))
        FileOutputStream(part, append).use { output ->
            var total = if (append) offset else 0L
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_CIPHER || total > item.size * 11 / 10 + 1024) {
                    part.delete()
                    throw IOException()
                }
                output.write(buffer, 0, n)
                progress(total)
            }
        }
        try {
            item.verified(part).close()
            check(part.renameTo(target))
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }
}

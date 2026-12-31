package app.linkora.engine

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Bridges NewPipeExtractor's [Downloader] contract onto Linkora's shared
 * [OkHttpClient] connection pool so YouTube extraction runs in-process
 * without spawning an embedded Python runtime.
 */
class NewPipeDownloader(private val client: OkHttpClient) : Downloader() {

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val data = request.dataToSend()

        val requiresBody = method.equals("POST", ignoreCase = true) ||
            method.equals("PUT", ignoreCase = true) ||
            method.equals("PATCH", ignoreCase = true)

        val requestBody = when {
            data != null -> data.toRequestBody(null)
            requiresBody -> ByteArray(0).toRequestBody(null)
            else -> null
        }

        val builder = okhttp3.Request.Builder()
            .url(url)
            .method(method, requestBody)

        val hasUserAgent = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
        if (!hasUserAgent) {
            builder.header("User-Agent", DEFAULT_USER_AGENT)
        }

        for ((name, values) in headers) {
            if (name.isNullOrBlank() || values == null) continue
            builder.removeHeader(name)
            for (value in values) {
                if (value != null) builder.addHeader(name, value)
            }
        }

        client.newCall(builder.build()).execute().use { resp ->
            if (resp.code == 429) {
                throw ReCaptchaException("reCAPTCHA Challenge requested", url)
            }
            val responseBody = resp.body?.string().orEmpty()
            val latestUrl = resp.request.url.toString()
            return Response(
                resp.code,
                resp.message,
                resp.headers.toMultimap(),
                responseBody,
                latestUrl,
            )
        }
    }

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

        @Volatile
        private var sharedClient: OkHttpClient? = null

        @Volatile
        private var initialized = false

        private val initLock = Any()

        fun httpClient(): OkHttpClient {
            sharedClient?.let { return it }
            synchronized(initLock) {
                sharedClient?.let { return it }
                return OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build()
                    .also { sharedClient = it }
            }
        }

        /** Thread-safe lazy initialization; safe to call off the main thread from startup or first fetch. */
        fun ensureInit(okHttpClient: OkHttpClient? = null) {
            if (okHttpClient != null && sharedClient == null) {
                synchronized(initLock) {
                    if (sharedClient == null) sharedClient = okHttpClient
                }
            }
            if (initialized) return
            synchronized(initLock) {
                if (initialized) return
                NewPipe.init(NewPipeDownloader(httpClient()))
                initialized = true
            }
        }
    }
}

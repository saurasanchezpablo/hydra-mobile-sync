package gg.hydralauncher.mobile.core.downloads

import java.io.IOException
import java.net.URLDecoder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Runs [block] with the answer. Blocks the thread, but breaks off as soon as the coroutine is cancelled. */
internal suspend fun <T> Call.answer(block: suspend (Response) -> T): T = coroutineScope {
    val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            this@answer.cancel()
        }
    }
    try {
        execute().use { block(it) }
    } catch (error: IOException) {
        // that's how a cancelled call ends, too
        currentCoroutineContext().ensureActive()
        throw error
    } finally {
        canceller.cancel()
    }
}

/** Reads the hosters' pages, looking like the phone's browser: they turn away anything else. */
internal class Web(client: OkHttpClient, val userAgent: () -> String) {

    class Page(val code: Int, val text: String, val url: HttpUrl, val headers: Headers)

    // without the app's interceptors: these sites don't get to see the app's name, and a debug build doesn't log the addresses
    val client: OkHttpClient = client.newBuilder().apply { interceptors().clear() }.build()

    /** What a server that has trouble or wants to be left alone for a while says is an IOException. */
    suspend fun open(request: Request.Builder, client: OkHttpClient = this.client): Page =
        client.newCall(request.header("User-Agent", userAgent()).build()).answer { response ->
            if (response.code == 429 || response.code >= 500) throw IOException("${response.request.url.host} answered ${response.code}")
            val body = response.body.source().apply { request(MAX_PAGE_BYTES) }.buffer
            Page(response.code, body.readUtf8(minOf(body.size, MAX_PAGE_BYTES)), response.request.url, response.headers)
        }

    private companion object {
        const val MAX_PAGE_BYTES = 8L * 1024 * 1024
    }
}

/** An address a hoster gave for a file; over https, like everything else the app does. */
internal fun String.toFileUrl(): HttpUrl? = toHttpUrlOrNull()?.takeIf { it.isHttps }

/** The file name in a Content-Disposition header. */
internal fun dispositionName(header: String?): String? {
    if (header == null) return null
    EncodedName.find(header)?.groupValues?.get(1)?.let(::percentDecoded)?.let { return it }
    val (quoted, bare) = PlainName.find(header)?.destructured ?: return null
    return quoted.replace("\\\"", "\"").ifEmpty { bare }.ifEmpty { null }
}

internal fun percentDecoded(text: String): String? = try {
    URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
} catch (_: IllegalArgumentException) {
    null
}

private val EncodedName = Regex("""filename\*\s*=\s*UTF-8''([^;\s]+)""", RegexOption.IGNORE_CASE)
private val PlainName = Regex("""filename\s*=\s*(?:"((?:\\"|[^"])*)"|([^;\s]+))""", RegexOption.IGNORE_CASE)

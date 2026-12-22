package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.Web
import gg.hydralauncher.mobile.core.model.DownloadFailure
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** Sending a file page's form, after its countdown, redirects to the server that has the file. */
internal fun fileKeeper(web: Web, site: HttpUrl = "https://filekeeper.net/".toHttpUrl()) = singleFile { link ->
    val client = web.client.newBuilder().followRedirects(false).cookieJar(MemoryCookies()).build()

    /** Follows the site's own redirects; one that leaves the site is what it's all about. */
    suspend fun open(request: Request.Builder): Web.Page {
        var page = web.open(request, client)
        repeat(MAX_REDIRECTS) {
            val next = page.headers["Location"]?.let(page.url::resolve) ?: return page
            if (next.host != site.host) return Web.Page(page.code, "", next, page.headers)
            page = web.open(Request.Builder().url(next), client)
        }
        throw DownloadProblem(DownloadFailure.LinkRefused)
    }

    val address = link.toHttpUrlOrNull() ?: throw DownloadProblem(DownloadFailure.LinkDead)
    val page = open(Request.Builder().url(address))
    if (page.url.host != site.host) throw DownloadProblem(DownloadFailure.LinkRefused)
    val html = page.orDead().text
    fun field(name: String) = Regex("""data-$name="([^"]*)"""").find(html)?.groupValues?.get(1).orEmpty()
    if (field("code").isEmpty() || field("has-password") == "true" || field("has-captcha") == "true") throw DownloadProblem(DownloadFailure.LinkRefused)
    delay((field("countdown").trim().toDoubleOrNull() ?: 0.0).coerceIn(0.0, MAX_COUNTDOWN).seconds)

    val form = FormBody.Builder()
        .add("op", "download2")
        .add("id", field("code"))
        .add("rand", field("rand"))
        .add("referer", field("referer"))
        .add("method_free", field("method").ifEmpty { "Free download" })
        .add("down_direct", "1")
        .build()
    val file = open(Request.Builder().url(page.url).header("Referer", page.url.toString()).post(form)).url
    if (file.host == site.host || file.scheme != site.scheme) throw DownloadProblem(DownloadFailure.LinkRefused)
    FileAddress(file)
}

/** For one visit. */
private class MemoryCookies : CookieJar {
    private var cookies = emptyList<Cookie>()

    override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.filter { it.matches(url) }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        this.cookies = this.cookies.filter { old -> cookies.none { it.name == old.name } } + cookies
    }
}

private const val MAX_REDIRECTS = 5
private const val MAX_COUNTDOWN = 30.0

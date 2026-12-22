package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.Web
import gg.hydralauncher.mobile.core.downloads.linkDead
import gg.hydralauncher.mobile.core.downloads.linkRefused
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** The download button on a file's page has the address. A phone's browser gets another such page first. */
internal fun mediafire(web: Web, site: HttpUrl = "https://www.mediafire.com/".toHttpUrl()) = singleFile { link ->
    var page = site.resolve(link.substringAfter("mediafire.com/", missingDelimiterValue = ""))
    repeat(MAX_PAGES) {
        val html = web.open(Request.Builder().url(page ?: linkDead())).orDead().text
        OnServer.find(html)?.let { found -> return@singleFile FileAddress(found.groupValues[1].toFileUrl() ?: linkRefused()) }
        page = NextPage.find(html)?.let { site.resolve(it.groupValues[1].replace("&amp;", "&")) } ?: linkRefused()
    }
    linkRefused()
}

private const val MAX_PAGES = 3
private val OnServer = Regex("""['"](https://download\d+\.mediafire\.com/[^'"]+)['"]""")
private val NextPage = Regex("""['"](?:https?:)?//(?:www\.)?mediafire\.com/((?:file|view|download)/[^'"?]+\?dkey=[^'"]+)['"]""")

package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.downloads.Web
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.HydraJson
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Lists a folder through the API of GoFile's own site. That wants a guest account, and with each
 * request a token that a script of the site makes, from a secret that changes with the site: so the
 * script runs in the site's page, in [pages].
 */
internal class Gofile(
    private val web: Web,
    private val pages: WebPages,
    private val api: HttpUrl = "https://api.gofile.io/".toHttpUrl(),
) : LinkSource {

    @Serializable
    private class Reply(val status: String = "", val data: JsonElement? = null, val metadata: Metadata? = null)

    @Serializable
    private class Metadata(val totalPages: Int = 1)

    @Serializable
    private class Account(val token: String = "")

    @Serializable
    private class Node(
        val id: String = "",
        val type: String = "",
        val name: String = "",
        val size: Long? = null,
        val link: String? = null,
        val canAccess: Boolean = true,
        val children: Map<String, Node> = emptyMap(),
    )

    /** What the page's script made its token from; the server compares. */
    @Serializable
    private class Signature(val token: String, val userAgent: String, val language: String)

    /** The guest account, for as long as the app runs. */
    @Volatile
    private var guest: String? = null

    override suspend fun files(link: String): List<RemoteFile> {
        val id = link.idAfter("d")
        return pages.open(SITE) { page ->
            val found = try {
                list(page, id)
            } catch (_: GuestRefused) {
                guest = null
                try {
                    list(page, id)
                } catch (_: GuestRefused) {
                    throw DownloadProblem(DownloadFailure.LinkRefused)
                }
            }
            found.map { (path, file) ->
                var isAgain = false
                RemoteFile(path, file.size?.takeIf { it > 0 }) {
                    // the link stays the same; it's the guest account that ran out
                    if (isAgain) guest = pages.open(SITE, ::createGuest)
                    isAgain = true
                    address(file)
                }
            }
        }
    }

    private fun address(file: Node): FileAddress {
        val url = file.link?.toFileUrl()?.takeIf { it.host == "gofile.io" || it.host.endsWith(".gofile.io") }
        return FileAddress(url ?: throw DownloadProblem(DownloadFailure.LinkRefused), headersOf("Cookie", "accountToken=$guest"))
    }

    private suspend fun list(page: WebPage, id: String): List<Pair<String, Node>> {
        val account = guest ?: createGuest(page).also { guest = it }
        val found = mutableListOf<Pair<String, Node>>()
        val seen = HashSet<String>()

        suspend fun visit(folder: String, parent: String) {
            if (!seen.add(folder)) return
            var number = 1
            do {
                val url = api.newBuilder().addPathSegment("contents").addPathSegment(folder)
                    .addQueryParameter("page", "$number").addQueryParameter("pageSize", "1000")
                    .addQueryParameter("sortField", "createTime").addQueryParameter("sortDirection", "-1")
                    .build()
                val reply = ask(page, account, Request.Builder().url(url))
                val node = HydraJson.decodeFromJsonElement<Node>(reply.data ?: throw DownloadProblem(DownloadFailure.LinkRefused))
                if (!node.canAccess) throw DownloadProblem(DownloadFailure.LinkRefused)
                if (node.type == "file") found += node.name to node
                for (child in node.children.values) {
                    val path = "$parent${child.name}"
                    if (child.type == "file") found += path to child else if (child.type == "folder") visit(child.id, "$path/")
                }
            } while (number++ < (reply.metadata?.totalPages ?: 1))
        }

        visit(id, "")
        return found
    }

    private suspend fun createGuest(page: WebPage): String {
        val reply = ask(page, "", Request.Builder().url(api.newBuilder().addPathSegment("accounts").build()).post("".toRequestBody()))
        return reply.data?.let { HydraJson.decodeFromJsonElement<Account>(it) }?.token?.ifEmpty { null } ?: throw DownloadProblem(DownloadFailure.LinkRefused)
    }

    private suspend fun ask(page: WebPage, account: String, request: Request.Builder): Reply {
        val signature = page.sign(account)
        request.header("Accept", "application/json").header("Origin", "https://gofile.io").header("Referer", SITE)
            .header("X-Website-Token", signature.token).header("X-BL", signature.language)
        if (account.isNotEmpty()) request.header("Authorization", "Bearer $account")
        val reply = HydraJson.decodeFromString<Reply>(Web(web.client) { signature.userAgent }.open(request).text)
        return when (reply.status) {
            "ok" -> reply
            "error-notFound" -> throw DownloadProblem(DownloadFailure.LinkDead)
            "error-rateLimit" -> throw IOException("GoFile wants fewer requests")
            // that's also what it says when it doesn't like the guest account or the script's token
            "error-notPremium", "error-wrongToken", "error-notAuthenticated", "error-token" -> throw GuestRefused()
            else -> throw DownloadProblem(DownloadFailure.LinkRefused)
        }
    }

    /** Waits for the page's script and has it make a token for [account]. */
    private suspend fun WebPage.sign(account: String): Signature = withTimeoutOrNull(PAGE_TIMEOUT) {
        val script = "typeof generateWT === 'function' ? " +
            "{ token: String(generateWT(${JsonPrimitive(account)})), userAgent: navigator.userAgent, language: navigator.language } : null"
        var answer = run(script)
        while (answer == "null") {
            delay(POLL)
            answer = run(script)
        }
        HydraJson.decodeFromString<Signature>(answer)
    } ?: throw IOException("GoFile's page didn't load")

    private class GuestRefused : Exception()

    private companion object {
        const val SITE = "https://gofile.io/"
        val PAGE_TIMEOUT = 45.seconds
        val POLL = 250.milliseconds
    }
}

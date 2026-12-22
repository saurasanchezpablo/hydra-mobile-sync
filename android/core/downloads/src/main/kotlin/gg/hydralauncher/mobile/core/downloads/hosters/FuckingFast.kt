package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.linkDead
import gg.hydralauncher.mobile.core.downloads.linkRefused
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import gg.hydralauncher.mobile.core.network.HydraJson
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Its pages are behind a check that only a browser gets through, so this presses the download button in one. */
internal fun fuckingFast(pages: WebPages) = singleFile { link ->
    val url = link.toHttpUrlOrNull()?.takeIf { it.pathSegments.first().isNotEmpty() } ?: linkDead()
    val go = HttpUrl.Builder().scheme("https").host(url.host).addPathSegment("f").addPathSegment(url.pathSegments.first()).addPathSegment("go").build()
    val button = JsonPrimitive(go.encodedPath)
    val answer = pages.open(url.newBuilder().fragment(null).build().toString()) { page ->
        withTimeoutOrNull(TIMEOUT) {
            while (true) {
                when (page.run(state(button))) {
                    "\"ready\"" -> break
                    "\"gone\"" -> linkDead()
                    "\"limit\"" -> linkRefused()
                }
                delay(POLL)
            }
            page.run(press(button))
            var answer = page.run(ANSWER)
            while (answer == "null") {
                delay(POLL)
                answer = page.run(ANSWER)
            }
            HydraJson.decodeFromString<Pressed>(answer)
        }
    } ?: throw IOException("The FuckingFast page didn't load")
    if (answer.status == 0) throw IOException("The FuckingFast page couldn't ask for the file")
    val file = answer.redirect?.toFileUrl()?.takeIf { file -> Sites.any { file.host == it || file.host.endsWith(".$it") } }
    FileAddress(file ?: linkRefused())
}

@Serializable
private class Pressed(val status: Int = 0, val redirect: String? = null)

/** Looks for this file's own button: right after loading, the page before may still be there. */
private fun state(button: JsonPrimitive) = """(() => {
  if (document.querySelector('[hx-post="' + $button + '"]')) return "ready";
  const text = document.body ? document.body.innerText : "";
  if (text.includes("File Not Found Or Deleted")) return "gone";
  return /rate limit/i.test(text) ? "limit" : "loading";
})()"""

private fun press(button: JsonPrimitive) = """(() => {
  window.hydraAnswer = null;
  fetch($button, { method: "POST", headers: { "HX-Request": "true", "HX-Current-URL": location.href } }).then(
    (response) => { window.hydraAnswer = { status: response.status, redirect: response.headers.get("HX-Redirect") }; },
    () => { window.hydraAnswer = { status: 0, redirect: null }; }
  );
})()"""

private const val ANSWER = "window.hydraAnswer || null"
private val Sites = listOf("fuckingfast.co", "fuckingfast.net")
private val TIMEOUT = 45.seconds
private val POLL = 500.milliseconds

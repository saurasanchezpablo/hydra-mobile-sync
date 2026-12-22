package gg.hydralauncher.mobile.core.network.selfhosted

import gg.hydralauncher.mobile.core.network.HydraJson
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A self-hosted Hydra server (hydra-server) that keeps the user's cloud saves and download sources
 * in place of Hydra Cloud, as in the desktop launcher's self-hosted fork. The server is called with
 * the official access token and checks it against Hydra itself, so there's no second sign-in.
 *
 * A feature counts only once the server's `/capabilities` lists it: until then, or while the
 * server can't be reached, its requests fail rather than go to Hydra Cloud.
 */
class SelfHostedServer(
    initialUrl: String?,
    private val saveUrl: (String?) -> Unit,
    private val client: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** What the server answered: its features, or why it couldn't be read. */
    data class Probe(val features: Set<String>, val version: String?, val error: String?, val at: Long)

    data class State(val url: HttpUrl?, val probe: Probe? = null) {
        /** The server offers [feature], and isn't too old for it. */
        fun supports(feature: String): Boolean {
            val probe = probe ?: return false
            return probe.error == null && feature in probe.features &&
                (feature !in NEEDS_LAUNCHER_5 || LAUNCHER_5 in probe.features)
        }
    }

    private val state = MutableStateFlow(State(normalize(initialUrl.orEmpty())))
    val states: StateFlow<State> = state.asStateFlow()

    private val probeLock = Any()

    /** Saves [raw] (blank removes the server); false when it isn't an https address. Doesn't probe. */
    fun setUrl(raw: String): Boolean {
        val url = normalize(raw)
        // https only: the app allows no cleartext traffic, and the server gets the official access token
        if (raw.isNotBlank() && url?.isHttps != true) return false
        saveUrl(url?.toString())
        state.value = State(url)
        return true
    }

    /** Probes the server again. Blocks: call from an IO thread. */
    fun refresh() {
        synchronized(probeLock) {
            val url = state.value.url ?: return
            val probe = probe(url)
            // the URL may have changed during the probe: keep only an answer for the current one
            if (state.value.url == url) state.value = State(url, probe)
        }
    }

    /**
     * Where a request needing [features] goes: null for Hydra Cloud (no server set up), the server's
     * base URL when it offers them all. Probes first when the server hasn't answered yet, or failed
     * over [RETRY_AFTER_MS] ago. Blocks: call from OkHttp's threads.
     */
    @Throws(IOException::class)
    fun baseFor(features: List<String>): HttpUrl? {
        var current = state.value
        val url = current.url ?: return null
        val probe = current.probe
        if (probe == null || (probe.error != null && clock() - probe.at > RETRY_AFTER_MS)) {
            refresh()
            current = state.value
        }
        if (current.url != url || !features.all(current::supports)) {
            // never falls back to Hydra Cloud: a self-hosted user's data stays on their server
            throw IOException("The self-hosted server doesn't offer ${features.joinToString()}")
        }
        return url
    }

    private fun probe(base: HttpUrl): Probe {
        val health = read(base, "health")
        val capabilities = read(base, "capabilities")
        val status = health.getOrNull()?.text("status")
        val error = health.exceptionOrNull()?.message
            ?: if (status != HEALTHY) "/health: ${status ?: "unexpected response"}" else capabilities.exceptionOrNull()?.message
        val features = (capabilities.getOrNull() as? JsonObject)?.get("features") as? JsonArray
        return Probe(
            features = features.orEmpty().mapNotNullTo(mutableSetOf()) { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content },
            version = health.getOrNull()?.text("version"),
            error = error,
            at = clock(),
        )
    }

    private fun read(base: HttpUrl, path: String): Result<JsonElement> = runCatching {
        val request = Request.Builder().url(base.newBuilder().addPathSegment(path).build()).header(COMPAT_HEADER, COMPAT_VERSION).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("/$path: HTTP ${response.code}")
            HydraJson.parseToJsonElement(response.body.string())
        }
    }

    private fun JsonElement.text(key: String): String? =
        ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

    companion object {
        const val CLOUD_SAVES = "cloud-saves-v2"
        const val CLOUD_SAVES_EPIC = "cloud-saves-v2-epic"
        const val CLOUD_SAVES_RECOMPILATION = "cloud-saves-v2-recompilation"
        const val LEGACY_BACKUPS = "cloud-saves-legacy"
        const val EMULATION_SAVES = "emulation-saves"
        const val DOWNLOAD_SOURCES = "download-sources"

        /** Every fix launcher 5 needs; a server without it is too old for the features in [NEEDS_LAUNCHER_5]. */
        const val LAUNCHER_5 = "launcher-5"
        private val NEEDS_LAUNCHER_5 = setOf(CLOUD_SAVES, CLOUD_SAVES_EPIC, CLOUD_SAVES_RECOMPILATION, EMULATION_SAVES, DOWNLOAD_SOURCES)

        private const val HEALTHY = "ok"

        /** Tells the server this client reads `/capabilities`' launcher requirement itself, so `/health` stays `ok`. */
        private const val COMPAT_HEADER = "X-Hydra-Compat"
        private const val COMPAT_VERSION = "1"

        private const val RETRY_AFTER_MS = 30_000L

        /** Trimmed, without trailing slashes; null when blank or not an http(s) URL with a host. */
        fun normalize(raw: String): HttpUrl? = raw.trim().trimEnd('/').takeIf { it.isNotEmpty() }?.toHttpUrlOrNull()

        /**
         * The features a Hydra API request needs from the server, or null when it belongs to Hydra
         * itself. Only saves and the user's download sources move: the same paths the desktop fork routes.
         */
        fun featuresFor(url: HttpUrl): List<String>? {
            val segments = url.pathSegments
            if (segments.getOrNull(0) != "profile") return null
            return when {
                segments.getOrNull(1) == "cloud-saves" -> buildList {
                    add(CLOUD_SAVES)
                    if (url.queryParameter("shop") == "epic") add(CLOUD_SAVES_EPIC)
                    if (url.queryParameter("recompilationSlug") != null) add(CLOUD_SAVES_RECOMPILATION)
                }
                segments.getOrNull(1) == "games" && segments.getOrNull(2) == "artifacts" -> listOf(LEGACY_BACKUPS)
                segments.getOrNull(1) == "emulation-saves" -> listOf(EMULATION_SAVES)
                segments.getOrNull(1) == "download-sources" -> listOf(DOWNLOAD_SOURCES)
                else -> null
            }
        }

        /** [url] (a Hydra API URL) on the server at [base], which may have a path of its own. */
        fun onServer(base: HttpUrl, url: HttpUrl): HttpUrl = base.newBuilder()
            .addEncodedPathSegments(url.encodedPath.removePrefix("/"))
            .encodedQuery(url.encodedQuery)
            .build()
    }
}

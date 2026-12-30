package gg.hydralauncher.mobile.feature.play

import app.amphora.sdk.settings.SettingsCatalog
import java.io.File
import kotlinx.serialization.Serializable

/** The biggest picture the game can draw; Android scales it up to the screen. */
@Serializable
internal enum class PlayResolution(val label: String, val size: String) {
    P540("540p", "960x540"),
    P720("720p", "1280x720"),
    P900("900p", "1600x900"),
    P1080("1080p", "1920x1080"),
}

/** What one game trades for speed in the built-in player. Starts out with the player's own defaults. */
@Serializable
internal data class Performance(
    val resolution: PlayResolution = PlayResolution.P720,
    /** Null for as many as the screen shows. */
    val frameRate: Int? = null,
    /** Skips the memory ordering PC processors guarantee. Phones have to imitate it, and some games rely on it. */
    val fastCpu: Boolean = false,
) {
    /** The same, as the player's own settings. */
    fun settings(): Map<String, String> = mapOf(
        SettingsCatalog.RESOLUTION to "custom",
        SettingsCatalog.RESOLUTION_CUSTOM to resolution.size,
        "display.frameRate" to (frameRate?.toString() ?: "screen"),
        "fex.tso" to if (fastCpu) "off" else "on",
    )
}

internal val FrameRates = listOf(null, 60, 30)

/**
 * What the built-in player runs [exe] with. An installer gets the defaults, whatever was chosen for its game, and
 * exact x87 math: with the faster kind, Inno Setup garbles its own text and can't find its files. The player turns
 * the faster kind off by itself only for some names, such as setup*.exe, and misses GameSetup.exe.
 */
internal fun playerSettings(exe: File, performance: Performance): Map<String, String> =
    if (isInstaller(exe)) Performance().settings() + ("fex.x87ReducedPrecision" to "off") else performance.settings()

package gg.hydralauncher.mobile.feature.play

import app.amphora.sdk.settings.SettingsCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PerformanceTest {
    @Test
    fun thePlayerKnowsEverySettingAndValue() {
        for (resolution in PlayResolution.entries) for (frameRate in FrameRates) for (fastCpu in listOf(true, false)) {
            Performance(resolution, frameRate, fastCpu).settings().forEach { (id, value) ->
                val spec = checkNotNull(SettingsCatalog[id]) { id }
                assertNull("$id = $value", spec.type.validate(value))
            }
        }
    }

    @Test
    fun installersRunWithExactMathAndNoneOfTheGamesOptions() {
        val fast = Performance(PlayResolution.P540, frameRate = 30, fastCpu = true)
        assertEquals(fast.settings(), playerSettings(File("/games/a/Celeste.exe"), fast))
        val installer = playerSettings(File("/games/a/GameSetup.exe"), fast)
        assertEquals(Performance().settings() + ("fex.x87ReducedPrecision" to "off"), installer)
        installer.forEach { (id, value) -> assertNull("$id = $value", checkNotNull(SettingsCatalog[id]) { id }.type.validate(value)) }
    }

    @Test
    fun aGameLeftAloneRunsWithThePlayersDefaults() {
        val settings = Performance().settings()
        assertEquals(SettingsCatalog[SettingsCatalog.RESOLUTION]?.default, settings[SettingsCatalog.RESOLUTION_CUSTOM])
        for (id in listOf("display.frameRate", "fex.tso")) assertEquals(SettingsCatalog[id]?.default, settings[id])
    }
}

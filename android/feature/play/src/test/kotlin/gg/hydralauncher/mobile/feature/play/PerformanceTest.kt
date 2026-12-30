package gg.hydralauncher.mobile.feature.play

import app.amphora.sdk.settings.SettingsCatalog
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
    fun aGameLeftAloneRunsWithThePlayersDefaults() {
        val settings = Performance().settings()
        assertEquals(SettingsCatalog[SettingsCatalog.RESOLUTION]?.default, settings[SettingsCatalog.RESOLUTION_CUSTOM])
        for (id in listOf("display.frameRate", "fex.tso")) assertEquals(SettingsCatalog[id]?.default, settings[id])
    }
}

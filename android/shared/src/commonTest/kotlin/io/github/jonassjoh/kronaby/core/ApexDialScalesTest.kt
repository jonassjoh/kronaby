package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.dial.DialContent
import io.github.jonassjoh.kronaby.core.dial.DialInput
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.dial.SunDialFeature
import io.github.jonassjoh.kronaby.core.dial.TemperatureDialFeature
import io.github.jonassjoh.kronaby.core.dial.TemperatureScale
import io.github.jonassjoh.kronaby.core.dial.TimeDialFeature
import kotlin.test.Test
import kotlin.test.assertEquals

class ApexDialScalesTest {
    private fun temperature(scale: TemperatureScale, celsius: Double) = TemperatureDialFeature().render(
        DialSettings(content = DialContent.TEMPERATURE, scale = scale),
        DialInput(temperatureCelsius = celsius),
    )

    @Test
    fun thirtyScaleIsAFullTurnAndHundredEndsWhereThirtyShowsTwentyFive() {
        assertEquals(HandAngles(180, 180), temperature(TemperatureScale.THIRTY, 15.0))
        assertEquals(HandAngles(0, 0), temperature(TemperatureScale.THIRTY, 30.0))
        assertEquals(HandAngles(348, 348), temperature(TemperatureScale.THIRTY, -1.0))
        // 100 on the printed 0–100 scale = 300°, the same spot as 25 on the 0–30 scale.
        assertEquals(temperature(TemperatureScale.THIRTY, 25.0), temperature(TemperatureScale.HUNDRED, 100.0))
    }

    @Test
    fun worldTimeOnTwentyFourHourSubdialTurnsOncePerDay() {
        val feature = TimeDialFeature(DialContent.WORLD_TIME)
        val settings = DialSettings(content = DialContent.WORLD_TIME, twentyFourHour = true)
        assertEquals(HandAngles(180, 180), feature.render(settings, DialInput(hour = 12, minute = 0)))
        assertEquals(HandAngles(277, 277), feature.render(settings, DialInput(hour = 18, minute = 30)))
        assertEquals(
            HandAngles(195, 180),
            feature.render(settings.copy(twentyFourHour = false), DialInput(hour = 18, minute = 30)),
        )
    }

    @Test
    fun sunTimeOnATwentyFourHourOnlySubdialTurnsOncePerDay() {
        val sunset = DialInput(sunHour = 20, sunMinute = 40)
        val settings = DialSettings(content = DialContent.SUN)
        assertEquals(HandAngles(310, 310), SunDialFeature().render(settings, sunset.copy(twentyFourHourOnly = true)))
        assertEquals(HandAngles(260, 240), SunDialFeature().render(settings, sunset))
        // A flag left from another content does not change a twelve-hour dial.
        assertEquals(HandAngles(260, 240), SunDialFeature().render(settings.copy(twentyFourHour = true), sunset))
    }
}

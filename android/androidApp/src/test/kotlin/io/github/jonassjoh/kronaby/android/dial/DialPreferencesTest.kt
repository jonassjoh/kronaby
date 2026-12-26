package io.github.jonassjoh.kronaby.android.dial

import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferenceWriter
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences
import io.github.jonassjoh.kronaby.core.dial.DialAccess
import io.github.jonassjoh.kronaby.core.dial.DialConfiguration
import io.github.jonassjoh.kronaby.core.dial.DialContent
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.dial.UvPeriod
import io.github.jonassjoh.kronaby.core.dial.WatchFaceMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DialPreferencesTest {
    @Test
    fun uvPeakRoundTripsAndOldFaceAndTemporarySettingsRetainHourlyMode() {
        val hourly = DialSettings(content = DialContent.UV_INDEX)
        val peak = hourly.copy(uvPeriod = UvPeriod.DAILY_MAXIMUM)
        // Later fields (24-hour, Home Assistant) were appended; the 8-field form is the legacy one.
        val legacy = DialSettingsCodec.encode(hourly).split('|').take(8).joinToString("|")
        assertEquals(hourly, DialSettingsCodec.decode(legacy))
        assertEquals(peak, DialSettingsCodec.decode(DialSettingsCodec.encode(peak)))
        assertNull(DialSettingsCodec.decode("$legacy|UNKNOWN"))
        assertNull(DialSettingsCodec.decode("$legacy|CURRENT_HOUR|extra"))
        val storage = Memory()
        storage.values["dial.configured"] = true
        repeat(3) { storage.values["dial.$it"] = legacy }
        storage.values["temporary_dial.settings"] = legacy
        val preferences = DialPreferences(storage)
        assertTrue(preferences.load().configured)
        assertTrue(preferences.load().dials.all { it == hourly })
        val configuration = preferences.load().copy(dials = listOf(peak, hourly, DialSettings()))
        preferences.save(configuration)
        assertEquals(configuration, preferences.load())
        assertEquals(legacy, storage.values["temporary_dial.settings"])
    }

    @Test
    fun uvSelectionRoundTripsAlongsideExistingWeatherSettings() {
        val preferences = DialPreferences(Memory())
        val uv = DialSettings(content = DialContent.UV_INDEX)
        val value = DialConfiguration(configured = true, dials = listOf(uv, DialSettings(), DialSettings()))
        preferences.save(value)
        assertEquals(value, preferences.load())
        assertEquals(uv, DialSettingsCodec.decode(DialSettingsCodec.encode(uv)))
    }

    @Test
    fun weekdayRoundTripsInSavedFaceAndTemporarySettingsWithoutChangingBindings() {
        val storage = Memory()
        storage.values["assignments.v2"] = "existing"
        val preferences = DialPreferences(storage)
        val weekday = DialSettings(content = DialContent.DAY_OF_WEEK)
        val value = DialConfiguration(configured = true, dials = listOf(DialSettings(), weekday, DialSettings()))
        preferences.save(value)
        assertEquals(value, preferences.load())
        assertEquals(weekday, DialSettingsCodec.decode(DialSettingsCodec.encode(weekday)))
        val dateWeekday = DialSettings(content = DialContent.DATE_WEEKDAY)
        assertEquals(dateWeekday, DialSettingsCodec.decode(DialSettingsCodec.encode(dateWeekday)))
        assertEquals("existing", storage.values["assignments.v2"])
    }

    @Test
    fun phoneBatteryDateAndStepsRoundTripWithoutChangingOtherPreferences() {
        val storage = Memory()
        storage.values["activity.goal"] = 12000
        val preferences = DialPreferences(storage)
        val value = DialConfiguration(
            configured = true,
            dials = listOf(
                DialSettings(content = DialContent.DATE),
                DialSettings(content = DialContent.PHONE_BATTERY),
                DialSettings(content = DialContent.STEPS),
            ),
        )
        preferences.save(value)
        assertEquals(value, preferences.load())
        assertEquals(12000, storage.values["activity.goal"])
    }

    @Test
    fun stepsSelectionRoundTripsWithoutChangingActivityGoalOrBindings() {
        val storage = Memory()
        storage.values["activity.goal"] = 12000
        storage.values["assignments.v2"] = "existing"
        val preferences = DialPreferences(storage)
        val value = DialConfiguration(
            configured = true,
            dials = listOf(DialSettings(), DialSettings(content = DialContent.STEPS), DialSettings()),
        )
        preferences.save(value)
        assertEquals(value, preferences.load())
        assertEquals(12000, storage.values["activity.goal"])
        assertEquals("existing", storage.values["assignments.v2"])
        assertEquals(DialContent.STEPS, DialSettingsCodec.decode(DialSettingsCodec.encode(value.dials[1]))?.content)
    }

    @Test
    fun unconfiguredWatchHasNoImplicitDefaultsAndSavingPreservesAssignmentsAndTally() {
        val storage = Memory()
        storage.values["assignments.v2"] = "existing bindings"
        storage.values["tally.value"] = 42
        val preferences = DialPreferences(storage)
        assertFalse(preferences.load().configured)
        val configuration = DialConfiguration(
            true,
            false,
            "Asia/Kathmandu",
            listOf(DialSettings(), DialSettings(content = DialContent.RAIN), DialSettings(content = DialContent.SUN)),
        )
        preferences.save(configuration)
        assertTrue(storage.durable)
        assertEquals(1, storage.edits)
        assertEquals(configuration, preferences.load())
        assertEquals("existing bindings", storage.values["assignments.v2"])
        assertEquals(42, storage.values["tally.value"])
        storage.values["dial.1"] = "corrupt"
        assertFalse(preferences.load().configured)
    }

    @Test
    fun oldControlSwitchMigratesToManagedOrOffAndUnsavedWatchesStartInRestoreOnly() {
        val storage = Memory()
        val preferences = DialPreferences(storage)
        assertEquals(WatchFaceMode.RESTORE_ONLY, preferences.load().mode)
        assertEquals(DialAccess.ALL, preferences.load().access)
        // An unsaved face ignores a stale switch value: nothing was ever written for it.
        storage.values["dial.controlled"] = true
        assertEquals(WatchFaceMode.RESTORE_ONLY, preferences.load().mode)

        storage.values["dial.configured"] = true
        repeat(3) { storage.values["dial.$it"] = DialSettingsCodec.encode(DialSettings()) }
        storage.values.remove("dial.controlled")
        assertEquals(WatchFaceMode.MANAGED, preferences.load().mode)
        assertTrue(preferences.load().managed)
        storage.values["dial.controlled"] = true
        assertEquals(WatchFaceMode.MANAGED, preferences.load().mode)
        storage.values["dial.controlled"] = false
        assertEquals(WatchFaceMode.OFF, preferences.load().mode)
        assertFalse(preferences.load().temporaryDisplays)
    }

    @Test
    fun savedModeAndDialAccessWinOverTheOldSwitchAndKeepDialChoices() {
        val storage = Memory()
        storage.values["dial.configured"] = true
        storage.values["dial.controlled"] = false
        repeat(3) { storage.values["dial.$it"] = DialSettingsCodec.encode(DialSettings()) }
        val preferences = DialPreferences(storage)

        val rain = DialSettings(content = DialContent.RAIN)
        WatchFaceMode.entries.forEach { mode ->
            DialAccess.entries.forEach { access ->
                val value = preferences.load().copy(
                    dials = listOf(DialSettings(), rain, DialSettings()),
                    mode = mode,
                    access = access,
                )
                preferences.save(value)
                assertEquals(value, preferences.load())
                assertEquals(rain, preferences.load().dials[1])
            }
        }
        storage.values["dial.mode"] = "UNKNOWN"
        storage.values["dial.access"] = "UNKNOWN"
        assertEquals(WatchFaceMode.OFF, preferences.load().mode)
        assertEquals(DialAccess.ALL, preferences.load().access)
    }

    @Test
    fun selectedWeatherCityRoundTripsWithoutChangingDialConfiguration() {
        val storage = Memory()
        val preferences = DialPreferences(storage)
        val location = WeatherLocation("Stockholm", 59.33, 18.07, "Europe/Stockholm")
        preferences.saveLocation(location)
        assertTrue(storage.durable)
        assertEquals(location, preferences.location())
        assertFalse(preferences.load().configured)
    }

    @Test
    fun pendingDisplayIsKeptDurablyBesideTheShownFaceAndSurvivesSavingTheFace() {
        val storage = Memory()
        val preferences = DialPreferences(storage)
        assertFalse(preferences.displayPending())

        preferences.saveDisplayPending(true)
        assertTrue(storage.durable)
        assertTrue(preferences.displayPending())
        // Copying another watch's settings keeps what describes this watch by the shown face's key.
        assertTrue(storage.values.keys.single().startsWith("dial.shown"))

        preferences.save(DialConfiguration(configured = true))
        preferences.saveShown(ShownFace(1, emptySet(), listOf(5), listOf(null)))
        assertTrue(DialPreferences(storage).displayPending())
        assertEquals(listOf(5), DialPreferences(storage).shown()?.modes)

        preferences.saveDisplayPending(false)
        assertFalse(storage.durable)
        assertFalse(DialPreferences(storage).displayPending())
    }

    @Test
    fun shownFaceIsKeptBesideTheSavedFaceWithoutADurableWrite() {
        val storage = Memory()
        val preferences = DialPreferences(storage)
        val face = DialConfiguration(configured = true)
        preferences.save(face)
        assertNull(preferences.shown())

        val shown = ShownFace(3, setOf(2), listOf(5, 10, 28), listOf(null, HandAngles(123, 123), null))
        preferences.saveShown(shown)

        assertFalse(storage.durable)
        assertEquals(shown, preferences.shown())
        assertEquals(face, preferences.load())
    }

    private class Memory : ModulePreferences {
        val values = mutableMapOf<String, Any>()
        var durable = false
        var edits = 0
        override fun string(key: String, default: String): String = values[key] as? String ?: default
        override fun integer(key: String, default: Int): Int = values[key] as? Int ?: default
        override fun boolean(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun edit(durable: Boolean, write: ModuleConfiguration) {
            this.durable = durable
            edits++
            write.writeTo(object : ModulePreferenceWriter {
                override fun string(key: String, value: String) {
                    values[key] = value
                }
                override fun integer(key: String, value: Int) {
                    values[key] = value
                }
                override fun boolean(key: String, value: Boolean) {
                    values[key] = value
                }
            })
        }
    }
}

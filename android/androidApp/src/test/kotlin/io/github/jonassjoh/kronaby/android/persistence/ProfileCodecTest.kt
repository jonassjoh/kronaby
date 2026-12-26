package io.github.jonassjoh.kronaby.android.persistence

import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.dial.DialContent
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.profiles.ActiveProfiles
import io.github.jonassjoh.kronaby.core.profiles.ButtonProfile
import io.github.jonassjoh.kronaby.core.profiles.ProfileNotifications
import io.github.jonassjoh.kronaby.core.profiles.ProfilePlace
import io.github.jonassjoh.kronaby.core.profiles.WatchProfile
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfileCodecTest {
    private val light = ActionAssignment(ActionTrigger(WatchButton.TOP, WatchGesture.PRESS), WatchAction.FLASHLIGHT)
    private val dice = ActionAssignment(ActionTrigger(WatchButton.BOTTOM, WatchGesture.PRESS), WatchAction.DICE)

    @Test
    fun pusherProfilesSurviveARoundTrip() {
        val profiles = listOf(ButtonProfile("Office", listOf(light, dice)), ButtonProfile("Empty", emptyList()))
        assertEquals(profiles, ProfileCodec.decode(ProfileCodec.encode(profiles)))
    }

    @Test
    fun watchProfilesSurviveARoundTrip() {
        val office = WatchProfile(
            "Office",
            mapOf(WatchButton.TOP to "Work", WatchButton.BOTTOM to "Home"),
            ProfileNotifications.CALLS_ONLY,
            days = 0b0111110,
            place = ProfilePlace(49.6, 8.3, 150),
        )
        val manual = WatchProfile("Manual")
        assertEquals(listOf(office, manual), ProfileCodec.decodeWatch(ProfileCodec.encodeWatch(listOf(office, manual))))
    }

    @Test
    fun olderLinesKeepTheirGesturesAndTheirRulesBecomeWatchProfiles() {
        // name, days, start, end, lat, lon, radius, assignments, notifications, button
        val assignments = AssignmentCodec.encode(listOf(light, dice)).sorted().joinToString(";")
        val old = listOf(
            "Office\t62\t480\t1020\t49.6\t8.3\t150\t$assignments\tCALLS_ONLY",
            "Shift\t0\t480\t1020\t\t\t\t$assignments\tALL\tBOTTOM",
            "Plain\t0\t480\t1020\t\t\t\t$assignments",
        ).joinToString("\n")
        assertEquals(
            listOf(
                ButtonProfile("Office", listOf(light, dice)),
                // An older one-pusher profile only held gestures of its own pusher.
                ButtonProfile("Shift", listOf(dice)),
                ButtonProfile("Plain", listOf(light, dice)),
            ).map { it.name to it.assignments.toSet() },
            ProfileCodec.decode(old).map { it.name to it.assignments.toSet() },
        )
        assertEquals(
            listOf(
                WatchProfile(
                    "Office",
                    WatchButton.entries.associateWith { "Office" },
                    ProfileNotifications.CALLS_ONLY,
                    days = 62,
                    place = ProfilePlace(49.6, 8.3, 150),
                ),
            ),
            ProfileCodec.decodeLegacyWatchProfiles(old),
        )
        assertEquals(mapOf("Shift" to WatchButton.BOTTOM), ProfileCodec.legacyButtons(old))
        // A one-button profile never switched by itself, so its rules give no watch profile.
        val ruled = "Night	2	1320	360				$assignments	NONE	TOP"
        assertEquals(emptyList(), ProfileCodec.decodeLegacyWatchProfiles(ruled))
        assertEquals(emptyList(), ProfileCodec.decodeWatch("Broken	1	2"))
    }

    @Test
    fun theProfilesInUseSurviveARoundTrip() {
        val active = ActiveProfiles(mapOf(WatchButton.BOTTOM to "Shift", WatchButton.TOP to "Top A"))
        assertEquals(active.buttons, ProfileCodec.decodeActiveButtons(ProfileCodec.encodeActiveButtons(active)))
        assertEquals(emptyMap(), ProfileCodec.decodeActiveButtons("nonsense\nTOP\t"))
    }

    @Test
    fun watchFaceAndAlarmsOfAWatchProfileSurviveARoundTrip() {
        val face =
            listOf(DialSettings(), DialSettings(content = DialContent.DATE), DialSettings(content = DialContent.SUN))
        val office = WatchProfile("Office", face = face, alarms = listOf(WeeklyAlarm(1, 7 * 60)))
        val none = WatchProfile("Plain", alarms = emptyList())
        val text = ProfileCodec.encodeWatch(listOf(office, none))
        assertEquals(listOf(office, none), ProfileCodec.decodeWatch(text))
        // Written before watch profiles could hold them: the line ends after the pushers.
        val short = ProfileCodec.encodeWatch(listOf(office)).split('\t').dropLast(2).joinToString("\t")
        assertEquals(listOf(office.copy(face = null, alarms = null)), ProfileCodec.decodeWatch(short))
    }

    @Test
    fun aNameWithAControlCharacterIsNotValid() {
        assertTrue(ProfileCodec.validName("Night shift"))
        listOf("Night\rshift", "Night\tshift", "Night\nshift", "Night\u0085shift").forEach { name ->
            assertFalse(ProfileCodec.validName(name))
        }
    }

    @Test
    fun aCarriageReturnInANameDoesNotSplitTheProfile() {
        // Such a name is refused when it is given; one that got in all the same must not cost the profile.
        val profiles = listOf(ButtonProfile("Night\rshift", listOf(light)), ButtonProfile("Day", listOf(dice)))
        assertEquals(listOf("Night shift", "Day"), ProfileCodec.decode(ProfileCodec.encode(profiles)).map { it.name })
        val watch = listOf(WatchProfile("Night\rshift", mapOf(WatchButton.TOP to "Night\rshift")))
        assertEquals(
            listOf(WatchProfile("Night shift", mapOf(WatchButton.TOP to "Night shift"))),
            ProfileCodec.decodeWatch(ProfileCodec.encodeWatch(watch)),
        )
    }

    @Test
    fun aTabInADialDoesNotLoseTheWatchProfile() {
        val face = listOf(DialSettings(haEntity = "sensor.a\tb\nc|d"), DialSettings(), DialSettings())
        val decoded = ProfileCodec.decodeWatch(ProfileCodec.encodeWatch(listOf(WatchProfile("Office", face = face))))
        assertEquals("sensor.abcd", decoded.single().face?.first()?.haEntity)
    }
}

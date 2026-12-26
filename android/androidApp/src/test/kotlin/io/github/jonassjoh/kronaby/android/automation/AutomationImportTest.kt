package io.github.jonassjoh.kronaby.android.automation

import kotlin.test.Test
import kotlin.test.assertEquals

class AutomationImportTest {
    private val fileOn = mapOf<String, Any>("enabled" to true, "token" to "file-token")

    @Test
    fun anImportNeverSwitchesAutomationOn() {
        val heldOff = mapOf<String, Any>("enabled" to false, "token" to "file-token")

        val freshInstall = emptyMap<String, Any>()
        val switchedOff = mapOf("enabled" to false, "token" to "file-token")
        val onWithAnotherToken = mapOf("enabled" to true, "token" to "own-token")

        assertEquals(heldOff, AutomationPreferences.importable(fileOn, freshInstall))
        assertEquals(heldOff, AutomationPreferences.importable(fileOn, switchedOff))
        assertEquals(heldOff, AutomationPreferences.importable(fileOn, onWithAnotherToken))
    }

    @Test
    fun automationStaysOnOnlyWithTheTokenAlreadyAccepted() {
        val current = mapOf("enabled" to true, "token" to "file-token")
        assertEquals(fileOn, AutomationPreferences.importable(fileOn, current))

        val withoutToken = mapOf<String, Any>("enabled" to true)
        assertEquals(mapOf<String, Any>("enabled" to false), AutomationPreferences.importable(withoutToken, current))
        assertEquals(
            mapOf<String, Any>("enabled" to false),
            AutomationPreferences.importable(withoutToken, mapOf("enabled" to true)),
        )
    }

    @Test
    fun aFileWithAutomationOffIsTakenAsItIs() {
        val current = mapOf("enabled" to true, "token" to "own-token")
        val fileOff = mapOf<String, Any>("enabled" to false, "token" to "file-token")
        val tokenOnly = mapOf<String, Any>("token" to "file-token")

        assertEquals(fileOff, AutomationPreferences.importable(fileOff, current))
        assertEquals(tokenOnly, AutomationPreferences.importable(tokenOnly, current))
    }
}

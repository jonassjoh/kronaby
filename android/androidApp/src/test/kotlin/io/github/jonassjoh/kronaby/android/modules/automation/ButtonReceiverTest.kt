package io.github.jonassjoh.kronaby.android.modules.automation

import io.github.jonassjoh.kronaby.android.modules.FeatureMemory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ButtonReceiverTest {
    @Test
    fun everyAppGetsAKeyOfItsOwnAndGoingBackKeepsTheSavedOne() {
        val open = ButtonReceiver()
        assertNull(open.packageName)
        val tasker = open.choose("tasker", open)
        assertEquals("tasker", tasker.packageName)
        assertEquals(24, tasker.key.length)

        // The same app again, and back to it before saving: its profile keeps working.
        assertEquals(tasker, tasker.choose("tasker", tasker))
        val automate = tasker.choose("automate", tasker)
        assertNotEquals(tasker.key, automate.key)
        assertEquals(tasker, automate.choose("tasker", tasker))
        assertEquals(ButtonReceiver(), automate.choose("", tasker))
    }

    @Test
    fun receiverAndKeySurviveAReloadAndAnAppWithoutAKeyCountsAsNone() {
        val store = FeatureMemory()
        val tasker = ButtonReceiver().choose("tasker", ButtonReceiver())
        store.edit(durable = true, write = tasker.configuration)
        assertEquals(tasker, ButtonReceiver.load(store))

        store.edit(durable = true, write = ButtonReceiver("tasker", "").configuration)
        assertEquals(ButtonReceiver(), ButtonReceiver.load(store))
        store.edit(durable = true, write = ButtonReceiver().configuration)
        assertTrue(ButtonReceiver.load(store).key.isEmpty())
        assertEquals(ButtonReceiver(), ButtonReceiver.load(null))
    }
}

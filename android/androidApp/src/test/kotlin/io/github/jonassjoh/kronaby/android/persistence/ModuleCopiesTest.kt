package io.github.jonassjoh.kronaby.android.persistence

import io.github.jonassjoh.kronaby.android.modules.webhook.WebhookSettings
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.ModuleEnablement
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModuleCopiesTest {
    @Test
    fun retiringCameraRemovesItsOriginalAndCopyBindingsWithoutTouchingInstalledModules() {
        val prefs = TestPreferences()
        val store = WatchActionStore(prefs.instance)
        val camera = store.addCopy(WatchAction.CAMERA)
        val webhook = store.addCopy(WatchAction.WEBHOOK)
        val kept = ActionAssignment(ActionTrigger(WatchButton.TOP, WatchGesture.DOUBLE_PRESS), webhook)
        store.saveModuleConfiguration(
            listOf(
                ActionAssignment(ActionTrigger(WatchButton.TOP, WatchGesture.PRESS), WatchAction.CAMERA),
                ActionAssignment(ActionTrigger(WatchButton.BOTTOM, WatchGesture.PRESS), camera),
                kept,
            ),
            ModuleEnablement(setOf(WatchAction.CAMERA, camera, webhook)),
        )
        store.forModule(camera).edit(write = ModuleConfiguration { it.string("old.setting", "remove") })
        store.edit(write = ModuleConfiguration { it.integer("activity.goal", 12000) })
        val installed = WatchAction.entries.filterNot {
            it == WatchAction.CAMERA || it == WatchAction.AUTOMATION || it == WatchAction.NOTIFICATION
        }.toSet()
        store.removeUnavailableModules(installed)
        assertEquals(listOf(kept), store.assignments())
        assertEquals(listOf(webhook), store.copies())
        assertEquals(setOf(webhook), store.moduleEnablement().disabled)
        assertEquals(12000, store.integer("activity.goal"))
        assertTrue(prefs.values.keys.none { it.startsWith("copy.${camera.name}.") })
        store.removeUnavailableModules(installed)
        assertEquals(listOf(kept), store.assignments())
        assertEquals(2, store.addCopy(WatchAction.CAMERA).number)
        assertEquals("", store.forModule(camera).string("old.setting"))
    }

    @Test
    fun removalPurgesOnlyThatCopyAndNumberReuseIsFresh() {
        val prefs = TestPreferences()
        val store = WatchActionStore(prefs.instance)
        store.edit(write = ModuleConfiguration { it.string("webhook.default.url", "https://original.example") })
        val second = store.addCopy(WatchAction.WEBHOOK)
        val third = store.addCopy(WatchAction.WEBHOOK)
        assertEquals(2, second.number)
        assertEquals(3, third.number)
        val binding = ActionAssignment(ActionTrigger(WatchButton.TOP, WatchGesture.PRESS), second)
        store.saveModuleConfiguration(
            listOf(binding),
            ModuleEnablement(setOf(second)),
            ModuleConfiguration {
                it.string("webhook.default.url", "https://copy.example")
                it.string("webhook.default.headers", "Authorization: private-value")
                it.boolean("display.restore_time", true)
            },
            second,
        )
        assertFalse(store.moduleEnablement().isEnabled(second))
        assertEquals("https://original.example", store.forModule(WatchAction.WEBHOOK).string("webhook.default.url"))
        store.forModule(third).edit(write = ModuleConfiguration { it.integer("counter", 9) })
        store.removeCopy(second)
        assertTrue(store.assignments().isEmpty())
        assertTrue(prefs.values.keys.none { it.startsWith("copy.${second.name}.") })
        assertEquals(9, store.forModule(third).integer("counter"))
        val replacement = store.addCopy(WatchAction.WEBHOOK)
        assertEquals(second, replacement)
        assertTrue(store.moduleEnablement().isEnabled(replacement))
        assertEquals("", store.forModule(replacement).string("webhook.default.url"))
        assertFalse(store.forModule(replacement).boolean("display.restore_time"))
        assertEquals(4, store.addCopy(WatchAction.WEBHOOK).number)
        assertFails { store.removeCopy(WatchAction.WEBHOOK) }
        assertEquals("https://original.example", store.string("webhook.default.url"))
    }

    @Test
    fun aNumberAMacroStillListsIsNotGivenToANewCopy() {
        val store = WatchActionStore(TestPreferences().instance)
        val second = store.addCopy(WatchAction.WEBHOOK)
        val third = store.addCopy(WatchAction.WEBHOOK)
        store.removeCopy(second)
        val created = store.addCopy(WatchAction.WEBHOOK, reserved = listOf(second))
        assertEquals(4, created.number)
        assertEquals(listOf(third, created), store.copies())
        // Another type's reservation does not matter, and once no macro lists the number it is free again.
        assertEquals(second, store.addCopy(WatchAction.WEBHOOK, reserved = listOf(WatchAction.MQTT.instance(2))))
    }

    @Test
    fun aRemovedCopyComesBackWithItsSettingsUnderItsOldIdentity() {
        val store = WatchActionStore(TestPreferences().instance)
        val first = store.addCopy(WatchAction.WEBHOOK)
        val second = store.addCopy(WatchAction.WEBHOOK)
        store.forModule(first).edit(write = ModuleConfiguration { it.string("url", "first") })
        store.forModule(second).edit(
            write = ModuleConfiguration {
                it.string("url", "second")
                it.integer("pulses", 3)
                it.boolean("feedback", true)
            },
        )
        val settings = store.copySettings(second)
        store.removeCopy(second)
        assertEquals("", store.forModule(second).string("url", ""))

        store.restoreCopy(second, settings, enabled = false)
        assertEquals(listOf(first, second), store.copies())
        assertEquals("second", store.forModule(second).string("url", ""))
        assertEquals(3, store.forModule(second).integer("pulses", 0))
        assertTrue(store.forModule(second).boolean("feedback", false))
        assertEquals("first", store.forModule(first).string("url", ""))
        assertEquals(setOf(second), store.moduleEnablement().disabled)
        // The identity is taken again.
        assertFails { store.restoreCopy(second, settings, enabled = true) }
        assertFails { store.copySettings(WatchAction.WEBHOOK) }
    }

    @Test
    fun legacyProfilesMoveBindingsAndCredentialsExactlyOnce() {
        val prefs = TestPreferences()
        val store = WatchActionStore(prefs.instance)
        val trigger = ActionTrigger(WatchButton.BOTTOM, WatchGesture.DOUBLE_PRESS)
        store.saveModuleConfiguration(
            listOf(ActionAssignment(trigger, WatchAction.WEBHOOK)),
            ModuleEnablement(),
            ModuleConfiguration {
                it.string("webhook.default.url", "https://default.example")
                it.string("webhook.BOTTOM.DOUBLE_PRESS.url", "https://other.example")
                it.string("webhook.BOTTOM.DOUBLE_PRESS.method", "PATCH")
                it.string("webhook.BOTTOM.DOUBLE_PRESS.headers", "X-Token: private")
            },
        )
        store.migrateCopies(WatchAction.WEBHOOK, WebhookSettings.legacyMigration(store, "webhook"))
        val copy = store.copies().single()
        assertEquals(copy, store.assignments().single().action)
        assertEquals("https://other.example", WebhookSettings.load(store.forModule(copy)).request.url)
        assertEquals("PATCH", WebhookSettings.load(store.forModule(copy)).request.method)
        assertEquals("", store.string("webhook.BOTTOM.DOUBLE_PRESS.headers"))
        store.removeCopy(copy)
        store.migrateCopies(WatchAction.WEBHOOK, WebhookSettings.legacyMigration(store, "webhook"))
        assertTrue(store.copies().isEmpty())
        assertEquals("https://default.example", WebhookSettings.load(store).request.url)
    }

    @Test
    fun copyingAnotherTypeAndAnotherWatchKeepTheirOwnNumbering() {
        val store = WatchActionStore(TestPreferences().instance)
        assertEquals(2, store.addCopy(WatchAction.WEBHOOK).number)
        assertEquals(2, store.addCopy(WatchAction.FIND_PHONE).number)
        val otherWatch = WatchActionStore(TestPreferences().instance)
        assertEquals(2, otherWatch.addCopy(WatchAction.WEBHOOK).number)
    }
}

package io.github.jonassjoh.kronaby.android.persistence

import io.github.jonassjoh.kronaby.core.actions.WatchAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ActionTitlesTest {
    @Test
    fun aWatchTakesOverTheSlotTitlesOfItsOwnActionsOnce() {
        val store = WatchActionStore(TestPreferences().instance)
        val webhook = store.addCopy(WatchAction.WEBHOOK)
        val slotTitles = mapOf(
            WatchAction.FLASHLIGHT.name to "Torch",
            webhook.name to "Garage",
            // A copy only another watch of the slot has, and an emptied title.
            WatchAction.WEBHOOK.instance(3).name to "Fan",
            WatchAction.DICE.name to " ",
        )
        store.adoptTitles(slotTitles)
        assertEquals(mapOf(WatchAction.FLASHLIGHT.name to "Torch", webhook.name to "Garage"), store.titles())

        // From then on the titles are the watch's own: the slot's are not read again.
        store.saveTitle(webhook, "Gate")
        store.saveTitle(WatchAction.FLASHLIGHT, "")
        store.adoptTitles(slotTitles)
        assertEquals(mapOf(webhook.name to "Gate"), store.titles())
    }

    @Test
    fun twoWatchesOfOneSlotNoLongerShareATitle() {
        val slotTitles = mapOf(WatchAction.WEBHOOK.instance(2).name to "Garage")
        val first = WatchActionStore(TestPreferences().instance)
        val second = WatchActionStore(TestPreferences().instance)
        val copy = first.addCopy(WatchAction.WEBHOOK)
        assertEquals(copy, second.addCopy(WatchAction.WEBHOOK))
        first.adoptTitles(slotTitles)
        second.adoptTitles(slotTitles)

        // Removing the copy on one watch clears its title there only.
        first.removeCopy(copy)
        first.saveTitle(copy, "")
        assertTrue(first.titles().isEmpty())
        assertEquals(slotTitles, second.titles())
    }

    @Test
    fun aNewWatchStartsWithoutTheTitlesOfItsSlot() {
        val slotTitles = mapOf(WatchAction.FLASHLIGHT.name to "Torch")
        val store = WatchActionStore(TestPreferences().instance)
        store.adoptTitles(slotTitles)
        store.addCopy(WatchAction.WEBHOOK)
        store.adoptTitles(slotTitles)
        assertTrue(store.titles().isEmpty())
    }

    @Test
    fun copiedSettingsBringTheirTitlesAndDropTheTargetOnes() {
        val source = TestPreferences()
        val target = TestPreferences()
        val from = WatchActionStore(source.instance)
        val garage = from.addCopy(WatchAction.WEBHOOK)
        from.adoptTitles(emptyMap())
        from.saveTitle(garage, "Garage")
        val to = WatchActionStore(target.instance)
        val fan = to.addCopy(WatchAction.WEBHOOK)
        val targetSlotTitles = mapOf(fan.name to "Fan", WatchAction.DICE.name to "Game night")
        to.adoptTitles(targetSlotTitles)
        to.edit(write = ModuleConfiguration { it.integer("activity.goal", 9000) })

        assertTrue(WatchActionStore.copy(source.instance, target.instance))
        assertEquals(mapOf(garage.name to "Garage"), to.titles())
        assertEquals(9000, to.integer("activity.goal"))
    }

    @Test
    fun settingsCopiedFromAWatchWithoutTitlesDoNotGetTheTargetSlotOnes() {
        val source = TestPreferences()
        val target = TestPreferences()
        val copy = WatchActionStore(source.instance).addCopy(WatchAction.WEBHOOK)
        val to = WatchActionStore(target.instance)
        to.addCopy(WatchAction.WEBHOOK)
        val targetSlotTitles = mapOf(copy.name to "Fan")
        to.adoptTitles(targetSlotTitles)

        assertTrue(WatchActionStore.copy(source.instance, target.instance))
        to.adoptTitles(targetSlotTitles)
        assertTrue(to.titles().isEmpty())
    }
}

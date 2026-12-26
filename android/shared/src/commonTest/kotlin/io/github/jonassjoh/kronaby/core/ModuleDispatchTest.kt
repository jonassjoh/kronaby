package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.actions.FeatureAvailability
import io.github.jonassjoh.kronaby.core.actions.FeatureRegistry
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModuleDispatchTest {
    @Test
    fun injectedModulesNeedNoConcreteDispatchBranchesAndExitEventIsNotReplayed() {
        val mode = FakeFeature(WatchAction.TALLY_COUNTER)
        val other = FakeFeature(WatchAction.MEDIA_PLAY)
        val registry = FeatureRegistry(listOf(mode, other))
        var active: WatchAction? = mode.action
        val delegated = mutableListOf<WatchAction>()
        registry.dispatchButtonEvent(WatchButtonEvent(1, 1), active) { feature, _ ->
            delegated += feature.action
            active = null
        }
        assertEquals(listOf(mode.action), delegated)
        assertEquals(null, active)
        delegated.clear()
        registry.dispatchButtonEvent(WatchButtonEvent(0, 1), active) { feature, _ -> delegated += feature.action }
        assertEquals(listOf(mode.action, other.action), delegated)
    }

    @Test
    fun emergencyIsHeardDuringAnActiveModeButNotOnAGestureTheModeUses() {
        val press = WatchButtonEvent(0, 1)
        val mode = FakeFeature(WatchAction.FIND_PHONE)
        val claiming = FakeFeature(WatchAction.TALLY_COUNTER, claimed = press)
        val emergency = FakeFeature(WatchAction.EMERGENCY.instance(2))
        val other = FakeFeature(WatchAction.MEDIA_PLAY)
        var enabled = true
        val registry = FeatureRegistry(listOf(mode, claiming, emergency, other)) { it != emergency.action || enabled }
        fun heard(event: WatchButtonEvent, active: WatchAction) = buildList {
            registry.dispatchButtonEvent(event, active) { feature, _ -> add(feature.action) }
        }
        assertEquals(listOf(mode.action, emergency.action), heard(press, mode.action))
        assertEquals(listOf(claiming.action), heard(press, claiming.action))
        assertEquals(listOf(claiming.action, emergency.action), heard(WatchButtonEvent(0, 11), claiming.action))
        enabled = false
        assertEquals(listOf(mode.action), heard(press, mode.action))
    }

    @Test
    fun disabledModulesCannotExecuteButReceiveLifecycleCleanup() {
        val module = FakeFeature(WatchAction.MEDIA_PLAY)
        var enabled = false
        val registry = FeatureRegistry(listOf(module)) { enabled }
        var calls = 0
        assertFalse(registry.execute(module.action) { calls++ })
        registry.dispatchButtonEvent(WatchButtonEvent(0, 1)) { _, _ -> calls++ }
        assertEquals(0, calls)
        registry.onDisconnected()
        assertEquals(1, module.disconnects)
        enabled = true
        assertTrue(registry.execute(module.action) { calls++ })
        assertEquals(1, calls)
        assertFalse(registry.execute(WatchAction.MEDIA_NEXT_TRACK) { calls++ })
    }

    @Test
    fun duplicateRegistrationsAreRejected() {
        assertFailsWith<IllegalArgumentException> {
            FeatureRegistry(listOf(FakeFeature(WatchAction.MEDIA_PLAY), FakeFeature(WatchAction.MEDIA_PLAY)))
        }
    }

    private class FakeFeature(override val action: WatchAction, private val claimed: WatchButtonEvent? = null) :
        WatchFeature {
        var disconnects = 0
        override fun claims(event: WatchButtonEvent) = event == claimed
        override fun availability() = FeatureAvailability(emptySet())
        override fun onDisconnected() {
            disconnects++
        }
    }
}

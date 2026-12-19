package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SwapSupportTest {
    private val home = setOf("com.launcher")
    private val self = "com.minxf1.self"

    @Test
    fun consentKeyIsOutsideSettingsStores() {
        val settingsKeys = Flag.entries.map { it.key } + IntSetting.entries.map { it.key }
        assert(SwapMode.KEY_ROOT_HELPER !in settingsKeys)
        assert(SwapMode.STORE !in listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES))
    }

    @Test
    fun planAcceptsTwoDistinctApps() {
        assertEquals(SwapPlan("a", "b"), SwapPlanner.plan("a", "b", home, self))
    }

    @Test
    fun planRejectsUnsafeMissingHomeSelfAndSame() {
        assertNull(SwapPlanner.plan(null, "b", home, self))
        assertNull(SwapPlanner.plan("a", " ", home, self))
        assertNull(SwapPlanner.plan("a", "a", home, self))
        assertNull(SwapPlanner.plan("com.launcher", "b", home, self))
        assertNull(SwapPlanner.plan("a", self, home, self))
        assertNull(SwapPlanner.plan("a", "com.android.systemui", home, self))
    }

    @Test
    fun restoreOnlyReplacesSwappedMissingOrHomeApps() {
        val plan = SwapPlan("a", "b")
        // Swap half done: b is on upper, lower shows launcher.
        assertEquals("a" to "b", SwapPlanner.restore(plan, "b", "com.launcher", home))
        // Already original: nothing to do.
        assertEquals(null to null, SwapPlanner.restore(plan, "a", "b", home))
        // An unrelated app on lower must not be clobbered.
        assertEquals("a" to null, SwapPlanner.restore(plan, "b", "other", home))
        assertNotNull(SwapPlanner.restore(plan, null, null, home).first)
    }
}

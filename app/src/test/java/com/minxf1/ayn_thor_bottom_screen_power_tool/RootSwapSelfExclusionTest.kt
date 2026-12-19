package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootSwapSelfExclusionTest {
    private val base = "com.example.ayn_thor_bottom_screen_power_tool"
    private val automation = "$base.automation"

    @Test
    fun normalBuildProtectsBothVariants() {
        assertTrue(RootSwap.isSelfPackage(base, base))
        assertTrue(RootSwap.isSelfPackage(automation, base))
    }

    @Test
    fun automationBuildProtectsBothVariants() {
        assertTrue(RootSwap.isSelfPackage(base, automation))
        assertTrue(RootSwap.isSelfPackage(automation, automation))
    }

    @Test
    fun unrelatedPackagesAreNotProtected() {
        assertFalse(RootSwap.isSelfPackage("com.android.settings", base))
        assertFalse(RootSwap.isSelfPackage(null, base))
    }

    @Test
    fun systemAndHomePackagesAreProtected() {
        val home = "com.example.launcher"
        assertTrue(RootSwap.isProtectedPackage("android", base, home))
        assertTrue(RootSwap.isProtectedPackage("com.android.systemui", base, home))
        assertTrue(RootSwap.isProtectedPackage(home, base, home))
        assertTrue(RootSwap.isProtectedPackage(null, base, home))
    }

    @Test
    fun bothSelfIdsAreProtectedForAnyBuild() {
        assertTrue(RootSwap.isProtectedPackage(base, automation, null))
        assertTrue(RootSwap.isProtectedPackage(automation, base, null))
    }

    @Test
    fun ordinaryAppsAreNotProtected() {
        assertFalse(RootSwap.isProtectedPackage("com.android.settings", base, "com.example.launcher"))
        assertFalse(RootSwap.isProtectedPackage("com.android.systemui.other", base, null))
        assertFalse(RootSwap.isProtectedPackage("androidx.app", base, null))
        assertFalse(RootSwap.isProtectedPackage("com.example.app", base, null))
    }

    @Test
    fun similarPrefixesAreNotProtected() {
        assertFalse(RootSwap.isSelfPackage("$base.other", base))
        assertFalse(RootSwap.isSelfPackage("${base}x", automation))
        assertFalse(RootSwap.isSelfPackage("$automation.extra", base))
        assertFalse(RootSwap.isSelfPackage("com.example", base))
    }
}

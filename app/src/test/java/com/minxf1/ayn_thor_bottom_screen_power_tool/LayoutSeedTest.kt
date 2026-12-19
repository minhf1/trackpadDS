package com.minxf1.ayn_thor_bottom_screen_power_tool

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Thor lower display 1240x1080 at 369 dpi: 16 dp margin is 37 px, 8 dp gap is 18 px. Button size comes from the seed. */
class LayoutSeedTest {
    private val width = 1240
    private val height = 1080
    private val size = SeedConfig.ints("ui_config").getValue("button_size")
    private val density = 369 / 160f
    private fun dp(value: Int) = (value * density).roundToInt()

    private fun section(name: String): Map<String, Int> = SeedConfig.ints(name)

    private fun overlaps(a: Pair<Int, Int>, b: Pair<Int, Int>) =
        a.first < b.first + size && b.first < a.first + size &&
            a.second < b.second + size && b.second < a.second + size

    private val positions = section("floating_positions")

    private fun controlBounds() = Control.entries.associateWith { control ->
        val x = positions["${control.positionKey}_x"]
        val y = positions["${control.positionKey}_y"]
        if (x != null && y != null) x to y else control.fallbackPosition(width, height, size, dp(16), dp(8))
    }

    @Test fun everyControlFitsTheThorDisplay() {
        for ((control, position) in controlBounds()) {
            assertTrue("$control $position", position.first in 0..(width - size) && position.second in 0..(height - size))
        }
    }

    @Test fun noTwoControlsOverlapIncludingAutoClickAndNavigationToggle() {
        val bounds = controlBounds().entries.toList()
        for (i in bounds.indices) for (j in i + 1 until bounds.size) {
            assertFalse(
                "${bounds[i].key} ${bounds[i].value} overlaps ${bounds[j].key} ${bounds[j].value}",
                overlaps(bounds[i].value, bounds[j].value)
            )
        }
        assertFalse(positions.containsKey("nav_auto_click_x"))
    }

    @Test fun seededMirrorButtonsFitAndDoNotOverlap() {
        // Only coordinate keys are ints; drag_enabled is a boolean validated in DefaultsAndPolicyRegressionTest.
        val mirror = SeedConfig.section("mirror_positions")
            .filterKeys { it.endsWith("_x") || it.endsWith("_y") }
            .mapValues { (key, value) -> value as? Int ?: throw AssertionError("mirror_positions/$key is not an integer: $value") }
        val margin = dp(MirrorConstants.Layout.BUTTON_MARGIN_DP)
        val gap = dp(MirrorConstants.Layout.BUTTON_GAP_DP)
        val placed = MirrorControl.entries.map {
            val x = mirror["${it.positionKey}_x"]
            val y = mirror["${it.positionKey}_y"]
            // Same fallback as MirrorActivity.applyMirrorButtonPosition for unseeded buttons.
            it to ((x ?: (width - size - margin).coerceAtLeast(0)) to (y ?: (margin + it.slot * (size + gap))))
        }
        for ((control, position) in placed) {
            assertTrue("$control", position.first in 0..(width - size) && position.second in 0..(height - size))
        }
        for (i in placed.indices) for (j in i + 1 until placed.size) {
            assertFalse("${placed[i].first}/${placed[j].first}", overlaps(placed[i].second, placed[j].second))
        }
    }

    @Test fun seedVersionCoversTheMigration() {
        assertTrue(SeedConfig.version >= LayoutMigration.SINCE_VERSION)
    }

    @Test fun migrationMovesOnlyTheExactOriginalConflictingDefaults() {
        val original = mapOf(
            "nav_zoom_out_x" to 1139, "nav_zoom_out_y" to 516,
            "nav_zoom_in_x" to 0, "nav_zoom_in_y" to 516,
            "nav_swap_x" to 780, "nav_swap_y" to 978
        )
        val fixes = LayoutMigration.fixes(original, positions)
        assertEquals(617, fixes["nav_zoom_out_y"])
        assertEquals(1139, fixes["nav_zoom_out_x"])
        assertEquals(510, fixes["nav_zoom_in_y"])
        assertEquals(889, fixes["nav_swap_x"])
        // The migrated values equal the new seed.
        for ((key, value) in fixes) assertEquals(key, positions[key], value)
    }

    @Test fun customPositionsAreNeverMigrated() {
        assertTrue(LayoutMigration.fixes(mapOf("nav_zoom_out_x" to 1139, "nav_zoom_out_y" to 520), positions).isEmpty())
        assertTrue(LayoutMigration.fixes(mapOf("nav_zoom_out_x" to 1100, "nav_zoom_out_y" to 516), positions).isEmpty())
        assertTrue(LayoutMigration.fixes(mapOf("nav_zoom_out_x" to 1139), positions).isEmpty())
        assertTrue(LayoutMigration.fixes(mapOf("nav_zoom_out_x" to 1139L, "nav_zoom_out_y" to 516L), positions).isEmpty())
        assertTrue(LayoutMigration.fixes(emptyMap<String, Int>(), positions).isEmpty())
    }

    @Test fun migrationSkipsPairsWithoutACompleteTarget() {
        val old = mapOf("nav_zoom_out_x" to 1139, "nav_zoom_out_y" to 516)
        assertTrue(LayoutMigration.fixes(old, emptyMap<String, Int>()).isEmpty())
        assertTrue(LayoutMigration.fixes(old, mapOf("nav_zoom_out_x" to 1139)).isEmpty())
        assertEquals(
            mapOf("nav_zoom_out_x" to 5, "nav_zoom_out_y" to 6),
            LayoutMigration.fixes(old, mapOf("nav_zoom_out_x" to 5, "nav_zoom_out_y" to 6))
        )
    }

    @Test fun swapIsListedInSettingsButOptIn() {
        assertTrue(Control.entries.all { it.available })
        assertEquals("Screen swap button", Control.SWAP.label)
        assertFalse(Control.SWAP.setting.default)
        assertEquals("nav_swap", Control.SWAP.positionKey)
    }
}

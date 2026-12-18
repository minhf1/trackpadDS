package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.*
import org.junit.Test

class MirrorCropTest {
    private val viewport = MirrorCastRect(35f, 50f, 800f, 600f)
    private val crop = MirrorCrop(.25f, .125f, .75f, .875f)

    @Test fun lockedCropMapsCornersAndMidpointWithDisplayOffset() {
        val points = listOf(35f to 50f, 435f to 350f, 835f to 650f)
        val expected = listOf(480f to 135f, 960f to 540f, 1440f to 945f)
        points.zip(expected).forEach { (p, want) ->
            val mapped = MirrorTouchMapper.map(p.first, p.second, viewport, 1920, 1080, crop)
            assertEquals(want.first, mapped.x, .001f)
            assertEquals(want.second, mapped.y, .001f)
        }
    }

    @Test fun swipeBeyondViewportClampsToCrop() {
        val p = MirrorTouchMapper.map(-100f, 900f, viewport, 1920, 1080, crop)
        assertEquals(480f, p.x, .001f)
        assertEquals(945f, p.y, .001f)
        assertTrue(p.outsideX && p.outsideY)
    }

    @Test fun fitMatchesThorAspectAndDoesNotStretchSource() {
        val ratio = MirrorCrop.fitRatio(1240, 1080, 1920, 1080)
        val fit = MirrorCrop.FULL.constrained(ratio)
        assertEquals(1240f, fit.width * 1920f, .01f)
        assertEquals(1080f, fit.height * 1080f, .01f)
        assertEquals(1240 to 1080, fit.fittedSize(1240, 1080, 1920, 1080))
        assertEquals(1240 to 698, MirrorCrop.FULL.fittedSize(1240, 1080, 1920, 1080))
    }

    @Test fun freeformSelectionWorksInEveryDirection() {
        for (x in listOf(.25f,.75f)) for (y in listOf(.125f,.875f)) {
            assertEquals(crop, MirrorCrop.fromDrag(x, y, 1-x, 1-y, null))
        }
        assertNull(MirrorCrop.fromDrag(.5f, .5f, .51f, .51f, null))
    }

    @Test fun movePreservesSizeAtEdgesAndFitRespectsBounds() {
        val p = crop.move(1f, -1f)
        assertEquals(MirrorCrop(.5f, 0f, 1f, .75f), p)
        val constrained = MirrorCrop.fromDrag(.9f, .9f, 0f, .8f, .6f)!!
        assertEquals(.6f, constrained.width / constrained.height, .001f)
        assertTrue(constrained.left >= 0 && constrained.top >= 0)
    }

    @Test fun persistenceRejectsInvalidOrUnusableCrops() {
        assertEquals(crop, MirrorCrop.restore(crop.encode()))
        for (bad in listOf(null, "", "NaN,0,1,1", "-1,0,1,1", ".9,0,.91,1", "0,1,1,0", "0,0,2,1")) {
            assertEquals(MirrorCrop.FULL, MirrorCrop.restore(bad))
        }
    }

    @Test fun visiblePixelsAndForwardedTouchesUseTheSameTransform() {
        for (selection in listOf(crop, crop.move(-1f,1f), MirrorCrop.FULL)) {
            for (i in 0..10) {
                val u = i / 10f
                val p = MirrorTouchMapper.map(35f+800*u, 50f+600*u, viewport, 1920, 1080, selection)
                val image = selection.imageIn(800, 600)
                assertEquals(800*u, image.left + p.x / 1920 * image.width, 1.1f)
                assertEquals(600*u, image.top + p.y / 1080 * image.height, 1.1f)
            }
        }
    }
}

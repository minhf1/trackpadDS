package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.*
import org.junit.Test

class MirrorLayoutTest {
    private val a = MirrorCrop(0f, 0f, .5f, .5f)
    private val b = MirrorCrop(.5f, .5f, 1f, 1f)
    private val screen = MirrorBoard(1000, 800, 2000, 1600)
    private val tiles = listOf(MirrorTile(a, .25f, .25f, .5f), MirrorTile(b, .75f, .75f, .5f))

    @Test fun eachRegionMapsIndependentlyAndGapsIgnoreTouches() {
        val first = screen.hit(tiles, 250f, 200f)!!
        val second = screen.hit(tiles, 750f, 600f)!!
        assertNull(screen.hit(tiles, 250f, 600f))
        assertEquals(500f, first.map(250f, 200f, 2000, 1600).x, .001f)
        assertEquals(1200f, second.map(750f, 600f, 2000, 1600).y, .001f)
        assertEquals(1000f, first.map(750f, 600f, 2000, 1600).x, .001f)
    }

    @Test fun resizeKeepsOppositeCornerFixedAndMoveStaysInBounds() {
        val smaller = screen.adjust(tiles.first(), -250f, -200f, 1f, 1f)
        assertEquals(.25f, smaller.scale, .001f)
        val box = screen.place(smaller).frame
        assertEquals(0f, box.left, .001f)
        assertEquals(0f, box.top, .001f)
        val moved = screen.adjust(smaller, 2000f, 2000f, 0f, 0f)
        assertEquals(750f, screen.place(moved).frame.left, .001f)
        assertEquals(600f, screen.place(moved).frame.top, .001f)
    }

    @Test fun frontRegionWinsOverlapAndOrderSurvivesRestore() {
        val stacked = listOf(MirrorTile(a), MirrorTile(b))
        assertEquals(b, screen.hit(MirrorTile.restore(MirrorTile.encode(stacked)), 500f, 400f)?.source)
        assertEquals(a, screen.hit(stacked.reversed(), 500f, 400f)?.source)
    }

    @Test fun savesPositionsAndSupportsOriginalCrop() {
        assertEquals(tiles, MirrorTile.restore(MirrorTile.encode(tiles)))
        assertEquals(listOf(MirrorTile(a)), MirrorTile.restore(a.encode()))
        assertEquals(MirrorTile.DEFAULT, MirrorTile.restore("NaN|0"))
        assertEquals(MirrorTile.DEFAULT, MirrorTile.restore("v2;0,0,1,1,NaN,0,0.2"))
    }

    @Test fun moveClampsToBoardAndPreservesSourceAspect() {
        val rect = screen.place(MirrorTile(a, 1f, 0f, .5f)).frame
        assertEquals(500f, rect.left, .01f)
        assertEquals(0f, rect.top, .01f)
        assertEquals(1.25f, rect.width / rect.height, .001f)
    }
}

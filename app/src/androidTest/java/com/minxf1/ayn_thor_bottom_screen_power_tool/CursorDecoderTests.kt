package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Pure in-memory decoder checks. They touch no settings, storage or services. */
class CursorDecoderTests {
    private fun png(w: Int, h: Int, fill: (Bitmap) -> Unit = {}): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        fill(bmp)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun webp(w: Int, h: Int, fill: (Bitmap) -> Unit): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        fill(bmp)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it) }.toByteArray()
    }

    private fun redLeftHalf(b: Bitmap) {
        for (y in 0 until b.height) for (x in 0 until b.width / 2) b.setPixel(x, y, Color.RED)
    }

    private fun svg(body: String, header: String = """viewBox="0 0 200 100""") =
        """<svg xmlns="http://www.w3.org/2000/svg" $header">$body</svg>""".toByteArray()

    private fun rejects(bytes: ByteArray, fragment: String) {
        try {
            CursorDecoder.decode(bytes)
            fail("Expected rejection containing '$fragment'")
        } catch (e: IllegalArgumentException) {
            assertTrue("Message '${e.message}' should contain '$fragment'", e.message.orEmpty().contains(fragment, true))
        }
    }

    @Test fun pngKeepsAlphaAndSize() {
        val bmp = CursorDecoder.decode(png(64, 32, ::redLeftHalf))
        assertEquals(Bitmap.Config.ARGB_8888, bmp.config)
        assertEquals(64, bmp.width)
        assertEquals(32, bmp.height)
        assertEquals(255, Color.alpha(bmp.getPixel(4, 4)))
        assertEquals(0, Color.alpha(bmp.getPixel(60, 4)))
    }

    @Test fun largePngIsDownsampledKeepingAspect() {
        val bmp = CursorDecoder.decode(png(2048, 1024, ::redLeftHalf))
        assertEquals(512, bmp.width)
        assertEquals(256, bmp.height)
    }

    @Test fun webpKeepsAlpha() {
        val bmp = CursorDecoder.decode(webp(48, 24, ::redLeftHalf))
        assertEquals(48, bmp.width)
        assertEquals(255, Color.alpha(bmp.getPixel(2, 2)))
        assertEquals(0, Color.alpha(bmp.getPixel(46, 2)))
    }

    @Test fun svgHonorsViewBoxAspectAndAlpha() {
        val bmp = CursorDecoder.decode(svg("""<rect x="0" y="0" width="100" height="100" fill="#ff0000"/>"""))
        assertEquals(512, bmp.width)
        assertEquals(256, bmp.height)
        assertEquals(Color.RED, bmp.getPixel(20, 128))
        assertEquals(0, Color.alpha(bmp.getPixel(500, 128)))
    }

    @Test fun svgAllowsGroupsPathsAndGradients() {
        val bytes = svg(
            """<defs><linearGradient id="g"><stop offset="0" stop-color="#f00"/><stop offset="1" stop-color="#00f"/></linearGradient></defs>
               <g transform="translate(0,0)"><path d="M0 0 L200 0 L200 100 Z" fill="url(#g)"/></g>""",
        )
        assertTrue(Color.alpha(CursorDecoder.decode(bytes).getPixel(400, 100)) > 0)
    }

    @Test fun svgWithBomAndWidthHeight() {
        val bytes = "\uFEFF<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"40\" height=\"10\"><rect width=\"40\" height=\"10\"/></svg>".toByteArray()
        val bmp = CursorDecoder.decode(bytes)
        assertEquals(512, bmp.width)
        assertEquals(128, bmp.height)
    }

    private fun rawSvg(attrs: String, body: String) =
        """<svg xmlns="http://www.w3.org/2000/svg" $attrs>$body</svg>""".toByteArray()

    @Test fun svgWithDimensionsAndNoViewBoxKeepsShapeAndProportions() {
        // Half the 200x100 canvas is covered: the left 100x100 square must stay square after scaling to 512 wide.
        val bmp = CursorDecoder.decode(
            rawSvg("""width="200" height="100"""", """<rect x="0" y="0" width="100" height="100" fill="#ff0000"/>"""),
        )
        assertEquals(512, bmp.width)
        assertEquals(256, bmp.height)
        assertEquals(Color.RED, bmp.getPixel(4, 4))
        assertEquals(Color.RED, bmp.getPixel(250, 250))
        assertEquals(0, Color.alpha(bmp.getPixel(262, 128)))
        assertEquals(0, Color.alpha(bmp.getPixel(500, 250)))
    }

    @Test fun svgWithLargeAndSmallDimensionsFillsCanvas() {
        for ((w, h) in listOf(2000 to 1000, 20 to 10)) {
            val bmp = CursorDecoder.decode(
                rawSvg("""width="$w" height="$h"""", """<rect width="$w" height="$h" fill="#00ff00"/>"""),
            )
            assertEquals(512, bmp.width)
            assertEquals(256, bmp.height)
            assertEquals(Color.GREEN, bmp.getPixel(3, 3))
            assertEquals(Color.GREEN, bmp.getPixel(508, 252))
        }
    }

    @Test fun svgWithDimensionsAndGradientSpansCanvas() {
        val bmp = CursorDecoder.decode(
            rawSvg(
                """width="100" height="50"""",
                """<defs><linearGradient id="g"><stop offset="0" stop-color="#ff0000"/><stop offset="1" stop-color="#0000ff"/></linearGradient></defs>
                   <rect width="100" height="50" fill="url(#g)"/>""",
            ),
        )
        assertEquals(512, bmp.width)
        assertEquals(256, bmp.height)
        val left = bmp.getPixel(8, 128)
        val right = bmp.getPixel(504, 128)
        assertEquals(255, Color.alpha(left))
        assertEquals(255, Color.alpha(right))
        assertTrue(Color.red(left) > Color.blue(left))
        assertTrue(Color.blue(right) > Color.red(right))
    }

    @Test fun svgViewBoxOnlyFillsCanvasWithGradient() {
        val bmp = CursorDecoder.decode(
            rawSvg(
                """viewBox="0 0 10 10"""",
                """<defs><radialGradient id="g"><stop offset="0" stop-color="#fff"/><stop offset="1" stop-color="#000"/></radialGradient></defs>
                   <rect width="10" height="10" fill="url(#g)"/>""",
            ),
        )
        assertEquals(512, bmp.width)
        assertEquals(512, bmp.height)
        assertEquals(255, Color.alpha(bmp.getPixel(256, 256)))
        assertEquals(255, Color.alpha(bmp.getPixel(4, 4)))
        assertTrue(Color.red(bmp.getPixel(256, 256)) > Color.red(bmp.getPixel(4, 4)))
    }

    @Test fun svgWithBothDimensionsAndViewBoxUsesViewBoxContent() {
        val bmp = CursorDecoder.decode(
            rawSvg("""width="40" height="20" viewBox="0 0 200 100"""", """<rect width="200" height="100" fill="#0000ff"/>"""),
        )
        assertEquals(512, bmp.width)
        assertEquals(256, bmp.height)
        assertEquals(Color.BLUE, bmp.getPixel(4, 4))
        assertEquals(Color.BLUE, bmp.getPixel(508, 252))
    }

    @Test fun rejectsInvalidSvgGeometry() {
        val rect = """<rect width="10" height="10"/>"""
        rejects(rawSvg("""width="0" height="10"""", rect), "width or height")
        rejects(rawSvg("""width="10" height="-5"""", rect), "width or height")
        rejects(rawSvg("""width="abc" height="10"""", rect), "width or height")
        rejects(rawSvg("""width="1e999" height="10"""", rect), "width or height")
        rejects(rawSvg("""viewBox="0 0 0 10"""", rect), "viewBox")
        rejects(rawSvg("""viewBox="0 0 10"""", rect), "viewBox")
        rejects(rawSvg("""viewBox="0 0 -10 10"""", rect), "viewBox")
        rejects(rawSvg("", rect), "width and height or a viewBox")
        rejects(rawSvg("""width="50%" height="50%"""", rect), "width and height or a viewBox")
    }

    @Test fun rejectsEmptyOversizeAndUnsupported() {
        rejects(ByteArray(0), "empty")
        rejects(ByteArray(CursorDecoder.MAX_BYTES + 1), "larger")
        rejects(byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 1, 0, 1, 0), "unsupported")
        rejects(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10), "unsupported")
        rejects("plain text".toByteArray(), "unsupported")
    }

    @Test fun rejectsCorruptAndBlankRaster() {
        rejects(png(16, 16, ::redLeftHalf).copyOf(40), "corrupt")
        rejects(png(16, 16), "blank")
        rejects(webp(16, 16) {}, "blank")
    }

    @Test fun rejectsOversizeDimensions() {
        rejects(png(9000, 1) { it.setPixel(0, 0, Color.RED) }, "too large")
    }

    @Test fun rejectsAnimatedPng() {
        val base = png(8, 8, ::redLeftHalf)
        // Insert a bogus acTL chunk right after IHDR (8 signature + 25 IHDR bytes).
        val actl = byteArrayOf(0, 0, 0, 8, 'a'.code.toByte(), 'c'.code.toByte(), 'T'.code.toByte(), 'L'.code.toByte(), 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0)
        val bytes = base.copyOfRange(0, 33) + actl + base.copyOfRange(33, base.size)
        rejects(bytes, "animated")
    }

    @Test fun rejectsAnimatedWebp() {
        val bytes = ByteArray(32)
        "RIFF".toByteArray().copyInto(bytes, 0)
        "WEBP".toByteArray().copyInto(bytes, 8)
        "VP8X".toByteArray().copyInto(bytes, 12)
        bytes[20] = 0x02
        rejects(bytes, "animated")
    }

    @Test fun rejectsUnsafeSvgContent() {
        val rect = """<rect width="10" height="10"/>"""
        rejects(svg("""<script>alert(1)</script>$rect"""), "script")
        rejects(svg("""<style>@import url(http://x/y.css);</style>$rect"""), "style")
        rejects(svg("""$rect<use href="#a"/>"""), "use")
        rejects(svg("""$rect<image href="x.png"/>"""), "image")
        rejects(svg("""$rect<animate attributeName="x" to="5"/>"""), "animate")
        rejects(svg("""$rect<foreignObject/>"""), "foreignObject")
        rejects(svg("""<rect width="10" height="10" onload="x()"/>"""), "onload")
        rejects(svg("""<rect width="10" height="10" fill="url(http://evil/x#g)"/>"""), "external")
        rejects(svg("""<rect width="10" height="10" style="fill:url(file:///x)"/>"""), "external")
        rejects(svg("""<rect width="10" height="10" filter="url(#f)"/>"""), "filter")
        rejects(svg("""<rect width="10" height="10" xml:base="x/"/>"""), "base")
    }

    @Test fun rejectsDoctypeAndEntities() {
        val doc = "<!DOCTYPE svg [<!ENTITY a \"b\">]><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\"><rect width=\"1\" height=\"1\"/></svg>"
        rejects(doc.toByteArray(), "doctype")
    }

    @Test fun rejectsBadSvgStructure() {
        rejects("<html><svg/></html>".toByteArray(), "svg")
        rejects("""<svg viewBox="0 0 1 1"><rect width="1" height="1"/></svg>""".toByteArray(), "svg")
        rejects("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\"><rect".toByteArray(), "invalid")
        rejects(svg(""), "blank")
        rejects(svg("""<rect width="10" height="10" fill="none" opacity="0"/>"""), "blank")
    }

    @Test fun rejectsComplexSvg() {
        val many = "<rect width=\"1\" height=\"1\"/>".repeat(2100)
        rejects(svg(many), "too many")
        val deep = "<g>".repeat(40) + "<rect width=\"1\" height=\"1\"/>" + "</g>".repeat(40)
        rejects(svg(deep), "nested")
        rejects(svg("""<path d="${"M0 0L1 1".repeat(20000)}"/>"""), "complex")
        rejects(ByteArray(600_000) { if (it == 0) '<'.code.toByte() else 'a'.code.toByte() }, "larger")
    }
}

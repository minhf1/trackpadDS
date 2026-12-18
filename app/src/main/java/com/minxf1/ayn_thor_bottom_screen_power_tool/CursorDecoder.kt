package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Xml
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.caverock.androidsvg.SVG
import java.io.StringReader
import kotlin.math.max
import kotlin.math.roundToInt
import org.xmlpull.v1.XmlPullParser

/**
 * Decodes untrusted cursor images (transparent PNG, static WebP, static SVG) into a bounded ARGB_8888 bitmap.
 * Formats are detected from the contents. Every failure is an IllegalArgumentException with a readable message.
 */
internal object CursorDecoder {
    const val MAX_BYTES = 2097152
    const val MAX_SIDE = 512

    private const val MAX_RASTER_DIMENSION = 8192
    private const val MAX_RASTER_PIXELS = 16_000_000L
    private const val MAX_SVG_BYTES = 524288
    private const val MAX_SVG_ELEMENTS = 2000
    private const val MAX_SVG_DEPTH = 32
    private const val MAX_PATH_CHARS = 100_000
    private const val MAX_ATTRIBUTE_CHARS = 4096
    private const val MAX_DASH_CHARS = 128

    private const val SVG_NS = "http://www.w3.org/2000/svg"

    private val allowedElements = setOf(
        "svg", "g", "defs", "path", "rect", "circle", "ellipse", "line", "polyline", "polygon",
        "linearGradient", "radialGradient", "stop", "title", "desc",
    )
    private val pathAttributes = setOf("d", "points")
    private val forbiddenAttributes = setOf(
        "href", "src", "filter", "mask", "clip-path", "marker", "marker-start", "marker-mid", "marker-end",
        "begin", "end", "from", "to", "values", "attributename", "xml:base", "base",
    )
    private val forbiddenValueFragments = listOf("://", "javascript:", "data:", "@import", "expression(", "<script")

    fun decode(bytes: ByteArray): Bitmap {
        require(bytes.isNotEmpty()) { "Image is empty" }
        require(bytes.size <= MAX_BYTES) { "Image is larger than ${MAX_BYTES / 1024 / 1024} MB" }
        return when {
            isPng(bytes) -> {
                rejectAnimatedPng(bytes)
                decodeRaster(bytes, "PNG")
            }
            isWebp(bytes) -> {
                rejectAnimatedWebp(bytes)
                decodeRaster(bytes, "WebP")
            }
            looksLikeText(bytes) -> decodeSvg(bytes)
            else -> throw IllegalArgumentException("Unsupported image format. Use PNG, WebP or SVG")
        }
    }

    // region sniffing

    private fun isPng(b: ByteArray): Boolean {
        val sig = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        return b.size >= sig.size && sig.indices.all { (b[it].toInt() and 0xFF) == sig[it] }
    }

    private fun isWebp(b: ByteArray): Boolean =
        b.size >= 16 && ascii(b, 0, 4) == "RIFF" && ascii(b, 8, 4) == "WEBP"

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        String(b, off, len, Charsets.ISO_8859_1)

    private fun looksLikeText(b: ByteArray): Boolean {
        var i = if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) 3 else 0
        while (i < b.size && i < 1024 && (b[i].toInt() == 0x20 || b[i].toInt() in 0x09..0x0D)) i++
        return i < b.size && b[i] == '<'.code.toByte()
    }

    private fun rejectAnimatedPng(b: ByteArray) {
        var pos = 8
        while (pos + 8 <= b.size) {
            val len = ((b[pos].toInt() and 0xFF) shl 24) or ((b[pos + 1].toInt() and 0xFF) shl 16) or
                ((b[pos + 2].toInt() and 0xFF) shl 8) or (b[pos + 3].toInt() and 0xFF)
            when (ascii(b, pos + 4, 4)) {
                "acTL" -> throw IllegalArgumentException("Animated PNG is not supported")
                "IDAT" -> return
            }
            if (len < 0 || len > b.size) return
            pos += 12 + len
        }
    }

    private fun rejectAnimatedWebp(b: ByteArray) {
        if (b.size >= 21 && ascii(b, 12, 4) == "VP8X" && (b[20].toInt() and 0x02) != 0) {
            throw IllegalArgumentException("Animated WebP is not supported")
        }
    }

    // endregion

    // region raster

    private fun decodeRaster(bytes: ByteArray, label: String): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        require(w > 0 && h > 0) { "Corrupt or unreadable $label image" }
        require(w <= MAX_RASTER_DIMENSION && h <= MAX_RASTER_DIMENSION) {
            "$label image is too large (limit $MAX_RASTER_DIMENSION px per side)"
        }
        require(w.toLong() * h <= MAX_RASTER_PIXELS) { "$label image has too many pixels" }

        var sample = 1
        while (max(w, h) / (sample * 2) >= MAX_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }
        val decoded = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (e: OutOfMemoryError) {
            throw IllegalArgumentException("$label image is too large to decode")
        } ?: throw IllegalArgumentException("Corrupt or unreadable $label image")
        return finish(decoded, label)
    }

    /** Fits to MAX_SIDE without upscaling, forces ARGB_8888, and rejects fully transparent output. */
    private fun finish(src: Bitmap, label: String): Bitmap {
        var bmp = src
        val longest = max(bmp.width, bmp.height)
        if (longest > MAX_SIDE) {
            val scale = MAX_SIDE.toFloat() / longest
            val nw = max(1, (bmp.width * scale).roundToInt())
            val nh = max(1, (bmp.height * scale).roundToInt())
            val scaled = bmp.scale(nw, nh, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        if (bmp.config != Bitmap.Config.ARGB_8888) {
            val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
            bmp.recycle()
            bmp = copy ?: throw IllegalArgumentException("Could not convert $label image")
        }
        if (isBlank(bmp)) {
            bmp.recycle()
            throw IllegalArgumentException("$label image is blank (fully transparent)")
        }
        return bmp
    }

    private fun isBlank(bmp: Bitmap): Boolean {
        val row = IntArray(bmp.width)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
            if (row.any { (it ushr 24) != 0 }) return false
        }
        return true
    }

    // endregion

    // region svg

    private fun decodeSvg(bytes: ByteArray): Bitmap {
        require(bytes.size <= MAX_SVG_BYTES) { "SVG is larger than ${MAX_SVG_BYTES / 1024} KB" }
        var text = String(bytes, Charsets.UTF_8)
        if (text.startsWith("\uFEFF")) text = text.substring(1)
        validateSvg(text)

        val svg = try {
            SVG.getFromString(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid SVG: ${e.message ?: "parse error"}")
        }
        val (w, h) = svgAspect(svg)
        val scale = MAX_SIDE / max(w, h)
        val tw = max(1, (w * scale).roundToInt()).coerceAtMost(MAX_SIDE)
        val th = max(1, (h * scale).roundToInt()).coerceAtMost(MAX_SIDE)

        val bmp = try {
            createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            throw IllegalArgumentException("SVG is too large to render")
        }
        try {
            // The viewBox (when present) is fitted into this size using its preserveAspectRatio.
            svg.documentWidth = tw.toFloat()
            svg.documentHeight = th.toFloat()
            svg.renderToCanvas(Canvas(bmp))
        } catch (e: Exception) {
            bmp.recycle()
            throw IllegalArgumentException("Could not render SVG: ${e.message ?: "render error"}")
        }
        return finish(bmp, "SVG")
    }

    /**
     * Returns the intrinsic size. An SVG with width/height but no viewBox gets a viewBox of that size, so
     * resizing the document later scales its content instead of cropping or shrinking it.
     */
    private fun svgAspect(svg: SVG): Pair<Float, Float> {
        var w: Float
        var h: Float
        try {
            w = svg.documentWidth
            h = svg.documentHeight
            val vb = svg.documentViewBox
            if (w.isFinite() && h.isFinite() && w > 0f && h > 0f) {
                if (vb == null) svg.setDocumentViewBox(0f, 0f, w, h)
            } else {
                require(vb != null && vb.width() > 0f && vb.height() > 0f) {
                    "SVG needs a width and height or a viewBox"
                }
                w = vb.width()
                h = vb.height()
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid SVG: ${e.message ?: "missing root element"}")
        }
        require(w.isFinite() && h.isFinite() && w > 0f && h > 0f) { "SVG has invalid dimensions" }
        return w to h
    }

    private val lengthPattern = Regex("""^\s*([+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)\s*([a-zA-Z%]*)\s*$""")
    private val numberPattern = Regex("""[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?""")

    /** Root width/height must be positive lengths and a viewBox must be four numbers with positive size. */
    private fun checkRootGeometry(parser: XmlPullParser) {
        for (i in 0 until parser.attributeCount) {
            val value = parser.getAttributeValue(i)
            when (parser.getAttributeName(i)) {
                "width", "height" -> {
                    val m = lengthPattern.matchEntire(value)
                    val n = m?.groupValues?.get(1)?.toDoubleOrNull()
                    require(n != null && n.isFinite() && n > 0.0) { "SVG has invalid width or height" }
                }
                "viewBox" -> {
                    val nums = numberPattern.findAll(value).mapNotNull { it.value.toDoubleOrNull() }.toList()
                    require(nums.size == 4 && nums.all { it.isFinite() } && nums[2] > 0.0 && nums[3] > 0.0) {
                        "SVG has an invalid viewBox"
                    }
                }
            }
        }
    }

    private fun validateSvg(text: String) {
        val lower = text.lowercase()
        require("<!doctype" !in lower) { "SVG DOCTYPE declarations are not allowed" }
        require("<!entity" !in lower) { "SVG entities are not allowed" }
        require("<?xml-stylesheet" !in lower) { "SVG stylesheets are not allowed" }

        val parser = Xml.newPullParser()
        var elements = 0
        var depth = 0
        var pathChars = 0
        var sawRoot = false
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(text))
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.DOCDECL -> throw IllegalArgumentException("SVG DOCTYPE declarations are not allowed")
                    XmlPullParser.START_TAG -> {
                        val name = parser.name
                        if (!sawRoot) {
                            require(name == "svg" && parser.namespace == SVG_NS) {
                                "Not an SVG document (root must be svg in the SVG namespace)"
                            }
                            sawRoot = true
                            checkRootGeometry(parser)
                        }
                        require(parser.namespace == SVG_NS) { "SVG element '$name' is in a foreign namespace" }
                        require(name in allowedElements) { "SVG element '$name' is not allowed" }
                        require(++elements <= MAX_SVG_ELEMENTS) { "SVG has too many elements (limit $MAX_SVG_ELEMENTS)" }
                        require(++depth <= MAX_SVG_DEPTH) { "SVG is nested too deeply (limit $MAX_SVG_DEPTH)" }
                        for (i in 0 until parser.attributeCount) {
                            pathChars += checkAttribute(parser.getAttributeName(i), parser.getAttributeValue(i))
                            require(pathChars <= MAX_PATH_CHARS) { "SVG path data is too complex" }
                        }
                    }
                    XmlPullParser.END_TAG -> depth--
                }
                event = parser.nextToken()
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid SVG: ${e.message ?: "XML error"}")
        }
        require(sawRoot) { "Not an SVG document" }
        require(elements > 1) { "SVG is blank (no shapes)" }
    }

    /** Returns the number of path-data characters consumed by this attribute. */
    private fun checkAttribute(rawName: String, value: String): Int {
        val name = rawName.lowercase()
        require(name !in forbiddenAttributes && !name.startsWith("on")) { "SVG attribute '$rawName' is not allowed" }
        val lower = value.lowercase()
        require(forbiddenValueFragments.none { it in lower }) { "SVG external or scripted content is not allowed" }
        var idx = lower.indexOf("url(")
        while (idx >= 0) {
            val rest = lower.substring(idx + 4).trimStart().trimStart('\'', '"').trimStart()
            require(rest.startsWith("#")) { "SVG external references are not allowed" }
            idx = lower.indexOf("url(", idx + 4)
        }
        if (name in pathAttributes) return value.length
        require(value.length <= MAX_ATTRIBUTE_CHARS) { "SVG attribute '$rawName' is too long" }
        if (name == "stroke-dasharray") require(value.length <= MAX_DASH_CHARS) { "SVG dash pattern is too complex" }
        return 0
    }

    // endregion
}

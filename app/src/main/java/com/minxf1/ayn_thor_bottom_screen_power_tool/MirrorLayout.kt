package com.minxf1.ayn_thor_bottom_screen_power_tool

/** Center and size are fractions of the lower screen and the largest aspect-fit size respectively. */
internal data class MirrorTile(
    val source: MirrorCrop,
    val cx: Float = .5f,
    val cy: Float = .5f,
    val scale: Float = 1f
) {
    companion object {
        val DEFAULT = listOf(MirrorTile(MirrorCrop.FULL))
        const val MIN_SCALE = .12f

        fun encode(tiles: List<MirrorTile>): String =
            tiles.joinToString(";", prefix = "v2;") { "${it.source.encode()},${it.cx},${it.cy},${it.scale}" }

        fun restore(value: String?): List<MirrorTile> {
            if (value == null || !value.startsWith("v2;")) return listOf(MirrorTile(MirrorCrop.restore(value)))
            return value.removePrefix("v2;").split(';').map { entry ->
                val parts = entry.split(',')
                if (parts.size != 7) return DEFAULT
                val source = MirrorCrop.parse(parts.take(4).joinToString(",")) ?: return DEFAULT
                fun read(i: Int, min: Float = 0f) = parts[i].toFloatOrNull()?.takeIf { it in min..1f }
                MirrorTile(source, read(4) ?: return DEFAULT, read(5) ?: return DEFAULT,
                    read(6, MIN_SCALE) ?: return DEFAULT)
            }
        }
    }
}

internal data class PlacedTile(val source: MirrorCrop, val frame: MirrorCastRect) {
    fun contains(x: Float, y: Float) = x >= frame.left && x < frame.left + frame.width &&
        y >= frame.top && y < frame.top + frame.height

    fun map(x: Float, y: Float, sourceW: Int, sourceH: Int) =
        MirrorTouchMapper.map(x, y, frame, sourceW, sourceH, source)
}

/** One coordinate system shared by the layout editor, compositor and touch dispatcher. */
internal data class MirrorBoard(val w: Int, val h: Int, val sourceW: Int, val sourceH: Int) {
    fun place(tile: MirrorTile): PlacedTile {
        val (fitW, fitH) = tile.source.fittedSize(w, h, sourceW, sourceH)
        val width = fitW * tile.scale
        val height = fitH * tile.scale
        return PlacedTile(tile.source, MirrorCastRect(
            (tile.cx * w - width / 2).coerceIn(0f, w - width),
            (tile.cy * h - height / 2).coerceIn(0f, h - height),
            width, height
        ))
    }

    fun adjust(tile: MirrorTile, dx: Float, dy: Float, cornerX: Float, cornerY: Float): MirrorTile {
        val box = place(tile).frame
        val x = box.left + box.width / 2
        val y = box.top + box.height / 2
        if (cornerX == 0f) {
            return tile.copy(
                cx = (x + dx).coerceIn(box.width / 2, w - box.width / 2) / w,
                cy = (y + dy).coerceIn(box.height / 2, h - box.height / 2) / h
            )
        }
        val anchorX = x - cornerX * box.width / 2
        val anchorY = y - cornerY * box.height / 2
        val roomX = if (cornerX > 0) w - anchorX else anchorX
        val roomY = if (cornerY > 0) h - anchorY else anchorY
        val ratio = 1f + (dx * cornerX * box.width + dy * cornerY * box.height) /
            (box.width * box.width + box.height * box.height)
        val scale = (tile.scale * minOf(ratio, roomX / box.width, roomY / box.height))
            .coerceIn(MirrorTile.MIN_SCALE, 1f)
        return tile.copy(
            cx = ((anchorX + cornerX * box.width * scale / tile.scale / 2) / w).coerceIn(0f, 1f),
            cy = ((anchorY + cornerY * box.height * scale / tile.scale / 2) / h).coerceIn(0f, 1f),
            scale = scale
        )
    }

    fun hit(tiles: List<MirrorTile>, x: Float, y: Float): PlacedTile? =
        tiles.asReversed().firstNotNullOfOrNull { place(it).takeIf { p -> p.contains(x, y) } }
}

package com.github.noamm9.streamer

/**
 * MC colour-code parsing shared by the capture side and the overlay renderer. `§x` hex and style codes are dropped;
 * the last colour code of a line decides its colour (the same rule Minecraft uses).
 */
object OverlayText {
    private val colors = mapOf(
        '0' to 0xFF000000.toInt(), '1' to 0xFF0000AA.toInt(), '2' to 0xFF00AA00.toInt(), '3' to 0xFF00AAAA.toInt(),
        '4' to 0xFFAA0000.toInt(), '5' to 0xFFAA00AA.toInt(), '6' to 0xFFFFAA00.toInt(), '7' to 0xFFAAAAAA.toInt(),
        '8' to 0xFF555555.toInt(), '9' to 0xFF5555FF.toInt(), 'a' to 0xFF55FF55.toInt(), 'b' to 0xFF55FFFF.toInt(),
        'c' to 0xFFFF5555.toInt(), 'd' to 0xFFFF55FF.toInt(), 'e' to 0xFFFFFF55.toInt(), 'f' to 0xFFFFFFFF.toInt()
    )

    fun segments(line: String, default: Int = 0xFFFFFFFF.toInt()): List<Pair<String, Int>> {
        // A caller passing a bare RGB int must not produce transparent glyphs.
        val base = if ((default ushr 24) == 0) default or 0xFF000000.toInt() else default
        var color = base
        val out = ArrayList<Pair<String, Int>>(4)
        val current = StringBuilder(line.length)
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\u00a7' && i + 1 < line.length) {
                if (current.isNotEmpty()) { out.add(current.toString() to color); current.setLength(0) }
                val code = line[i + 1].lowercaseChar()
                if (code == 'x') { i += 2; continue }
                if (code == 'r') { color = base; i += 2; continue }
                colors[code]?.let { color = it }
                i += 2
                continue
            }
            current.append(c)
            i++
        }
        if (current.isNotEmpty()) out.add(current.toString() to color)
        return out
    }

    fun parse(line: String, default: Int = 0xFFFFFFFF.toInt()): Pair<String, Int> {
        // A caller passing a bare RGB int must not produce transparent glyphs.
        var color = if ((default ushr 24) == 0) default or 0xFF000000.toInt() else default
        val out = StringBuilder(line.length)
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\u00a7' && i + 1 < line.length) {
                val code = line[i + 1].lowercaseChar()
                if (code == 'x') {
                    i += 2
                    continue
                }
                colors[code]?.let { color = it }
                i += 2
                continue
            }
            out.append(c)
            i++
        }
        return out.toString() to color
    }
}

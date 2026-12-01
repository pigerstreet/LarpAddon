package com.github.noamm9.streamer

import org.joml.Matrix4f
import org.joml.Vector4f
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D

/**
 * Draws an [OverlaySnapshot] with Java2D. Runs on the overlay thread and only reads immutable snapshot data.
 *
 * World geometry is projected with the frame's level projection (camera projection * view bob) times the camera view
 * rotation — the same matrices Minecraft renders the submitted custom geometry with. Primitives are clipped against
 * the near plane so a box you stand in, or a tracer whose target is behind you, does not disappear whole.
 */
object OverlayRenderer {
    private val baseFont = Font("SansSerif", Font.PLAIN, 12)
    private val baseFontBold = Font("SansSerif", Font.BOLD, 12)
    private val vertex = Vector4f()

    private const val NEAR_W = 0.01f
    private const val MAX_PX = 20000f

    fun paint(g: Graphics2D, width: Int, height: Int, snapshot: OverlaySnapshot?) {
        g.composite = AlphaComposite.Clear
        g.color = Color(0, 0, 0, 0)
        g.fillRect(0, 0, width, height)
        g.composite = AlphaComposite.SrcOver

        val snap = snapshot ?: return
        if (snap.frameW <= 0 || snap.frameH <= 0) return

        val scale = width.toFloat() / snap.frameW
        drawWorld(g, snap, scale)
        drawOps(g, snap, scale)
    }

    private fun drawWorld(g: Graphics2D, snap: OverlaySnapshot, scale: Float) {
        val mvp = Matrix4f(snap.projection).mul(snap.viewRotation)

        val filled = snap.filled
        var i = 0
        while (i + 27 < filled.size) {
            val quad = arrayOf(
                clip(mvp, filled[i], filled[i + 1], filled[i + 2]),
                clip(mvp, filled[i + 7], filled[i + 8], filled[i + 9]),
                clip(mvp, filled[i + 14], filled[i + 15], filled[i + 16]),
                clip(mvp, filled[i + 21], filled[i + 22], filled[i + 23])
            )
            val alpha = filled[i + 6]
            if (alpha > 0.01f) {
                val clipped = clipPolygon(quad)
                if (clipped.size >= 3) {
                    val path = Path2D.Float()
                    var first = true
                    for (c in clipped) {
                        c.projectToScreen(snap, scale)
                        if (first) {
                            path.moveTo(c.sx, c.sy)
                            first = false
                        } else {
                            path.lineTo(c.sx, c.sy)
                        }
                    }
                    path.closePath()
                    g.color = color(filled[i + 3], filled[i + 4], filled[i + 5], alpha)
                    g.fill(path)
                }
            }
            i += 28
        }

        val lines = snap.lines
        var j = 0
        while (j + 15 < lines.size) {
            val a = clip(mvp, lines[j], lines[j + 1], lines[j + 2])
            val b = clip(mvp, lines[j + 8], lines[j + 9], lines[j + 10])
            val alpha = lines[j + 6]
            val segment = if (alpha > 0.01f) clipSegment(a, b) else null
            if (segment != null) {
                val (sa, sb) = segment
                sa.projectToScreen(snap, scale)
                sb.projectToScreen(snap, scale)
                val stroke = (lines[j + 7] * scale).coerceIn(1f, 6f)
                g.stroke = BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = color(lines[j + 3], lines[j + 4], lines[j + 5], alpha)
                g.drawLine(sa.sx.toInt(), sa.sy.toInt(), sb.sx.toInt(), sb.sy.toInt())
            }
            j += 16
        }

        if (snap.texts.isEmpty()) return
        val up = snap.camUp
        for (text in snap.texts) {
            val lineHeightWorld = 9f * text.scale * 0.025f
            val relX = text.x - snap.cameraPos.x
            val relY = text.y - snap.cameraPos.y
            val relZ = text.z - snap.cameraPos.z
            val origin = projectPoint(mvp, relX, relY, relZ, snap, scale) ?: continue
            val top = projectPoint(
                mvp,
                relX + up.x * lineHeightWorld,
                relY + up.y * lineHeightWorld,
                relZ + up.z * lineHeightWorld,
                snap,
                scale
            ) ?: continue
            val sizePx = (kotlin.math.hypot((top[0] - origin[0]).toDouble(), (top[1] - origin[1]).toDouble()))
                .toFloat()
                .coerceIn(6f, 80f)

            g.font = baseFont.deriveFont(sizePx)
            val metrics = g.fontMetrics
            text.lines.forEachIndexed { index, raw ->
                val y = origin[1] + index * sizePx * 1.05f
                drawSegments(g, raw, origin[0], y + metrics.ascent, metrics.ascent.toFloat(), text.argb, centered = true)
            }
        }
    }

    private fun drawOps(g: Graphics2D, snap: OverlaySnapshot, scale: Float) {
        if (snap.ops.isEmpty()) return
        for (op in snap.ops) {
            when (op) {
                is RectOp -> {
                    g.color = Color(op.argb, true)
                    g.fillRect(
                        (op.x * scale).toInt(),
                        (op.y * scale).toInt(),
                        (op.w * scale).coerceAtLeast(1f).toInt(),
                        (op.h * scale).coerceAtLeast(1f).toInt()
                    )
                }

                is LineOp -> {
                    g.stroke = BasicStroke((op.width * scale).coerceAtLeast(1f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g.color = Color(op.argb, true)
                    g.drawLine((op.x1 * scale).toInt(), (op.y1 * scale).toInt(), (op.x2 * scale).toInt(), (op.y2 * scale).toInt())
                }

                is TextOp -> {
                    val size = (op.sizePx * scale).coerceIn(4f, 120f)
                    g.font = baseFontBold.deriveFont(size)
                    val metrics = g.fontMetrics
                    val x = op.x * scale
                    val baseline = op.y * scale + metrics.ascent
                    drawSegments(g, op.text, x, baseline, metrics.ascent.toFloat(), op.argb, op.centered)
                }

                is CircleOp -> {
                    g.color = Color(op.argb, true)
                    g.fill(
                        Ellipse2D.Float(
                            (op.cx - op.rx) * scale,
                            (op.cy - op.ry) * scale,
                            op.rx * 2f * scale,
                            op.ry * 2f * scale
                        )
                    )
                }
            }
        }
    }

    /** Draws a line's coloured `§` segments in order; [cx] is the left edge, or the centre when [centered]. */
    private fun drawSegments(g: Graphics2D, line: String, cx: Float, baseline: Float, ascent: Float, defaultArgb: Int, centered: Boolean) {
        val segments = OverlayText.segments(line, defaultArgb)
        if (segments.isEmpty()) return
        val metrics = g.fontMetrics
        var total = 0
        for ((text, _) in segments) total += metrics.stringWidth(text)
        var x = if (centered) cx - total / 2f else cx
        for ((text, argb) in segments) {
            if (text.isBlank()) continue
            g.color = Color(0x99000000.toInt(), true)
            g.drawString(text, x + 1f, baseline + 1f)
            g.color = Color(argb, true)
            g.drawString(text, x, baseline)
            x += metrics.stringWidth(text)
        }
    }

    private class ClipPoint(val x: Float, val y: Float, val z: Float, val w: Float) {
        var sx = 0f
        var sy = 0f

        fun projectToScreen(snap: OverlaySnapshot, scale: Float) {
            val ndcX = x / w
            val ndcY = y / w
            sx = ((ndcX * 0.5f + 0.5f) * snap.frameW * scale).coerceIn(-MAX_PX, MAX_PX)
            sy = ((0.5f - ndcY * 0.5f) * snap.frameH * scale).coerceIn(-MAX_PX, MAX_PX)
        }
    }

    private fun clip(mvp: Matrix4f, x: Float, y: Float, z: Float): ClipPoint {
        vertex.set(x, y, z, 1f)
        mvp.transform(vertex)
        return ClipPoint(vertex.x, vertex.y, vertex.z, vertex.w)
    }

    /** Sutherland-Hodgman against w >= NEAR_W, so a quad the camera is inside still renders its visible part. */
    private fun clipPolygon(points: Array<ClipPoint>): List<ClipPoint> {
        val output = ArrayList<ClipPoint>(points.size + 2)
        for (index in points.indices) {
            val current = points[index]
            val next = points[(index + 1) % points.size]
            val currentIn = current.w >= NEAR_W
            val nextIn = next.w >= NEAR_W
            if (currentIn) output.add(current)
            if (currentIn != nextIn) {
                val t = (NEAR_W - current.w) / (next.w - current.w)
                if (t.isFinite()) {
                    output.add(
                        ClipPoint(
                            current.x + (next.x - current.x) * t,
                            current.y + (next.y - current.y) * t,
                            current.z + (next.z - current.z) * t,
                            NEAR_W
                        )
                    )
                }
            }
        }
        return output
    }

    /** Clips a line against w >= NEAR_W in place; false when the whole segment is behind the camera. */
    private fun clipSegment(a: ClipPoint, b: ClipPoint): Pair<ClipPoint, ClipPoint>? {
        val inA = a.w >= NEAR_W
        val inB = b.w >= NEAR_W
        if (!inA && !inB) return null
        if (inA && inB) return a to b
        val t = (NEAR_W - a.w) / (b.w - a.w)
        if (!t.isFinite()) return null
        val mid = ClipPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t, NEAR_W)
        return if (inA) a to mid else mid to b
    }

    private fun project(mvp: Matrix4f, data: FloatArray, offset: Int, snap: OverlaySnapshot, scale: Float): FloatArray? {
        return projectPoint(mvp, data[offset], data[offset + 1], data[offset + 2], snap, scale)
    }

    private fun projectPoint(mvp: Matrix4f, x: Float, y: Float, z: Float, snap: OverlaySnapshot, scale: Float): FloatArray? {
        vertex.set(x, y, z, 1f)
        mvp.transform(vertex)
        if (vertex.w <= 0.0001f) return null
        val ndcX = vertex.x / vertex.w
        val ndcY = vertex.y / vertex.w
        if (ndcX.isNaN() || ndcY.isNaN() || kotlin.math.abs(ndcX) > 8f || kotlin.math.abs(ndcY) > 8f) return null
        return floatArrayOf(
            (ndcX * 0.5f + 0.5f) * snap.frameW * scale,
            (0.5f - ndcY * 0.5f) * snap.frameH * scale
        )
    }

    private fun color(r: Float, g: Float, b: Float, a: Float): Color = Color(
        (r.coerceIn(0f, 1f) * 255f).toInt(),
        (g.coerceIn(0f, 1f) * 255f).toInt(),
        (b.coerceIn(0f, 1f) * 255f).toInt(),
        (a.coerceIn(0f, 1f) * 255f).toInt()
    )
}

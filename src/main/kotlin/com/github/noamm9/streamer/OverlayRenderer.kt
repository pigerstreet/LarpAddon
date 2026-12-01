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
 * World geometry is projected with the frame's projection * view rotation (the same matrices Minecraft uses for the
 * submitted custom geometry). 2D ops arrive already in framebuffer pixels.
 */
object OverlayRenderer {
    private val baseFont = Font("SansSerif", Font.PLAIN, 12)
    private val baseFontBold = Font("SansSerif", Font.BOLD, 12)
    private val vertex = Vector4f()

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
            val x0 = project(mvp, filled, i, snap, scale)
            val x1 = project(mvp, filled, i + 7, snap, scale)
            val x2 = project(mvp, filled, i + 14, snap, scale)
            val x3 = project(mvp, filled, i + 21, snap, scale)
            if (x0 != null && x1 != null && x2 != null && x3 != null) {
                val alpha = filled[i + 6]
                if (alpha > 0.01f) {
                    g.color = color(filled[i + 3], filled[i + 4], filled[i + 5], alpha)
                    val path = Path2D.Float()
                    path.moveTo(x0[0], x0[1])
                    path.lineTo(x1[0], x1[1])
                    path.lineTo(x2[0], x2[1])
                    path.lineTo(x3[0], x3[1])
                    path.closePath()
                    g.fill(path)
                }
            }
            i += 28
        }

        val lines = snap.lines
        var j = 0
        while (j + 15 < lines.size) {
            val a = project(mvp, lines, j, snap, scale)
            val b = project(mvp, lines, j + 8, snap, scale)
            if (a != null && b != null) {
                val alpha = lines[j + 6]
                if (alpha > 0.01f) {
                    val stroke = (lines[j + 7] * scale).coerceIn(1f, 6f)
                    g.stroke = BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g.color = color(lines[j + 3], lines[j + 4], lines[j + 5], alpha)
                    g.drawLine(a[0].toInt(), a[1].toInt(), b[0].toInt(), b[1].toInt())
                }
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
                val (line, argb) = OverlayText.parse(raw, text.argb)
                if (line.isBlank()) return@forEachIndexed
                val y = origin[1] + index * sizePx * 1.05f
                drawCentered(g, line, origin[0], y, metrics.ascent.toFloat(), argb, scale)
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
                    val y = op.y * scale + metrics.ascent
                    val (text, argb) = OverlayText.parse(op.text, op.argb)
                    if (op.centered) drawCentered(g, text, x, y - metrics.ascent, metrics.ascent.toFloat(), argb, 1f)
                    else drawShadowed(g, text, x, y, argb)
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

    private fun drawCentered(g: Graphics2D, text: String, cx: Float, top: Float, ascent: Float, argb: Int, scale: Float) {
        val metrics = g.fontMetrics
        val half = metrics.stringWidth(text) / 2f
        drawShadowed(g, text, cx - half, top + ascent, argb)
    }

    private fun drawShadowed(g: Graphics2D, text: String, x: Float, baseline: Float, argb: Int) {
        g.color = Color(0x99000000.toInt(), true)
        g.drawString(text, x + 1f, baseline + 1f)
        g.color = Color(argb, true)
        g.drawString(text, x, baseline)
    }

    private fun color(r: Float, g: Float, b: Float, a: Float): Color = Color(
        (r.coerceIn(0f, 1f) * 255f).toInt(),
        (g.coerceIn(0f, 1f) * 255f).toInt(),
        (b.coerceIn(0f, 1f) * 255f).toInt(),
        (a.coerceIn(0f, 1f) * 255f).toInt()
    )
}

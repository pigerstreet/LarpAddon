package com.github.noamm9.streamer

import org.joml.Matrix4f
import org.joml.Vector3f

/**
 * One immutable frame of stream-mode overlay data, produced on the render thread and consumed by the overlay thread.
 *
 * [projection] and [viewRotation] are copies of the frame's camera matrices; [filled] and [lines] hold vertices in
 * camera-relative world space (the same space [com.github.noamm9.utils.render.world.RenderBatcher] submits), and
 * [ops] is already in framebuffer pixels.
 */
class OverlaySnapshot(
    @JvmField val frameW: Int,
    @JvmField val frameH: Int,
    @JvmField val projection: Matrix4f,
    @JvmField val viewRotation: Matrix4f,
    @JvmField val cameraPos: Vector3f,
    @JvmField val camUp: Vector3f,
    @JvmField val filled: FloatArray,
    @JvmField val filledVertices: Int,
    @JvmField val lines: FloatArray,
    @JvmField val lineVertices: Int,
    @JvmField val texts: List<WorldText>,
    @JvmField val ops: List<OverlayOp>
)

/** A world-space text block: [x], [y], [z] are absolute world coordinates; [scale] is the renderString scale. */
class WorldText(
    @JvmField val x: Float,
    @JvmField val y: Float,
    @JvmField val z: Float,
    @JvmField val lines: List<String>,
    @JvmField val argb: Int,
    @JvmField val scale: Float
)

sealed interface OverlayOp

class RectOp(
    @JvmField val x: Float,
    @JvmField val y: Float,
    @JvmField val w: Float,
    @JvmField val h: Float,
    @JvmField val argb: Int
): OverlayOp

class LineOp(
    @JvmField val x1: Float,
    @JvmField val y1: Float,
    @JvmField val x2: Float,
    @JvmField val y2: Float,
    @JvmField val argb: Int,
    @JvmField val width: Float
): OverlayOp

class TextOp(
    @JvmField val x: Float,
    @JvmField val y: Float,
    @JvmField val text: String,
    @JvmField val argb: Int,
    @JvmField val sizePx: Float,
    @JvmField val centered: Boolean,
    @JvmField val shadow: Boolean = true
): OverlayOp

class CircleOp(
    @JvmField val cx: Float,
    @JvmField val cy: Float,
    @JvmField val rx: Float,
    @JvmField val ry: Float,
    @JvmField val argb: Int
): OverlayOp

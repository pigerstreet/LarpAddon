package com.github.noamm9.streamer

import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.features.FeatureManager
import com.github.noamm9.utils.render.world.NoammRenderTypes
import com.github.noamm9.utils.render.world.RenderContext
import com.github.noamm9.utils.render.world.batches.FilledBatch
import com.github.noamm9.utils.render.world.batches.LineBatch
import net.minecraft.client.renderer.rendertype.RenderType
import org.joml.Matrix4f
import org.joml.Vector3f
import kotlin.math.min

/**
 * Captures the visuals of diverted features (the ones that must not reach the game window) into a per-frame snapshot
 * for the overlay. With stream mode off, [divert] is a straight call and nothing is captured.
 *
 * All capture methods run on the render thread. The published [OverlaySnapshot] is immutable and read by the overlay
 * thread, so no mod state is touched off-thread.
 */
object StreamerCapture {
    private class FrameBuffers {
        val filled = HashMap<RenderType, FilledBatch>()
        val lines = HashMap<RenderType, LineBatch>()
        val texts = ArrayList<WorldText>()
    }

    private var frame: FrameBuffers? = null
    private val diverting = ThreadLocal.withInitial { false }

    /// Fail-closed: while a feature is diverting, its draw must never fall back to the game window, even if the
    /// capture frame is missing (a divert from outside the render event, or a frame torn down under it).
    private val spareFilled = HashMap<RenderType, FilledBatch>()
    private val spareLines = HashMap<RenderType, LineBatch>()

    private var mapOps: List<OverlayOp> = emptyList()
    private var mapAge = 0

    fun beginFrame() {
        if (!StreamerMode.active) return
        frame = FrameBuffers()
        spareFilled.values.forEach { it.data.clear() }
        spareLines.values.forEach { it.data.clear() }
        mapAge++
    }

    /** Runs [block] with capture routing on, so its world draws and world text go to the overlay instead. */
    fun divert(block: () -> Unit) {
        if (!StreamerMode.active) {
            block()
            return
        }
        val previous = diverting.get()
        diverting.set(true)
        try {
            block()
        } finally {
            diverting.set(previous)
        }
    }

    fun captureFilled(phase: Boolean): FilledBatch? {
        if (!diverting.get()) return null
        val type = if (phase) NoammRenderTypes.DEBUG_FILLED else NoammRenderTypes.FILLED
        return frame?.filled?.getOrPut(type) { FilledBatch(type) } ?: spareFilled.getOrPut(type) { FilledBatch(type) }
    }

    fun captureCircle(phase: Boolean): FilledBatch? {
        if (!diverting.get()) return null
        val type = if (phase) NoammRenderTypes.DEBUG_CIRCLE_FILLED else NoammRenderTypes.CIRCLE_FILLED
        return frame?.filled?.getOrPut(type) { FilledBatch(type) } ?: spareFilled.getOrPut(type) { FilledBatch(type) }
    }

    fun captureLines(phase: Boolean): LineBatch? {
        if (!diverting.get()) return null
        val type = if (phase) NoammRenderTypes.DEBUG_LINES else NoammRenderTypes.LINES
        return frame?.lines?.getOrPut(type) { LineBatch(type) } ?: spareLines.getOrPut(type) { LineBatch(type) }
    }

    /** Returns true when the text was captured (and must not be submitted to the game window). */
    fun captureText(text: String, x: Float, y: Float, z: Float, argb: Int, scale: Float): Boolean {
        if (!diverting.get()) return false
        val buffers = frame ?: return true
        buffers.texts.add(WorldText(x, y, z, text.split('\n'), argb, scale))
        return true
    }

    fun endFrame(ctx: RenderContext) {
        val buffers = frame ?: return
        frame = null
        if (!StreamerMode.active) return

        var filledCount = 0
        for (batch in buffers.filled.values) filledCount += batch.data.size
        var lineCount = 0
        for (batch in buffers.lines.values) lineCount += batch.data.size

        val filled = FloatArray(filledCount * 7)
        var fi = 0
        for (batch in buffers.filled.values) {
            for (state in batch.data) {
                filled[fi++] = state.x
                filled[fi++] = state.y
                filled[fi++] = state.z
                filled[fi++] = state.r
                filled[fi++] = state.g
                filled[fi++] = state.b
                filled[fi++] = state.a
            }
        }

        val lines = FloatArray(lineCount * 8)
        var li = 0
        for (batch in buffers.lines.values) {
            for (state in batch.data) {
                lines[li++] = state.x
                lines[li++] = state.y
                lines[li++] = state.z
                lines[li++] = state.r
                lines[li++] = state.g
                lines[li++] = state.b
                lines[li++] = state.a
                lines[li++] = state.lineWidth
            }
        }

        val camera = ctx.camera
        val camUp = Vector3f(0f, 1f, 0f).rotate(camera.orientation)

        val hudScale = hudScale()
        if (mapAge >= 4 || mapOps.isEmpty()) {
            mapAge = 0
            mapOps = OverlayMap.build(hudScale)
        }
        val ops = ArrayList<OverlayOp>(mapOps.size + 8)
        ops.addAll(mapOps)
        ops.addAll(buildHudOps(hudScale))

        // Minecraft renders the level with camera projection * view bob; the capture matrix is the real one.
        val levelProjection = StreamerMode.levelProjection
        StreamerMode.publish(
            OverlaySnapshot(
                mc.window.width,
                mc.window.height,
                if (levelProjection != null) Matrix4f(levelProjection) else Matrix4f(camera.projectionMatrix),
                Matrix4f(camera.viewRotationMatrix),
                Vector3f(camera.pos.x.toFloat(), camera.pos.y.toFloat(), camera.pos.z.toFloat()),
                camUp,
                filled,
                filledCount,
                lines,
                lineCount,
                buffers.texts,
                ops
            )
        )
    }

    private fun hudScale(): Float {
        val resolutionScale = min(mc.window.guiScaledWidth / 960f, mc.window.guiScaledHeight / 540f)
        return resolutionScale * mc.window.guiScale
    }

    private fun buildHudOps(hudScale: Float): List<OverlayOp> {
        if (StreamerMode.hudProviderCount() == 0) return emptyList()
        val ops = ArrayList<OverlayOp>()
        for ((name, provider) in StreamerMode.hudProvidersSnapshot()) {
            val lines = runCatching { provider() }.getOrNull() ?: continue
            if (lines.isEmpty()) continue
            val hud = FeatureManager.getHudByName(name) ?: continue

            val scale = hud.scale * hudScale
            val x = hud.x * hudScale
            val y = hud.y * hudScale
            val centered = hud.centered()

            lines.forEachIndexed { index, line ->
                val (clean, argb) = OverlayText.parse(line)
                if (clean.isEmpty()) return@forEachIndexed
                ops.add(TextOp(x, y + index * 9f * scale, clean, argb, 9f * scale, centered))
            }
        }
        return ops
    }

    private val colorCodes = mapOf(
        '0' to 0xFF000000.toInt(), '1' to 0xFF0000AA.toInt(), '2' to 0xFF00AA00.toInt(), '3' to 0xFF00AAAA.toInt(),
        '4' to 0xFFAA0000.toInt(), '5' to 0xFFAA00AA.toInt(), '6' to 0xFFFFAA00.toInt(), '7' to 0xFFAAAAAA.toInt(),
        '8' to 0xFF555555.toInt(), '9' to 0xFF5555FF.toInt(), 'a' to 0xFF55FF55.toInt(), 'b' to 0xFF55FFFF.toInt(),
        'c' to 0xFFFF5555.toInt(), 'd' to 0xFFFF55FF.toInt(), 'e' to 0xFFFFFF55.toInt(), 'f' to 0xFFFFFFFF.toInt()
    )

    private fun parseLine(line: String): Pair<String, Int> {
        var color = 0xFFFFFFFF.toInt()
        val out = StringBuilder(line.length)
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\u00a7' && i + 1 < line.length) {
                val code = line[i + 1].lowercaseChar()
                colorCodes[code]?.let { color = it }
                i += 2
                continue
            }
            out.append(c)
            i++
        }
        return out.toString() to color
    }
}

package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.features.impl.floor7.terminals.impl.MelodyTerminal
import com.github.noamm9.features.impl.floor7.terminals.impl.NumberTerminal
import com.github.noamm9.features.impl.floor7.terminals.impl.Terminal
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.utils.SoundUtils
import com.github.noamm9.utils.render.Render2D.drawLine
import com.github.noamm9.utils.render.Render2D.drawRect
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.sounds.SoundEvents
import java.awt.Color
import kotlin.math.hypot
import kotlin.math.pow

/// fork: ported from Engineer Client's Terminals -> Research-Backed Speed Aids (TermSpeedAids.kt). Drawing and sound only,
/// every aid is a TerminalSolver "Research Aids" setting that starts off; the pure helpers below are unit tested.
/// Skipped on purpose: the Click-Limit Budget Bar (not asked for; ClickLimit has its own state).
object TermSpeedAids {
    val CONTRAST_N1 = Color(0xFF, 0xEE, 0x33)
    val CONTRAST_N2 = Color(0x22, 0xE5, 0xFF)
    val CONTRAST_N3 = Color(0x4D, 0x88, 0xFF)
    private const val DARK_TEXT_RGB = 0xFF111111.toInt()
    private val DARK_TEXT = Color(DARK_TEXT_RGB, true)

    /** The slot the player clicked last (the path's anchor when the cursor is off the grid); reset when a terminal opens. */
    private var lastClicked = -1

    /** Set by TerminalSolver around Terminal.renderSlot: drawSlot dims whatever it draws while this is true. */
    @JvmField var dimming = false

    private var melodyRow = -1
    private var melodyCol = -1
    private var melodyDir = 1

    fun reset() {
        lastClicked = -1
        melodyRow = -1
        melodyCol = -1
        melodyDir = 1
        dimming = false
    }

    // ------------------------------------------------------------------ Numbers: high-contrast colours

    /** The fill of the [index]th (0..2) next pane when High-Contrast Numbers is on, null when it is off. */
    fun numberColor(index: Int): Color? {
        if (!TerminalSolver.researchContrastNumbers.value) return null
        return if (TerminalSolver.threeNumberColors.value) when (index) {
            0 -> TerminalSolver.contrast1.value
            1 -> TerminalSolver.contrast2.value
            2 -> TerminalSolver.contrast3.value
            else -> null
        }?.let { Color(it.rgb) }
        else when (index) {
            0 -> CONTRAST_N1
            1 -> CONTRAST_N2
            2 -> CONTRAST_N3
            else -> null
        }
    }

    /** Dark digits on a bright high-contrast fill, null (the overlay text colour) otherwise. */
    fun numberTextColor(index: Int): Color? {
        val fill = numberColor(index) ?: return null
        val dark = darkReadsBetter(fill.rgb) // the same WCAG test for both palettes (the fixed one read white on cyan and blue)
        return if (dark) DARK_TEXT else null
    }

    /** Whether the dark text has more WCAG contrast than white on [rgb]. */
    internal fun darkReadsBetter(rgb: Int): Boolean {
        val fill = luminance(rgb) + 0.05
        return fill * fill > 1.05 * (luminance(DARK_TEXT_RGB) + 0.05)
    }

    private fun luminance(rgb: Int): Double {
        fun linear(shift: Int): Double {
            val c = ((rgb ushr shift) and 0xFF) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }

    // ------------------------------------------------------------------ path / next target

    /** Up to [maxLen] target slots for the path lookahead: in order if [ordered], else greedy nearest-neighbour from [anchorSlot]. */
    internal fun computePath(slots: List<Int>, ordered: Boolean, anchorSlot: Int, maxLen: Int = 3): IntArray {
        if (slots.isEmpty() || maxLen <= 0) return IntArray(0)
        if (ordered) {
            val out = ArrayList<Int>(minOf(maxLen, slots.size))
            for (s in slots) {
                if (s !in out) {
                    out += s
                    if (out.size >= maxLen) break
                }
            }
            return out.toIntArray()
        }
        val remaining = LinkedHashSet<Int>(slots.size).apply { addAll(slots) }
        val out = ArrayList<Int>(minOf(maxLen, remaining.size))
        fun dist(a: Int, b: Int) = hypot(((a % 9) - (b % 9)).toDouble(), ((a / 9) - (b / 9)).toDouble())
        var cur = if (anchorSlot >= 0 && anchorSlot in remaining) anchorSlot
        else if (anchorSlot >= 0) remaining.minBy { dist(anchorSlot, it) }
        // grid centre (row 2, column 4 -> slot 22) when there is no cursor / last click to start from
        else remaining.minBy { dist(22, it) }
        out += cur
        remaining.remove(cur)
        while (out.size < maxLen && remaining.isNotEmpty()) {
            val next = remaining.minBy { dist(cur, it) }
            out += next
            remaining.remove(next)
            cur = next
        }
        return out.toIntArray()
    }

    /** The one slot kept bright for the pop-out: a hovered valid slot stays (unordered), else the first of the path. */
    internal fun primaryTarget(slots: List<Int>, ordered: Boolean, hoveredSlot: Int, lastClicked: Int): Int {
        if (slots.isEmpty()) return -1
        if (!ordered && hoveredSlot >= 0 && hoveredSlot in slots) return hoveredSlot
        val anchor = if (hoveredSlot >= 0) hoveredSlot else lastClicked
        return computePath(slots, ordered, anchor, 1).firstOrNull() ?: -1
    }

    /** Pop-out target for a terminal's grid slot index, -1 when the aid is off, the terminal has no free order (Melody), or it is Numbers and On Numbers is off. */
    fun primary(t: Terminal, hovered: Int?): Int {
        if (! TerminalSolver.researchNextPopOut.value || t is MelodyTerminal) return -1
        val numbers = t is NumberTerminal
        if (numbers && ! TerminalSolver.popOutNumbers.value) return -1
        val slots = t.solution.map { it.slotId }
        // Numbers' solution is already in click order: its first pane is the target and a hover must not take the bright spot
        return if (numbers) primaryTarget(slots, true, - 1, lastClicked)
        else primaryTarget(slots, false, hovered ?: - 1, lastClicked)
    }

    /** Scales RGB down and reduces alpha a little to dim a future target. */
    internal fun dimRgba(argb: Int): Int {
        val a = (((argb ushr 24) and 0xFF) * 0.70f).toInt().coerceIn(0, 255)
        val r = (((argb ushr 16) and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        val g = (((argb ushr 8) and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        val b = ((argb and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** What drawSlot paints [c] as: dimmed while the pop-out has a later target in the slot being drawn. */
    fun tint(c: Color): Color = if (dimming) Color(dimRgba(c.rgb), true) else c

    // ------------------------------------------------------------------ Melody

    /** Number of 500ms Melody steps until the pointer (column 1..5) reaches [targetCol] (1..5), bouncing off the walls; -1 if unknown. */
    internal fun melodyStepsUntilAligned(pointerCol: Int, direction: Int, targetCol: Int): Int {
        if (pointerCol !in 1..5 || targetCol !in 1..5) return -1
        if (pointerCol == targetCol) return 0
        var p = pointerCol
        var d = if (direction >= 0) 1 else -1
        // a pane that just arrived at a wall is heading back out: the inferred direction still points at the wall
        if (p == 1 && d < 0) d = 1
        if (p == 5 && d > 0) d = -1
        var steps = 0
        while (p != targetCol && steps < 16) {
            p += d
            if (p == 1 || p == 5) d = -d
            steps++
        }
        return if (p == targetCol) steps else -1
    }

    /** Steps until the indicator is on the correct column, -1 when either is unknown. LarpAddon's columns are 0..4. */
    private fun melodySteps(): Int {
        val cur = MelodyTerminal.current ?: return -1
        val target = MelodyTerminal.correct ?: return -1
        return melodyStepsUntilAligned(cur + 1, melodyDir, target + 1)
    }

    /** Called from MelodyTerminal.onSlotUpdate once its state is set: tracks which way the pane moves and ticks the countdown. */
    fun onMelodyPointer(row: Int, col: Int) {
        if (row == melodyRow && col == melodyCol) return
        if (row == melodyRow && melodyCol >= 0) melodyDir = if (col > melodyCol) 1 else -1
        melodyRow = row
        melodyCol = col
        if (!TerminalSolver.researchMelodyMetronome.value || !TerminalSolver.enabled) return
        if (!with(TerminalSolver) { MelodyTerminal.enabled() }) return
        when (melodySteps()) {
            2 -> SoundUtils.playSound(SoundEvents.NOTE_BLOCK_HAT.value(), 0.6f, 0.9f)
            1 -> SoundUtils.playSound(SoundEvents.NOTE_BLOCK_HAT.value(), 0.85f, 1.35f)
            0 -> SoundUtils.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 0.9f, 1.8f)
        }
    }

    /** Pitch for Rising Progress Click Pitch, peaking with a 1.9 chime at one click left. */
    internal fun risingPitch(remainingAfterClick: Int, totalClicks: Int): Float {
        if (remainingAfterClick == 1) return 1.9f
        val done = (totalClicks - remainingAfterClick).coerceAtLeast(0)
        val frac = if (totalClicks > 1) (done.toFloat() / (totalClicks - 1)).coerceIn(0f, 1f) else 1f
        return 0.85f + 0.70f * frac
    }

    /** Called from the click itself (real terminal and simulator), after the solution was predicted. */
    fun onClick(t: Terminal, click: TerminalClick?) {
        if (click == null || t is MelodyTerminal) return
        lastClicked = click.slotId
        if (!TerminalSolver.researchRisingPitch.value) return
        val total = t.maxClicks() ?: return
        val rem = total - t.completedClicks()
        if (rem <= 0) return
        val pitch = risingPitch(rem, total)
        if (rem == 1) SoundUtils.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 0.85f, pitch)
        else SoundUtils.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.75f, pitch)
    }

    // ------------------------------------------------------------------ drawing

    fun drawBackgroundDim(g: GuiGraphicsExtractor) {
        if (TerminalSolver.researchBgDim.value) g.drawRect(0, 0, Resolution.width, Resolution.height, Color(0, 0, 0, 0xA6))
    }

    private fun outline(g: GuiGraphicsExtractor, x: Float, y: Float, size: Float, t: Float, c: Color) {
        g.drawRect(x, y, size, t, c)
        g.drawRect(x, y + size - t, size, t, c)
        g.drawRect(x, y + t, t, size - t * 2f, c)
        g.drawRect(x + size - t, y + t, t, size - t * 2f, c)
    }

    /** Path lines, hover outline and Melody's approach bar, in the solver's translated grid space ([slotPos] is a slot's top left). */
    fun draw(g: GuiGraphicsExtractor, t: Terminal, slotPos: (Int) -> Pair<Float, Float>, hovered: Int?) {
        val s = TerminalSolver
        if (t is MelodyTerminal) {
            val row = t.buttonRow
            if (s.researchMelodyApproach.value && row != null) {
                val steps = melodySteps()
                if (steps >= 0) {
                    val (x, y) = slotPos(row * 9 + t.gridSize.first - 1)
                    val frac = (4 - steps).coerceIn(0, 4) / 4f
                    g.drawRect(x, y + 13f, 16f, 3f, Color(0, 0, 0, 0x80))
                    g.drawRect(x, y + 13f, 16f * frac, 3f, if (steps == 0) Color.WHITE else Color(0x55, 0xFF, 0x55))
                }
            }
            val btn = t.hoveredButton
            if (s.researchHoverOutline.value && btn != null) slotPos(btn * 9 + t.gridSize.first - 1).let { (x, y) -> outline(g, x, y, 16f, 1.5f, s.hoverOutlineColor.value) }
            return
        }
        if (! s.researchPathLines.value && ! s.researchHoverOutline.value) return // fork: nothing to draw, so no per-frame list at the defaults
        val slots = t.solution.map { it.slotId }
        val numbers = t is NumberTerminal
        if (s.researchPathLines.value) {
            val path = computePath(slots, numbers, hovered?.takeIf { it >= 0 } ?: lastClicked, 3)
            fun cx(i: Int) = slotPos(path[i]).first + 8f
            fun cy(i: Int) = slotPos(path[i]).second + 8f
            val w = s.pathLineWidth.value
            if (path.size >= 3) g.drawLine(cx(1), cy(1), cx(2), cy(2), s.pathLineColor2.value, w * 2f / 3f)
            if (path.size >= 2) g.drawLine(cx(0), cy(0), cx(1), cy(1), s.pathLineColor.value, w)
        }
        // Numbers only shows (and only accepts) its first three panes
        val shown = if (numbers) slots.take(3) else slots
        if (s.researchHoverOutline.value && hovered != null && hovered in shown) slotPos(hovered).let { (x, y) -> outline(g, x, y, 16f, 1.5f, s.hoverOutlineColor.value) }
    }

    /** Rubix: a green strip on the left of a + tile, a red one on the right of a - tile. */
    fun drawRubixAccent(g: GuiGraphicsExtractor, btn: Int, x: Number, y: Number) {
        if (!TerminalSolver.researchRubixSymbols.value || TerminalSolver.osuStyle) return // square strips would cut across an Osu! skin's round circle
        if (btn > 0) g.drawRect(x, y, 2f, 16f, Color(0x55, 0xFF, 0x55))
        else g.drawRect(x.toFloat() + 14f, y, 2f, 16f, Color(0xFF, 0x55, 0x55))
    }
}

package com.github.noamm9.features.impl.floor7.terminals.sim

import com.github.noamm9.features.impl.floor7.terminals.TerminalClick
import com.github.noamm9.features.impl.floor7.terminals.TerminalSolver
import com.github.noamm9.features.impl.floor7.terminals.impl.MelodyTerminal
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

object MelodySim: SimTerminal(MelodyTerminal) {
    private const val MOVE_INTERVAL = 10
    private const val BUTTON_COLUMN = 7
    private val columns = 1 .. 5
    private val rows = 1 .. 3

    private var row = rows.first
    private var correct = 1
    private var current = 1
    private var direction = 1
    private var ticks = 0

    override fun setup(): String {
        row = rows.first
        current = columns.first
        direction = 1
        correct = newTarget()
        ticks = 0
        (0 .. 4).forEach(::createRow)
        return "Click the button on time!"
    }

    override fun tick(): List<Int> {
        if (isSolved() || ++ ticks < MOVE_INTERVAL) return emptyList()

        ticks = 0
        current += direction
        if (current == columns.first || current == columns.last) direction = - direction
        return createRow(row)
    }

    override fun click(click: TerminalClick): List<Int> {
        if (click.slotId != row * 9 + BUTTON_COLUMN) return emptyList()
        if (current != correct) {
            ticks = - MOVE_INTERVAL
            return emptyList()
        }

        correct = newTarget()
        ticks = - MOVE_INTERVAL / 3
        row ++
        return listOf(0, row - 1, row, 4).distinct().flatMap(::createRow)
    }

    override fun isSolved() = row > rows.last

    private fun newTarget() = if (TerminalSolver.simWorstRng.value) worstTarget(current, direction) else columns.random()

    /** The column that takes the most steps to reach from [at] heading [heading] (bouncing between columns 1 and 5), never [at]. */
    fun worstTarget(at: Int, heading: Int): Int {
        var bestCol = if (at == 1) 5 else 1
        var bestSteps = - 1
        for (col in columns) {
            if (col == at) continue
            var p = at
            var d = heading
            var steps = 0
            while (p != col && steps < 16) {
                p += d
                if (p == columns.first || p == columns.last) d = - d
                steps ++
            }
            if (steps > bestSteps) {
                bestSteps = steps
                bestCol = col
            }
        }
        return bestCol
    }

    private fun createRow(r: Int) = (0 .. 8).flatMap { col -> set(r * 9 + col, ItemStack(itemAt(r, col))) }

    private fun itemAt(r: Int, col: Int) = when {
        r == 0 || r == 4 -> if (col == correct) Items.STAINED_GLASS_PANE.magenta() else Items.STAINED_GLASS_PANE.black()
        col == BUTTON_COLUMN -> if (r == row) Items.DYED_TERRACOTTA.lime() else Items.DYED_TERRACOTTA.red()
        col !in columns -> Items.STAINED_GLASS_PANE.black()
        r != row -> Items.STAINED_GLASS_PANE.white()
        col == current -> Items.STAINED_GLASS_PANE.lime()
        else -> Items.STAINED_GLASS_PANE.red()
    }
}
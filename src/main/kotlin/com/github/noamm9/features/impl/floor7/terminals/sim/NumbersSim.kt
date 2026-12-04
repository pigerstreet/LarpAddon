package com.github.noamm9.features.impl.floor7.terminals.sim

import com.github.noamm9.features.impl.floor7.terminals.TerminalClick
import com.github.noamm9.features.impl.floor7.terminals.TerminalSolver
import com.github.noamm9.features.impl.floor7.terminals.impl.NumberTerminal
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.random.Random

object NumbersSim: SimTerminal(NumberTerminal) {
    private var next = 1

    override fun setup(): String {
        next = 1
        val order = if (TerminalSolver.simWorstRng.value) worstOrder().asList() else (1 .. gridSlots.size).shuffled()
        gridSlots.zip(order).forEach { (slot, count) ->
            items[slot] = ItemStack(Items.STAINED_GLASS_PANE.red(), count)
        }
        return "Click in order!"
    }

    override fun click(click: TerminalClick): List<Int> {
        val stack = items[click.slotId] ?: return emptyList()
        if (stack.item != Items.STAINED_GLASS_PANE.red() || stack.count != next) return emptyList()

        next ++
        return set(click.slotId, ItemStack(Items.STAINED_GLASS_PANE.lime(), stack.count))
    }

    override fun isSolved() = next > gridSlots.size

    /** Numbers 1..10 alternating far corners/rows of the 5x2 grid (row-major, as gridSlots), to maximise cursor travel. */
    fun worstOrder(flipX: Boolean = Random.nextBoolean(), flipY: Boolean = Random.nextBoolean()): IntArray {
        val base = intArrayOf(1, 5, 9, 8, 4, 3, 7, 10, 6, 2)
        val out = IntArray(10)
        for (r in 0 until 2) for (c in 0 until 5) {
            out[r * 5 + c] = base[(if (flipY) 1 - r else r) * 5 + (if (flipX) 4 - c else c)]
        }
        return out
    }
}
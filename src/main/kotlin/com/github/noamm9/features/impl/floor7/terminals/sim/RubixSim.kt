package com.github.noamm9.features.impl.floor7.terminals.sim

import com.github.noamm9.features.impl.floor7.terminals.TerminalClick
import com.github.noamm9.features.impl.floor7.terminals.TerminalSolver
import com.github.noamm9.features.impl.floor7.terminals.impl.RubixTerminal
import net.minecraft.world.item.ItemStack
import kotlin.random.Random

object RubixSim: SimTerminal(RubixTerminal) {
    override fun setup(): String {
        do {
            val colors = if (TerminalSolver.simWorstRng.value) worstColorIndices() else IntArray(gridSlots.size) { RubixTerminal.rubixOrder.indices.random() }
            gridSlots.forEachIndexed { i, slot -> items[slot] = ItemStack(RubixTerminal.rubixOrder[colors[i]]) }
        } while (isSolved())

        return "Change all to same color!"
    }

    override fun click(click: TerminalClick): List<Int> {
        val index = RubixTerminal.rubixOrder.indexOf(items[click.slotId]?.item)
        if (index == - 1) return emptyList()

        val change = if (click.btn == 1) - 1 else 1
        return set(click.slotId, ItemStack(
            // % operator returns -1 instead of 4 for negative indices
            RubixTerminal.rubixOrder[(index + change).mod(RubixTerminal.rubixOrder.size)]
        ))
    }

    override fun isSolved() = gridSlots.map { items[it]?.item }.distinct().size == 1

    /** Balanced 2-2-2-2-1 split of the 5 colours, rotated and shuffled: at least 10 optimal clicks. */
    fun worstColorIndices(rng: Random = Random): IntArray {
        val offset = rng.nextInt(5)
        val list = ArrayList<Int>(9)
        for (c in 0 until 5) repeat(if (c == 4) 1 else 2) { list += (c + offset) % 5 }
        list.shuffle(rng)
        return list.toIntArray()
    }
}
package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.Utils.send
import com.google.common.primitives.Shorts
import com.google.common.primitives.SignedBytes
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.network.HashedStack
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack

data class TerminalClick(val slotId: Int, val btn: Int = 0) {
    fun send() {
        val connection = mc.connection ?: return
        val menu = mc.player?.containerMenu ?: return
        val windowId = TerminalListener.lastWindowId.takeUnless { it == - 1 } ?: return
        // fork: only while the live menu is the terminal's. The cached id alone could point a click at a window the
        // server no longer has open (the old code sent with the cached id regardless)
        if (menu.containerId != windowId) return
        if (ClickLimit.blocks()) return /// fork: Click Limit (also covers AutoTerminal)
        val stateId = menu.stateId

        // fork: a right click (Rubix negative) carries what vanilla would send: the slot left with the remainder and the
        // taken half on the cursor. Client state is not touched; EC TerminalHandler.send does the same.
        val changed = Int2ObjectOpenHashMap<HashedStack>()
        var carried = HashedStack.create(ItemStack.EMPTY, connection.decoratedHashOpsGenenerator())
        if (btn == 1 && menu.carried.isEmpty) {
            val stack = menu.slots.getOrNull(slotId)?.item
            if (stack != null && ! stack.isEmpty) {
                val take = (stack.count + 1) / 2
                val rem = stack.count - take
                val gen = connection.decoratedHashOpsGenenerator()
                changed.put(slotId, if (rem <= 0) HashedStack.EMPTY else HashedStack.create(stack.copyWithCount(rem), gen))
                carried = HashedStack.create(stack.copyWithCount(take), gen)
            }
        }

        ServerboundContainerClickPacket(
            windowId, stateId,
            Shorts.checkedCast(slotId.toLong()),
            SignedBytes.checkedCast((if (btn == 0) 2 else btn).toLong()),
            if (btn == 0) ContainerInput.CLONE else ContainerInput.PICKUP,
            changed,
            carried
        ).send()
        ClickLimit.sent()

        ChatUtils.debug("terminal", "Clicked $slotId on ${TerminalListener.currentHandler?.displayName}")

        TerminalListener.clickedSlots.add(this)
        TerminalClicks.add(this)
        TerminalListener.currentHandler?.onSlotClick(slotId)
    }
}
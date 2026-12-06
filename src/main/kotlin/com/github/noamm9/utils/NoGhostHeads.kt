package com.github.noamm9.utils

import com.github.noamm9.utils.items.ItemUtils.skyblockId
import com.github.noamm9.utils.location.LocationUtils
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/// SkyBlock head items (the leap menu's heads) clicked on a block: the client predicts a head placement, Hypixel
/// refuses it and never sends the block correction that would undo it, so a ghost head stays floating there.
/// In dungeons nothing is really placed, so the local placement is skipped while the click packet still goes out;
/// outside dungeons heads place as usual (minions, decorations).
object NoGhostHeads {
    @JvmStatic
    fun skip(stack: ItemStack): Boolean =
        stack.`is`(Items.PLAYER_HEAD) && LocationUtils.inDungeon && stack.skyblockId.isNotEmpty()
}

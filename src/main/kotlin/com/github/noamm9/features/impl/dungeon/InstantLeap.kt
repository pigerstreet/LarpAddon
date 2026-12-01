package com.github.noamm9.features.impl.dungeon

import com.github.noamm9.NoammAddons
import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.features.impl.dungeon.leapmenu.LeapMenu
import com.github.noamm9.mixin.IMinecraft
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.containsOneOf
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.items.ItemUtils.skyblockId
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.Items
import net.minecraft.world.phys.HitResult

/**
 * fork: Leap Menu's Instant Open (ported from engineerClient's Leap Extras). A right click with a leap uses the item at the
 * press (vanilla waits for the next tick, up to 50 ms) and opens a stand-in "Spirit Leap" chest with nothing in it
 * ([Predicted]). The custom leap menu draws on it from the party it already knows ([LeapMenu.updateLeapMenu]), so a box
 * can be picked at once. The pick is held and clicked in the real menu the moment its head arrives (MixinInstantLeapPackets);
 * the real menu replaces the stand-in when it opens. No real menu in time: the stand-in closes. Closed by you before the real
 * one came: the real one is closed when it does. Only with the custom Leap Menu on, in a dungeon.
 */
object InstantLeap {
    /** The stand-in: its container id is one the server never uses, and clicks on its slots do nothing. */
    class Predicted(menu: ChestMenu): ContainerScreen(menu, mc.player !!.inventory, Component.literal("Spirit Leap")) {
        override fun slotClicked(slot: Slot, slotId: Int, buttonNum: Int, containerInput: ContainerInput) {}
        override fun onClose() {
            dismissed()
            mc.gui.setScreen(null)
        }
    }

    private var shownAt = 0L
    private var queued: String? = null
    private var queuedAt = 0L
    private var dismissedAt = 0L
    /** when the legit jar's delayed leap click is due, so [holding] keeps the real menu hidden until it lands */
    private var pendingClickAt = 0L

    /** KeyMapping.click: true when this press opened the stand-in (the click is then used up here). */
    @JvmStatic fun onPress(key: InputConstants.Key): Boolean {
        if (! LeapMenu.instantOpen.value || ! LeapMenuApi.isOn()) return false
        val player = mc.player ?: return false
        if (key.name != mc.options.keyUse.saveString()) return false
        if (mc.gui.screen() != null || mc.gui.overlay() != null || mc.gameMode == null) return false
        if (DungeonListener.dungeonTeammatesNoSelf.isEmpty()) return false
        if (! player.mainHandItem.skyblockId.containsOneOf("SPIRIT_LEAP", "INFINITE_SPIRIT_LEAP")) return false
        // Clicking someone does something else with it.
        if (mc.hitResult?.type == HitResult.Type.ENTITY || player.isUsingItem || player.isSpectator) return false
        val sent = useItemSends
        (mc as IMinecraft).`la$startUseItem`()
        // startUseItem sends a ServerboundUseItemPacket only when the ITEM was used. A block that takes the click
        // (a locked door, a chest, a lever, a terminal) answers with useItemOn instead, so no leap was used and no
        // Spirit Leap menu is coming: opening the stand-in then only leaves a phantom menu to time out and print
        // "The leap menu didn't open." for a click that was never a leap.
        if (useItemSends == sent) {
            LeapDebug.log { "PRESS right click: a block took it, no stand-in" }
            useHeld = true
            return true
        }
        LeapDebug.log { "PRESS right click: opening the stand-in" }
        useHeld = true
        shownAt = System.currentTimeMillis(); queued = null; dismissedAt = 0
        mc.gui.setScreen(Predicted(ChestMenu.sixRows(- 7, player.inventory)))
        return true
    }

    /**
     * `startUseItem` sent a ServerboundUseItemPacket, so the click reached the item rather than a block.
     * Counted from LeapMenu's `PacketEvent.Sent` handler; `Connection.send` is synchronous inside
     * `startUseItem`, so the delta is already visible when that call returns.
     */
    private var useItemSends = 0
    @JvmStatic fun noteUseItemSent() { useItemSends++ }

    /** Set by the press that opened the stand-in; vanilla repeats a held right click every 4 ticks, which would reopen the menu once it closes. */
    private var useHeld = false

    /** Minecraft.startUseItem: true while the opening right click is still held (a repeat use is dropped). */
    @JvmStatic fun swallowUse(): Boolean {
        if (! useHeld) return false
        if (mc.options.keyUse.isDown) return true
        useHeld = false
        return false
    }

    /** A pick on the stand-in: held for the real menu. */
    fun hold(name: String) {
        LeapDebug.log { "HOLD $name (screen=${mc.gui.screen()?.javaClass?.simpleName})" }
        queued = name; queuedAt = System.currentTimeMillis()
        tryClick()
        // The pick is made: the stand-in goes at once instead of waiting for the real menu to replace it, which read as
        // the menu closing and opening a second time before the leap went through. The real menu is not drawn while the
        // pick waits for its head (holding), so it opens unseen and is clicked and closed the moment it can be.
        if (queued != null && mc.gui.screen() is Predicted) {
            shownAt = 0
            mc.gui.setScreen(null)
        }
    }

    /** A pick is waiting for the real menu: the custom menu draws nothing meanwhile. */
    @JvmStatic fun holding() = queued != null || pendingClickAt > System.currentTimeMillis()

    /** The server opened a menu. */
    @JvmStatic fun onOpened() {
        LeapDebug.log { "OPENED screen=${mc.gui.screen()?.javaClass?.simpleName} title='${(mc.gui.screen() as? AbstractContainerScreen<*>)?.title?.string}' queued=$queued dismissedAt=$dismissedAt" }
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return
        if (screen is Predicted || ! screen.title.string.lowercase().containsOneOf("spirit leap", "teleport to player")) return
        if (dismissedAt != 0L && System.currentTimeMillis() - dismissedAt < DISMISSED_MS) {
            dismissedAt = 0
            mc.player?.closeContainer()
            return
        }
        shownAt = 0
        tryClick()
    }

    /**
     * The server sent a container close for [id]. Minecraft shuts whatever is open on any of them, whichever menu it was for, and
     * Hypixel answers a close a moment after it is sent: the Loadouts menu closed just before a leap sent its close 200 ms later,
     * which landed on the stand-in, so the menu vanished and then opened again when the real one arrived (leap-debug.log,
     * 2026-11-08). Ignored while the stand-in is up (nothing the server knows is open) and while the leap menu is up for another
     * container than [id].
     */
    @JvmStatic fun isStrayClose(id: Int): Boolean {
        if (! LeapMenu.instantOpen.value || ! LeapMenuApi.isOn()) return false
        val screen = mc.gui.screen()
        val stray = when {
            screen is Predicted -> true
            screen is AbstractContainerScreen<*> && screen.title.string.lowercase().containsOneOf("spirit leap", "teleport to player") ->
                mc.player?.containerMenu?.containerId != id
            else -> false
        }
        if (stray) LeapDebug.log { "IGNORED stray container-close id=$id on ${screen?.javaClass?.simpleName} (menu id ${mc.player?.containerMenu?.containerId})" }
        return stray
    }

    /** A menu's items arrived: a held leap is clicked once its player's head is there. */
    @JvmStatic fun onContents() {
        if (queued != null) tryClick()
    }

    private fun tryClick() {
        val name = queued ?: return
        val player = mc.player ?: return
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return
        if (screen is Predicted || screen.menu !== player.containerMenu) return
        val slots = screen.menu.slots
        val slot = (0 until slots.size - 36).map { slots[it] }.firstOrNull {
            it.item.`is`(Items.PLAYER_HEAD) && it.item.hoverName.string.substringAfter(' ').equals(name, true)
        } ?: return
        queued = null
        // fork: the cheat jar clicks and closes at once; the legit jar clicks a human moment later and closes a
        // couple of ticks after that. The pick is captured here, so it fires once even though `queued` is cleared.
        if (! NoammAddons.isCheat) {
            val clickSlot = slot.index
            val containerId = screen.menu.containerId
            val delay = 120L + (0L .. 140L).random()
            pendingClickAt = System.currentTimeMillis() + delay
            // ThreadUtils.setTimeout runs on Dispatchers.Default: everything below is client-thread state
            ThreadUtils.setTimeout(delay) { mc.execute { clickLater(name, clickSlot, containerId) } }
            return
        }
        LeapDebug.log { "CLICK head of $name in ${screen.title.string}" }
        mc.gameMode?.handleContainerInput(screen.menu.containerId, slot.index, 0, ContainerInput.PICKUP, player)
        player.closeContainer()
        ChatUtils.modMessage("Teleporting to $name.")
    }

    /// fork: the legit jar's click, 120-260 ms after the menu's contents arrived, and the close 2-3 ticks behind it.
    private fun clickLater(name: String, slotIndex: Int, containerId: Int) {
        pendingClickAt = 0
        val player = mc.player ?: return
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return
        if (screen is Predicted || screen.menu !== player.containerMenu || screen.menu.containerId != containerId) return
        LeapDebug.log { "CLICK head of $name in ${screen.title.string}" }
        mc.gameMode?.handleContainerInput(containerId, slotIndex, 0, ContainerInput.PICKUP, player)
        // only the menu we clicked: closeContainer() closes whatever is open when it runs
        ThreadUtils.scheduledTask(2 + (0 .. 1).random()) {
            if (mc.player?.containerMenu?.containerId == containerId) mc.player?.closeContainer()
        }
        ChatUtils.modMessage("Teleporting to $name.")
    }

    private fun dismissed() {
        if (shownAt != 0L) dismissedAt = System.currentTimeMillis()
        shownAt = 0; queued = null
    }

    /**
     * How long the stand-in waits for the real menu: four of your pings and a bit, 2 to 5 s.
     *
     * It used to give up after 0.8-3 s, which is shorter than Hypixel often takes to answer a right
     * click in a dungeon: the stand-in closed itself (the POV previews go with it, they are drawn only
     * while the leap menu is up) and said "The leap menu didn't open.", and then the real menu arrived
     * a moment later anyway. Waiting longer costs nothing when the menu is coming, and a stand-in that
     * really never gets a menu is still closed.
     */
    private fun giveUpMs(): Long {
        val ping = mc.player?.let { p -> mc.connection?.getPlayerInfo(p.uuid)?.latency } ?: 200
        return (ping * 4L + 600).coerceIn(GIVE_UP_MIN_MS, GIVE_UP_MAX_MS)
    }

    private var seenScreen: Any? = null

    fun tick() {
        val now = System.currentTimeMillis()
        val cur = mc.gui.screen()
        if (cur !== seenScreen) {
            seenScreen = cur
            LeapDebug.log { "SCREEN -> ${cur?.javaClass?.simpleName ?: "none"} ${(cur as? AbstractContainerScreen<*>)?.title?.string ?: ""} queued=$queued" }
        }
        // Closing a screen re-reads the physical button (MouseHandler.grabMouse), so a release is only seen with no screen up.
        if (useHeld && mc.gui.screen() == null && ! mc.options.keyUse.isDown) useHeld = false
        if (shownAt != 0L && mc.gui.screen() is Predicted && now - shownAt > giveUpMs()) {
            LeapDebug.log { "GIVE UP stand-in: no real menu in ${now - shownAt}ms" }
            shownAt = 0; queued = null
            mc.gui.setScreen(null)
            ChatUtils.modMessage("The leap menu didn't open (the server sent no menu).")
        }
        if (queued != null && now - queuedAt > GIVE_UP_MAX_MS) {
            LeapDebug.log { "GIVE UP pick '$queued': no matching head in ${now - queuedAt}ms" }
            queued = null
            ChatUtils.modMessage("The leap menu didn't open (its heads never came).")
        }
        if (dismissedAt != 0L && now - dismissedAt > DISMISSED_MS) dismissedAt = 0
    }

    private const val GIVE_UP_MIN_MS = 2000L
    private const val GIVE_UP_MAX_MS = 5000L
    /**
     * You closed the stand-in yourself (ESC): only a menu that is already on its way should be closed for
     * you. Separate from [GIVE_UP_MAX_MS] so raising the give-up window cannot make an ESC swallow a leap
     * menu that opens seconds later.
     */
    private const val DISMISSED_MS = 2000L
}

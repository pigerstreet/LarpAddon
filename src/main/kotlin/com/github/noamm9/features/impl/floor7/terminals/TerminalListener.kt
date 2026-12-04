package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.event.EventBus
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.impl.floor7.TerminalESP
import com.github.noamm9.features.impl.floor7.terminals.impl.*
import com.github.noamm9.init.types.ISelfInit
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.location.LocationUtils
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

object TerminalListener: ISelfInit {
    var interactCooldown = 0

    @JvmField var inTerm = false
    var currentHandler: Terminal? = null
    var initialOpenTick = 0L
    var initialOpenTime = 0L
    var fcDelay = 0

    var currentTitle = ""
    var lastWindowId = - 1
    var currentItems = mutableMapOf<Int, ItemStack>()

    val clickedSlots = mutableListOf<TerminalClick>()

    override fun init() {
        EventBus.register<ContainerFullyOpenedEvent> {
            if (LocationUtils.F7Phase != 3) return@register
            val handler = Terminal.fromTitle(event.title.string) ?: return@register reset()
            if (inTerm) reset()

            inTerm = true
            initialOpenTick = DungeonListener.currentTime
            initialOpenTime = System.currentTimeMillis()
            fcDelay = TerminalSolver.fcDelay.random()
            currentTitle = event.title.string
            lastWindowId = event.windowId
            currentItems.clear()
            currentItems.putAll(event.items)
            clickedSlots.clear()
            currentHandler = handler

            if (handler is MelodyTerminal) currentItems.forEach { (slot, stack) ->
                handler.solve(currentItems, currentTitle, slot, stack)
            }
            else handler.solve(currentItems, currentTitle, 0, ItemStack.EMPTY)

            EventBus.post(TerminalEvent.Open(handler))
        }

        EventBus.register<MainThreadPacketReceivedEvent.Post> {
            when (val packet = event.packet) {
                is ClientboundContainerSetSlotPacket -> {
                    if (! inTerm || packet.containerId != lastWindowId) return@register
                    val container = mc.player?.containerMenu ?: return@register
                    val handler = currentHandler ?: return@register
                    if (packet.slot !in 0 until handler.slotCount) return@register

                    // fork: a slot that changed answers the clicks waiting on it (and any older ones, which the server
                    // must have dropped). Observed before the black-pane / Rubix skips below, so those answers are not
                    // lost - they only don't need a re-solve. EC's TerminalHandler.answer() does the same.
                    val previous = currentItems[packet.slot]
                    if (previous == null || ! ItemStack.matches(previous, packet.item)) {
                        val answered = TerminalClicks.answered(packet.slot)
                        if (answered.isNotEmpty()) clickedSlots.removeAll(answered)
                    }

                    if (packet.item.`is`(Items.STAINED_GLASS_PANE.black())) return@register
                    if (handler is RubixTerminal) return@register

                    handler.sync(container, packet.slot, packet.item)

                    if (handler !is MelodyTerminal) for (slot in clickedSlots) handler.predict(slot)
                    EventBus.post(TerminalEvent.SlotUpdate(handler, packet))
                    ChatUtils.debug("terminal", "slot updated: ${packet.slot}")
                }

                is ClientboundContainerClosePacket -> if (inTerm) ThreadUtils.scheduledTask(1, ::reset)
            }
        }

        EventBus.register<PacketEvent.Sent> {
            fun hit(id: Int) {
                val entity = mc.level?.getEntity(id) as? ArmorStand ?: return
                if (entity.displayName.unformattedText != "Inactive Terminal") return

                if (interactCooldown > 0 || lastWindowId != - 1) event.isCanceled = true
                // fork: only a live stand arms the latch; Hypixel opens nothing for any other, so nothing would clear it
                else if (TerminalESP.isLive(entity)) {
                    interactCooldown = 15
                    InstantGui.show(entity)
                }
            }

            when (event.packet) {
                is ServerboundContainerClickPacket -> {
                    if (! inTerm) return@register
                    if (currentHandler is MelodyTerminal) return@register
                }

                is ServerboundInteractPacket -> hit(event.packet.entityId)
                is ServerboundAttackPacket -> hit(event.packet.entityId)
                is ServerboundContainerClosePacket -> if (inTerm) reset()
            }
        }

        EventBus.register<TickEvent.Server> {
            TerminalClicks.tick() /// fork: first, so the count also runs while no terminal is open
            if (interactCooldown > 0) interactCooldown --
            InstantGui.tick() /// fork

            val handler = currentHandler ?: return@register
            val container = mc.player?.containerMenu ?: return@register

            // fork: engineerClient's timeout model. Only the clicks nothing answered are undone and re-offered; the old
            // code cleared every in-flight click on one fixed poll, so a click the server had taken could be sent again.
            val expired = TerminalClicks.expired()
            if (expired.isEmpty()) return@register
            ChatUtils.debug("terminal", "click not answered, re-offering ${expired.map { it.slotId }}")

            clickedSlots.removeAll(expired)
            handler.sync(container)
            if (handler !is MelodyTerminal) for (slot in clickedSlots) handler.predict(slot)
        }

        EventBus.register<ChatMessageEvent> { /// fork
            val message = event.component.string
            if (message in InstantGui.refused) interactCooldown = 0 // Hypixel refused the open: release the latch
            InstantGui.onChat(message)
        }

        EventBus.register<WorldChangeEvent> {
            reset()
            InstantGui.clearDone() /// fork
        }
    }

    fun checkFcDelay() = DungeonListener.currentTime - initialOpenTick < (fcDelay / 50) || System.currentTimeMillis() - initialOpenTime < fcDelay

    private fun Terminal.sync(container: AbstractContainerMenu, slotId: Int = 0, stack: ItemStack = ItemStack.EMPTY) {
        val items = container.items
        items.subList(0, minOf(items.size, slotCount)).forEachIndexed { index, stack ->
            currentItems[index] = stack
        }

        solve(currentItems, currentTitle, slotId, stack)

        EventBus.post(TerminalEvent.Break(this))
    }

    private fun reset() {
        interactCooldown = 0 /// fork: a world change must not leave the open latch armed
        inTerm = false
        currentHandler = null
        currentTitle = ""
        currentItems.clear()
        clickedSlots.clear()
        TerminalClicks.clear()
        lastWindowId = - 1
        initialOpenTick = 0
        initialOpenTime = 0
        fcDelay = 0

        Terminal.all.forEach(Terminal::reset)
        EventBus.post(TerminalEvent.Close)
    }
}
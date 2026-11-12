package com.github.noamm9.features.impl.general

import com.github.noamm9.config.ConfigManager
import com.github.noamm9.config.types.*
import com.github.noamm9.event.impl.ContainerEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.NoammAddons
import com.github.noamm9.mixin.IAbstractContainerScreen
import com.github.noamm9.utils.GuiUtils
import com.github.noamm9.utils.render.Render2D.drawBorder
import com.github.noamm9.utils.render.Render2D.drawLine
import com.google.gson.JsonParser
import gg.essential.universal.UKeyboard
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.world.inventory.ContainerInput
import org.lwjgl.glfw.GLFW
import java.awt.Color
import java.io.File

object SlotBinding: Feature("Allows you to bind slots to hotbar slots for quick item swaps.") {
    private val bindKey by KeybindSetting("Binding key", UKeyboard.KEY_R).section("Keybind").withDescription("Press while hovering a hotbar slot and an inventory slot to link them.")
    private val showBoundSlots by ToggleSetting("Show Bound Slots", true).section("Rendering")
    private val neuStyle by ToggleSetting("Hover Only", false).withDescription("Only shows bound slots when hovering over a them.").showIf { showBoundSlots.value }
    private val drawBorders by ToggleSetting("Draw Border", true).showIf { showBoundSlots.value }
    private val drawLines by ToggleSetting("Draw Line", true).showIf { showBoundSlots.value }
    private val borderColor by ColorSetting("Border Color", Color.PINK, false).showIf { showBoundSlots.value && drawBorders.value }.section("Colors")
    private val lineColor by ColorSetting("Line Color", Color.WHITE, false).showIf { showBoundSlots.value && drawLines.value }
    /// fork: the shift-click swap only runs from a slot that holds an item
    private val skipEmpty by ToggleSetting("Skip Empty Slots", true).section("Swapping").withDescription("Shift-clicking an empty slot does not swap it with its bound slot; only a bound slot with an item in it does.")
    private val binds by MapSetting<Int, Int>("bindings")

    private var previousSlot: Int? = null
    private var legacyChecked = false

    /// fork: upstream's 68d7d7ee moved the bindings from slotbindings.json (PogObject) into the "bindings"
    /// MapSetting in config.json and wrote no migration, so everyone's bindings silently reset. Import the old file once.
    /// It runs on first use, not in init(): ConfigManager.load() runs AFTER every feature's init and would overwrite it.
    private fun importLegacyBindings() {
        if (legacyChecked) return
        legacyChecked = true
        val file = File("config/${NoammAddons.MOD_NAME}/slotbindings.json")
        if (! file.exists()) return
        runCatching {
            if (binds.entries.isEmpty()) JsonParser.parseString(file.readText()).asJsonObject.entrySet().forEach { (k, v) -> binds[k.toInt()] = v.asInt }
            file.renameTo(File(file.path + ".imported"))
        }
    }

    override fun init() {
        register<ContainerEvent.Keyboard> {
            val screen = event.screen as? InventoryScreen ?: return@register
            if (! bindKey.matches(event.key, mouse = false)) return@register
            val slotId = (screen as IAbstractContainerScreen).hoveredSlot?.index ?: return@register

            event.isCanceled = true
            bindSlot(slotId)
        }

        register<ContainerEvent.MouseClick> {
            importLegacyBindings()
            val screen = event.screen as? InventoryScreen ?: return@register
            val slotId = (screen as IAbstractContainerScreen).hoveredSlot?.index ?: return@register

            if (bindKey.matches(event.button, mouse = true)) {
                event.isCanceled = true
                bindSlot(slotId)
                return@register
            }

            val isShiftDown = (event.modifiers and GLFW.GLFW_MOD_SHIFT) != 0
            if (! isShiftDown || event.button != 0) return@register

            val boundPartner = binds[slotId] ?: binds.entries.find { it.value == slotId }?.key ?: return@register
            if (skipEmpty.value && player.containerMenu.getSlot(slotId).item.isEmpty) return@register
            event.isCanceled = true

            val hotbarIndex = if (slotId in 36 .. 44) slotId - 36 else boundPartner - 36
            val inventorySlot = if (slotId in 36 .. 44) boundPartner else slotId

            gameMode.handleContainerInput(player.containerMenu.containerId, inventorySlot, hotbarIndex, ContainerInput.SWAP, player)
        }

        register<ContainerEvent.Close> { previousSlot = null }
    }

    private fun bindSlot(slotId: Int) {
        importLegacyBindings()
        val currentPrev = previousSlot

        if (currentPrev != null) {
            previousSlot = null
            if (currentPrev == slotId) return

            val firstIsHb = currentPrev in 36 .. 44
            val secondIsHb = slotId in 36 .. 44

            if (firstIsHb != secondIsHb) {
                val inv = if (firstIsHb) slotId else currentPrev
                val hb = if (firstIsHb) currentPrev else slotId
                binds[inv] = hb
            }
        }
        else {
            val existingBind = binds[slotId] ?: binds.entries.find { it.value == slotId }?.key
            if (existingBind != null) {
                if (slotId in binds) binds.remove(slotId)
                else binds.entries.removeIf { it.value == slotId }
            }
            else previousSlot = slotId
        }

        ConfigManager.save()
    }

    @JvmStatic
    fun drawSlotBinding(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, screen: AbstractContainerScreen<*>) {
        if (! enabled) return
        if (screen !is InventoryScreen) return
        importLegacyBindings()
        val hoveredSlot = (screen as IAbstractContainerScreen).hoveredSlot?.index

        if (showBoundSlots.value) binds.entries.forEach { (inv, hb) ->
            if (neuStyle.value && (hoveredSlot != inv && hoveredSlot != hb)) return@forEach

            val p1 = GuiUtils.getSlotPos(screen, inv) ?: return@forEach
            val p2 = GuiUtils.getSlotPos(screen, hb) ?: return@forEach

            if (drawLines.value) context.drawLine(
                p1.first + 8, p1.second + 8,
                p2.first + 8, p2.second + 8,
                lineColor.value
            )

            if (drawBorders.value) {
                context.drawBorder(p1.first.toInt(), p1.second.toInt(), 16, 16, borderColor.value)
                context.drawBorder(p2.first.toInt(), p2.second.toInt(), 16, 16, borderColor.value)
            }
        }

        previousSlot?.let {
            val p = GuiUtils.getSlotPos(screen, it) ?: return@let
            context.drawLine(p.first + 8, p.second + 8, mouseX, mouseY, lineColor.value, 1f)
        }
    }
}
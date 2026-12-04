package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.features.impl.floor7.TerminalESP
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.github.noamm9.utils.ServerUtils
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.decoration.ArmorStand

/// fork: Open GUI Instantly (ported from Engineer Client's Terminals). A blank screen the moment a terminal click goes out, so the
/// mouse is free before Hypixel's window arrives; the real window replaces it. Closed again if Hypixel refuses or never answers.
object InstantGui {
    private const val COMPLETED = "This Terminal has already been completed!"
    internal val refused = setOf(COMPLETED, "This Terminal doesn't seem to be responsive at the moment.")
    private var openedAt = 0L

    private class WaitScreen: Screen(Component.literal("")) {
        override fun isPauseScreen() = false
        override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}
        override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) = TerminalSolver.drawBlank(graphics)
    }

    /** The stand the blank screen is for. */
    @Volatile private var stand: ArmorStand? = null
    /** Stands Hypixel said are completed: no window opens for them again (this world). */
    private val doneStands = HashSet<ArmorStand>()

    fun isDone(stand: ArmorStand) = stand in doneStands

    fun clearDone() = doneStands.clear()

    /** A terminal click was sent (not one the listener cancelled). */
    fun show(clicked: ArmorStand) = mc.execute {
        if (! TerminalSolver.instantGui.value || mc.gui.screen() != null || clicked in doneStands) return@execute
        stand = clicked
        openedAt = System.currentTimeMillis()
        mc.gui.setScreen(WaitScreen())
    }

    /** Hypixel said no: the terminal will not open. */
    fun onChat(message: String) {
        if (message !in refused || mc.gui.screen() !is WaitScreen) return
        if (message == COMPLETED) stand?.let(doneStands::add)
        close()
    }

    /** Never answered, or the terminal no longer opens: give the mouse back after the round trip plus slack. */
    fun tick() {
        if (mc.gui.screen() !is WaitScreen) return
        val s = stand
        val gone = s == null || s.isRemoved || s.displayName.unformattedText != "Inactive Terminal" || ! TerminalESP.isLive(s)
        if (gone || System.currentTimeMillis() - openedAt > 400 + ServerUtils.averagePing * 2) close()
    }

    private fun close() = mc.execute { if (mc.gui.screen() is WaitScreen) mc.gui.setScreen(null) }
}

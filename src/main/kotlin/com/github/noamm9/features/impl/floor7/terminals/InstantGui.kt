package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.utils.ServerUtils
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/// fork: Open GUI Instantly (ported from Engineer Client's Terminals). A blank screen the moment a terminal click goes out, so the
/// mouse is free before Hypixel's window arrives; the real window replaces it. Closed again if Hypixel refuses or never answers.
object InstantGui {
    internal val refused = setOf("This Terminal has already been completed!", "This Terminal doesn't seem to be responsive at the moment.")
    private var openedAt = 0L

    private class WaitScreen: Screen(Component.literal("")) {
        override fun isPauseScreen() = false
        override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}
        override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) = TerminalSolver.drawBlank(graphics)
    }

    /** A terminal click was sent (not one the listener cancelled). */
    fun show() = mc.execute {
        if (! TerminalSolver.instantGui.value || mc.gui.screen() != null) return@execute
        openedAt = System.currentTimeMillis()
        mc.gui.setScreen(WaitScreen())
    }

    /** Hypixel said no: the terminal will not open. */
    fun onChat(message: String) {
        if (message in refused) close()
    }

    /** Never answered: give the mouse back after the click's round trip plus slack. */
    fun tick() {
        if (mc.gui.screen() is WaitScreen && System.currentTimeMillis() - openedAt > 400 + ServerUtils.averagePing * 2) close()
    }

    private fun close() = mc.execute { if (mc.gui.screen() is WaitScreen) mc.gui.setScreen(null) }
}

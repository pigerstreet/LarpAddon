package com.github.noamm9.features.impl.floor7.terminals

//#if CHEAT

import com.github.noamm9.config.types.*
import com.github.noamm9.event.impl.*
import com.github.noamm9.event.priority.EventPriority
import com.github.noamm9.features.Feature
import com.github.noamm9.features.impl.floor7.terminals.impl.*
import com.github.noamm9.streamer.StreamerMode
import com.github.noamm9.features.impl.floor7.terminals.sim.TerminalSimScreen
import com.github.noamm9.mixin.IAbstractContainerScreen
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.equalsOneOf
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.render.RenderHelper.width
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper

object AutoTerminal: Feature("Automatically clicks terminals for you.") {
    private val autoDelay by RangeSliderSetting("Click Delay", 150 to 150, 80, 500, 5, "ms").jsonName("autoDelay").withDescription("Fixed delay between clicks in milliseconds.").section("Settings")
    private val offtick by ToggleSetting("Off Tick Clicks").withDescription("Makes the auto check every frame if it can click or not instead of every server tick.")
    private val clickOrder by DropdownSetting("Click Order", 2, listOf("None", "Random", "Human", "Skizo")).withDescription("Human: Logic pathing. Skizo: Chaotic/Furthest.")
    private val invwalk by ToggleSetting("Fake InvWalk").withDescription("Draws the Term name and progress on screen rather then the solution")

    private val autoMelody by ToggleSetting("Melody", true).section("Melody-AutoTerm")
    private val melodyFcDelay by ToggleSetting("First Click Delay", true).showIf { autoMelody.value }
    /// fork: Triggerbot = the same timed click, but only while the mouse is on the correct button
    private val melodyMode by DropdownSetting("Melody Mode", 0, listOf("Auto", "Triggerbot")).withDescription("Triggerbot: clicks on time only while your mouse is on the correct button. Fake InvWalk hides the GUI, so with it on this acts as Auto.").showIf { autoMelody.value }
    private val triggerbotSkip by ToggleSetting("Triggerbot Follows Skip").withDescription("Let a triggered click also skip rows, using the Melody Skip settings.").showIf { autoMelody.value && melodyMode.value == 1 }
    // Fake InvWalk draws no GUI, so nothing can be hovered: Triggerbot there would block Melody entirely
    private val triggerbot get() = melodyMode.value == 1 && ! invwalk.value
    private val melodySkip by ToggleSetting("Melody Skip").showIf { autoMelody.value }
    private val melodySkipMode by DropdownSetting("Skip Mode", 0, listOf("Edges", "All")).showIf { autoMelody.value && melodySkip.value }
    private val melodySkipFirstRow by ToggleSetting("Skip First Row").showIf { autoMelody.value && melodySkip.value }

    private val autoNumbers by ToggleSetting("Numbers", true).section("Terminals")
    private val autoColors by ToggleSetting("Colors", true)
    private val autoRubix by ToggleSetting("Rubix", true)
    private val autoRedGreen by ToggleSetting("Red-Green", true)
    private val autoStartWith by ToggleSetting("Start-With", true)

    private var lastClickedSlot: Int? = null
    private var lastClickTime = 0L
    private var lastClickTick = 0L
    private var clickDelay = 0

    override fun init() {
        hudElement(
            "AutoTerminal - FakeInvWalk",
            centered = { true },
            enabled = { invwalk.value && ! StreamerMode.active },
            shouldDraw = { currentHandler?.enabled() == true }
        ) { ctx, e ->
            val handler = if (e) NumberTerminal else currentHandler !!
            val maxClicks = if (e) NumberTerminal.gridSize.run { first * second } else handler.maxClicks()
            val completed = if (e) 4 else handler.completedClicks()

            val title = "§3In Terminal (${handler.displayName})"
            val progress = "§b[${completed.coerceIn(0, maxClicks)}/$maxClicks]${handler.progressSuffix()}"

            ctx.drawCenteredString(title, 0, 0)
            if (maxClicks != null && maxClicks > 0) ctx.drawCenteredString(progress, 0, 10f)

            maxOf(title.width(), progress.width()).toFloat() to 20f
        } defaults {
            x = Resolution.width / 2
            y = Resolution.height / 2 - Resolution.height / 10
            scale = 3f
        }

        /// fork: stream mode. The game window hides this HUD; the overlay keeps drawing it from the same state.
        StreamerMode.registerHud("AutoTerminal - FakeInvWalk") {
            if (! enabled || ! invwalk.value) return@registerHud emptyList()
            val handler = currentHandler?.takeIf { it.enabled() } ?: return@registerHud emptyList()
            val maxClicks = handler.maxClicks() ?: 0
            val completed = handler.completedClicks()
            val title = "§3In Terminal (${handler.displayName})"
            if (maxClicks <= 0) return@registerHud listOf(title)
            val progress = "§b[${completed.coerceIn(0, maxClicks)}/$maxClicks]${handler.progressSuffix()}"
            listOf(title, progress)
        }

        register<TerminalEvent.SlotUpdate> {
            if (! autoMelody.value) return@register
            if (event.handler !is MelodyTerminal) return@register
            lastClickedSlot = null
        }

        register<RenderWorldEvent> { if (offtick.value) autoTick() }

        // fork: keeps the fork's tick split — the real terminal rides the server tick, the simulator (a plain client
        // screen) rides the client tick, where the fork always ran autoTick twice per tick for the sim's pace.
        register<TickEvent.Server> {
            if (simScreen != null) return@register
            if (! offtick.value) autoTick()
            melodyTick()
        }

        register<TickEvent.End> {
            if (simScreen == null) return@register
            if (! offtick.value) autoTick()
            melodyTick()
            autoTick()
        }

        // fork: the triggerbot also checks every frame, so moving onto the button on the beat clicks then, not up to a tick later
        register<RenderWorldEvent> {
            if (autoMelody.value && triggerbot) melodyTick()
        }

        register<ContainerEvent.MouseClick>(EventPriority.HIGH) {
            val handler = currentHandler ?: return@register
            if (handler.enabled()) event.isCanceled = true
        }

        register<ContainerEvent.Keyboard>(EventPriority.HIGH) {
            if (event.key.equalsOneOf(KeyMappingHelper.getBoundKeyOf(mc.options.keyInventory).value, InputConstants.KEY_ESCAPE)) return@register
            val handler = currentHandler ?: return@register
            if (handler.enabled()) event.isCanceled = true
        }

        register<ScreenEvent.PreRender>(EventPriority.HIGH) {
            if (! invwalk.value) return@register
            // fork: stream mode. The Fake InvWalk HUD is hidden by Stream Mode, not the terminal GUI, so viewers see
            // a normal terminal screen instead of the owner standing at a terminal with nothing open.
            if (StreamerMode.active) return@register
            val handler = currentHandler ?: return@register
            if (handler.enabled()) event.isCanceled = true
        }

        register<TerminalEvent.Break> { lastClickedSlot = null }

        register<TerminalEvent.Close> {
            lastClickedSlot = null
            lastClickTime = 0L
            lastClickTick = 0L
            clickDelay = 0
        }
    }

    private fun melodyTick() {
        if (! autoMelody.value) return
        if (melodyFcDelay.value && checkFcDelay()) return
        val handler = currentHandler ?: return
        if (handler !is MelodyTerminal) return
        if (System.currentTimeMillis() - lastClickTime < 250) return

        val current = MelodyTerminal.current ?: return
        val correct = MelodyTerminal.correct ?: return
        val buttonRow = MelodyTerminal.buttonRow ?: return
        if (current != correct) return
        // fork: triggerbot only clicks while the mouse is on the correct button
        if (triggerbot && hoveredMelodyRow() != buttonRow) return

        val actualSlot = buttonRow * 9 + 16
        val screen = simScreen
        if (screen == null && lastClickedSlot == actualSlot) return
        if (screen == null && ClickLimit.blocks()) return /// fork: Click Limit would drop it; do not mark it clicked

        clickSlot(actualSlot)
        lastClickTime = System.currentTimeMillis()
        lastClickedSlot = actualSlot

        // fork: a triggered click only skips rows when asked to
        if (triggerbot && ! triggerbotSkip.value) return
        if (buttonRow == 2) return
        if (! melodySkip.value) return
        if (! melodySkipFirstRow.value && buttonRow == 0 && current != 4) return
        if (! (melodySkipMode.value == 1 || (melodySkipMode.value == 0 && (current == 0 || current == 4)))) return

        val windowId = TerminalListener.lastWindowId
        val check = {
            if (screen != null) mc.gui.screen() === screen
            else TerminalListener.inTerm && TerminalListener.currentHandler is MelodyTerminal && windowId == TerminalListener.lastWindowId
        }
        if (buttonRow < 3) ThreadUtils.scheduledTask(1) { if (check()) clickSlot(actualSlot + 9) }
        if (buttonRow < 2) ThreadUtils.scheduledTask(2) { if (check()) clickSlot(actualSlot + 18) }
    }

    /** fork: The Melody button row under the mouse, read from whichever GUI is actually drawn so a stale value never fires. */
    private fun hoveredMelodyRow(): Int? {
        if (simScreen != null) return MelodyTerminal.hoveredButton
        if (TerminalSolver.enabled && with(TerminalSolver) { MelodyTerminal.enabled() }) return MelodyTerminal.hoveredButton
        val slot = (mc.gui.screen() as? IAbstractContainerScreen)?.hoveredSlot?.index ?: return null
        return MelodyTerminal.claySlots.indexOf(slot).takeIf { it != - 1 }
    }

    private fun autoTick() {
        val handler = currentHandler ?: return
        if (handler is MelodyTerminal) return
        if (! handler.enabled()) return
        if (handler.solution.isEmpty()) return
        if (checkFcDelay()) return
        if (offtick.value && simScreen == null && lastClickTick == DungeonListener.currentTime) return
        if (System.currentTimeMillis() - lastClickTime < clickDelay) return
        // fork: Click Limit would drop this click in send(); predicting it first would lose it for good
        if (ClickLimit.blocks()) return

        lastClickTime = System.currentTimeMillis()
        lastClickTick = DungeonListener.currentTime
        clickDelay = autoDelay.random()

        handler.autoClick()
    }

    private fun Terminal.autoClick() {
        val rawClick = if (this == NumberTerminal) solution.first()
        else when (clickOrder.value) {
            1 -> solution.random()
            2 -> HumanClickOrder.getBestClick(this)
            3 -> HumanClickOrder.getWorstClick(this)
            else -> solution.first()
        }

        if (lastClickedSlot == rawClick.slotId && this !is RubixTerminal) return

        val finalClick = if (this is RubixTerminal) getClickForSlot(rawClick.slotId) !! else rawClick

        lastClickedSlot = finalClick.slotId
        predict(finalClick)
        finalClick.click()
    }

    private fun Terminal.enabled() = when (this) {
        is NumberTerminal -> autoNumbers.value
        is ColorsTerminal -> autoColors.value
        is MelodyTerminal -> autoMelody.value
        is RubixTerminal -> autoRubix.value
        is RedGreenTerminal -> autoRedGreen.value
        is StartWithTerminal -> autoStartWith.value
    }

    private val simScreen get() = mc.gui.screen() as? TerminalSimScreen
    private val currentHandler get() = simScreen?.terminal ?: TerminalListener.currentHandler

    private fun checkFcDelay() = simScreen?.isFirstClickDelay() ?: TerminalListener.checkFcDelay()
    private fun TerminalClick.click() = simScreen?.click(this) ?: send()
    private fun clickSlot(slot: Int) = TerminalClick(slot).click()
}
//#endif

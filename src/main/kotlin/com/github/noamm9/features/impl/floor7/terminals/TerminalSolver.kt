package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.NoammAddons
import com.github.noamm9.commands.CommandBuilder
import com.github.noamm9.commands.NaCommand
import com.github.noamm9.config.types.*
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuApproach
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuCursor
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuDigits
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuDigitsWidth
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuHitCircle
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuJudgement
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuLighting
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuTrail
import com.github.noamm9.features.impl.floor7.terminals.OsuSkin.osuTrailSize
import com.github.noamm9.features.impl.floor7.terminals.impl.*
import com.github.noamm9.features.impl.floor7.terminals.sim.*
import com.github.noamm9.init.types.ICommandProvider
import com.github.noamm9.init.types.ICustomMenu
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.utils.*
import com.github.noamm9.utils.ColorUtils.isVisible
import com.github.noamm9.utils.ColorUtils.withAlpha
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.enums.TerminalSection
import com.github.noamm9.utils.render.Render2D.drawBorder
import com.github.noamm9.utils.render.Render2D.drawCapsule
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.render.Render2D.drawFloatingRect
import com.github.noamm9.utils.render.Render2D.drawRainbowBorder
import com.github.noamm9.utils.render.Render2D.drawRect
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.item.ItemStack
import org.lwjgl.glfw.GLFW
import java.awt.Color
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

object TerminalSolver: Feature("Renders solutions for Floor 7 terminals."), ICustomMenu, ICommandProvider {
    private val redGreenTerm by ToggleSetting("Red-Green", true).section("Toggles")
    private val colorsTerm by ToggleSetting("Colors", true)
    private val startsWithTerm by ToggleSetting("Start-With", true)
    private val rubixTerm by ToggleSetting("Rubix", true)
    private val numbersTerm by ToggleSetting("Numbers", true)
    private val melodyTerm by ToggleSetting("Melody", true)

    init {
        configSettings.add(ButtonSetting("Terminal Simulator") {
            mc.execute { mc.gui.screen()?.onClose() }
            GuiUtils.setScreen(TerminalSimSelectorScreen())
        }.withDescription("Opens the Terminal Simulator. can also be open via /na termsim"))
    }

    val simAutoNext by ToggleSetting("Simulator Auto Next").hidden()
    /// fork: ported from Engineer Client's Simulator Worst RNG (simulator only, never touches a real terminal)
    val simWorstRng by ToggleSetting("Simulator Worst RNG", false).withDescription("Terminal Simulator only: deals the worst realistic boards (all panes off, balanced Rubix, zig-zag Numbers, spread Select All / Starts With, longest Melody target).")

    private val soundsEnabled by ToggleSetting("Terminal Sounds", true).section("Sounds")
    private val clickSound = createSoundSettings("Click Sound", SoundEvents.NOTE_BLOCK_PLING.value()) { soundsEnabled.value }
    /// fork: osu!'s classic normal-hitnormal (ppy/osu-resources, CC BY-NC 4.0), local playback only like the Click Sound
    private val osuHitsound by ToggleSetting("Osu! Hitsound", true).withDescription("With Slot Style Osu!, play osu!'s hit sound instead of the Click Sound.").showIf { soundsEnabled.value }
    private val osuHitsoundVolume by SliderSetting("Osu! Hitsound Volume", 0.6f, 0f, 1f, 0.05f).showIf { soundsEnabled.value && osuHitsound.value }
    private val osuHitSoundEvent = SoundEvent.createVariableRangeEvent(Identifier.fromNamespaceAndPath(NoammAddons.MOD_ID, "osu_hit"))
    private val completionSound = createSoundSettings("Completion Sound", SoundEvents.NOTE_BLOCK_HARP.value(), "Completion ") { soundsEnabled.value } // fork: was "Sound" + a second "Volume"/"Pitch"

    private val scale by SliderSetting("Custom Menu's Scale", 1f, 0.1f, 2f, 0.01f).section("Settings - UI")
    /// fork: puts the cursor in the middle of the screen whenever a terminal opens.
    val centerCursor by ToggleSetting("Center Cursor", true).withDescription("Moves your cursor to the middle of the screen when a terminal opens.")
    /// fork: ported from Engineer Client's Open GUI Instantly; see InstantGui.
    val instantGui by ToggleSetting("Open GUI Instantly", false).withDescription("A blank screen as soon as you click a terminal, so your mouse is free before Hypixel's window arrives; the slots fill in when it does.")
    /// fork: Engineer Client's Open GUI Instantly "Style": which terminal's grid the blank screen is drawn with
    private val blankNames = listOf("Red-Green", "Colors", "Start-With", "Rubix", "Numbers", "Melody")
    private val blankGrids = listOf(5 to 3, 7 to 4, 7 to 3, 3 to 3, 5 to 2, 6 to 3)
    private val blankSize by DropdownSetting("Blank Screen Size", 1, blankNames).withDescription("Which terminal's size the Open GUI Instantly screen takes.").showIf { instantGui.value }
    private val slotGap by SliderSetting("Slot Gap", 0f, 0f, 8f, 0.5f, "px")
    private val padding by SliderSetting("Padding", 2f, 0f, 12f, 0.5f, "px")
    private val slotStyle by DropdownSetting("Slot Style", 0, listOf("Rect", "Bordered-Rect", "Button", "Osu!"))
    val osuStyle get() = slotStyle.value == 3

    /// fork: which osu! skin the Osu! slot style draws; its assets live in textures/gui/osu/<skin>/
    private val osuSkin by DropdownSetting("Osu! Skin", 0, OsuSkin.names).showIf { slotStyle.value == 3 }
    private val osuRingDelay by SliderSetting("Osu! Ring Delay", 40, - 100, 150, 5, "ms").withDescription("Melody: how long after the predicted moment the approach ring closes on the button. Raise it if the ring seems to hit early.").showIf { slotStyle.value == 3 }
    /// fork: osu! tints a hit circle with the combo colour; off draws the skin's own (white) circles, which loses the solver's colours
    private val osuTint by ToggleSetting("Osu! Tint Circles", true).withDescription("Colour the osu! circles with the solver colours. Off draws the skin's own circles.").showIf { slotStyle.value == 3 }
    val fcDelay by RangeSliderSetting("First Click delay", 350 to 350, 0, 400, 5, "ms").withDescription("The delay for how long a terminal will block clicks when you open it").jsonName("FCD-Random")
    val maxCps by SliderSetting("Max CPS", 15, 1, 20, 1, " CPS").withDescription("How many drop button presses should register in a second")
    /// fork: ported from Engineer Client's Click Limit; see ClickLimit.
    val clickLimit by ToggleSetting("Click Limit", false).withDescription("Hypixel takes 5 terminal clicks per 10 server ticks; a click it would drop isn't sent.")
    val heldClickDelay by SliderSetting("Held Click Delay", 90, 50, 250, 5, "ms").withDescription("Minimum time between clicks while holding the drop key or right click. Raise it if the server sometimes doesn't count a click; Max CPS still applies if it is slower.")
    val holdRightClick by ToggleSetting("Hold Right Click", false).withDescription("Holding right click clicks the terminal at Max CPS, like holding the drop key")
    private val backgroundColor by ColorSetting("Background Color", Color(0, 0, 0, 100))
    private val borderColor by ColorSetting("Border Color", Color(255, 255, 255))
    private val rainbowBorder by ToggleSetting("Rainbow Border").withDescription("Animate a rainbow gradient around the terminal menu. Opacity follows Border Color.")
    private val rainbowBorderSpeed by SliderSetting("Rainbow Border Speed", 1.0, 0.1, 3.0, 0.1).showIf { rainbowBorder.value }
    private val titleColor by ColorSetting("Title Text Color", Color.WHITE)
    private val overlayTextColor by ColorSetting("Overlay Text Color", Color.WHITE)
    private val solutionColor by ColorSetting("Solution Color", Color(0, 255, 0, 130))

    val positiveColor by ColorSetting("Rubix: Positive (+)", Color(0, 114, 255, 130)).section("Rubix").showIf { rubixTerm.value }
    val negativeColor by ColorSetting("Rubix: Negative (-)", Color(205, 0, 0, 130)).showIf { rubixTerm.value }

    val showNumbers by ToggleSetting("Show Numbers").section("Numbers").showIf { numbersTerm.value }
    val firstColor by ColorSetting("1st Click Color", Color(0, 255, 0, 130)).showIf { numbersTerm.value }
    val secondColor by ColorSetting("2nd Click Color", Color(255, 255, 120, 130)).showIf { numbersTerm.value }
    val thirdColor by ColorSetting("3rd Click Color", Color(200, 0, 0, 130)).showIf { numbersTerm.value }

    val columnColor by ColorSetting("Melody: Column", Color(255, 0, 255, 130)).section("Melody").showIf { melodyTerm.value }
    val indicatorColor by ColorSetting("Melody: Indicator", Color(255, 116, 0, 130)).showIf { melodyTerm.value }
    val wrongColor by ColorSetting("Melody: Wrong", Color(255, 0, 0, 130)).showIf { melodyTerm.value }

    /// fork: ported from Engineer Client's Research-Backed Speed Aids; see TermSpeedAids. Drawing and sound only, all off, real terminals and the simulator.
    val researchPathLines by ToggleSetting("Next-Target Path Lines", false).withDescription("Thin lines linking your next clicks (1, 2, 3 in Numbers; the shortest mouse path elsewhere), so you don't pause to hunt for the next square.").section("Research Aids")
    val pathLineColor by ColorSetting("Path: Next Line Color", Color(255, 255, 255, 230)).showIf { researchPathLines.value }
    val pathLineColor2 by ColorSetting("Path: Second Line Color", Color(255, 255, 255, 120)).showIf { researchPathLines.value }
    val pathLineWidth by SliderSetting("Path: Line Thickness", 1.8f, 0.5f, 5f, 0.1f).withDescription("Width of the next line; the second is two thirds of it.").showIf { researchPathLines.value }
    val researchNextPopOut by ToggleSetting("Highlight Next Target Only", false).withDescription("Keeps the next click bright and dims the later targets (Red-Green, Colors, Start-With, Rubix), so picking one of many equal squares is a reflex, not a choice.")
    /// fork: EC's On Numbers, the same pop-out on Numbers' three panes
    val popOutNumbers by ToggleSetting("On Numbers", false).withDescription("Also in Numbers: the next number stays bright and the rest dim.").showIf { researchNextPopOut.value }
    val researchHoverOutline by ToggleSetting("Hover Confirmation Outline", false).withDescription("A crisp border around the clickable slot the cursor is in (Melody: the hovered button).")
    val hoverOutlineColor by ColorSetting("Hover Outline Color", Color.WHITE).showIf { researchHoverOutline.value }
    val researchMelodyMetronome by ToggleSetting("Melody Countdown Metronome", false).withDescription("Rising ticks as Melody's pane is 2 and 1 steps from the column, and a pling on it, synced to its step rhythm.")
    val researchMelodyApproach by ToggleSetting("Melody Button Approach Bar", false).withDescription("A bar filling inside the active Melody button as the pane nears the column, bright on the hit step.")
    val researchContrastNumbers by ToggleSetting("High-Contrast Numbers Colors", false).withDescription("Draws Numbers' three panes in distinct high-contrast colors (yellow, cyan, soft blue) with dark digits where they read better, instead of the three click colors.")
    val threeNumberColors by ToggleSetting("Contrast: Own 3 Colors", false).withDescription("Use the three colors below, further apart, instead of the fixed palette.").showIf { researchContrastNumbers.value }
    val contrast1 by ColorSetting("Contrast 1", Color(0xFF, 0xFF, 0x33), false).withDescription("The next pane.").showIf { researchContrastNumbers.value && threeNumberColors.value }
    val contrast2 by ColorSetting("Contrast 2", Color(0x00, 0xBB, 0x99), false).withDescription("The one after.").showIf { researchContrastNumbers.value && threeNumberColors.value }
    val contrast3 by ColorSetting("Contrast 3", Color(0x99, 0x66, 0xFF), false).withDescription("Third.").showIf { researchContrastNumbers.value && threeNumberColors.value }
    val researchRubixSymbols by ToggleSetting("Rubix Direction Symbols (+/-)", false).withDescription("A + sign and a green left edge on a left-click tile, a red right edge on a right-click (-) tile.")
    val researchRisingPitch by ToggleSetting("Rising Progress Click Pitch", false).withDescription("Raises a pitch on every click as the terminal nears done, with a chime at one click left (Melody excluded). Plays in addition to the click sound.")
    val researchBgDim by ToggleSetting("Dim Background Behind Terminal", false).withDescription("Darkens the world behind the open terminal.")

    private val p3sim get() = mc.connection?.serverData?.ip?.contains("p3sim", ignoreCase = true) == true
    private var lastDropTime = System.currentTimeMillis()
    /// fork: terminals are pingless, so the gap between held clicks is not your ping: it is Max CPS's, or Held Click Delay when
    /// that is longer. A floor of a couple of server ticks keeps two clicks from landing in one tick, which the server counts once.
    private fun repeatGapMs() = maxOf(1000 / maxCps.value, heldClickDelay.value.toInt())
    private var rightHeldInTerm = false // fork: the hold only counts if the press landed in this terminal (the click that opened it must not repeat)
    private var cancelSound = false

    private var cachedMinCol: Int? = null
    private var cachedMinRow: Int? = null
    private var hoveredSlot: Int? = null

    /// fork: "Osu!" slot style. Draw-only state in fixed arrays so a frame allocates nothing; it never feeds hoveredSlot or a click.
    /// A click is judged by how soon it follows the previous one (a terminal has no timing windows of its own): a click on a
    /// wrong slot is a miss. Score and combo are osu!'s classic formula and are display only.
    private const val OSU_HIT_MS = 380L
    private const val OSU_HITS = 8
    private const val OSU_300_MS = 400L
    private const val OSU_100_MS = 800L
    private const val OSU_COMBO_POP_MS = 220L
    private const val OSU_TRAIL = 48
    private const val OSU_TRAIL_MS = 260L
    private const val OSU_TRAIL_STEP = 1.2f
    private val osuHitSlot = IntArray(OSU_HITS) { - 1 }
    private val osuHitKind = IntArray(OSU_HITS)
    private val osuHitAt = LongArray(OSU_HITS)
    private var osuHitHead = 0
    private val osuTrailX = FloatArray(OSU_TRAIL)
    private val osuTrailY = FloatArray(OSU_TRAIL)
    private val osuTrailAt = LongArray(OSU_TRAIL)
    private var osuTrailHead = 0
    private var osuTrailLastX = 0f
    private var osuTrailLastY = 0f
    private var osuTrailHasLast = false
    private var osuScore = 0
    private var osuCombo = 0
    private var osuLastHitAt = 0L
    private var osuComboHitAt = 0L
    // Melody's approach ring: the indicator only moves a whole column per server update, so the ring is drawn where the
    // indicator is about to be: from the column it is on toward the next one (the direction it last moved), at the
    // measured step speed. It lands on the button exactly when the indicator reaches the right column, not a step later.
    private var osuRingDist = 0f
    private var osuRingPos = 0f
    private var osuRingFrameAt = 0L
    private var osuRingRow = -1
    private var osuRingRowAt = 0L
    private const val OSU_RING_FADE_MS = 150f
    private var osuRingLastCur = -1
    private var osuRingDir = 0
    private var osuRingChangeAt = 0L
    private var osuRingStepMs = 250f
    private var osuScoreText = "00000000"
    private var osuComboText = "0x"
    private val osuJudgements = arrayOf("hit0", "hit50", "hit100", "hit300")
    private val osuJudgementValue = intArrayOf(0, 50, 100, 300)

    override fun init() {
        register<TerminalEvent.Open> {
            resetLayout()
            rightHeldInTerm = false

            // (CenterCursorOnMenus already did it when the window opened; this is for it being off)
            val centeredAlready = System.currentTimeMillis() - com.github.noamm9.features.impl.general.CenterCursorOnMenus.lastCenteredAt < 2000
            if (centerCursor.value && ! centeredAlready && event.handler.enabled()) mc.execute {
                GLFW.glfwSetCursorPos(mc.window.handle(), mc.window.screenWidth / 2.0, mc.window.screenHeight / 2.0)
            }
            cancelSound = false
        }

        register<ScreenEvent.PreRender> {
            if (! TerminalListener.inTerm) return@register
            val handler = TerminalListener.currentHandler ?: return@register
            if (! handler.enabled()) return@register
            event.isCanceled = true

            // fork: hold right click to repeat clicks at Max CPS (PreRender fires every frame while the terminal is open)
            if (rightHeldInTerm) {
                if (! holdRightClick.value || GLFW.glfwGetMouseButton(mc.window.handle(), GLFW.GLFW_MOUSE_BUTTON_RIGHT) != GLFW.GLFW_PRESS) rightHeldInTerm = false
                else {
                    val now = System.currentTimeMillis()
                    if (now - lastDropTime >= repeatGapMs()) {
                        lastDropTime = now
                        handler.click()
                    }
                }
            }

            renderTerminal(event.context, handler, TerminalListener.currentItems)
        }

        register<ContainerEvent.MouseClick> {
            val handler = TerminalListener.currentHandler ?: return@register
            if (! handler.enabled()) return@register
            event.isCanceled = true
            if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                rightHeldInTerm = true
                lastDropTime = System.currentTimeMillis() // fork: the press itself is the first click
            }
            handler.click()
        }

        register<ContainerEvent.Keyboard> {
            val handler = TerminalListener.currentHandler ?: return@register
            if (! handler.enabled()) return@register
            if (event.key.equalsOneOf(KeyMappingHelper.getBoundKeyOf(mc.options.keyInventory).value, InputConstants.KEY_ESCAPE)) return@register
            event.isCanceled = true
            if (event.key != KeyMappingHelper.getBoundKeyOf(mc.options.keyDrop).value) return@register
            if (System.currentTimeMillis() - lastDropTime < repeatGapMs()) return@register
            lastDropTime = System.currentTimeMillis()

            handler.click()
        }

        register<MainThreadPacketReceivedEvent.Pre> {
            if (! soundsEnabled.value) return@register
            if (! TerminalListener.inTerm && ! cancelSound) return@register
            val packet = event.packet as? ClientboundSoundPacket ?: return@register
            if (p3sim) {
                if (packet.sound.value() != SoundEvents.EXPERIENCE_ORB_PICKUP) return@register
                if (packet.volume != 1f || packet.pitch != 1f) return@register
            }
            else {
                if (packet.sound.value() != SoundEvents.NOTE_BLOCK_PLING.value()) return@register
                if (packet.volume != 8f || packet.pitch != 4.047619f) return@register
            }

            if (cancelSound) cancelSound = false
            event.isCanceled = true
        }

        register<PacketEvent.Sent> {
            if (! soundsEnabled.value) return@register
            if (! TerminalListener.inTerm) return@register
            if (event.packet !is ServerboundContainerClickPacket) return@register
            playClickSound()
        }

        register<DungeonEvent.TerminalStageEvent.Task> {
            if (! soundsEnabled.value) return@register
            if (event.task != TerminalSection.Task.TERMINAL) return@register
            if (event.player != DungeonListener.thePlayer) return@register
            cancelSound = true
            playCompSound()
        }
    }

    fun renderTerminal(ctx: GuiGraphicsExtractor, handler: Terminal, items: Map<Int, ItemStack>) {
        Resolution.push(ctx)
        // fork: a throw while drawing (an unstable solution list, a draw call) must not leave Resolution and the pose pushed
        var posePushed = false
        try {
            TermSpeedAids.drawBackgroundDim(ctx) /// fork: Research Aids' Dim Background Behind Terminal

        val uiScale = 3f * scale.value
        val screenWidth = Resolution.width / uiScale
        val screenHeight = Resolution.height / uiScale
        val (gridWidth, gridHeight) = handler.gridSize
        val gap = slotGap.value
        val pad = padding.value
        val slotSize = 16f

        val width = gridWidth * slotSize + (gridWidth - 1) * gap
        val height = gridHeight * slotSize + (gridHeight - 1) * gap
        val offsetX = screenWidth / 2f - width / 2f
        val offsetY = screenHeight / 2f - height / 2f
        val mx = (Resolution.getMouseX() / uiScale) - offsetX
        val my = (Resolution.getMouseY() / uiScale) - offsetY

        ctx.pose().pushMatrix()
        posePushed = true
        ctx.pose().scale(uiScale, uiScale)
        ctx.pose().translate(offsetX, offsetY)

        if (titleColor.value.isVisible()) ctx.drawCenteredString(handler.displayName, width / 2f, - 15f - pad, color = titleColor.value, scale = 1.2f)
        if (backgroundColor.value.isVisible()) ctx.drawRect(- pad, - pad, width + pad * 2, height + pad * 2, backgroundColor.value)
        if (borderColor.value.isVisible()) {
            if (rainbowBorder.value) ctx.drawRainbowBorder(- pad, - pad, width + pad * 2, height + pad * 2, rainbowBorderSpeed.value, borderColor.value.alpha)
            else ctx.drawBorder(- pad, - pad, width + pad * 2, height + pad * 2, borderColor.value)
        }

        val solutionSlots = handler.solution.map { it.slotId }
        val minCol = cachedMinCol ?: if (solutionSlots.isEmpty()) 0 else solutionSlots.minOf { it % 9 }.also { cachedMinCol = it }
        val minRow = cachedMinRow ?: if (solutionSlots.isEmpty()) 0 else solutionSlots.minOf { it / 9 }.also { cachedMinRow = it }

        fun slotPos(slot: Int): Pair<Float, Float> {
            val col = slot % 9 - minCol
            val row = slot / 9 - minRow
            val x = col * (slotSize + gap)
            val y = row * (slotSize + gap)
            return x to y
        }

        hoveredSlot = run {
            // fork: was `mx > width && my > height`, which only rejected a cursor past BOTH
            // edges — clicking outside one edge still computed a slot index.
            if (mx < 0 || my < 0 || mx > width || my > height) return@run null

            val cell = slotSize + gap
            val col = (mx / cell).toInt() + minCol
            val row = (my / cell).toInt() + minRow

            return@run row * 9 + col
        }

        val primary = TermSpeedAids.primary(handler, hoveredSlot) /// fork: Research Aids, the one slot kept bright
        handler.solution.forEachIndexed { index, click ->
            val slot = click.slotId
            val (slotX, slotY) = slotPos(slot)

            TermSpeedAids.dimming = primary >= 0 && slot != primary
            try { handler.renderSlot(ctx, slotX, slotY, index, click, solutionColor.value) }
            finally { TermSpeedAids.dimming = false } /// fork: a throw must not leave the dim flag set for Melody's draws

            val item = items[slot]
            if (item != null && "terminal" in NoammAddons.debugFlags) {
                ctx.item(item, slotX.toInt(), slotY.toInt())
                ctx.itemDecorations(mc.font, item, slotX.toInt(), slotY.toInt())
            }
        }

        handler.render(ctx, solutionColor.value, ::slotPos, mx, my, ::hoveredSlot)
        TermSpeedAids.draw(ctx, handler, ::slotPos, hoveredSlot) /// fork: Research Aids (path lines, hover outline, Melody approach bar)
        drawOsuOverlay(ctx, handler, ::slotPos, mx, my, width, height, pad)

        } finally {
            if (posePushed) ctx.pose().popMatrix()
            Resolution.pop(ctx)
        }
    }


    fun spanFor(count: Int) = count * 16f + (count - 1) * slotGap.value

    /// fork: Open GUI Instantly's screen before Hypixel's window is in: the solver's own empty background and border, in Blank Screen Size's grid
    fun drawBlank(ctx: GuiGraphicsExtractor) {
        val (gridWidth, gridHeight) = blankGrids[blankSize.value.coerceIn(0, blankGrids.lastIndex)]
        Resolution.push(ctx)
        var posePushed = false
        try {
            TermSpeedAids.drawBackgroundDim(ctx) /// fork: Research Aids, so the dim does not blink off before Hypixel's window arrives
            val uiScale = 3f * scale.value
            val pad = padding.value
            val width = spanFor(gridWidth)
            val height = spanFor(gridHeight)
            ctx.pose().pushMatrix()
            posePushed = true
            ctx.pose().scale(uiScale, uiScale)
            ctx.pose().translate(Resolution.width / uiScale / 2f - width / 2f, Resolution.height / uiScale / 2f - height / 2f)
            if (backgroundColor.value.isVisible()) ctx.drawRect(- pad, - pad, width + pad * 2, height + pad * 2, backgroundColor.value)
            if (borderColor.value.isVisible()) {
                if (rainbowBorder.value) ctx.drawRainbowBorder(- pad, - pad, width + pad * 2, height + pad * 2, rainbowBorderSpeed.value, borderColor.value.alpha)
                else ctx.drawBorder(- pad, - pad, width + pad * 2, height + pad * 2, borderColor.value)
            }
        }
        finally {
            if (posePushed) ctx.pose().popMatrix()
            Resolution.pop(ctx)
        }
    }

    /// fork: Research Aids' Highlight Next Target Only dims through here; the old body is drawSlotRaw
    fun drawSlot(ctx: GuiGraphicsExtractor, x: Number, y: Number, color: Color, w: Number = 16, h: Number = 16) = drawSlotRaw(ctx, x, y, TermSpeedAids.tint(color), w, h)

    private fun drawSlotRaw(ctx: GuiGraphicsExtractor, x: Number, y: Number, color: Color, w: Number, h: Number) {
        when (slotStyle.value) {
            0 -> ctx.drawRect(x, y, w, h, color)
            1 -> {
                ctx.drawRect(x, y, w, h, color.withAlpha(40))
                ctx.drawBorder(x, y, w, h, color)
            }

            2 -> ctx.drawFloatingRect(x, y, w, h, color.darker())
            3 -> {
                val fx = x.toFloat()
                val fy = y.toFloat()
                val fw = w.toFloat()
                val fh = h.toFloat()
                // shortcut: only Melody's column is non-square and it is taller than wide; a wide slot would need a horizontal capsule
                if (fw == fh) ctx.osuHitCircle(osuSkin.value, fx + fw / 2f, fy + fh / 2f, fw / 2f, if (osuTint.value) color.withAlpha(255) else if (TermSpeedAids.dimming) Color(115, 115, 115) else Color.WHITE) /// fork: Highlight Next Target Only also dims an untinted skin circle
                else ctx.drawCapsule(fx, fy, fw, fh, color, Color.WHITE, 1.2f)
            }
        }
    }

    private fun resetOsu() {
        osuHitSlot.fill(- 1)
        osuHitAt.fill(0L)
        osuHitHead = 0
        osuTrailAt.fill(0L)
        osuTrailHasLast = false
        osuScore = 0
        osuCombo = 0
        osuLastHitAt = 0L
        osuComboHitAt = 0L
        osuRingRow = -1
        osuRingLastCur = -1
        osuRingChangeAt = 0L
        osuRingDir = 0
        osuMelodyHitRow = -1
        osuScoreText = "00000000"
        osuComboText = "0x"
    }

    private fun pushOsuJudgement(gridSlot: Int, kind: Int, now: Long) {
        osuHitSlot[osuHitHead] = gridSlot
        osuHitKind[osuHitHead] = kind
        osuHitAt[osuHitHead] = now
        osuHitHead = (osuHitHead + 1) % OSU_HITS
    }

    private fun setOsuCombo(combo: Int) {
        osuCombo = combo
        osuComboText = "${combo}x"
    }

    /// fork: a hit is a click, recorded when it happens. It used to be inferred from a slot leaving the solution, which
    /// drew the "300" a second time when Hypixel confirmed a click later than the click timeout.
    private fun noteOsuHit(gridSlot: Int) {
        val now = System.currentTimeMillis()
        val gap = if (osuLastHitAt == 0L) 0L else now - osuLastHitAt
        val kind = if (gap <= OSU_300_MS) 3 else if (gap <= OSU_100_MS) 2 else 1
        // osu! v1: value + value * (combo before this hit) / 25
        osuScore += osuJudgementValue[kind] * (1 + osuCombo / 25)
        osuScoreText = osuScore.toString().padStart(8, '0')
        setOsuCombo(osuCombo + 1)
        osuLastHitAt = now
        osuComboHitAt = now
        pushOsuJudgement(gridSlot, kind, now)
    }

    /// fork: a click on a slot that is not part of the solution breaks the combo, as a miss does in osu!
    private fun noteOsuMiss(gridSlot: Int) {
        setOsuCombo(0)
        pushOsuJudgement(gridSlot, 0, System.currentTimeMillis())
    }

    /** Approach rings, hit lighting, "300" bursts, combo and cursor trail. Reads solver state, writes none of it. */
    private fun drawOsuOverlay(ctx: GuiGraphicsExtractor, handler: Terminal, slotPos: (Int) -> Pair<Float, Float>, mx: Float, my: Float, width: Float, height: Float, pad: Float) {
        if (slotStyle.value != 3) return
        val now = System.currentTimeMillis()

        if (handler is MelodyTerminal) {
            val correct = handler.correct
            val current = handler.current
            val row = handler.buttonRow
            // the ring closes onto the button as the indicator reaches the right column
            if (correct != null && current != null && row != null) {
                val (x, y) = slotPos(handler.gridSize.first - 1 + row * 9)
                // a new button row: the indicator restarts, so nothing is known about its direction yet
                if (row != osuRingRow) {
                    osuRingRowAt = now
                    osuRingDir = 0
                    osuRingLastCur = current
                    osuRingChangeAt = now
                }
                if (current != osuRingLastCur) {
                    val sameRow = row == osuRingRow
                    // osuRingDir == 0 is the first move of a row: it is timed from when the row was drawn, not from a move
                    if (osuRingLastCur != - 1 && osuRingChangeAt != 0L && sameRow && osuRingDir != 0) osuRingStepMs = (now - osuRingChangeAt).let { gap -> if (gap in (osuRingStepMs * 0.4f).toLong() .. (osuRingStepMs * 2.5f).toLong()) osuRingStepMs * 0.75f + gap * 0.25f else osuRingStepMs }.coerceIn(60f, 600f)
                    osuRingDir = if (osuRingLastCur != - 1 && sameRow) (current - osuRingLastCur).coerceIn(- 1, 1) else 0
                    osuRingLastCur = current
                    osuRingChangeAt = now
                }
                // shortcut: the next column is guessed from the last move; the first step of a row and the ends of the row hold still
                val frac = ((now - osuRingChangeAt) / osuRingStepMs).coerceIn(0f, 1.6f)
                val pos = if (osuRingDir != 0 && current + osuRingDir in 0 until handler.gridSize.first - 1) (current + osuRingDir * frac).coerceIn(0f, (handler.gridSize.first - 2).toFloat()) else current.toFloat()
                // fork: the prediction jumps whenever a server update lands early or stalls when it lands late (network jitter),
                // so the ring is drawn from its own position: it moves at the step speed every frame and is pulled toward the
                // prediction (time-based, so frame rate does not matter); see the speed rule below.
                val dt = (now - osuRingFrameAt).coerceIn(0L, 100L).toFloat()
                osuRingFrameAt = now
                if (row != osuRingRow) osuRingPos = pos
                else {
                    val lastCol = (handler.gridSize.first - 2).toFloat()
                    // fork: constant-speed motion that a server update only speeds up or slows down (never reverses, never waits at a
                    // column): the ring was clamped to the segment between two columns and pulled to the prediction, so it stalled at the
                    // end of a step when an update was late and jumped when one was early, which read as stages
                    val behind = (pos - osuRingPos) * osuRingDir
                    osuRingPos = (osuRingPos + osuRingDir * dt / osuRingStepMs * (1f + 1.5f * behind).coerceIn(0.4f, 1.8f)).coerceIn(0f, lastCol)
                    if (osuRingDir == 0 || abs(pos - osuRingPos) > 1.5f) osuRingPos += (pos - osuRingPos) * (1f - exp(- dt / 80f))
                }
                // fork: the ring lands on the button exactly when the indicator is predicted to, which reads as early (the click still
                // has to reach the server); Osu! Ring Delay holds the ring back by that many ms of travel (negative = earlier)
                osuRingDist = abs(osuRingPos - osuRingDir * (osuRingDelay.value / osuRingStepMs) - correct)
                osuRingRow = row
                ctx.osuApproach(osuSkin.value, x + 8f, y + 8f, 7.6f + osuRingDist * 3f, Color.WHITE.withAlpha((200 * ((now - osuRingRowAt) / OSU_RING_FADE_MS).coerceIn(0f, 1f)).toInt()))
            }
        }

        // a click is the hit: osu!'s flash and judgement on the slot that was clicked
        for (i in osuHitSlot.indices) {
            val slot = osuHitSlot[i]
            if (slot < 0) continue
            val age = now - osuHitAt[i]
            if (age >= OSU_HIT_MS) {
                osuHitSlot[i] = - 1
                continue
            }
            val k = age / OSU_HIT_MS.toFloat()
            val (x, y) = slotPos(slot)
            val kind = osuHitKind[i]
            if (kind > 0) ctx.osuLighting(osuSkin.value, x + 8f, y + 8f, 8f, (200 * (1f - k)).toInt())
            ctx.osuJudgement(osuSkin.value, osuJudgements[kind], x + 8f, y + 8f, 10f * (0.9f + 0.2f * k), (255 * (1f - k)).toInt())
        }

        // combo bottom left, score bottom right (the title sits above the grid)
        ctx.osuDigits(osuSkin.value, "score", osuScoreText, width + pad, height + pad + 6f, 7f, 1f, 0.45f)
        // the combo pops on every hit: up fast, then back down, like osu!'s combo counter
        val pop = (now - osuComboHitAt) / OSU_COMBO_POP_MS.toFloat()
        val comboScale = if (osuComboHitAt == 0L || pop >= 1f) 1f else 1f + 0.45f * (if (pop < 0.2f) pop / 0.2f else 1f - (pop - 0.2f) / 0.8f)
        ctx.osuDigits(osuSkin.value, "score", osuComboText, - pad, height + pad + 6f, 7f * comboScale, 0f, 0.45f)

        // stamp the trail along the path since last frame so a fast move leaves a line, not dots; a jump (cursor centred) does not
        if (osuTrailHasLast) {
            val dx = mx - osuTrailLastX
            val dy = my - osuTrailLastY
            val dist = sqrt(dx * dx + dy * dy)
            if (dist > 60f) stampOsuTrail(mx, my, now)
            else if (dist >= OSU_TRAIL_STEP) {
                val n = (dist / OSU_TRAIL_STEP).toInt()
                val ux = osuTrailLastX
                val uy = osuTrailLastY
                for (step in 1..n) stampOsuTrail(ux + dx * step * OSU_TRAIL_STEP / dist, uy + dy * step * OSU_TRAIL_STEP / dist, now)
            }
        }
        else stampOsuTrail(mx, my, now)
        val trailSize = osuTrailSize(osuSkin.value)
        for (i in 0 until OSU_TRAIL) {
            val age = now - osuTrailAt[i]
            if (osuTrailAt[i] == 0L || age >= OSU_TRAIL_MS) continue
            val fade = 1f - age / OSU_TRAIL_MS.toFloat()
            ctx.osuTrail(osuSkin.value, osuTrailX[i], osuTrailY[i], trailSize * (0.5f + 0.5f * fade), (230 * fade).toInt())
        }
        ctx.osuCursor(osuSkin.value, mx, my)
    }

    private fun stampOsuTrail(x: Float, y: Float, now: Long) {
        osuTrailX[osuTrailHead] = x
        osuTrailY[osuTrailHead] = y
        osuTrailAt[osuTrailHead] = now
        osuTrailHead = (osuTrailHead + 1) % OSU_TRAIL
        osuTrailLastX = x
        osuTrailLastY = y
        osuTrailHasLast = true
    }

    fun drawCenteredText(ctx: GuiGraphicsExtractor, text: String, slotX: Number, slotY: Number, textColor: Color? = null) { // fork: textColor is Research Aids' dark digits
        val centerX = slotX.toFloat() + 8f
        // fork: osu! prints the number inside the circle in the skin's own digits
        // skins have no minus sprite, so a negative (Rubix) gets a drawn bar in front of the skin's digits instead of the font
        val negative = text.startsWith("-")
        val body = if (negative) text.substring(1) else text
        if (slotStyle.value == 3 && body.isNotEmpty() && body.all { it in '0'..'9' }) {
            val cy = slotY.toFloat() + 8f
            val bar = if (negative) 3.4f else 0f
            if (negative) {
                val left = centerX - (osuDigitsWidth(osuSkin.value, "default", body, 6.5f) + bar) / 2f
                ctx.drawRect(left, cy - 0.5f, 2.6f, 1f, Color.WHITE)
            }
            ctx.osuDigits(osuSkin.value, "default", body, centerX + bar / 2f, cy, 6.5f, 0.5f)
            return
        }
        val centerY = slotY.toFloat() + 8f - mc.font.lineHeight / 2
        ctx.drawCenteredString(text, centerX, centerY, color = textColor ?: overlayTextColor.value)
    }

    fun resetLayout() {
        cachedMinCol = null
        cachedMinRow = null
        hoveredSlot = null
        resetOsu()
        TermSpeedAids.reset()
    }

    /// fork: the osu! hitsound used to ride only the click packet, so a click that drew its hit but sent no packet (or whose
    /// packet event never reached this handler) was silent. It now also plays on the click itself; the packet path skips a
    /// click this already covered, and still covers clicks that never went through hoveredClick (AutoTerminal).
    private var osuSoundAt = 0L
    private var osuSoundPending = false
    private var osuMelodyHitRow = -1

    private fun playOsuHitsound() {
        if (! soundsEnabled.value || ! osuHitsound.value) return
        osuSoundAt = System.currentTimeMillis()
        osuSoundPending = true
        // fork: SoundUtils.playSound is mc.execute-wrapped inside, like USound's static play used to be
        SoundUtils.playSound(osuHitSoundEvent, osuHitsoundVolume.value, 1f)
    }

    fun playClickSound() {
        if (! soundsEnabled.value) return
        // one packet per click already sounded; a pending flag older than 500 ms belongs to a click that sent none
        if (slotStyle.value == 3 && osuHitsound.value) {
            if (osuSoundPending) {
                osuSoundPending = false
                if (System.currentTimeMillis() - osuSoundAt < 500L) return
            }
            SoundUtils.playSound(osuHitSoundEvent, osuHitsoundVolume.value, 1f)
        }
        else clickSound.invoke()
    }

    fun playCompSound() {
        if (soundsEnabled.value) completionSound.invoke()
    }

    fun Terminal.hoveredClick(): TerminalClick? {
        val slot = hoveredSlot ?: return null
        return getClickForSlot(slot)?.also(::predict)
    }

    /// fork: osu! feedback fires on the click itself, after the first-click delay has let it through (the real path and the sim
    /// both call this). A click off the solution is a miss; Melody's hover index is a button, not a grid slot, and its button
    /// only counts when the indicator is on the column.
    fun Terminal.osuClick(click: TerminalClick?) {
        TermSpeedAids.onClick(this, click) /// fork: Research Aids (Rising Progress Click Pitch, last click for the path); runs for every style
        if (slotStyle.value != 3) return
        if (this is MelodyTerminal) {
            val button = hoveredButton ?: return
            val gridSlot = button * 9 + gridSize.first - 1
            // buttonRow only advances on the server's slot update, so a second click in the round trip would score the same press twice
            if (click != null && button == buttonRow && current == correct) {
                if (osuMelodyHitRow == button) return
                osuMelodyHitRow = button
                noteOsuHit(gridSlot)
            }
            else noteOsuMiss(gridSlot)
        }
        else if (click != null) noteOsuHit(click.slotId)
        else hoveredSlot?.let { noteOsuMiss(it) }
        if (click != null) playOsuHitsound()
    }

    private fun Terminal.click() {
        if (TerminalListener.checkFcDelay()) return
        if (ClickLimit.blocks()) return
        val click = hoveredClick()
        // osuClick first: it arms osuSoundPending, so the packet's own click sound (PacketEvent.Sent fires inside send) skips its duplicate
        osuClick(click)
        click?.send()
    }

    // fork: kept public (upstream privatised it in the multiversion rework): AutoTerminal's triggerbot and
    // CenterCursorOnMenus read a terminal's enabled state from outside this object.
    fun Terminal.enabled() = when (this) {
        is NumberTerminal -> numbersTerm.value
        is ColorsTerminal -> colorsTerm.value
        is MelodyTerminal -> melodyTerm.value
        is RubixTerminal -> rubixTerm.value
        is RedGreenTerminal -> redGreenTerm.value
        is StartWithTerminal -> startsWithTerm.value
    }

    override fun isActive() = TerminalListener.inTerm
    override fun CommandBuilder.command() {
        setName(*NaCommand.names)
        requires("enable $name feature first") { enabled }
        literal("termsim") {
            description("Opens the terminal simulator")
            runs { GuiUtils.setScreen(TerminalSimSelectorScreen()) }

            argument("terminal", StringArgumentType.word()) {
                suggests { SimTerminal.all.map(SimTerminal::name) + "random" }
                runs { ctx ->
                    val name = StringArgumentType.getString(ctx, "terminal")
                    val sim = if (name.equals("random", ignoreCase = true)) SimTerminal.all.random()
                    else SimTerminal.fromName(name) ?: return@runs ChatUtils.modMessage("§cUnknown terminal")
                    GuiUtils.setScreen(TerminalSimScreen(sim))
                }
            }
        }
    }
}

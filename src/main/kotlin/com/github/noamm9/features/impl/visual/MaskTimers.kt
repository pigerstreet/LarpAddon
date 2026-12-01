package com.github.noamm9.features.impl.visual

import com.github.noamm9.NoammAddons
import com.github.noamm9.config.types.DropdownSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ChatUtils.removeFormatting
import com.github.noamm9.utils.NumbersUtils.toFixed
import com.github.noamm9.utils.PetUtils
import com.github.noamm9.utils.items.ItemUtils.lore
import com.github.noamm9.utils.items.ItemUtils.skyblockId
import com.github.noamm9.utils.location.LocationUtils
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.render.Render2D.drawString
import com.github.noamm9.ui.hud.AlertStyle
import com.github.noamm9.ui.hud.HudElement
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.utils.render.RenderHelper.width
import net.minecraft.world.entity.EquipmentSlot
import java.awt.Color
import kotlin.math.roundToInt

object MaskTimers: Feature("Mask Cooldown Timers, Invulnerability Timers, and more") {
    private val onlyInDungeon by ToggleSetting("Dungeons Only").withDescription("enables this feature only while in a dungeon")
    private val maskTimerStyle by DropdownSetting("Style", 0, listOf("Default", "Zyryon"))
    private val alwaysShow by ToggleSetting("Always Show").withDescription("Shows the timer even if the mask is not on cooldown")

    private val invulnerabilityTimers by ToggleSetting("Invulnerability Timers").withDescription("Shows the invulnerability time of the mask")
    private val procNotification by ToggleSetting("Proc Notification").withDescription("Shows a title on screen when a mask has been used")
    private val readyNotification by ToggleSetting("Ready Notification").withDescription("Shows a title on screen when a mask cooldown is over")
    private val partyChatOnPop by ToggleSetting("Proc Message").withDescription("Sends a party message when a mask procs")

    private val loreCdRegex = Regex("^Cooldown: ([\\d.]+)s$")

    /// fork: the proc, ready and invulnerability notices are HUD elements so they can be moved in the HUD editor
    private var procText = ""
    private var procUntil = 0L
    private var readyText = ""
    private var readyUntil = 0L

    private lateinit var procHud: HudElement

    private fun showProc(text: String) {
        procText = text
        procUntil = System.currentTimeMillis() + AlertStyle.DURATION_MS
    }

    /** For `/na masktest`: shows the proc notice exactly as a real proc would, so it can be compared with the HUD editor. */
    fun testProc() {
        showProc("Bonzo")
        NoammAddons.logger.info("[MaskProc] shown hudScale=${procHud.scale} resolutionScale=${Resolution.scale} x=${procHud.x} y=${procHud.y}")
    }

    private fun showReady(text: String) {
        readyText = text
        readyUntil = System.currentTimeMillis() + AlertStyle.DURATION_MS
    }

    private fun activeInvulnerability() = Mask.entries.maxByOrNull { it.invulnLeft }?.takeIf { it.invulnLeft > 0 }

    override fun init() {
        procHud = hudElement(
            name = "Mask Proc Notification",
            enabled = { procNotification.value },
            shouldDraw = { System.currentTimeMillis() < procUntil },
            centered = { true }
        ) { ctx, example ->
            val text = if (example) "Bonzo" else procText
            ctx.drawCenteredString(text, 0, 0, if (example) Color.WHITE else AlertStyle.color(procUntil))
            text.width().toFloat() to 9f
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height / 2f + AlertStyle.TITLE_Y_OFFSET
            scale = AlertStyle.DEFAULT_SCALE
        }

        hudElement(
            name = "Mask Ready Notification",
            enabled = { readyNotification.value },
            shouldDraw = { System.currentTimeMillis() < readyUntil },
            centered = { true }
        ) { ctx, example ->
            val text = if (example) "&9Bonzo is Ready!" else readyText
            ctx.drawCenteredString(text, 0, 0, if (example) Color.WHITE else AlertStyle.color(readyUntil))
            text.width().toFloat() to 9f
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height / 2f + 10f
            scale = AlertStyle.DEFAULT_SCALE
        }

        hudElement(
            name = "Mask Invulnerability Timer",
            enabled = { invulnerabilityTimers.value },
            shouldDraw = { activeInvulnerability() != null },
            centered = { true }
        ) { ctx, example ->
            val active = activeInvulnerability()
            val text = if (example || active == null) "&9Bonzo: &a3.0" else {
                val color = if (active.invulnLeft < 20) "&c" else "&a"
                "${active.color}${active.displayName}: $color${(active.invulnLeft / 20.0).toFixed(1)}"
            }
            ctx.drawCenteredString(text, 0, 0)
            text.width().toFloat() to 9f
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height / 3f
            scale = 1.5f
        }

        hudElement(
            "Mask Timers",
            shouldDraw = { LocationUtils.inSkyblock }
        ) { context, example ->
            if (onlyInDungeon.value && ! LocationUtils.inDungeon && ! example) return@hudElement 0f to 0f

            var maxWidth = 0
            var yOffset = 0

            Mask.entries.forEach { mask ->
                val cd = if (example) mask.cooldownTicks / 2 else mask.cdLeft
                if (cd <= 0 && ! example && ! alwaysShow.value) return@forEach

                val text = if (maskTimerStyle.value == 0) {
                    // fork: cooldownTicks is ticks, so the editor preview divides by 20 like the live path - it was /40
                    // and showed half the timer the game would show
                    val time = if (example) mask.cooldownTicks / 20f else cd / 20f
                    if (time > 0) "${mask.color}${mask.displayName} ${mask.suffix}: &a${time.toFixed(1)}"
                    else "${mask.color}${mask.displayName} ${mask.suffix}: &aREADY"
                }
                else {
                    val arrow = if (mask.isWorn || example) "&a>" else "&c>"
                    if (cd > 0) "${mask.color}${mask.displayName} $arrow &e${(cd / 20.0).toFixed(2)}"
                    else "${mask.color}${mask.displayName} $arrow &aReady"
                }

                context.drawString(text, 0, yOffset)
                maxWidth = maxOf(maxWidth, text.width())
                yOffset += 10
            }

            maxWidth to yOffset
        }

        register<TickEvent.Server> {
            if (! LocationUtils.inSkyblock) return@register
            val inDungeon = LocationUtils.inDungeon

            Mask.entries.forEach { mask ->
                if (maskTimerStyle.value == 1) {
                    mask.isWorn = mask.checkWorn()
                }

                if (mask.invulnLeft > 0) mask.invulnLeft --

                if (mask.cdLeft > 0) {
                    mask.cdLeft --
                    mask.notifiedReady = false
                }
                else if (! mask.notifiedReady) {
                    mask.notifiedReady = true
                    if (readyNotification.value && (! onlyInDungeon.value || inDungeon)) {
                        showReady("${mask.color}${mask.displayName} is Ready!")
                    }
                }
            }
        }

        register<ChatMessageEvent> {
            if (! LocationUtils.inSkyblock || (onlyInDungeon.value && ! LocationUtils.inDungeon)) return@register
            val msg = event.unformattedText
            Mask.entries.forEach { mask ->
                if (! mask.regex.matches(msg)) return@forEach

                mask.cdLeft = if (mask == Mask.BONZO) player.getItemBySlot(EquipmentSlot.HEAD).lore.firstNotNullOfOrNull { line ->
                    loreCdRegex.matchEntire(line.removeFormatting().trim())?.groupValues?.get(1)?.toDoubleOrNull()
                }?.let { (it * 20).roundToInt() } ?: mask.cooldownTicks
                else mask.cooldownTicks

                if (invulnerabilityTimers.value) mask.invulnLeft = mask.invulnTicks
                if (procNotification.value) showProc(mask.displayName)
                if (partyChatOnPop.value) ChatUtils.sendPartyMessage("Popped ${mask.displayName} ${mask.suffix}!")
            }
        }

        register<WorldChangeEvent> { Mask.entries.forEach(Mask::reset) }
    }

    private enum class Mask(
        val displayName: String,
        val suffix: String,
        val color: String,
        val cooldownTicks: Int,
        val invulnTicks: Int,
        val regex: Regex,
        val checkWorn: () -> Boolean
    ) {
        BONZO("Bonzo", "Mask", "&9", 180 * 20, 3 * 20, Regex("Your (?:.+ )?Bonzo's Mask saved your life!"), {
            "BONZO_MASK" in player.getItemBySlot(EquipmentSlot.HEAD).skyblockId
        }),
        SPIRIT("Spirit", "Mask", "&f", 30 * 20, 3 * 20, Regex("Second Wind Activated! Your Spirit Mask saved your life!"), {
            "SPIRIT_MASK" in player.getItemBySlot(EquipmentSlot.HEAD).skyblockId
        }),
        PHOENIX("Phoenix", "Pet", "&c", 60 * 20, 4 * 20, Regex("Your Phoenix Pet saved you from certain death!"), {
            PetUtils.currentPet?.name.toString().contains("Phoenix")
        });

        var cdLeft = 0
        var invulnLeft = 0
        var isWorn = false
        var notifiedReady = true

        fun reset() {
            cdLeft = 0
            invulnLeft = 0
            isWorn = false
            notifiedReady = true
        }
    }
}
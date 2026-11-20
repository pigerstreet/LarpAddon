package com.github.noamm9.features.impl.floor7

import com.github.noamm9.config.types.*
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.features.IFeatureWindow
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.utils.*
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.github.noamm9.utils.NumbersUtils.toFixed
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.enums.DungeonClass
import com.github.noamm9.utils.location.LocationUtils.F7Phase
import com.github.noamm9.utils.location.LocationUtils.dungeonFloorNumber
import com.github.noamm9.utils.location.LocationUtils.inBoss
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.render.Render2D.drawString
import com.github.noamm9.utils.render.RenderHelper.width
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.sounds.SoundEvents

object F7Titles: Feature(name = "F7 Titles", description = "Custom Titles for F7 boss fight."), IFeatureWindow {
    private val crystalTitles by ToggleSetting("Crystal Titles").section("Boss")
    private val witherTitles by ToggleSetting("Wither Titles")
    private val lightningTimer by ToggleSetting("Lightning Timer")

    private val terminalTitles by ToggleSetting("Terminal Titles").withDescription("Reformats terminal, device, lever, and gate subtitles during phase 3").section("Terminals")
    private val terminalTitleDuration by SliderSetting("Duration", 2.5, 0.5, 6, 0.5).withDescription("Duration of the terminal title in seconds").showIf { terminalTitles.value }
    private val terminalTitleFormat by TextInputSetting("Format", "{name} {type} &f({progress}&f)").withDescription("Replaces {name}, {class}, {type}, and {progress} with the player name, dungeon class, terminal type, and phase progress. &bSupports color codes").showIf { terminalTitles.value }
    private val terminalPhaseDone by ToggleSetting("Phase Done").withDescription("Renders Phase Done instead of the completed progress").showIf { terminalTitles.value }
    private val terminalGateTitles by ToggleSetting("Gate Titles").withDescription("Also reformats gate-related subtitles").showIf { terminalTitles.value }

    private val crystalRegex = Regex("^(\\d)/(\\d) Energy Crystals are now active!$")
    private val enragedRegex = Regex("^⚠ (\\w+) is enraged! ⚠$")
    private val terminalRegex = Regex("(.+) (?:activated|completed) a (terminal|device|lever)! \\((\\d)/(\\d)\\)")

    // fork: the terminal title is three sections so {progress} always sits at the centre; text before it is
    // right-aligned against it and text after it is left-aligned, whatever their lengths.
    private val terminalLeft = Title()
    private val terminalCenter = Title()
    private val terminalRight = Title()
    private val crystalTitle = Title()
    private val witherTitle = Title()
    private val lightningTitle = Title()
    private var lightningTicks = 0L

    private var maxorDead = false
    private var goldorDead = false
    private var necronDead = false
    private var goldorStart = false
    private var necronStart = false

    override fun init() {
        hudElement(
            "Crystal Titles",
            { crystalTitles.value },
            { crystalTitle.text.isNotBlank() },
            centered = { true }
        ) { ctx, example ->
            val text = if (example) "&3Crystal&r(${formatProgress(1, 2)})" else crystalTitle.text
            ctx.drawCenteredString(text, 0, 0)
            return@hudElement text.width() to 9f
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height * 0.51f
            scale = 1.5f
        }

        hudElement(
            "Wither Titles",
            { witherTitles.value },
            { witherTitle.text.isNotBlank() },
            centered = { true }
        ) { ctx, example ->
            val text = if (example) "&dMaxor Stunned!" else witherTitle.text
            ctx.drawCenteredString(text, 0, 0)
            return@hudElement text.width() to 9f
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height * 0.51f
            scale = 1.5f
        }

        hudElement(
            "Lightning Timer",
            { lightningTimer.value },
            { lightningTicks > 0L },
            centered = { true }
        ) { ctx, example ->
            val text = if (example) "&l&c5.4" else "&l&c${((lightningTicks - DungeonListener.currentTime) / 20.0).toFixed(1)}"
            ctx.drawCenteredString(text, 0, 0)
            return@hudElement text.width() to 9f
        } defaults {
            // fork: the lightning countdown lived inside the one "F7 Titles" element before the split, at its
            // position and scale: keep that, so the split moves nothing the owner had.
            x = Resolution.width / 2f
            y = Resolution.height * 0.51f
            scale = 1.5f
        }

        hudElement(
            "Lightning Ended",
            { lightningTimer.value },
            { lightningTitle.text.isNotBlank() },
            centered = { true }
        ) { ctx, example ->
            val text = if (example) "&aStorm's Lightning Ended!" else lightningTitle.text
            ctx.drawCenteredString(text, 0, 0)
            return@hudElement text.width() to 9f
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height * 0.51f
            scale = 1.5f
        }

        hudElement(
            "Terminal Titles",
            { terminalTitles.value },
            { terminalCenter.text.isNotBlank() || terminalLeft.text.isNotBlank() || terminalRight.text.isNotBlank() },
            centered = { true }
        ) { ctx, example ->
            val (left, center, right) = if (example) formatTerminalTitle(mc.user.name, "terminal", 6, 7)
            else Triple(terminalLeft.text, terminalCenter.text, terminalRight.text)
            val centerWidth = center.width()
            val leftWidth = left.width()
            val rightWidth = right.width()
            ctx.drawCenteredString(center, 0, 0)
            if (left.isNotBlank()) ctx.drawString(left, - centerWidth / 2f - leftWidth, 0)
            if (right.isNotBlank()) ctx.drawString(right, centerWidth / 2f, 0)
            return@hudElement (centerWidth + 2 * maxOf(leftWidth, rightWidth)) to 9f
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height * 0.45f
            scale = 1.5f
        }

        register<WorldChangeEvent> {
            maxorDead = false
            goldorDead = false
            necronDead = false
            goldorStart = false
            necronStart = false
            resetTitles()
        }

        register<TickEvent.Server> {
            if (lightningTicks <= 0L || DungeonListener.currentTime < lightningTicks) return@register
            lightningTicks = 0L
            if (! lightningTimer.value) return@register
            only(lightningTitle)
            lightningTitle.show("&aStorm's Lightning Ended!")
            SoundUtils.playSound(SoundEvents.NOTE_BLOCK_PLING, 0.25f, 1f)
        }

        register<ChatMessageEvent> {
            if (dungeonFloorNumber != 7 || ! inBoss || ! witherTitles.value) return@register
            when (event.unformattedText) {
                "[BOSS] Maxor: YOU TRICKED ME!", "[BOSS] Maxor: THAT BEAM! IT HURTS! IT HURTS!!" -> showTitle("&dMaxor Stunned!")
                "[BOSS] Storm: Oof", "[BOSS] Storm: Ouch, that hurt!" -> showTitle("&bStorm Crushed!")
                "[BOSS] Storm: I should have known that I stood no chance." -> showTitle("&bStorm Dead!")
                "[BOSS] Necron: ARGH!" -> necronStart = true
                "The Core entrance is opening!" -> goldorStart = true
            }
        }

        register<MainThreadPacketReceivedEvent.Pre> {
            if (dungeonFloorNumber != 7 || ! inBoss) return@register

            when (val packet = event.packet) {
                is ClientboundSetSubtitleTextPacket -> {
                    val text = packet.text.unformattedText
                    if (text.isBlank()) return@register

                    if (crystalTitles.value) {
                        if (text == "The Energy Laser is charging up!") {
                            event.isCanceled = true
                            return@register
                        }

                        crystalRegex.find(text)?.destructured?.let { (min, max) ->
                            val progress = formatProgress(min.toInt(), max.toInt())
                            only(crystalTitle)
                            crystalTitle.show("&3Crystal&r($progress)")
                            event.isCanceled = true
                            return@register
                        }
                    }

                    if (witherTitles.value) enragedRegex.find(text)?.destructured?.component1()?.let { boss ->
                        val color = when (boss) {
                            "Storm" -> "&b"
                            "Maxor" -> "&5"
                            else -> ""
                        }
                        showTitle("$color$text")
                        event.isCanceled = true
                    }

                    if (terminalTitles.value && F7Phase == 3 && handleTerminalTitle(text)) {
                        event.isCanceled = true
                    }
                }

                is ClientboundSetTitleTextPacket -> {
                    if (! lightningTimer.value) return@register
                    val text = packet.text.unformattedText.takeUnless(String::isBlank) ?: return@register
                    val number = text.toIntOrNull() ?: return@register
                    event.isCanceled = true

                    if (lightningTicks == 0L && (number == 4 || number == 6)) {
                        lightningTicks = DungeonListener.currentTime + (number * 1.35 * 20.0).toLong()
                        lightningTitle.clear()
                    }
                }
            }
        }

        register<BossBarUpdateEvent> {
            if (! witherTitles.value) return@register
            if (dungeonFloorNumber != 7 || ! inBoss) return@register
            if (event.progress > 0f) return@register
            val name = event.name.unformattedText
            val entry = DungeonListener.bossEntryTime?.ticks ?: return@register

            if (name.contains("Maxor") && ! maxorDead && DungeonListener.currentTime - entry > 120) {
                maxorDead = true
                showTitle("&dMaxor Dead!")
            }
            else if (name.contains("Goldor") && ! goldorDead && goldorStart) {
                goldorDead = true
                showTitle("&7Goldor Dead!")
            }
            else if (name.contains("Necron") && ! necronDead && necronStart) {
                necronDead = true
                showTitle("&cNecron Dead!!")
            }
        }
    }

    override fun onDisable() {
        super.onDisable()
        resetTitles()
    }

    private fun resetTitles() {
        crystalTitle.clear()
        witherTitle.clear()
        lightningTitle.clear()
        terminalLeft.clear()
        terminalCenter.clear()
        terminalRight.clear()
        lightningTicks = 0L
    }

    private fun handleTerminalTitle(title: String): Boolean {
        if (terminalGateTitles.value) when (title) {
            "The gate has been destroyed!" -> {
                showTerminalTitle(Triple("", "&cGate Destroyed!", ""))
                return true
            }

            "The gate will open in 5 seconds!" -> {
                showTerminalTitle(Triple("", "&c&lGATE!", ""))
                return true
            }
        }

        val (name, type, min, max) = terminalRegex.find(title)?.destructured ?: return false
        showTerminalTitle(formatTerminalTitle(name, type, min.toInt(), max.toInt()))
        return true
    }

    private fun showTerminalTitle(title: Triple<String, String, String>) {
        val ticks = terminalTitleDuration.value.toDouble() * 20
        only(terminalLeft, terminalCenter, terminalRight)
        terminalLeft.show(title.first, ticks)
        terminalCenter.show(title.second, ticks)
        terminalRight.show(title.third, ticks)
    }

    private fun formatTerminalTitle(name: String, type: String, min: Int, max: Int): Triple<String, String, String> {
        if (terminalPhaseDone.value && min == max) return Triple("", "&a&lPhase Done!", "")

        val formattedType = when (type) {
            "terminal" -> "&5Terminal"
            "device" -> "&bDevice"
            "lever" -> "&cLever"
            else -> ""
        }

        val clazz = DungeonListener.dungeonTeammates.find { it.name == name }?.clazz
        val classColor = clazz?.code ?: DungeonClass.Empty.code
        val formattedName = "$classColor$name&r"
        val formattedClass = clazz?.name?.let { "$classColor$it&r" } ?: "${DungeonClass.Empty.code}Unknown&r"
        val formattedProgress = "${ColorUtils.colorCodeByPercent(min, max)}$min&8/&a$max"

        fun String.fill() = replace("{name}", formattedName)
            .replace("{class}", formattedClass)
            .replace("{type}", formattedType)

        val format = terminalTitleFormat.value
        val split = format.indexOf("{progress}")
        // no {progress} in the format: nothing to anchor on, so the whole title is centred as before
        if (split == - 1) return Triple("", format.fill(), "")
        return Triple(
            format.substring(0, split).fill(),
            formattedProgress,
            format.substring(split + "{progress}".length).fill()
        )
    }

    /// fork: one F7 title at a time, as before upstream split them into separate elements: showing one hides the others, so
    /// "Maxor Dead!" replaces "2/2 Crystals" at once instead of drawing over it.
    private fun only(vararg keep: Title) {
        for (t in allTitles) if (keep.none { it === t }) t.clear()
    }

    private val allTitles by lazy { listOf(crystalTitle, witherTitle, lightningTitle, terminalLeft, terminalCenter, terminalRight) }

    private fun showTitle(subtitle: String) {
        only(witherTitle)
        witherTitle.show(subtitle)
        SoundUtils.playSound(SoundEvents.NOTE_BLOCK_PLING, 0.25f, 1f)
    }

    private fun formatProgress(current: Int, max: Int): String {
        val minColor = if (current == max) "&b" else "&c"
        return "$minColor$current&r/&r&b$max&r"
    }

    private class Title {
        var text = ""
            private set

        private var id = 0

        fun show(text: String, ticks: Number = 40) {
            this.text = text
            val cid = ++ id
            ThreadUtils.scheduledTask(ticks) { if (id == cid) this.text = "" }
        }

        fun clear() {
            text = ""
            id ++
        }
    }
}

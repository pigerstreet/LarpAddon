package com.github.noamm9.features.impl.floor7.devices

import com.github.noamm9.config.ConfigManager
import com.github.noamm9.config.types.*
import com.github.noamm9.event.EventBus
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.init.RemoteFeatures
import com.github.noamm9.ui.clickgui.components.*
import com.github.noamm9.ui.clickgui.components.settings.StatusLabel
import com.github.noamm9.ui.clickgui.components.settings.StatusLabels
import com.github.noamm9.utils.*
import com.github.noamm9.utils.MathUtils.add
import com.github.noamm9.utils.MathUtils.toVec
import com.github.noamm9.utils.NumbersUtils.toFixed
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.location.LocationUtils
import com.github.noamm9.ui.hud.AlertStyle
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.render.Render2D.drawString
import com.github.noamm9.utils.render.RenderHelper.width
import com.github.noamm9.utils.render.world.Render3D.renderBoxBounds
import com.github.noamm9.utils.render.world.Render3D.renderString
import com.github.noamm9.utils.render.world.RenderContext
import net.minecraft.core.BlockPos
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.awt.Color
import java.util.*
import kotlin.math.roundToInt

object SimonSays: Feature("Simon Says Solver") {
    private val maxStage = RemoteFeatures.getFeature(SimonSays::class.simpleName)["maxClicks"]?.asInt ?: 0

    private val progressDisplay by ToggleSetting("Progress Display").withDescription("Displays the current Simon Says stage.").section("HUD")
    private val progressFormat by TextInputSetting("Progress Format", "&fSS: {stage}/{maxStage}").withDescription("Replaces {stage} and {maxStage} with the current and maximum Simon Says stage. Supports color codes.").showIf { progressDisplay.value }

    private val ssSkip by ToggleSetting("SS skip Compatibility", true).withDescription("Always assume at the start that you perfectly SS skip").section("Options")
    private val blockWrongClicks by ToggleSetting("Block Wrong Clicks").withDescription("Blocks clicks if you aren't looking at the correct button. &eSneak to override.")
    private val color1 by ColorSetting("First Color", Color.GREEN).withDescription("Color of the first button.")
    private val color2 by ColorSetting("Second Color", Color.YELLOW).withDescription("Color of the second button.")
    private val color3 by ColorSetting("Other Color", Color.RED).withDescription("Color of the rest of the buttons.")
    private val outline by ToggleSetting("Outline", false).withDescription("Renders the box with an outline.")
    private val phase by ToggleSetting("Phase", true).withDescription("Renders the box through walls.")

    // fork: teammates leap on top of you while you wait for Simon Says and cover the start button.
    // The aqua box is drawn through players and stops as soon as the sequence starts.
    private val startHighlight by ToggleSetting("Start Button Highlight", true).withDescription("Marks the start button in aqua through players until Simon Says starts.")
    private val startColor by ColorSetting("Start Button Color", Color.CYAN).withDescription("Color of the start button highlight.").showIf { startHighlight.value }

    private val buttonNumbers by ToggleSetting("Button Numbers", false).withDescription("Displays numbers for the current sequence.")
    private val numberColor by ColorSetting("Number Color", Color.WHITE, false).withDescription("Color of the button numbers.").showIf { buttonNumbers.value }

    //#if CHEAT
    private val triggerBot by ToggleSetting("Triggerbot", false).withDescription("Automatically clicks the correct button when you're aiming at it.").section("Auto")
    // fork: from engineerClient's reverted "Queue Clicks"
    private val queueClicks by ToggleSetting("Queue Clicks", true).withDescription("Hypixel counts one press per server tick and drops a second one in the same tick. A second grid press waits and is sent on the next server tick instead. A start press is sent when it fires (the Auto Start burst is already spaced).")
    private val autoStart by ToggleSetting("Auto Start", false).withDescription("Automatically starts the device when it can be started.")
    private val startClicks by SliderSetting("Start Clicks", 3, 1, 10, 1).withDescription("Amount of clicks to start the device.").showIf { autoStart.value }
    private val startDelay by SliderSetting("Start Delay", 15, 0, 40, 1).withDescription("Ticks to wait after Goldor's line before the first start click (the phase start can lag). Not used while Auto Tune is on: it learns the whole delay.").showIf { autoStart.value && ! autoTune.value }
    private val startClickDelay by SliderSetting("Start Click Delay", 4f, 1f, 25f, 0.1f).withDescription("Delay in ticks between each start click, in steps of 0.1 (a fractional delay is timed in milliseconds; Server Tick Clicks rounds it).").showIf { autoStart.value }
    private val tunedPing by SliderSetting("Tuned Ping", 210, 0, 400, 5).withDescription("The ping (ms) the Start Delay was tuned at; the delay is shifted by how far your average ping (the one /na ping shows) is from it, so the first click lands at the same server time. 0 = off. Client ticks only.").showIf { autoStart.value && ! autoTune.value }
    private val autoTune by ToggleSetting("Auto Tune", true).withDescription("Learns the click timing from the results. Until a skip lands on its own, a failed skip moves the clicks 10, 20, 40, 80, 160 ms later, so a few hundred ms of error is found in a few runs; after that a landing skip halves the gap between the latest time that failed and the earliest that worked, down to 6 ms. Only runs where every start click fired count. Times from the P3 devices countdown when Start After Countdown is on, otherwise from Goldor's line. Switching it off and on again starts the learning from zero.").showIf { autoStart.value }
    private val learned by SliderSetting("Learned Offset", 0, -750, 1000, 1).withDescription("ms Auto Tune has added to the click wait after Goldor's line, on top of a built-in 15 ticks and 330 ms (the ping the first click is timed for). Start Delay is not used while Auto Tune is on. Switching Auto Tune off and on again resets it to 0.").showIf { false } // fork: Auto Tune's own state, not a knob
    private val edgeFound by ToggleSetting("Auto Tune Edge Found", false).withDescription("Set by Auto Tune after the first failed skip: it then takes small steps instead of big ones. Turn off to search for the edge again.").showIf { false }
    private val serverTickClicks by ToggleSetting("Server Tick Clicks", false).withDescription("Counts the delays in server ticks instead of client ticks. The server counts the clicks, but server ticks can be unreliable, so try both.").showIf { autoStart.value && ! autoTune.value }
    // fork: engineerClient's P3 Start Countdown, as the trigger
    private val afterCountdown by ToggleSetting("Start After Countdown", true).withDescription("Starts when the P3 start countdown over devices 1-3 reaches GO (60 server ticks after Storm's death line, minus your ping in ticks, the same count engineerClient shows) instead of after Goldor's line. Start Delay and Tuned Ping are not used then; Start Clicks and Start Click Delay still are, and Auto Tune learns Countdown Learned Offset. Falls back to Goldor's line if Storm's line was missed. Auto Tune learns this path's own offset while it is on.").showIf { autoStart.value }
    private val countdownOffset by SliderSetting("Countdown Offset", 0, 0, 2000, 5).withDescription("ms added to the first click after the countdown reaches GO (the click is sent a ping early on purpose, so it lands as the devices turn on). 880 is the delay that is known to skip; with Auto Tune on, the learned offset is added on top of this.").showIf { autoStart.value && afterCountdown.value }
    private val countdownLearned by SliderSetting("Countdown Learned Offset", 0, 0, 2000, 1).withDescription("ms Auto Tune adds to Countdown Offset on the Start After Countdown path. It starts at 880 ms, the delay that is known to skip, and then grows 10, 20, 40, 80, 160 ms per failed run until a skip lands; after that a landing skip halves the gap down to 6 ms. Switching Auto Tune off and on again puts it back to 880.").showIf { false }
    // fork: the learned offsets and the search bounds have no visible row, so turning Auto Tune off and on is their reset
    private var autoTuneWas = true
    //#endif

    private val alertsEnabled by ToggleSetting("Alerts Enabled", true).section("Alerts")
    private val sendChat by ToggleSetting("SS Break Alert", true).showIf { alertsEnabled.value }.withDescription("Sends in party chat when the device got reset")
    private val sendRestartChat by ToggleSetting("Send Restart Chat", true).showIf { alertsEnabled.value }.withDescription("Sends a message in party chat when you restart the device")
    private val alertSound by ToggleSetting("Alert Sound", true).showIf { alertsEnabled.value }.withDescription("Plays a sound when the device fails")
    private val showTitle by ToggleSetting("Show Title", true).showIf { alertsEnabled.value }.withDescription("Shows a title when the device fails")
    private val skipFailSpam by ToggleSetting("SS Skip Fail Spam", true).showIf { alertsEnabled.value }.withDescription("Spams SSRS in party chat when the skip fails: fewer than 3 lamps shown in the first second after the first one. Also spams it when the device breaks, with the SS Broke message (owner, 2026-11-17)")

    private val deviceRegex = Regex("(.+) (activated|completed) a (terminal|device|lever)! \\((\\d)/(\\d)\\)")
    private val startRegex = Regex("^\\[BOSS] Goldor: Who dares trespass into my domain\\?$")
    private val obsidians = (120 .. 123).flatMap { y -> (92 .. 95).map { z -> BlockPos(111, y, z) } }
    private val buttons = (120 .. 123).flatMap { y -> (92 .. 95).map { z -> BlockPos(110, y, z) } }

    private val buttonCheckPos = BlockPos(110, 120, 93)
    private val startButton = BlockPos(110, 121, 91)
    private val deviceCenter = Vec3(110.5, 121.5, 93.5)

    private val lastKnownPositions = HashMap<String, Vec3>()
    private val solution = ArrayList<SSButton>()
    private var skipOver = false
    private var lastClick = 0L
    private var sequenceLength = 0
    private var stage = 0

    private var thingsDone = 0
    private var ticks = 0
    private var canBreak = false
    private var wasBroken = false

    private var startTick = 0L

    // fork: Auto Start's debug log, config/noammaddons/ss-autostart-debug.log in the instance; every line is stamped, click lines carry ms since Goldor's line
    private var lineAt = 0L

    // fork: skip-fail check state (armed by Goldor's line, started by the first lantern)
    private var skipCheckArmed = false
    private var skipCheckOn = false
    private var skipLamps = 0
    private val debugFile by lazy { mc.gameDirectory.toPath().resolve("config").resolve("noammaddons").resolve("ss-autostart-debug.log") }
    @Synchronized private fun dbg(msg: String) {
        runCatching {
            val f = debugFile
            if (java.nio.file.Files.exists(f) && java.nio.file.Files.size(f) > 1_000_000) java.nio.file.Files.move(f, f.resolveSibling("ss-autostart-debug.old.log"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            val since = if (lineAt == 0L) "-" else "${(System.nanoTime() - lineAt) / 1_000_000}ms"
            java.nio.file.Files.writeString(f, "${java.time.LocalTime.now()} [+$since] $msg${System.lineSeparator()}", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)
        }
    }

    /// fork: the SS BROKE title is a HUD element so it can be moved in the HUD editor.
    private var ssBrokeUntil = 0L
    private var ssAlertText = "§c§l§nSS BROKE!"

    override fun init() {
        // fork (owner 2026-11-28): the Auto Tune row says whether it has settled or how many good runs are left.
        //#if CHEAT
        StatusLabels[autoTune] = ::autoTuneStatus
        //#endif

        hudElement(
            name = "SS Broke Alert",
            enabled = { alertsEnabled.value && showTitle.value },
            shouldDraw = { System.currentTimeMillis() < ssBrokeUntil },
            centered = { true }
        ) { ctx, example ->
            val text = if (example) "§c§l§nSS BROKE!" else ssAlertText
            ctx.drawCenteredString(text, 0, 0, if (example) Color.WHITE else AlertStyle.color(ssBrokeUntil))
            text.width().toFloat() to 9f
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height / 2f + AlertStyle.TITLE_Y_OFFSET
            scale = AlertStyle.DEFAULT_SCALE
        }

        hudElement(
            name = "Simon Says Progress",
            enabled = { progressDisplay.value },
            shouldDraw = { LocationUtils.F7Phase == 3 && stage > 0 }
        ) { ctx, example ->
            val displayedStage = if (example) 3 else stage
            val text = progressFormat.value.replace("{stage}", displayedStage.toString()).replace("{maxStage}", maxStage.toString())

            ctx.drawString(text, 0, 0)
            text.width().toFloat() to 9f
        } defaults {
            // fork: Devonian's SimonSaysProgressDisplay spot and size
            x = 351.07f
            y = 154.2f
            scale = 3.32f
        }

        register<WorldChangeEvent> {
            resetSolver()
            reset()
            //#if CHEAT
            tuneRun = false; countdownRun = false
            //#endif
        }

        register<TickEvent.Start> {
            if (LocationUtils.F7Phase != 3) return@register
            level.players().forEach { lastKnownPositions[it.gameProfile.name] = it.position() }
        }

        //#if CHEAT
        // fork: P3 start countdown (engineerClient's DevStartCountdown): armed by Storm's death line, ends pingLag server ticks early
        register<ChatMessageEvent> {
            if (! autoStart.value || ! afterCountdown.value) return@register // fork: Auto Tune runs this path too (owner 2026-11-28); Goldor's line is only the fallback
            if (! LocationUtils.inBoss || LocationUtils.dungeonFloorNumber != 7) return@register
            when (event.unformattedText) {
                stormDeadLine -> { cdTicks = 60; cdFired = false }
                stormSonLine -> { cdTicks = 60 - 42; cdFired = false }
            }
        }

        register<TickEvent.Server> { mc.execute { sendQueuedClick() } }

        // fork: Learned Offset and the Auto Tune search bounds are hidden rows, so switching Auto Tune off and on
        // again starts the search from zero (a bad offset otherwise persists across launches with no way back).
        register<TickEvent.Start> {
            if (autoTune.value == autoTuneWas) return@register
            autoTuneWas = autoTune.value
            if (! autoTune.value) return@register
            learned.value = 0; countdownLearned.value = 0; edgeFound.value = false
            tuneLo = null; tuneHi = null; cdLo = null; cdHi = null; skipStreak = 0
            tuneStep = 0; cdStep = 0
            dbg("auto tune reset: learned offsets and search bounds cleared")
        }

        register<TickEvent.Server> {
            if (! autoStart.value || ! afterCountdown.value) return@register // fork: Auto Tune runs this path too (owner 2026-11-28); Goldor's line is only the fallback
            // fork: only append a real reading, so a 0 before the first ping sample cannot drag the countdown late
            val sample = ServerUtils.averagePing
            if (sample > 0) {
                pingTicks.addLast(((sample + 49) / 50).toInt())
                if (pingTicks.size > 40) pingTicks.removeFirst()
            }
            // fork: the latest estimate, not the max of the last 40 ticks. A single lag spike used to hold the max for
            // two seconds and fire the whole burst up to a second before the devices worked, so the clicks were lost.
            val pingLag = pingTicks.lastOrNull() ?: 0
            if (cdTicks < 0) return@register
            if (cdTicks > 0) cdTicks --
            // fork: one tick past the countdown's GO (engineerClient shows 0): the two mods arm from the same chat line,
            // not always on the same tick, and firing on the equal tick sent the clicks in before the devices worked
            if (cdTicks - pingLag < 0) countdownGo()
        }

        register<ChatMessageEvent> {
            if (! autoStart.value) return@register
            if (LocationUtils.F7Phase != 3) return@register
            if (! event.unformattedText.matches(startRegex)) return@register
            // fork: Auto Tune counts in client ticks, so Server Tick Clicks on would silently make it inert (and the
            // hidden Start Delay would time the clicks instead). Turn it off once, visibly, rather than silently.
            if (autoTune.value && serverTickClicks.value) {
                serverTickClicks.value = false
                ChatUtils.modMessage("&bSimon Says: &eServer Tick Clicks off &7- Auto Tune counts in client ticks.")
            }
            // fork: the countdown already started the device (or is disarmed); only a missed Storm line falls through to the old trigger
            val handled = cdFired
            cdTicks = - 1; cdFired = false
            if (handled) {
                // fork (owner 2026-11-28): the countdown's GO is about a second BEFORE the devices come up - measured
                // 2026-11-27 21:47, GO at :55.683 and this line at :56.x, and the same run's clicks at GO+884/+1084/
                // +1282 only registered the last one (the button was not clickable yet). So the countdown does the aim
                // check and waits for this line, then times the burst from here, which is where the run that skipped
                // (17:01: clicks 876/1078/1278 ms after the line) was measured.
                if (cdPending) {
                    cdPending = false
                    lineAt = System.nanoTime()
                    dbg("goldor line after the countdown: firing the burst ${countdownLearned.value}ms from here")
                    fireCountdownBurst()
                }
                return@register
            }
            lineAt = System.nanoTime()
            dbg("goldor line: clicks=${startClicks.value} startDelay=${startDelay.value} clickDelay=${startClickDelay.value} tunedPing=${tunedPing.value} serverTicks=${serverTickClicks.value} avgPing=${ServerUtils.averagePing} curPing=${ServerUtils.currentPing} tps=${ServerUtils.tps} aim=${PlayerUtils.getSelectionBlock()}")
            // fork: a player standing in the crosshair no longer hides the button from the aim check
            val aimed = PlayerUtils.getSelectionBlock() == startButton || startButtonBehindEntity() != null
            // fork (owner, 2026-11-28): say so when the burst is skipped for want of an aim - otherwise Auto Start just
            // does nothing and the run reads as "the skip failed" (measured 16:03/16:12/16:18: aim=null, no clicks).
            if (! aimed) ChatUtils.modMessage("&bSimon Says: &enot looking at the start button when Goldor spoke - no auto start")
            countdownRun = false
            tuneRun = aimed && autoTune.value && ! serverTickClicks.value
            clicksFired = 0
            if (aimed) repeat(startClicks.value) {
                val n = it + 1
                // fork: with Auto Tune the whole delay is learned (a fixed 15-tick base + Learned Offset); Start Delay is only the manual setting
                val wait = (if (autoTune.value && ! serverTickClicks.value) 15 else startDelay.value) + it * startClickDelay.value
                if (serverTickClicks.value) ThreadUtils.scheduledTaskServer(wait.roundToInt()) { startClick(n) }
                else if (tunedPing.value == 0 && ! autoTune.value && wait % 1f == 0f) ThreadUtils.scheduledTask(wait.toInt()) { startClick(n) }
                else {
                    // fork: a whole-tick wait with no ping compensation stays on the client tick scheduler; a fractional click delay needs milliseconds
                    // the click reaches the server one ping later, so a lower ping than the tuned one needs a longer wait
                    // averagePing is the same rolling figure /na ping and Odin show; 0 until the first reading
                    val ping = ServerUtils.averagePing.takeIf { it > 0 } ?: basePing()
                    val shift = if (autoTune.value || tunedPing.value > 0) basePing() + (if (autoTune.value) learned.value else 0) - ping else 0L
                    val ms = (wait * 50f + shift).toLong().coerceAtLeast(0L)
                    dbg("click $n scheduled in ${ms}ms (wait=$wait ticks, ping shift=${shift}ms)")
                    ThreadUtils.setTimeout(ms) { mc.execute { startClick(n) } }
                }
            }
        }

        // fork: the server's side of the story for the debug log: the start button and the first lantern, timed from Goldor's line.
        // (The start button carries the server tick it was processed on and the time after the line, so three presses the
        //  server counted in one tick - two dropped - are visible next to the clicks.)
        register<BlockChangeEvent> {
            if (lineAt == 0L || System.nanoTime() - lineAt > 15_000_000_000L) return@register
            if (event.pos == startButton) dbg("start button -> ${level.getBlockState(event.pos)} tick=${DungeonListener.currentTime} afterLine=${(System.nanoTime() - lineAt) / 1_000_000}ms")
            else if (event.pos in obsidians && event.newBlock == Blocks.SEA_LANTERN) dbg("device started: lantern at ${event.pos}")
        }

        register<TickEvent.Start> {
            if (! triggerBot.value) return@register
            if (LocationUtils.F7Phase != 3) return@register
            if (lastClick + 2 >= DungeonListener.currentTime) return@register

            val expected = solution.firstOrNull() ?: return@register
            if (PlayerUtils.getSelectionBlock() != expected.button) return@register

            PlayerUtils.rightClick()
        }
        //#endif

        register<BlockChangeEvent> {
            if (event.pos !in obsidians) return@register
            if (event.newBlock != Blocks.SEA_LANTERN) return@register
            if (ssSkip.value && solution.size == 2 && ! skipOver) {
                solution.removeFirst()
                solution.forEachIndexed { index, button -> button.number = index + 1 }
                sequenceLength --
            }
            if (solution.none { it.obsidian == event.pos }) solution.add(SSButton(event.pos))
            sequenceLength = (solution.size).coerceAtMost(maxStage)
        }

        // fork: a skip shows 3 lamps within about 0.8 s of the first (400 ms apart); a failed one shows the first and then nothing
        // until you restart the device, so fewer than 3 lamps 1.1 s after the first one is a failed skip
        register<BlockChangeEvent> {
            if (event.pos !in obsidians || event.newBlock != Blocks.SEA_LANTERN) return@register
            if (skipCheckArmed) {
                skipCheckArmed = false
                skipLamps = 0
                skipCheckOn = true
                ThreadUtils.setTimeout(1100) {
                    mc.execute {
                        skipCheckOn = false
                        dbg("skip check: $skipLamps lamps -> ${if (skipLamps >= 3) "skipped" else "FAILED"}")
                        //#if CHEAT
                        if (LocationUtils.F7Phase == 3) tuneAfter(skipLamps >= 3)
                        //#endif
                        if (LocationUtils.F7Phase == 3 && skipLamps < 3 && alertsEnabled.value && skipFailSpam.value) spamSsrs()
                    }
                }
            }
            if (skipCheckOn) skipLamps ++
        }

        register<BlockChangeEvent> {
            if (event.pos != buttonCheckPos) return@register
            if (event.newBlock == Blocks.AIR) {
                sequenceLength = 0
                return@register
            }

            if (event.newBlock != Blocks.STONE_BUTTON) return@register
            stage = maxOf(stage, sequenceLength)
            skipOver = true
        }

        register<RenderWorldEvent> {
            if (LocationUtils.F7Phase != 3) return@register

            // fork: the start button is marked until the device starts (stage > 0 means a press
            // was already accepted). It is drawn through players on purpose: that is the moment
            // teammates land on top of you and the button disappears behind them.
            if (startHighlight.value && stage <= 0) event.ctx.renderStartBox(startColor.value)

            if (solution.isEmpty()) return@register

            for (i in solution.indices) {
                val buttonPos = solution[i].button
                val color = when (i) {
                    0 -> color1
                    1 -> color2
                    else -> color3
                }.value

                event.ctx.renderSSBox(buttonPos, color)
            }

            if (buttonNumbers.value) {
                for ((buttonPos, steps) in solution.groupBy { it.button }) {
                    val numbers = steps.joinToString(", ") { "${it.number}" }
                    event.ctx.renderString(numbers, buttonPos.toVec().add(x = 0.8, y = 0.6, z = 0.5), numberColor.value, phase = phase.value)
                }
            }
        }

        fun handleClick(event: PlayerInteractEvent, clickedPos: BlockPos) {
            if (LocationUtils.F7Phase != 3) return
            //#if CHEAT
            // fork: Queue Clicks. Hypixel counts one press per server tick; a press that would be a second one waits in clickQueue instead of being dropped
            val queuing = queueClicks.value && event is PlayerInteractEvent.RIGHT_CLICK
            val late = queuing && (clickQueue.isNotEmpty() || lastClick == DungeonListener.currentTime)
            //#else
            val late = false
            //#endif
            if (clickedPos == startButton) {
                //#if CHEAT
                val queued = clickQueue.size
                //#endif
                resetSolver()
                //#if CHEAT
                // fork (owner, 2026-11-28): a start press is never held in clickQueue. resetSolver() clears the
                // queue, so the next press of a burst destroyed the press queued before it - the device got one
                // chain and no skip (measured 13:43/13:48, "skip check: 1 lamps -> FAILED"). A press that would
                // share a server tick with the one before it is still deferred, by itself, one tick: Hypixel counts
                // one press a tick and would drop it.
                if (late) deferStartPress(event)
                else if (queuing) lastClick = DungeonListener.currentTime
                dbg("start press: quiet=$late queue=$queued tick=${DungeonListener.currentTime} fired=$clicksFired")
                //#endif
                return
            }
            if (solution.isEmpty()) return
            if (WorldUtils.getBlockAt(clickedPos) != Blocks.STONE_BUTTON) return
            if (! late && lastClick == DungeonListener.currentTime) return event.cancel()
            if (! late) lastClick = DungeonListener.currentTime

            val expected = solution.firstOrNull() ?: return

            if (clickedPos != expected.button) {
                if (blockWrongClicks.value && ! player.isCrouching) return event.cancel()

                if (solution.size == 3 && clickedPos == solution[1].button) {
                    for (i in 1 downTo 0) solution.removeAt(i)
                }
            }
            else solution.remove(expected)
            //#if CHEAT
            if (late) enqueueClick(event)
            //#endif
        }

        register<PlayerInteractEvent.RIGHT_CLICK.BLOCK> { handleClick(event, event.pos) }
        register<PlayerInteractEvent.LEFT_CLICK.BLOCK> { handleClick(event, event.pos) }

        register<ChatMessageEvent> {
            if (LocationUtils.F7Phase != 3) return@register
            val msg = event.unformattedText

            if (startRegex.matches(msg)) {
                resetSolver()
                reset()
                serverTickListener.register()
                startTick = DungeonListener.currentTime
                skipCheckArmed = true
                skipCheckOn = false
                return@register
            }

            val (name, _, type, completedStr, _) = deviceRegex.find(msg)?.destructured ?: return@register
            val completed = completedStr.toIntOrNull() ?: 0

            if (type == "device") {
                val position = level.players().find { it.gameProfile.name == name }?.position() ?: lastKnownPositions[name]
                if (position != null && position.distanceToSqr(deviceCenter) <= 25) {
                    resetSolver()
                    val time = (DungeonListener.currentTime - startTick) / 20.0
                    ChatUtils.modMessage("&bSimon Says Took §e${time.toFixed(2)}s&b to complete!")
                }
            }

            if (! serverTickListener.isActive) return@register

            when (type) {
                "terminal", "lever" -> thingsDone ++
                "device" -> {
                    if ((thingsDone + 1) >= completed) {
                        serverTickListener.unregister()
                    }
                }
            }
        }
    }

    val serverTickListener = EventBus.listener<TickEvent.Server> {
        ticks --

        if (obsidians.any { WorldUtils.getBlockAt(it) != Blocks.OBSIDIAN }) {
            ticks = 12
            canBreak = true

            if (wasBroken) {
                wasBroken = false
                if (alertsEnabled.value) {
                    if (sendRestartChat.value) ChatUtils.sendCommand("pc SS Started Again!")
                    if (showTitle.value) {
                        ssAlertText = "§a§l§nSS Started!"
                        ssBrokeUntil = System.currentTimeMillis() + AlertStyle.DURATION_MS
                    }
                }
            }

            return@listener
        }

        if (ticks > 0 || ! canBreak) return@listener
        if (! buttons.all { pos -> WorldUtils.getBlockAt(pos) == Blocks.AIR }) return@listener

        canBreak = false
        wasBroken = true

        if (alertsEnabled.value) {
            if (alertSound.value) ThreadUtils.scheduledTask { player.playSound(SoundEvents.ANVIL_LAND, 5f, 0f) }
            if (showTitle.value) {
                ssAlertText = "§c§l§nSS BROKE!"
                ssBrokeUntil = System.currentTimeMillis() + AlertStyle.DURATION_MS
            }
            if (sendChat.value) {
                ChatUtils.sendCommand("pc SS Broke!")
                // fork (owner, 2026-11-17): the break message carries the same SSRS spam a failed skip does
                if (skipFailSpam.value) spamSsrs()
            }
        }

        resetSolver()
    }

    /**
     * fork: the party SSRS spam. Two lines with different word counts, because Hypixel's repeated-message
     * filter drops an identical second line. Sent for a failed skip, and with the break message.
     */
    private fun spamSsrs() {
        ChatUtils.sendCommand("pc " + List(32) { "SSRS" }.joinToString(" "))
        ChatUtils.sendCommand("pc " + List(30) { "SSRS" }.joinToString(" "))
    }

    override fun onDisable() {
        super.onDisable()
        resetSolver()
        reset()
        //#if CHEAT
        tuneRun = false; countdownRun = false
        //#endif
    }

    private fun resetSolver() {
        solution.clear()
        skipOver = false
        sequenceLength = 0
        stage = 0
        lastClick = 0
        //#if CHEAT
        clickQueue.clear()
        //#endif
    }

    //#if CHEAT
    /** fork: the start button under the crosshair when an entity (a player walking past) is what the crosshair hit, else null. */
    private fun startButtonBehindEntity(): BlockHitResult? {
        if (mc.hitResult?.type != HitResult.Type.ENTITY) return null
        val p = mc.player ?: return null
        val hit = p.pick(p.blockInteractionRange(), 1f, false) as? BlockHitResult ?: return null
        return hit.takeIf { it.type == HitResult.Type.BLOCK && it.blockPos == startButton }
    }

    // fork: Queue Clicks. Main thread only (the click event, and the server tick hops here with mc.execute)
    private val clickQueue = java.util.ArrayDeque<BlockHitResult>()

    /** The click is held (and cancelled) until a server tick of its own; if the crosshair is not on a block it goes through as before. */
    private fun enqueueClick(event: PlayerInteractEvent) {
        val hit = mc.hitResult as? BlockHitResult ?: return
        clickQueue.addLast(hit)
        event.cancel()
    }

    /** One held press per server tick, sent the way a click is (the use packet, then the swing). */
    private fun sendQueuedClick() {
        val hit = clickQueue.pollFirst() ?: return
        val p = mc.player ?: return
        lastClick = DungeonListener.currentTime
        val result = mc.gameMode?.useItemOn(p, InteractionHand.MAIN_HAND, hit)
        if (result is InteractionResult.Success) p.swing(InteractionHand.MAIN_HAND)
    }

    /** fork: a start press sharing a server tick with the one before it - held, and sent on the next tick by itself. */
    private fun deferStartPress(event: PlayerInteractEvent) {
        val hit = mc.hitResult as? BlockHitResult ?: return
        event.cancel()
        ThreadUtils.scheduledTaskServer(1) {
            mc.execute {
                lastClick = DungeonListener.currentTime
                val p = mc.player ?: return@execute
                if (mc.gameMode?.useItemOn(p, InteractionHand.MAIN_HAND, hit) is InteractionResult.Success) p.swing(InteractionHand.MAIN_HAND)
            }
        }
    }

    // fork (owner 2026-11-28): where the countdown search starts, and the floor it restarts from after a reset.
    // Measured, not guessed: Goldor's line and the countdown's GO land on the same moment (2026-11-27 21:31 session -
    // Storm 21:31:15, Goldor 21:31:18, GO 21:31:17.93), and the run that did skip (17:01, Goldor path) fired its
    // clicks 876 / 1078 / 1278 ms after the line. That is 15 ticks (750 ms) plus the ~130 ms ping shift, so the
    // countdown path wants the same ~880 ms after GO. 300 ms was still ~580 ms early.
    private val ssSeed = 880
    private val stormDeadLine = "[BOSS] Storm: I should have known that I stood no chance."
    private val stormSonLine = "[BOSS] Storm: At least my son died by your hands."
    // server ticks left on the P3 start countdown, -1 = not armed; written on the netty thread, read on both
    @Volatile private var cdTicks = - 1
    @Volatile private var cdFired = false
    // fork: the countdown fired and is waiting for Goldor's line to time the burst (see countdownGo)
    @Volatile private var cdPending = false
    private val pingTicks = java.util.ArrayDeque<Int>()

    /** fork: the countdown hit GO: aim-check and click on the main thread, the first click Countdown Offset + the learned offset ms later, then Start Click Delay ticks apart. */
    private fun countdownGo() {
        cdFired = true; cdTicks = - 1
        lineAt = System.nanoTime()
        mc.execute {
            val aimed = PlayerUtils.getSelectionBlock() == startButton || startButtonBehindEntity() != null
            // fork: not aimed at GO - Goldor's line then runs the old path (with its own aim check) instead of being swallowed
            if (! aimed) cdFired = false
            dbg("countdown GO: aimed=$aimed clicks=${startClicks.value} clickDelay=${startClickDelay.value} offset=${countdownOffset.value} learned=${countdownLearned.value} avgPing=${ServerUtils.averagePing} tps=${ServerUtils.tps}")
            // fork: Auto Tune learns this path's own offset (learned belongs to the Goldor path and starts from a tuned base)
            countdownRun = true
            tuneRun = aimed && autoTune.value
            clicksFired = 0
            if (aimed) {
                // fork (owner 2026-11-28): start the search from the offset that is known to work. Before Auto Tune
                // drove this path, the working configuration fired about 300 ms after the devices began (15 ticks with
                // a tuned ping of ~296-340 ms on the Goldor path). Starting at 0 made every run a few hundred ms early,
                // and a failure that only adds 10 ms could never close that - eight runs in a row failed that way.
                // Seeding once is free when it is right (the next landing halves it down) and the search still widens
                // from here when it is not. It is a floor, not only a first-time value: the offset persists in the
                // config, so an earlier session's half-learned 80 ms would otherwise suppress the seed entirely.
                if (autoTune.value && cdLo == null && cdHi == null && countdownLearned.value < ssSeed) {
                    countdownLearned.value = ssSeed
                    dbg("auto tune: seeded the countdown offset at ${ssSeed}ms")
                }
                // fork (owner 2026-11-28): the burst is timed from Goldor's line, not from GO. GO is about a second
                // before the devices come up, so clicks sent from GO reach a button that is not clickable yet - the
                // measured 21:47 run fired three of them and only the last one registered. Wait for the line; if it
                // never arrives, fire from GO anyway rather than silently doing nothing.
                cdPending = true
                ThreadUtils.setTimeout(3000) {
                    mc.execute {
                        if (cdPending) {
                            cdPending = false
                            dbg("goldor line never came: firing the burst from GO")
                            fireCountdownBurst()
                        }
                    }
                }
            }
        }
    }

    /** fork: the countdown path's burst, timed from the moment this is called: Goldor's line, or GO when it never came. */
    private fun fireCountdownBurst() {
        val base = countdownOffset.value + if (autoTune.value) countdownLearned.value else 0
        repeat(startClicks.value) {
            val n = it + 1
            ThreadUtils.setTimeout((base + it * startClickDelay.value * 50f).toLong()) { mc.execute { startClick(n) } }
        }
    }

    // fork: Auto Tune state: this run's clicks were ours and timed in ms, how many have fired, skips in a row
    private var tuneRun = false
    // fork: which offset this run's Auto Tune adjusts: the countdown path's own, or the Goldor path's Learned Offset
    @Volatile private var countdownRun = false
    private var clicksFired = 0
    private var skipStreak = 0
    // fork: Auto Tune's search bounds on the Goldor path this session (latest failed / earliest skipped learned offset)
    private var tuneLo: Int? = null
    private var tuneHi: Int? = null
    // fork: the same bounds for the countdown path, which Auto Tune drives when Start After Countdown is on
    private var cdLo: Int? = null
    private var cdHi: Int? = null
    // fork (owner 2026-11-28): the step a failure takes while nothing has landed since the reset. 10 -> 20 -> 40 -> 80
    // -> 160, because the measured failures were a few hundred ms early and a flat 10 ms per run never closed that.
    private var tuneStep = 0
    private var cdStep = 0

    /**
     * fork (owner 2026-11-28): what the Auto Tune row shows next to its name. "tuned" once the search window is down
     * to its 6 ms floor, otherwise how many skips that land are still needed: every one halves the bounds, which start
     * 350 ms apart. Reads the countdown pair when Start After Countdown is on, since that is the path Auto Tune drives.
     */
    private fun autoTuneStatus(): StatusLabel? {
        if (! autoTune.value) return null
        val cd = afterCountdown.value
        val current = if (cd) countdownLearned.value else learned.value
        val step = if (cd) cdStep else tuneStep
        val proven = if (cd) cdHi != null else tuneHi != null
        // fork (owner 2026-11-28): while nothing has landed since the reset the search doubles its step instead of
        // bisecting, so a run count would be a lie - say what it is doing and how far it is moving each failure.
        if (! proven) {
            return StatusLabel(if (step == 0) "no landing yet" else "searching · +$step ms", Color(150, 170, 255))
        }
        val lo = (if (cd) cdLo else tuneLo) ?: (current - 350).coerceAtLeast(if (cd) 0 else - 750)
        val hi = (if (cd) cdHi else tuneHi) ?: current
        var window = (hi - lo).coerceAtLeast(0)
        var runs = 0
        while (window > 6) {
            window /= 2
            runs ++
        }
        return if (runs == 0) StatusLabel("tuned · ${current}ms", Color(85, 255, 85))
        else StatusLabel(if ((if (cd) cdLo else tuneLo) == null) "~$runs runs" else "$runs runs", Color(150, 170, 255))
    }

    /** fork: the ping the first click is timed for: a built-in 330 ms with Auto Tune (about 1082 ms at the server, about 10 ms above the accept edge measured at 175 ping), else Tuned Ping. */
    private fun basePing(): Long = if (autoTune.value) 330L else tunedPing.value.toLong()

    /**
     * fork: Auto Tune bisects the gap between the latest time that failed and the earliest that skipped, then settles
     * within 6 ms of the edge. Both paths use the same search: the Goldor path moves Learned Offset, the Start After
     * Countdown path (which Auto Tune drives whenever it is on) moves Countdown Learned Offset, whose floor is 0
     * because that is the countdown's own GO.
     */
    private fun tuneAfter(skipped: Boolean) {
        if (! tuneRun || clicksFired < startClicks.value) return
        tuneRun = false
        val cd = countdownRun
        val before = if (cd) countdownLearned.value else learned.value
        if (! cd) {
            // fork (owner 2026-11-26: "the lowest time that still works"): halve the gap between the latest time that failed and the
            // earliest that skipped. A skip tries halfway lower; a fail goes back to the earliest proven skip. Settles within 6 ms of the edge.
            // the search floor starts 350 ms below: about where every auto start failed in the owner's log (first click ~740 ms after the line)
            val lo = tuneLo ?: (before - 350).coerceAtLeast(- 750)
            val proven = tuneHi != null
            val hi = tuneHi ?: before
            if (skipped) {
                tuneStep = 0
                tuneHi = before; tuneLo = lo
                learned.value = if (before - lo > 6) (lo + before) / 2 else before
            }
            else {
                tuneLo = before
                if (proven && hi > before) learned.value = hi
                else {
                    tuneHi = null
                    tuneStep = if (tuneStep == 0) 10 else (tuneStep * 2).coerceAtMost(160)
                    learned.value = (before + tuneStep).coerceAtMost(1000)
                }
            }
        }
        else {
            // fork (owner 2026-11-28: start from the engineerClient P3 countdown): the countdown offset bisects the
            // same way the Goldor offset does, so it settles in about six good runs instead of creeping 2 ms per run.
            // Its floor is 0, which is the countdown's own GO, so the window is one-sided.
            val lo = cdLo ?: (before - 350).coerceAtLeast(0)
            val proven = cdHi != null
            val hi = cdHi ?: before
            if (skipped) {
                cdStep = 0
                cdHi = before; cdLo = lo
                countdownLearned.value = if (before - lo > 6) (lo + before) / 2 else before
            }
            else {
                edgeFound.value = true
                cdLo = before
                if (proven && hi > before) countdownLearned.value = hi
                else {
                    cdHi = null
                    cdStep = if (cdStep == 0) 10 else (cdStep * 2).coerceAtMost(160)
                    countdownLearned.value = (before + cdStep).coerceAtMost(2000)
                }
            }
        }
        val after = if (cd) countdownLearned.value else learned.value
        if (after == before) return
        ConfigManager.save()
        dbg("auto tune (${if (cd) "countdown" else "goldor"}): offset $before -> ${after}ms (edge found: ${edgeFound.value})")
        ChatUtils.modMessage("&bSimon Says auto start: &e${if (skipped) "skips in a row" else "skip failed"}, ${if (cd) "countdown" else "click"} offset ${after}ms")
    }

    /** fork: when the last burst press was sent (System.nanoTime), for the minimum gap below. */
    @Volatile private var lastPressNs = 0L
    /** fork: the smallest gap between burst presses. The button is "powered" for about two ticks and the server needs
     * a tick of its own per press; 200 ms (the default Start Click Delay) is too tight when the server stalls. */
    private const val MIN_PRESS_MS = 300.0

    /** fork: the usual use-key click; with an entity in the way the use key would hit them, so the click goes to the button behind. */
    private fun startClick(n: Int) {
        // fork (owner, 2026-11-28): a floor on the gap between burst presses. The button is "powered" for about two
        // ticks and Hypixel counts one press a tick, so presses 200 ms apart survive only when the server processes
        // them on separate ticks; in the 16:53/16:58 runs the server took the first press ~230 ms late and then counted
        // the next two in one tick - one chain, one lamp, "skip check: 1 lamps -> FAILED". The runs that skipped paced
        // their presses ~275 ms apart at the server. Presses closer than this are re-armed instead of sent.
        if (n > 1) {
            val since = (System.nanoTime() - lastPressNs) / 1_000_000.0
            if (since < MIN_PRESS_MS) {
                dbg("click $n held ${MIN_PRESS_MS - since}ms: the press before it was ${since}ms ago")
                ThreadUtils.setTimeout(Math.ceil(MIN_PRESS_MS - since).toInt().coerceAtLeast(20)) { mc.execute { startClick(n) } }
                return
            }
        }
        lastPressNs = System.nanoTime()
        clicksFired ++
        dbg("click $n fired ${(System.nanoTime() - lineAt) / 1_000_000}ms after the line, hit=${mc.hitResult?.type} aim=${PlayerUtils.getSelectionBlock()} ping=${ServerUtils.averagePing}")
        if (mc.hitResult?.type != HitResult.Type.ENTITY) return PlayerUtils.rightClick()
        mc.execute {
            val p = mc.player
            val hit = startButtonBehindEntity()
            if (p != null && hit != null) mc.gameMode?.useItemOn(p, InteractionHand.MAIN_HAND, hit)
            else PlayerUtils.rightClick()
        }
    }
    //#endif

    private fun reset() {
        //#if CHEAT
        cdTicks = - 1; cdFired = false
        // tuneRun/countdownRun are NOT cleared here: Goldor's line calls reset() right after the start clicks armed them,
        // which stopped Auto Tune from ever running; they are cleared on world change / disable instead
        //#endif
        serverTickListener.unregister()
        lastKnownPositions.clear()
        thingsDone = 0
        ticks = 0
        canBreak = false
        wasBroken = false
        startTick = 0L
    }

    // fork: a box over the start button itself, always through walls, so players standing on it
    // cannot hide it. The button's own shape is used rather than the whole cell it sits in, so the
    // highlight is the button on its attached face and not the block it is mounted on.
    private fun RenderContext.renderStartBox(color: Color) {
        val shape = level.getBlockState(startButton).getShape(level, startButton)
        if (shape.isEmpty) return
        val bounds = shape.bounds()
        renderBoxBounds(
            startButton.x + bounds.minX, startButton.y + bounds.minY, startButton.z + bounds.minZ,
            startButton.x + bounds.maxX, startButton.y + bounds.maxY, startButton.z + bounds.maxZ, color,
            outline = true,
            phase = true
        )
    }

    private fun RenderContext.renderSSBox(pos: BlockPos, color: Color) {
        val state = level.getBlockState(pos)
        var depth = if (state.block == Blocks.STONE_BUTTON && state.getValue(ButtonBlock.POWERED)) 1.0 else 2.0
        depth /= 16

        renderBoxBounds(
            pos.x + 1 - depth,
            pos.y + 0.375, pos.z + 0.3125, pos.x + 1.0,
            pos.y + 0.625, pos.z + 0.6875, color,
            outline = outline.value,
            phase = phase.value
        )
    }

    private class SSButton(val obsidian: BlockPos) {
        val button = obsidian.west()
        var number = solution.size + 1
    }
}
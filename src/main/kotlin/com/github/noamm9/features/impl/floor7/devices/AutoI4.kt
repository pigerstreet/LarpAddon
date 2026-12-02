package com.github.noamm9.features.impl.floor7.devices

//#if CHEAT

import com.github.noamm9.RecordingApi
import com.github.noamm9.config.types.*
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.features.impl.floor7.MelodyDisplay
import com.github.noamm9.ui.utils.Animation.Companion.easeInOutCubic
import com.github.noamm9.utils.*
import com.github.noamm9.utils.ActionUtils.queue
import com.github.noamm9.utils.ActionUtils.waitTicks
import com.github.noamm9.utils.MathUtils.calcYawPitch
import com.github.noamm9.utils.MathUtils.interpolateYaw
import com.github.noamm9.utils.MathUtils.lerp
import com.github.noamm9.utils.PlayerUtils.leapAction
import com.github.noamm9.utils.PlayerUtils.rotate
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.enums.DungeonClass
import com.github.noamm9.utils.location.LocationUtils
import kotlinx.coroutines.*
import net.minecraft.core.BlockPos
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlin.math.abs
import kotlin.math.min
import com.github.noamm9.utils.items.ItemUtils.skyblockId
import net.minecraft.world.phys.Vec3

object AutoI4: Feature("Fully Automated I4") {
    private val rotationTime by SliderSetting("Rotation Time", 170, 0, 250, 1).withDescription("Time (ms) to interpolate rotations when aiming at dev block targets. &eSet to 0 to disable the auto rotation.").section("Shooting")
    private val predictSetting by ToggleSetting("Predictions", true).withDescription("Enables prediction logic to aim at the next target block.")

    private val rodSetting by ToggleSetting("Auto Rod", true).section("Actions")
    private val maskSetting by ToggleSetting("Auto Mask", true)
    private val leapSetting by ToggleSetting("Auto Leap", true)
    private val leapToMelody by ToggleSetting("Leap To Melody").showIf { leapSetting.value }.withDescription("AutoLeaps to whoever has the melody terminal open. Overwrites the 'Leap Priority' option")
    private val leapPriorities = listOf(DungeonClass.Tank, DungeonClass.Mage, DungeonClass.Healer, DungeonClass.Archer)

    private val swapOrder by DropdownSetting("Swap Order", 0, listOf("Rod First", "Mask First")).showIf { rodSetting.value && maskSetting.value }
    private val maskDelay by SliderSetting("Mask Swap Delay", 0, 0, 100, 1).showIf { maskSetting.value }.withDescription("Server ticks (20 = 1s) to wait after the point the mask swap normally fires at. 0 keeps the original timing, which is the earliest it can go.")
    /// fork: while a recording is being written (engineerClient's Dungeon Recorder says so through RecordingApi) the
    /// scripted swaps wait this much longer, so a replay of the run does not show them firing on the frame the boss
    /// timer allows. 20 ticks = 1s; 0 keeps the recorded timing identical to the live one.
    private val recordingDelay by SliderSetting("Recording Delay", 10, 0, 100, 1).withDescription("Server ticks added to the mask and rod swaps while a recording is being written, so the recorded run shows them at a human pace. 10 = 0.5s. Without a recording nothing changes.")
    private val preferredLeapClass by DropdownSetting("Leap Priority", 0, leapPriorities.map { it.name }).showIf { leapSetting.value }

    private val debuffSetting by ToggleSetting("Debuff", true).withDescription("Storm dies > charge last breath and aim at goldor > prefire > equip terminator and aim at the board. &eYou must be on the device when Storm dies.").section("Debuff")
    // TODO: testing range, make these sane later
    private val debuffRotationTime by SliderSetting("Debuff Rotation Time", 100, 10, 1000, 10).withDescription("Time (ms) to interpolate rotations between goldor spawnpoint and board. Randomized by 15%").showIf { debuffSetting.value }
    // TODO: the range here is more than it should be for now, for prototype testing
    // change this to sane range later
    private val releaseTick by SliderSetting("Release Tick before Goldor", 5, 1, 50, 1).withDescription("Prefire last breath this many ticks prior to goldor start").showIf { debuffSetting.value }
    // TODO: make these staic floats (string for now) (for prototype testing)
    private val debuffAimX by TextInputSetting("Debuff Aim X", "80.5").showIf { debuffSetting.value }
    private val debuffAimY by TextInputSetting("Debuff Aim Y", "115.5").showIf { debuffSetting.value }
    private val debuffAimZ by TextInputSetting("Debuff Aim Z", "40.5").showIf { debuffSetting.value }

    private const val GOLDER_START_MESSAGE = "[BOSS] Goldor: Who dares trespass into my domain?"
    private const val STORM_DEATH_MESSAGE = "[BOSS] Storm: I should have known that I stood no chance."

    private val doneCoords = ConcurrentHashMap.newKeySet<BlockPos>()
    private val tickTimer = AtomicInteger(- 1)
    @Volatile private var melodyLeapTargetName: String? = null
    @Volatile private var hasChangedMask = false
    @Volatile private var maskSwapped = false
    @Volatile private var hasRodSwapped = false
    @Volatile private var hasAlerted = false
    @Volatile private var hasLeaped = false

    private val activeEmerald = AtomicReference<BlockPos?>(null)
    private val lastAttemptTime = AtomicLong(0L)
    @Volatile private var watchdogJob: Job? = null

    private val debuffTimer = AtomicInteger(- 1)
    private val lastBreathIds = setOf("LAST_BREATH", "STARRED_LAST_BREATH")
    private val BOARD_CENTER = Vec3(66.5, 129.0, 50.0)
    private const val LB_DRAWING_TICK_GAP = 4
    private const val TICKS_TO_GOLDOR = 64

    override fun init() {
        register<ChatMessageEvent> {
            if (! LocationUtils.inBoss || LocationUtils.dungeonFloorNumber != 7) return@register
            val msg = event.unformattedText
            MelodyDisplay.parseMelodyMessage(msg)?.let { melody ->
                melodyLeapTargetName = melody.name
            }

            if (msg == STORM_DEATH_MESSAGE) {
                if (debuffSetting.value) debuffTimer.set(0)
            }
            else if (msg == GOLDER_START_MESSAGE) {
                // no matter what debuff is doing, once goldor starts, debuff is completely shut-off by resetDebuff here
                // potential edge case if because of lag or something debuff doesn't rotate back to board center
                // and doesn't equip terminator, idk how autoi4 handles the rotating part
                // later maybe give up on debuffing if too less ticks to work with and just rotate to board and equip term
                resetDebuff()
                ThreadUtils.setTimeout(30_000L) { tickTimer.set(- 1) }
                tickTimer.set(0)
            }
            else if (msg.contains("completed a device!")) {
                // fork: this used to require Auto Leap. The delayed swaps below bail while off the plate, so with Auto
                // Leap off there was NO completion mask swap at all - onComplete() is the path that covers it
                if (! (tickTimer.get() >= 0 && I4Helper.isOnDev())) return@register
                if (I4Helper.DEVICE_DONE_REGEX.find(msg)?.groupValues?.get(1) != mc.user.name) return@register
                onComplete()
            }
        }

        register<TickEvent.Server> {
            // holy nesting, perhaps attempt to clean this up a little
            if (debuffTimer.get() != - 1) {
                if (! I4Helper.isOnDev()) {
                    // hardcoded failure if player isn't uh on dev prior to storm's death message
                    // later make this instead check if theres enough ticks to charge and shoot lb at goldor
                    ChatUtils.debug("i4", "debuff cancelled, not on the device")
                    resetDebuff()
                }
                else {
                    val t = debuffTimer.incrementAndGet()
                    val release = TICKS_TO_GOLDOR - releaseTick.value.toInt()

                    when (t) {
                        // after storm's death, equip last breath, hold rmb, aim at the spawnpoint
                        LB_DRAWING_TICK_GAP -> {
                            val slot = PlayerUtils.findHotbarSlot { it.skyblockId in lastBreathIds }
                            val aim = listOf(debuffAimX.value, debuffAimY.value, debuffAimZ.value).map { it.trim().toDoubleOrNull() }

                            if (slot == null) {
                                ChatUtils.debug("i4", "no last breath in hotbar, debuff cancelled")
                                debuffTimer.set(- 1)
                            }
                            else if (aim.any { it == null }) {
                                ChatUtils.debug("i4", "invalid debuff aim coords, debuff cancelled")
                                debuffTimer.set(- 1)
                            }
                            else {
                                player.inventory.selectedSlot = slot
                                mc.options.keyUse.isDown = true
                                val target = Vec3(aim[0] !!, aim[1] !!, aim[2] !!)
                                scope.launch { PlayerUtils.rotateSmoothly(target, randomDebugRotationTime()) }
                            }
                        }

                        // release the bow before goldor spawns
                        release -> mc.options.keyUse.isDown = false

                        // wait a little, then terminator + board
                        release + 2 -> {
                            // edgecase for lag, schedule term + board after releasing last breath
                            // this could become a endless loop maybe ? retry limit ?
                            if (player.isUsingItem) { debuffTimer.decrementAndGet(); return@register }
                            val slot = PlayerUtils.findHotbarSlot { it.skyblockId == "TERMINATOR" }
                            if (slot == null) ChatUtils.debug("i4", "no terminator in hotbar")
                            else player.inventory.selectedSlot = slot
                            // edge cases with autoi4 ? this will take a while to rotate, so maybe keep debuffRotationTime low
                            // also this isn't dependent on uh resetDebuff, so regardless of the method call this will keep rotating i believe
                            scope.launch { PlayerUtils.rotateSmoothly(BOARD_CENTER, randomDebugRotationTime()) }
                        }
                    }

                    // keep holding rmb until release
                    if (t in LB_DRAWING_TICK_GAP + 1 until release) mc.options.keyUse.isDown = true
                    // safety, goldor's message never came
                    if (t > 100) resetDebuff()
                }
            }

            if (tickTimer.get() == - 1) return@register
            val timer = tickTimer.incrementAndGet()
            if (! I4Helper.isOnDev()) return@register

            when (timer) {
                203 if leapSetting.value -> {
                    ChatUtils.debug("i4", "saveLeap")
                    queue(4, false, ::saveLeap)
                }

                140 -> {
                    if (rodSetting.value && maskSetting.value) {
                        if (swapOrder.value == 0 && ! hasChangedMask) {
                            hasChangedMask = true
                            ChatUtils.debug("i4", "changeMaskAction")
                            queueMaskSwap()
                        }
                        else if (! hasRodSwapped) {
                            hasRodSwapped = true
                            queueRodSwap()
                            ChatUtils.debug("i4", "rodSwap")
                        }
                    }
                    else if (maskSetting.value && ! hasChangedMask) {
                        hasChangedMask = true
                        ChatUtils.debug("i4", "changeMaskAction")
                        queueMaskSwap()
                    }
                    else if (rodSetting.value && ! hasRodSwapped) {
                        hasRodSwapped = true
                        queueRodSwap()
                        ChatUtils.debug("i4", "rodSwap")
                    }
                }

                70 -> {
                    if (rodSetting.value && maskSetting.value) {
                        if (swapOrder.value == 0) {
                            if (! hasRodSwapped) {
                                hasRodSwapped = true
                                queueRodSwap()
                                ChatUtils.debug("i4", "rodSwap")
                            }
                        }
                        else {
                            hasChangedMask = true
                            ChatUtils.debug("i4", "changeMaskAction")
                            queueMaskSwap()
                        }

                    }
                    else if (rodSetting.value && ! hasRodSwapped) {
                        hasRodSwapped = true
                        queueRodSwap()
                        ChatUtils.debug("i4", "rodSwap")
                    }
                    else if (maskSetting.value) {
                        hasChangedMask = true
                        queueMaskSwap()
                        ChatUtils.debug("i4", "changeMaskAction")
                    }
                }
            }
        }

        register<BlockChangeEvent> {
            if (! LocationUtils.inBoss || LocationUtils.dungeonFloorNumber != 7) return@register
            if (! I4Helper.isOnDev()) {
                val timer = tickTimer.get()
                // fork: a full reset() here was wrong. This runs for EVERY block change in the world while off the
                // plate, and it cleared the once-per-run guards - a jump on the plate re-armed maskSwapped, so the
                // completion swap ran a second time and toggled the owner's mask back off for the rest of P3
                resetTransient()
                tickTimer.set(timer)
                return@register
            }

            if (event.pos !in I4Helper.devBlocks) return@register
            if (event.oldBlock == Blocks.EMERALD_BLOCK && event.newBlock == Blocks.DYED_TERRACOTTA.blue()) {
                doneCoords.add(event.pos)
                if (activeEmerald.get() == event.pos) {
                    activeEmerald.set(null)
                }
                return@register
            }

            if (! player.mainHandItem.item.equalsOneOf(Items.BOW, Items.FISHING_ROD)) return@register
            if (event.newBlock != Blocks.EMERALD_BLOCK) return@register

            activeEmerald.set(event.pos)
            lastAttemptTime.set(DungeonListener.currentTime)
            checkStall()

            if (rotationTime.value > 0) queue(1) {
                shootAtBlock(event.pos)

                if (predictSetting.value) {
                    val next = I4Helper.prediction ?: I4Helper.getPredictionTarget(event.pos, doneCoords) ?: return@queue
                    shootAtBlock(next)
                }
            }
        }
    }

    override fun onDisable() {
        super.onDisable()
        reset()
        resetDebuff()
    }

    private fun checkStall() {
        if (watchdogJob?.isActive == true) return
        if (rotationTime.value <= 0) return
        watchdogJob = scope.launch {
            while (isActive && enabled && I4Helper.isOnDev()) {
                delay(100)

                val target = activeEmerald.get() ?: continue
                if (WorldUtils.getBlockAt(target) != Blocks.EMERALD_BLOCK) continue
                if (DungeonListener.currentTime - lastAttemptTime.get() < 20) continue

                lastAttemptTime.set(DungeonListener.currentTime)
                queue(2) { shootAtBlock(target) }
            }
        }

        watchdogJob?.invokeOnCompletion { watchdogJob = null }
    }

    private fun getEmerald(vararg exclude: BlockPos?) = I4Helper.devBlocks.find {
        if (it in exclude) return@find false
        if (it in doneCoords) return@find false
        if (it == activeEmerald.get()) return@find false
        WorldUtils.getBlockAt(it) == Blocks.EMERALD_BLOCK
    }

    // fork: `skipped` holds the emeralds this chain already switched away from. With two emerald blocks lit at once,
    // the check below switched A -> B, then B's own check found A again (A is neither excluded nor active any more)
    // and switched back, with no suspension point in between: an unbounded recursion that ends in StackOverflowError.
    private suspend fun shootAtBlock(pos: BlockPos, vararg skipped: BlockPos) {
        if (! enabled) return
        val (yaw, pitch) = calcYawPitch(when (pos) {
            I4Helper.prediction -> I4Helper.predictionAim !!
            I4Helper.target -> I4Helper.targetAim !!
            else -> I4Helper.getTargetVector(pos, doneCoords)
        })

        val block = suspend {
            waitTicks()
            PlayerUtils.rightClick()
        }

        getEmerald(pos, *skipped)?.let { newer ->
            activeEmerald.set(newer)
            lastAttemptTime.set(DungeonListener.currentTime)
            return shootAtBlock(newer, pos, *skipped)
        }

        val currentYaw = MathUtils.normalizeYaw(player.yRot)
        val currentPitch = MathUtils.normalizePitch(player.xRot)
        val targetYaw = MathUtils.normalizeYaw(yaw)
        val targetPitch = MathUtils.normalizePitch(pitch)
        val tolerance = 1f

        if (abs(currentYaw - targetYaw) <= tolerance && abs(currentPitch - targetPitch) <= tolerance) return block()

        val startTime = System.currentTimeMillis()
        val duration = rotationTime.value.toDouble()
        while (true) {
            if (! enabled) return
            val newerDuring = getEmerald(pos)
            if (newerDuring != null) {
                doneCoords.add(pos)
                activeEmerald.set(newerDuring)
                lastAttemptTime.set(DungeonListener.currentTime)
                return shootAtBlock(newerDuring)
            }

            val elapsed = System.currentTimeMillis() - startTime
            val progress = min(elapsed.toDouble() / duration, 1.0)

            if (progress >= 1) {
                rotate(targetYaw, targetPitch)
                block()
                break
            }

            val easedProgress = easeInOutCubic(progress).toFloat()
            val newYaw = interpolateYaw(currentYaw, targetYaw, easedProgress)
            val newPitch = lerp(currentPitch, targetPitch, easedProgress).toFloat()
            rotate(newYaw, newPitch)
            delay(1)
        }
    }

    private suspend fun saveLeap() {
        if (! leapSetting.value) return
        if (hasLeaped) return
        hasLeaped = true
        tickTimer.set(- 1)

        val aliveTeammates = DungeonListener.dungeonTeammatesNoSelf.filterNot { it.isDead }
        val preferredClass = leapPriorities[preferredLeapClass.value]
        val melodyTarget = melodyLeapTargetName?.takeIf { leapToMelody.value }?.let { name ->
            aliveTeammates.find { it.name == name }
        }

        val target = melodyTarget
            ?: aliveTeammates.find { it.clazz == preferredClass }
            ?: leapPriorities.firstNotNullOfOrNull { priority ->
                aliveTeammates.find { it.clazz == priority }
            } ?: return

        leapAction(target)
        while (I4Helper.isOnDev()) delay(50)
        ActionUtils.reset()
    }

    private fun onComplete() {
        if (hasAlerted) return
        hasAlerted = true
        tickTimer.set(- 1)
        // fork: the mask swap waits for server tick 70/140, and finishing before that stopped the timer, so the
        // mask never went on. Still on the platform: put it on now, ahead of the leap (higher priority runs first).
        if (maskSetting.value && I4Helper.isOnDev()) queueMaskSwap(5, extraTicks = 0)
        queue(4, false, ::saveLeap)
    }

    /// fork: the mask swap used to fire at a fixed tick; `maskDelay` pushes it later by that many server ticks, and a
    /// recording adds `recordingDelay` on top (see [RecordingApi]) so the recorded run does not show it on the tick.
    private fun queueMaskSwap(priority: Int = 3, extraTicks: Int = maskDelay.value) {
        val delay = extraTicks + recordingTicks
        if (delay <= 0) return swapMask(priority)
        ThreadUtils.scheduledTaskServer(delay) {
            // Not tickTimer: finishing the device sets it to -1 and the mask is still wanted while you stand there.
            if (! I4Helper.isOnDev()) return@scheduledTaskServer
            swapMask(priority)
        }
    }

    /// fork: server ticks a recording adds to the scripted swaps. 0 when nothing is recording.
    private val recordingTicks: Int get() = if (RecordingApi.recording) recordingDelay.value else 0

    /// fork: the same delay on the rod, which is the other scripted item swap a replay would show.
    private fun queueRodSwap(priority: Int = 2) {
        val delay = recordingTicks
        if (delay <= 0) return queue(priority, true, PlayerUtils::rodSwap)
        ThreadUtils.scheduledTaskServer(delay) {
            if (! I4Helper.isOnDev()) return@scheduledTaskServer
            queue(priority, true, PlayerUtils::rodSwap)
        }
    }

    /// fork: once per run, whichever of the timer, the delay or the device finishing asks first.
    private fun swapMask(priority: Int) {
        if (maskSwapped) return
        maskSwapped = true
        hasChangedMask = true
        ChatUtils.debug("i4", "changeMaskAction")
        queue(priority, true, PlayerUtils::changeMaskAction)
    }

    /// fork: what a brief step off the plate may clear. The once-per-run guards ([maskSwapped], [hasRodSwapped],
    /// [hasLeaped], [hasChangedMask], [hasAlerted]) deliberately survive it - see the BlockChangeEvent handler.
    private fun resetTransient() {
        doneCoords.clear()
        activeEmerald.set(null)
        lastAttemptTime.set(0)
        watchdogJob?.cancel()
        watchdogJob = null
    }

    private fun randomDebugRotationTime() = (debuffRotationTime.value.toDouble() * (0.85 + Math.random() * 0.3)).toLong()

    private fun resetDebuff() {
        val t = debuffTimer.getAndSet(- 1)
        // only let go of rmb if it was in the tick period where the mod attempts to hold it
        if (t in LB_DRAWING_TICK_GAP .. TICKS_TO_GOLDOR - releaseTick.value.toInt()) mc.options.keyUse.isDown = false
    }

    fun reset() {
        tickTimer.set(- 1)
        doneCoords.clear()
        hasChangedMask = false
        maskSwapped = false
        hasRodSwapped = false
        hasLeaped = false
        hasAlerted = false
        melodyLeapTargetName = null
        activeEmerald.set(null)
        lastAttemptTime.set(0)
        watchdogJob?.cancel()
        watchdogJob = null
    }
}
//#endif
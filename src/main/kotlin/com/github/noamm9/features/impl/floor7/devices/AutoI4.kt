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
import com.github.noamm9.utils.MathUtils.center
import com.github.noamm9.utils.MathUtils.interpolateYaw
import com.github.noamm9.utils.MathUtils.lerp
import com.github.noamm9.utils.PlayerUtils.leapAction
import com.github.noamm9.utils.PlayerUtils.rotate
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.enums.DungeonClass
import com.github.noamm9.utils.items.ItemUtils.skyblockId
import com.github.noamm9.utils.location.LocationUtils
import kotlinx.coroutines.*
import net.minecraft.core.BlockPos
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlin.math.abs
import kotlin.math.min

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

    private val debuffSetting by ToggleSetting("Auto Debuff").withDescription("Storm dies > charge last breath and aim at goldor > prefire > swap to terminator and aim at the board. &eYou must be on the device when Storm dies.")
    private val releaseTick by SliderSetting("Release Tick before Goldor", 5, 1, 20, 1, "t").withDescription("Prefire last breath this many ticks before to goldor start").showIf { debuffSetting.value }

    private const val GOLDER_START_MESSAGE = "[BOSS] Goldor: Who dares trespass into my domain?"
    private const val STORM_DEATH_MESSAGE = "[BOSS] Storm: I should have known that I stood no chance."
    private val lastBreathIds = setOf("LAST_BREATH", "STARRED_LAST_BREATH")
    private val DEBUFF_AIM_POS = BlockPos(91, 117, 42).center
    private val BOARD_CENTER = I4Helper.devBlocks[4].center
    private const val GOLDOR_START_TICKS = 64
    private const val LB_POOL_TICK = 14

    private val doneCoords = ConcurrentHashMap.newKeySet<BlockPos>()
    private val debuffTimer = AtomicInteger(- 1)
    private val tickTimer = AtomicInteger(- 1)
    @Volatile private var melodyLeapTargetName: String? = null
    @Volatile private var hasChangedMask = false
    @Volatile private var maskSwapped = false
    @Volatile private var hasRodSwapped = false
    @Volatile private var hasAlerted = false
    @Volatile private var hasLeaped = false
    @Volatile private var pendingTerm = false

    private val activeEmerald = AtomicReference<BlockPos?>(null)
    private val lastAttemptTime = AtomicLong(0L)
    @Volatile private var watchdogJob: Job? = null

    override fun init() {
        register<ChatMessageEvent> {
            if (! LocationUtils.inBoss || LocationUtils.dungeonFloorNumber != 7) return@register
            val msg = event.unformattedText
            MelodyDisplay.parseMelodyMessage(msg)?.let { melody ->
                melodyLeapTargetName = melody.name
            }

            if (debuffSetting.value && msg == STORM_DEATH_MESSAGE) debuffTimer.set(0)
            else if (msg == GOLDER_START_MESSAGE) {
                resetDebuff()
                // The line lands mid-leap, so the swap is armed here and done on the first tick on the plate.
                pendingTerm = true
                if (I4Helper.isOnDev()) {
                    pendingTerm = false
                    holdTerm()
                }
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
            if (debuffTimer.get() != - 1) {
                if (! I4Helper.isOnDev() && debuffTimer.get() > 10) {
                    ChatUtils.debug("i4", "debuff cancelled, not on the device")
                    resetDebuff()
                }
                else {
                    val release = GOLDOR_START_TICKS - releaseTick.value
                    val t = debuffTimer.incrementAndGet()

                    when (t) {
                        LB_POOL_TICK -> {
                            val slot = PlayerUtils.findHotbarSlot { it.skyblockId in lastBreathIds }

                            if (slot == null) {
                                ChatUtils.debug("i4", "no last breath in hotbar, debuff cancelled")
                                resetDebuff()
                            }
                            else queue {
                                PlayerUtils.swapToSlot(slot)
                                mc.options.keyUse.isDown = true
                                PlayerUtils.rotateSmoothly(DEBUFF_AIM_POS, rotationTime.value.toLong())
                            }
                        }

                        release -> mc.options.keyUse.isDown = false
                        release + 2 -> {
                            if (player.isUsingItem) debuffTimer.decrementAndGet().also { return@register }
                            queue {
                                holdTerm()
                                PlayerUtils.rotateSmoothly(BOARD_CENTER, rotationTime.value.toLong())
                            }
                        }
                    }

                    if (t in LB_POOL_TICK + 1 until release) mc.options.keyUse.isDown = true
                    if (t > GOLDOR_START_TICKS + 10) resetDebuff()
                }
            }

            if (tickTimer.get() == - 1) return@register
            val timer = tickTimer.incrementAndGet()
            if (! I4Helper.isOnDev()) return@register
            if (pendingTerm) {
                pendingTerm = false
                holdTerm()
            }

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
        val (yaw, pitch) = calcYawPitch(
            when (pos) {
                I4Helper.prediction -> I4Helper.predictionAim !!
                I4Helper.target -> I4Helper.targetAim !!
                else -> I4Helper.getTargetVector(pos, doneCoords)
            }
        )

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

    private fun holdTerm() = PlayerUtils.findHotbarSlot { it.skyblockId == "TERMINATOR" }?.let(PlayerUtils::swapToSlot)
    private fun resetDebuff() = run { if (debuffTimer.getAndSet(- 1) in LB_POOL_TICK .. GOLDOR_START_TICKS - releaseTick.value) mc.options.keyUse.isDown = false }

    private fun reset() {
        tickTimer.set(- 1)
        doneCoords.clear()
        hasChangedMask = false
        maskSwapped = false
        hasRodSwapped = false
        hasLeaped = false
        hasAlerted = false
        pendingTerm = false
        melodyLeapTargetName = null
        activeEmerald.set(null)
        lastAttemptTime.set(0)
        watchdogJob?.cancel()
        watchdogJob = null
        resetDebuff()
    }
}
//#endif
package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.event.EventBus
import com.github.noamm9.event.impl.MainThreadPacketReceivedEvent
import com.github.noamm9.event.impl.TerminalEvent
import com.github.noamm9.event.impl.WorldChangeEvent
import com.github.noamm9.event.priority.EventPriority
import com.github.noamm9.init.types.ISelfInit
import com.github.noamm9.utils.ServerTickFixer
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.enums.TerminalSection
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.sounds.SoundEvents
import kotlin.math.abs

/**
 * fork: ported from engineerClient's `ClickLimit.kt` (`ClickWindow` copied as is).
 * Hypixel's rule, in server ticks: a click is taken while fewer than 5 were in the last 10.
 */
class ClickWindow {
    /** Ticks of the clicks with no pling yet, oldest first. */
    private val waiting = ArrayDeque<Int>()
    /** Ticks of the last plings. */
    private val taken = ArrayDeque<Int>()
    /** Ticks from click to pling, for the last answered clicks. */
    private val trips = ArrayDeque<Int>()

    fun remainingBudget(tick: Int): Int {
        val trip = trips.minOrNull() ?: 0
        val usual = if (trips.isEmpty()) 0 else trips.sorted()[trips.size / 2]
        while (waiting.isNotEmpty() && tick - waiting.first() >= usual + UNANSWERED) waiting.removeFirst()
        return (LIMIT - (waiting.size + taken.count { tick + trip - it < TICKS })).coerceIn(0, LIMIT)
    }

    fun full(tick: Int): Boolean = remainingBudget(tick) <= 0

    fun sent(tick: Int) {
        waiting.addLast(tick)
        while (waiting.size > 16) waiting.removeFirst()
    }

    fun pling(tick: Int) {
        val sent = waiting.removeFirstOrNull() ?: return
        taken.addLast(tick); while (taken.size > 8) taken.removeFirst()
        trips.addLast(tick - sent); while (trips.size > 8) trips.removeFirst()
    }

    fun clear() {
        waiting.clear(); taken.clear(); trips.clear()
    }

    private companion object {
        const val LIMIT = 5
        const val TICKS = 10
        const val UNANSWERED = 3
    }
}

/**
 * Click Limit: a terminal click Hypixel would drop is not sent. A click counts as taken when the pling Hypixel plays for
 * it arrives; completion chat lines play the same pling, so each takes the next one for itself. Blocks a click only and
 * fails open: with no plings the waiting clicks expire and the budget refills. All of it runs on the game thread.
 */
object ClickLimit: ISelfInit {
    /** Without per-tick pings a line's pling comes 0-40 ms after it (EC measured 315 of 315). */
    private const val OWED_NO_PING_MS = 60L

    private val window = ClickWindow()
    /** Arrival times (ms) of completion lines whose pling has not come yet. */
    private val owed = ArrayDeque<Long>()

    private val tick get() = DungeonListener.currentTime.toInt()

    /** True: do not send this click. */
    fun blocks() = TerminalSolver.clickLimit.value && window.full(tick)

    /** A terminal click packet went out. */
    fun sent() {
        if (TerminalSolver.clickLimit.value) window.sent(tick)
    }

    private fun clear() {
        window.clear()
        owed.clear()
    }

    override fun init() {
        EventBus.register<WorldChangeEvent> { clear() }
        EventBus.register<TerminalEvent.Close> { clear() }

        // HIGHEST so this reads the packet before TerminalSolver's pling canceller; it never cancels
        EventBus.register<MainThreadPacketReceivedEvent.Pre>(priority = EventPriority.HIGHEST) {
            if (! TerminalSolver.clickLimit.value) return@register
            when (val packet = event.packet) {
                is ClientboundSystemChatPacket -> {
                    if (! packet.overlay && completion(packet.content.string.trim())) {
                        owed.addLast(System.currentTimeMillis())
                        while (owed.size > 16) owed.removeFirst()
                    }
                }

                is ClientboundSoundPacket -> {
                    if (packet.sound.value() != SoundEvents.NOTE_BLOCK_PLING.value()) return@register
                    if (packet.volume < 7.9f || abs(packet.pitch - 4.047619f) > 0.01f) return@register
                    if (! ServerTickFixer.worldHasPings) {
                        val now = System.currentTimeMillis()
                        while (owed.isNotEmpty() && now - owed.first() > OWED_NO_PING_MS) owed.removeFirst()
                    }
                    if (owed.isNotEmpty()) owed.removeFirst() else window.pling(tick)
                }
            }
        }
    }

    /** A line Hypixel plays the click pling for: gate, core entrance, terminal/lever activated, device completed. */
    private fun completion(s: String): Boolean {
        if (s == "The gate has been destroyed!" || s == "The Core entrance is opening!") return true
        val groups = TerminalSection.TaskCompletedRegex.find(s)?.groupValues ?: return false
        return (groups[2] == "activated") == (groups[3] != "device")
    }
}
